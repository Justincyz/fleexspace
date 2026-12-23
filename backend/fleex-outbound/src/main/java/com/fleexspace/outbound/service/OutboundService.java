package com.fleexspace.outbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.service.FeeDocumentService;
import com.fleexspace.inbound.service.InboundFeeCalculator;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.service.WarehouseService;
import com.fleexspace.outbound.domain.OutboundException;
import com.fleexspace.outbound.domain.OutboundLine;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.domain.OutboundParcel;
import com.fleexspace.outbound.domain.WaveOrder;
import com.fleexspace.outbound.repo.OutboundExceptionRepository;
import com.fleexspace.outbound.repo.OutboundLineRepository;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.repo.OutboundParcelRepository;
import com.fleexspace.outbound.repo.WaveOrderRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 一件代发出库单主链（规格 §5.2）：
 * OMS 建单（权限守卫）→ 提交（可下单门槛 → 超量截断协议 → 先校验后锁定 → 同步 WMS 待处理）
 * → 波次/拣货（WaveService）→ 复核（ReviewService）→ 称重/打包 → 出库完成（扣减 + 费用单）。
 *
 * <p>提交门槛口径（本包执行口径，见 README §9 的口径标注）：按批次 H02/J10 实测——
 * 仅当可下单金额（余额+授信）≤ 0 时拦截并明示「可下单金额不足」，不核本单费用；
 * 规格 §5.2/§10.2 #5 的复刻目标（提交按试算金额校验、扣费后为负生成异常）依赖 WP-07/WP-08
 * 试算能力，待其落地后在本服务提交环节升级，已留书面异议待总控裁定。
 */
@Service
public class OutboundService {

    /**
     * 单张出库单明细行数上限（多行建单包定案，backend/README §69）：规格 §5.2 与领星
     * 实测证据均无行数上限条文，本值按防滥用/防误传口径取 100——手工建单与平台订单
     * 的行数常态远低于此；超限在建单面明示拦截（契约 OMS v1.0.23 同步 maxItems）。
     */
    public static final int MAX_LINES_PER_ORDER = 100;

    public record LineSpec(Long productId, int qty) {
    }

    public record CreateOutboundCommand(Long customerId, Long warehouseId, String channelCode,
                                        OutboundOrder.ChannelType channelType, String recipientName,
                                        String recipientCountry, String recipientState, String recipientCity,
                                        String recipientAddress, String recipientZip, String currency,
                                        String labelFileRef, List<LineSpec> lines,
                                        OutboundOrder.AddressType addressType) {

        /** WP-08 以前 arity 的兼容构造器（addressType 缺省为空）：WP-10 契约轮次补入地址类型字段后，
         *  既有调用点（各包测试与服务内调用）不改签名继续编译，新调用点用全参构造器传值。 */
        public CreateOutboundCommand(Long customerId, Long warehouseId, String channelCode,
                                     OutboundOrder.ChannelType channelType, String recipientName,
                                     String recipientCountry, String recipientState, String recipientCity,
                                     String recipientAddress, String recipientZip, String currency,
                                     String labelFileRef, List<LineSpec> lines) {
            this(customerId, warehouseId, channelCode, channelType, recipientName, recipientCountry,
                    recipientState, recipientCity, recipientAddress, recipientZip, currency,
                    labelFileRef, lines, null);
        }
    }

    public enum SubmitOutcome { SUBMITTED, TRUNCATION_CONFIRMATION_REQUIRED, VALIDATION_FAILED_ABNORMAL, ROUTING_FAILED_ABNORMAL }

    public record TruncationDetail(Long productId, String sku, int requestedQty, int availableQty) {
    }

    public record SubmitResult(SubmitOutcome outcome, List<TruncationDetail> truncations, String message) {
    }

    public record ParcelSpec(BigDecimal weightKg, BigDecimal lengthCm, BigDecimal widthCm,
                             BigDecimal heightCm, String trackingNo) {
    }

    public record SelectableProduct(Long productId, String sku, int availableQty) {
    }

    /**
     * OMS 单据视图：waveCode 为波次代码回填（= 所属波次的单号 WaveOrder.docNo，WAV 前缀；
     * 未入波次为 null）——只读呈现字段，不改变任何业务口径（契约 OMS v1.0.9）。
     */
    public record OmsOrderView(OutboundOrder order, List<OutboundLine> lines,
                               List<OutboundParcel> parcels, List<OutboundException> exceptions,
                               String waveCode) {
    }

    /**
     * OMS 出库单列表行：单头 + 波次代码回填（口径同 OmsOrderView，= WaveOrder.docNo，
     * 未入波次为 null；禁止以 waveId 数值冒充）。列表只回单头、不载行级明细，与
     * WMS 列表行 WmsOrderView 同构（契约 OMS v1.0.19；此前列表回裸 OutboundOrder
     * 实体、无 waveCode，前端列表无从呈现波次号——frontend/README §41 缺口）。
     */
    public record OmsOrderListView(OutboundOrder order, String waveCode) {
    }

    /**
     * WMS 作业视图（TC-WP06-010）：在订单之外显式携带「客户已停用」标记——
     * 规格 §8.3 定论停用不冻结在途作业（照常拣货/出库），但复刻禁止领星的「无声照常」：
     * 标记在 WMS 处理队列与单据视图全程可见，停用/恢复随客户状态实时变化。
     * waveCode 为波次代码回填（口径同 OmsOrderView，契约 WMS v1.0.13）。
     */
    public record WmsOrderView(OutboundOrder order, boolean customerDisabled, String disabledNotice,
                               String waveCode) {
    }

    /**
     * WMS 出库单行级详情（在 WmsOrderView 之外补明细行与包裹行）：列表/队列端点只回单头，
     * 前端 real 模式行列无从取数（frontend/README §16.7 登记限制），详情端点补行级读口径。
     * 明细行含 sku/申请量/成单量（提交锁定依据）/已复核量；包裹行含包裹号/实重/尺寸/
     * 跟踪号/状态——计费重与渠道在单头（OutboundOrder.billingWeightKg / channelCode）。
     * waveCode 口径同 WmsOrderView。
     */
    public record WmsOrderDetailView(OutboundOrder order, boolean customerDisabled, String disabledNotice,
                                     List<OutboundLine> lines, List<OutboundParcel> parcels,
                                     String waveCode) {
    }

    private final OutboundOrderRepository orderRepository;
    private final OutboundLineRepository lineRepository;
    private final OutboundParcelRepository parcelRepository;
    private final OutboundExceptionRepository exceptionRepository;
    private final WaveOrderRepository waveRepository;
    private final ProductRepository productRepository;
    private final CustomerRepository customerRepository;
    private final InventoryRepository inventoryRepository;
    private final InventoryService inventoryService;
    private final FeeDocumentService feeDocumentService;
    private final OutboundFeeCalculator feeCalculator;
    private final OrderableAmountService orderableAmountService;
    private final OmsOutboundAccessGuard accessGuard;
    private final OutboundValidationService validationService;
    private final OutboundDocNoGenerator docNoGenerator;
    private final WarehouseService warehouseService;
    /** D0007 提交试算接缝（WP-09）：装配计费域时非空，提交按试算金额校验；未装配回落过渡口径。 */
    private final org.springframework.beans.factory.ObjectProvider<OutboundSubmitTrialPort> submitTrialPort;
    private final com.fleexspace.platform.service.WarningEvaluationService warningEvaluationService;
    private final WarehouseRoutingService warehouseRoutingService;
    private final org.springframework.context.ApplicationEventPublisher eventPublisher;

