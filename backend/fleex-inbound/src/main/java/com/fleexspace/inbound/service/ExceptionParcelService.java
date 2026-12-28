package com.fleexspace.inbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.ClaimOrder;
import com.fleexspace.inbound.domain.DispositionState;
import com.fleexspace.inbound.domain.ExceptionParcel;
import com.fleexspace.inbound.domain.ExceptionParcelAction;
import com.fleexspace.inbound.domain.InboundDiscrepancy;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.ClaimOrderRepository;
import com.fleexspace.inbound.repo.ExceptionParcelActionRepository;
import com.fleexspace.inbound.repo.ExceptionParcelRepository;
import com.fleexspace.inbound.repo.InboundDiscrepancyRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * WMS 异常件处理（规格 §10.1「异常件（破损/缺货）」行 + §3.3 WMS 出库组「异常件处理」页）：
 *
 * <p><b>队列汇集口径</b>：异常件队列是统一视图，汇集三类包裹级现场异常——
 * ① 本服务登记的现场异常件（ExceptionParcel：破损/缺货，落点 = 登记库位，异常处置在本服务闭环）；
 * ② 入库认领单待认领/已到期（ClaimOrder：落点 = 暂存库位——建单未带时已在创建时默认
 * 落异常区虚拟库位（O-20-01），到期后为异常区虚拟库位，
 * 处置走认领单既有流程：认领/转退件单/转 FBA 入库单，本服务不代行）；
 * ③ 收货差异待确认（InboundDiscrepancy 少收/超收：落点 = 来源入库单的收货暂存库位，
 * 来源单未带暂存库位时在队列呈现层回落异常区虚拟库位（O-20-01）——队列行落点不得为空，
 * 处置走差异既有流程：客户确认/补收，本服务不代行）。
 * 出库异常单（OutboundException）是 OMS 单据级异常（校验失败/截单的单据落点），不在本队列。</p>
 *
 * <p><b>处理闭环（仅对现场异常件）</b>：移入异常区库位（落点转系统虚拟库位）、转认领单
 * （生成 ClaimOrder 承接）、确认异常处置关闭、销毁（二次确认 → 待审批 → 审批执行关闭 /
 * 驳回回待处理）。确认处置的去向自异常件处置数据驱动化包起<b>数据驱动</b>：处置状态按 code
 * 从处置状态配置集（D0010 同一模型）EXCEPTION_PARCEL 面解析，按状态绑定的落点动作执行
 * （PUTAWAY_DEFECTIVE 次品入账 / RETURN_TO_MERCHANT 退回 / RESTORE 移除异常恢复；
 * DISPOSE 不可直执、仍走销毁三段链，审批执行时回填该面 DISPOSE 启用态代码）。
 * 状态带计费标识且异常件有客户时，关闭同事务按标识发出计费事实生成处置费用单
 * （FeeDocumentService.generateForExceptionParcel）；内置四态计费标识为空，与数据化前
 * 零计费逐项等价。关闭必须有去向：dispositionCode 或 convertedClaimDocNo 必居其一，
 * 服务层不提供无去向关闭入口。每个动作落 ExceptionParcelAction 留痕
 * （谁/何时/动作/状态迁移/备注/细节）。</p>
 */
@Service
public class ExceptionParcelService {

    /** 队列视图的来源。 */
    public enum Source { SITE_PARCEL, CLAIM_ORDER, INBOUND_DISCREPANCY }

    /** 队列视图的统一异常类型（跨来源归一）。 */
    public enum QueueType { DAMAGED, SHORTAGE, OVERAGE, UNCLAIMED, EXPIRED_UNCLAIMED }

    /** 队列状态筛选：OPEN = 未出清（默认）；CLOSED = 已出清；ALL = 全部。 */
    public enum QueueStatus { OPEN, CLOSED, ALL }

