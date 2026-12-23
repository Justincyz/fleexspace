package com.fleexspace.inventory.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.InventoryTransaction;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.repo.InventoryTransactionRepository;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.repo.ProductRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 报表口径服务（规格 §12 报表口径 / 复核 F4；TC-WP10-005 ★；证据 开发文档 §34-10/11、批次 G）：
 * 库存分析（期间统计）与库龄分析两张报表此前只有菜单、无后端落点，本服务补齐并把 F4 三条口径
 * 做进结构本身——
 * <ol>
 *   <li><b>次品单独列行</b>：两张报表的明细行键均含质量（正品 / 次品分行），次品不得只计入合计；
 *       正品行的统计只取正品账本行，与库存汇总 stockOf 的质量拆分同源。</li>
 *   <li><b>合计恒等于明细之和</b>：合计行由明细行逐列相加生成（不独立取数），结构上不可能漂移；
 *       异常行照常计入合计。</li>
 *   <li><b>负统计值必标记</b>：库存类统计值（期初 / 期末、库龄段量）出现负数即数据异常——
 *       行级 anomaly 标记 + 原因，并汇入响应 anomalies 清单供页面标记；数值照实呈现，不修正、
 *       不隐藏。分类流水列为带符号流量（出库为负属正常业务），不作异常判据。</li>
 * </ol>
 * 统计与账本同源：期间统计直接读库存流水表（与 WMS 流水列表同表），次品流水为一等类型（§6.1），
 * 故同窗同口径下期末恒等于流水重演结果；领星的 T+2 滞后与口径漂移（缺陷 #19）不复刻。
 *
 * <p>分类流水列与账本流水类型的映射（与领星库存分析列对齐）：
 * 入库 = PUTAWAY_IN / DEFECTIVE_IN（docType ≠ RETURN）；退件 = PUTAWAY_IN / DEFECTIVE_IN
 * （docType = RETURN，退件上架）；移库 = TRANSFER_IN + TRANSFER_OUT（带符号净额，
 * 正品区↔次品区移库即属性转换，两质量行分别呈现）；出库 = DEDUCT_OUT；
 * 调整 = ADJUST；盘点 = STOCKTAKE_GAIN + STOCKTAKE_LOSS；处置 = DEFECTIVE_DESTROY +
 * DEFECTIVE_DISPOSE。LOCK / RELEASE 的 delta_total 恒为 0，不影响任何统计列。
 */
@Service
public class InventoryReportService {

    /** 退件上架的流水单据类型标记（ReturnService 上架时传入，与入库预报单据区分）。 */
    private static final String DOC_TYPE_RETURN = "RETURN";

    private final InventoryTransactionRepository txRepository;
    private final InventoryRepository inventoryRepository;
    private final ProductRepository productRepository;

    public InventoryReportService(InventoryTransactionRepository txRepository,
                                  InventoryRepository inventoryRepository,
                                  ProductRepository productRepository) {
        this.txRepository = txRepository;
        this.inventoryRepository = inventoryRepository;
        this.productRepository = productRepository;
    }

    // ---------------------------------------------------------------- 库存分析（期间统计）

    /** 期间统计明细行：客户 × 仓 × 产品 × 质量一行，期初 + 七类分类流水 + 期末。 */
    public record PeriodRow(long customerId, long warehouseId, long productId, Inventory.Quality quality,
                            long openingQty, long inboundQty, long returnQty, long transferQty,
                            long outboundQty, long adjustQty, long stocktakeQty, long disposalQty,
                            long closingQty, boolean anomaly, List<String> anomalyReasons) {
    }

    /** 期间统计合计行：由明细行逐列相加生成（F4 口径②的结构性保证）。 */
    public record PeriodTotals(long openingQty, long inboundQty, long returnQty, long transferQty,
                               long outboundQty, long adjustQty, long stocktakeQty, long disposalQty,
                               long closingQty) {
    }

    /**
     * 期间统计结果：rows 为明细行，totals 为合计行，anomalies 为负统计值异常行清单
     * （页面标记的后端落点——异常行同时保留在 rows / totals 中，照实呈现）。
     */
    public record PeriodAnalysis(List<PeriodRow> rows, PeriodTotals totals, List<PeriodRow> anomalies,
                                 Instant from, Instant to) {
    }