    public OutboundService(OutboundOrderRepository orderRepository,
                           OutboundLineRepository lineRepository,
                           OutboundParcelRepository parcelRepository,
                           OutboundExceptionRepository exceptionRepository,
                           WaveOrderRepository waveRepository,
                           ProductRepository productRepository,
                           CustomerRepository customerRepository,
                           InventoryRepository inventoryRepository,
                           InventoryService inventoryService,
                           FeeDocumentService feeDocumentService,
                           OutboundFeeCalculator feeCalculator,
                           OrderableAmountService orderableAmountService,
                           OmsOutboundAccessGuard accessGuard,
                           OutboundValidationService validationService,
                           OutboundDocNoGenerator docNoGenerator,
                           WarehouseService warehouseService,
                           org.springframework.beans.factory.ObjectProvider<OutboundSubmitTrialPort> submitTrialPort,
                           com.fleexspace.platform.service.WarningEvaluationService warningEvaluationService,
                           WarehouseRoutingService warehouseRoutingService,
                           org.springframework.context.ApplicationEventPublisher eventPublisher) {
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
        this.parcelRepository = parcelRepository;
        this.exceptionRepository = exceptionRepository;
        this.waveRepository = waveRepository;
        this.productRepository = productRepository;
        this.customerRepository = customerRepository;
        this.inventoryRepository = inventoryRepository;
        this.inventoryService = inventoryService;
        this.feeDocumentService = feeDocumentService;
        this.feeCalculator = feeCalculator;
        this.orderableAmountService = orderableAmountService;
        this.accessGuard = accessGuard;
        this.validationService = validationService;
        this.docNoGenerator = docNoGenerator;
        this.warehouseService = warehouseService;
        this.submitTrialPort = submitTrialPort;
        this.warningEvaluationService = warningEvaluationService;
        this.warehouseRoutingService = warehouseRoutingService;
        this.eventPublisher = eventPublisher;
    }

    /** 预警即时评估接入（P0009）：出库异常单落库点统一评估「订单异常（一件代发）」。 */
    private void evaluateOrderException(Long tenantId, OutboundOrder order, String operator) {
        warningEvaluationService.evaluate(tenantId,
                new com.fleexspace.platform.service.WarningEvaluationService.Fact(
                        com.fleexspace.platform.domain.WarningCondition.ORDER_EXCEPTION_DROPSHIP,
                        order.getDocNo(), "OUTBOUND_ORDER", order.getWarehouseId(), order.getCustomerId(),
                        com.fleexspace.platform.service.WarningEvaluationService.JobTimestamps.empty()),
                operator);
    }

    // ---------------------------------------------------------------- 建单

    /**
     * OMS 建单：先过下单权限守卫（TC-WP01-006：子账号无「小包出库单」权限三路被拒的服务端一路），
     * 账号归属客户须与单据客户一致。建单只落草稿/待提交，不锁定、不校验分区。
     */
    @Transactional
    public OutboundOrder createOrder(Long tenantId, CreateOutboundCommand cmd, String omsAccount,
                                     String operator) {
        var account = accessGuard.assertCanPlaceOrder(tenantId, omsAccount);
        if (!account.getCustomerId().equals(cmd.customerId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "账号与单据客户不一致，不可代下单");
        }
        return createInternal(tenantId, cmd, operator);
    }

    /**
     * 外部来源建单（对接一期 ERP 推单放行，架构设计 2026-12-13 §4.1）：
     * 身份守卫由对接管道层完成（连接凭证 + 客户/仓库范围配对，推单不能伪造 OMS
     * 账号操作，§2.9），本入口不走 OMS 账号守卫；其余校验（停用仓、行数、
     * 产品归属、重复行拦截）与 OMS 建单同源同口径，提交校验（余额授信/分区/
     * 试算 D0007）不绕过——放行方随后调 {@link #submit}。
     */
    @Transactional
    public OutboundOrder createOrderForExternalSource(Long tenantId, CreateOutboundCommand cmd,
                                                      String operator) {
        return createInternal(tenantId, cmd, operator);
    }

