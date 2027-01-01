package com.fleexspace.billing.service;

import com.fleexspace.common.domain.CurrencyCodes;

import com.fleexspace.billing.domain.PlanFeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.repo.FeeItemRepository;
import com.fleexspace.billing.repo.PlanFeeItemRepository;
import com.fleexspace.billing.repo.PricingPlanRepository;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.platform.service.AuditService;
import com.fleexspace.platform.service.WarningEventService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * 总报价方案生命周期（规格 §7.1）：
 * 草稿 →（审核）→ 已审核 →（到期自动流转）已过期 /（废弃，须确认）已废弃；无删除、无停用。
 * 硬约束：同客户 × 同仓 × 同时段只允许一份同类型方案（保存与审核双重拦截，TC-WP07-001）。
 * 方案编码租户内唯一：创建时前置查重回 409 DUPLICATE_CODE，DB 唯一约束仅作兜底（第十九支）。
 * 已审核方案改费用项走「更新」路径：内容可改、状态保持已审核（TC-WP07-002/014）。
 * 配置期防呆：方案调整「乘 + 百分比输入」保存前必须明示换算结果并二次确认（TC-WP07-005 ★）；
 * 废弃与缩短有效期同理须确认（TC-WP07-002/017，确认文案沿领星实测口径）。
 */
@Service
public class PricingPlanService {

    /** 缩短有效期/废弃的影响提示（领星实测确认框口径，TC-WP07-017）。 */
    public static final String IMPACT_WARNING = "未计费业务费用将按最新内容计费";

    private final PricingPlanRepository planRepository;
    private final PlanFeeItemRepository planFeeItemRepository;
    private final FeeItemRepository feeItemRepository;
    private final CustomerRepository customerRepository;
    private final WarningEventService warningEventService;
    private final AuditService auditService;

    public PricingPlanService(PricingPlanRepository planRepository,
                              PlanFeeItemRepository planFeeItemRepository,
                              FeeItemRepository feeItemRepository,
                              CustomerRepository customerRepository,
                              WarningEventService warningEventService,
                              AuditService auditService) {
        this.planRepository = planRepository;
        this.planFeeItemRepository = planFeeItemRepository;
        this.feeItemRepository = feeItemRepository;
        this.customerRepository = customerRepository;
        this.warningEventService = warningEventService;
        this.auditService = auditService;
    }

    /** 深挖八轮审计完整性：方案生命周期/内容变更为计费配置动作，统一留痕。 */
    private PricingPlan saveWithAudit(Long tenantId, PricingPlan plan, String operator, String action) {
        PricingPlan saved = planRepository.save(plan);
        auditService.record(tenantId, "EMPLOYEE", operator, action,
                "PricingPlan", String.valueOf(saved.getId()),
                "code=" + saved.getCode() + " status=" + saved.getStatus()
                        + " validFrom=" + saved.getValidFrom() + " validTo=" + saved.getValidTo());
        return saved;
    }

    // ---------------------------------------------------------------- 方案 CRUD 与生命周期