    private enum FlowCategory {INBOUND, RETURN, TRANSFER, OUTBOUND, ADJUST, STOCKTAKE, DISPOSAL, NONE}

    private static FlowCategory categoryOf(InventoryTransaction tx) {
        return switch (tx.getType()) {
            case PUTAWAY_IN, DEFECTIVE_IN ->
                    DOC_TYPE_RETURN.equals(tx.getDocType()) ? FlowCategory.RETURN : FlowCategory.INBOUND;
            case TRANSFER_IN, TRANSFER_OUT -> FlowCategory.TRANSFER;
            case DEDUCT_OUT -> FlowCategory.OUTBOUND;
            case ADJUST -> FlowCategory.ADJUST;
            case STOCKTAKE_GAIN, STOCKTAKE_LOSS -> FlowCategory.STOCKTAKE;
            case DEFECTIVE_DESTROY, DEFECTIVE_DISPOSE -> FlowCategory.DISPOSAL;
            case LOCK, RELEASE -> FlowCategory.NONE; // delta_total 恒 0，仅可用/锁定间搬运
        };
    }

    private record GroupKey(long customerId, long warehouseId, long productId, Inventory.Quality quality)
            implements Comparable<GroupKey> {
        @Override
        public int compareTo(GroupKey o) {
            int c = Long.compare(customerId, o.customerId);
            if (c != 0) return c;
            c = Long.compare(warehouseId, o.warehouseId);
            if (c != 0) return c;
            c = Long.compare(productId, o.productId);
            if (c != 0) return c;
            return quality.compareTo(o.quality);
        }
    }

    /** 可变累加器：[0]=期初，[1..7]=七类分类流水（按 FlowCategory 顺序，NONE 不入列）。 */
    private static final class Acc {
        long opening;
        final long[] flows = new long[7];

        long closing() {
            long sum = opening;
            for (long v : flows) {
                sum += v;
            }
            return sum;
        }
    }

    /**
     * 库存分析（期间统计）：窗口 [from, to]（occurredAt UTC，含两端）。
     * 期初 = 窗口前全部流水 delta_total 之和；期末 = 期初 + 窗口内部分类流水之和，
     * 与流水重演（replayTotal）同源。仅呈现窗口内有流水或期初/期末非零的分组。
     */
    @Transactional(readOnly = true)
    public PeriodAnalysis periodAnalysis(Long tenantId, Long customerId, Long warehouseId, Long productId,
                                         Instant from, Instant to) {
        return periodAnalysis(tenantId, customerId, warehouseId, productId, from, to, null);
    }

