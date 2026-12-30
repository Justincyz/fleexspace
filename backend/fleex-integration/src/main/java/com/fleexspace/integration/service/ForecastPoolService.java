package com.fleexspace.integration.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.FeeDocumentLine;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inbound.repo.ReturnOrderRepository;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.inbound.service.ReturnService;
import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.domain.ForecastPoolEntry;
import com.fleexspace.integration.domain.ForecastPoolLine;
import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.domain.IntegrationExceptionRecord;
import com.fleexspace.integration.domain.IntegrationMessage;
import com.fleexspace.integration.domain.IntegrationPairing;
import com.fleexspace.integration.repo.ForecastPoolEntryRepository;
import com.fleexspace.integration.repo.ForecastPoolLineRepository;
import com.fleexspace.integration.repo.IntegrationMessageRepository;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.outbound.service.OutboundDocNoGenerator;
import com.fleexspace.platform.service.AuditService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 预报池与预报推单摄入（盘点 A2，规格 §11.3 同管道纪律）：
 * 入库预报/退件预报先进预报池（接单 ≠ 已建入库/退件单）、连接 directRelease
 * 规则可配直通、未知 SKU 自动建档待审核整单挂起、业务身份键强制去重
 * （同预报类型内）、重复推单返回原单、校验失败结构化回执 + 异常落点。
 * 放行转核心单据走同一建单链：入库单建单→提交→审核推进至待入库
 * （SUBMITTED，收货作业面可见），退件单建单为 FORECAST 未到仓；
 * 停用仓/产品归属等核心校验不因来源绕过。服务商退件无推单入口
 * （系统自动归类，批次 L3 口径），摄入结构化拒绝。
 */
@Service
public class ForecastPoolService {

    /** 明细行上限与订单池同口径（契约 maxItems 100）。 */
    static final int MAX_LINES = 100;

    public record InboundForecastCommand(String externalForecastNo, String businessIdentityKey,
                                         String externalWarehouseCode, String trackingNo,
                                         String arrivalType, String loadingType,
                                         List<OrderPoolService.PushLine> lines,
                                         String expectedArrivalDate) {
    }

    public record ReturnForecastCommand(String externalForecastNo, String businessIdentityKey,
                                        String externalWarehouseCode, String trackingNo,
                                        String returnType, String removalOrderNo, Boolean fba,
                                        List<OrderPoolService.PushLine> lines) {
    }

    /** 结构化回执：逐单成败明示，不整批回滚。 */
    public record ForecastReceipt(String outcome, String poolDocNo, String forecastType,
                                  String externalForecastNo, String status, boolean duplicate,
                                  List<String> errors, String documentDocNo) {
    }

    public record ForecastPoolView(ForecastPoolEntry entry, List<ForecastPoolLine> lines) {
    }

    public record ForecastStatusView(String poolDocNo, String forecastType,
                                     String externalForecastNo, String poolStatus,
                                     String documentDocNo, String documentStatus,
                                     String arrivalStatus, String trackingNo,
                                     String holdReason) {
    }

    /** 两类预报归一后的摄入形态（类型专属字段互斥落池）。 */
    private record Normalized(ForecastPoolEntry.ForecastType type, String externalForecastNo,
                              String businessIdentityKey, String externalWarehouseCode,
                              String trackingNo, String arrivalType, String loadingType,
                              String expectedArrivalDate,
                              String returnType, String removalOrderNo, boolean fba,
                              List<OrderPoolService.PushLine> lines) {
    }

    private final ForecastPoolEntryRepository poolRepository;
    private final ForecastPoolLineRepository lineRepository;
    private final IntegrationMessageRepository messageRepository;
    private final IntegrationConnectionService connectionService;
    private final IntegrationSupportService supportService;
    private final IntegrationOutboxService outboxService;
    private final ProductRepository productRepository;
    private final WarehouseRepository warehouseRepository;
    private final InboundService inboundService;
    private final ReturnService returnService;
    private final InboundOrderRepository inboundOrderRepository;
    private final ReturnOrderRepository returnOrderRepository;
    private final OutboundDocNoGenerator docNoGenerator;
    private final AuditService auditService;
    private final FeeDocumentRepository feeDocumentRepository;
    private final TransactionTemplate tx;
    @PersistenceContext
    private EntityManager entityManager;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ForecastPoolService(ForecastPoolEntryRepository poolRepository,
                               ForecastPoolLineRepository lineRepository,
                               IntegrationMessageRepository messageRepository,
                               IntegrationConnectionService connectionService,
                               IntegrationSupportService supportService,
                               IntegrationOutboxService outboxService,
                               ProductRepository productRepository,
                               WarehouseRepository warehouseRepository,
                               InboundService inboundService,
                               ReturnService returnService,
                               InboundOrderRepository inboundOrderRepository,
                               ReturnOrderRepository returnOrderRepository,
                               OutboundDocNoGenerator docNoGenerator,
                               AuditService auditService,
                               FeeDocumentRepository feeDocumentRepository,
                               PlatformTransactionManager transactionManager) {
        this.poolRepository = poolRepository;
        this.lineRepository = lineRepository;
        this.messageRepository = messageRepository;
        this.connectionService = connectionService;
        this.supportService = supportService;
        this.outboxService = outboxService;
        this.productRepository = productRepository;
        this.warehouseRepository = warehouseRepository;
        this.inboundService = inboundService;
        this.returnService = returnService;
        this.inboundOrderRepository = inboundOrderRepository;
        this.returnOrderRepository = returnOrderRepository;
        this.docNoGenerator = docNoGenerator;
        this.auditService = auditService;
        this.feeDocumentRepository = feeDocumentRepository;
        this.tx = new TransactionTemplate(transactionManager);
    }

    // ------------------------------------------------------------ 摄入

    public ForecastReceipt pushInbound(IntegrationConnection conn, InboundForecastCommand cmd,
                                       String rawBody) {
        return push(conn, new Normalized(ForecastPoolEntry.ForecastType.INBOUND,
                cmd.externalForecastNo(), cmd.businessIdentityKey(), cmd.externalWarehouseCode(),
                cmd.trackingNo(), cmd.arrivalType(), cmd.loadingType(),
                cmd.expectedArrivalDate(), null, null, false,
                cmd.lines()), rawBody);
    }

    public ForecastReceipt pushReturn(IntegrationConnection conn, ReturnForecastCommand cmd,
                                      String rawBody) {
        return push(conn, new Normalized(ForecastPoolEntry.ForecastType.RETURN,
                cmd.externalForecastNo(), cmd.businessIdentityKey(), cmd.externalWarehouseCode(),
                cmd.trackingNo(), null, null, null, cmd.returnType(), cmd.removalOrderNo(),
                Boolean.TRUE.equals(cmd.fba()), cmd.lines()), rawBody);
    }

