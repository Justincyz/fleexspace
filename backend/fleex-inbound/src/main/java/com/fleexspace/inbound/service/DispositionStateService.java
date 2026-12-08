package com.fleexspace.inbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.DispositionState;
import com.fleexspace.inbound.repo.DispositionStateRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 核查处置状态配置面（D0010）：状态集数据化——列表（首次访问懒种子三内置态）、新增自定义状态、
 * 修改可变字段、按 code 解析启用态（处置执行入口统一经此解析，不写死枚举分支）。
 * 内置三态（用户 2026-12-08 定案）：
 * BRAND_NEW 全新→直接入库（PUTAWAY_POSITIVE，沿既有上架计费事实、不单独发事实）；
 * REPAIR_RETURN 没有原则性破坏→返修商家（RETURN_TO_MERCHANT，计费动作 REPAIR_QTY，须留去向）；
 * DISPOSE 无法返修→弃置（DISPOSE，计费动作 DISPOSED_QTY，须留去向）。
 */
@Service
public class DispositionStateService {

    public static final String CODE_BRAND_NEW = "BRAND_NEW";
    public static final String CODE_REPAIR_RETURN = "REPAIR_RETURN";
    public static final String CODE_DISPOSE = "DISPOSE";
    public static final String ACTION_DISPOSED_QTY = "DISPOSED_QTY";
    public static final String ACTION_REPAIR_QTY = "REPAIR_QTY";

    private final DispositionStateRepository stateRepository;

    public DispositionStateService(DispositionStateRepository stateRepository) {
        this.stateRepository = stateRepository;
    }

    @Transactional
    public List<DispositionState> list(Long tenantId) {
        ensureSeeded(tenantId);
        return stateRepository.findByTenantIdOrderBySortOrderAscIdAsc(tenantId);
    }

    /** 新增自定义处置状态：code 租户内唯一、大写蛇形；动作类型与适用部分建后不可变。 */
    @Transactional
    public DispositionState create(Long tenantId, String code, String name,
                                   DispositionState.ActionType actionType, DispositionState.TargetPart targetPart,
                                   String billingAction, boolean destinationRequired, int sortOrder,
                                   String operator) {
        ensureSeeded(tenantId);
        if (code == null || !code.matches("[A-Z][A-Z0-9_]{1,31}")) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "处置状态代码须为大写蛇形（字母开头、字母/数字/下划线）: " + code);
        }
        if (name == null || name.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "处置状态名称不可为空");
        }
        if (actionType == null || targetPart == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "处置状态必须指定落点动作与适用部分");
        }
        if (stateRepository.findByTenantIdAndCode(tenantId, code).isPresent()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "处置状态代码已存在: " + code);
        }
        DispositionState state = new DispositionState();
        state.setTenantId(tenantId);
        state.setCode(code);
        state.setName(name.trim());
        state.setActionType(actionType);
        state.setTargetPart(targetPart);
        state.setBillingAction(blankToNull(billingAction));
        state.setDestinationRequired(destinationRequired);
        state.setBuiltIn(false);
        state.setEnabled(true);
        state.setSortOrder(sortOrder);
        state.setCreatedBy(operator);
        state.setUpdatedBy(operator);
        return stateRepository.save(state);
    }

    /** 修改可变字段（名称/计费动作/去向要求/排序/启停）；code、动作、适用部分不可变。 */
    @Transactional
    public DispositionState update(Long tenantId, Long id, String name, String billingAction,
                                   Boolean destinationRequired, Integer sortOrder, Boolean enabled,
                                   String operator) {
        DispositionState state = stateRepository.findByTenantIdAndId(tenantId, id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "处置状态不存在: " + id));
        if (name != null && !name.isBlank()) {
            state.setName(name.trim());
        }
        if (billingAction != null) {
            state.setBillingAction(blankToNull(billingAction));
        }
        if (destinationRequired != null) {
            state.setDestinationRequired(destinationRequired);
        }
        if (sortOrder != null) {
            state.setSortOrder(sortOrder);
        }
        if (enabled != null) {
            state.setEnabled(enabled);
        }
        state.setUpdatedBy(operator);
        return stateRepository.save(state);
    }

    /** 处置执行统一解析：状态须存在且启用，否则原文拦截（不写死枚举、按数据驱动）。 */
    @Transactional
    public DispositionState resolve(Long tenantId, String code) {
        ensureSeeded(tenantId);
        DispositionState state = stateRepository.findByTenantIdAndCode(tenantId, code)
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "处置状态不存在: " + code));
        if (!state.isEnabled()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "处置状态已停用: " + code);
        }
        return state;
    }

    /** 按动作类型找启用态（内置优先）：销毁审批执行回填 DISPOSE 态代码用。 */
    @Transactional
    public DispositionState findEnabledByAction(Long tenantId, DispositionState.ActionType actionType) {
        ensureSeeded(tenantId);
        return stateRepository.findByTenantIdAndActionType(tenantId, actionType).stream()
                .filter(DispositionState::isEnabled)
                .sorted((a, b) -> Boolean.compare(b.isBuiltIn(), a.isBuiltIn()))
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED,
                        "无启用的处置状态承接动作: " + actionType));
    }

    /** 懒种子：租户首次访问时写入三内置态（getOrCreate 口径，同计费设置）。 */
    @Transactional
    public void ensureSeeded(Long tenantId) {
        if (!stateRepository.findByTenantIdOrderBySortOrderAscIdAsc(tenantId).isEmpty()) {
            return;
        }
        saveSeed(tenantId, CODE_BRAND_NEW, "全新入库", DispositionState.ActionType.PUTAWAY_POSITIVE,
                DispositionState.TargetPart.GOOD, null, false, 1);
        saveSeed(tenantId, CODE_REPAIR_RETURN, "返修商家", DispositionState.ActionType.RETURN_TO_MERCHANT,
                DispositionState.TargetPart.DEFECTIVE, ACTION_REPAIR_QTY, true, 2);
        saveSeed(tenantId, CODE_DISPOSE, "弃置", DispositionState.ActionType.DISPOSE,
                DispositionState.TargetPart.DEFECTIVE, ACTION_DISPOSED_QTY, true, 3);
    }

    private void saveSeed(Long tenantId, String code, String name, DispositionState.ActionType actionType,
                          DispositionState.TargetPart targetPart, String billingAction,
                          boolean destinationRequired, int sortOrder) {
        DispositionState state = new DispositionState();
        state.setTenantId(tenantId);
        state.setCode(code);
        state.setName(name);
        state.setActionType(actionType);
        state.setTargetPart(targetPart);
        state.setBillingAction(billingAction);
        state.setDestinationRequired(destinationRequired);
        state.setBuiltIn(true);
        state.setEnabled(true);
        state.setSortOrder(sortOrder);
        state.setCreatedBy("system");
        state.setUpdatedBy("system");
        stateRepository.save(state);
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }
}
