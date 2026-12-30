package com.fleexspace.billing.service;

import com.fleexspace.common.domain.CurrencyCodes;

import com.fleexspace.billing.domain.BalanceFlow;
import com.fleexspace.billing.domain.RechargeOrder;
import com.fleexspace.billing.repo.RechargeOrderRepository;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.service.SequenceAllocator;
import com.fleexspace.platform.service.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 充值全链（规格 §5.7 / 批次 M 实测，WP-09，TC-WP09-007）：
 * OMS 提交（线下登记：金额 + 币种必选 + 流水号 + 凭证引用；OCR 回填字段在审核前可人工修正）
 * → OMP 审核：通过即入账（BalanceLedgerService 过账 + 资金流水 + 预警评估——余额恢复后
 * 预警口径随评估自然消退）；驳回不入账、无回滚动作（单据终态，客户修正后重新提交）。
 */
@Service
public class RechargeService {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final RechargeOrderRepository rechargeRepository;
    private final BalanceLedgerService ledgerService;
    private final CustomerRepository customerRepository;
    private final AuditService auditService;
    private final SequenceAllocator sequenceAllocator;

    public RechargeService(RechargeOrderRepository rechargeRepository, BalanceLedgerService ledgerService,
                           CustomerRepository customerRepository, AuditService auditService,
                           SequenceAllocator sequenceAllocator) {
        this.rechargeRepository = rechargeRepository;
        this.ledgerService = ledgerService;
        this.customerRepository = customerRepository;
        this.auditService = auditService;
        this.sequenceAllocator = sequenceAllocator;
    }

    @Transactional
    public RechargeOrder submit(Long tenantId, Long customerId, String currency, BigDecimal amount,
                                String serialNo, String voucherRef, String operator) {
        return submit(tenantId, customerId, currency, amount, serialNo, voucherRef, operator, null);
    }