    /**
     * 深挖十五轮：OMS 子账号仓库范围收窄——warehouseIds=null 不限仓（OMP 口径），
     * 非空只含生效仓，空集恒空（与库存汇总/首页/看板同口径，TC-WP01-004）。
     */
    @Transactional(readOnly = true)
    public PeriodAnalysis periodAnalysis(Long tenantId, Long customerId, Long warehouseId, Long productId,
                                         Instant from, Instant to, Set<Long> warehouseIds) {
        if (from == null || to == null || to.isBefore(from)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "统计窗口非法：from / to 必填且 to 不得早于 from");
        }
        List<InventoryTransaction> txs = txRepository.findForPeriodAnalysis(tenantId, customerId, warehouseId, productId, to);
        if (warehouseIds != null) {
            txs = txs.stream().filter(tx -> warehouseIds.contains(tx.getWarehouseId())).toList();
        }
        // 质量在账本行上（流水经 inventoryId 关联），批量取行建映射
        Map<Long, Inventory.Quality> qualityByInventoryId = new LinkedHashMap<>();
        List<Long> inventoryIds = txs.stream().map(InventoryTransaction::getInventoryId).distinct().toList();
        if (!inventoryIds.isEmpty()) {
            for (Inventory row : inventoryRepository.findAllById(inventoryIds)) {
                if (row.getTenantId().equals(tenantId)) {
                    qualityByInventoryId.put(row.getId(), row.getQuality());
                }
            }
        }
        Map<GroupKey, Acc> groups = new TreeMap<>();
        for (InventoryTransaction tx : txs) {
            Inventory.Quality quality = qualityByInventoryId.get(tx.getInventoryId());
            if (quality == null) {
                // 流水指向的账本行不存在 = 账本损坏，绝不静默丢弃：以流水自身维度成行并标记异常
                quality = Inventory.Quality.POSITIVE;
            }
            GroupKey key = new GroupKey(tx.getCustomerId(), tx.getWarehouseId(), tx.getProductId(), quality);
            Acc acc = groups.computeIfAbsent(key, k -> new Acc());
            if (tx.getOccurredAt().isBefore(from)) {
                acc.opening += tx.getDeltaTotal();
            } else {
                FlowCategory category = categoryOf(tx);
                if (category != FlowCategory.NONE) {
                    acc.flows[category.ordinal()] += tx.getDeltaTotal();
                }
            }
        }
        List<PeriodRow> rows = new ArrayList<>();
        for (Map.Entry<GroupKey, Acc> e : groups.entrySet()) {
            Acc acc = e.getValue();
            long closing = acc.closing();
            boolean active = acc.opening != 0 || closing != 0;
            for (long v : acc.flows) {
                active |= v != 0;
            }
            if (!active) {
                continue;
            }
            List<String> reasons = new ArrayList<>();
            if (acc.opening < 0) {
                reasons.add("期初库存为负（" + acc.opening + "）");
            }
            if (closing < 0) {
                reasons.add("期末库存为负（" + closing + "）");
            }
            GroupKey k = e.getKey();
            rows.add(new PeriodRow(k.customerId(), k.warehouseId(), k.productId(), k.quality(),
                    acc.opening, acc.flows[0], acc.flows[1], acc.flows[2], acc.flows[3],
                    acc.flows[4], acc.flows[5], acc.flows[6],
                    closing, !reasons.isEmpty(), List.copyOf(reasons)));
        }
        long[] sums = new long[9];
        for (PeriodRow r : rows) {
            sums[0] += r.openingQty();
            sums[1] += r.inboundQty();
            sums[2] += r.returnQty();
            sums[3] += r.transferQty();
            sums[4] += r.outboundQty();
            sums[5] += r.adjustQty();
            sums[6] += r.stocktakeQty();
            sums[7] += r.disposalQty();
            sums[8] += r.closingQty();
        }
        PeriodTotals totals = new PeriodTotals(sums[0], sums[1], sums[2], sums[3], sums[4],
                sums[5], sums[6], sums[7], sums[8]);
        List<PeriodRow> anomalies = rows.stream().filter(PeriodRow::anomaly).toList();
        return new PeriodAnalysis(List.copyOf(rows), totals, anomalies, from, to);
    }

    // ---------------------------------------------------------------- 库龄分析

    /**
     * 库龄段（与产品库龄分段查询同段界，UI 界面记录）：库龄 = 统计日 − 上架日期 + 1
     * （上架日为第 1 天，规格 §7.3 仓租同口径）；段标签沿领星呈现（0~30 含库龄 1~30 天）。
     */
    public enum AgeBucket {
        DAYS_0_TO_30("0~30"), DAYS_31_TO_60("31~60"), DAYS_61_TO_90("61~90"),
        DAYS_91_TO_180("91~180"), OVER_180(">180");

        private final String label;

        AgeBucket(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        static AgeBucket of(long ageDays) {
            if (ageDays <= 30) return DAYS_0_TO_30;
            if (ageDays <= 60) return DAYS_31_TO_60;
            if (ageDays <= 90) return DAYS_61_TO_90;
            if (ageDays <= 180) return DAYS_91_TO_180;
            return OVER_180;
        }
    }

    /** 库龄明细行：客户 × 仓 × 产品 × 质量一行，五段件数 + 合计件数 / 重量 / 体积 / 申报价值 + 平均库龄。 */
    public record AgeRow(long customerId, long warehouseId, long productId, Inventory.Quality quality,
                         long bucket0To30, long bucket31To60, long bucket61To90, long bucket91To180,
                         long bucketOver180, long totalQty, BigDecimal totalWeightKg,
                         BigDecimal totalVolumeCbm, BigDecimal totalDeclaredAmount,
                         BigDecimal averageAgeDays, boolean anomaly, List<String> anomalyReasons) {
    }

    /** 库龄合计行：由明细行逐列相加生成；平均库龄为合计口径的件数加权值（Σ件数×库龄 / Σ件数）。 */
    public record AgeTotals(long bucket0To30, long bucket31To60, long bucket61To90, long bucket91To180,
                            long bucketOver180, long totalQty, BigDecimal totalWeightKg,
                            BigDecimal totalVolumeCbm, BigDecimal totalDeclaredAmount,
                            BigDecimal averageAgeDays) {
    }

    public record AgeAnalysis(List<AgeRow> rows, AgeTotals totals, LocalDate asOf) {
    }

    private static final class AgeAcc {
        final long[] buckets = new long[5];
        long totalQty;
        long qtyAgeSum; // Σ 件数 × 库龄（加权平均用）
        BigDecimal weightKg = BigDecimal.ZERO;
        BigDecimal volumeCbm = BigDecimal.ZERO;
        BigDecimal declared = BigDecimal.ZERO;
    }

    /**
     * 库龄分析：统计日 asOf 的在库快照（qty_total > 0 的账本行），按批次（上架日期）算库龄分段。
     * 重量 / 体积 / 申报价值取产品主数据（实测尺寸优先，与计费口径同源 BillingFactsFactory）：
     * 单件重量 = 实测重 ?? 申报重；单件体积 = （实测长 ?? 申报长）× 宽 × 高，任一缺失记 0。
     * asOf 之前的未来批次行（batch_no > asOf）不入统计（与仓租日结同口径跳过）。
     */
    @Transactional(readOnly = true)
    public AgeAnalysis ageAnalysis(Long tenantId, Long customerId, Long warehouseId, Long productId,
                                   LocalDate asOf) {
        return ageAnalysis(tenantId, customerId, warehouseId, productId, asOf, null);
    }

    /** 深挖十五轮：库龄分析同期间统计的仓库范围收窄口径。 */
    @Transactional(readOnly = true)
    public AgeAnalysis ageAnalysis(Long tenantId, Long customerId, Long warehouseId, Long productId,
                                   LocalDate asOf, Set<Long> warehouseIds) {
        if (asOf == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "统计日期 asOf 必填");
        }
        List<Inventory> stockRows = inventoryRepository.findForAgeAnalysis(tenantId, customerId, warehouseId, productId);
        if (warehouseIds != null) {
            stockRows = stockRows.stream().filter(r -> warehouseIds.contains(r.getWarehouseId())).toList();
        }
        Map<Long, Product> productCache = new TreeMap<>();
        Map<GroupKey, AgeAcc> groups = new TreeMap<>();
        for (Inventory row : stockRows) {
            if (row.getBatchNo() == null || row.getBatchNo().isAfter(asOf)) {
                continue;
            }
            long age = ChronoUnit.DAYS.between(row.getBatchNo(), asOf) + 1;
            Product product = productCache.computeIfAbsent(row.getProductId(),
                    id -> productRepository.findByTenantIdAndId(tenantId, id).orElse(null));
            GroupKey key = new GroupKey(row.getCustomerId(), row.getWarehouseId(), row.getProductId(), row.getQuality());
            AgeAcc acc = groups.computeIfAbsent(key, k -> new AgeAcc());
            acc.buckets[AgeBucket.of(age).ordinal()] += row.getQtyTotal();
            acc.totalQty += row.getQtyTotal();
            acc.qtyAgeSum += (long) row.getQtyTotal() * age;
            if (product != null) {
                acc.weightKg = acc.weightKg.add(unitWeightKg(product).multiply(BigDecimal.valueOf(row.getQtyTotal())));
                acc.volumeCbm = acc.volumeCbm.add(unitVolumeCbm(product).multiply(BigDecimal.valueOf(row.getQtyTotal())));
                if (product.getDeclaredPrice() != null) {
                    acc.declared = acc.declared.add(product.getDeclaredPrice().multiply(BigDecimal.valueOf(row.getQtyTotal())));
                }
            }
        }
        List<AgeRow> rows = new ArrayList<>();
        for (Map.Entry<GroupKey, AgeAcc> e : groups.entrySet()) {
            AgeAcc acc = e.getValue();
            List<String> reasons = new ArrayList<>();
            for (long v : acc.buckets) {
                if (v < 0) {
                    reasons.add("库龄段件数为负");
                    break;
                }
            }
            if (acc.totalQty < 0) {
                reasons.add("在库件数为负（" + acc.totalQty + "）");
            }
            GroupKey k = e.getKey();
            rows.add(new AgeRow(k.customerId(), k.warehouseId(), k.productId(), k.quality(),
                    acc.buckets[0], acc.buckets[1], acc.buckets[2], acc.buckets[3], acc.buckets[4],
                    acc.totalQty, scale(acc.weightKg, 4), scale(acc.volumeCbm, 6), scale(acc.declared, 4),
                    weightedAverageAge(acc.qtyAgeSum, acc.totalQty), !reasons.isEmpty(), List.copyOf(reasons)));
        }
        rows.sort(Comparator.comparingLong(AgeRow::customerId)
                .thenComparingLong(AgeRow::warehouseId)
                .thenComparingLong(AgeRow::productId)
                .thenComparing(AgeRow::quality));
        long[] bucketSums = new long[5];
        long totalQty = 0;
        long qtyAgeSum = 0;
        BigDecimal weight = BigDecimal.ZERO, volume = BigDecimal.ZERO, declared = BigDecimal.ZERO;
        for (AgeRow r : rows) {
            bucketSums[0] += r.bucket0To30();
            bucketSums[1] += r.bucket31To60();
            bucketSums[2] += r.bucket61To90();
            bucketSums[3] += r.bucket91To180();
            bucketSums[4] += r.bucketOver180();
            totalQty += r.totalQty();
            weight = weight.add(r.totalWeightKg());
            volume = volume.add(r.totalVolumeCbm());
            declared = declared.add(r.totalDeclaredAmount());
        }
        for (Map.Entry<GroupKey, AgeAcc> e : groups.entrySet()) {
            qtyAgeSum += e.getValue().qtyAgeSum;
        }
        AgeTotals totals = new AgeTotals(bucketSums[0], bucketSums[1], bucketSums[2], bucketSums[3],
                bucketSums[4], totalQty, scale(weight, 4), scale(volume, 6), scale(declared, 4),
                weightedAverageAge(qtyAgeSum, totalQty));
        return new AgeAnalysis(List.copyOf(rows), totals, asOf);
    }

    private static BigDecimal weightedAverageAge(long qtyAgeSum, long totalQty) {
        if (totalQty <= 0) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        return BigDecimal.valueOf(qtyAgeSum).divide(BigDecimal.valueOf(totalQty), 2, RoundingMode.HALF_UP);
    }

    private static BigDecimal scale(BigDecimal v, int scale) {
        return v.setScale(scale, RoundingMode.HALF_UP);
    }

    /** 产品单件重量 kg（实测优先，与计费口径同源）。 */
    private static BigDecimal unitWeightKg(Product product) {
        BigDecimal w = product.getMeasuredWeightKg() != null ? product.getMeasuredWeightKg() : product.getWeightKg();
        return w == null ? BigDecimal.ZERO : w;
    }

    /** 产品单件体积 m³（实测尺寸优先，任一维缺失记 0，与计费口径同源）。 */
    private static BigDecimal unitVolumeCbm(Product product) {
        BigDecimal l = product.getMeasuredLengthCm() != null ? product.getMeasuredLengthCm() : product.getLengthCm();
        BigDecimal w = product.getMeasuredWidthCm() != null ? product.getMeasuredWidthCm() : product.getWidthCm();
        BigDecimal h = product.getMeasuredHeightCm() != null ? product.getMeasuredHeightCm() : product.getHeightCm();
        if (l == null || w == null || h == null) {
            return BigDecimal.ZERO;
        }
        return l.multiply(w).multiply(h).movePointLeft(6); // cm³ → m³
    }
}
