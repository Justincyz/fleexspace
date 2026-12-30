package com.fleexspace.integration.adapters.lingxing;

import com.fleexspace.integration.adapters.lingxing.LingxingOmsClient.LingxingFee;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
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
 *
 * 深挖六十七轮（D-156-01）：费用行币种缺失（null/空白）同样
 * 直接判 mismatched 并落一条异常，绝不静默当同币种求和
 * 判 matched（拉取层 fetchFeePageResult 亦明示拒绝此类行）。
 *
 * 深挖六十八轮（D-157-01）：本地计费币种缺失（null/空白）同样
 * 直接判 mismatched 并落一条异常，绝不静默当同币种判 matched；
 * 币种两侧统一 trim+大写归一后比较（大小写/空白差异不误判）。
 *
 * 深挖六十九轮（D-158-01）：本地计费总额缺失（null）同样直接判
 * mismatched 并落一条异常，绝不抛 NPE 中断整批。对照层其余
 * null 输入面同口径：费用列表 null 明示落异常；空费用行、
 * 单号缺失行、金额缺失行（含同单部分行缺失不部分求和）各判
 * mismatched 落异常；本地查口缺失/返回 null/抛错按该单
 * mismatched 落异常；异常落点缺失不崩、落点抛错隔离计数
 * （sinkFailures，调用方据此告警补落，同 D-155-01 口径）。
 * 任一单异常绝不中断其余单对照。
 *
 * 深挖七十轮（D-159-01）：出库单号 trim 归一后再聚合/查口
 * （与币种同口径），同单带空格与不带空格行不拆单误报；
 * 拉取层 text() 同口径 trim。
 *
 * 深挖七十一轮（D-160-01）：Unicode 空白（全角空格 U+3000、
 * 不换行空格 U+00A0 等）与普通空格同口径归一——单号/币种
 * 两侧、拉取层 text() 一致（stripUnicodeWhitespace），
 * 纯 Unicode 空白视同缺失，同单不拆单误报。
 */
public class LingxingFeeReconciliationService {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(LingxingFeeReconciliationService.class);

    /** 本系统同单计费结果（聚合总额 + 币种）。 */
    public record LocalFee(BigDecimal totalAmount, String currency) {}

    public record ReconcileResult(int ordersCompared, int matched, int mismatched,
                                  int sinkFailures) {}

    private final BigDecimal tolerance;

    public LingxingFeeReconciliationService(BigDecimal tolerance) {
        this.tolerance = tolerance == null ? BigDecimal.ZERO : tolerance.abs();
    }