    /**
     * 预报推单摄入：inbox 落痕 → 双键幂等查重 → 结构校验 → 仓库/SKU 配对解析
     * → 进池（待放行/挂起/拒绝）→ 回传接单事件 → 直通规则自动放行。
     */
    private ForecastReceipt push(IntegrationConnection conn, Normalized cmd, String rawBody) {
        String operator = "integration:" + conn.getSourceSystemCode();
        String fingerprint = CredentialCipher.fingerprint(rawBody == null ? "" : rawBody);
        ForecastReceipt receipt;
        try {
            receipt = tx.execute(
                    status -> ingest(conn, cmd, rawBody, fingerprint, operator));
        } catch (org.springframework.dao.DataIntegrityViolationException dup) {
            // 深挖三十一轮双通道并发（同订单池口径）：撞唯一约束后新
            // 事务重读赢家预报池单回 DUPLICATE 回执，非 500；无池单
            // （赢家结构拒绝）重跑摄入回结构化拒绝。
            receipt = tx.execute(status -> {
                String externalNo = cmd.externalForecastNo() == null
                        ? "" : cmd.externalForecastNo().trim();
                var existing = externalNo.isEmpty()
                        ? java.util.Optional.<ForecastPoolEntry>empty()
                        : poolRepository
                                .findByTenantIdAndConnectionIdAndForecastTypeAndExternalForecastNo(
                                        conn.getTenantId(), conn.getId(), cmd.type(),
                                        externalNo);
                if (existing.isEmpty() && cmd.businessIdentityKey() != null
                        && !cmd.businessIdentityKey().isBlank()) {
                    existing = poolRepository
                            .findByTenantIdAndCustomerIdAndForecastTypeAndBusinessIdentityKey(
                                    conn.getTenantId(), conn.getCustomerId(), cmd.type(),
                                    cmd.businessIdentityKey().trim());
                }
                return existing.map(e -> duplicateReceipt(conn, e, fingerprint, operator,
                                "双通道并发同预报去重，返回原单"))
                        .orElseGet(() -> ingest(conn, cmd, rawBody, fingerprint, operator));
            });
        }
        // 直通放行在摄入事务外执行（放行失败不回滚接单事实）
        if (receipt != null && conn.isDirectRelease()
                && ForecastPoolEntry.Status.PENDING_RELEASE.name().equals(receipt.status())) {
            try {
                ForecastPoolEntry released = release(conn.getTenantId(),
                        poolRepository.findByTenantIdAndConnectionIdAndForecastTypeAndExternalForecastNo(
                                        conn.getTenantId(), conn.getId(), cmd.type(),
                                        cmd.externalForecastNo().trim())
                                .orElseThrow().getId(), operator);
                return new ForecastReceipt(receipt.outcome(), receipt.poolDocNo(),
                        receipt.forecastType(), receipt.externalForecastNo(),
                        released.getStatus().name(), receipt.duplicate(), receipt.errors(),
                        released.getDocumentDocNo());
            } catch (BizException e) {
                return new ForecastReceipt(receipt.outcome(), receipt.poolDocNo(),
                        receipt.forecastType(), receipt.externalForecastNo(),
                        ForecastPoolEntry.Status.RELEASE_HELD.name(), receipt.duplicate(),
                        List.of(e.getMessage()), receipt.documentDocNo());
            }
        }
        return receipt;
    }

    private ForecastReceipt ingest(IntegrationConnection conn, Normalized cmd, String rawBody,
                                   String fingerprint, String operator) {
        Long tenantId = conn.getTenantId();
        List<String> errors = validateStructure(cmd);
        String externalNo = cmd.externalForecastNo() == null ? "" : cmd.externalForecastNo().trim();

        // inbox 落痕（dedupKey 唯一；重复推单命中原记录）
        // 深挖四十八轮：同订单池，超长外部预报号落痕先截断防毒单 500。
        String dedupKey = "IN-FC:" + conn.getId() + ":" + cmd.type() + ":"
                + (externalNo.isEmpty() || externalNo.length() > 160
                ? fingerprint.substring(0, 32) : externalNo);
        IntegrationMessage inbox = messageRepository.findByTenantIdAndDedupKey(tenantId, dedupKey)
                .orElse(null);
        if (inbox == null) {
            inbox = new IntegrationMessage();
            inbox.setTenantId(tenantId);
            inbox.setDirection(IntegrationMessage.Direction.INBOUND);
            inbox.setConnectionId(conn.getId());
            inbox.setMessageType(IntegrationCanonical.IntegrationEventType.FORECAST_PUSHED.name());
            inbox.setDedupKey(dedupKey);
            inbox.setExternalRef(externalNo.length() > 128
                    ? externalNo.substring(0, 128) : externalNo);
            inbox.setStatus(IntegrationMessage.Status.RECEIVED);
            inbox.setPayloadJson(truncate(rawBody));
            inbox.setPayloadFingerprint(fingerprint);
            inbox.setCreatedBy(operator);
            inbox.setUpdatedBy(operator);
            inbox = messageRepository.save(inbox);
        }

        // 幂等查重一：同连接同类型同外部预报号 → 返回原单（内容变更明示冲突，不覆盖）
        if (!externalNo.isEmpty()) {
            var existing = poolRepository
                    .findByTenantIdAndConnectionIdAndForecastTypeAndExternalForecastNo(
                            tenantId, conn.getId(), cmd.type(), externalNo);
            if (existing.isPresent()) {
                if (errors.isEmpty() && isIngestRejected(existing.get())) {
                    return reevaluate(conn, cmd, rawBody, fingerprint, inbox,
                            existing.get(), operator);
                }
                return duplicateReceipt(conn, existing.get(), fingerprint, operator,
                        "同连接重复推单，返回原单");
            }
        }
        // 幂等查重二：业务身份键同类型跨来源去重
        if (cmd.businessIdentityKey() != null && !cmd.businessIdentityKey().isBlank()) {
            var existing = poolRepository
                    .findByTenantIdAndCustomerIdAndForecastTypeAndBusinessIdentityKey(
                            tenantId, conn.getCustomerId(), cmd.type(),
                            cmd.businessIdentityKey().trim());
            if (existing.isPresent()) {
                if (errors.isEmpty() && isIngestRejected(existing.get())
                        && existing.get().getConnectionId().equals(conn.getId())) {
                    return reevaluate(conn, cmd, rawBody, fingerprint, inbox,
                            existing.get(), operator);
                }
                return duplicateReceipt(conn, existing.get(), fingerprint, operator,
                        "业务身份键已存在（双通道同预报去重），返回原单");
            }
        }

        if (!errors.isEmpty()) {
            inbox.setStatus(IntegrationMessage.Status.PROCESSED);
            inbox.setOutcome("REJECTED");
            inbox.setLastError(OrderPoolService.truncateError(String.join("；", errors)));
            inbox.setUpdatedBy(operator);
            messageRepository.save(inbox);
            supportService.raiseForForecast(tenantId, conn.getId(), null, null,
                    IntegrationExceptionRecord.Type.VALIDATION_FAILED,
                    "预报推单结构校验失败（" + cmd.type() + " " + externalNo + "）: "
                            + String.join("；", errors),
                    ownerOf(conn, operator));
            return new ForecastReceipt("REJECTED", null, cmd.type().name(), externalNo,
                    ForecastPoolEntry.Status.REJECTED.name(), false, errors, null);
        }

        // 仓库解析：配对优先，其次我方仓码直达；须在连接仓库范围内且启用
        Warehouse warehouse = resolveWarehouse(conn, cmd.externalWarehouseCode());
        List<String> rejectReasons = new ArrayList<>();
        if (warehouse == null) {
            rejectReasons.add("仓库配对缺失或仓库不存在: " + cmd.externalWarehouseCode());
        } else if (!connectionService.warehouseInScope(tenantId, conn.getId(), warehouse.getId())) {
            rejectReasons.add("仓库不在连接范围内: " + warehouse.getCode());
        } else if (!warehouse.isEnabled()) {
            rejectReasons.add("仓库已停用，不可新建业务单据: " + warehouse.getCode());
        }

        ForecastPoolEntry pool = new ForecastPoolEntry();
        pool.setTenantId(tenantId);
        pool.setDocNo(docNoGenerator.docNo(tenantId, "FORECAST_POOL", "FPOOL"));
        pool.setForecastType(cmd.type());
        pool.setConnectionId(conn.getId());
        pool.setCustomerId(conn.getCustomerId());
        pool.setWarehouseId(warehouse == null ? null : warehouse.getId());
        pool.setExternalForecastNo(externalNo);
        pool.setBusinessIdentityKey(cmd.businessIdentityKey().trim());
        pool.setSettlementMode(conn.getSettlementMode());
        pool.setExternalWarehouseCode(cmd.externalWarehouseCode());
        pool.setTrackingNo(blankToNull(cmd.trackingNo()));
        pool.setArrivalType(blankToNull(cmd.arrivalType()));
        pool.setExpectedArrivalDate(cmd.expectedArrivalDate() == null
                || cmd.expectedArrivalDate().isBlank() ? null
                : java.time.LocalDate.parse(cmd.expectedArrivalDate().trim()));
        pool.setLoadingType(blankToNull(cmd.loadingType()));
        pool.setReturnType(blankToNull(cmd.returnType()));
        pool.setRemovalOrderNo(blankToNull(cmd.removalOrderNo()));
        pool.setFba(cmd.fba());
        pool.setPayloadFingerprint(fingerprint);
        pool.setPayloadJson(truncate(rawBody));
        pool.setCreatedBy(operator);
        pool.setUpdatedBy(operator);
        pool = poolRepository.save(pool);
        return evaluate(conn, cmd, pool, inbox, operator, false);
    }

