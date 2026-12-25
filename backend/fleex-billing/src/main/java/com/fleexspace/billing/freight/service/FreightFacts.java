package com.fleexspace.billing.freight.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 物流费计费事实（单据侧向物流费引擎交接的全部输入，引擎只读事实、不回查单据）：
 * 目的地（邮编/国家/省州）、地址类型、逐包裹的实重与体积——基础运费按包裹逐个计（规格 §5.2）。
 * 地址类型是「区分商业/住宅」附加费的触发来源（规格 §7.5 复刻要求：建单/API 层必须提供，
 * 出库单 addressType 字段承载，TC-WP08-024）；保险金额是税费「保险金额」基数的输入。
 */
public record FreightFacts(
        Long customerId,
        Long warehouseId,
        LocalDate businessDate,
        String channelCode,
        String destinationZip,
        String destinationCountry,
        String destinationState,
        AddressType addressType,
        List<Parcel> parcels,
        BigDecimal insuredAmount,
        int pieceQty) {

    /** 地址类型（出库单字段同名枚举的计费侧视图）。 */
    public enum AddressType { RESIDENTIAL, COMMERCIAL }

    /** 单包裹事实：实重（kg 原生）+ 体积（cm³）；单位换算在引擎内按物流费单位制完成。 */
    public record Parcel(BigDecimal actualWeightKg, BigDecimal volumeCm3) {
        public Parcel {
            actualWeightKg = actualWeightKg == null ? BigDecimal.ZERO : actualWeightKg;
            volumeCm3 = volumeCm3 == null ? BigDecimal.ZERO : volumeCm3;
        }
    }

    public FreightFacts {
        parcels = parcels == null ? List.of() : List.copyOf(parcels);
        insuredAmount = insuredAmount == null ? BigDecimal.ZERO : insuredAmount;
    }

    /** 深挖二十轮：同 FeeFacts，物流费事实重建以单据业务日覆盖。 */
    public FreightFacts withBusinessDate(LocalDate date) {
        return date == null || date.equals(businessDate) ? this
                : new FreightFacts(customerId, warehouseId, date, channelCode, destinationZip,
                        destinationCountry, destinationState, addressType, parcels,
                        insuredAmount, pieceQty);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private Long customerId;
        private Long warehouseId;
        private LocalDate businessDate;
        private String channelCode;
        private String destinationZip;
        private String destinationCountry;
        private String destinationState;
        private AddressType addressType;
        private List<Parcel> parcels = List.of();
        private BigDecimal insuredAmount = BigDecimal.ZERO;
        private int pieceQty;

        public Builder customerId(Long v) { this.customerId = v; return this; }
        public Builder warehouseId(Long v) { this.warehouseId = v; return this; }
        public Builder businessDate(LocalDate v) { this.businessDate = v; return this; }
        public Builder channelCode(String v) { this.channelCode = v; return this; }
        public Builder destinationZip(String v) { this.destinationZip = v; return this; }
        public Builder destinationCountry(String v) { this.destinationCountry = v; return this; }
        public Builder destinationState(String v) { this.destinationState = v; return this; }
        public Builder addressType(AddressType v) { this.addressType = v; return this; }
        public Builder parcels(List<Parcel> v) { this.parcels = v; return this; }
        public Builder insuredAmount(BigDecimal v) { this.insuredAmount = v; return this; }
        public Builder pieceQty(int v) { this.pieceQty = v; return this; }

        public FreightFacts build() {
            return new FreightFacts(customerId, warehouseId, businessDate, channelCode,
                    destinationZip, destinationCountry, destinationState, addressType,
                    parcels, insuredAmount, pieceQty);
        }
    }
}
