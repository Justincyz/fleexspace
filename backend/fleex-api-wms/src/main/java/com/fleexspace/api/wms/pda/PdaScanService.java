package com.fleexspace.api.wms.pda;

import com.fleexspace.common.error.BizException;
import com.fleexspace.masterdata.domain.PdaDevice;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.PutawayLine;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inbound.repo.PutawayLineRepository;
import com.fleexspace.inbound.repo.PutawayOrderRepository;
import com.fleexspace.inbound.service.ArrivalScanService;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.inbound.service.PutawayService;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import com.fleexspace.outbound.domain.WaveOrder;
import com.fleexspace.outbound.domain.WavePickLine;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.repo.WaveOrderRepository;
import com.fleexspace.outbound.service.ReviewService;
import com.fleexspace.outbound.service.WaveService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * PDA 扫码服务（设计 §5.2）：条码解析、动作统一提交、离线批量补传、任务队列。
 * 业务规则不复制——动作转调既有服务层（到仓/收货/上架/复核），守卫与异常落点全走既有口径；
 * 每扫必有三态回执（ACCEPTED/REJECTED/NEEDS_CONFIRM），(deviceId, clientActionId) 幂等。
 * 一期动作：ARRIVAL_SCAN/RECEIVE_BOX/PUTAWAY_LINE/PICK_CONFIRM/REVIEW_SCAN；
 * STOCKTAKE_COUNT/TRANSFER/RETURN_COUNT 为二期范围，明示拒绝不静默（设计 §8 分期）。
 */
@Service
public class PdaScanService {

    public enum CodeType { TRACKING_NO, SKU, LOCATION, BOX, DOC_NO, DEVICE_BIND, UNKNOWN }
    public enum Result { ACCEPTED, REJECTED, NEEDS_CONFIRM }

    public record ResolveResult(CodeType codeType, boolean found, String summary, String refType,
                                Long refId, List<String> availableActions, String hint) {}
    public record ActionCommand(String clientActionId, String action, String barcode, Long refId,
                                Integer qty, String locationBarcode, Instant scannedAt) {}
    public record Receipt(String clientActionId, Result result, String message, boolean duplicate) {}
    public record TaskItem(String taskType, String refType, Long refId, String docNo,
                           String summary, Instant createdAt) {}

    private final PdaScanActionRepository actionRepository;
    private final ArrivalScanService arrivalScanService;
    private final InboundService inboundService;
    private final PutawayService putawayService;
    private final ReviewService reviewService;
    private final WaveService waveService;
    private final InboundOrderRepository inboundOrderRepository;
    private final PutawayLineRepository putawayLineRepository;
    private final PutawayOrderRepository putawayOrderRepository;
    private final OutboundOrderRepository outboundOrderRepository;
    private final WaveOrderRepository waveOrderRepository;
    private final ProductRepository productRepository;
    private final LocationRepository locationRepository;
    private final ZoneRepository zoneRepository;
    private final WarehouseRepository warehouseRepository;
    private final TransactionTemplate requiresNewTx;

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    public PdaScanService(PdaScanActionRepository actionRepository,
                          ArrivalScanService arrivalScanService, InboundService inboundService,
                          PutawayService putawayService, ReviewService reviewService,
                          WaveService waveService, InboundOrderRepository inboundOrderRepository,
                          PutawayLineRepository putawayLineRepository,
                          PutawayOrderRepository putawayOrderRepository,
                          OutboundOrderRepository outboundOrderRepository,
                          WaveOrderRepository waveOrderRepository,
                          ProductRepository productRepository, LocationRepository locationRepository,
                          ZoneRepository zoneRepository, WarehouseRepository warehouseRepository,
                          PlatformTransactionManager transactionManager) {
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.actionRepository = actionRepository;
        this.arrivalScanService = arrivalScanService;
        this.inboundService = inboundService;
        this.putawayService = putawayService;
        this.reviewService = reviewService;
        this.waveService = waveService;
        this.inboundOrderRepository = inboundOrderRepository;
        this.putawayLineRepository = putawayLineRepository;
        this.putawayOrderRepository = putawayOrderRepository;
        this.outboundOrderRepository = outboundOrderRepository;
        this.waveOrderRepository = waveOrderRepository;
        this.productRepository = productRepository;
        this.locationRepository = locationRepository;
        this.zoneRepository = zoneRepository;
        this.warehouseRepository = warehouseRepository;
    }

