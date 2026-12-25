package com.fleexspace.billing.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 计费事实（单据侧向计费引擎交接的全部计费输入，引擎只读事实、不回查单据）：
 * 由 BillingFactsFactory 从入库/出库/退件单据构建；引擎单测可直接构造。
 * 重量双单位携带：kg 为原生口径，lb 缺省时按 1 lb = 0.45359237 kg 换算补齐。
 * 体积重不在事实层定死：携带总体积（cm³），由费用项自身的 dimDivisor 在引擎内换算（规格 §7.2/§7.4 除数在费用项/物流费级）。
 */
public record FeeFacts(
        Long customerId,
        Long warehouseId,
        LocalDate businessDate,
        String channelCode,
        String channelType,
        int qty,
        int boxQty,
        List<BigDecimal> boxWeightsLb,
        int skuKindCount,
        BigDecimal actualWeightKg,
        BigDecimal totalVolumeCm3,
        BigDecimal actualWeightLb,
        BigDecimal maxSkuWeightKg,
        BigDecimal maxSkuWeightLb,
        int relabelQty,
        int countedQty,
        int disposedQty,
        boolean hasRelabelWork,
        String arrivalType,
        String loadingType,
        Map<String, Integer> dispositionQuantities) {

    public static final BigDecimal KG_PER_LB = new BigDecimal("0.45359237");

    public FeeFacts {
        boxWeightsLb = boxWeightsLb == null ? List.of() : List.copyOf(boxWeightsLb);
        dispositionQuantities = dispositionQuantities == null ? Map.of() : Map.copyOf(dispositionQuantities);
        actualWeightKg = actualWeightKg == null ? BigDecimal.ZERO : actualWeightKg;
        if (actualWeightLb == null) {
            actualWeightLb = kgToLb(actualWeightKg);
        }
        if (maxSkuWeightKg != null && maxSkuWeightLb == null) {
            maxSkuWeightLb = kgToLb(maxSkuWeightKg);
        }
        if (maxSkuWeightLb != null && maxSkuWeightKg == null) {
            maxSkuWeightKg = maxSkuWeightLb.multiply(KG_PER_LB);
        }
    }

    /** 按计费动作标识取处置量（D0010：计费事实按处置状态发出，键 = DispositionState.billingAction）。 */
    public int dispositionQuantity(String billingAction) {
        if (billingAction == null) {
            return 0;
        }
        return dispositionQuantities.getOrDefault(billingAction, 0);
    }

    public static BigDecimal kgToLb(BigDecimal kg) {
        if (kg == null) {
            return null;
        }
        return kg.divide(KG_PER_LB, 6, RoundingMode.HALF_UP);
    }

    /** 深挖二十轮：事实重建以单据业务日覆盖（附加费窗口/燃油费率按业务日取，不随重算日漂移）。 */
    public FeeFacts withBusinessDate(LocalDate date) {
        return date == null || date.equals(businessDate) ? this
                : new FeeFacts(customerId, warehouseId, date, channelCode, channelType, qty, boxQty,
                        boxWeightsLb, skuKindCount, actualWeightKg, totalVolumeCm3, actualWeightLb,
                        maxSkuWeightKg, maxSkuWeightLb, relabelQty, countedQty, disposedQty,
                        hasRelabelWork, arrivalType, loadingType, dispositionQuantities);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private Long customerId;
        private Long warehouseId;
        private LocalDate businessDate;
        private String channelCode;
        private String channelType;
        private int qty;
        private int boxQty;
        private List<BigDecimal> boxWeightsLb = List.of();
        private int skuKindCount;
        private BigDecimal actualWeightKg = BigDecimal.ZERO;
        private BigDecimal totalVolumeCm3;
        private BigDecimal actualWeightLb;
        private BigDecimal maxSkuWeightKg;
        private BigDecimal maxSkuWeightLb;
        private int relabelQty;
        private int countedQty;
        private int disposedQty;
        private boolean hasRelabelWork;
        private String arrivalType;
        private String loadingType;
        private Map<String, Integer> dispositionQuantities = Map.of();

        public Builder customerId(Long v) { this.customerId = v; return this; }
        public Builder warehouseId(Long v) { this.warehouseId = v; return this; }
        public Builder businessDate(LocalDate v) { this.businessDate = v; return this; }
        public Builder channelCode(String v) { this.channelCode = v; return this; }
        public Builder channelType(String v) { this.channelType = v; return this; }
        public Builder qty(int v) { this.qty = v; return this; }
        public Builder boxQty(int v) { this.boxQty = v; return this; }
        public Builder boxWeightsLb(List<BigDecimal> v) { this.boxWeightsLb = v; return this; }
        public Builder skuKindCount(int v) { this.skuKindCount = v; return this; }
        public Builder actualWeightKg(BigDecimal v) { this.actualWeightKg = v; return this; }
        public Builder totalVolumeCm3(BigDecimal v) { this.totalVolumeCm3 = v; return this; }
        public Builder actualWeightLb(BigDecimal v) { this.actualWeightLb = v; return this; }
        public Builder maxSkuWeightKg(BigDecimal v) { this.maxSkuWeightKg = v; return this; }
        public Builder maxSkuWeightLb(BigDecimal v) { this.maxSkuWeightLb = v; return this; }
        public Builder relabelQty(int v) { this.relabelQty = v; return this; }
        public Builder countedQty(int v) { this.countedQty = v; return this; }
        public Builder disposedQty(int v) { this.disposedQty = v; return this; }
        public Builder hasRelabelWork(boolean v) { this.hasRelabelWork = v; return this; }
        public Builder arrivalType(String v) { this.arrivalType = v; return this; }
        public Builder loadingType(String v) { this.loadingType = v; return this; }
        public Builder dispositionQuantities(Map<String, Integer> v) { this.dispositionQuantities = v; return this; }

        public FeeFacts build() {
            return new FeeFacts(customerId, warehouseId, businessDate, channelCode, channelType,
                    qty, boxQty, boxWeightsLb, skuKindCount, actualWeightKg, totalVolumeCm3,
                    actualWeightLb, maxSkuWeightKg, maxSkuWeightLb, relabelQty, countedQty,
                    disposedQty, hasRelabelWork, arrivalType, loadingType, dispositionQuantities);
        }
    }
}