    /**
     * 深挖四十一轮预报池 REJECTED 原地重评（§149 登记，订单池 §146 同口径）：
     * 落池型摄入拒绝（仓库配对缺失/不在范围/已停用）配对修复后重推同单
     * 此前被判重吞掉永久丢失。行锁后原地重评（保留 docNo 与双键，更新
     * 仓/行/状态/指纹），成功出清名下 OPEN 异常，仍拒绝更新原因。运营拒绝
     * （holdReason 前缀「运营拒绝:」）与 CANCELLED 为终态维持 duplicate。
     */
    private static boolean isIngestRejected(ForecastPoolEntry pool) {
        return pool.getStatus() == ForecastPoolEntry.Status.REJECTED
                && (pool.getHoldReason() == null
                        || !pool.getHoldReason().startsWith("运营拒绝:"));
    }

    private ForecastReceipt reevaluate(IntegrationConnection conn, Normalized cmd,
                                       String rawBody, String fingerprint,
                                       IntegrationMessage inbox, ForecastPoolEntry existing,
                                       String operator) {
        Long tenantId = conn.getTenantId();
        ForecastPoolEntry pool = poolRepository.findByTenantIdAndIdLocked(tenantId, existing.getId())
                .orElseThrow();
        if (!isIngestRejected(pool)) {
            return duplicateReceipt(conn, pool, fingerprint, operator,
                    "同连接重复推单，返回原单");
        }
        for (ForecastPoolLine old : lineRepository
                .findByTenantIdAndForecastPoolEntryIdOrderByIdAsc(tenantId, pool.getId())) {
            lineRepository.delete(old);
        }
        lineRepository.flush();
        pool.setExternalWarehouseCode(cmd.externalWarehouseCode());
        pool.setTrackingNo(blankToNull(cmd.trackingNo()));
        pool.setArrivalType(blankToNull(cmd.arrivalType()));
        pool.setExpectedArrivalDate(cmd.expectedArrivalDate() == null
                || cmd.expectedArrivalDate().isBlank() ? null
                : java.time.LocalDate.parse(cmd.expectedArrivalDate().trim()));
        pool.setLoadingType(blankToNull(cmd.loadingType()));
        pool.setReturnType(blankToNull(cmd.returnType()));
        pool.setRemovalOrderNo(blankToNull(cmd.removalOrderNo()));
        pool.setFba(cmd.fba());
        pool.setPayloadFingerprint(fingerprint);
        pool.setPayloadJson(truncate(rawBody));
        pool.setHoldReason(null);
        pool.setUpdatedBy(operator);
        pool = poolRepository.save(pool);
        auditService.record(tenantId, "INTEGRATION", operator,
                "INTEGRATION_FORECAST_REEVALUATED", "ForecastPoolEntry",
                String.valueOf(pool.getId()),
                "poolDocNo=" + pool.getDocNo() + " external=" + pool.getExternalForecastNo());
        return evaluate(conn, cmd, pool, inbox, operator, true);
    }

    private ForecastReceipt evaluate(IntegrationConnection conn, Normalized cmd,
                                     ForecastPoolEntry pool, IntegrationMessage inbox,
                                     String operator, boolean reevaluated) {
        Long tenantId = conn.getTenantId();
        // 仓库解析：配对优先，其次我方仓码直达；须在连接仓库范围内且启用
        Warehouse warehouse = resolveWarehouse(conn, cmd.externalWarehouseCode());
        List<String> rejectReasons = new ArrayList<>();
        if (warehouse == null) {
            rejectReasons.add("仓库配对缺失或仓库不存在: " + cmd.externalWarehouseCode());
        } else if (!connectionService.warehouseInScope(tenantId, conn.getId(), warehouse.getId())) {
            rejectReasons.add("仓库不在连接范围内: " + warehouse.getCode());
        } else if (!warehouse.isEnabled()) {
            rejectReasons.add("仓库已停用，不可新建业务单据: " + warehouse.getCode());
        }

        pool.setWarehouseId(warehouse == null ? null : warehouse.getId());
        pool.setUpdatedBy(operator);
        pool = poolRepository.save(pool);

        boolean skuHeld = false;
        List<String> skuNotes = new ArrayList<>();
        for (OrderPoolService.PushLine pushLine : cmd.lines()) {
            ForecastPoolLine line = resolveLine(conn, pool, pushLine, operator);
            lineRepository.save(line);
            if (line.getSkuStatus() != ForecastPoolLine.SkuStatus.KNOWN) {
                skuHeld = true;
                skuNotes.add(line.getExternalSku() + ": " + line.getSkuStatus());
            }
        }

        if (!rejectReasons.isEmpty()) {
            pool.setStatus(ForecastPoolEntry.Status.REJECTED);
            pool.setHoldReason(String.join("；", rejectReasons));
            pool.setUpdatedBy(operator);
            pool = poolRepository.save(pool);
            supportService.raiseForForecast(tenantId, conn.getId(), pool.getId(),
                    pool.getWarehouseId(),
                    IntegrationExceptionRecord.Type.PAIRING_MISSING,
                    "预报推单拦截（" + cmd.externalForecastNo() + "）: " + pool.getHoldReason(),
                    ownerOf(conn, operator));
            finishInbox(inbox, pool, "REJECTED", operator);
            enqueuePoolEvent(conn, pool,
                    IntegrationCanonical.IntegrationEventType.FORECAST_REJECTED, operator);
            return receiptOf(pool, "REJECTED", false, rejectReasons);
        }

        if (skuHeld) {
            pool.setStatus(ForecastPoolEntry.Status.HELD_SKU_REVIEW);
            pool.setHoldReason("SKU 待审核/不可下单挂起: " + String.join("；", skuNotes));
            pool.setUpdatedBy(operator);
            pool = poolRepository.save(pool);
            supportService.raiseForForecast(tenantId, conn.getId(), pool.getId(),
                    pool.getWarehouseId(),
                    IntegrationExceptionRecord.Type.SKU_PENDING_REVIEW,
                    "未知/待审 SKU 挂起（" + cmd.externalForecastNo() + "）: " + pool.getHoldReason()
                            + "；出清：产品审核通过后放行",
                    ownerOf(conn, operator));
            if (reevaluated) {
                supportService.resolveOpenForForecastEntry(tenantId, pool.getId(),
                        "摄入拒绝重评后转挂起出清", operator);
            }
            finishInbox(inbox, pool, "HELD_SKU_REVIEW", operator);
            enqueuePoolEvent(conn, pool,
                    IntegrationCanonical.IntegrationEventType.FORECAST_HELD, operator);
            return receiptOf(pool, "ACCEPTED_HELD", false, skuNotes);
        }

        pool.setStatus(ForecastPoolEntry.Status.PENDING_RELEASE);
        pool.setUpdatedBy(operator);
        pool = poolRepository.save(pool);
        if (reevaluated) {
            supportService.resolveOpenForForecastEntry(tenantId, pool.getId(),
                    "摄入拒绝重评后进池出清", operator);
        }
        finishInbox(inbox, pool, "ACCEPTED_TO_POOL", operator);
        enqueuePoolEvent(conn, pool,
                IntegrationCanonical.IntegrationEventType.FORECAST_ACCEPTED_TO_POOL, operator);
        auditService.record(tenantId, "INTEGRATION", operator,
                "INTEGRATION_FORECAST_PUSHED", "ForecastPoolEntry", String.valueOf(pool.getId()),
                "poolDocNo=" + pool.getDocNo() + " type=" + pool.getForecastType()
                        + " external=" + cmd.externalForecastNo());
        return receiptOf(pool, "ACCEPTED", false, List.of());
    }

