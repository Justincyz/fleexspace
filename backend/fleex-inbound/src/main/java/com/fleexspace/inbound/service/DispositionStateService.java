package com.fleexspace.inbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.DispositionState;
import com.fleexspace.inbound.repo.DispositionStateRepository;
import com.fleexspace.platform.service.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 核查处置状态配置面（D0010）：状态集数据化——列表（首次访问按面懒种子内置态）、新增自定义状态、
 * 修改可变字段、按 code 解析启用态（处置执行入口统一经此解析，不写死枚举分支）。
 * 内置三态（用户 2026-12-08 定案，RETURN_LINE 面）：
 * BRAND_NEW 全新→直接入库（PUTAWAY_POSITIVE，沿既有上架计费事实、不单独发事实）；
 * REPAIR_RETURN 没有原则性破坏→返修商家（RETURN_TO_MERCHANT，计费动作 REPAIR_QTY，须留去向）；
 * DISPOSE 无法返修→弃置（DISPOSE，计费动作 DISPOSED_QTY，须留去向）。
 * 异常件面内置四态（EXCEPTION_PARCEL 面，异常件处置数据驱动化包承接原写死枚举，
 * 与旧枚举逐项等价——落点动作一致、计费标识全为 null 即不单独发事实，与旧行为一致）：
 * EXC_TO_DEFECTIVE 转次品（PUTAWAY_DEFECTIVE）/ EXC_RETURNED 退回（RETURN_TO_MERCHANT）/
 * EXC_DISPOSE 销毁（DISPOSE，仍走异常件销毁三段链）/ EXC_RESTORED 移除异常恢复（RESTORE）。
 */
@Service
public class DispositionStateService {

    public static final String CODE_BRAND_NEW = "BRAND_NEW";
    public static final String CODE_REPAIR_RETURN = "REPAIR_RETURN";
    public static final String CODE_DISPOSE = "DISPOSE";
    public static final String CODE_EXC_TO_DEFECTIVE = "EXC_TO_DEFECTIVE";
    public static final String CODE_EXC_RETURNED = "EXC_RETURNED";
    public static final String CODE_EXC_DISPOSE = "EXC_DISPOSE";
    public static final String CODE_EXC_RESTORED = "EXC_RESTORED";
    public static final String ACTION_DISPOSED_QTY = "DISPOSED_QTY";
    public static final String ACTION_REPAIR_QTY = "REPAIR_QTY";

    private final DispositionStateRepository stateRepository;
    private final AuditService auditService;
    private final jakarta.persistence.EntityManager entityManager;

    public DispositionStateService(DispositionStateRepository stateRepository,
                                   AuditService auditService,
                                   jakarta.persistence.EntityManager entityManager) {
        this.auditService = auditService;
        this.stateRepository = stateRepository;
        this.entityManager = entityManager;
    }

    @Transactional
    public List<DispositionState> list(Long tenantId) {
        ensureSeeded(tenantId);
        return stateRepository.findByTenantIdOrderBySortOrderAscIdAsc(tenantId);
    }

    /** 按面列表（配置页两面分子集呈现用）。 */
    @Transactional
    public List<DispositionState> list(Long tenantId, DispositionState.Scope scope) {
        ensureSeeded(tenantId);
        return scope == null ? list(tenantId)
                : stateRepository.findByTenantIdAndScopeOrderBySortOrderAscIdAsc(tenantId, scope);
    }

    /** 新增自定义处置状态（退货面，兼容既有签名）：等价于 scope = RETURN_LINE 的建态。 */
    @Transactional
    public DispositionState create(Long tenantId, String code, String name,
                                   DispositionState.ActionType actionType, DispositionState.TargetPart targetPart,
                                   String billingAction, boolean destinationRequired, int sortOrder,
                                   String operator) {
        return create(tenantId, code, name, actionType, targetPart, DispositionState.Scope.RETURN_LINE,
                billingAction, destinationRequired, sortOrder, operator);
    }

