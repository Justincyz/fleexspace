package com.fleexspace.billing.service;

import com.fleexspace.inbound.domain.InboundBox;
import com.fleexspace.inbound.domain.InboundLine;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.ReturnLine;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.InboundBoxRepository;
import com.fleexspace.inbound.service.InboundFeeCalculator;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.outbound.domain.OutboundLine;
import com.fleexspace.outbound.domain.OutboundParcel;
import com.fleexspace.outbound.service.OutboundFeeCalculator;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 计费事实构建（单据 → FeeFacts）：引擎只读事实，事实的组装集中在此——
 * 重量/尺寸取产品实测值优先（新品维护后的实测口径，WP-04/WP-05 既定）；箱重由箱内产品重量 × 件数推导；
 * 业务日期按仓库时区取当日（与 WP-04 批次号的仓库时区口径一致）。
 */
@Component
public class BillingFactsFactory {

    private final ProductRepository productRepository;
    private final WarehouseRepository warehouseRepository;
    private final InboundBoxRepository inboundBoxRepository;

    public BillingFactsFactory(ProductRepository productRepository,
                               WarehouseRepository warehouseRepository,
                               InboundBoxRepository inboundBoxRepository) {
        this.productRepository = productRepository;
        this.warehouseRepository = warehouseRepository;
        this.inboundBoxRepository = inboundBoxRepository;
    }

    public LocalDate businessDate(Long tenantId, Long warehouseId) {
        Warehouse warehouse = warehouseRepository.findByTenantIdAndId(tenantId, warehouseId).orElse(null);
        ZoneId zone = warehouse != null && warehouse.getTimezone() != null
                ? ZoneId.of(warehouse.getTimezone()) : ZoneId.of("UTC");
        return LocalDate.now(zone);
    }

    /** 入库事实：qty/种数/重量按计费基数（主单=实收、补收单=补收件数）；箱数与箱重按到仓箱明细。 */
    public FeeFacts forInbound(Long tenantId, InboundOrder order, List<InboundFeeCalculator.QtyBasis> basis) {
        Map<Long, Product> products = loadProducts(tenantId, basis.stream().map(InboundFeeCalculator.QtyBasis::productId).toList());
        int qty = 0;
        BigDecimal actualWeightKg = BigDecimal.ZERO;
        BigDecimal totalVolumeCm3 = BigDecimal.ZERO;
        BigDecimal maxSkuWeightKg = null;
        for (InboundFeeCalculator.QtyBasis b : basis) {
            if (b.qty() <= 0) {
                continue;
            }
            qty += b.qty();
            Product product = products.get(b.productId());
            if (product == null) {
                continue;
            }
            BigDecimal unitWeight = unitWeightKg(product);
            actualWeightKg = actualWeightKg.add(unitWeight.multiply(BigDecimal.valueOf(b.qty())));
            totalVolumeCm3 = totalVolumeCm3.add(unitVolumeCm3(product).multiply(BigDecimal.valueOf(b.qty())));
            if (maxSkuWeightKg == null || unitWeight.compareTo(maxSkuWeightKg) > 0) {
                maxSkuWeightKg = unitWeight;
            }
        }
        List<InboundBox> boxes = inboundBoxRepository.findByTenantIdAndInboundOrderId(tenantId, order.getId());
        List<BigDecimal> boxWeightsLb = new ArrayList<>();
        for (InboundBox box : boxes) {
            Product product = box.getProductId() == null ? null
                    : productRepository.findByTenantIdAndId(tenantId, box.getProductId()).orElse(null);
            BigDecimal boxKg = product == null ? BigDecimal.ZERO
                    : unitWeightKg(product).multiply(BigDecimal.valueOf(box.getQty()));
            boxWeightsLb.add(FeeFacts.kgToLb(boxKg));
        }
        return FeeFacts.builder()
                .customerId(order.getCustomerId())
                .warehouseId(order.getWarehouseId())
                .businessDate(businessDate(tenantId, order.getWarehouseId()))
                .qty(qty)
                .boxQty(boxes.size())
                .boxWeightsLb(boxWeightsLb)
                .skuKindCount((int) basis.stream().filter(b -> b.qty() > 0)
                        .map(InboundFeeCalculator.QtyBasis::productId).distinct().count())
                .actualWeightKg(actualWeightKg)
                .totalVolumeCm3(totalVolumeCm3)
                .maxSkuWeightKg(maxSkuWeightKg)
                .arrivalType(order.getArrivalType() == null ? null : order.getArrivalType().name())
                .loadingType(order.getLoadingType() == null ? null : order.getLoadingType().name())
                .build();
    }