    private ForecastReceipt duplicateReceipt(IntegrationConnection conn, ForecastPoolEntry existing,
                                             String fingerprint, String operator, String note) {
        boolean contentChanged = !existing.getPayloadFingerprint().equals(fingerprint);
        if (contentChanged) {
            supportService.raiseForForecast(conn.getTenantId(), conn.getId(), existing.getId(),
                    existing.getWarehouseId(),
                    IntegrationExceptionRecord.Type.IDENTITY_CONFLICT,
                    "重复预报推单内容与原单不一致（" + existing.getExternalForecastNo()
                            + "）：禁止重推覆盖，原单保持不变，变更须走取消/变更指令",
                    ownerOf(conn, operator));
        }
        return receiptOf(existing, contentChanged ? "DUPLICATE_CONFLICT" : "DUPLICATE", true,
                contentChanged ? List.of(note + "；内容不一致已登记异常队列") : List.of(note));
    }

    private List<String> validateStructure(Normalized cmd) {
        List<String> errors = new ArrayList<>();
        if (cmd.externalForecastNo() == null || cmd.externalForecastNo().isBlank()) {
            errors.add("externalForecastNo（ERP 预报单号）必填");
        }
        if (cmd.businessIdentityKey() == null || cmd.businessIdentityKey().isBlank()) {
            errors.add("businessIdentityKey（业务身份键）必填：填 ERP 稳定预报身份，同类型内跨来源去重");
        }
        if (cmd.externalWarehouseCode() == null || cmd.externalWarehouseCode().isBlank()) {
            errors.add("externalWarehouseCode（仓库编码）必填");
        }
        if (cmd.type() == ForecastPoolEntry.ForecastType.INBOUND) {
            if (cmd.arrivalType() != null && !cmd.arrivalType().isBlank()
                    && !isEnum(InboundOrder.ArrivalType.class, cmd.arrivalType())) {
                errors.add("arrivalType（到仓方式）不合法: " + cmd.arrivalType());
            }
            if (cmd.loadingType() != null && !cmd.loadingType().isBlank()
                    && !isEnum(InboundOrder.LoadingType.class, cmd.loadingType())) {
                errors.add("loadingType（装柜方式）不合法: " + cmd.loadingType());
            }
            if (cmd.expectedArrivalDate() != null && !cmd.expectedArrivalDate().isBlank()) {
                try {
                    java.time.LocalDate.parse(cmd.expectedArrivalDate().trim());
                } catch (java.time.format.DateTimeParseException e) {
                    errors.add("expectedArrivalDate（预计到达日期）须为 yyyy-MM-dd: "
                            + cmd.expectedArrivalDate());
                }
            }
        } else {
            if (cmd.returnType() == null || cmd.returnType().isBlank()) {
                errors.add("returnType（退件类型）必填：BUYER 买家退件 / PLATFORM 平台退件");
            } else if ("PROVIDER".equals(cmd.returnType().trim())) {
                errors.add("服务商退件无人工/推单建单入口：由系统按原路退回自动归类产生");
            } else if (!isEnum(ReturnOrder.Type.class, cmd.returnType())) {
                errors.add("returnType（退件类型）不合法: " + cmd.returnType());
            }
        }
        if (cmd.lines() == null || cmd.lines().isEmpty()) {
            errors.add("lines（明细行）至少一行");
        } else {
            if (cmd.lines().size() > MAX_LINES) {
                errors.add("明细行数不能超过 " + MAX_LINES + " 行");
            }
            for (OrderPoolService.PushLine line : cmd.lines()) {
                if (line.externalSku() == null || line.externalSku().isBlank()) {
                    errors.add("明细 externalSku 不能为空");
                }
                if (line.qty() <= 0) {
                    errors.add("明细 qty 必须为正: " + line.externalSku());
                }
            }
        }
        // 深挖四十八轮（§149 入站字段长度毒单销项）：同订单池按列长明示拒绝。
        OrderPoolService.checkLength(errors, "externalForecastNo", cmd.externalForecastNo(), 128);
        OrderPoolService.checkLength(errors, "businessIdentityKey", cmd.businessIdentityKey(), 256);
        OrderPoolService.checkLength(errors, "externalWarehouseCode", cmd.externalWarehouseCode(), 128);
        OrderPoolService.checkLength(errors, "trackingNo", cmd.trackingNo(), 64);
        OrderPoolService.checkLength(errors, "arrivalType", cmd.arrivalType(), 24);
        OrderPoolService.checkLength(errors, "loadingType", cmd.loadingType(), 24);
        OrderPoolService.checkLength(errors, "returnType", cmd.returnType(), 16);
        OrderPoolService.checkLength(errors, "removalOrderNo", cmd.removalOrderNo(), 64);
        if (cmd.lines() != null) {
            for (OrderPoolService.PushLine line : cmd.lines()) {
                OrderPoolService.checkLength(errors, "externalSku", line.externalSku(), 128);
                OrderPoolService.checkLength(errors, "declaredName", line.declaredName(), 256);
            }
        }
        return errors;
    }