    /**
     * 新增自定义处置状态：code 租户内唯一、大写蛇形；动作类型、适用部分与适用面建后不可变。
     * 面与动作的适配校验（建态即拦截不适配组合，执行面不再出现无义状态）：
     * RESTORE 仅异常件面（包裹未入账的恢复语义）；PUTAWAY_POSITIVE 仅退货面
     * （异常件未经入账不得以处置之名直接上架正品）；异常件面无正/次品清点分流，
     * targetPart 固定 DEFECTIVE。
     */
    @Transactional
    public DispositionState create(Long tenantId, String code, String name,
                                   DispositionState.ActionType actionType, DispositionState.TargetPart targetPart,
                                   DispositionState.Scope scope,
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
        DispositionState.Scope effectiveScope = scope == null ? DispositionState.Scope.RETURN_LINE : scope;
        if (actionType == DispositionState.ActionType.RESTORE
                && effectiveScope != DispositionState.Scope.EXCEPTION_PARCEL) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "移除异常恢复（RESTORE）仅适用于异常件处置面，退货面不可选用");
        }
        if (actionType == DispositionState.ActionType.PUTAWAY_POSITIVE
                && effectiveScope != DispositionState.Scope.RETURN_LINE) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "正品上架（PUTAWAY_POSITIVE）仅适用于退货处置面，异常件面不可选用");
        }
        if (effectiveScope == DispositionState.Scope.EXCEPTION_PARCEL
                && targetPart != DispositionState.TargetPart.DEFECTIVE) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "异常件面无正/次品清点分流，适用部分固定为次品部分（DEFECTIVE）");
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
        state.setScope(effectiveScope);
        state.setBillingAction(blankToNull(billingAction));
        state.setDestinationRequired(destinationRequired);
        state.setBuiltIn(false);
        state.setEnabled(true);
        state.setSortOrder(sortOrder);
        state.setCreatedBy(operator);
        state.setUpdatedBy(operator);
        DispositionState saved = stateRepository.save(state);
        // 深挖八轮审计完整性：处置状态绑定计费动作，创建/更新为计费配置动作，须留痕
        auditService.record(tenantId, "EMPLOYEE", operator, "DISPOSITION_STATE_CREATED",
                "DispositionState", String.valueOf(saved.getId()),
                "code=" + saved.getCode() + " scope=" + saved.getScope()
                        + " billingAction=" + saved.getBillingAction());
        return saved;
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
        DispositionState saved = stateRepository.save(state);
        auditService.record(tenantId, "EMPLOYEE", operator, "DISPOSITION_STATE_UPDATED",
                "DispositionState", String.valueOf(saved.getId()),
                "code=" + saved.getCode() + " scope=" + saved.getScope()
                        + " billingAction=" + saved.getBillingAction() + " enabled=" + saved.isEnabled());
        return saved;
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

    /** 按动作类型找启用态（内置优先，退货面）：销毁审批执行回填 DISPOSE 态代码用。 */
    @Transactional
    public DispositionState findEnabledByAction(Long tenantId, DispositionState.ActionType actionType) {
        return findEnabledByAction(tenantId, actionType, DispositionState.Scope.RETURN_LINE);
    }

    /** 按动作类型 + 适用面找启用态（内置优先）：两面同动作状态互不串扰。 */
    @Transactional
    public DispositionState findEnabledByAction(Long tenantId, DispositionState.ActionType actionType,
                                                DispositionState.Scope scope) {
        ensureSeeded(tenantId);
        return stateRepository.findByTenantIdAndActionTypeAndScope(tenantId, actionType, scope).stream()
                .filter(DispositionState::isEnabled)
                .sorted((a, b) -> Boolean.compare(b.isBuiltIn(), a.isBuiltIn()))
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED,
                        "无启用的处置状态承接动作: " + actionType));
    }

    /**
     * 懒种子：按面分别判定——某面无任何状态时写入该面内置态（getOrCreate 口径，同计费设置）。
     * 按面判定保证存量租户（已有退货面状态）首访异常件面时同样补齐异常件内置四态。
     */
    @Transactional
    public void ensureSeeded(Long tenantId) {
        // 深挖四十九轮（§149 处置种子并发唯一约束 500 销项）：先查后插无锁时
        // 新租户并发首访各判空各写种子，撞 uq_in_disposition_state_code 整事务
        // 500（或无约束环境重复种子）。advisory 事务锁按租户串行化复查
        // （同认领单/公告确认手法），输家等赢家提交后命中既有种子直接返回。
        entityManager.createNativeQuery("select pg_advisory_xact_lock(hashtextextended(:k, 0))")
                .setParameter("k", "disposition-seed:" + tenantId)
                .getSingleResult();
        if (stateRepository.findByTenantIdAndScopeOrderBySortOrderAscIdAsc(
                tenantId, DispositionState.Scope.RETURN_LINE).isEmpty()) {
            saveSeed(tenantId, CODE_BRAND_NEW, "全新入库", DispositionState.ActionType.PUTAWAY_POSITIVE,
                    DispositionState.TargetPart.GOOD, DispositionState.Scope.RETURN_LINE, null, false, 1);
            saveSeed(tenantId, CODE_REPAIR_RETURN, "返修商家", DispositionState.ActionType.RETURN_TO_MERCHANT,
                    DispositionState.TargetPart.DEFECTIVE, DispositionState.Scope.RETURN_LINE,
                    ACTION_REPAIR_QTY, true, 2);
            saveSeed(tenantId, CODE_DISPOSE, "弃置", DispositionState.ActionType.DISPOSE,
                    DispositionState.TargetPart.DEFECTIVE, DispositionState.Scope.RETURN_LINE,
                    ACTION_DISPOSED_QTY, true, 3);
        }
        if (stateRepository.findByTenantIdAndScopeOrderBySortOrderAscIdAsc(
                tenantId, DispositionState.Scope.EXCEPTION_PARCEL).isEmpty()) {
            saveSeed(tenantId, CODE_EXC_TO_DEFECTIVE, "转次品", DispositionState.ActionType.PUTAWAY_DEFECTIVE,
                    DispositionState.TargetPart.DEFECTIVE, DispositionState.Scope.EXCEPTION_PARCEL,
                    null, false, 11);
            saveSeed(tenantId, CODE_EXC_RETURNED, "退回", DispositionState.ActionType.RETURN_TO_MERCHANT,
                    DispositionState.TargetPart.DEFECTIVE, DispositionState.Scope.EXCEPTION_PARCEL,
                    null, false, 12);
            saveSeed(tenantId, CODE_EXC_DISPOSE, "销毁", DispositionState.ActionType.DISPOSE,
                    DispositionState.TargetPart.DEFECTIVE, DispositionState.Scope.EXCEPTION_PARCEL,
                    null, false, 13);
            saveSeed(tenantId, CODE_EXC_RESTORED, "移除异常恢复", DispositionState.ActionType.RESTORE,
                    DispositionState.TargetPart.DEFECTIVE, DispositionState.Scope.EXCEPTION_PARCEL,
                    null, false, 14);
        }
    }

    private void saveSeed(Long tenantId, String code, String name, DispositionState.ActionType actionType,
                          DispositionState.TargetPart targetPart, DispositionState.Scope scope,
                          String billingAction, boolean destinationRequired, int sortOrder) {
        DispositionState state = new DispositionState();
        state.setTenantId(tenantId);
        state.setCode(code);
        state.setName(name);
        state.setActionType(actionType);
        state.setTargetPart(targetPart);
        state.setScope(scope);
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
