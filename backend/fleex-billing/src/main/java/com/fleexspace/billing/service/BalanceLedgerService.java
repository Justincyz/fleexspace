package com.fleexspace.billing.service;

import com.fleexspace.common.domain.CurrencyCodes;

import com.fleexspace.billing.domain.BalanceFlow;
import com.fleexspace.billing.repo.BalanceFlowRepository;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.repo.CustomerRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

/**
 * 余额过账台账（WP-09）：客户余额的一切变动只经本服务落账——同步更新余额 + 写资金流水
 * （逐笔 balanceAfter，链条可复算）+ 触发余额预警评估。OMS 资金流水与 OMP 逐项一致
 * 靠同读 bl_balance_flow 一张表实现（TC-WP09-013），不存在第二套口径。
 * 过账时点口径：费用金额在费用单「已计费」时过账（批次 H02 证据：无账单参与时余额已动）；
 * 手动调整金额在费用单「出账」（账单生成）时才合并过账（批次 I 证据，TC-WP09-008）。
 */
@Service
public class BalanceLedgerService {

    private final CustomerRepository customerRepository;
    private final BalanceFlowRepository flowRepository;
    private final BalanceWarningService warningService;

    public BalanceLedgerService(CustomerRepository customerRepository,
                                BalanceFlowRepository flowRepository,
                                BalanceWarningService warningService) {
        this.customerRepository = customerRepository;
        this.flowRepository = flowRepository;
        this.warningService = warningService;
    }

    /** 通用过账：delta 带符号（扣费负、入账正）；0 金额不落流水。返回变动后余额。 */
    @Transactional
    public BigDecimal post(Long tenantId, Long customerId, String currency, BalanceFlow.Type type,
                           BigDecimal delta, String refType, Long refId, String refDocNo,
                           String note, String operator) {
        currency = CurrencyCodes.normalize(currency);
        Customer customer = customerRepository.findByTenantIdAndIdForUpdate(tenantId, customerId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "客户不存在: " + customerId));
        BigDecimal after = customer.getBalances().getOrDefault(currency, BigDecimal.ZERO).add(delta);
        if (delta.signum() != 0) {
            customer.getBalances().put(currency, after);
            customer.setUpdatedBy(operator);
            customerRepository.save(customer);
            BalanceFlow flow = new BalanceFlow();
            flow.setTenantId(tenantId);
            flow.setCustomerId(customerId);
            flow.setCurrency(currency);
            flow.setType(type);
            flow.setAmount(delta);
            flow.setBalanceAfter(after);
            flow.setRefType(refType);
            flow.setRefId(refId);
            flow.setRefDocNo(refDocNo);
            flow.setNote(note);
            flow.setCreatedBy(operator);
            flow.setUpdatedBy(operator);
            flowRepository.save(flow);
        }
        warningService.evaluate(tenantId, customerId);
        return after;
    }

    /**
     * 费用单计费过账：金额 = −结算金额，在费用单转已计费时调用。
     * 幂等：同一费用单号已有 FEE_CHARGE 流水时跳过（防增强/重算路径重复过账）。
     */
    @Transactional
    public void postFeeCharge(Long tenantId, FeeDocument doc, String operator) {
        if (doc.getSettlementAmount() == null || doc.getCurrency() == null) {
            return;
        }
        if (doc.getId() == null) {
            // 防复发守卫：未落库单据过账会写出 refId 为空的 FEE_CHARGE 流水；
            // 调用方须先保存费用单再过账（仓租/重算/增强三路径均已如此）。
            throw new IllegalStateException("费用单未落库不得过账（refId 将为空）: " + doc.getDocNo());
        }
        // 深挖六轮：先锁客户行再查流水存在性——否则两事务同过 exists 检查后
        // 在 post() 内串行双扣（客户行锁只串行化余额写，拦不住第二次过账）。
        customerRepository.findByTenantIdAndIdForUpdate(tenantId, doc.getCustomerId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "客户不存在: " + doc.getCustomerId()));
        if (flowRepository.existsByTenantIdAndTypeAndRefDocNo(
                tenantId, BalanceFlow.Type.FEE_CHARGE, doc.getDocNo())) {
            return;
        }
        post(tenantId, doc.getCustomerId(), doc.getCurrency(), BalanceFlow.Type.FEE_CHARGE,
                doc.getSettlementAmount().negate(), "FEE_DOCUMENT", doc.getId(), doc.getDocNo(),
                "费用单计费过账（" + doc.getSourceType() + "）", operator);
    }

    /** 客户资金流水全量（按落账顺序；OMS 与 OMP 同一方法同一数据，TC-WP09-013）。 */
    @Transactional(readOnly = true)
    public List<BalanceFlow> flowsForCustomer(Long tenantId, Long customerId) {
        return flowRepository.findByTenantIdAndCustomerIdOrderByIdAsc(tenantId, customerId);
    }

    @Transactional(readOnly = true)
    public List<BalanceFlow> flowsForCustomer(Long tenantId, Long customerId, String currency) {
        return flowRepository.findByTenantIdAndCustomerIdAndCurrencyOrderByIdAsc(tenantId, customerId,
                CurrencyCodes.normalize(currency));
    }

    public record FlowPage(List<BalanceFlow> items, long total, int page, int size) {}

    /** 资金流水分页（深挖登记销项）：size 钳制 1~200、page>=0，同其他查询面口径；OMS/OMP 同源。 */
    @Transactional(readOnly = true)
    public FlowPage pageFlows(Long tenantId, Long customerId, String currency, int page, int size) {
        int p = Math.max(0, page);
        int sz = Math.min(200, Math.max(1, size));
        Page<BalanceFlow> result = currency == null
                ? flowRepository.findByTenantIdAndCustomerIdOrderByIdAsc(tenantId, customerId, PageRequest.of(p, sz))
                : flowRepository.findByTenantIdAndCustomerIdAndCurrencyOrderByIdAsc(tenantId, customerId, CurrencyCodes.normalize(currency), PageRequest.of(p, sz));
        return new FlowPage(result.getContent(), result.getTotalElements(), p, sz);
    }

    @Transactional(readOnly = true)
    public BigDecimal balanceOf(Long tenantId, Long customerId, String currency) {
        return customerRepository.findByTenantIdAndId(tenantId, customerId)
                .map(c -> c.getBalances().getOrDefault(CurrencyCodes.normalize(currency), BigDecimal.ZERO))
                .orElse(BigDecimal.ZERO);
    }
}