    /** 入库事实（按已落库行重建，供费用单成本侧增强时复用）。 */
    public FeeFacts forInboundLines(Long tenantId, InboundOrder order, List<InboundLine> lines) {
        List<InboundFeeCalculator.QtyBasis> basis = lines.stream()
                .map(l -> new InboundFeeCalculator.QtyBasis(l.getProductId(), l.getReceivedQty()))
                .toList();
        return forInbound(tenantId, order, basis);
    }

    /** 出库事实：件数取确认量（截断后口径）；实重优先取包裹称重，其次按产品重量推导。 */
    public FeeFacts forOutbound(Long tenantId, OutboundFeeCalculator.FeeContext context) {
        var order = context.order();
        Map<Long, Product> products = loadProducts(tenantId,
                context.lines().stream().map(OutboundLine::getProductId).toList());
        int qty = 0;
        BigDecimal linesWeightKg = BigDecimal.ZERO;
        BigDecimal linesVolumeCm3 = BigDecimal.ZERO;
        BigDecimal maxSkuWeightKg = null;
        for (OutboundLine line : context.lines()) {
            int lineQty = line.getConfirmedQty() > 0 ? line.getConfirmedQty() : line.getRequestedQty();
            qty += lineQty;
            Product product = products.get(line.getProductId());
            if (product == null) {
                continue;
            }
            BigDecimal unitWeight = unitWeightKg(product);
            linesWeightKg = linesWeightKg.add(unitWeight.multiply(BigDecimal.valueOf(lineQty)));
            linesVolumeCm3 = linesVolumeCm3.add(unitVolumeCm3(product).multiply(BigDecimal.valueOf(lineQty)));
            if (maxSkuWeightKg == null || unitWeight.compareTo(maxSkuWeightKg) > 0) {
                maxSkuWeightKg = unitWeight;
            }
        }
        BigDecimal parcelWeightKg = BigDecimal.ZERO;
        BigDecimal parcelVolumeCm3 = BigDecimal.ZERO;
        boolean hasParcelFacts = false;
        for (OutboundParcel parcel : context.parcels()) {
            if (parcel.getStatus() == OutboundParcel.Status.REMOVED) {
                continue;
            }
            hasParcelFacts = true;
            if (parcel.getWeightKg() != null) {
                parcelWeightKg = parcelWeightKg.add(parcel.getWeightKg());
            }
            if (parcel.getLengthCm() != null && parcel.getWidthCm() != null && parcel.getHeightCm() != null) {
                parcelVolumeCm3 = parcelVolumeCm3.add(
                        parcel.getLengthCm().multiply(parcel.getWidthCm()).multiply(parcel.getHeightCm()));
            }
        }
        return FeeFacts.builder()
                .customerId(order.getCustomerId())
                .warehouseId(order.getWarehouseId())
                .businessDate(businessDate(tenantId, order.getWarehouseId()))
                .channelCode(order.getChannelCode())
                .channelType(order.getChannelType() == null ? null : order.getChannelType().name())
                .qty(qty)
                .skuKindCount((int) context.lines().stream().map(OutboundLine::getProductId).distinct().count())
                .actualWeightKg(hasParcelFacts && parcelWeightKg.signum() > 0 ? parcelWeightKg : linesWeightKg)
                .totalVolumeCm3(hasParcelFacts && parcelVolumeCm3.signum() > 0 ? parcelVolumeCm3 : linesVolumeCm3)
                .maxSkuWeightKg(maxSkuWeightKg)
                .build();
    }