    // ---------------------------------------------------------- 条码解析

    @Transactional(readOnly = true)
    public ResolveResult resolve(Long tenantId, Long warehouseId, String barcode, String context) {
        String code = barcode == null ? "" : barcode.trim();
        // 库位码：LOC-<仓库码>-<库位编码>（设计 §5.3）或裸库位编码
        Location location = findLocation(tenantId, warehouseId, code);
        if (location != null) {
            return new ResolveResult(CodeType.LOCATION, true, "库位 " + location.getCode(),
                    "LOCATION", location.getId(), List.of("PUTAWAY_LINE", "TRANSFER"),
                    contextHint(context, "LOCATION"));
        }
        var inboundByDoc = inboundOrderRepository.findByTenantIdAndDocNo(tenantId, code)
                .filter(o -> o.getWarehouseId().equals(warehouseId));
        if (inboundByDoc.isPresent()) {
            InboundOrder o = inboundByDoc.get();
            return new ResolveResult(CodeType.DOC_NO, true, "入库单 " + o.getDocNo() + "（" + o.getStatus() + "）",
                    "INBOUND_ORDER", o.getId(), List.of("ARRIVAL_SCAN", "RECEIVE_BOX"), null);
        }
        var outboundByDoc = outboundOrderRepository.findByTenantIdAndDocNo(tenantId, code)
                .filter(o -> o.getWarehouseId().equals(warehouseId));
        if (outboundByDoc.isPresent()) {
            return new ResolveResult(CodeType.DOC_NO, true, "出库单 " + code,
                    "OUTBOUND_ORDER", outboundByDoc.get().getId(), List.of("REVIEW_SCAN"), null);
        }
        var waveByDoc = waveOrderRepository.findByTenantIdAndDocNo(tenantId, code)
                .filter(o -> o.getWarehouseId().equals(warehouseId));
        if (waveByDoc.isPresent()) {
            return new ResolveResult(CodeType.DOC_NO, true, "波次 " + code,
                    "WAVE_ORDER", waveByDoc.get().getId(), List.of("PICK_CONFIRM"), null);
        }
        Product product = findProduct(tenantId, code);
        if (product != null) {
            return new ResolveResult(CodeType.SKU, true,
                    "产品 " + product.getSku() + " " + (product.getName() == null ? "" : product.getName()),
                    "PRODUCT", product.getId(),
                    List.of("RECEIVE_BOX", "PICK_CONFIRM", "REVIEW_SCAN"), contextHint(context, "SKU"));
        }
        if (!inboundOrderRepository.findByTenantIdAndWarehouseIdAndTrackingNo(tenantId, warehouseId, code).isEmpty()) {
            InboundOrder o = inboundOrderRepository
                    .findByTenantIdAndWarehouseIdAndTrackingNo(tenantId, warehouseId, code).get(0);
            return new ResolveResult(CodeType.TRACKING_NO, true, "跟踪号命中入库单 " + o.getDocNo(),
                    "INBOUND_ORDER", o.getId(), List.of("ARRIVAL_SCAN"), null);
        }
        return new ResolveResult(CodeType.UNKNOWN, false, null, null, null, List.of(),
                "未识别条码：" + code + "，请核对是否扫错码或未预报（到仓扫描可建认领单）");
    }

    private String contextHint(String context, String actualType) {
        if (context == null) return null;
        boolean mismatch = ("RECEIVING".equals(context) && "LOCATION".equals(actualType))
                || ("PUTAWAY".equals(context) && "SKU".equals(actualType));
        return mismatch ? "这是" + ("LOCATION".equals(actualType) ? "库位码" : "产品码")
                + "，当前作业（" + context + "）请核对扫码对象" : null;
    }

    // ---------------------------------------------------------- 动作提交 / 补传

