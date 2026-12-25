package com.fleexspace.billing.service;

import com.fleexspace.inbound.domain.DispositionState;
import com.fleexspace.inbound.domain.InboundBox;
import com.fleexspace.inbound.domain.InboundLine;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.ReturnLine;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.DispositionStateRepository;
import com.fleexspace.inbound.repo.InboundBoxRepository;
import com.fleexspace.inbound.repo.RelabelWorkRecordRepository;
import com.fleexspace.inbound.service.DispositionStateService;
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
    private final DispositionStateRepository dispositionStateRepository;
    private final RelabelWorkRecordRepository relabelWorkRecordRepository;

    public BillingFactsFactory(ProductRepository productRepository,
                               WarehouseRepository warehouseRepository,
                               InboundBoxRepository inboundBoxRepository,
                               DispositionStateRepository dispositionStateRepository,
                               RelabelWorkRecordRepository relabelWorkRecordRepository) {
        this.productRepository = productRepository;
        this.warehouseRepository = warehouseRepository;
        this.inboundBoxRepository = inboundBoxRepository;
        this.dispositionStateRepository = dispositionStateRepository;
        this.relabelWorkRecordRepository = relabelWorkRecordRepository;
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
        // 深挖十六轮：补收补充单箱数事实为 0（补收为散件），此前取全单箱明细
        // 使按箱计费项在补充单上把主单箱数再收一遍
        boolean supplementary = basis.stream().anyMatch(InboundFeeCalculator.QtyBasis::supplementary);
        List<InboundBox> boxes = supplementary ? List.of()
                : inboundBoxRepository.findByTenantIdAndInboundOrderId(tenantId, order.getId());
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
            // 深挖二十轮：确认量如实计——分配为 0 的行此前按请求量计费（多行部分截断时多收）；
            // 建单即 confirmed=requested，试算不受影响
            int lineQty = Math.max(0, line.getConfirmedQty());
            qty += lineQty;
            Product product = products.get(line.getProductId());
            if (product == null) {
                continue;
            }
            BigDecimal unitWeight = unitWeightKg(product);
            linesWeightKg = linesWeightKg.add(unitWeight.multiply(BigDecimal.valueOf(lineQty)));
            linesVolumeCm3 = linesVolumeCm3.add(unitVolumeCm3(product).multiply(BigDecimal.valueOf(lineQty)));
            // 深挖二十七轮：确认量 0 行不计最大单品重（§145 漏网面，未发货重货不触发超重费）
            if (lineQty > 0 && (maxSkuWeightKg == null || unitWeight.compareTo(maxSkuWeightKg) > 0)) {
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
                .skuKindCount((int) context.lines().stream().filter(l -> l.getConfirmedQty() > 0)
                        .map(OutboundLine::getProductId).distinct().count())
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
     * 处置量按状态发出（D0010 定案）：逐行按其处置状态代码查配置集，取状态绑定的计费动作标识
     * （DispositionState.billingAction）累计清点次品量到 dispositionQuantities——返修 REPAIR_QTY、
     * 弃置 DISPOSED_QTY、运营自定义状态各自的标识互不串扰；disposedQty 为 DISPOSED_QTY 的
     * 专用别名（DISPOSED_QTY 计费变量读此字段）。状态无计费标识（如全新入库）不发处置事实，
     * 入库路径沿既有上架/清点事实计价。
     * 换标口径（TC-WP07-012/013）：实际换标件数与换标作业记录是条件费用的触发凭证——
     * 自换标工作记录落点包起由此处回填：relabelQty = 该单已完成作业记录的实际
     * 换标件数合计（RelabelWorkRecord，COMPLETED），hasRelabelWork = 合计 &gt; 0
     * （0 件核销完成等同无实际换标，不构成凭证）；无记录时如实给 0 / false
     * （无凭证不计费），引擎口径不变。
     */
    public FeeFacts forReturn(Long tenantId, ReturnOrder order, List<ReturnLine> lines) {
        int counted = 0;
        Map<String, Integer> dispositionQuantities = new HashMap<>();
        for (ReturnLine line : lines) {
            counted += line.getCountedGoodQty() + line.getCountedDefectiveQty();
            String code = line.getDefectiveDispositionCode();
            if (code != null && line.getCountedDefectiveQty() > 0) {
                dispositionStateRepository.findByTenantIdAndCode(tenantId, code)
                        .map(DispositionState::getBillingAction)
                        .filter(action -> action != null && !action.isBlank())
                        .ifPresent(action -> dispositionQuantities.merge(
                                action, line.getCountedDefectiveQty(), Integer::sum));
            }
        }
        int relabelQty = relabelWorkRecordRepository
                .findByTenantIdAndReturnOrderIdOrderByIdAsc(tenantId, order.getId()).stream()
                .filter(r -> r.getStatus() == com.fleexspace.inbound.domain.RelabelWorkRecord.Status.COMPLETED)
                .mapToInt(com.fleexspace.inbound.domain.RelabelWorkRecord::getCompletedQty)
                .sum();
        return FeeFacts.builder()
                .customerId(order.getCustomerId())
                .warehouseId(order.getWarehouseId())
                .businessDate(businessDate(tenantId, order.getWarehouseId()))
                .qty(counted)
                .countedQty(counted)
                .disposedQty(dispositionQuantities.getOrDefault(DispositionStateService.ACTION_DISPOSED_QTY, 0))
                .dispositionQuantities(dispositionQuantities)
                .relabelQty(relabelQty)
                .hasRelabelWork(relabelQty > 0)
                .build();
    }

    /**
     * 次品弃置事实（D0010）：已入次品区库存的弃置执行事实——计费量只认弃置件数
     * （disposedQty = 弃置单量，同步落 DISPOSED_QTY 处置量键），清点/件数量为 0，使同一批
     * RETURN_OPERATION 费用项中只有弃置路径费用项命中，与入库路径互不串扰。
     */
    public FeeFacts forDefectiveDisposal(Long tenantId,
                                         com.fleexspace.inbound.domain.DefectiveDisposal disposal) {
        return FeeFacts.builder()
                .customerId(disposal.getCustomerId())
                .warehouseId(disposal.getWarehouseId())
                .businessDate(businessDate(tenantId, disposal.getWarehouseId()))
                .disposedQty(disposal.getQty())
                .dispositionQuantities(Map.of(DispositionStateService.ACTION_DISPOSED_QTY, disposal.getQty()))
                .build();
    }

    /**
     * 异常件处置事实（异常件处置数据驱动化包）：事实只认处置量——按所选处置状态的计费
     * 动作标识（billingAction）把异常件件数落 dispositionQuantities（标识为 DISPOSED_QTY
     * 时同步落 disposedQty 别名，与退件/弃置事实口径一致）；件数量同步落 qty。
     * 状态无计费标识时调用方不生成费用单，本方法不被调用。
     */
    public FeeFacts forExceptionParcel(Long tenantId,
                                       com.fleexspace.inbound.domain.ExceptionParcel parcel,
                                       String billingAction) {
        return FeeFacts.builder()
                .customerId(parcel.getCustomerId())
                .warehouseId(parcel.getWarehouseId())
                .businessDate(businessDate(tenantId, parcel.getWarehouseId()))
                .qty(parcel.getQty())
                .disposedQty(DispositionStateService.ACTION_DISPOSED_QTY.equals(billingAction)
                        ? parcel.getQty() : 0)
                .dispositionQuantities(Map.of(billingAction, parcel.getQty()))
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
