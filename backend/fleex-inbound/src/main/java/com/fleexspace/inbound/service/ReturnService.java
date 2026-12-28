package com.fleexspace.inbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.DestructionAudit;
import com.fleexspace.inbound.domain.ReturnLine;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.DestructionAuditRepository;
import com.fleexspace.inbound.repo.ReturnLineRepository;
import com.fleexspace.inbound.repo.ReturnOrderRepository;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.service.OmsAccountService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/**
 * 退件链（规格 §5.4）：预报 → 收货登记（F3 到仓翻转点）→ 清点（正/次分开、总数达预报锁定、结束须确认）
 * → 处置（正品入正品区、次品入次品区、销毁走确认+审批+留痕）→ 处理完成生成费用单（严格按方案计费项）。
 * 建单入口按类型分：服务商退件无人工入口（系统自动归类，批次 L3）；退货出库仅 FBA（TC-WP04-012）。
 */
@Service
public class ReturnService {

    public record LineSpec(Long productId, int forecastQty) {
    }

    public record CreateReturnCommand(ReturnOrder.Type type, Long customerId, Long warehouseId, String trackingNo,
                                      String removalOrderNo, boolean fba, List<LineSpec> lines) {
    }

    private final ReturnOrderRepository orderRepository;
    private final ReturnLineRepository lineRepository;
    private final DestructionAuditRepository auditRepository;
    private final InventoryService inventoryService;
    private final FeeDocumentService feeDocumentService;
    private final WarehouseRepository warehouseRepository;
    private final InboundDocNoGenerator docNoGenerator;
    private final DispositionStateService dispositionStateService;
    private final OmsAccountService omsAccountService;
    private final RelabelWorkService relabelWorkService;
    private final ZoneRepository zoneRepository;
    private final LocationRepository locationRepository;
    private final ProductRepository productRepository;

    public ReturnService(ReturnOrderRepository orderRepository, ReturnLineRepository lineRepository,
                         DestructionAuditRepository auditRepository, InventoryService inventoryService,
                         FeeDocumentService feeDocumentService, WarehouseRepository warehouseRepository,
                         InboundDocNoGenerator docNoGenerator, DispositionStateService dispositionStateService,
                         OmsAccountService omsAccountService, RelabelWorkService relabelWorkService,
                         ZoneRepository zoneRepository, LocationRepository locationRepository,
                         ProductRepository productRepository) {
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
        this.auditRepository = auditRepository;
        this.inventoryService = inventoryService;
        this.feeDocumentService = feeDocumentService;
        this.warehouseRepository = warehouseRepository;
        this.docNoGenerator = docNoGenerator;
        this.dispositionStateService = dispositionStateService;
        this.omsAccountService = omsAccountService;
        this.relabelWorkService = relabelWorkService;
        this.zoneRepository = zoneRepository;
        this.locationRepository = locationRepository;
        this.productRepository = productRepository;
    }

    // ---------------------------------------------------------------- 建单

    /**
     * OMS 可见可建的退件类型（TC-WP05-015）：下拉只有买家退件 / 平台退件；
     * 服务商退件不在任何一端的新建入口内，只能由 classifyProviderReturn 系统归类产生，
     * OMP 侧仅作筛选项/标识。本方法是三端共用的类型目录事实源。
     */
    public List<ReturnOrder.Type> omsCreatableTypes() {
        return List.of(ReturnOrder.Type.BUYER, ReturnOrder.Type.PLATFORM);
    }