    /**
     * 深挖二十九轮编排化：本方法不带事务。execute 在 REQUIRES_NEW 独立事务内
     * 执行（下游服务事务并入该事务），BizException 在事务外 catch 转 REJECTED
     * 回执；动作日志再以独立事务落库。此前 submit 全程一个事务，下游拒绝
     * 把事务标 rollback-only，日志 save 后提交抛 UnexpectedRollbackException
     * 变 500 且日志丢失——「每扫必有三态回执」不成立。batchSync 逐条复用本编排。
     */
    public Receipt submit(Long tenantId, PdaDevice device, String employeeAccount, ActionCommand cmd) {
        // 深挖五十三轮幂等串行化：advisory 事务锁按租户+设备+clientActionId
        // 串行化先查后执行——此前并发同键双双判无既有、双执行且日志撞
        // 唯一约束变 500。外层锁事务只持锁，execute/日志仍各自 REQUIRES_NEW
        // 独立提交，输家等赢家外层提交后命中既有回执 duplicate。
        return requiresNewTx.execute(status -> {
            entityManager.createNativeQuery(
                            "select pg_advisory_xact_lock(hashtextextended(:k, 0))")
                    .setParameter("k", "pda-scan:" + tenantId + ":" + device.getId()
                            + ":" + cmd.clientActionId())
                    .getSingleResult();
            return submitLocked(tenantId, device, employeeAccount, cmd);
        });
    }

    private Receipt submitLocked(Long tenantId, PdaDevice device, String employeeAccount,
                                 ActionCommand cmd) {
        var prior = actionRepository.findByTenantIdAndDeviceIdAndClientActionId(
                tenantId, device.getId(), cmd.clientActionId());
        if (prior.isPresent()) {
            PdaScanAction p = prior.get();
            return new Receipt(p.getClientActionId(), Result.valueOf(p.getResult()), p.getMessage(), true);
        }
        Receipt receipt;
        try {
            receipt = requiresNewTx.execute(status -> execute(tenantId, device, employeeAccount, cmd));
        } catch (BizException ex) {
            receipt = new Receipt(cmd.clientActionId(), Result.REJECTED, ex.getMessage(), false);
        }
        Receipt finalReceipt = receipt;
        requiresNewTx.executeWithoutResult(status -> {
            PdaScanAction log = new PdaScanAction();
            log.setTenantId(tenantId);
            log.setDeviceId(device.getId());
            log.setWarehouseId(device.getWarehouseId());
            log.setClientActionId(cmd.clientActionId());
            log.setAction(cmd.action());
            log.setBarcode(cmd.barcode());
            log.setRefId(cmd.refId());
            log.setResult(finalReceipt.result().name());
            log.setMessage(finalReceipt.message());
            log.setEmployeeAccount(employeeAccount);
            log.setScannedAt(cmd.scannedAt());
            log.setCreatedBy(employeeAccount);
            log.setUpdatedBy(employeeAccount);
            actionRepository.save(log);
        });
        return receipt;
    }

    /** 离线批量补传：逐条独立提交、逐条回执同序，冲突明示不静默丢弃（设计 §6）。 */
    public List<Receipt> batchSync(Long tenantId, PdaDevice device, String employeeAccount,
                                   List<ActionCommand> commands) {
        List<Receipt> receipts = new ArrayList<>();
        for (ActionCommand cmd : commands) {
            receipts.add(submit(tenantId, device, employeeAccount, cmd));
        }
        return receipts;
    }