    private OutboundOrder createInternal(Long tenantId, CreateOutboundCommand cmd, String operator) {
        // 停用仓服务端守卫（TC-WP02-001 服务端腿，与入库建单同簇同口径）
        warehouseService.assertWarehouseEnabled(tenantId, cmd.warehouseId());
        if (cmd.lines() == null || cmd.lines().isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "出库单至少需要一行明细");
        }
        if (cmd.lines().size() > MAX_LINES_PER_ORDER) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "出库单明细行数不能超过 " + MAX_LINES_PER_ORDER + " 行（当前 "
                            + cmd.lines().size() + " 行）");
        }
        if (cmd.channelType() == OutboundOrder.ChannelType.UPLOAD_LABEL
                && (cmd.labelFileRef() == null || cmd.labelFileRef().isBlank())) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "自上传面单渠道必须上传面单文件（面单文件必填）");
        }
        OutboundOrder order = new OutboundOrder();
        order.setTenantId(tenantId);
        order.setDocNo(docNoGenerator.docNo(tenantId, "OUTBOUND", "OBS"));
        order.setCustomerId(cmd.customerId());
        order.setWarehouseId(cmd.warehouseId());
        order.setChannelCode(cmd.channelCode());
        order.setChannelType(cmd.channelType() == null
                ? OutboundOrder.ChannelType.WAREHOUSE_LABEL : cmd.channelType());
        order.setRecipientName(cmd.recipientName());
        order.setRecipientCountry(cmd.recipientCountry());
        order.setRecipientState(cmd.recipientState());
        order.setRecipientCity(cmd.recipientCity());
        order.setRecipientAddress(cmd.recipientAddress());
        order.setRecipientZip(cmd.recipientZip());
        order.setCurrency(cmd.currency() == null ? "USD" : cmd.currency());
        order.setLabelFileRef(cmd.labelFileRef());
        // 地址类型（WP-08 TC-024 落字段、WP-10 契约轮次落建单请求字段）：区分型附加费的计费依据，
        // 缺失时不计并在 calc_trace 留痕（口径在计费域），此处只负责落值。
        order.setAddressType(cmd.addressType());
        order.setOmsStatus(OutboundOrder.OmsStatus.PENDING_SUBMIT);
        order.setWmsStatus(OutboundOrder.WmsStatus.NOT_SYNCED);
        order.setCreatedBy(operator);
        order.setUpdatedBy(operator);
        order = orderRepository.save(order);
        // 先全量解析产品（数量/归属校验口径与逐行落行时一致），再做同单同 SKU 重复行拦截：
        // 规格 §5.2 与领星实测均无重复行条文，按保守口径拦截并提示合并（不静默合并改数量），
        // 口径登记待总控裁定（backend/README §69）。拦截在任何一行落库之前，整单不落。
        List<Product> resolved = new ArrayList<>();
        for (LineSpec spec : cmd.lines()) {
            if (spec.qty() <= 0) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "下单数量必须为正: " + spec.qty());
            }
            resolved.add(productRepository.findByTenantIdAndId(tenantId, spec.productId())
                    .filter(p -> p.getCustomerId().equals(cmd.customerId()))
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                            "产品不存在或不属于该客户: " + spec.productId())));
        }
        Set<Long> seenProductIds = new java.util.HashSet<>();
        for (Product product : resolved) {
            if (!seenProductIds.add(product.getId())) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "同一产品在同一出库单中只能出现一行，请合并数量后重试: " + product.getSku());
            }
        }
        for (int i = 0; i < cmd.lines().size(); i++) {
            LineSpec spec = cmd.lines().get(i);
            Product product = resolved.get(i);
            OutboundLine line = new OutboundLine();
            line.setTenantId(tenantId);
            line.setOutboundOrderId(order.getId());
            line.setProductId(product.getId());
            line.setSku(product.getSku());
            line.setRequestedQty(spec.qty());
            line.setConfirmedQty(spec.qty());
            line.setCreatedBy(operator);
            line.setUpdatedBy(operator);
            lineRepository.save(line);
        }
        return order;
    }

    // ---------------------------------------------------------------- 提交

    /**
     * 提交并同步 WMS：① 可下单门槛（≤0 拦截）→ ② 超量截断协议（未确认先回确认要求）
     * → ③ 分区/称重校验（失败落 OMS 异常单、不锁定）→ ③.5 试算金额校验（D0007，WP-09 升级：
     * 装配试算接缝时，可下单金额须覆盖本单试算金额、且试算金额不得超过限制下单金额，
     * 不足/超限均拦截并明示、不锁定；WP-05 的 H02 过渡口径至此退役）→ ④ 逐行锁定 → WMS 待处理。
     */
    @Transactional
    public SubmitResult submit(Long tenantId, Long orderId, String operator) {
        OutboundOrder order = getOrderForUpdate(tenantId, orderId);
        if (order.getOmsStatus() != OutboundOrder.OmsStatus.PENDING_SUBMIT
                && order.getOmsStatus() != OutboundOrder.OmsStatus.DRAFT) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "当前状态不可提交: " + order.getOmsStatus());
        }
        // ① 门槛：可下单金额 <= 0 才拦（批次 H02/J10 口径），不核本单费用
        BigDecimal orderable = orderableAmountService.orderableAmount(
                tenantId, order.getCustomerId(), order.getCurrency());
        if (orderable.signum() <= 0) {
            throw new BizException(ErrorCode.ORDERABLE_INSUFFICIENT,
                    "可下单金额不足（余额+授信 <= 0），无法提交出库单");
        }
        List<OutboundLine> lines = lineRepository.findByTenantIdAndOutboundOrderId(tenantId, orderId);
        // ② 超量截断协议（TC-WP05-001）：申请量 > 正品可用量且未确认 → 先回确认要求，不成单不锁定。
        // 多行收口（多行建单包，backend/README §69）：截断判定按产品聚合申请量比对可用量——
        // 建单面已拦截同单同 SKU 重复行，聚合口径对单行/异品多行与旧逐行口径逐字等价；
        // 对直造的同品多行存量数据，聚合避免可用量被逐行重复计算（双倍乐观）。
        Map<Long, Integer> requestedByProduct = new java.util.LinkedHashMap<>();
        Map<Long, String> skuByProduct = new HashMap<>();
        for (OutboundLine line : lines) {
            requestedByProduct.merge(line.getProductId(), line.getRequestedQty(), Integer::sum);
            skuByProduct.putIfAbsent(line.getProductId(), line.getSku());
        }
        // ①.5 多仓选仓（D0018 / §5.9，第一阶段配置化、只做美国）：锁定之前选定发货仓；
        // 非美国订单/未启用配置回落指定仓口径；选仓失败落异常单、不锁定（异常必有落点）。
        try {
            var routing = warehouseRoutingService.route(tenantId, order, requestedByProduct);
            if (routing.isPresent()) {
                var r = routing.get();
                order.setWarehouseId(r.warehouseId());
                order.setRoutingCarrier(r.carrierCode());
                order.setRoutingZone(r.zone());
                order.setRoutingTrace(r.trace());
                order.setUpdatedBy(operator);
                orderRepository.save(order);
            }
        } catch (WarehouseRoutingService.RoutingFailure failure) {
            OutboundException exception = new OutboundException();
            exception.setTenantId(tenantId);
            exception.setDocNo(docNoGenerator.docNo(tenantId, "OUTBOUND_EXCEPTION", "OEX"));
            exception.setOutboundOrderId(order.getId());
            exception.setType(OutboundException.Type.ROUTING_FAILED);
            exception.setReason(failure.getMessage().length() > 512
                    ? failure.getMessage().substring(0, 512) : failure.getMessage());
            exception.setStatus(OutboundException.Status.OPEN);
            exception.setOmsVisible(true);
            exception.setCreatedBy(operator);
            exception.setUpdatedBy(operator);
            exceptionRepository.save(exception);
            order.setOmsStatus(OutboundOrder.OmsStatus.ABNORMAL);
            order.setUpdatedBy(operator);
            orderRepository.save(order);
            evaluateOrderException(tenantId, order, operator);
            return new SubmitResult(SubmitOutcome.ROUTING_FAILED_ABNORMAL, List.of(), failure.getMessage());
        }
        List<TruncationDetail> truncations = new ArrayList<>();
        for (Map.Entry<Long, Integer> e : requestedByProduct.entrySet()) {
            int available = availablePositiveQty(tenantId, order, e.getKey());
            if (e.getValue() > available) {
                truncations.add(new TruncationDetail(e.getKey(), skuByProduct.get(e.getKey()),
                        e.getValue(), available));
            }
        }
        // 深挖十五轮：已确认截断后可用量再降到确认成单量以下，须重新确认，
        // 不得静默二次截断（客户确认的是提示中的可用量）；库存补足无截断时
        // 残留的截断成单量复位为申请量（异常处置回主线补货重提不少发）
        if (truncations.isEmpty()) {
            for (OutboundLine line : lines) {
                if (line.getConfirmedQty() != line.getRequestedQty()) {
                    line.setConfirmedQty(line.getRequestedQty());
                    line.setUpdatedBy(operator);
                    lineRepository.save(line);
                }
            }
        } else if (order.isTruncationConfirmed()) {
            for (TruncationDetail t : truncations) {
                int confirmedTotal = lines.stream()
                        .filter(l -> l.getProductId().equals(t.productId()))
                        .mapToInt(OutboundLine::getConfirmedQty).sum();
                if (t.availableQty() < confirmedTotal) {
                    order.setTruncationConfirmed(false);
                    break;
                }
            }
        }
        if (!truncations.isEmpty() && !order.isTruncationConfirmed()) {
            order.setTruncationNotice(truncations.stream()
                    .map(t -> t.sku() + ": 申请 " + t.requestedQty() + " → 截断至可用 " + t.availableQty())
                    .reduce((a, b) -> a + "；" + b).orElse(""));
            order.setUpdatedBy(operator);
            orderRepository.save(order);
            return new SubmitResult(SubmitOutcome.TRUNCATION_CONFIRMATION_REQUIRED, truncations,
                    "下单数量超过可用库存，须客户确认截断后按可用量成单");
        }
        if (!truncations.isEmpty()) {
            // 已确认：按可用量改成单量（可用为 0 无法成单，明确报错不静默）。
            // 同品多行（仅直造数据可达）按行序逐行分配可用量；任一行分配为 0 即整单报错，
            // 不静默落 0 量行——与单行口径（成单量 = 可用量）逐字等价。
            for (TruncationDetail t : truncations) {
                if (t.availableQty() <= 0) {
                    throw new BizException(ErrorCode.INSUFFICIENT_STOCK,
                            "产品 " + t.sku() + " 可用库存为 0，截断后无量可发，请调整订单");
                }
                int remaining = t.availableQty();
                for (OutboundLine line : lines) {
                    if (!line.getProductId().equals(t.productId())) {
                        continue;
                    }
                    int allocated = Math.min(line.getRequestedQty(), remaining);
                    if (allocated <= 0) {
                        throw new BizException(ErrorCode.INSUFFICIENT_STOCK,
                                "产品 " + t.sku() + " 可用库存不足以覆盖全部明细行，"
                                        + "截断后存在无量可发的行，请调整订单");
                    }
                    line.setConfirmedQty(allocated);
                    line.setUpdatedBy(operator);
                    lineRepository.save(line);
                    remaining -= allocated;
                }
            }
        }
        // ③ 先校验（F1）：失败落异常单，库存分毫未动
        OutboundValidationService.ValidationResult validation;
        try {
            validation = validationService.validate(tenantId, order, lines);
        } catch (OutboundValidationService.ValidationFailure failure) {
            OutboundException exception = new OutboundException();
            exception.setTenantId(tenantId);
            exception.setDocNo(docNoGenerator.docNo(tenantId, "OUTBOUND_EXCEPTION", "OEX"));
            exception.setOutboundOrderId(order.getId());
            exception.setType(OutboundException.Type.ZONE_WEIGH_VALIDATION);
            exception.setReason(failure.getMessage());
            exception.setStatus(OutboundException.Status.OPEN);
            exception.setOmsVisible(true);
            exception.setCreatedBy(operator);
            exception.setUpdatedBy(operator);
            exceptionRepository.save(exception);
            order.setOmsStatus(OutboundOrder.OmsStatus.ABNORMAL);
            order.setUpdatedBy(operator);
            orderRepository.save(order);
            evaluateOrderException(tenantId, order, operator);
            return new SubmitResult(SubmitOutcome.VALIDATION_FAILED_ABNORMAL, List.of(), failure.getMessage());
        }
        order.setBillingWeightKg(validation.billingWeightKg());
        // ③.5 试算金额校验（D0007 / 规格 §5.2、§10.2 #5）：试算与实扣同源（计费域实现）；
        // 试算为 0（无方案）时不拦截——无报价本身不是提交障碍（TC-WP06-005(b)）。
        OutboundSubmitTrialPort trialPort = submitTrialPort.getIfAvailable();
        if (trialPort != null) {
            OutboundSubmitTrialPort.TrialQuote quote = trialPort.trial(tenantId, order, lines);
            if (quote.total() != null && quote.total().signum() > 0) {
                if (orderable.compareTo(quote.total()) < 0) {
                    throw new BizException(ErrorCode.ORDERABLE_INSUFFICIENT,
                            "可下单金额 " + orderable.toPlainString() + " 不足以覆盖本单试算金额 "
                                    + quote.total().toPlainString() + " " + order.getCurrency()
                                    + "（提交时按试算金额校验，D0007 口径），已拦截提交");
                }
                BigDecimal limit = customerRepository.findByTenantIdAndId(tenantId, order.getCustomerId())
                        .map(c -> c.getOrderLimitAmount()).orElse(null);
                if (limit != null && limit.signum() > 0 && quote.total().compareTo(limit) > 0) {
                    throw new BizException(ErrorCode.ORDER_LIMIT_EXCEEDED,
                            "本单试算金额 " + quote.total().toPlainString() + " " + order.getCurrency()
                                    + " 超过限制下单金额 " + limit.toPlainString() + "，已拦截提交");
                }
            }
        }
        // ④ 逐行锁定（整单同一事务：任一行量不足整体回滚，不部分锁定；
        // 深挖十轮：按 productId 升序锁定，两单行序相反时不互等死锁）
        for (OutboundLine line : lines.stream()
                .sorted(java.util.Comparator.comparing(OutboundLine::getProductId)).toList()) {
            inventoryService.lockForOrder(tenantId, new InventoryService.LockCommand(
                    order.getDocNo(), "OUTBOUND", order.getCustomerId(), order.getWarehouseId(),
                    line.getProductId(), line.getConfirmedQty()), operator);
        }
        order.setOmsStatus(OutboundOrder.OmsStatus.WAREHOUSE_PROCESSING);
        order.setWmsStatus(OutboundOrder.WmsStatus.PENDING);
        order.setUpdatedBy(operator);
        orderRepository.save(order);
        return new SubmitResult(SubmitOutcome.SUBMITTED, List.of(), "已同步 WMS 待处理并锁定库存");
    }

    /** 客户确认超量截断（TC-WP05-001）：确认后再次 submit 按可用量成单。 */
    @Transactional
    public OutboundOrder confirmTruncation(Long tenantId, Long orderId, String operator) {
        OutboundOrder order = getOrderForUpdate(tenantId, orderId);
        // 深挖十轮：仅草稿/待提交可确认截断（已提交/已取消单的残留提示不得再确认改口径）
        if (order.getOmsStatus() != OutboundOrder.OmsStatus.DRAFT
                && order.getOmsStatus() != OutboundOrder.OmsStatus.PENDING_SUBMIT) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "当前状态不可确认截断: " + order.getOmsStatus());
        }
        if (order.getTruncationNotice() == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "本单无待确认的截断提示");
        }
        // 深挖十五轮：确认时按当前可用量落成单量，提交时据此判定可用量是否再降须重确认
        List<OutboundLine> lines = lineRepository.findByTenantIdAndOutboundOrderId(tenantId, orderId);
        java.util.Map<Long, Integer> remainingByProduct = new HashMap<>();
        for (OutboundLine line : lines) {
            int remaining = remainingByProduct.computeIfAbsent(line.getProductId(),
                    pid -> availablePositiveQty(tenantId, order, pid));
            int allocated = Math.min(line.getRequestedQty(), Math.max(remaining, 0));
            line.setConfirmedQty(allocated);
            line.setUpdatedBy(operator);
            lineRepository.save(line);
            remainingByProduct.put(line.getProductId(), remaining - allocated);
        }
        order.setTruncationConfirmed(true);
        order.setUpdatedBy(operator);
        return orderRepository.save(order);
    }

    /** 草稿/待提交取消：从未同步 WMS、无锁定，直接取消（已提交单无直接取消，只能走截单——WP-06）。 */
    @Transactional
    public OutboundOrder cancelDraft(Long tenantId, Long orderId, String operator) {
        OutboundOrder order = getOrderForUpdate(tenantId, orderId);
        if (order.getOmsStatus() != OutboundOrder.OmsStatus.DRAFT
                && order.getOmsStatus() != OutboundOrder.OmsStatus.PENDING_SUBMIT) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "已提交出库单无直接取消路径，请走截单流程");
        }
        order.setOmsStatus(OutboundOrder.OmsStatus.CANCELLED);
        order.setUpdatedBy(operator);
        return orderRepository.save(order);
    }

    // ---------------------------------------------------------------- 异常单改址（TC-WP06-001）

    /**
     * 异常单改址：未分区目的地异常的出清路径之一——改收件邮编后经异常处置回待提交重提。
     * 仅异常状态可改（正常单改址不在本口径内）；改址本身不关异常单，处置与重提仍走异常单入口。
     */
    @Transactional
    public OutboundOrder changeRecipientZip(Long tenantId, Long orderId, String newZip, String operator) {
        OutboundOrder order = getOrderForUpdate(tenantId, orderId);
        if (order.getOmsStatus() != OutboundOrder.OmsStatus.ABNORMAL) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "仅异常单可改址");
        }
        if (newZip == null || newZip.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "新邮编不能为空");
        }
        order.setRecipientZip(newZip);
        order.setUpdatedBy(operator);
        return orderRepository.save(order);
    }

    // ---------------------------------------------------------------- 异常单改渠道（TC-WP05-011）

    /**
     * 异常单改渠道：改到「自上传面单」渠道时面单文件必填，缺文件报红拦截，
     * 不得以其他文件冒用——文件引用随单保存、由处置环节核验。
     */
    @Transactional
    public OutboundOrder changeChannel(Long tenantId, Long orderId, String channelCode,
                                       OutboundOrder.ChannelType channelType, String labelFileRef,
                                       String operator) {
        OutboundOrder order = getOrderForUpdate(tenantId, orderId);
        if (order.getOmsStatus() != OutboundOrder.OmsStatus.ABNORMAL) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "仅异常单可改渠道");
        }
        if (channelType == OutboundOrder.ChannelType.UPLOAD_LABEL
                && (labelFileRef == null || labelFileRef.isBlank())) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "改上传面单渠道必须上传面单文件（面单文件必填）");
        }
        order.setChannelCode(channelCode);
        order.setChannelType(channelType);
        if (labelFileRef != null) {
            order.setLabelFileRef(labelFileRef);
        }
        order.setUpdatedBy(operator);
        return orderRepository.save(order);
    }

    // ------------------------------------------------ OMS id 型动作归属（深挖三轮）

    /**
     * OMS 动作面归属守卫：账号定归属客户，他客户单据按不存在处理（404，
     * 不泄露存在性）；动作语义沿各既有方法，OMP/WMS/集成内部调用不受影响。
     */
    private void requireOwnedByAccount(Long tenantId, String account, Long orderId) {
        var acc = accessGuard.resolveAccount(tenantId, account);
        OutboundOrder order = getOrder(tenantId, orderId);
        if (!acc.getCustomerId().equals(order.getCustomerId())) {
            throw new BizException(ErrorCode.NOT_FOUND, "出库单不存在: " + orderId);
        }
    }

    @Transactional
    public SubmitResult submitForCustomer(Long tenantId, String account, Long orderId) {
        requireOwnedByAccount(tenantId, account, orderId);
        return submit(tenantId, orderId, account);
    }

    @Transactional
    public OutboundOrder confirmTruncationForCustomer(Long tenantId, String account, Long orderId) {
        requireOwnedByAccount(tenantId, account, orderId);
        return confirmTruncation(tenantId, orderId, account);
    }

    @Transactional
    public OutboundOrder cancelDraftForCustomer(Long tenantId, String account, Long orderId) {
        requireOwnedByAccount(tenantId, account, orderId);
        return cancelDraft(tenantId, orderId, account);
    }

    @Transactional
    public OutboundOrder changeRecipientZipForCustomer(Long tenantId, String account, Long orderId,
                                                        String newZip) {
        requireOwnedByAccount(tenantId, account, orderId);
        return changeRecipientZip(tenantId, orderId, newZip, account);
    }

    @Transactional
    public OutboundOrder changeChannelForCustomer(Long tenantId, String account, Long orderId,
                                                   String channelCode,
                                                   OutboundOrder.ChannelType channelType,
                                                   String labelFileRef) {
        requireOwnedByAccount(tenantId, account, orderId);
        return changeChannel(tenantId, orderId, channelCode, channelType, labelFileRef, account);
    }

    // ---------------------------------------------------------------- 称重（TC-WP05-009）

    /**
     * 称重：录入实重成为计费重依据（计费重 = max(实重, 体积重合计)）；
     * 已拆包（已有包裹）的单不可再称重；重量范围 0.001–9999.999，键盘录入即本入口（§9.3 双通道）。
     */
    @Transactional
    public OutboundOrder weigh(Long tenantId, Long orderId, BigDecimal actualWeightKg, String operator) {
        OutboundOrder order = getOrderForUpdate(tenantId, orderId);
        if (actualWeightKg == null
                || actualWeightKg.compareTo(new BigDecimal("0.001")) < 0
                || actualWeightKg.compareTo(new BigDecimal("9999.999")) > 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "重量范围须在 0.001–9999.999 kg 之间: " + actualWeightKg);
        }
        boolean hasParcels = parcelRepository.findByTenantIdAndOutboundOrderIdOrderByParcelNo(tenantId, orderId)
                .stream().anyMatch(p -> p.getStatus() != OutboundParcel.Status.REMOVED);
        if (hasParcels) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "已拆包完成的出库单不可再称重");
        }
        if (order.getWmsStatus() == OutboundOrder.WmsStatus.SHIPPED
                || order.getWmsStatus() == OutboundOrder.WmsStatus.NOT_SYNCED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "当前状态不可称重: " + order.getWmsStatus());
        }
        List<OutboundLine> lines = lineRepository.findByTenantIdAndOutboundOrderId(tenantId, orderId);
        BigDecimal volumetric = validationService.volumetricWeightTotal(tenantId, order, lines);
        order.setActualWeightKg(actualWeightKg.setScale(3, RoundingMode.HALF_UP));
        order.setBillingWeightKg(actualWeightKg.max(volumetric).setScale(3, RoundingMode.HALF_UP));
        order.setUpdatedBy(operator);
        return orderRepository.save(order);
    }

    // ---------------------------------------------------------------- 打包/拆包（TC-WP05-010）

    /**
     * 装箱拆包：仅「待复核 / 待出库」可拆；每箱必填重量与长宽高；
     * 包裹序号续编于同单，OMS 侧按包裹维度可见（getOmsView）。
     */
    @Transactional
    public List<OutboundParcel> pack(Long tenantId, Long orderId, List<ParcelSpec> boxes, String operator) {
        OutboundOrder order = getOrderForUpdate(tenantId, orderId);
        if (order.getWmsStatus() != OutboundOrder.WmsStatus.PENDING_REVIEW
                && order.getWmsStatus() != OutboundOrder.WmsStatus.PENDING_OUTBOUND) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "仅待复核/待出库状态可拆包，当前: " + order.getWmsStatus());
        }
        if (boxes == null || boxes.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "至少装一箱");
        }
        List<OutboundParcel> existing = parcelRepository
                .findByTenantIdAndOutboundOrderIdOrderByParcelNo(tenantId, orderId);
        int nextNo = existing.stream().mapToInt(OutboundParcel::getParcelNo).max().orElse(0) + 1;
        List<OutboundParcel> created = new ArrayList<>();
        for (ParcelSpec box : boxes) {
            if (box.weightKg() == null || box.weightKg().signum() <= 0
                    || box.lengthCm() == null || box.lengthCm().signum() <= 0
                    || box.widthCm() == null || box.widthCm().signum() <= 0
                    || box.heightCm() == null || box.heightCm().signum() <= 0) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "每箱必填重量与长宽高（第 " + nextNo + " 箱）");
            }
            OutboundParcel parcel = new OutboundParcel();
            parcel.setTenantId(tenantId);
            parcel.setOutboundOrderId(orderId);
            parcel.setParcelNo(nextNo++);
            parcel.setWeightKg(box.weightKg());
            parcel.setLengthCm(box.lengthCm());
            parcel.setWidthCm(box.widthCm());
            parcel.setHeightCm(box.heightCm());
            parcel.setTrackingNo(box.trackingNo());
            parcel.setStatus(OutboundParcel.Status.PACKED);
            parcel.setCreatedBy(operator);
            parcel.setUpdatedBy(operator);
            created.add(parcelRepository.save(parcel));
        }
        order.setWmsStatus(OutboundOrder.WmsStatus.PENDING_OUTBOUND);
        order.setUpdatedBy(operator);
        orderRepository.save(order);
        return created;
    }

    /** 移除单个子包裹（出库前，TC-WP05-010 子包裹可单独管理）。 */
    @Transactional
    public OutboundParcel removeParcel(Long tenantId, Long orderId, int parcelNo, String operator) {
        OutboundOrder order = getOrderForUpdate(tenantId, orderId);
        OutboundParcel parcel = parcelRepository
                .findByTenantIdAndOutboundOrderIdAndParcelNo(tenantId, orderId, parcelNo)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "包裹不存在: " + parcelNo));
        if (parcel.getStatus() != OutboundParcel.Status.PACKED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "包裹当前状态不可移除: " + parcel.getStatus());
        }
        parcel.setStatus(OutboundParcel.Status.REMOVED);
        parcel.setUpdatedBy(operator);
        parcelRepository.save(parcel);
        boolean anyPacked = parcelRepository.findByTenantIdAndOutboundOrderIdOrderByParcelNo(tenantId, orderId)
                .stream().anyMatch(p -> p.getStatus() == OutboundParcel.Status.PACKED);
        if (!anyPacked && order.getWmsStatus() == OutboundOrder.WmsStatus.PENDING_OUTBOUND) {
            order.setWmsStatus(OutboundOrder.WmsStatus.PENDING_REVIEW);
            order.setUpdatedBy(operator);
            orderRepository.save(order);
        }
        return parcel;
    }

    // ---------------------------------------------------------------- 出库完成

    /** 出库完成（正常路径）：须已打包至待出库 + 已复核；扣减时点 = 此刻（规格 §6.2）。 */
    @Transactional
    public OutboundOrder completeOutbound(Long tenantId, Long orderId, String operator) {
        OutboundOrder order = getOrderForUpdate(tenantId, orderId);
        if (order.getWmsStatus() != OutboundOrder.WmsStatus.PENDING_OUTBOUND) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "仅待出库状态可完成出库，当前: " + order.getWmsStatus());
        }
        return doComplete(tenantId, order, operator);
    }

    /** 快捷出库：跳过波次/拣货/打包中间态，但复核门槛不跳（TC-WP05-007）。 */
    @Transactional
    public OutboundOrder quickOutbound(Long tenantId, Long orderId, String operator) {
        OutboundOrder order = getOrderForUpdate(tenantId, orderId);
        if (order.getWmsStatus() == OutboundOrder.WmsStatus.SHIPPED
                || order.getWmsStatus() == OutboundOrder.WmsStatus.NOT_SYNCED
                || order.getWmsStatus() == OutboundOrder.WmsStatus.ABNORMAL_HOLD) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "当前状态不可快捷出库: " + order.getWmsStatus());
        }
        return doComplete(tenantId, order, operator);
    }

    private OutboundOrder doComplete(Long tenantId, OutboundOrder order, String operator) {
        if (order.getInterceptionStatus() != OutboundOrder.InterceptionStatus.NONE) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "订单处于截单处理中，禁止出库（须先经 WMS 截单队列处置：确认截单或拒绝后继续）");
        }
        if (!order.isReviewed()) {
            throw new BizException(ErrorCode.PARCEL_NOT_REVIEWED, "包裹未复核，不可出库");
        }
        inventoryService.deductForOutbound(tenantId, order.getDocNo(), operator);
        order.setOmsStatus(OutboundOrder.OmsStatus.SHIPPED);
        order.setWmsStatus(OutboundOrder.WmsStatus.SHIPPED);
        order.setUpdatedBy(operator);
        orderRepository.save(order);
        for (OutboundParcel parcel : parcelRepository
                .findByTenantIdAndOutboundOrderIdOrderByParcelNo(tenantId, order.getId())) {
            if (parcel.getStatus() == OutboundParcel.Status.PACKED) {
                parcel.setStatus(OutboundParcel.Status.SHIPPED);
                parcel.setUpdatedBy(operator);
                parcelRepository.save(parcel);
            }
        }
        // 费用单：出库完成时生成（时点与结构属本包；金额经接缝，WP-07/WP-08 替换计算实现）
        List<OutboundLine> lines = lineRepository.findByTenantIdAndOutboundOrderId(tenantId, order.getId());
        List<OutboundParcel> parcels = parcelRepository
                .findByTenantIdAndOutboundOrderIdOrderByParcelNo(tenantId, order.getId());
        List<InboundFeeCalculator.FeeLineDraft> drafts = feeCalculator.calculate(
                        new OutboundFeeCalculator.FeeContext(order, lines, parcels, order.getBillingWeightKg()))
                .stream()
                .map(d -> new InboundFeeCalculator.FeeLineDraft(
                        d.feeItemName(), d.qty(), d.unitPrice(), d.amount(), d.feeItemId(), d.calcTrace()))
                .toList();
        com.fleexspace.inbound.domain.FeeDocument feeDoc = feeDocumentService.generateForOutbound(
                tenantId, order.getId(), order.getDocNo(),
                order.getCustomerId(), order.getWarehouseId(), drafts, operator);
        landPostDeductionExceptions(tenantId, order, feeDoc, operator);
        // §105：出库完成事件（平台单自动发货确认回传的触发点；AFTER_COMMIT 消费不阻断本事务）
        eventPublisher.publishEvent(new OutboundCompletedEvent(tenantId, order.getId(), operator));
        return order;
    }

    /**
     * 实扣落点（D0007 / 规格 §10.2 #5；TC-WP06-003 后段 + TC-WP06-004 扣费环节二次复核）：
     * 费用单已生成、余额已过账后——实扣致余额为负、或实扣超过限制下单金额时，货已出仓
     * 不可回滚，必须落 OMS 可见异常单（出清路径：充值/授信恢复后处理关闭），不得静默穿透
     * （批次 H02「扣至 −80.40 无异常单」为本落点要消除的缺陷）。未装配计费域时费用单无
     * 币种落痕（currency 为空），余额类落点跳过（过渡上下文，限额复核不依赖币种恒执行）。
     */
    private void landPostDeductionExceptions(Long tenantId, OutboundOrder order,
                                             com.fleexspace.inbound.domain.FeeDocument feeDoc, String operator) {
        if (feeDoc == null || feeDoc.getTotalAmount() == null || feeDoc.getTotalAmount().signum() <= 0) {
            return;
        }
        var customer = customerRepository.findByTenantIdAndId(tenantId, order.getCustomerId()).orElse(null);
        if (customer == null) {
            return;
        }
        BigDecimal limit = customer.getOrderLimitAmount();
        if (limit != null && limit.signum() > 0 && feeDoc.getTotalAmount().compareTo(limit) > 0) {
            OutboundException exception = new OutboundException();
            exception.setTenantId(tenantId);
            exception.setDocNo(docNoGenerator.docNo(tenantId, "OUTBOUND_EXCEPTION", "OEX"));
            exception.setOutboundOrderId(order.getId());
            exception.setType(OutboundException.Type.ORDER_LIMIT_EXCEEDED);
            exception.setReason("实扣金额 " + feeDoc.getTotalAmount().toPlainString()
                    + " 超过限制下单金额 " + limit.toPlainString()
                    + "（提交试算未覆盖实扣，扣费环节二次复核落点；费用单 " + feeDoc.getDocNo() + "）");
            exception.setStatus(OutboundException.Status.OPEN);
            exception.setOmsVisible(true);
            exception.setCreatedBy(operator);
            exception.setUpdatedBy(operator);
            exceptionRepository.save(exception);
            evaluateOrderException(tenantId, order, operator);
        }
        if (feeDoc.getCurrency() != null) {
            BigDecimal balance = customer.getBalances()
                    .getOrDefault(feeDoc.getCurrency(), BigDecimal.ZERO);
            if (balance.signum() < 0) {
                OutboundException exception = new OutboundException();
                exception.setTenantId(tenantId);
                exception.setDocNo(docNoGenerator.docNo(tenantId, "OUTBOUND_EXCEPTION", "OEX"));
                exception.setOutboundOrderId(order.getId());
                exception.setType(OutboundException.Type.BALANCE_NEGATIVE);
                exception.setReason("出库实扣后余额为负：余额 " + balance.toPlainString() + " "
                        + feeDoc.getCurrency() + "（费用单 " + feeDoc.getDocNo() + " 金额 "
                        + feeDoc.getTotalAmount().toPlainString()
                        + "）；落点=本异常单+余额预警，出清=充值/授信恢复");
                exception.setStatus(OutboundException.Status.OPEN);
                exception.setOmsVisible(true);
                exception.setCreatedBy(operator);
                exception.setUpdatedBy(operator);
                exceptionRepository.save(exception);
                evaluateOrderException(tenantId, order, operator);
            }
        }
    }

    // ---------------------------------------------------------------- 查询

    /** 深挖十轮：状态机变更一律行锁取单——并发双提交/双完成/提交 vs 取消串行化，
     *  后到者在锁后重检状态被拦，库存锁定/扣减恰一次。 */
    private OutboundOrder getOrderForUpdate(Long tenantId, Long orderId) {
        return orderRepository.findByTenantIdAndIdLocked(tenantId, orderId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "出库单不存在: " + orderId));
    }

    @Transactional(readOnly = true)
    public OutboundOrder getOrder(Long tenantId, Long orderId) {
        return orderRepository.findByTenantIdAndId(tenantId, orderId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "出库单不存在: " + orderId));
    }

    /** OMS 单据视图：含包裹维度与异常单（TC-WP05-010：OMS 必须有包裹维度可见）。 */
    @Transactional(readOnly = true)
    public OmsOrderView getOmsView(Long tenantId, Long orderId) {
        OutboundOrder order = getOrder(tenantId, orderId);
        return new OmsOrderView(order,
                lineRepository.findByTenantIdAndOutboundOrderId(tenantId, orderId),
                parcelRepository.findByTenantIdAndOutboundOrderIdOrderByParcelNo(tenantId, orderId),
                exceptionRepository.findByTenantIdAndOutboundOrderId(tenantId, orderId),
                waveCodeOf(tenantId, order.getWaveId()));
    }

    /**
     * 波次代码回填（只读呈现）：waveId → 波次单号（WaveOrder.docNo，WAV 前缀，即页面呈现的
     * 波次代码；波次实体无独立 code 字段，单号为其实物标识）。未入波次（waveId 为空）或
     * 波次不存在时回 null，不臆造。波次消散后实体仍在（状态 DISSOLVED），代码仍可回填。
     */
    private String waveCodeOf(Long tenantId, Long waveId) {
        if (waveId == null) {
            return null;
        }
        return waveRepository.findByTenantIdAndId(tenantId, waveId)
                .map(WaveOrder::getDocNo)
                .orElse(null);
    }

    /** 列表批量回填：整页订单的波次代码一次查回（waveId → docNo），避免逐单查询。 */
    private Map<Long, String> waveCodesOf(Long tenantId, List<OutboundOrder> orders) {
        Set<Long> waveIds = new LinkedHashSet<>();
        for (OutboundOrder order : orders) {
            if (order.getWaveId() != null) {
                waveIds.add(order.getWaveId());
            }
        }
        Map<Long, String> codes = new HashMap<>();
        if (!waveIds.isEmpty()) {
            for (WaveOrder wave : waveRepository.findByTenantIdAndIdIn(tenantId, waveIds)) {
                codes.put(wave.getId(), wave.getDocNo());
            }
        }
        return codes;
    }

    /** WMS 单据视图：附客户停用标记（TC-WP06-010，口径见 WmsOrderView）。 */
    @Transactional(readOnly = true)
    public WmsOrderView getWmsView(Long tenantId, Long orderId) {
        return toWmsView(getOrder(tenantId, orderId));
    }

    /**
     * OMS 行级详情（账号范围守卫版）：客户范围由账号归属决定（accessGuard.resolveAccount，
     * 与列表端点同口径）——账号不存在抛 ACCOUNT_NOT_FOUND（404）；单据不存在抛 NOT_FOUND（404）；
     * 单据客户与账号归属不一致抛 FORBIDDEN（403，与建单代下单校验同一文案口径）。
     * 此前详情端点无 account 入参、无范围守卫，本方法补齐（契约 OMS v1.0.3）。
     */
    @Transactional(readOnly = true)
    public OmsOrderView getOmsViewForAccount(Long tenantId, String account, Long orderId) {
        var acc = accessGuard.resolveAccount(tenantId, account);
        OutboundOrder order = getOrder(tenantId, orderId);
        if (!acc.getCustomerId().equals(order.getCustomerId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "账号与单据客户不一致，不可查看他人单据");
        }
        return getOmsView(tenantId, orderId);
    }

    /**
     * WMS 行级详情（仓库维度，与列表端点同口径）：单据不属于入参仓库时按不存在处理
     * （NOT_FOUND，不泄露他仓单据存在性）；行级内容口径见 WmsOrderDetailView（契约 WMS v1.0.4）。
     */
    @Transactional(readOnly = true)
    public WmsOrderDetailView getWmsDetail(Long tenantId, Long warehouseId, Long orderId) {
        OutboundOrder order = getOrder(tenantId, orderId);
        if (!order.getWarehouseId().equals(warehouseId)) {
            throw new BizException(ErrorCode.NOT_FOUND, "出库单不存在: " + orderId);
        }
        WmsOrderView base = toWmsView(order);
        return new WmsOrderDetailView(order, base.customerDisabled(), base.disabledNotice(),
                lineRepository.findByTenantIdAndOutboundOrderId(tenantId, orderId),
                parcelRepository.findByTenantIdAndOutboundOrderIdOrderByParcelNo(tenantId, orderId),
                base.waveCode());
    }

    /** WMS 处理队列：本仓全部在途出库单（待处理/拣货中/待复核/待出库/异常挂起），逐单附停用标记。 */
    @Transactional(readOnly = true)
    public List<WmsOrderView> wmsProcessingQueue(Long tenantId, Long warehouseId) {
        List<OutboundOrder.WmsStatus> inFlight = List.of(
                OutboundOrder.WmsStatus.PENDING, OutboundOrder.WmsStatus.PICKING,
                OutboundOrder.WmsStatus.PENDING_REVIEW, OutboundOrder.WmsStatus.PENDING_OUTBOUND,
                OutboundOrder.WmsStatus.ABNORMAL_HOLD);
        List<OutboundOrder> orders = inFlight.stream()
                .flatMap(s -> orderRepository
                        .findByTenantIdAndWarehouseIdAndWmsStatus(tenantId, warehouseId, s).stream())
                .toList();
        Map<Long, String> waveCodes = waveCodesOf(tenantId, orders);
        return orders.stream()
                .map(o -> toWmsView(o, o.getWaveId() == null ? null : waveCodes.get(o.getWaveId())))
                .toList();
    }

    private WmsOrderView toWmsView(OutboundOrder order) {
        return toWmsView(order, waveCodeOf(order.getTenantId(), order.getWaveId()));
    }

    private WmsOrderView toWmsView(OutboundOrder order, String waveCode) {
        boolean disabled = customerRepository.findByTenantIdAndId(order.getTenantId(), order.getCustomerId())
                .map(c -> c.getStatus() == Customer.Status.DISABLED)
                .orElse(false);
        return new WmsOrderView(order, disabled,
                disabled ? "客户已停用：在途作业不冻结、照常处理，本标记全程可见（规格 §8.3）" : null,
                waveCode);
    }

    /**
     * OMS 出库单列表（客户维度，联调轮契约缺口补齐，契约 OMS v1.0.2）：
     * 客户范围由登录账号归属决定（accessGuard.resolveAccount），不接受自报 customerId——
     * 客户只能见自己的单；status 非空时按 OMS 状态筛选。只读列表不要求下单权限
     * （下单权限是写路径口径，D0004），子账号可见范围与既有 OMS 读端点一致（客户维度）。
     * v1.0.19 起回视图行 OmsOrderListView（单头 + waveCode 批量回填，复用 waveCodesOf，
     * 与 listWmsOrders 同构）：响应行形状由裸实体改为 {order, waveCode}——形状变更
     * 消费方影响见 backend/README §64（前端 DTO 映射与 QA 自动化各有一处待同步）。
     */
    @Transactional(readOnly = true)
    public List<OmsOrderListView> listOmsOrders(Long tenantId, String account, OutboundOrder.OmsStatus status) {
        var acc = accessGuard.resolveAccount(tenantId, account);
        List<OutboundOrder> orders = status == null
                ? orderRepository.findByTenantIdAndCustomerId(tenantId, acc.getCustomerId())
                : orderRepository.findByTenantIdAndCustomerIdAndOmsStatus(tenantId, acc.getCustomerId(), status);
        Map<Long, String> waveCodes = waveCodesOf(tenantId, orders);
        return orders.stream()
                .map(o -> new OmsOrderListView(o, o.getWaveId() == null ? null : waveCodes.get(o.getWaveId())))
                .toList();
    }

    /**
     * WMS 出库单列表（按仓，联调轮契约缺口补齐，契约 WMS v1.0.3）：与入库单列表
     * GET /api/wms/inbound-orders 同构（warehouseId + 可选 status）；status 按 WMS 状态
     * 筛选，已出库页签取 status=SHIPPED。不并入 processing-queue：队列是在途工作集
     * 语义（终态单不入队），列表是全量台账语义，两者分开避免前端既有队列消费口径漂移。
     * 返回 WmsOrderView 与队列/详情同构（附客户停用标记）。
     */
    @Transactional(readOnly = true)
    public List<WmsOrderView> listWmsOrders(Long tenantId, Long warehouseId, OutboundOrder.WmsStatus status) {
        List<OutboundOrder> orders = status == null
                ? orderRepository.findByTenantIdAndWarehouseId(tenantId, warehouseId)
                : orderRepository.findByTenantIdAndWarehouseIdAndWmsStatus(tenantId, warehouseId, status);
        Map<Long, String> waveCodes = waveCodesOf(tenantId, orders);
        return orders.stream()
                .map(o -> toWmsView(o, o.getWaveId() == null ? null : waveCodes.get(o.getWaveId())))
                .toList();
    }

    /**
     * OMS 异常队列（客户维度）：本客户全部**待处置**（OPEN）可见异常单（§10.1 队列落点）。
     * 队列语义 = 待办：已出清（RESOLVED/CANCELLED）的异常单退出队列，历史经
     * {@link #getOmsView} 的 exceptions 全量可见，不丢失。（WP-06 修正：WP-05 初版未按
     * 状态过滤，已关闭异常单会永久滞留队列，与 TC-WP06-011「异常集合正确减少」口径冲突。）
     */
    @Transactional(readOnly = true)
    public List<OutboundException> omsExceptionQueue(Long tenantId, Long customerId) {
        return exceptionRepository.findByTenantIdAndOmsVisibleTrue(tenantId).stream()
                .filter(e -> e.getStatus() == OutboundException.Status.OPEN)
                .filter(e -> orderRepository.findByTenantIdAndId(tenantId, e.getOutboundOrderId())
                        .map(o -> o.getCustomerId().equals(customerId)).orElse(false))
                .toList();
    }

    /**
     * OMS 产品选择器（§9.2 + TC-WP05-002）：只列正品可用库存 > 0 的产品；
     * 次品库存独立记账、不可被出库单选中——只有次品库存的产品不出现在选择器内。
     */
    @Transactional(readOnly = true)
    public List<SelectableProduct> listSelectableProducts(Long tenantId, Long customerId, Long warehouseId) {
        List<SelectableProduct> result = new ArrayList<>();
        for (Product product : productRepository.findByTenantIdAndCustomerId(tenantId, customerId)) {
            if (product.isRetired()) {
                continue;
            }
            int available = availablePositiveQty(tenantId, customerId, warehouseId, product.getId());
            if (available > 0) {
                result.add(new SelectableProduct(product.getId(), product.getSku(), available));
            }
        }
        return result;
    }

    private int availablePositiveQty(Long tenantId, OutboundOrder order, Long productId) {
        return availablePositiveQty(tenantId, order.getCustomerId(), order.getWarehouseId(), productId);
    }

    private int availablePositiveQty(Long tenantId, Long customerId, Long warehouseId, Long productId) {
        return inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(tenantId, customerId, warehouseId, productId)
                .stream()
                .filter(r -> r.getQuality() == Inventory.Quality.POSITIVE)
                // 深挖十五轮：盘点冻结行不可锁定，截断判定/可选产品可用量与锁定候选同口径排除
                .filter(r -> r.getStocktakeId() == null)
                .mapToInt(Inventory::getQtyAvailable)
                .sum();
    }

    // ---- 池放行事务边界重构（承接 backend/README §131 登记）----
    // 以下 InPoolTx 包装供订单池/预报池放行在外层持锁事务内以 JDBC savepoint
    // 隔离单步失败：noRollbackFor 使 BizException 不毒化外层事务，失败步的
    // 部分写入由调用方回滚 savepoint 清除，外层仍可提交 RELEASE_HELD 落点。
    // 禁止在无 savepoint 的事务中调用（失败步部分写入会随提交落库）。

    @Transactional(noRollbackFor = BizException.class)
    public OutboundOrder createOrderForExternalSourceInPoolTx(Long tenantId,
            CreateOutboundCommand cmd, String operator) {
        return createOrderForExternalSource(tenantId, cmd, operator);
    }

    @Transactional(noRollbackFor = BizException.class)
    public SubmitResult submitInPoolTx(Long tenantId, Long orderId, String operator) {
        return submit(tenantId, orderId, operator);
    }

    @Transactional(noRollbackFor = BizException.class)
    public OutboundOrder cancelDraftInPoolTx(Long tenantId, Long orderId, String operator) {
        return cancelDraft(tenantId, orderId, operator);
    }
}