    private static <E extends Enum<E>> boolean isEnum(Class<E> type, String value) {
        try {
            Enum.valueOf(type, value.trim());
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private Warehouse resolveWarehouse(IntegrationConnection conn, String externalCode) {
        if (externalCode == null || externalCode.isBlank()) {
            return null;
        }
        var pairing = supportService.findPairing(conn.getTenantId(), conn.getId(),
                IntegrationPairing.PairingType.WAREHOUSE, externalCode);
        if (pairing.isPresent() && pairing.get().getInternalRefId() != null
                && pairing.get().getStatus() == IntegrationPairing.Status.ACTIVE) {
            return warehouseRepository.findByTenantIdAndId(conn.getTenantId(),
                    pairing.get().getInternalRefId()).orElse(null);
        }
        return warehouseRepository.findByTenantIdAndCode(conn.getTenantId(), externalCode.trim())
                .orElse(null);
    }

    /** SKU 解析：配对 → 系统 SKU 直达 → 未知自动建档待审核（定案②同口径）。 */
    private ForecastPoolLine resolveLine(IntegrationConnection conn, ForecastPoolEntry pool,
                                         OrderPoolService.PushLine pushLine, String operator) {
        Long tenantId = conn.getTenantId();
        ForecastPoolLine line = new ForecastPoolLine();
        line.setTenantId(tenantId);
        line.setForecastPoolEntryId(pool.getId());
        line.setExternalSku(pushLine.externalSku().trim());
        line.setQty(pushLine.qty());
        line.setDeclaredName(pushLine.declaredName());
        line.setDeclaredLengthCm(pushLine.declaredLengthCm());
        line.setDeclaredWidthCm(pushLine.declaredWidthCm());
        line.setDeclaredHeightCm(pushLine.declaredHeightCm());
        line.setDeclaredWeightKg(pushLine.declaredWeightKg());
        line.setDeclaredUnitPrice(pushLine.declaredUnitPrice());
        line.setCreatedBy(operator);
        line.setUpdatedBy(operator);

        Product product = null;
        var pairing = supportService.findPairing(tenantId, conn.getId(),
                IntegrationPairing.PairingType.SKU, pushLine.externalSku());
        if (pairing.isPresent() && pairing.get().getInternalRefId() != null) {
            product = productRepository.findByTenantIdAndId(tenantId,
                    pairing.get().getInternalRefId()).orElse(null);
        }
        if (product == null) {
            product = productRepository.findByTenantIdAndCustomerId(tenantId, conn.getCustomerId())
                    .stream().filter(p -> p.getSku().equals(pushLine.externalSku().trim()))
                    .findFirst().orElse(null);
            if (product != null && pairing.isEmpty()) {
                supportService.upsertPairing(tenantId, conn.getId(),
                        IntegrationPairing.PairingType.SKU, pushLine.externalSku(),
                        product.getId(), product.getSku(), operator);
            }
        }
        if (product == null) {
            // 未知 SKU 自动建档待审核：申报值落申报轨，实测值待新品维护；整单挂起
            product = new Product();
            product.setTenantId(tenantId);
            product.setCustomerId(conn.getCustomerId());
            product.setSku(pushLine.externalSku().trim());
            product.setName(pushLine.declaredName() == null || pushLine.declaredName().isBlank()
                    ? pushLine.externalSku().trim() : pushLine.declaredName());
            product.setLengthCm(pushLine.declaredLengthCm());
            product.setWidthCm(pushLine.declaredWidthCm());
            product.setHeightCm(pushLine.declaredHeightCm());
            product.setWeightKg(pushLine.declaredWeightKg());
            product.setDeclaredPrice(pushLine.declaredUnitPrice());
            product.setStatus(Product.Status.PENDING_REVIEW);
            product.setNewPending(true);
            product.setCreatedBy(operator);
            product.setUpdatedBy(operator);
            product = productRepository.save(product);
            IntegrationPairing pending = supportService.upsertPairing(tenantId, conn.getId(),
                    IntegrationPairing.PairingType.SKU, pushLine.externalSku(),
                    product.getId(), product.getSku(), operator);
            pending.setStatus(IntegrationPairing.Status.PENDING_REVIEW);
            line.setProductId(product.getId());
            line.setSystemSku(product.getSku());
            line.setSkuStatus(ForecastPoolLine.SkuStatus.AUTO_CREATED_PENDING_REVIEW);
            return line;
        }
        line.setProductId(product.getId());
        line.setSystemSku(product.getSku());
        boolean orderable = product.getStatus() == Product.Status.APPROVED && !product.isRetired();
        line.setSkuStatus(orderable ? ForecastPoolLine.SkuStatus.KNOWN
                : ForecastPoolLine.SkuStatus.NOT_ORDERABLE);
        return line;
    }

    // ------------------------------------------------------------ 放行

    /**
     * 放行转核心单据（池放行事务边界重构，承接 §131 登记）：单事务持池单行锁覆盖全程——
     * 复检 SKU 审核态 → 建单（已有则复用续推，防重复建单）→ 推进 → 状态/事件/审计
     * 同事务落定，并发双放行串行化、后到者见 RELEASED 幂等返回。
     * 入库预报推进至待入库 SUBMITTED（草稿→待审核→待入库，收货面可见）；
     * 退件预报建单即 FORECAST 未到仓。建单/提交/审核为内层 savepoint 步骤：
     * 步骤失败只回滚该步，外层仍提交 RELEASE_HELD + 异常落点 + 已建单回填
     * （异常必有落点），随后把原异常抛回调用方，不假报已建单。
     */
    public ForecastPoolEntry release(Long tenantId, Long poolEntryId, String operator) {
        BizException[] pending = new BizException[1];
        ForecastPoolEntry result = tx.execute(
                s -> releaseInTx(tenantId, poolEntryId, operator, pending));
        if (pending[0] != null) {
            throw pending[0];
        }
        return result;
    }

    private ForecastPoolEntry releaseInTx(Long tenantId, Long poolEntryId, String operator,
                                          BizException[] pending) {
        ForecastPoolEntry pool = poolRepository.findByTenantIdAndIdLocked(tenantId, poolEntryId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "预报池条目不存在: " + poolEntryId));
        if (pool.getStatus() == ForecastPoolEntry.Status.RELEASED) {
            return pool;
        }
        if (pool.getStatus() == ForecastPoolEntry.Status.REJECTED
                || pool.getStatus() == ForecastPoolEntry.Status.CANCELLED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "当前状态不可放行: " + pool.getStatus());
        }
        // SKU 复检：审核通过后挂起自动解除
        List<ForecastPoolLine> lines = lineRepository
                .findByTenantIdAndForecastPoolEntryIdOrderByIdAsc(tenantId, poolEntryId);
        List<String> blocked = new ArrayList<>();
        for (ForecastPoolLine line : lines) {
            Product product = productRepository.findByTenantIdAndId(tenantId, line.getProductId())
                    .orElse(null);
            boolean orderable = product != null
                    && product.getStatus() == Product.Status.APPROVED && !product.isRetired();
            if (!orderable) {
                blocked.add(line.getExternalSku() + " 产品未审核通过或已废弃");
            } else if (line.getSkuStatus() != ForecastPoolLine.SkuStatus.KNOWN) {
                line.setSkuStatus(ForecastPoolLine.SkuStatus.KNOWN);
                line.setUpdatedBy(operator);
                lineRepository.save(line);
            }
        }
        if (!blocked.isEmpty()) {
            pool.setStatus(ForecastPoolEntry.Status.HELD_SKU_REVIEW);
            pool.setHoldReason("SKU 待审核挂起: " + String.join("；", blocked));
            pool.setUpdatedBy(operator);
            poolRepository.save(pool);
            pending[0] = new BizException(ErrorCode.VALIDATION_FAILED,
                    "SKU 待审核挂起，不可放行: " + String.join("；", blocked));
            return pool;
        }

        try {
            if (pool.getForecastType() == ForecastPoolEntry.ForecastType.INBOUND) {
                releaseInbound(tenantId, pool, lines, operator);
            } else {
                releaseReturn(tenantId, pool, lines, operator);
            }
        } catch (BizException e) {
            // 内层步骤 savepoint 已回滚该步；清持久化上下文防失败步脏实体随外层提交落库，
            // 已建单回填在 savepoint 外、随外层提交保留，续放行复用不重复建单
            entityManager.clear();
            pool = poolRepository.findByTenantIdAndIdLocked(tenantId, poolEntryId).orElseThrow();
            pool.setStatus(ForecastPoolEntry.Status.RELEASE_HELD);
            pool.setHoldReason("放行受阻: " + e.getMessage());
            pool.setUpdatedBy(operator);
            poolRepository.save(pool);
            IntegrationConnection conn = connectionService.get(tenantId, pool.getConnectionId());
            supportService.raiseForForecast(tenantId, pool.getConnectionId(), poolEntryId,
                    pool.getWarehouseId(),
                    IntegrationExceptionRecord.Type.RELEASE_BLOCKED,
                    "预报放行受阻（" + pool.getExternalForecastNo() + "）: " + e.getMessage(),
                    ownerOf(conn, operator));
            pending[0] = e;
            return pool;
        }

        pool.setStatus(ForecastPoolEntry.Status.RELEASED);
        pool.setHoldReason(null);
        pool.setReleasedAt(java.time.Instant.now());
        pool.setUpdatedBy(operator);
        poolRepository.save(pool);
        IntegrationConnection conn = connectionService.get(tenantId, pool.getConnectionId());
        enqueuePoolEvent(conn, pool,
                IntegrationCanonical.IntegrationEventType.FORECAST_RELEASED, operator);
        auditService.record(tenantId, "EMPLOYEE", operator, "INTEGRATION_FORECAST_RELEASED",
                "ForecastPoolEntry", String.valueOf(poolEntryId),
                "poolDocNo=" + pool.getDocNo() + " document=" + pool.getDocumentDocNo());
        return pool;
    }