    /**
     * 充值提交（深挖三轮幂等键，契约 OMS v1.0.36）：携带 Idempotency-Key 时
     * 同租户同客户同键只落一单——同载荷重复提交（双击/网络重试）回原单，
     * 同键异载荷回 DUPLICATE_CODE 409 明示、不静默改单。并发同键以客户行
     * 悲观锁串行化（同 BalanceLedgerService 过账口径），DB 部分唯一索引兜底
     * （迁移第三十六支草案）。未携带/空白键维持原口径，每次提交各落一单；
     * 审核制不变（幂等只防重复落单，不改变待审核→入账链）。
     */
    @Transactional
    public RechargeOrder submit(Long tenantId, Long customerId, String currency, BigDecimal amount,
                                String serialNo, String voucherRef, String operator,
                                String idempotencyKey) {
        currency = CurrencyCodes.normalize(currency);
        if (amount == null || amount.signum() <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "充值金额必须为正");
        }
        String key = idempotencyKey == null || idempotencyKey.isBlank()
                ? null : idempotencyKey.trim();
        if (key != null && key.length() > 128) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "Idempotency-Key 长度不得超过 128");
        }
        BigDecimal scaledAmount = amount.setScale(4, RoundingMode.HALF_UP);
        if (scaledAmount.signum() == 0) {
            // 深挖十八轮：微额舍入归零此前落 0 元待审核单，审核通过无流水无入账
            throw new BizException(ErrorCode.VALIDATION_FAILED, "充值金额舍入后为零（行级 4 位）");
        }
        if (key != null) {
            // 客户行锁串行化同客户并发提交：后到事务等前一事务提交后回查命中原单
            customerRepository.findByTenantIdAndIdForUpdate(tenantId, customerId)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "客户不存在: " + customerId));
            var existing = rechargeRepository
                    .findByTenantIdAndCustomerIdAndIdempotencyKey(tenantId, customerId, key);
            if (existing.isPresent()) {
                RechargeOrder prior = existing.get();
                boolean samePayload = prior.getCurrency().equals(currency)
                        && prior.getAmount().compareTo(scaledAmount) == 0
                        && java.util.Objects.equals(prior.getSerialNo(), serialNo)
                        && java.util.Objects.equals(prior.getVoucherRef(), voucherRef);
                if (!samePayload) {
                    throw new BizException(ErrorCode.DUPLICATE_CODE,
                            "Idempotency-Key 已用于另一笔充值提交: " + key);
                }
                return prior;
            }
        }
        RechargeOrder order = new RechargeOrder();
        order.setTenantId(tenantId);
        // 深挖五十四轮（§149 单号碰撞销项）：时间戳+4 位随机同秒并发撞唯一
        // 约束整事务 500，改序列分配（advisory 锁+计数行，同入/出库单口径）。
        order.setDocNo("RC" + LocalDateTime.now().format(TS)
                + String.format("%06d", sequenceAllocator.next(tenantId, "RECHARGE")));
        order.setCustomerId(customerId);
        order.setCurrency(currency);
        order.setAmount(scaledAmount);
        order.setSerialNo(serialNo);
        order.setVoucherRef(voucherRef);
        order.setIdempotencyKey(key);
        order.setStatus(RechargeOrder.Status.PENDING);
        order.setCreatedBy(operator);
        order.setUpdatedBy(operator);
        order = rechargeRepository.save(order);
        // 深挖十八轮审计完整性：提交侧此前无审计（审核侧有）；detail 不落银行流水号
        auditService.record(tenantId, "CUSTOMER", operator, "RECHARGE_SUBMITTED",
                "RechargeOrder", String.valueOf(order.getId()),
                "docNo=" + order.getDocNo() + " amount=" + order.getAmount()
                        + " currency=" + order.getCurrency() + " customerId=" + customerId);
        return order;
    }

    /** 审核前修正（OCR 误读改单口径）：仅待审核可改；amount/serialNo 传 null 表示不改该项。 */
    @Transactional
    public RechargeOrder correctBeforeAudit(Long tenantId, Long rechargeId, BigDecimal amount,
                                            String serialNo, String operator) {
        RechargeOrder order = load(tenantId, rechargeId);
        if (order.getStatus() != RechargeOrder.Status.PENDING) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "仅待审核充值单可修正，当前: " + order.getStatus());
        }
        if (amount != null) {
            if (amount.signum() <= 0) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "充值金额必须为正");
            }
            BigDecimal scaled = amount.setScale(4, RoundingMode.HALF_UP);
            if (scaled.signum() == 0) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "充值金额舍入后为零（行级 4 位）");
            }
            order.setAmount(scaled);
        }
        if (serialNo != null) {
            order.setSerialNo(serialNo);
        }
        order.setUpdatedBy(operator);
        order = rechargeRepository.save(order);
        // 深挖八轮审计完整性：修正/审核/驳回为资金动作，须留痕（detail 不落银行流水号）
        auditService.record(tenantId, "EMPLOYEE", operator, "RECHARGE_CORRECTED",
                "RechargeOrder", String.valueOf(order.getId()),
                "docNo=" + order.getDocNo() + " amount=" + order.getAmount()
                        + " currency=" + order.getCurrency());
        return order;
    }

    /** OMP 审核通过：入账（余额 += 金额）并落资金流水；预警随过账后评估消退。 */
    @Transactional
    public RechargeOrder approve(Long tenantId, Long rechargeId, String operator) {
        RechargeOrder order = load(tenantId, rechargeId);
        if (order.getStatus() != RechargeOrder.Status.PENDING) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "仅待审核充值单可审核通过，当前: " + order.getStatus());
        }
        order.setStatus(RechargeOrder.Status.APPROVED);
        order.setAuditedBy(operator);
        order.setUpdatedBy(operator);
        order = rechargeRepository.save(order);
        ledgerService.post(tenantId, order.getCustomerId(), order.getCurrency(),
                BalanceFlow.Type.RECHARGE_CREDIT, order.getAmount(), "RECHARGE_ORDER",
                order.getId(), order.getDocNo(), "充值审核通过入账（流水号 " + order.getSerialNo() + "）", operator);
        auditService.record(tenantId, "EMPLOYEE", operator, "RECHARGE_APPROVED",
                "RechargeOrder", String.valueOf(order.getId()),
                "docNo=" + order.getDocNo() + " amount=" + order.getAmount()
                        + " currency=" + order.getCurrency() + " customerId=" + order.getCustomerId());
        return order;
    }

    /** OMP 驳回：不入账、无回滚动作（本就未过账），单据终态。 */
    @Transactional
    public RechargeOrder reject(Long tenantId, Long rechargeId, String note, String operator) {
        RechargeOrder order = load(tenantId, rechargeId);
        if (order.getStatus() != RechargeOrder.Status.PENDING) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "仅待审核充值单可驳回，当前: " + order.getStatus());
        }
        order.setStatus(RechargeOrder.Status.REJECTED);
        order.setAuditedBy(operator);
        order.setAuditNote(note);
        order.setUpdatedBy(operator);
        order = rechargeRepository.save(order);
        auditService.record(tenantId, "EMPLOYEE", operator, "RECHARGE_REJECTED",
                "RechargeOrder", String.valueOf(order.getId()),
                "docNo=" + order.getDocNo() + " amount=" + order.getAmount()
                        + " currency=" + order.getCurrency());
        return order;
    }

    @Transactional(readOnly = true)
    public List<RechargeOrder> listForCustomer(Long tenantId, Long customerId) {
        return rechargeRepository.findByTenantIdAndCustomerIdOrderByIdAsc(tenantId, customerId);
    }

    @Transactional(readOnly = true)
    public List<RechargeOrder> listPending(Long tenantId) {
        return rechargeRepository.findByTenantIdAndStatusOrderByIdAsc(tenantId, RechargeOrder.Status.PENDING);
    }

    /** 资金动作统一行锁加载（深挖六轮）：修正/审核/驳回先锁单再查状态。 */
    private RechargeOrder load(Long tenantId, Long rechargeId) {
        return rechargeRepository.findByTenantIdAndIdForUpdate(tenantId, rechargeId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "充值单不存在: " + rechargeId));
    }
}
