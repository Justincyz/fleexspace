package com.fleexspace.integration.adapters.lingxing;

import com.fleexspace.integration.adapters.lingxing.LingxingOmsClient.LingxingFee;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 领星费用同单对照骨架（深挖六十五轮）：领星费用按出库单号聚合
 * （同单多费用行求和、币种须一致）后与本系统同单计费结果对照。
 * 差异超容差、本地无对应计费、币种不符一律经 exceptionSink
 * 落异常队列（调用方绑连接/责任人），绝不静默放过——
 * 守「异常必有落点」。本地计费查口由装配层注入（费用单据聚合），
 * 本骨架不直连计费表；真实费用字段/路径待实操账号核实登记。
 *
 * 深挖六十六轮（D-155-02）：同单费用行币种不一致直接判
 * mismatched 并落一条异常，不跨币种求和与本地总额比较
 * （旧口径误求和可误判 matched）。
 */
public class LingxingFeeReconciliationService {

    /** 本系统同单计费结果（聚合总额 + 币种）。 */
    public record LocalFee(BigDecimal totalAmount, String currency) {}

    public record ReconcileResult(int ordersCompared, int matched, int mismatched) {}

    private final BigDecimal tolerance;

    public LingxingFeeReconciliationService(BigDecimal tolerance) {
        this.tolerance = tolerance == null ? BigDecimal.ZERO : tolerance.abs();
    }

    public ReconcileResult reconcile(List<LingxingFee> fees,
                                     Function<String, Optional<LocalFee>> localLookup,
                                     Consumer<String> exceptionSink) {
        Map<String, BigDecimal> totals = new LinkedHashMap<>();
        Map<String, String> currencies = new LinkedHashMap<>();
        java.util.Set<String> mixedCurrency = new java.util.LinkedHashSet<>();
        for (LingxingFee fee : fees) {
            String orderNo = fee.outboundOrderNo();
            totals.merge(orderNo, fee.amount(), BigDecimal::add);
            String prev = currencies.putIfAbsent(orderNo, fee.currency());
            if (prev != null && fee.currency() != null && !prev.equals(fee.currency())
                    && mixedCurrency.add(orderNo)) {
                exceptionSink.accept("领星费用同单对照异常：单 " + orderNo
                        + " 费用行币种不一致（" + prev + "/" + fee.currency()
                        + "），不跨币种求和对照，须人工核对");
            }
        }
        int matched = 0, mismatched = 0;
        for (Map.Entry<String, BigDecimal> e : totals.entrySet()) {
            String orderNo = e.getKey();
            if (mixedCurrency.contains(orderNo)) {
                // D-155-02：币种不一致直接 mismatched，异常已落，不求和比较。
                mismatched++;
                continue;
            }
            BigDecimal lingxingTotal = e.getValue();
            String currency = currencies.get(orderNo);
            Optional<LocalFee> local = localLookup.apply(orderNo);
            if (local.isEmpty()) {
                mismatched++;
                exceptionSink.accept("领星费用同单对照差异：单 " + orderNo + " 领星费用 "
                        + lingxingTotal + " " + currency + "，本系统无对应计费，须核查是否漏计费");
                continue;
            }
            LocalFee lf = local.get();
            if (currency != null && lf.currency() != null && !currency.equals(lf.currency())) {
                mismatched++;
                exceptionSink.accept("领星费用同单对照差异：单 " + orderNo + " 币种不一致（领星 "
                        + currency + " / 本系统 " + lf.currency() + "），须人工核对");
                continue;
            }
            BigDecimal diff = lingxingTotal.subtract(lf.totalAmount()).abs();
            if (diff.compareTo(tolerance) > 0) {
                mismatched++;
                exceptionSink.accept("领星费用同单对照差异：单 " + orderNo + " 领星费用 "
                        + lingxingTotal + " " + currency + "，本系统计费 " + lf.totalAmount()
                        + "，差异 " + diff + " 超容差 " + tolerance);
            } else {
                matched++;
            }
        }
        return new ReconcileResult(totals.size(), matched, mismatched);
    }
}