    private void releaseInbound(Long tenantId, ForecastPoolEntry pool,
                                List<ForecastPoolLine> lines, String operator) {
        Long documentId = pool.getDocumentId();
        if (documentId == null) {
            entityManager.flush();
            InboundOrder order = inSavepoint(() -> inboundService.createOrderInPoolTx(tenantId,
                    new InboundService.CreateInboundCommand(pool.getCustomerId(),
                            pool.getWarehouseId(),
                            pool.getArrivalType() == null ? null
                                    : InboundOrder.ArrivalType.valueOf(pool.getArrivalType()),
                            pool.getTrackingNo(), null,
                            lines.stream().map(l -> new InboundService.LineSpec(
                                    l.getProductId(), l.getQty())).toList(),
                            pool.getLoadingType() == null ? null
                                    : InboundOrder.LoadingType.valueOf(pool.getLoadingType()),
                            pool.getExpectedArrivalDate()),
                    operator));
            documentId = order.getId();
            pool.setDocumentId(documentId);
            pool.setDocumentDocNo(order.getDocNo());
            pool.setUpdatedBy(operator);
            poolRepository.save(pool);
        }
        // 续推推进：草稿→提交→审核至待入库；已收货后状态视为已放行事实不回退。
        // 提交/审核各为 savepoint 步：审核失败只回滚审核步，提交事实随外层保留可续推
        InboundOrder order = inboundOrderRepository.findByTenantIdAndId(tenantId, documentId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "关联入库单不存在: " + pool.getDocumentDocNo()));
        Long docId = documentId;
        switch (order.getStatus()) {
            case DRAFT -> {
                entityManager.flush();
                runInSavepoint(() -> inboundService.submitInPoolTx(tenantId, docId, operator));
                entityManager.flush();
                runInSavepoint(() -> inboundService.approveInPoolTx(tenantId, docId, operator));
            }
            case PENDING_REVIEW -> {
                entityManager.flush();
                runInSavepoint(() -> inboundService.approveInPoolTx(tenantId, docId, operator));
            }
            case SUBMITTED, RECEIVING, RECEIVED, PUTAWAY_IN_PROGRESS, COMPLETED -> {
                // 已达待入库或更后，放行事实成立
            }
            default -> throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "关联入库单状态不可放行推进: " + order.getStatus());
        }
    }

    private void releaseReturn(Long tenantId, ForecastPoolEntry pool,
                               List<ForecastPoolLine> lines, String operator) {
        if (pool.getDocumentId() != null) {
            return;
        }
        entityManager.flush();
        ReturnOrder order = inSavepoint(() -> returnService.createReturnInPoolTx(tenantId,
                new ReturnService.CreateReturnCommand(
                        ReturnOrder.Type.valueOf(pool.getReturnType()),
                        pool.getCustomerId(), pool.getWarehouseId(), pool.getTrackingNo(),
                        pool.getRemovalOrderNo(), pool.isFba(),
                        lines.stream().map(l -> new ReturnService.LineSpec(
                                l.getProductId(), l.getQty())).toList()),
                operator));
        pool.setDocumentId(order.getId());
        pool.setDocumentDocNo(order.getDocNo());
        pool.setUpdatedBy(operator);
        poolRepository.save(pool);
    }

    /**
     * 运营拒绝：待放行/挂起待审/放行受阻可拒绝，原因必填留痕
     * （holdReason「运营拒绝: …」）；REJECTED 终态不可逆，已放行/已拒绝/
     * 已取消再拒绝回 409。放行受阻已建入库草稿的连带取消（与 ERP 取消同口径），
     * 草稿不可取消则整单不可拒绝不假报。名下 OPEN 接口异常随单出清，
     * 回传 FORECAST_REJECTED 经 outbox。
     */
    public ForecastPoolEntry reject(Long tenantId, Long poolEntryId, String reason,
                                    String operator) {
        if (reason == null || reason.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "拒绝原因不能为空");
        }
        String trimmed = reason.trim();
        BizException[] pending = new BizException[1];
        ForecastPoolEntry result = tx.execute(s -> {
            // 与放行同一行锁串行化：拒绝/放行并发只一方推进状态机
            ForecastPoolEntry pool = poolRepository.findByTenantIdAndIdLocked(tenantId, poolEntryId)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                            "预报池条目不存在: " + poolEntryId));
            requireRejectable(pool);
            if (pool.getDocumentId() != null) {
                try {
                    cancelLinkedInbound(tenantId, pool, operator, true);
                } catch (BizException e) {
                    entityManager.clear();
                    pending[0] = e;
                    return poolRepository.findByTenantIdAndIdLocked(tenantId, poolEntryId)
                            .orElseThrow();
                }
            }
            String fromStatus = pool.getStatus().name();
            pool.setStatus(ForecastPoolEntry.Status.REJECTED);
            pool.setHoldReason("运营拒绝: " + trimmed);
            pool.setUpdatedBy(operator);
            poolRepository.save(pool);
            supportService.resolveOpenForForecastEntry(tenantId, poolEntryId,
                    "预报池运营拒绝出清: " + trimmed, operator);
            IntegrationConnection conn = connectionService.get(tenantId, pool.getConnectionId());
            enqueuePoolEvent(conn, pool,
                    IntegrationCanonical.IntegrationEventType.FORECAST_REJECTED, operator);
            auditService.record(tenantId, "EMPLOYEE", operator, "INTEGRATION_FORECAST_REJECTED",
                    "ForecastPoolEntry", String.valueOf(poolEntryId),
                    "poolDocNo=" + pool.getDocNo() + " from=" + fromStatus
                            + " reason=" + trimmed);
            return pool;
        });
        if (pending[0] != null) {
            throw pending[0];
        }
        return result;
    }

    private static void requireRejectable(ForecastPoolEntry pool) {
        switch (pool.getStatus()) {
            case PENDING_RELEASE, HELD_SKU_REVIEW, RELEASE_HELD -> {
            }
            default -> throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "当前状态不可拒绝: " + pool.getStatus()
                            + "（已放行请走取消，已拒绝/已取消为终态不可逆）");
        }
    }

    /**
     * 取消请求：池内未放行直接取消；已放行入库预报到仓前连带取消入库单
     * （核心取消状态集内）；已收货/已放行退件单无直接取消路径，明示拒绝
     * 不假报。取消后名下 OPEN 接口异常随单出清。
     */
    public ForecastReceipt cancel(IntegrationConnection conn,
                                  ForecastPoolEntry.ForecastType type,
                                  String externalForecastNo, String operator) {
        Long tenantId = conn.getTenantId();
        Long poolEntryId = poolRepository
                .findByTenantIdAndConnectionIdAndForecastTypeAndExternalForecastNo(
                        tenantId, conn.getId(), type, externalForecastNo)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "预报不存在: " + externalForecastNo)).getId();
        return tx.execute(s -> {
            // 与放行同一行锁串行化：取消/放行并发只一方推进状态机
            ForecastPoolEntry pool = poolRepository.findByTenantIdAndIdLocked(tenantId, poolEntryId)
                    .orElseThrow();
            if (pool.getStatus() == ForecastPoolEntry.Status.CANCELLED) {
                return receiptOf(pool, "CANCELLED", true, List.of("已取消，重复取消返回原状态"));
            }
            if (pool.getStatus() == ForecastPoolEntry.Status.REJECTED) {
                return receiptOf(pool, "CANCEL_REJECTED", false,
                        List.of("预报已被拒绝（终态），不可取消"));
            }
            if (pool.getDocumentId() != null) {
                if (pool.getForecastType() == ForecastPoolEntry.ForecastType.RETURN) {
                    return receiptOf(pool, "CANCEL_REJECTED", false,
                            List.of("退件单已建单，无直接取消路径，请联系运营处置"));
                }
                try {
                    cancelLinkedInbound(tenantId, pool, operator, false);
                } catch (BizException e) {
                    entityManager.clear();
                    ForecastPoolEntry fresh = poolRepository
                            .findByTenantIdAndIdLocked(tenantId, poolEntryId).orElseThrow();
                    return receiptOf(fresh, "CANCEL_REJECTED", false, List.of(e.getMessage()));
                }
            }
            pool.setStatus(ForecastPoolEntry.Status.CANCELLED);
            pool.setUpdatedBy(operator);
            poolRepository.save(pool);
            supportService.resolveOpenForForecastEntry(tenantId, pool.getId(),
                    "预报取消出清", operator);
            enqueuePoolEvent(conn, pool,
                    IntegrationCanonical.IntegrationEventType.FORECAST_CANCELLED, operator);
            return receiptOf(pool, "CANCELLED", false, List.of());
        });
    }

    /** 连带取消已建入库单（核心两段式取消收口）；不可取消按 strict 抛错或明示。 */
    private void cancelLinkedInbound(Long tenantId, ForecastPoolEntry pool, String operator,
                                     boolean strict) {
        if (pool.getForecastType() != ForecastPoolEntry.ForecastType.INBOUND
                || pool.getDocumentId() == null) {
            if (strict) {
                throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                        "关联单据不可取消，不可拒绝");
            }
            return;
        }
        InboundOrder order = inboundOrderRepository
                .findByTenantIdAndId(tenantId, pool.getDocumentId()).orElse(null);
        if (order == null || order.getStatus() == InboundOrder.Status.CANCELLED) {
            return;
        }
        try {
            // 核心取消两步各为 savepoint：后步失败只回滚该步，前步事实保留可续推
            entityManager.flush();
            if (order.getStatus() == InboundOrder.Status.CANCELLING) {
                runInSavepoint(() -> inboundService.completeCancelInPoolTx(tenantId, order.getId(), operator));
            } else {
                runInSavepoint(() -> inboundService.cancelInPoolTx(tenantId, order.getId(), operator));
                entityManager.flush();
                runInSavepoint(() -> inboundService.completeCancelInPoolTx(tenantId, order.getId(), operator));
            }
        } catch (BizException e) {
            if (strict) {
                throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                        "关联入库单不可取消，不可拒绝: " + e.getMessage());
            }
            throw e;
        }
    }

    // ------------------------------------------------------------ 回查/查询

    @Transactional(readOnly = true)
    public ForecastStatusView statusOf(IntegrationConnection conn,
                                       ForecastPoolEntry.ForecastType type,
                                       String externalForecastNo) {
        Long tenantId = conn.getTenantId();
        ForecastPoolEntry pool = poolRepository
                .findByTenantIdAndConnectionIdAndForecastTypeAndExternalForecastNo(
                        tenantId, conn.getId(), type, externalForecastNo)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "预报不存在: " + externalForecastNo));
        String documentStatus = null;
        String arrivalStatus = null;
        if (pool.getDocumentId() != null) {
            if (pool.getForecastType() == ForecastPoolEntry.ForecastType.INBOUND) {
                documentStatus = inboundOrderRepository
                        .findByTenantIdAndId(tenantId, pool.getDocumentId())
                        .map(o -> o.getStatus().name()).orElse(null);
            } else {
                var order = returnOrderRepository
                        .findByTenantIdAndId(tenantId, pool.getDocumentId()).orElse(null);
                if (order != null) {
                    documentStatus = order.getStatus().name();
                    arrivalStatus = order.getArrivalStatus().name();
                }
            }
        }
        return new ForecastStatusView(pool.getDocNo(), pool.getForecastType().name(),
                pool.getExternalForecastNo(), pool.getStatus().name(), pool.getDocumentDocNo(),
                documentStatus, arrivalStatus, pool.getTrackingNo(), pool.getHoldReason());
    }


    /**
     * 预报费用回传同步（§108，承接 §86 登记「预报费用回传未做」）：已放行
     * 预报名下核心单据（入库单/退件单）已计费/已出账费用单 → 向 ERP 来源
     * 回传 FEE_DETAIL_REPORTED（应收行明细，成本行不对外，未计费不回传；
     * 载荷确定性构造，outbox dedup 同内容只入队一次，金额/状态变化自动
     * 再回传一版；口径同 §85 出库费用回传）。
     *
     * @return 本轮新入队的费用回传条数
     */
    public int syncForecastFeeDetails(Long tenantId, String operator) {
        int enqueued = 0;
        for (ForecastPoolEntry pool : poolRepository
                .findByTenantIdAndStatusOrderByIdDesc(tenantId,
                        ForecastPoolEntry.Status.RELEASED)) {
            if (pool.getDocumentId() == null) {
                continue;
            }
            for (FeeDocument fee : billedForecastFees(tenantId, pool)) {
                var result = outboxService.enqueueForForecastReturningNew(tenantId, pool,
                        IntegrationCanonical.IntegrationEventType.FEE_DETAIL_REPORTED,
                        forecastFeePayloadJson(pool, fee), operator);
                if (result.created()) {
                    enqueued++;
                }
            }
        }
        return enqueued;
    }

    /** 预报费用明细拉取面（回传双通道之拉取面，与 webhook 同一读模型）。 */
    @Transactional(readOnly = true)
    public List<OrderPoolService.FeeDetailView> feeDetailsOf(IntegrationConnection conn,
            ForecastPoolEntry.ForecastType type, String externalForecastNo) {
        ForecastPoolEntry pool = poolRepository
                .findByTenantIdAndConnectionIdAndForecastTypeAndExternalForecastNo(
                        conn.getTenantId(), conn.getId(), type, externalForecastNo)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "预报不存在: " + externalForecastNo));
        if (pool.getDocumentId() == null) {
            return List.of();
        }
        return billedForecastFees(conn.getTenantId(), pool).stream()
                .map(fee -> forecastFeeDetailView(pool, fee)).toList();
    }

    private List<FeeDocument> billedForecastFees(Long tenantId, ForecastPoolEntry pool) {
        FeeDocument.SourceType sourceType = pool.getForecastType()
                == ForecastPoolEntry.ForecastType.INBOUND
                ? FeeDocument.SourceType.INBOUND : FeeDocument.SourceType.RETURN;
        return feeDocumentRepository
                .findByTenantIdAndSourceTypeAndSourceId(tenantId, sourceType,
                        pool.getDocumentId())
                .stream()
                .filter(f -> f.getStatus() == FeeDocument.Status.BILLED
                        || f.getStatus() == FeeDocument.Status.POSTED)
                // D-71-01：无应收行费用单不回传、不入拉取面（成本行不对外口径延伸，
                // 不对外呈现 lines: [] 空明细及随单金额）
                .filter(f -> f.getLines().stream().anyMatch(
                        l -> l.getSide() == FeeDocumentLine.Side.RECEIVABLE))
                .toList();
    }

    private OrderPoolService.FeeDetailView forecastFeeDetailView(ForecastPoolEntry pool,
                                                                 FeeDocument fee) {
        List<OrderPoolService.FeeDetailLineView> lines = fee.getLines().stream()
                .filter(l -> l.getSide() == FeeDocumentLine.Side.RECEIVABLE)
                .map(l -> new OrderPoolService.FeeDetailLineView(l.getFeeItemName(),
                        l.getQty(), l.getUnitPrice(), l.getAmount(), l.isAdjustment()))
                .toList();
        return new OrderPoolService.FeeDetailView(fee.getDocNo(),
                pool.getExternalForecastNo(), pool.getDocNo(), pool.getDocumentDocNo(),
                fee.getSourceType().name(), fee.getStatus().name(), fee.getCurrency(),
                fee.getTotalAmount(), fee.getSettlementAmount(),
                fee.getBusinessDate() == null ? null : fee.getBusinessDate().toString(),
                lines);
    }

    private String forecastFeePayloadJson(ForecastPoolEntry pool, FeeDocument fee) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventType",
                IntegrationCanonical.IntegrationEventType.FEE_DETAIL_REPORTED.name());
        payload.put("forecastType", pool.getForecastType().name());
        payload.put("externalForecastNo", pool.getExternalForecastNo());
        payload.put("poolDocNo", pool.getDocNo());
        payload.put("documentDocNo", pool.getDocumentDocNo());
        payload.put("feeDetail", forecastFeeDetailView(pool, fee));
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            throw new IllegalStateException("预报费用回传载荷序列化失败", e);
        }
    }

    @Transactional(readOnly = true)
    public ForecastPoolEntry getEntry(Long tenantId, Long poolEntryId) {
        return poolRepository.findByTenantIdAndId(tenantId, poolEntryId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "预报池条目不存在: " + poolEntryId));
    }

    @Transactional(readOnly = true)
    public ForecastPoolView getView(Long tenantId, Long poolEntryId) {
        ForecastPoolEntry entry = getEntry(tenantId, poolEntryId);
        return new ForecastPoolView(entry, lineRepository
                .findByTenantIdAndForecastPoolEntryIdOrderByIdAsc(tenantId, poolEntryId));
    }

    @Transactional(readOnly = true)
    public List<ForecastPoolEntry> list(Long tenantId, ForecastPoolEntry.Status status,
                                        ForecastPoolEntry.ForecastType forecastType) {
        if (status != null && forecastType != null) {
            return poolRepository.findByTenantIdAndStatusAndForecastTypeOrderByIdDesc(
                    tenantId, status, forecastType);
        }
        if (status != null) {
            return poolRepository.findByTenantIdAndStatusOrderByIdDesc(tenantId, status);
        }
        if (forecastType != null) {
            return poolRepository.findByTenantIdAndForecastTypeOrderByIdDesc(tenantId, forecastType);
        }
        return poolRepository.findByTenantIdOrderByIdDesc(tenantId);
    }

    // ------------------------------------------------------------ 内部

    private void finishInbox(IntegrationMessage inbox, ForecastPoolEntry pool, String outcome,
                             String operator) {
        inbox.setStatus(IntegrationMessage.Status.PROCESSED);
        inbox.setOutcome(outcome);
        inbox.setForecastPoolEntryId(pool.getId());
        inbox.setUpdatedBy(operator);
        messageRepository.save(inbox);
    }

    /** 回传事件载荷：canonical 字段，含预报类型与核心单据号（已放行时）。 */
    private void enqueuePoolEvent(IntegrationConnection conn, ForecastPoolEntry pool,
                                  IntegrationCanonical.IntegrationEventType eventType,
                                  String operator) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventType", eventType.name());
        payload.put("poolDocNo", pool.getDocNo());
        payload.put("forecastType", pool.getForecastType().name());
        payload.put("externalForecastNo", pool.getExternalForecastNo());
        payload.put("businessIdentityKey", pool.getBusinessIdentityKey());
        payload.put("poolStatus", pool.getStatus().name());
        payload.put("documentDocNo", pool.getDocumentDocNo());
        payload.put("holdReason", pool.getHoldReason());
        payload.put("occurredAt", java.time.Instant.now().toString());
        try {
            outboxService.enqueueForForecast(conn.getTenantId(), pool, eventType,
                    objectMapper.writeValueAsString(payload), operator);
        } catch (Exception e) {
            throw new IllegalStateException("回传载荷序列化失败", e);
        }
    }