    /**
     * 深挖二十一轮：重叠校验共同锁——校验是无锁普通查询，创建/审核/改期
     * 此前各锁各的行（创建无行可锁），并发双过可落出同客户×同仓×同类型
     * 时段重叠方案（取价随行序漂移）。统一以客户行锁串行化同客户方案写
     * （沿 RechargeService/BalanceLedgerService 同锁先例）；锁序恒为
     * 方案行→客户行，与计费链 resolvePlan→postFeeCharge 同序不成环。
     * 创建时客户不存在明示 404（此前幽灵客户可建方案，属坏数据入口一并收口）；
     * 存量方案路径客户已不存在时不阻断审核/改期/废弃出清——创建侧已 404，
     * 无并发写可与之竞态，锁缺席不破重叠口径。
     */
    private void lockCustomer(Long tenantId, Long customerId, boolean required) {
        var locked = customerRepository.findByTenantIdAndIdForUpdate(tenantId, customerId);
        if (required && locked.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "客户不存在: " + customerId);
        }
    }

    @Transactional
    public PricingPlan createPlan(Long tenantId, PricingPlan plan, String operator) {
        // 深挖二十三轮：方案级燃油比例负值落负燃油行，保存期拦截
        if (plan.getFuelPct() != null && plan.getFuelPct().signum() < 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "方案燃油比例不得为负: " + plan.getFuelPct().toPlainString());
        }
        lockCustomer(tenantId, plan.getCustomerId(), true);
        if (plan.getValidFrom() != null && plan.getValidTo() != null
                && plan.getValidTo().isBefore(plan.getValidFrom())) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "有效期止日不得早于起日");
        }
        // 方案编码租户内唯一（第十九支 DB 兜底 uq_bl_pricing_plan_code 的服务层前置查重）：
        // 撞码回 409 DUPLICATE_CODE，不许落库撞约束回 500。口径与 DB 唯一约束一致——
        // 不分状态（含已废弃）在内一律占用编码，编码不复用。
        if (plan.getCode() != null && planRepository.existsByTenantIdAndCode(tenantId, plan.getCode())) {
            throw new BizException(ErrorCode.DUPLICATE_CODE,
                    "方案编码在该租户内已存在: " + plan.getCode());
        }
        plan.setCurrency(CurrencyCodes.normalize(plan.getCurrency()));
        assertNoOverlap(tenantId, plan, null);
        plan.setTenantId(tenantId);
        plan.setStatus(PricingPlan.Status.DRAFT);
        plan.setCreatedBy(operator);
        plan.setUpdatedBy(operator);
        return saveWithAudit(tenantId, plan, operator, "PRICING_PLAN_CREATED");
    }

    @Transactional
    public PricingPlan approvePlan(Long tenantId, Long planId, String operator) {
        PricingPlan plan = getPlanForUpdate(tenantId, planId);
        lockCustomer(tenantId, plan.getCustomerId(), false);
        if (plan.getStatus() != PricingPlan.Status.DRAFT) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "仅待审核（草稿）方案可审核，当前状态: " + plan.getStatus());
        }
        assertNoOverlap(tenantId, plan, plan.getId());
        plan.setStatus(PricingPlan.Status.APPROVED);
        plan.setUpdatedBy(operator);
        return saveWithAudit(tenantId, plan, operator, "PRICING_PLAN_APPROVED");
    }

    /** 废弃（终态）：须先取得计费影响确认（TC-WP07-002）。 */
    @Transactional
    public PricingPlan discardPlan(Long tenantId, Long planId, boolean confirmed, String operator) {
        PricingPlan plan = getPlanForUpdate(tenantId, planId);
        lockCustomer(tenantId, plan.getCustomerId(), false);
        if (!confirmed) {
            throw new BizException(ErrorCode.CONFIRMATION_REQUIRED,
                    "废弃方案「" + plan.getName() + "」将影响其有效期内未计费业务的计费（" + IMPACT_WARNING + "），须确认后执行");
        }
        if (plan.getStatus() == PricingPlan.Status.DISCARDED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "方案已废弃");
        }
        plan.setStatus(PricingPlan.Status.DISCARDED);
        plan.setUpdatedBy(operator);
        return saveWithAudit(tenantId, plan, operator, "PRICING_PLAN_DISCARDED");
    }

    /**
     * 修改有效期（TC-WP07-017）：止日提前（缩短）属有计费影响的变更，未确认时拦截并给出实测口径提示；
     * 确认后保存，状态流转与到期口径（TC-WP07-016）一致。
     */
    @Transactional
    public PricingPlan updateValidity(Long tenantId, Long planId, LocalDate validFrom, LocalDate validTo,
                                      boolean confirmed, String operator) {
        PricingPlan plan = getPlanForUpdate(tenantId, planId);
        // 共同锁须在改日期前取：锁查询触发自动 flush 时不得先写新区间
        lockCustomer(tenantId, plan.getCustomerId(), false);
        if (validTo.isBefore(validFrom)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "有效期止日不得早于起日");
        }
        if (validTo.isBefore(plan.getValidTo()) && !confirmed) {
            throw new BizException(ErrorCode.CONFIRMATION_REQUIRED,
                    "缩短方案有效期须确认：" + IMPACT_WARNING);
        }
        LocalDate oldFrom = plan.getValidFrom();
        LocalDate oldTo = plan.getValidTo();
        plan.setValidFrom(validFrom);
        plan.setValidTo(validTo);
        try {
            assertNoOverlap(tenantId, plan, plan.getId());
        } catch (BizException e) {
            plan.setValidFrom(oldFrom);
            plan.setValidTo(oldTo);
            throw e;
        }
        plan.setUpdatedBy(operator);
        return saveWithAudit(tenantId, plan, operator, "PRICING_PLAN_VALIDITY_UPDATED");
    }

    private PricingPlan getPlanForUpdate(Long tenantId, Long planId) {
        // 深挖十轮：方案审核/废弃/改期/挂项行锁串行化
        return planRepository.findByTenantIdAndIdLocked(tenantId, planId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "报价方案不存在: " + planId));
    }

    @Transactional(readOnly = true)
    public PricingPlan getPlan(Long tenantId, Long planId) {
        return planRepository.findByTenantIdAndId(tenantId, planId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "报价方案不存在: " + planId));
    }

    @Transactional(readOnly = true)
    public List<PricingPlan> listPlans(Long tenantId) {
        return planRepository.findByTenantId(tenantId);
    }

    /** 新建方案时客户下拉口径（TC-WP07-002）：只列在该仓、该日无生效应收方案的可用客户。 */
    @Transactional(readOnly = true)
    public List<Customer> customersWithoutActivePlan(Long tenantId, Long warehouseId, LocalDate onDate) {
        return customerRepository.findByTenantIdAndDeletedFalseAndStatusNot(tenantId, Customer.Status.PENDING_ACTIVATION)
                .stream()
                .filter(c -> c.getStatus() == Customer.Status.ACTIVE)
                .filter(c -> planRepository
                        .findByTenantIdAndCustomerIdAndWarehouseIdAndType(tenantId, c.getId(), warehouseId,
                                PricingPlan.Type.RECEIVABLE)
                        .stream()
                        .noneMatch(p -> p.getStatus() == PricingPlan.Status.APPROVED && p.covers(onDate)))
                .toList();
    }

    // ---------------------------------------------------------------- 费用项挂载与调整

    /**
     * 挂载费用项到方案（草稿与已审核均可——已审核走「更新」路径、状态保持已审核）。
     * 调整为「乘 + 百分比输入」且未确认时拦截：这是最大的误配陷阱（TC-WP07-005），
     * 拦截消息必须明示换算结果（如「实际倍率 ×0.012」）。
     */
    @Transactional
    public PlanFeeItem attachFeeItem(Long tenantId, Long planId, Long feeItemId,
                                     PlanFeeItem.AdjustmentType adjustmentType, BigDecimal adjustmentValue,
                                     PlanFeeItem.AdjustmentInput adjustmentInput, boolean confirmed,
                                     String operator) {
        validateAdjustment(adjustmentType, adjustmentValue);
        PricingPlan plan = getPlanForUpdate(tenantId, planId);
        if (plan.getStatus() == PricingPlan.Status.DISCARDED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "已废弃方案不可再挂载费用项");
        }
        feeItemRepository.findByTenantIdAndId(tenantId, feeItemId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "费用项不存在: " + feeItemId));
        if (adjustmentType == PlanFeeItem.AdjustmentType.MULTIPLY
                && adjustmentInput == PlanFeeItem.AdjustmentInput.PERCENT
                && !confirmed) {
            PlanFeeItem probe = new PlanFeeItem();
            probe.setAdjustmentType(adjustmentType);
            probe.setAdjustmentValue(adjustmentValue);
            probe.setAdjustmentInput(adjustmentInput);
            throw new BizException(ErrorCode.CONFIRMATION_REQUIRED,
                    "方案调整「乘 " + adjustmentValue.stripTrailingZeros().toPlainString()
                            + "%」将按字面百分比执行：实际倍率 ×" + probe.effectiveMultiplier().stripTrailingZeros().toPlainString()
                            + "（示例：基础 $10.00 → $" + new BigDecimal("10").multiply(probe.effectiveMultiplier())
                            .setScale(4, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
                            + "），请核对换算结果后二次确认");
        }
        PlanFeeItem link = planFeeItemRepository
                .findByTenantIdAndPlanIdAndFeeItemId(tenantId, planId, feeItemId)
                .orElseGet(PlanFeeItem::new);
        link.setTenantId(tenantId);
        link.setPlanId(planId);
        link.setFeeItemId(feeItemId);
        link.setAdjustmentType(adjustmentType == null ? PlanFeeItem.AdjustmentType.NONE : adjustmentType);
        link.setAdjustmentValue(adjustmentValue);
        link.setAdjustmentInput(adjustmentInput == null ? PlanFeeItem.AdjustmentInput.LITERAL : adjustmentInput);
        link.setAdjustmentConfirmed(confirmed);
        link.setCreatedBy(operator);
        link.setUpdatedBy(operator);
        PlanFeeItem savedLink = planFeeItemRepository.save(link);
        auditService.record(tenantId, "EMPLOYEE", operator, "PRICING_PLAN_FEE_ITEM_ATTACHED",
                "PricingPlan", String.valueOf(planId),
                "code=" + plan.getCode() + " feeItemId=" + feeItemId
                        + " adjustmentType=" + savedLink.getAdjustmentType());
        return savedLink;
    }

    /**
     * 深挖三十四轮：方案本体更新面（此前只有创建/审核/废弃/改期，总报价页签
     * 编辑无端点）——name/fuelPct null 维度不变，clearFuelPct 显式清燃油；
     * 已审核走「更新」保持已审核（TC-WP07-002），已废弃/已过期明示拒绝；
     * 燃油负值与创建同口径拦截。客户/仓库/类型/编码不可改（改绑走新建+废弃）。
     */
    @Transactional
    public PricingPlan updatePlan(Long tenantId, Long planId, String name,
                                  BigDecimal fuelPct, boolean clearFuelPct, String operator) {
        PricingPlan plan = getPlanForUpdate(tenantId, planId);
        if (plan.getStatus() == PricingPlan.Status.DISCARDED
                || plan.getStatus() == PricingPlan.Status.EXPIRED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "已废弃/已过期方案不可更新，当前状态: " + plan.getStatus());
        }
        if (name != null) {
            if (name.isBlank()) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "方案名称不能为空");
            }
            plan.setName(name.trim());
        }
        if (clearFuelPct) {
            plan.setFuelPct(null);
        } else if (fuelPct != null) {
            if (fuelPct.signum() < 0) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "方案燃油比例不得为负: " + fuelPct.toPlainString());
            }
            plan.setFuelPct(fuelPct);
        }
        plan.setUpdatedBy(operator);
        return saveWithAudit(tenantId, plan, operator, "PRICING_PLAN_UPDATED");
    }

    /** 深挖三十四轮：方案已挂载费用项回读面（此前只有挂载写面，编辑页无回读）。 */
    @Transactional(readOnly = true)
    public List<PlanFeeItem> listFeeItems(Long tenantId, Long planId) {
        getPlan(tenantId, planId);
        return planFeeItemRepository.findByTenantIdAndPlanId(tenantId, planId);
    }

    /** 深挖三十四轮：方案摘除费用项（与物流费解绑同口径，未挂载明示不静默成功）。 */
    @Transactional
    public PlanFeeItem detachFeeItem(Long tenantId, Long planId, Long feeItemId, String operator) {
        PricingPlan plan = getPlanForUpdate(tenantId, planId);
        if (plan.getStatus() == PricingPlan.Status.DISCARDED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "已废弃方案不可再摘除费用项");
        }
        PlanFeeItem link = planFeeItemRepository
                .findByTenantIdAndPlanIdAndFeeItemId(tenantId, planId, feeItemId)
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED,
                        "该费用项未挂载于本方案: " + feeItemId));
        planFeeItemRepository.delete(link);
        auditService.record(tenantId, "EMPLOYEE", operator, "PRICING_PLAN_FEE_ITEM_DETACHED",
                "PricingPlan", String.valueOf(planId),
                "code=" + plan.getCode() + " feeItemId=" + feeItemId);
        return link;
    }

    /** 深挖二十三轮：调整 type≠NONE 时 value 必填非负——此前 null 静默等同无调整
     * （MULTIPLY+PERCENT+null 确认路径 NPE）、负 ADD 减价/负 MULTIPLY 落负行。 */
    private void validateAdjustment(PlanFeeItem.AdjustmentType type, BigDecimal value) {
        if (type == null || type == PlanFeeItem.AdjustmentType.NONE) {
            return;
        }
        if (value == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "方案费用项调整值不能为空");
        }
        if (value.signum() < 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "方案费用项调整值不得为负: " + value.toPlainString());
        }
    }

    /** 调整换算预览（配置期明示口径，TC-WP07-005）：给定费用项单价与示例件数，返回调整后单价与示例金额。 */
    public record AdjustmentPreview(BigDecimal effectiveMultiplier, BigDecimal adjustedUnitPrice,
                                    BigDecimal sampleAmount, String displayText) {
    }

    public AdjustmentPreview previewAdjustment(BigDecimal unitPrice, PlanFeeItem.AdjustmentType type,
                                               BigDecimal value, PlanFeeItem.AdjustmentInput input, int sampleQty) {
        validateAdjustment(type, value);
        PlanFeeItem probe = new PlanFeeItem();
        probe.setAdjustmentType(type);
        probe.setAdjustmentValue(value);
        probe.setAdjustmentInput(input == null ? PlanFeeItem.AdjustmentInput.LITERAL : input);
        BigDecimal adjusted = probe.adjustedUnitPrice(unitPrice);
        BigDecimal sample = adjusted.multiply(BigDecimal.valueOf(sampleQty)).setScale(4, RoundingMode.HALF_UP);
        String text;
        if (type == PlanFeeItem.AdjustmentType.MULTIPLY && input == PlanFeeItem.AdjustmentInput.PERCENT) {
            text = "乘 " + value.stripTrailingZeros().toPlainString() + "% → 实际倍率 ×"
                    + probe.effectiveMultiplier().stripTrailingZeros().toPlainString()
                    + "；示例：单价 " + unitPrice.stripTrailingZeros().toPlainString()
                    + " × " + sampleQty + " 件 → " + sample.stripTrailingZeros().toPlainString();
        } else if (type == PlanFeeItem.AdjustmentType.MULTIPLY) {
            text = "乘 ×" + value.stripTrailingZeros().toPlainString()
                    + "；示例：单价 " + unitPrice.stripTrailingZeros().toPlainString()
                    + " × " + sampleQty + " 件 → " + sample.stripTrailingZeros().toPlainString();
        } else if (type == PlanFeeItem.AdjustmentType.ADD || type == PlanFeeItem.AdjustmentType.SUBTRACT) {
            text = (type == PlanFeeItem.AdjustmentType.ADD ? "加 " : "减 ")
                    + value.stripTrailingZeros().toPlainString() + "/件"
                    + "；示例：单价 " + unitPrice.stripTrailingZeros().toPlainString()
                    + " → " + adjusted.stripTrailingZeros().toPlainString()
                    + " × " + sampleQty + " 件 → " + sample.stripTrailingZeros().toPlainString();
        } else {
            text = "无调整；示例金额 " + sample.stripTrailingZeros().toPlainString();
        }
        return new AdjustmentPreview(probe.effectiveMultiplier(), adjusted, sample, text);
    }

    // ---------------------------------------------------------------- 方案解析与到期流转

    public enum ResolutionKind { FOUND, EXPIRED, NONE }

    /** 方案解析结果：FOUND = 生效方案；EXPIRED = 曾覆盖该客户仓但已到期（已自动流转+预警）；NONE = 从未配方案。 */
    public record PlanResolution(ResolutionKind kind, PricingPlan plan) {
    }

    /**
     * 按业务日期解析生效方案（TC-WP07-001：计费按订单日期落入的生效期取价）。
     * 业务日期已过某已审核方案止日时：该方案自动流转 EXPIRED 并落预警（TC-WP07-016 复刻修正——
     * 显示与行为一致，不再出现「状态已审核却未计费、重新计费只报未找到方案」的分裂）。
     * 深挖八十七轮 D-176-02：只读事务（如试算）内不做到期写流转——行锁/落预警
     * 在只读事务必失败回 500（跨年实证）；解析仍回 EXPIRED 供调用方明示，
     * 流转+预警留给写路径解析与到期调度补齐，异常落点不丢。
     */
    @Transactional
    public PlanResolution resolvePlan(Long tenantId, Long customerId, Long warehouseId,
                                      PricingPlan.Type type, LocalDate businessDate) {
        List<PricingPlan> plans = planRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndType(tenantId, customerId, warehouseId, type);
        PricingPlan expiredCandidate = null;
        for (PricingPlan plan : plans) {
            if (plan.getStatus() == PricingPlan.Status.APPROVED && plan.covers(businessDate)) {
                return new PlanResolution(ResolutionKind.FOUND, plan);
            }
            if (plan.getStatus() == PricingPlan.Status.APPROVED
                    && !businessDate.isBefore(plan.getValidFrom()) && businessDate.isAfter(plan.getValidTo())) {
                expiredCandidate = plan;
            }
            if (plan.getStatus() == PricingPlan.Status.EXPIRED
                    && !businessDate.isBefore(plan.getValidFrom()) && businessDate.isAfter(plan.getValidTo())
                    && expiredCandidate == null) {
                expiredCandidate = plan;
            }
        }
        if (expiredCandidate != null) {
            if (expiredCandidate.getStatus() == PricingPlan.Status.APPROVED
                    && !TransactionSynchronizationManager
                            .isCurrentTransactionReadOnly()) {
                markExpired(tenantId, expiredCandidate);
            }
            return new PlanResolution(ResolutionKind.EXPIRED, expiredCandidate);
        }
        return new PlanResolution(ResolutionKind.NONE, null);
    }

    /** 到期批量流转（定时任务入口）：已审核且止日已过的方案 → EXPIRED + 预警事件。返回流转条数。 */
    @Transactional
    public int expirePlans(Long tenantId, LocalDate today, String operator) {
        int count = 0;
        for (PricingPlan plan : planRepository.findByTenantIdAndStatus(tenantId, PricingPlan.Status.APPROVED)) {
            if (plan.getValidTo().isBefore(today) && markExpired(tenantId, plan)) {
                count++;
            }
        }
        return count;
    }

    /**
     * 深挖十四轮：行锁复检后流转——调度双跑/与 resolvePlan 并发时只流转一次、
     * 只落一条 PLAN_EXPIRED 预警（此前无锁双跑计数与预警双落，红测实证）。
     * 返回本次是否实际流转。
     */
    private boolean markExpired(Long tenantId, PricingPlan candidate) {
        PricingPlan plan = planRepository.findByTenantIdAndIdLocked(tenantId, candidate.getId())
                .orElse(candidate);
        if (plan.getStatus() != PricingPlan.Status.APPROVED) {
            return false;
        }
        plan.setStatus(PricingPlan.Status.EXPIRED);
        plan.setUpdatedBy("system");
        planRepository.save(plan);
        warningEventService.record(tenantId, "PLAN_EXPIRED", plan.getCustomerId(),
                "报价方案「" + plan.getName() + "」（" + plan.getCode() + "）已于 " + plan.getValidTo()
                        + " 到期，状态自动转为已过期；到期后业务费用单将不计费，请及时续签方案");
        return true;
    }

    private void assertNoOverlap(Long tenantId, PricingPlan candidate, Long excludePlanId) {
        List<PricingPlan> existing = planRepository.findByTenantIdAndCustomerIdAndWarehouseIdAndType(
                tenantId, candidate.getCustomerId(), candidate.getWarehouseId(), candidate.getType());
        for (PricingPlan other : existing) {
            if (other.getStatus() == PricingPlan.Status.DISCARDED) {
                continue;
            }
            if (excludePlanId != null && excludePlanId.equals(other.getId())) {
                continue;
            }
            boolean overlaps = !candidate.getValidFrom().isAfter(other.getValidTo())
                    && !other.getValidFrom().isAfter(candidate.getValidTo());
            if (overlaps) {
                throw new BizException(ErrorCode.PLAN_OVERLAP,
                        "客户 " + candidate.getCustomerId() + " 在仓库 " + candidate.getWarehouseId()
                                + " 的时段 " + candidate.getValidFrom() + "~" + candidate.getValidTo()
                                + " 已存在" + candidate.getType() + "方案「" + other.getName() + "」（"
                                + other.getValidFrom() + "~" + other.getValidTo()
                                + "）：同客户同仓同时段只允许一份同类型总报价方案（规格 §7.1）");
            }
        }
    }
}