    /**
     * 队列视图行：落点信息（库位 id + 编码）、关联单据、登记时间、责任队列一并下发，
     * 前端异常件处理页不需要二次拼装。
     */
    public record QueueItem(Source source, Long sourceId, String docNo, QueueType type, String status,
                            String queue, Long warehouseId, Long customerId, String trackingNo,
                            Long productId, int qty, Long locationId, String locationCode,
                            String refDocNo, Instant registeredAt, String dispositionCode) {
    }

    public record RegisterCommand(Long warehouseId, ExceptionParcel.Type type, String trackingNo,
                                  Long customerId, Long productId, int qty, Long locationId,
                                  String sourceDocNo, String remark) {
    }

    public record ParcelDetail(ExceptionParcel parcel, List<ExceptionParcelAction> actions) {
    }

    /**
     * 现场登记异常件 → 队列行归一映射（WMS 队列汇集与 OMS 客户维度列表共用同一行形状，
     * 呈现口径不漂移）：类型归一（DAMAGED/SHORTAGE）、责任队列恒 WMS_EXCEPTION、
     * 落点带库位 id + 编码（locationCode 由调用方按租户回读，落点不得为空）。
     */
    static QueueItem queueItemOf(ExceptionParcel p, String locationCode) {
        return new QueueItem(Source.SITE_PARCEL, p.getId(), p.getDocNo(),
                p.getType() == ExceptionParcel.Type.DAMAGED ? QueueType.DAMAGED : QueueType.SHORTAGE,
                p.getStatus().name(), QUEUE_EXCEPTION, p.getWarehouseId(), p.getCustomerId(),
                p.getTrackingNo(), p.getProductId(), p.getQty(), p.getLocationId(),
                locationCode, p.getSourceDocNo(), p.getCreatedAt(),
                p.getDispositionCode());
    }

    private static final String QUEUE_EXCEPTION = "WMS_EXCEPTION";
    private static final String QUEUE_CLAIM = "CLAIM";
    private static final String QUEUE_DISCREPANCY = "DISCREPANCY_CONFIRM";

    private final ExceptionParcelRepository parcelRepository;
    private final ExceptionParcelActionRepository actionRepository;
    private final ClaimOrderRepository claimRepository;
    private final InboundDiscrepancyRepository discrepancyRepository;
    private final InboundOrderRepository inboundOrderRepository;
    private final ClaimService claimService;
    private final InventoryService inventoryService;
    private final WarehouseRepository warehouseRepository;
    private final ZoneRepository zoneRepository;
    private final LocationRepository locationRepository;
    private final InboundDocNoGenerator docNoGenerator;
    private final com.fleexspace.platform.service.WarningEvaluationService warningEvaluationService;
    private final DispositionStateService dispositionStateService;
    private final FeeDocumentService feeDocumentService;
    private final ProductRepository productRepository;

    public ExceptionParcelService(ExceptionParcelRepository parcelRepository,
                                  ExceptionParcelActionRepository actionRepository,
                                  ClaimOrderRepository claimRepository,
                                  InboundDiscrepancyRepository discrepancyRepository,
                                  InboundOrderRepository inboundOrderRepository,
                                  ClaimService claimService,
                                  InventoryService inventoryService,
                                  WarehouseRepository warehouseRepository,
                                  ZoneRepository zoneRepository,
                                  LocationRepository locationRepository,
                                  InboundDocNoGenerator docNoGenerator,
                                  com.fleexspace.platform.service.WarningEvaluationService warningEvaluationService,
                                  DispositionStateService dispositionStateService,
                                  FeeDocumentService feeDocumentService,
                                  ProductRepository productRepository) {
        this.parcelRepository = parcelRepository;
        this.actionRepository = actionRepository;
        this.claimRepository = claimRepository;
        this.discrepancyRepository = discrepancyRepository;
        this.inboundOrderRepository = inboundOrderRepository;
        this.claimService = claimService;
        this.inventoryService = inventoryService;
        this.warehouseRepository = warehouseRepository;
        this.zoneRepository = zoneRepository;
        this.locationRepository = locationRepository;
        this.docNoGenerator = docNoGenerator;
        this.warningEvaluationService = warningEvaluationService;
        this.dispositionStateService = dispositionStateService;
        this.feeDocumentService = feeDocumentService;
        this.productRepository = productRepository;
    }