    private Receipt execute(Long tenantId, PdaDevice device, String operator, ActionCommand cmd) {
        String barcode = cmd.barcode() == null ? "" : cmd.barcode().trim();
        return switch (cmd.action()) {
            case "ARRIVAL_SCAN" -> {
                var r = arrivalScanService.scan(tenantId, device.getWarehouseId(), barcode, operator);
                if (r.found()) {
                    yield new Receipt(cmd.clientActionId(), Result.ACCEPTED,
                            "到仓命中（" + r.matchType() + "）", false);
                }
                yield new Receipt(cmd.clientActionId(), Result.NEEDS_CONFIRM,
                        "未预报包裹，可建认领单后继续", false);
            }
            case "RECEIVE_BOX" -> {
                if (cmd.refId() == null) {
                    yield new Receipt(cmd.clientActionId(), Result.NEEDS_CONFIRM,
                            "请先扫入库单号确定收货单据", false);
                }
                Product product = findProduct(tenantId, barcode);
                if (product == null) {
                    yield new Receipt(cmd.clientActionId(), Result.REJECTED,
                            "产品条码未识别：" + barcode, false);
                }
                int qty = cmd.qty() == null || cmd.qty() <= 0 ? 1 : cmd.qty();
                String boxMark = "PDA-" + cmd.clientActionId();
                if (boxMark.length() > 64) boxMark = boxMark.substring(0, 64);
                inboundService.receiveBox(tenantId, cmd.refId(), boxMark, product.getId(), qty,
                        false, barcode, false, operator);
                yield new Receipt(cmd.clientActionId(), Result.ACCEPTED,
                        "收货 " + product.getSku() + " ×" + qty, false);
            }
            case "PUTAWAY_LINE" -> {
                if (cmd.refId() == null || cmd.locationBarcode() == null) {
                    yield new Receipt(cmd.clientActionId(), Result.NEEDS_CONFIRM,
                            "上架须带上架行与目标库位码", false);
                }
                PutawayLine line = putawayLineRepository.findByTenantIdAndId(tenantId, cmd.refId())
                        .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "上架行不存在"));
                Location location = findLocation(tenantId, device.getWarehouseId(), cmd.locationBarcode().trim());
                if (location == null) {
                    yield new Receipt(cmd.clientActionId(), Result.REJECTED,
                            "库位码未识别：" + cmd.locationBarcode(), false);
                }
                int qty = cmd.qty() == null || cmd.qty() <= 0
                        ? line.getPlannedQty() - line.getDoneQty() : cmd.qty();
                putawayService.completeLine(tenantId, line.getPutawayOrderId(), line.getId(),
                        location.getId(), qty, operator);
                yield new Receipt(cmd.clientActionId(), Result.ACCEPTED,
                        "上架至 " + location.getCode() + " ×" + qty, false);
            }
            case "PICK_CONFIRM" -> {
                if (cmd.refId() == null) {
                    yield new Receipt(cmd.clientActionId(), Result.NEEDS_CONFIRM,
                            "请先扫波次单号确定拣货波次", false);
                }
                Product product = findProduct(tenantId, barcode);
                boolean inList = product != null && waveService
                        .pickList(tenantId, cmd.refId(), WavePickLine.ViewType.SUMMARY).stream()
                        .anyMatch(l -> product.getId().equals(l.getProductId()));
                yield inList
                        ? new Receipt(cmd.clientActionId(), Result.ACCEPTED,
                                "拣货确认 " + product.getSku() + "（波次完成仍走完成拣货）", false)
                        : new Receipt(cmd.clientActionId(), Result.REJECTED,
                                "该产品不在本波次拣货清单：" + barcode, false);
            }
            case "REVIEW_SCAN" -> {
                if (cmd.refId() == null) {
                    yield new Receipt(cmd.clientActionId(), Result.NEEDS_CONFIRM,
                            "请先扫出库单号确定复核单据", false);
                }
                reviewService.scanItem(tenantId, cmd.refId(), barcode,
                        ReviewService.EntryChannel.SCAN, operator);
                yield new Receipt(cmd.clientActionId(), Result.ACCEPTED, "复核扫码已记录", false);
            }
            case "STOCKTAKE_COUNT", "TRANSFER", "RETURN_COUNT" ->
                    new Receipt(cmd.clientActionId(), Result.REJECTED,
                            "该作业为 PDA 二期范围，一期请走桌面 WMS", false);
            default -> new Receipt(cmd.clientActionId(), Result.REJECTED,
                    "未知扫码动作：" + cmd.action(), false);
        };
    }

    // ---------------------------------------------------------- 任务队列

    @Transactional(readOnly = true)
    public List<TaskItem> nextTasks(Long tenantId, Long warehouseId, int limit) {
        int cap = Math.max(1, Math.min(limit, 200));
        // 深挖五十八轮（§176 登记接续）：分页下推——每类按创建时间升序只取
        // 最老 cap 条（全局最老 cap 必在各类最老 cap 之内），积压再大也不
        // 全量加载/N+1 派生；深挖五十六轮全局最老优先口径不变。
        var page = org.springframework.data.domain.PageRequest.of(0, cap);
        List<TaskItem> tasks = new ArrayList<>();
        for (InboundOrder o : inboundOrderRepository
                .findByTenantIdAndWarehouseIdAndStatusInOrderByCreatedAtAscIdAsc(
                        tenantId, warehouseId,
                        List.of(InboundOrder.Status.SUBMITTED, InboundOrder.Status.RECEIVING),
                        page)) {
            tasks.add(new TaskItem("RECEIVING", "INBOUND_ORDER", o.getId(), o.getDocNo(),
                    "待收货入库单 " + o.getDocNo(), o.getCreatedAt()));
        }
        // 上架单无仓库字段，经入库单（已收货/上架中）派生本仓待上架（仓储层 join 限量）
        for (var po : putawayOrderRepository.findPendingByWarehouseOldestFirst(
                tenantId, warehouseId,
                List.of(InboundOrder.Status.RECEIVED, InboundOrder.Status.PUTAWAY_IN_PROGRESS),
                List.of(com.fleexspace.inbound.domain.PutawayOrder.Status.PENDING,
                        com.fleexspace.inbound.domain.PutawayOrder.Status.IN_PROGRESS),
                page)) {
            tasks.add(new TaskItem("PUTAWAY", "PUTAWAY_ORDER", po.getId(), po.getDocNo(),
                    "待上架单 " + po.getDocNo(), po.getCreatedAt()));
        }
        for (WaveOrder w : waveOrderRepository
                .findByTenantIdAndWarehouseIdAndStatusOrderByCreatedAtAscIdAsc(
                        tenantId, warehouseId, WaveOrder.Status.OPEN, page)) {
            tasks.add(new TaskItem("PICKING", "WAVE_ORDER", w.getId(), w.getDocNo(),
                    "待拣波次 " + w.getDocNo(), w.getCreatedAt()));
        }
        // 深挖五十六轮（§149 PDA 任务饿死销项）：三类任务全局按创建时间最老优先
        // 再截断——此前按收货→上架→拣货拼接截断，收货积压达 cap 时上架/拣货
        // 永不入列；最老优先保证任何任务随队列出清终入列，新单不插队。
        tasks.sort(java.util.Comparator.comparing(TaskItem::createdAt,
                java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())));
        return tasks.stream().limit(cap).toList();
    }

    // ---------------------------------------------------------- 解析辅助

    private Product findProduct(Long tenantId, String code) {
        var byBarcode = productRepository.findByTenantIdAndBarcode(tenantId, code);
        if (!byBarcode.isEmpty()) return byBarcode.get(0);
        var bySku = productRepository.findByTenantIdAndSku(tenantId, code);
        return bySku.isEmpty() ? null : bySku.get(0);
    }

    private Location findLocation(Long tenantId, Long warehouseId, String code) {
        String locCode = code;
        if (code.toUpperCase(Locale.ROOT).startsWith("LOC-")) {
            String rest = code.substring(4);
            Warehouse warehouse = warehouseRepository.findByTenantIdAndId(tenantId, warehouseId).orElse(null);
            if (warehouse != null && rest.toUpperCase(Locale.ROOT)
                    .startsWith(warehouse.getCode().toUpperCase(Locale.ROOT) + "-")) {
                locCode = rest.substring(warehouse.getCode().length() + 1);
            } else {
                int dash = rest.lastIndexOf('-');
                locCode = dash >= 0 ? rest.substring(dash + 1) : rest;
            }
        }
        for (Zone zone : zoneRepository.findByTenantIdAndWarehouseId(tenantId, warehouseId)) {
            var loc = locationRepository.findByTenantIdAndZoneIdAndCode(tenantId, zone.getId(), locCode);
            if (loc.isPresent()) return loc.get();
        }
        return null;
    }
}