/**
     * 内层步骤 JDBC savepoint 隔离（JPA 方言不支持 PROPAGATION_NESTED，手工 savepoint）：
     * 先 flush 外层待写（防 savepoint 回滚误伤外层已写事实），步骤 BizException 时
     * 回滚至 savepoint 只撤销该步部分写入；核心步走 InPoolTx 包装（noRollbackFor）
     * 不毒化外层事务。调用方 catch 后须 entityManager.clear() 并行锁重读池单。
     */
    private <T> T inSavepoint(java.util.function.Supplier<T> step) {
        entityManager.flush();
        java.sql.Savepoint savepoint = entityManager.unwrap(org.hibernate.Session.class)
                .doReturningWork(conn -> conn.setSavepoint());
        try {
            T result = step.get();
            entityManager.unwrap(org.hibernate.Session.class)
                    .doWork(conn -> conn.releaseSavepoint(savepoint));
            return result;
        } catch (BizException e) {
            entityManager.unwrap(org.hibernate.Session.class)
                    .doWork(conn -> conn.rollback(savepoint));
            throw e;
        }
    }

    private void runInSavepoint(Runnable step) {
        inSavepoint(() -> {
            step.run();
            return null;
        });
    }

    private ForecastReceipt receiptOf(ForecastPoolEntry pool, String outcome, boolean duplicate,
                                      List<String> errors) {
        return new ForecastReceipt(outcome, pool.getDocNo(), pool.getForecastType().name(),
                pool.getExternalForecastNo(), pool.getStatus().name(), duplicate, errors,
                pool.getDocumentDocNo());
    }

    private static String ownerOf(IntegrationConnection conn, String fallback) {
        return conn.getApprovedBy() == null ? fallback : conn.getApprovedBy();
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }

    private static String truncate(String v) {
        if (v == null) {
            return null;
        }
        return v.length() <= 8000 ? v : v.substring(0, 8000);
    }
}