    public ReconcileResult reconcile(List<LingxingFee> fees,
                                     Function<String, Optional<LocalFee>> localLookup,
                                     Consumer<String> exceptionSink) {
        AtomicInteger sinkFailures = new AtomicInteger();
        Consumer<String> sink = msg -> {
            if (exceptionSink == null) {
                return;
            }
            try {
                exceptionSink.accept(msg);
            } catch (RuntimeException e) {
                // D-155-01 同口径：落点自身失败隔离计数+日志，不中断整批。
                sinkFailures.incrementAndGet();
                log.error("领星费用对照异常落点失败，须告警补落: {}", msg, e);
            }
        };
        if (fees == null) {
            sink.accept("领星费用同单对照异常：费用列表缺失（null），无法对照，须人工核对");
            return new ReconcileResult(0, 0, 0, sinkFailures.get());
        }
        Map<String, BigDecimal> totals = new LinkedHashMap<>();
        Map<String, String> currencies = new LinkedHashMap<>();
        Set<String> mixedCurrency = new LinkedHashSet<>();
        Set<String> missingCurrency = new LinkedHashSet<>();
        Set<String> missingAmount = new LinkedHashSet<>();
        int orphanRows = 0;
        for (LingxingFee fee : fees) {
            // D-159-01/D-160-01：单号 Unicode 空白归一后聚合/查口，
            // 与币种同口径；纯 Unicode 空白视同单号缺失。
            String orderNo = fee == null ? null
                    : LingxingOmsClient.stripUnicodeWhitespace(fee.outboundOrderNo());
            if (orderNo == null || orderNo.isEmpty()) {
                orphanRows++;
                sink.accept("领星费用同单对照异常：费用行出库单号缺失，无法同单对照，须人工核对");
                continue;
            }
            if (fee.amount() == null) {
                // D-158-01 同口径：金额缺失行所在单整单 mismatched，
                // 不部分求和误判 matched；异常只落一条。
                if (missingAmount.add(orderNo)) {
                    sink.accept("领星费用同单对照异常：单 " + orderNo
                            + " 费用行金额缺失，不求和对照，须人工核对");
                }
                totals.putIfAbsent(orderNo, BigDecimal.ZERO);
                continue;
            }
            totals.merge(orderNo, fee.amount(), BigDecimal::add);
            String currency = normalizeCurrency(fee.currency());
            if (currency == null || currency.isEmpty()) {
                // D-156-01：币种缺失明示落异常，不静默当同币种。
                if (missingCurrency.add(orderNo)) {
                    sink.accept("领星费用同单对照异常：单 " + orderNo
                            + " 费用行币种缺失，不求和对照，须人工核对");
                }
                continue;
            }
            String prev = currencies.putIfAbsent(orderNo, currency);
            if (prev != null && !prev.equals(currency)
                    && mixedCurrency.add(orderNo)) {
                sink.accept("领星费用同单对照异常：单 " + orderNo
                        + " 费用行币种不一致（" + prev + "/" + currency
                        + "），不跨币种求和对照，须人工核对");
            }
        }
        int matched = 0, mismatched = orphanRows;
        for (Map.Entry<String, BigDecimal> e : totals.entrySet()) {
            String orderNo = e.getKey();
            if (mixedCurrency.contains(orderNo) || missingCurrency.contains(orderNo)
                    || missingAmount.contains(orderNo)) {
                // D-155-02/D-156-01/D-158-01：币种不一致/缺失、金额缺失
                // 直接 mismatched，异常已落，不求和比较。
                mismatched++;
                continue;
            }
            BigDecimal lingxingTotal = e.getValue();
            String currency = currencies.get(orderNo);
            Optional<LocalFee> local;
            try {
                local = localLookup == null ? null : localLookup.apply(orderNo);
            } catch (RuntimeException ex) {
                mismatched++;
                sink.accept("领星费用同单对照异常：单 " + orderNo
                        + " 本系统计费查口失败（" + ex.getClass().getSimpleName()
                        + "），无法对照，须人工核对");
                continue;
            }
            if (local == null || local.isEmpty()) {
                mismatched++;
                sink.accept("领星费用同单对照差异：单 " + orderNo + " 领星费用 "
                        + lingxingTotal + " " + currency + "，本系统无对应计费，须核查是否漏计费");
                continue;
            }
            LocalFee lf = local.get();
            if (lf.totalAmount() == null) {
                // D-158-01：本地总额缺失明示落异常，不抛 NPE 中断整批。
                mismatched++;
                sink.accept("领星费用同单对照异常：单 " + orderNo
                        + " 本系统计费总额缺失，不对照判 matched，须人工核对");
                continue;
            }
            String localCurrency = normalizeCurrency(lf.currency());
            if (localCurrency == null || localCurrency.isEmpty()) {
                // D-157-01：本地币种缺失明示落异常，不静默当同币种判 matched。
                mismatched++;
                sink.accept("领星费用同单对照异常：单 " + orderNo
                        + " 本系统计费币种缺失，不对照判 matched，须人工核对");
                continue;
            }
            if (currency != null && !currency.equals(localCurrency)) {
                mismatched++;
                sink.accept("领星费用同单对照差异：单 " + orderNo + " 币种不一致（领星 "
                        + currency + " / 本系统 " + localCurrency + "），须人工核对");
                continue;
            }
            BigDecimal diff = lingxingTotal.subtract(lf.totalAmount()).abs();
            if (diff.compareTo(tolerance) > 0) {
                mismatched++;
                sink.accept("领星费用同单对照差异：单 " + orderNo + " 领星费用 "
                        + lingxingTotal + " " + currency + "，本系统计费 " + lf.totalAmount()
                        + "，差异 " + diff + " 超容差 " + tolerance);
            } else {
                matched++;
            }
        }
        return new ReconcileResult(totals.size() + orphanRows, matched, mismatched,
                sinkFailures.get());
    }

    /** 币种归一（深挖六十八/七十一轮）：Unicode 空白归一+大写，
     *  两侧统一口径；null 保持 null。 */
    static String normalizeCurrency(String currency) {
        return currency == null ? null
                : LingxingOmsClient.stripUnicodeWhitespace(currency)
                        .toUpperCase(java.util.Locale.ROOT);
    }
}
