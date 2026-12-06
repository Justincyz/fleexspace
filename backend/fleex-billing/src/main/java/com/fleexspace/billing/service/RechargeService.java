package com.fleexspace.billing.service;

import com.fleexspace.billing.domain.BalanceFlow;
import com.fleexspace.billing.domain.RechargeOrder;
import com.fleexspace.billing.repo.RechargeOrderRepository;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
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

    public RechargeService(RechargeOrderRepository rechargeRepository, BalanceLedgerService ledgerService) {
        this.rechargeRepository = rechargeRepository;
        this.ledgerService = ledgerService;
    }

    @Transactional
    public RechargeOrder submit(Long tenantId, Long customerId, String currency, BigDecimal amount,
                                String serialNo, String voucherRef, String operator) {
        if (currency == null || currency.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "充值币种必选");
        }
        if (amount == null || amount.signum() <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "充值金额必须为正");
        }
        RechargeOrder order = new RechargeOrder();
        order.setTenantId(tenantId);
        order.setDocNo("RC" + LocalDateTime.now().format(TS)
                + String.format("%04d", (int) (Math.random() * 10000)));
        order.setCustomerId(customerId);
        order.setCurrency(currency);
        order.setAmount(amount.setScale(4, RoundingMode.HALF_UP));
        order.setSerialNo(serialNo);
        order.setVoucherRef(voucherRef);
        order.setStatus(RechargeOrder.Status.PENDING);
        order.setCreatedBy(operator);
        order.setUpdatedBy(operator);
        return rechargeRepository.save(order);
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
            order.setAmount(amount.setScale(4, RoundingMode.HALF_UP));
        }
        if (serialNo != null) {
            order.setSerialNo(serialNo);
        }
        order.setUpdatedBy(operator);
        return rechargeRepository.save(order);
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
        return rechargeRepository.save(order);
    }

    @Transactional(readOnly = true)
    public List<RechargeOrder> listForCustomer(Long tenantId, Long customerId) {
        return rechargeRepository.findByTenantIdAndCustomerIdOrderByIdAsc(tenantId, customerId);
    }

    @Transactional(readOnly = true)
    public List<RechargeOrder> listPending(Long tenantId) {
        return rechargeRepository.findByTenantIdAndStatusOrderByIdAsc(tenantId, RechargeOrder.Status.PENDING);
    }

    private RechargeOrder load(Long tenantId, Long rechargeId) {
        return rechargeRepository.findByTenantIdAndId(tenantId, rechargeId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "充值单不存在: " + rechargeId));
    }
}