    /**
     * 出库物流费事实（WP-08）：逐包裹组装——包裹称重/尺寸优先（出库完成时点的实测口径），
     * 无包裹事实时以行推导总量合成单包裹（与 FeeFacts 的兜底口径一致）；
     * 目的地与地址类型取订单字段（地址类型是区分型附加费的来源，TC-WP08-024）。
     */
    public com.fleexspace.billing.freight.service.FreightFacts freightFactsForOutbound(
            Long tenantId, OutboundFeeCalculator.FeeContext context) {
        var order = context.order();
        FeeFacts opFacts = forOutbound(tenantId, context);
        List<com.fleexspace.billing.freight.service.FreightFacts.Parcel> parcels = new ArrayList<>();
        for (OutboundParcel parcel : context.parcels()) {
            if (parcel.getStatus() == OutboundParcel.Status.REMOVED) {
                continue;
            }
            BigDecimal volume = parcel.getLengthCm() != null && parcel.getWidthCm() != null && parcel.getHeightCm() != null
                    ? parcel.getLengthCm().multiply(parcel.getWidthCm()).multiply(parcel.getHeightCm())
                    : null;
            parcels.add(new com.fleexspace.billing.freight.service.FreightFacts.Parcel(
                    parcel.getWeightKg(), volume));
        }
        if (parcels.isEmpty()
                || parcels.stream().allMatch(p -> p.actualWeightKg().signum() == 0 && p.volumeCm3().signum() == 0)) {
            parcels = List.of(new com.fleexspace.billing.freight.service.FreightFacts.Parcel(
                    opFacts.actualWeightKg(), opFacts.totalVolumeCm3()));
        }
        return com.fleexspace.billing.freight.service.FreightFacts.builder()
                .customerId(order.getCustomerId())
                .warehouseId(order.getWarehouseId())
                .businessDate(opFacts.businessDate())
                .channelCode(order.getChannelCode())
                .destinationZip(order.getRecipientZip())
                .destinationCountry(order.getRecipientCountry())
                .destinationState(order.getRecipientState())
                .addressType(order.getAddressType() == null ? null
                        : com.fleexspace.billing.freight.service.FreightFacts.AddressType
                                .valueOf(order.getAddressType().name()))
                .parcels(parcels)
                .pieceQty(opFacts.qty())
                .build();
    }

    /**
     * 退件事实：计费量 = 清点件数（正品+次品）。
     * 换标口径（TC-WP07-012/013）：实际换标件数与换标作业记录是条件费用的触发凭证——
     * 当前单据模型尚无换标作业记录落点，事实层如实给 0 / false（无凭证不计费），
     * 待作业记录落点（WP-10 工作站）接入后由此处回填，引擎口径不变。
     */
    public FeeFacts forReturn(Long tenantId, ReturnOrder order, List<ReturnLine> lines) {
        int counted = 0;
        for (ReturnLine line : lines) {
            counted += line.getCountedGoodQty() + line.getCountedDefectiveQty();
        }
        return FeeFacts.builder()
                .customerId(order.getCustomerId())
                .warehouseId(order.getWarehouseId())
                .businessDate(businessDate(tenantId, order.getWarehouseId()))
                .qty(counted)
                .countedQty(counted)
                .relabelQty(0)
                .hasRelabelWork(false)
                .build();
    }

    private Map<Long, Product> loadProducts(Long tenantId, List<Long> productIds) {
        Map<Long, Product> map = new HashMap<>();
        for (Long id : productIds) {
            if (id != null && !map.containsKey(id)) {
                productRepository.findByTenantIdAndId(tenantId, id).ifPresent(p -> map.put(id, p));
            }
        }
        return map;
    }

    /** 产品单件重量（实测优先）。 */
    static BigDecimal unitWeightKg(Product product) {
        BigDecimal w = product.getMeasuredWeightKg() != null ? product.getMeasuredWeightKg() : product.getWeightKg();
        return w == null ? BigDecimal.ZERO : w;
    }

    /** 产品单件体积 cm³（实测尺寸优先）。 */
    static BigDecimal unitVolumeCm3(Product product) {
        BigDecimal l = product.getMeasuredLengthCm() != null ? product.getMeasuredLengthCm() : product.getLengthCm();
        BigDecimal w = product.getMeasuredWidthCm() != null ? product.getMeasuredWidthCm() : product.getWidthCm();
        BigDecimal h = product.getMeasuredHeightCm() != null ? product.getMeasuredHeightCm() : product.getHeightCm();
        if (l == null || w == null || h == null) {
            return BigDecimal.ZERO;
        }
        return l.multiply(w).multiply(h);
    }
}