    @Transactional
    public ReturnOrder createReturn(Long tenantId, CreateReturnCommand cmd, String operator) {
        if (cmd.type() == ReturnOrder.Type.PROVIDER) {
            throw new BizException(ErrorCode.MANUAL_CREATE_FORBIDDEN,
                    "服务商退件无人工建单入口：由系统按原路退回自动归类产生（跟踪号不变）");
        }
        // 停用仓服务端守卫（TC-WP02-001 服务端腿，与入库/出库/转运建单同簇同口径）：
        // 只拦人工建单路径；classifyProviderReturn 系统归类不走本守卫——退件包裹已
        // 物理到仓，归类是其唯一落点，拦截将制造无落点孤儿件（异常必有落点）。
        Warehouse warehouse = warehouseRepository.findByTenantIdAndId(tenantId, cmd.warehouseId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "仓库不存在: " + cmd.warehouseId()));
        if (!warehouse.isEnabled()) {
            throw new BizException(ErrorCode.WAREHOUSE_DISABLED,
                    "仓库已停用，不可新建业务单据: " + warehouse.getCode());
        }
        return doCreate(tenantId, cmd, operator);
    }

    /** 服务商退件的系统自动归类入口（原路退回、跟踪号不变）。 */
    @Transactional
    public ReturnOrder classifyProviderReturn(Long tenantId, Long customerId, Long warehouseId, String trackingNo,
                                              List<LineSpec> lines, String operator) {
        return doCreate(tenantId, new CreateReturnCommand(ReturnOrder.Type.PROVIDER, customerId, warehouseId,
                trackingNo, null, false, lines), operator);
    }

    private ReturnOrder doCreate(Long tenantId, CreateReturnCommand cmd, String operator) {
        ReturnOrder order = new ReturnOrder();
        order.setTenantId(tenantId);
        order.setDocNo(docNoGenerator.docNo(tenantId, "RETURN", "RI"));
        order.setType(cmd.type());
        order.setCustomerId(cmd.customerId());
        order.setWarehouseId(cmd.warehouseId());
        order.setTrackingNo(cmd.trackingNo());
        order.setRemovalOrderNo(cmd.removalOrderNo());
        order.setFba(cmd.fba());
        order.setStatus(ReturnOrder.Status.FORECAST);
        order.setArrivalStatus(ReturnOrder.ArrivalStatus.NOT_ARRIVED);
        order.setCreatedBy(operator);
        order.setUpdatedBy(operator);
        order = orderRepository.save(order);
        if (cmd.lines() != null) {
            for (LineSpec spec : cmd.lines()) {
                if (spec.forecastQty() <= 0) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED, "预报数量必须为正: " + spec.forecastQty());
                }
                // 深挖四十六轮（§149 登记销项）：退件行产品归属校验（同入库口径）——
                // 他客户/幽灵产品挂行会使处置上架与计费归属错位，建单期明示拒绝。
                Product product = productRepository.findByTenantIdAndId(tenantId, spec.productId())
                        .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                                "产品不存在: " + spec.productId()));
                if (cmd.customerId() != null && !product.getCustomerId().equals(cmd.customerId())) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED,
                            "产品 " + product.getSku() + " 不属于该客户");
                }
                ReturnLine line = new ReturnLine();
                line.setTenantId(tenantId);
                line.setReturnOrderId(order.getId());
                line.setProductId(spec.productId());
                line.setForecastQty(spec.forecastQty());
                line.setCreatedBy(operator);
                line.setUpdatedBy(operator);
                lineRepository.save(line);
            }
        }
        return order;
    }

    // ---------------------------------------------------------------- 收货登记（F3）

    /** 收货登记事件：状态转 RECEIVED 且到仓状态翻转为 ARRIVED（此后任何环节不回退）。 */
    @Transactional
    public ReturnOrder registerArrival(Long tenantId, Long returnId, String operator) {
        ReturnOrder order = getForUpdate(tenantId, returnId);
        if (order.getArrivalStatus() == ReturnOrder.ArrivalStatus.ARRIVED) {
            return order;
        }
        if (order.getStatus() != ReturnOrder.Status.FORECAST) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "退件单状态不可登记到仓");
        }
        order.setStatus(ReturnOrder.Status.RECEIVED);
        order.setArrivalStatus(ReturnOrder.ArrivalStatus.ARRIVED);
        order.setUpdatedBy(operator);
        return orderRepository.save(order);
    }

    // ---------------------------------------------------------------- 清点

    /**
     * 清点（TC-WP04-009）：正品/次品两数可反复修改（覆盖式）；全单清点总数达到预报数后锁定不可再点；
     * 暂存量 = 已清点未处置件数（退货库存口径）。
     */
    @Transactional
    public ReturnOrder count(Long tenantId, Long returnId, Long lineId, int goodQty, int defectiveQty,
                             String operator) {
        ReturnOrder order = getForUpdate(tenantId, returnId);
        if (order.getStatus() != ReturnOrder.Status.RECEIVED && order.getStatus() != ReturnOrder.Status.COUNTING) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "退件单未在清点环节，不可清点");
        }
        if (goodQty < 0 || defectiveQty < 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "清点数量不可为负");
        }
        List<ReturnLine> lines = lineRepository.findByTenantIdAndReturnOrderId(tenantId, returnId);
        ReturnLine target = lines.stream().filter(l -> l.getId().equals(lineId)).findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "退件行不存在: " + lineId));
        int forecastTotal = lines.stream().mapToInt(ReturnLine::getForecastQty).sum();
        int countedBefore = lines.stream()
                .mapToInt(l -> l.getCountedGoodQty() + l.getCountedDefectiveQty()).sum();
        if (countedBefore >= forecastTotal) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "清点总数已达预报数，不可继续清点");
        }
        int countedAfter = countedBefore - (target.getCountedGoodQty() + target.getCountedDefectiveQty())
                + goodQty + defectiveQty;
        if (countedAfter > forecastTotal) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "清点总数将超过预报数 " + forecastTotal + "，不可继续清点");
        }
        target.setCountedGoodQty(goodQty);
        target.setCountedDefectiveQty(defectiveQty);
        target.setUpdatedBy(operator);
        lineRepository.save(target);
        order.setStatus(ReturnOrder.Status.COUNTING);
        order.setUpdatedBy(operator);
        return orderRepository.save(order);
    }

    /** 结束清点须显式确认（清点总数达预报时领星有确认弹窗口径，复刻统一为必确认）。 */
    @Transactional
    public ReturnOrder closeCounting(Long tenantId, Long returnId, boolean confirm, String operator) {
        ReturnOrder order = getForUpdate(tenantId, returnId);
        if (!confirm) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "结束清点须确认：确认后清点结果锁定并进入处置环节");
        }
        if (order.getStatus() != ReturnOrder.Status.COUNTING && order.getStatus() != ReturnOrder.Status.RECEIVED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "退件单未在清点环节，不可结束清点");
        }
        order.setStatus(ReturnOrder.Status.COUNTED);
        order.setUpdatedBy(operator);
        orderRepository.save(order);
        // 深挖四十六轮（§149 登记销项）：空行/清点全零无处置入口可触发完成判定，
        // 此前永久卡 COUNTED 且费用单不生成；结束清点即跑完成判定（allMatch 空真）。
        maybeComplete(tenantId, order, operator);
        return order;
    }

    /** 退货库存（暂存量）：已清点、未处置的件数（正品未上架 + 次品未处置）。 */
    @Transactional(readOnly = true)
    public int stagingQty(Long tenantId, Long returnId) {
        int total = 0;
        for (ReturnLine line : lineRepository.findByTenantIdAndReturnOrderId(tenantId, returnId)) {
            if (!line.isGoodProcessed()) {
                total += line.getCountedGoodQty();
            }
            if (!line.isDefectiveProcessed()) {
                total += line.getCountedDefectiveQty();
            }
        }
        return total;
    }

    // ---------------------------------------------------------------- 处置

    @Transactional
    public ReturnOrder processGoodPart(Long tenantId, Long returnId, Long lineId, Long locationId, String operator) {
        ReturnOrder order = getForUpdate(tenantId, returnId);
        requireCounted(order);
        ReturnLine line = line(tenantId, returnId, lineId);
        if (line.isGoodProcessed()) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "正品部分已处置");
        }
        // 换标作业未出清前不得先行上架（TC-WP07-013 落点守卫）：该行有未完成的换标
        // 作业记录时，货物尚在换标环节，先行按原标上架会使作业对象与入账实物错位；
        // 作业完成（含 0 件核销）后守卫自动解除。
        if (relabelWorkService.hasOpenRecordForLine(tenantId, lineId)) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "该行有未完成的换标作业，请先完成换标作业再上架");
        }
        if (line.getCountedGoodQty() > 0) {
            requireSelectableLocation(tenantId, order, locationId, Zone.ZoneType.POSITIVE);
            inventoryService.putaway(tenantId, new InventoryService.PutawayCommand(
                    order.getCustomerId(), order.getWarehouseId(), line.getProductId(), locationId,
                    warehouseToday(tenantId, order.getWarehouseId()), null, Inventory.Quality.POSITIVE,
                    line.getCountedGoodQty(), "RETURN", order.getDocNo()), operator);
        }
        line.setGoodProcessed(true);
        line.setUpdatedBy(operator);
        lineRepository.save(line);
        maybeComplete(tenantId, order, operator);
        return order;
    }


    /** 退件逐行选位候选（深挖三十五轮）：part=GOOD 正品区 / DEFECTIVE 次品区。 */
    public record LocationCandidate(Long locationId, String code, Long zoneId, String zoneCode,
                                    Zone.ZoneType zoneType) {
    }

    public record LineLocationCandidates(Long returnOrderId, Long lineId, String part, int countedQty,
                                         boolean processed, Long warehouseId,
                                         List<LocationCandidate> candidates) {
    }

    public record GoodLineSelection(Long lineId, Long locationId) {
    }

    /**
     * 逐行可选库位面（深挖三十五轮，承接 frontend §126「退件上架库位取目录
     * 首个正品区，逐行选位待反馈」）：只下发本单仓库内启用、非系统虚拟、
     * 库区类型与处置部分匹配的库位（正品→POSITIVE、次品→DEFECTIVE），
     * 按库区/库位代码升序；带该行清点量与处置态供作业面逐行选位。
     * 候选为空如实空列表（前端明示无可用库位，不回落首个/虚拟位）。
     */
    @Transactional(readOnly = true)
    public LineLocationCandidates locationCandidates(Long tenantId, Long returnId, Long lineId, String part) {
        ReturnOrder order = get(tenantId, returnId);
        ReturnLine line = line(tenantId, returnId, lineId);
        boolean defective = "DEFECTIVE".equalsIgnoreCase(part == null ? "" : part.trim());
        if (!defective && part != null && !part.isBlank() && !"GOOD".equalsIgnoreCase(part.trim())) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "选位部分非法（GOOD/DEFECTIVE）: " + part);
        }
        Zone.ZoneType wanted = defective ? Zone.ZoneType.DEFECTIVE : Zone.ZoneType.POSITIVE;
        List<LocationCandidate> candidates = new java.util.ArrayList<>();
        for (Zone zone : zoneRepository.findByTenantIdAndWarehouseId(tenantId, order.getWarehouseId())) {
            if (zone.getType() != wanted) {
                continue;
            }
            for (Location loc : locationRepository.findByTenantIdAndZoneId(tenantId, zone.getId())) {
                if (loc.isEnabled() && !loc.isSystemVirtual()) {
                    candidates.add(new LocationCandidate(loc.getId(), loc.getCode(),
                            zone.getId(), zone.getCode(), zone.getType()));
                }
            }
        }
        candidates.sort(java.util.Comparator.comparing(LocationCandidate::zoneCode)
                .thenComparing(LocationCandidate::code));
        return new LineLocationCandidates(order.getId(), line.getId(),
                defective ? "DEFECTIVE" : "GOOD",
                defective ? line.getCountedDefectiveQty() : line.getCountedGoodQty(),
                defective ? line.isDefectiveProcessed() : line.isGoodProcessed(),
                order.getWarehouseId(), candidates);
    }

    /**
     * 正品逐行选位批量上架（深挖三十五轮）：一次提交多行各自选定库位，
     * 整批原子——先全量预检（行存在/未处置/无未完成换标/库位可选/行不重复）
     * 再逐行上架，任一行不合格整批拒绝、无一行先行处置（异常必有落点，
     * 不留半批上架的中间态）。单行面 processGoodPart 保留兼容。
     */
    @Transactional
    public ReturnOrder processGoodLines(Long tenantId, Long returnId,
                                        List<GoodLineSelection> selections, String operator) {
        if (selections == null || selections.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "逐行选位清单不能为空");
        }
        ReturnOrder order = getForUpdate(tenantId, returnId);
        requireCounted(order);
        java.util.Set<Long> seen = new java.util.HashSet<>();
        List<ReturnLine> lines = new java.util.ArrayList<>();
        for (GoodLineSelection sel : selections) {
            if (sel.lineId() == null || sel.locationId() == null) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "逐行选位须同时给出退件行与库位");
            }
            if (!seen.add(sel.lineId())) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "逐行选位清单含重复行: " + sel.lineId());
            }
            ReturnLine line = line(tenantId, returnId, sel.lineId());
            if (line.isGoodProcessed()) {
                throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                        "正品部分已处置（行 " + sel.lineId() + "）");
            }
            if (relabelWorkService.hasOpenRecordForLine(tenantId, sel.lineId())) {
                throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                        "该行有未完成的换标作业，请先完成换标作业再上架（行 " + sel.lineId() + "）");
            }
            if (line.getCountedGoodQty() > 0) {
                requireSelectableLocation(tenantId, order, sel.locationId(), Zone.ZoneType.POSITIVE);
            }
            lines.add(line);
        }
        for (int i = 0; i < selections.size(); i++) {
            ReturnLine line = lines.get(i);
            if (line.getCountedGoodQty() > 0) {
                inventoryService.putaway(tenantId, new InventoryService.PutawayCommand(
                        order.getCustomerId(), order.getWarehouseId(), line.getProductId(),
                        selections.get(i).locationId(),
                        warehouseToday(tenantId, order.getWarehouseId()), null,
                        Inventory.Quality.POSITIVE, line.getCountedGoodQty(),
                        "RETURN", order.getDocNo()), operator);
            }
            line.setGoodProcessed(true);
            line.setUpdatedBy(operator);
            lineRepository.save(line);
        }
        maybeComplete(tenantId, order, operator);
        return order;
    }

    /** 库位可选守卫：存在、本单仓库、启用、非系统虚拟、库区类型匹配，任一不符明示拒绝。 */
    private void requireSelectableLocation(Long tenantId, ReturnOrder order, Long locationId,
                                           Zone.ZoneType wanted) {
        if (locationId == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "上架必须指定库位");
        }
        Location loc = locationRepository.findByTenantIdAndId(tenantId, locationId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "库位不存在: " + locationId));
        Zone zone = zoneRepository.findByTenantIdAndId(tenantId, loc.getZoneId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "库区不存在: " + loc.getZoneId()));
        if (!zone.getWarehouseId().equals(order.getWarehouseId())) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "库位 " + loc.getCode() + " 不在本退件单仓库内，不可上架");
        }
        if (!loc.isEnabled() || loc.isSystemVirtual()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "库位 " + loc.getCode() + " 已停用或为系统虚拟位，不可作业选位");
        }
        if (zone.getType() != wanted) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    (wanted == Zone.ZoneType.POSITIVE ? "正品部分须入正品区库位" : "次品部分须入次品区库位")
                            + "，库位 " + loc.getCode() + " 属"
                            + (zone.getType() == Zone.ZoneType.POSITIVE ? "正品区" : "次品区")
                            + "，与处置部分不匹配");
        }
    }

    /**
     * 次品部分处置（D0010 数据化口径）：处置状态按 code 从配置集解析（不写死枚举），
     * 按状态绑定的落点动作执行——PUTAWAY_DEFECTIVE 次品上架；RETURN_TO_MERCHANT 返修出仓
     * （生成 RPR 返修单号 + 去向留痕，货物未入账不产生库存流水，物理出仓以本行留痕为据）；
     * DISPOSE 不可直接执行（走 requestDestruction 二次确认 + 审批三段，执行后回填本状态代码）。
     * 状态要求留去向而未提供 → 原文拦截（异常必有落点）。
     */
    @Transactional
    public ReturnOrder processDefectivePart(Long tenantId, Long returnId, Long lineId,
                                            String dispositionCode, Long locationId, String destination,
                                            String operator) {
        ReturnOrder order = getForUpdate(tenantId, returnId);
        requireCounted(order);
        ReturnLine line = line(tenantId, returnId, lineId);
        if (line.isDefectiveProcessed()) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "次品部分已处置");
        }
        // 深挖十五轮：待审批销毁期间次品不得再走其他处置——同一批次品只有一个落点，
        // 否则审批销毁时凭空入账再销毁，留 phantom 次品库存/审计与实物错位
        if (!auditRepository.findByTenantIdAndReturnLineIdAndStatus(tenantId, lineId,
                DestructionAudit.Status.PENDING_APPROVAL).isEmpty()) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "次品销毁申请待审批中，不可再走其他处置（须先审批或驳回销毁申请）");
        }
        if (dispositionCode == null || dispositionCode.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "请选择次品处置状态");
        }
        com.fleexspace.inbound.domain.DispositionState state =
                dispositionStateService.resolve(tenantId, dispositionCode.trim());
        if (state.getScope() != com.fleexspace.inbound.domain.DispositionState.Scope.RETURN_LINE) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "处置状态不适用于次品部分（非退货面状态）: " + state.getCode());
        }
        if (state.getTargetPart() != com.fleexspace.inbound.domain.DispositionState.TargetPart.DEFECTIVE) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "处置状态不适用于次品部分: " + state.getCode());
        }
        if (state.isDestinationRequired() && (destination == null || destination.isBlank())) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "处置状态「" + state.getName() + "」必须指定去向（处置必有落点）");
        }
        switch (state.getActionType()) {
            case PUTAWAY_DEFECTIVE -> {
                if (locationId == null) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED, "次品上架必须指定次品区库位");
                }
                // 深挖三十六轮（§155 候选面核验）：单行次品上架此前无库位可选守卫，
                // 可入正品区/停用/虚拟/跨仓位——与正品面同守卫明示拒绝
                if (line.getCountedDefectiveQty() > 0) {
                    requireSelectableLocation(tenantId, order, locationId, Zone.ZoneType.DEFECTIVE);
                }
                if (line.getCountedDefectiveQty() > 0) {
                    inventoryService.putaway(tenantId, new InventoryService.PutawayCommand(
                            order.getCustomerId(), order.getWarehouseId(), line.getProductId(), locationId,
                            warehouseToday(tenantId, order.getWarehouseId()), null, Inventory.Quality.DEFECTIVE,
                            line.getCountedDefectiveQty(), "RETURN", order.getDocNo()), operator);
                }
            }
            case RETURN_TO_MERCHANT -> {
                line.setDispositionDocNo(docNoGenerator.docNo(tenantId, "REPAIR_RETURN", "RPR"));
                line.setDispositionDestination(destination.trim());
            }
            case DISPOSE -> throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "弃置须走二次确认 + 审批流程（requestDestruction），不可直接处置");
            case PUTAWAY_POSITIVE -> throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "处置状态不适用于次品部分: " + state.getCode());
        }
        line.setDefectiveProcessed(true);
        line.setDefectiveDispositionCode(state.getCode());
        line.setUpdatedBy(operator);
        lineRepository.save(line);
        maybeComplete(tenantId, order, operator);
        return order;
    }

    /** 次品逐行处置选择（深挖三十六轮）：每行处置状态 + 库位（上架类）/去向（返修类）。 */
    public record DefectiveLineSelection(Long lineId, String dispositionCode,
                                         Long locationId, String destination) {
    }

    /**
     * 次品逐行批量处置（深挖三十六轮，§155 次品候选面接续）：整批原子——
     * 先全量预检（行存在/未处置/无待审批销毁/处置状态适用/去向必填/
     * 上架库位次品区可选/行不重复）再逐行执行，任一行不合格整批拒绝、
     * 无一行先行处置。单行面 processDefectivePart 保留兼容。
     */
    @Transactional
    public ReturnOrder processDefectiveLines(Long tenantId, Long returnId,
                                             List<DefectiveLineSelection> selections,
                                             String operator) {
        if (selections == null || selections.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "逐行处置清单不能为空");
        }
        ReturnOrder order = getForUpdate(tenantId, returnId);
        requireCounted(order);
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (DefectiveLineSelection sel : selections) {
            if (sel.lineId() == null) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "逐行处置须给出退件行");
            }
            if (!seen.add(sel.lineId())) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "逐行处置清单含重复行: " + sel.lineId());
            }
            ReturnLine line = line(tenantId, returnId, sel.lineId());
            if (line.isDefectiveProcessed()) {
                throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                        "次品部分已处置（行 " + sel.lineId() + "）");
            }
            if (!auditRepository.findByTenantIdAndReturnLineIdAndStatus(tenantId, sel.lineId(),
                    DestructionAudit.Status.PENDING_APPROVAL).isEmpty()) {
                throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                        "次品销毁申请待审批中，不可再走其他处置（行 " + sel.lineId() + "）");
            }
            if (sel.dispositionCode() == null || sel.dispositionCode().isBlank()) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "请选择次品处置状态（行 " + sel.lineId() + "）");
            }
            com.fleexspace.inbound.domain.DispositionState state =
                    dispositionStateService.resolve(tenantId, sel.dispositionCode().trim());
            if (state.getScope() != com.fleexspace.inbound.domain.DispositionState.Scope.RETURN_LINE
                    || state.getTargetPart()
                            != com.fleexspace.inbound.domain.DispositionState.TargetPart.DEFECTIVE) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "处置状态不适用于次品部分: " + state.getCode());
            }
            if (state.isDestinationRequired()
                    && (sel.destination() == null || sel.destination().isBlank())) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "处置状态「" + state.getName() + "」必须指定去向（处置必有落点）");
            }
            switch (state.getActionType()) {
                case PUTAWAY_DEFECTIVE -> {
                    if (sel.locationId() == null) {
                        throw new BizException(ErrorCode.VALIDATION_FAILED,
                                "次品上架必须指定次品区库位（行 " + sel.lineId() + "）");
                    }
                    if (line.getCountedDefectiveQty() > 0) {
                        requireSelectableLocation(tenantId, order, sel.locationId(),
                                Zone.ZoneType.DEFECTIVE);
                    }
                }
                case DISPOSE -> throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "弃置须走二次确认 + 审批流程（requestDestruction），不可直接处置");
                case PUTAWAY_POSITIVE -> throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "处置状态不适用于次品部分: " + state.getCode());
                case RETURN_TO_MERCHANT -> {
                    // 去向已预检，执行面生成返修单号
                }
            }
        }
        for (DefectiveLineSelection sel : selections) {
            processDefectivePart(tenantId, returnId, sel.lineId(), sel.dispositionCode(),
                    sel.locationId(), sel.destination(), operator);
        }
        return order;
    }

    // ---------------------------------------------------------------- 销毁（确认 + 审批 + 留痕）

    @Transactional
    public DestructionAudit requestDestruction(Long tenantId, Long returnId, Long lineId, Long locationId,
                                               boolean confirmed, String operator) {
        if (!confirmed) {
            throw new BizException(ErrorCode.DESTRUCTION_APPROVAL_REQUIRED,
                    "销毁为不可逆操作，须二次确认后提交审批（领星一键无确认销毁为缺陷，不复刻）");
        }
        ReturnOrder order = getForUpdate(tenantId, returnId);
        requireCounted(order);
        ReturnLine line = line(tenantId, returnId, lineId);
        if (line.isDefectiveProcessed() || line.getCountedDefectiveQty() <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "该行无待销毁的次品数量");
        }
        return auditRepository.findByTenantIdAndReturnLineIdAndStatus(tenantId, lineId,
                        DestructionAudit.Status.PENDING_APPROVAL).stream().findFirst()
                .orElseGet(() -> {
                    DestructionAudit audit = new DestructionAudit();
                    audit.setTenantId(tenantId);
                    audit.setReturnOrderId(returnId);
                    audit.setReturnLineId(lineId);
                    audit.setLocationId(locationId);
                    audit.setQty(line.getCountedDefectiveQty());
                    audit.setOperator(operator);
                    audit.setStatus(DestructionAudit.Status.PENDING_APPROVAL);
                    audit.setRequestedAt(Instant.now());
                    audit.setCreatedBy(operator);
                    audit.setUpdatedBy(operator);
                    return auditRepository.save(audit);
                });
    }

    /** 审批通过 → 同一事务内执行：次品先入账（落点=销毁区）再销毁扣减，审计留痕闭环。 */
    @Transactional
    public DestructionAudit approveDestruction(Long tenantId, Long auditId, String approver) {
        DestructionAudit audit = auditRepository.findByTenantIdAndIdLocked(tenantId, auditId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "销毁申请不存在: " + auditId));
        if (audit.getStatus() != DestructionAudit.Status.PENDING_APPROVAL) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "销毁申请已处理，不可重复审批");
        }
        ReturnOrder order = getForUpdate(tenantId, audit.getReturnOrderId());
        ReturnLine line = line(tenantId, order.getId(), audit.getReturnLineId());
        // 深挖十五轮：审批复检——次品已被其他处置/清点量已变时不得再执行销毁入账
        if (line.isDefectiveProcessed() || line.getCountedDefectiveQty() != audit.getQty()) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "次品部分已处置或数量已变更，销毁申请不可再审批执行");
        }
        Inventory row = inventoryService.putaway(tenantId, new InventoryService.PutawayCommand(
                order.getCustomerId(), order.getWarehouseId(), line.getProductId(), audit.getLocationId(),
                warehouseToday(tenantId, order.getWarehouseId()), null, Inventory.Quality.DEFECTIVE,
                audit.getQty(), "RETURN", order.getDocNo()), audit.getOperator());
        inventoryService.destroyDefective(tenantId, row.getId(), audit.getQty(), order.getDocNo(), approver);
        line.setDefectiveProcessed(true);
        line.setDefectiveDispositionCode(dispositionStateService.findEnabledByAction(tenantId,
                com.fleexspace.inbound.domain.DispositionState.ActionType.DISPOSE).getCode());
        line.setUpdatedBy(approver);
        lineRepository.save(line);
        audit.setStatus(DestructionAudit.Status.EXECUTED);
        audit.setApprover(approver);
        audit.setExecutedAt(Instant.now());
        audit.setUpdatedBy(approver);
        auditRepository.save(audit);
        maybeComplete(tenantId, order, approver);
        return audit;
    }

    @Transactional
    public DestructionAudit rejectDestruction(Long tenantId, Long auditId, String approver) {
        DestructionAudit audit = auditRepository.findByTenantIdAndIdLocked(tenantId, auditId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "销毁申请不存在: " + auditId));
        if (audit.getStatus() != DestructionAudit.Status.PENDING_APPROVAL) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "销毁申请已处理，不可重复审批");
        }
        audit.setStatus(DestructionAudit.Status.REJECTED);
        audit.setApprover(approver);
        audit.setUpdatedBy(approver);
        return auditRepository.save(audit);
    }

    // ---------------------------------------------------------------- 退货出库

    /** 退货出库入口仅 FBA 退件适用（TC-WP04-012）。 */
    @Transactional
    public ReturnOrder requestReturnOutbound(Long tenantId, Long returnId, String operator) {
        return applyReturnOutbound(get(tenantId, returnId), operator);
    }

    /**
     * OMS 申请退货出库（客户定界，契约 OMS v1.0.19 收口）：客户范围由登录账号
     * 归属决定（OmsAccountService.getAccount，与 ReturnQueryService 读面同口径）；
     * 单据不存在或属他人客户一律按不存在处理（NOT_FOUND「退件单不存在」，
     * 不泄露存在性）。**定界先于业务守卫**：定界未命中直接 404，不进入 FBA
     * 守卫（他人非 FBA 单回 404 而非 400）；定界命中后守卫口径与租户维度入口
     * 完全一致（非 FBA 回 VALIDATION_FAILED「退货出库仅适用于 FBA 退件」）。
     */
    @Transactional
    public ReturnOrder requestReturnOutboundForCustomer(Long tenantId, String account, Long returnId,
                                                        String operator) {
        OmsAccount acc = omsAccountService.getAccount(tenantId, account);
        ReturnOrder order = orderRepository.findByTenantIdAndIdLocked(tenantId, returnId)
                .filter(o -> o.getCustomerId().equals(acc.getCustomerId()))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "退件单不存在: " + returnId));
        return applyReturnOutbound(order, operator);
    }

    private ReturnOrder applyReturnOutbound(ReturnOrder order, String operator) {
        if (!order.isFba()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "退货出库仅适用于 FBA 退件");
        }
        order.setReturnOutboundRequested(true);
        order.setUpdatedBy(operator);
        return orderRepository.save(order);
    }

    // ---------------------------------------------------------------- 内部

    private ReturnOrder getForUpdate(Long tenantId, Long returnId) {
        // 深挖十轮：退件单行锁——并发双清点/双处置/双销毁审批串行化
        return orderRepository.findByTenantIdAndIdLocked(tenantId, returnId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "退件单不存在: " + returnId));
    }

    @Transactional(readOnly = true)
    public ReturnOrder get(Long tenantId, Long returnId) {
        return orderRepository.findByTenantIdAndId(tenantId, returnId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "退件单不存在: " + returnId));
    }

    @Transactional(readOnly = true)
    public List<ReturnLine> listLines(Long tenantId, Long returnId) {
        return lineRepository.findByTenantIdAndReturnOrderId(tenantId, returnId);
    }

    private ReturnLine line(Long tenantId, Long returnId, Long lineId) {
        return lineRepository.findByTenantIdAndId(tenantId, lineId)
                .filter(l -> l.getReturnOrderId().equals(returnId))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "退件行不存在: " + lineId));
    }

    private void requireCounted(ReturnOrder order) {
        if (order.getStatus() != ReturnOrder.Status.COUNTED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "退件单未完成清点，不可处置");
        }
    }

    /** 全部行处置完毕 → 处理完成 + 生成退件费用单（严格按方案计费项，见 FeeDocumentService）。 */
    private void maybeComplete(Long tenantId, ReturnOrder order, String operator) {
        if (order.getStatus() == ReturnOrder.Status.PROCESSED) {
            return;
        }
        boolean allDone = lineRepository.findByTenantIdAndReturnOrderId(tenantId, order.getId()).stream()
                .allMatch(l -> (l.getCountedGoodQty() == 0 || l.isGoodProcessed())
                        && (l.getCountedDefectiveQty() == 0 || l.isDefectiveProcessed()));
        if (allDone) {
            order.setStatus(ReturnOrder.Status.PROCESSED);
            order.setUpdatedBy(operator);
            orderRepository.save(order);
            feeDocumentService.generateForReturn(tenantId, order, operator);
        }
    }

    private LocalDate warehouseToday(Long tenantId, Long warehouseId) {
        Warehouse warehouse = warehouseRepository.findByTenantIdAndId(tenantId, warehouseId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "仓库不存在: " + warehouseId));
        return LocalDate.now(ZoneId.of(warehouse.getTimezone()));
    }

    // ---- 池放行事务边界重构（承接 backend/README §131 登记）----
    // 以下 InPoolTx 包装供订单池/预报池放行在外层持锁事务内以 JDBC savepoint
    // 隔离单步失败：noRollbackFor 使 BizException 不毒化外层事务，失败步的
    // 部分写入由调用方回滚 savepoint 清除，外层仍可提交 RELEASE_HELD 落点。
    // 禁止在无 savepoint 的事务中调用（失败步部分写入会随提交落库）。

    @Transactional(noRollbackFor = BizException.class)
    public ReturnOrder createReturnInPoolTx(Long tenantId, CreateReturnCommand cmd,
                                            String operator) {
        return createReturn(tenantId, cmd, operator);
    }
}