    // ---------------------------------------------------------------- 登记

    /** 登记现场异常件：落点库位必填（异常必有落点），登记动作同事务留痕。 */
    @Transactional
    public ExceptionParcel register(Long tenantId, RegisterCommand cmd, String operator) {
        if (cmd.locationId() == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "异常件登记必须指定物理落点库位（异常必有落点）");
        }
        if (cmd.qty() <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "异常件件数必须大于 0");
        }
        requireWarehouse(tenantId, cmd.warehouseId());
        requireLocationInWarehouse(tenantId, cmd.warehouseId(), cmd.locationId());
        // 深挖四十六轮（§149 登记销项）：异常件产品归属校验（同入库/退件口径）——
        // 挂产品须同租户真实存在；同时挂客户时产品须属该客户，防处置/计费归属错位。
        // 无客户归属的现场件仍可挂产品（归属待认领），只验存在。
        if (cmd.productId() != null) {
            Product product = productRepository.findByTenantIdAndId(tenantId, cmd.productId())
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                            "产品不存在: " + cmd.productId()));
            if (cmd.customerId() != null && !product.getCustomerId().equals(cmd.customerId())) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "产品 " + product.getSku() + " 不属于该客户");
            }
        }
        ExceptionParcel parcel = new ExceptionParcel();
        parcel.setTenantId(tenantId);
        parcel.setDocNo(docNoGenerator.docNo(tenantId, "EXCEPTION_PARCEL", "EX"));
        parcel.setWarehouseId(cmd.warehouseId());
        parcel.setType(cmd.type());
        parcel.setTrackingNo(cmd.trackingNo());
        parcel.setCustomerId(cmd.customerId());
        parcel.setProductId(cmd.productId());
        parcel.setQty(cmd.qty());
        parcel.setLocationId(cmd.locationId());
        parcel.setSourceDocNo(cmd.sourceDocNo());
        parcel.setRemark(cmd.remark());
        parcel.setStatus(ExceptionParcel.Status.PENDING);
        parcel.setCreatedBy(operator);
        parcel.setUpdatedBy(operator);
        parcelRepository.save(parcel);
        log(tenantId, parcel, ExceptionParcelAction.Action.REGISTER, null,
                ExceptionParcel.Status.PENDING.name(),
                "locationId=" + cmd.locationId(), cmd.remark(), operator);
        // 预警即时评估（P0009）：破损件登记即评估「入库破损异常」。无客户归属的现场件
        // 不走预警——其落点就是异常件队列本身（预警消息强制绑客户，见评估服务落点口径）。
        if (parcel.getType() == ExceptionParcel.Type.DAMAGED && parcel.getCustomerId() != null) {
            warningEvaluationService.evaluate(tenantId,
                    new com.fleexspace.platform.service.WarningEvaluationService.Fact(
                            com.fleexspace.platform.domain.WarningCondition.INBOUND_DAMAGE,
                            parcel.getDocNo(), "EXCEPTION_PARCEL", parcel.getWarehouseId(), parcel.getCustomerId(),
                            com.fleexspace.platform.service.WarningEvaluationService.JobTimestamps.empty()),
                    operator);
        }
        return parcel;
    }

    // ---------------------------------------------------------------- 队列汇集

    /**
     * 异常件队列（仓库维度）：三来源按状态筛选汇集，按登记时间倒序。
     * type 筛选按归一后的 QueueType 匹配（跨来源同义类型一并命中）。
     */
    @Transactional(readOnly = true)
    public List<QueueItem> listQueue(Long tenantId, Long warehouseId, QueueType type, QueueStatus status) {
        QueueStatus effective = status == null ? QueueStatus.OPEN : status;
        List<QueueItem> items = new ArrayList<>();

        List<ExceptionParcel.Status> parcelStatuses = switch (effective) {
            case OPEN -> List.of(ExceptionParcel.Status.PENDING, ExceptionParcel.Status.DESTRUCTION_PENDING);
            case CLOSED -> List.of(ExceptionParcel.Status.CLOSED);
            case ALL -> List.of(ExceptionParcel.Status.values());
        };
        for (ExceptionParcel p : parcelRepository.findByTenantIdAndWarehouseIdAndStatusIn(
                tenantId, warehouseId, parcelStatuses)) {
            items.add(queueItemOf(p, locationCode(tenantId, p.getLocationId())));
        }

        List<ClaimOrder.Status> claimStatuses = switch (effective) {
            case OPEN -> List.of(ClaimOrder.Status.PENDING_CLAIM, ClaimOrder.Status.EXPIRED);
            case CLOSED -> List.of(ClaimOrder.Status.CLAIMED, ClaimOrder.Status.CONVERTED);
            case ALL -> List.of(ClaimOrder.Status.values());
        };
        for (ClaimOrder c : claimRepository.findByTenantIdAndWarehouseIdAndStatusIn(
                tenantId, warehouseId, claimStatuses)) {
            Long locationId = c.getStatus() == ClaimOrder.Status.EXPIRED && c.getAbnormalLocationId() != null
                    ? c.getAbnormalLocationId() : c.getStagingLocationId();
            if (locationId == null) {
                // O-20-01 呈现回落：新建认领单已在创建时默认落虚拟库位（ClaimService），
                // 此处兜底本口径落地前建单的历史行——队列行落点不得为空。
                locationId = virtualLocationId(tenantId, c.getWarehouseId());
            }
            items.add(new QueueItem(Source.CLAIM_ORDER, c.getId(), c.getDocNo(),
                    c.getStatus() == ClaimOrder.Status.EXPIRED ? QueueType.EXPIRED_UNCLAIMED : QueueType.UNCLAIMED,
                    c.getStatus().name(), QUEUE_CLAIM, c.getWarehouseId(), c.getCustomerId(),
                    c.getTrackingNo(), null, 1, locationId, locationCode(tenantId, locationId),
                    c.getDocNo(), c.getCreatedAt(), null));
        }

        List<InboundDiscrepancy.Status> discrepancyStatuses = switch (effective) {
            case OPEN -> List.of(InboundDiscrepancy.Status.PENDING_CONFIRM);
            case CLOSED -> List.of(InboundDiscrepancy.Status.CONFIRMED, InboundDiscrepancy.Status.TOPUP_RECEIVED);
            case ALL -> List.of(InboundDiscrepancy.Status.values());
        };
        for (InboundDiscrepancy d : discrepancyRepository.findByTenantIdAndWarehouseIdAndStatusIn(
                tenantId, warehouseId, discrepancyStatuses)) {
            InboundOrder order = inboundOrderRepository.findByTenantIdAndId(tenantId, d.getInboundOrderId())
                    .orElse(null);
            Long locationId = order == null ? null : order.getStagingLocationId();
            if (locationId == null && order != null) {
                // O-20-01（总控裁定）：差异行落点沿来源入库单暂存库位口径，来源单未带
                // 暂存库位时在队列呈现层回落本仓异常区虚拟库位——队列行落点不得为空。
                locationId = virtualLocationId(tenantId, order.getWarehouseId());
            }
            items.add(new QueueItem(Source.INBOUND_DISCREPANCY, d.getId(), null,
                    d.getType() == InboundDiscrepancy.Type.SHORTAGE ? QueueType.SHORTAGE : QueueType.OVERAGE,
                    d.getStatus().name(), QUEUE_DISCREPANCY, d.getWarehouseId(), d.getCustomerId(),
                    order == null ? null : order.getTrackingNo(), null, d.getDiffQty(),
                    locationId, locationCode(tenantId, locationId),
                    order == null ? null : order.getDocNo(), d.getCreatedAt(), null));
        }

        return items.stream()
                .filter(i -> type == null || i.type() == type)
                .sorted(Comparator.comparing(QueueItem::registeredAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    // ---------------------------------------------------------------- 详情与留痕

    @Transactional(readOnly = true)
    public ParcelDetail getDetail(Long tenantId, Long parcelId) {
        ExceptionParcel parcel = get(tenantId, parcelId);
        return new ParcelDetail(parcel,
                actionRepository.findByTenantIdAndParcelIdOrderByIdAsc(tenantId, parcelId));
    }

    @Transactional(readOnly = true)
    public List<ExceptionParcelAction> listActions(Long tenantId, Long parcelId) {
        get(tenantId, parcelId);
        return actionRepository.findByTenantIdAndParcelIdOrderByIdAsc(tenantId, parcelId);
    }

    @Transactional(readOnly = true)
    public ExceptionParcel get(Long tenantId, Long parcelId) {
        return parcelRepository.findByTenantIdAndId(tenantId, parcelId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "异常件不存在: " + parcelId));
    }

    private ExceptionParcel getForUpdate(Long tenantId, Long parcelId) {
        // 深挖十轮：异常件行锁——并发双处置/双销毁审批串行化，落点状态不双跳
        return parcelRepository.findByTenantIdAndIdLocked(tenantId, parcelId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "异常件不存在: " + parcelId));
    }

    // ---------------------------------------------------------------- 处理动作

    /** 移入异常区：落点更新为本仓系统虚拟库位（异常区），状态仍为待处理（落点变更不是出清）。 */
    @Transactional
    public ExceptionParcel moveToAbnormalZone(Long tenantId, Long parcelId, String remark, String operator) {
        ExceptionParcel parcel = getForUpdate(tenantId, parcelId);
        requirePending(parcel, "移入异常区");
        Long virtualId = virtualLocationId(tenantId, parcel.getWarehouseId());
        if (virtualId == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "本仓未配置系统虚拟库位（异常区落点），无法移入异常区");
        }
        if (virtualId.equals(parcel.getLocationId())) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "异常件已在异常区库位，无需重复移入");
        }
        Long fromLocation = parcel.getLocationId();
        parcel.setLocationId(virtualId);
        parcel.setUpdatedBy(operator);
        parcelRepository.save(parcel);
        log(tenantId, parcel, ExceptionParcelAction.Action.MOVE_TO_ABNORMAL_ZONE,
                ExceptionParcel.Status.PENDING.name(), ExceptionParcel.Status.PENDING.name(),
                "locationId " + fromLocation + " -> " + virtualId, remark, operator);
        return parcel;
    }

    /**
     * 转认领：为无主/待认领的异常件生成入库认领单承接后续认领流程，异常件以认领单号为去向关闭。
     * 已有所属客户的异常件不走此路（客户明确时应走确认处置）。
     */
    @Transactional
    public ExceptionParcel convertToClaim(Long tenantId, Long parcelId, String remark, String operator) {
        ExceptionParcel parcel = getForUpdate(tenantId, parcelId);
        requirePending(parcel, "转认领");
        if (parcel.getTrackingNo() == null || parcel.getTrackingNo().isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "异常件无跟踪号，无法生成认领单");
        }
        ClaimOrder claim = claimService.createClaim(tenantId, new ClaimService.CreateClaimCommand(
                parcel.getWarehouseId(), parcel.getTrackingNo(), ClaimOrder.OperationType.DIRECT_CREATE,
                parcel.getCustomerId(), parcel.getLocationId(),
                "由异常件 " + parcel.getDocNo() + " 转入", List.of(), null), operator);
        parcel.setConvertedClaimDocNo(claim.getDocNo());
        close(parcel, null, operator);
        parcelRepository.save(parcel);
        log(tenantId, parcel, ExceptionParcelAction.Action.CONVERT_TO_CLAIM,
                ExceptionParcel.Status.PENDING.name(), ExceptionParcel.Status.CLOSED.name(),
                "claimDocNo=" + claim.getDocNo(), remark, operator);
        return parcel;
    }

    /**
     * 确认异常处置并关闭（规格 §10.1 出清路径；异常件处置数据驱动化包起数据驱动）：
     * 处置状态按 code 从配置集 EXCEPTION_PARCEL 面解析（不存在/已停用/非本面状态均原文拦截），
     * 按状态绑定的落点动作执行——PUTAWAY_DEFECTIVE 转次品入账（须有客户与产品，入账到
     * 次品区库位，缺省取当前落点且必须是次品区库位）/ RETURN_TO_MERCHANT 退回（去向留痕）/
     * RESTORE 移除异常恢复（无库存流水，关闭即落点）。DISPOSE 动作不在此入口——必须走
     * 二次确认 + 审批（requestDestruction → approveDestruction），与退件销毁口径一致
     * （规格 §10.2 #10）。状态要求留去向而未提供 → 原文拦截（异常必有落点）；
     * 状态带计费标识且异常件有客户时，关闭同事务生成处置费用单（按标识发计费事实）。
     */
    @Transactional
    public ExceptionParcel confirmDisposition(Long tenantId, Long parcelId,
                                              String dispositionCode,
                                              Long defectiveLocationId, String destination,
                                              String remark, String operator) {
        if (dispositionCode == null || dispositionCode.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "关闭异常件必须指定处置去向（处置状态），不允许无落点关闭");
        }
        DispositionState state = dispositionStateService.resolve(tenantId, dispositionCode.trim());
        if (state.getScope() != DispositionState.Scope.EXCEPTION_PARCEL) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "处置状态不适用于异常件（非异常件面状态）: " + state.getCode());
        }
        if (state.getActionType() == DispositionState.ActionType.DISPOSE) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "销毁须走二次确认 + 审批流程（requestDestruction），不可直接确认处置");
        }
        if (state.isDestinationRequired() && (destination == null || destination.isBlank())) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "处置状态「" + state.getName() + "」必须指定去向（处置必有落点）");
        }
        ExceptionParcel parcel = getForUpdate(tenantId, parcelId);
        requirePending(parcel, "确认处置");
        String detail = "dispositionCode=" + state.getCode();
        if (destination != null && !destination.isBlank()) {
            parcel.setDispositionDestination(destination.trim());
            detail += "; destination=" + destination.trim();
        }
        switch (state.getActionType()) {
            case PUTAWAY_DEFECTIVE -> {
                if (parcel.getCustomerId() == null || parcel.getProductId() == null) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED, "转次品须先明确异常件的客户与产品");
                }
                Long targetLocation = defectiveLocationId != null ? defectiveLocationId : parcel.getLocationId();
                requireDefectiveLocation(tenantId, parcel.getWarehouseId(), targetLocation);
                inventoryService.putaway(tenantId, new InventoryService.PutawayCommand(
                        parcel.getCustomerId(), parcel.getWarehouseId(), parcel.getProductId(), targetLocation,
                        warehouseToday(tenantId, parcel.getWarehouseId()), null, Inventory.Quality.DEFECTIVE,
                        parcel.getQty(), "EXCEPTION_PARCEL", parcel.getDocNo()), operator);
                parcel.setDefectiveLocationId(targetLocation);
                detail += "; defectiveLocationId=" + targetLocation + "; qty=" + parcel.getQty();
            }
            case RETURN_TO_MERCHANT -> {
                // 退回出仓：去向已在上方统一留痕（状态要求时必填、否则填了即录），无库存流水。
            }
            case RESTORE -> {
                // 移除异常恢复：包裹从未入账、无库存与出仓流水，关闭留痕即落点。
            }
            default -> throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "处置状态不适用于异常件: " + state.getCode());
        }
        close(parcel, state.getCode(), operator);
        parcelRepository.save(parcel);
        log(tenantId, parcel, ExceptionParcelAction.Action.CONFIRM_DISPOSITION,
                ExceptionParcel.Status.PENDING.name(), ExceptionParcel.Status.CLOSED.name(),
                detail, remark, operator);
        emitDispositionFee(tenantId, parcel, state, operator);
        return parcel;
    }

    /** 销毁申请：二次确认（confirmed）后进入待审批；未确认直接拦截（领星一键销毁为缺陷，不复刻）。 */
    @Transactional
    public ExceptionParcel requestDestruction(Long tenantId, Long parcelId, boolean confirmed,
                                              String remark, String operator) {
        if (!confirmed) {
            throw new BizException(ErrorCode.DESTRUCTION_APPROVAL_REQUIRED,
                    "销毁为不可逆操作，须二次确认后提交审批（领星一键无确认销毁为缺陷，不复刻）");
        }
        ExceptionParcel parcel = getForUpdate(tenantId, parcelId);
        requirePending(parcel, "申请销毁");
        parcel.setStatus(ExceptionParcel.Status.DESTRUCTION_PENDING);
        parcel.setUpdatedBy(operator);
        parcelRepository.save(parcel);
        log(tenantId, parcel, ExceptionParcelAction.Action.REQUEST_DESTRUCTION,
                ExceptionParcel.Status.PENDING.name(), ExceptionParcel.Status.DESTRUCTION_PENDING.name(),
                null, remark, operator);
        return parcel;
    }

    /**
     * 销毁审批通过：以异常件面 DISPOSE 启用态（内置优先）为去向关闭，执行时刻与审批人落留痕；
     * 该状态带计费标识且异常件有客户时同事务生成处置费用单（口径同 confirmDisposition）。
     */
    @Transactional
    public ExceptionParcel approveDestruction(Long tenantId, Long parcelId, String remark, String operator) {
        ExceptionParcel parcel = getForUpdate(tenantId, parcelId);
        if (parcel.getStatus() != ExceptionParcel.Status.DESTRUCTION_PENDING) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "异常件不在销毁待审批状态，不可审批");
        }
        DispositionState state = dispositionStateService.findEnabledByAction(tenantId,
                DispositionState.ActionType.DISPOSE, DispositionState.Scope.EXCEPTION_PARCEL);
        close(parcel, state.getCode(), operator);
        parcelRepository.save(parcel);
        log(tenantId, parcel, ExceptionParcelAction.Action.APPROVE_DESTRUCTION,
                ExceptionParcel.Status.DESTRUCTION_PENDING.name(), ExceptionParcel.Status.CLOSED.name(),
                "approver=" + operator + "; dispositionCode=" + state.getCode(), remark, operator);
        emitDispositionFee(tenantId, parcel, state, operator);
        return parcel;
    }

    /** 销毁审批驳回：回待处理，异常件继续留在队列（落点不变）。 */
    @Transactional
    public ExceptionParcel rejectDestruction(Long tenantId, Long parcelId, String remark, String operator) {
        ExceptionParcel parcel = getForUpdate(tenantId, parcelId);
        if (parcel.getStatus() != ExceptionParcel.Status.DESTRUCTION_PENDING) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "异常件不在销毁待审批状态，不可驳回");
        }
        parcel.setStatus(ExceptionParcel.Status.PENDING);
        parcel.setUpdatedBy(operator);
        parcelRepository.save(parcel);
        log(tenantId, parcel, ExceptionParcelAction.Action.REJECT_DESTRUCTION,
                ExceptionParcel.Status.DESTRUCTION_PENDING.name(), ExceptionParcel.Status.PENDING.name(),
                "approver=" + operator, remark, operator);
        return parcel;
    }

    // ---------------------------------------------------------------- 内部

    private void close(ExceptionParcel parcel, String dispositionCode, String operator) {
        parcel.setStatus(ExceptionParcel.Status.CLOSED);
        parcel.setDispositionCode(dispositionCode);
        parcel.setClosedAt(Instant.now());
        parcel.setUpdatedBy(operator);
    }

    /**
     * 处置计费事实发射（数据驱动）：状态带计费标识且异常件有客户才生成处置费用单；
     * 无客户的现场件无计费对象（落点即异常件队列本身，不生成），状态无计费标识不发事实
     * （内置四态皆属此类，与数据化前零计费等价）。
     */
    private void emitDispositionFee(Long tenantId, ExceptionParcel parcel, DispositionState state,
                                    String operator) {
        if (state.getBillingAction() == null || parcel.getCustomerId() == null) {
            return;
        }
        feeDocumentService.generateForExceptionParcel(tenantId, parcel, state.getBillingAction(), operator);
    }

    private void requirePending(ExceptionParcel parcel, String actionName) {
        if (parcel.getStatus() == ExceptionParcel.Status.CLOSED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "异常件已关闭，不可再" + actionName);
        }
        if (parcel.getStatus() != ExceptionParcel.Status.PENDING) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "异常件当前状态 " + parcel.getStatus() + "，不可" + actionName + "（销毁审批中）");
        }
    }

    private void log(Long tenantId, ExceptionParcel parcel, ExceptionParcelAction.Action action,
                     String fromStatus, String toStatus, String detail, String remark, String operator) {
        ExceptionParcelAction row = new ExceptionParcelAction();
        row.setTenantId(tenantId);
        row.setParcelId(parcel.getId());
        row.setAction(action);
        row.setFromStatus(fromStatus);
        row.setToStatus(toStatus);
        row.setDetail(detail);
        row.setRemark(remark);
        row.setCreatedBy(operator);
        row.setUpdatedBy(operator);
        actionRepository.save(row);
    }

    private void requireWarehouse(Long tenantId, Long warehouseId) {
        warehouseRepository.findByTenantIdAndId(tenantId, warehouseId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "仓库不存在: " + warehouseId));
    }

    private void requireLocationInWarehouse(Long tenantId, Long warehouseId, Long locationId) {
        Location location = locationRepository.findByTenantIdAndId(tenantId, locationId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "库位不存在: " + locationId));
        Zone zone = zoneRepository.findByTenantIdAndId(tenantId, location.getZoneId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "库区不存在: " + location.getZoneId()));
        if (!zone.getWarehouseId().equals(warehouseId)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "库位不属于该仓库");
        }
    }

    /** 转次品入账库位必须是本仓次品区库位（次品落点口径，规格 §4.1 库区类型）。 */
    private void requireDefectiveLocation(Long tenantId, Long warehouseId, Long locationId) {
        requireLocationInWarehouse(tenantId, warehouseId, locationId);
        Location location = locationRepository.findByTenantIdAndId(tenantId, locationId).orElseThrow();
        Zone zone = zoneRepository.findByTenantIdAndId(tenantId, location.getZoneId()).orElseThrow();
        if (zone.getType() != Zone.ZoneType.DEFECTIVE) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "转次品入账库位必须位于次品区");
        }
    }

    /** 本仓系统虚拟库位（异常区落点）；与 ClaimService 到期落点同一口径。 */
    private Long virtualLocationId(Long tenantId, Long warehouseId) {
        return zoneRepository.findByTenantIdAndWarehouseId(tenantId, warehouseId).stream()
                .flatMap(zone -> locationRepository.findByTenantIdAndZoneId(tenantId, zone.getId()).stream())
                .filter(Location::isSystemVirtual)
                .map(Location::getId)
                .findFirst()
                .orElse(null);
    }

    private String locationCode(Long tenantId, Long locationId) {
        if (locationId == null) {
            return null;
        }
        return locationRepository.findByTenantIdAndId(tenantId, locationId)
                .map(Location::getCode).orElse(null);
    }

    private LocalDate warehouseToday(Long tenantId, Long warehouseId) {
        Warehouse warehouse = warehouseRepository.findByTenantIdAndId(tenantId, warehouseId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "仓库不存在: " + warehouseId));
        return LocalDate.now(ZoneId.of(warehouse.getTimezone()));
    }
}
