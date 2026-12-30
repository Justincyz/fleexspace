package com.fleexspace.integration.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.domain.IntegrationExceptionRecord;
import com.fleexspace.integration.domain.IntegrationMessage;
import com.fleexspace.integration.domain.IntegrationPairing;
import com.fleexspace.integration.domain.OrderPoolEntry;
import com.fleexspace.integration.domain.OrderPoolLine;
import com.fleexspace.integration.repo.IntegrationMessageRepository;
import com.fleexspace.integration.repo.OrderPoolEntryRepository;
import com.fleexspace.integration.repo.OrderPoolLineRepository;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.FeeDocumentLine;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inventory.service.InventoryQueryService;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.domain.OutboundParcel;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.repo.OutboundParcelRepository;
import com.fleexspace.outbound.service.OutboundDocNoGenerator;
import com.fleexspace.outbound.service.OutboundService;
import com.fleexspace.platform.service.AuditService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 订单池与推单摄入（定案①②⑤ + 架构设计 §2.1/§2.2/§3.6/§3.7）：
 * 推单先进池（接单≠已提交仓库）、规则可配直通、未知 SKU 自动建档待审核挂起、
 * 业务身份键强制去重、重复推单返回原单、校验失败结构化回执 + 异常落点。
 * 放行转出库走核心域同一建单/提交链，余额授信/分区/试算校验不绕过（D0007）。
 */
@Service
public class OrderPoolService {

    public record PushLine(String externalSku, int qty, String declaredName,
                           BigDecimal declaredLengthCm, BigDecimal declaredWidthCm,
                           BigDecimal declaredHeightCm, BigDecimal declaredWeightKg,
                           BigDecimal declaredUnitPrice) {
    }

    public record PushOrderCommand(String externalOrderNo, String businessIdentityKey,
                                   String platformOrderNo, String storeCode,
                                   String externalWarehouseCode, String externalChannelCode,
                                   String recipientName, String recipientCountry,
                                   String recipientState, String recipientCity,
                                   String recipientAddress, String recipientZip,
                                   BigDecimal declaredAmount, String declaredCurrency,
                                   List<PushLine> lines, String platformFulfillmentRef,
                                   Map<String, String> extAttrs) {
        /** 平台拉单无规则事实扩展（§115 形态兼容）。 */
        public PushOrderCommand(String externalOrderNo, String businessIdentityKey,
                                String platformOrderNo, String storeCode,
                                String externalWarehouseCode, String externalChannelCode,
                                String recipientName, String recipientCountry,
                                String recipientState, String recipientCity,
                                String recipientAddress, String recipientZip,
                                BigDecimal declaredAmount, String declaredCurrency,
                                List<PushLine> lines, String platformFulfillmentRef) {
            this(externalOrderNo, businessIdentityKey, platformOrderNo, storeCode,
                    externalWarehouseCode, externalChannelCode, recipientName,
                    recipientCountry, recipientState, recipientCity, recipientAddress,
                    recipientZip, declaredAmount, declaredCurrency, lines,
                    platformFulfillmentRef, null);
        }

        /** ERP 推单无平台履约引用（§115 清扫前形态兼容）。 */
        public PushOrderCommand(String externalOrderNo, String businessIdentityKey,
                                String platformOrderNo, String storeCode,
                                String externalWarehouseCode, String externalChannelCode,
                                String recipientName, String recipientCountry,
                                String recipientState, String recipientCity,
                                String recipientAddress, String recipientZip,
                                BigDecimal declaredAmount, String declaredCurrency,
                                List<PushLine> lines) {
            this(externalOrderNo, businessIdentityKey, platformOrderNo, storeCode,
                    externalWarehouseCode, externalChannelCode, recipientName,
                    recipientCountry, recipientState, recipientCity, recipientAddress,
                    recipientZip, declaredAmount, declaredCurrency, lines, null, null);
        }
    }

    /** 结构化回执：逐单成败明示，不整批回滚（§2.2 部分失败）。 */
    public record PushReceipt(String outcome, String poolDocNo, String externalOrderNo,
                              String status, boolean duplicate, List<String> errors,
                              String outboundDocNo) {
    }

    public record PoolView(OrderPoolEntry entry, List<OrderPoolLine> lines) {
    }

    public record OrderStatusView(String poolDocNo, String externalOrderNo, String poolStatus,
                                  String outboundDocNo, String outboundOmsStatus,
                                  String outboundWmsStatus, List<String> trackingNos,
                                  String holdReason) {
    }

    public record InventoryView(String warehouseCode, String externalSku, String systemSku,
                                int positiveAvailable, int positiveLocked, int positiveTotal,
                                int inTransit, String caliber, Instant dataTime) {
    }

    /** 费用明细对外读模型（架构设计 §3.3：外部单号+费用项+金额+币种+计费依据摘要，稳定契约面）。 */
    public record FeeDetailLineView(String feeItemName, int qty, BigDecimal unitPrice,
                                    BigDecimal amount, boolean adjustment) {
    }

    public record FeeDetailView(String feeDocNo, String externalOrderNo, String poolDocNo,
                                String outboundDocNo, String sourceType, String status,
                                String currency, BigDecimal totalAmount,
                                BigDecimal settlementAmount, String businessDate,
                                List<FeeDetailLineView> lines) {
    }

    private final OrderPoolEntryRepository poolRepository;
    private final OrderPoolLineRepository lineRepository;
    private final IntegrationMessageRepository messageRepository;
    private final IntegrationConnectionService connectionService;
    private final IntegrationSupportService supportService;
    private final IntegrationOutboxService outboxService;
    private final ProductRepository productRepository;
    private final WarehouseRepository warehouseRepository;
    private final OutboundService outboundService;
    private final OutboundOrderRepository outboundOrderRepository;
    private final OutboundParcelRepository parcelRepository;
    private final InventoryQueryService inventoryQueryService;
    private final OutboundDocNoGenerator docNoGenerator;
    private final FeeDocumentRepository feeDocumentRepository;
    private final AuditService auditService;
    private final PlatformOrderRuleService ruleService;
    private final TransactionTemplate tx;
    @PersistenceContext
    private EntityManager entityManager;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public OrderPoolService(OrderPoolEntryRepository poolRepository,
                            OrderPoolLineRepository lineRepository,
                            IntegrationMessageRepository messageRepository,
                            IntegrationConnectionService connectionService,
                            IntegrationSupportService supportService,
                            IntegrationOutboxService outboxService,
                            ProductRepository productRepository,
                            WarehouseRepository warehouseRepository,
                            OutboundService outboundService,
                            OutboundOrderRepository outboundOrderRepository,
                            OutboundParcelRepository parcelRepository,
                            InventoryQueryService inventoryQueryService,
                            OutboundDocNoGenerator docNoGenerator,
                            FeeDocumentRepository feeDocumentRepository,
                            AuditService auditService,
                            PlatformOrderRuleService ruleService,
                            PlatformTransactionManager transactionManager) {
        this.poolRepository = poolRepository;
        this.lineRepository = lineRepository;
        this.messageRepository = messageRepository;
        this.connectionService = connectionService;
        this.supportService = supportService;
        this.outboxService = outboxService;
        this.productRepository = productRepository;
        this.warehouseRepository = warehouseRepository;
        this.outboundService = outboundService;
        this.outboundOrderRepository = outboundOrderRepository;
        this.parcelRepository = parcelRepository;
        this.inventoryQueryService = inventoryQueryService;
        this.docNoGenerator = docNoGenerator;
        this.feeDocumentRepository = feeDocumentRepository;
        this.auditService = auditService;
        this.ruleService = ruleService;
        this.tx = new TransactionTemplate(transactionManager);
    }

    // ------------------------------------------------------------ 摄入

    /**
     * 推单摄入：inbox 落痕 → 双键幂等查重 → 结构校验 → 仓库/渠道/SKU 配对解析
     * → 进池（待放行/挂起/拒绝）→ 回传接单事件 → 直通规则自动放行。
     */
    public PushReceipt push(IntegrationConnection conn, PushOrderCommand cmd, String rawBody) {
        String operator = "integration:" + conn.getSourceSystemCode();
        String fingerprint = CredentialCipher.fingerprint(rawBody == null ? "" : rawBody);
        PushReceipt receipt;
        try {
            receipt = tx.execute(status -> ingest(conn, cmd, rawBody, fingerprint, operator));
        } catch (org.springframework.dao.DataIntegrityViolationException dup) {
            // 深挖三十一轮双通道并发：双路同单同时摄入，先查后插双过
            // 查重、后到者撞 inbox/池单唯一约束此前整单 500。唯一约束
            // 冲突意味着赢家已提交——新事务重读赢家池单回 DUPLICATE
            // 回执（内容不一致走 duplicateReceipt 冲突落点）；无池单
            // （赢家结构拒绝只落 inbox）重跑摄入回结构化拒绝。
            receipt = tx.execute(status -> {
                String externalNo = cmd.externalOrderNo() == null
                        ? "" : cmd.externalOrderNo().trim();
                var existing = externalNo.isEmpty()
                        ? java.util.Optional.<OrderPoolEntry>empty()
                        : poolRepository.findByTenantIdAndConnectionIdAndExternalOrderNo(
                                conn.getTenantId(), conn.getId(), externalNo);
                if (existing.isEmpty() && cmd.businessIdentityKey() != null
                        && !cmd.businessIdentityKey().isBlank()) {
                    existing = poolRepository
                            .findByTenantIdAndCustomerIdAndBusinessIdentityKey(
                                    conn.getTenantId(), conn.getCustomerId(),
                                    cmd.businessIdentityKey().trim());
                }
                return existing.map(e -> duplicateReceipt(conn, e, fingerprint, operator,
                                "双通道并发同单去重，返回原单"))
                        .orElseGet(() -> ingest(conn, cmd, rawBody, fingerprint, operator));
            });
        }
        // 直通放行/规则自动审核在摄入事务外执行（放行失败不回滚接单事实；
        // TC-WP10-012 自动审核与「审核成功自动提交仓库」叠加成全自动链）
        boolean autoRelease = conn.isDirectRelease();
        if (receipt != null && !autoRelease
                && OrderPoolEntry.Status.PENDING_RELEASE.name().equals(receipt.status())) {
            autoRelease = poolRepository.findByTenantIdAndConnectionIdAndExternalOrderNo(
                            conn.getTenantId(), conn.getId(), cmd.externalOrderNo())
                    .map(e -> e.isRuleAutoAudit() && e.getRuleAppliedAt() != null)
                    .orElse(false);
        }
        if (receipt != null && autoRelease
                && OrderPoolEntry.Status.PENDING_RELEASE.name().equals(receipt.status())) {
            try {
                OrderPoolEntry released = release(conn.getTenantId(),
                        poolRepository.findByTenantIdAndConnectionIdAndExternalOrderNo(
                                        conn.getTenantId(), conn.getId(), cmd.externalOrderNo())
                                .orElseThrow().getId(), operator);
                return new PushReceipt(receipt.outcome(), receipt.poolDocNo(),
                        receipt.externalOrderNo(), released.getStatus().name(), receipt.duplicate(),
                        receipt.errors(), released.getOutboundDocNo());
            } catch (BizException e) {
                return new PushReceipt(receipt.outcome(), receipt.poolDocNo(),
                        receipt.externalOrderNo(),
                        OrderPoolEntry.Status.RELEASE_HELD.name(), receipt.duplicate(),
                        List.of(e.getMessage()), receipt.outboundDocNo());
            }
        }
        return receipt;
    }

    private PushReceipt ingest(IntegrationConnection conn, PushOrderCommand cmd, String rawBody,
                               String fingerprint, String operator) {
        Long tenantId = conn.getTenantId();
        List<String> errors = validateStructure(cmd);
        String externalOrderNo = cmd.externalOrderNo() == null ? "" : cmd.externalOrderNo().trim();

        // inbox 落痕（dedupKey 唯一；重复推单命中原记录）
        // 深挖四十八轮：超长外部单号 dedupKey/externalRef 先截断落痕，
        // 否则 inbox 落痕本身撞列长 500，结构拒绝回执都发不出（毒单）。
        String dedupKey = "IN:" + conn.getId() + ":" + (externalOrderNo.isEmpty()
                || externalOrderNo.length() > 180
                ? fingerprint.substring(0, 32) : externalOrderNo);
        IntegrationMessage inbox = messageRepository.findByTenantIdAndDedupKey(tenantId, dedupKey)
                .orElse(null);
        if (inbox == null) {
            inbox = new IntegrationMessage();
            inbox.setTenantId(tenantId);
            inbox.setDirection(IntegrationMessage.Direction.INBOUND);
            inbox.setConnectionId(conn.getId());
            inbox.setMessageType(IntegrationCanonical.IntegrationEventType.ORDER_PUSHED.name());
            inbox.setDedupKey(dedupKey);
            inbox.setExternalRef(externalOrderNo.length() > 128
                    ? externalOrderNo.substring(0, 128) : externalOrderNo);
            inbox.setStatus(IntegrationMessage.Status.RECEIVED);
            inbox.setPayloadJson(truncate(rawBody));
            inbox.setPayloadFingerprint(fingerprint);
            inbox.setCreatedBy(operator);
            inbox.setUpdatedBy(operator);
            inbox = messageRepository.save(inbox);
        }

        // 幂等查重一：同连接同外部单号 → 返回原单（内容变更明示冲突，不覆盖）
        if (!externalOrderNo.isEmpty()) {
            var existing = poolRepository.findByTenantIdAndConnectionIdAndExternalOrderNo(
                    tenantId, conn.getId(), externalOrderNo);
            if (existing.isPresent()) {
                if (errors.isEmpty() && isIngestRejected(existing.get())) {
                    return reevaluate(conn, cmd, rawBody, fingerprint, inbox,
                            existing.get(), operator);
                }
                return duplicateReceipt(conn, existing.get(), fingerprint, operator,
                        "同连接重复推单，返回原单");
            }
        }
        // 幂等查重二：业务身份键跨来源去重（定案⑤）
        if (cmd.businessIdentityKey() != null && !cmd.businessIdentityKey().isBlank()) {
            var existing = poolRepository.findByTenantIdAndCustomerIdAndBusinessIdentityKey(
                    tenantId, conn.getCustomerId(), cmd.businessIdentityKey().trim());
            if (existing.isPresent()) {
                if (errors.isEmpty() && isIngestRejected(existing.get())
                        && existing.get().getConnectionId().equals(conn.getId())) {
                    return reevaluate(conn, cmd, rawBody, fingerprint, inbox,
                            existing.get(), operator);
                }
                return duplicateReceipt(conn, existing.get(), fingerprint, operator,
                        "业务身份键已存在（双通道同单去重），返回原单");
            }
        }

        if (!errors.isEmpty()) {
            inbox.setStatus(IntegrationMessage.Status.PROCESSED);
            inbox.setOutcome("REJECTED");
            inbox.setLastError(truncateError(String.join("；", errors)));
            inbox.setUpdatedBy(operator);
            messageRepository.save(inbox);
            supportService.raise(tenantId, conn.getId(), null, null,
                    IntegrationExceptionRecord.Type.VALIDATION_FAILED,
                    "推单结构校验失败（" + externalOrderNo + "）: " + String.join("；", errors),
                    ownerOf(conn, operator));
            return new PushReceipt("REJECTED", null, externalOrderNo,
                    OrderPoolEntry.Status.REJECTED.name(), false, errors, null);
        }

        OrderPoolEntry pool = new OrderPoolEntry();
        pool.setTenantId(tenantId);
        pool.setDocNo(docNoGenerator.docNo(tenantId, "ORDER_POOL", "POOL"));
        pool.setConnectionId(conn.getId());
        pool.setCustomerId(conn.getCustomerId());
        pool.setWarehouseId(null);
        pool.setExternalOrderNo(externalOrderNo);
        pool.setBusinessIdentityKey(cmd.businessIdentityKey().trim());
        pool.setPlatformOrderNo(blankToNull(cmd.platformOrderNo()));
        pool.setStoreCode(blankToNull(cmd.storeCode()));
        pool.setPlatformFulfillmentRef(blankToNull(cmd.platformFulfillmentRef()));
        pool.setSettlementMode(conn.getSettlementMode());
        // 平台渠道单标记 CHANNEL_STORE（D0017 B2），ERP 推单维持 ERP_CONNECTION
        pool.setSourceType(conn.getAuthType() == IntegrationCanonical.AuthType.OAUTH
                ? IntegrationCanonical.SourceType.CHANNEL_STORE
                : IntegrationCanonical.SourceType.ERP_CONNECTION);
        pool.setExternalWarehouseCode(cmd.externalWarehouseCode());
        pool.setExternalChannelCode(cmd.externalChannelCode());
        pool.setChannelCode(null);
        pool.setRecipientName(cmd.recipientName());
        pool.setRecipientCountry(cmd.recipientCountry());
        pool.setRecipientState(cmd.recipientState());
        pool.setRecipientCity(cmd.recipientCity());
        pool.setRecipientAddress(cmd.recipientAddress());
        pool.setRecipientZip(cmd.recipientZip());
        pool.setDeclaredAmount(cmd.declaredAmount());
        pool.setDeclaredCurrency(cmd.declaredCurrency());
        pool.setSettlementAmount(cmd.declaredAmount());
        pool.setSettlementCurrency(cmd.declaredCurrency());
        pool.setPayloadFingerprint(fingerprint);
        pool.setPayloadJson(truncate(rawBody));
        pool.setCreatedBy(operator);
        pool.setUpdatedBy(operator);
        pool = poolRepository.save(pool);

        return evaluate(conn, cmd, pool, inbox, operator, externalOrderNo, false);
    }

    /**
     * 深挖二十一轮 REJECTED 原地重评：落池型摄入拒绝（仓库配对缺失/不在
     * 范围/渠道空/规则仓不在范围）此前重拉被判重吞掉永久丢失、无出清路径。
     * 配对修复后重推同单：行锁后原地重评（保留 docNo 与双键，更新仓/渠道/
     * 行/状态/指纹），成功出清名下 OPEN 异常，仍拒绝更新原因。运营拒绝
     * （holdReason 前缀「运营拒绝:」）与 CANCELLED 为终态维持 duplicate；
     * 区分靠既有前缀约定，reject_origin 列登记后续迁移。
     */
    private static boolean isIngestRejected(OrderPoolEntry pool) {
        return pool.getStatus() == OrderPoolEntry.Status.REJECTED
                && (pool.getHoldReason() == null
                        || !pool.getHoldReason().startsWith("运营拒绝:"));
    }

    private PushReceipt reevaluate(IntegrationConnection conn, PushOrderCommand cmd,
                                   String rawBody, String fingerprint,
                                   IntegrationMessage inbox, OrderPoolEntry existing,
                                   String operator) {
        Long tenantId = conn.getTenantId();
        OrderPoolEntry pool = poolRepository.findByTenantIdAndIdLocked(tenantId, existing.getId())
                .orElseThrow();
        if (!isIngestRejected(pool)) {
            return duplicateReceipt(conn, pool, fingerprint, operator,
                    "同连接重复推单，返回原单");
        }
        for (OrderPoolLine old : lineRepository
                .findByTenantIdAndPoolEntryIdOrderByIdAsc(tenantId, pool.getId())) {
            lineRepository.delete(old);
        }
        lineRepository.flush();
        pool.setExternalWarehouseCode(cmd.externalWarehouseCode());
        pool.setExternalChannelCode(cmd.externalChannelCode());
        pool.setRecipientName(cmd.recipientName());
        pool.setRecipientCountry(cmd.recipientCountry());
        pool.setRecipientState(cmd.recipientState());
        pool.setRecipientCity(cmd.recipientCity());
        pool.setRecipientAddress(cmd.recipientAddress());
        pool.setRecipientZip(cmd.recipientZip());
        pool.setDeclaredAmount(cmd.declaredAmount());
        pool.setDeclaredCurrency(cmd.declaredCurrency());
        pool.setSettlementAmount(cmd.declaredAmount());
        pool.setSettlementCurrency(cmd.declaredCurrency());
        pool.setPayloadFingerprint(fingerprint);
        pool.setPayloadJson(truncate(rawBody));
        pool.setMatchedRuleId(null);
        pool.setRuleMatchContextJson(null);
        pool.setRuleActionSnapshotJson(null);
        pool.setRuleDueAt(null);
        pool.setRuleAppliedAt(null);
        pool.setHoldReason(null);
        pool.setUpdatedBy(operator);
        pool = poolRepository.save(pool);
        auditService.record(tenantId, "INTEGRATION", operator,
                "INTEGRATION_ORDER_REEVALUATED", "OrderPoolEntry",
                String.valueOf(pool.getId()),
                "poolDocNo=" + pool.getDocNo() + " external=" + pool.getExternalOrderNo());
        return evaluate(conn, cmd, pool, inbox, operator,
                pool.getExternalOrderNo(), true);
    }

    private PushReceipt evaluate(IntegrationConnection conn, PushOrderCommand cmd,
                                 OrderPoolEntry pool, IntegrationMessage inbox,
                                 String operator, String externalOrderNo,
                                 boolean reevaluated) {
        Long tenantId = conn.getTenantId();
        // 仓库解析：配对优先，其次我方仓码直达；须在连接仓库范围内
        Warehouse warehouse = resolveWarehouse(conn, cmd.externalWarehouseCode());
        List<String> rejectReasons = new ArrayList<>();
        if (warehouse == null) {
            rejectReasons.add("仓库配对缺失或仓库不存在: " + cmd.externalWarehouseCode());
        } else if (!connectionService.warehouseInScope(tenantId, conn.getId(), warehouse.getId())) {
            rejectReasons.add("仓库不在连接范围内: " + warehouse.getCode());
        }
        String channelCode = resolveChannel(conn, cmd.externalChannelCode());
        if (channelCode == null || channelCode.isBlank()) {
            rejectReasons.add("渠道编码不能为空（配对或直达）");
        }
        pool.setWarehouseId(warehouse == null ? null : warehouse.getId());
        pool.setChannelCode(channelCode);
        pool.setUpdatedBy(operator);
        pool = poolRepository.save(pool);

        boolean skuHeld = false;
        List<String> skuNotes = new ArrayList<>();
        for (PushLine pushLine : cmd.lines()) {
            OrderPoolLine line = resolveLine(conn, pool, pushLine, operator);
            lineRepository.save(line);
            if (line.getSkuStatus() != OrderPoolLine.SkuStatus.KNOWN) {
                skuHeld = true;
                skuNotes.add(line.getExternalSku() + ": " + line.getSkuStatus());
            }
        }

        // 平台订单规则引擎（TC-WP10-012）：首命中分仓/分物流/自动审核；
        // 延时规则先留痕待到期运行，等待期不因仓/渠道未定拦截（异常必有落点：
        // 池内待放行 + ruleDueAt 可见，到期应用面出清）
        var matchCtx = matchContext(conn, cmd);
        // 深挖三十一轮：摄入事实快照落池单，延时规则到期复检现行条件
        String snapshotJson = ruleService.writeMatchContext(matchCtx);
        pool.setRuleMatchContextJson(snapshotJson != null && snapshotJson.length() <= 8192
                ? snapshotJson : null);
        var matchedRule = ruleService.firstMatch(tenantId, conn.getCustomerId(), matchCtx);
        if (matchedRule != null) {
            pool.setMatchedRuleId(matchedRule.getId());
            // 深挖三十二轮：动作快照摄入定版（延时到期按快照落动作，
            // 摄入后改规则不改道存量单；停用/条件漂移仍拦截）
            pool.setRuleActionSnapshotJson(ruleService.writeActionSnapshot(matchedRule));
            if (matchedRule.getDelayHours() > 0) {
                pool.setRuleDueAt(Instant.now()
                        .plusSeconds(matchedRule.getDelayHours() * 3600L));
                rejectReasons.clear();
            } else {
                ruleService.applyActions(pool, matchedRule);
                rejectReasons.clear();
                if (!connectionService.warehouseInScope(tenantId, conn.getId(),
                        matchedRule.getWarehouseId())) {
                    rejectReasons.add("规则发货仓库不在连接范围内: "
                            + matchedRule.getWarehouseId());
                }
            }
            pool.setUpdatedBy(operator);
            pool = poolRepository.save(pool);
            auditService.record(tenantId, "INTEGRATION", operator,
                    "PLATFORM_ORDER_RULE_MATCHED", "OrderPoolEntry",
                    String.valueOf(pool.getId()),
                    "ruleId=" + matchedRule.getId() + " ruleName=" + matchedRule.getName()
                            + " delayHours=" + matchedRule.getDelayHours());
        }

        if (!rejectReasons.isEmpty()) {
            pool.setStatus(OrderPoolEntry.Status.REJECTED);
            pool.setHoldReason(String.join("；", rejectReasons));
            pool.setUpdatedBy(operator);
            pool = poolRepository.save(pool);
            supportService.raise(tenantId, conn.getId(), pool.getId(), pool.getWarehouseId(),
                    IntegrationExceptionRecord.Type.PAIRING_MISSING,
                    "推单拦截（" + externalOrderNo + "）: " + pool.getHoldReason(),
                    ownerOf(conn, operator));
            finishInbox(inbox, pool, "REJECTED", operator);
            enqueuePoolEvent(conn, pool, IntegrationCanonical.IntegrationEventType.ORDER_REJECTED,
                    operator);
            return new PushReceipt("REJECTED", pool.getDocNo(), externalOrderNo,
                    pool.getStatus().name(), false, rejectReasons, null);
        }

        if (skuHeld) {
            pool.setStatus(OrderPoolEntry.Status.HELD_SKU_REVIEW);
            pool.setHoldReason("SKU 待审核/不可下单挂起: " + String.join("；", skuNotes));
            pool.setUpdatedBy(operator);
            pool = poolRepository.save(pool);
            supportService.raise(tenantId, conn.getId(), pool.getId(), pool.getWarehouseId(),
                    IntegrationExceptionRecord.Type.SKU_PENDING_REVIEW,
                    "未知/待审 SKU 挂起（" + externalOrderNo + "）: " + pool.getHoldReason()
                            + "；出清：产品审核通过后放行",
                    ownerOf(conn, operator));
            if (reevaluated) {
                supportService.resolveOpenForPoolEntry(tenantId, pool.getId(),
                        "摄入拒绝重评后转挂起出清", operator);
            }
            finishInbox(inbox, pool, "HELD_SKU_REVIEW", operator);
            enqueuePoolEvent(conn, pool, IntegrationCanonical.IntegrationEventType.ORDER_HELD,
                    operator);
            return new PushReceipt("ACCEPTED_HELD", pool.getDocNo(), externalOrderNo,
                    pool.getStatus().name(), false, skuNotes, null);
        }

        pool.setStatus(OrderPoolEntry.Status.PENDING_RELEASE);
        pool.setUpdatedBy(operator);
        pool = poolRepository.save(pool);
        if (reevaluated) {
            supportService.resolveOpenForPoolEntry(tenantId, pool.getId(),
                    "摄入拒绝重评后进池出清", operator);
        }
        finishInbox(inbox, pool, "ACCEPTED_TO_POOL", operator);
        enqueuePoolEvent(conn, pool,
                IntegrationCanonical.IntegrationEventType.ORDER_ACCEPTED_TO_POOL, operator);
        // actor_type 列宽 16：连接身份记 INTEGRATION（与 EMPLOYEE/OMS_ACCOUNT 区分来源）
        auditService.record(tenantId, "INTEGRATION", operator,
                "INTEGRATION_ORDER_PUSHED", "OrderPoolEntry", String.valueOf(pool.getId()),
                "poolDocNo=" + pool.getDocNo() + " external=" + externalOrderNo);
        return new PushReceipt("ACCEPTED", pool.getDocNo(), externalOrderNo,
                pool.getStatus().name(), false, List.of(), null);
    }

    private PushReceipt duplicateReceipt(IntegrationConnection conn, OrderPoolEntry existing,
                                         String fingerprint, String operator, String note) {
        boolean contentChanged = !existing.getPayloadFingerprint().equals(fingerprint);
        if (contentChanged) {
            supportService.raise(conn.getTenantId(), conn.getId(), existing.getId(),
                    existing.getWarehouseId(),
                    IntegrationExceptionRecord.Type.IDENTITY_CONFLICT,
                    "重复推单内容与原单不一致（" + existing.getExternalOrderNo()
                            + "）：禁止重推覆盖，原单保持不变，变更须走取消/变更指令",
                    ownerOf(conn, operator));
        }
        return new PushReceipt(contentChanged ? "DUPLICATE_CONFLICT" : "DUPLICATE",
                existing.getDocNo(), existing.getExternalOrderNo(), existing.getStatus().name(),
                true,
                contentChanged ? List.of(note + "；内容不一致已登记异常队列") : List.of(note),
                existing.getOutboundDocNo());
    }

    private List<String> validateStructure(PushOrderCommand cmd) {
        List<String> errors = new ArrayList<>();
        if (cmd.externalOrderNo() == null || cmd.externalOrderNo().isBlank()) {
            errors.add("externalOrderNo（ERP 订单号）必填");
        }
        if (cmd.businessIdentityKey() == null || cmd.businessIdentityKey().isBlank()) {
            errors.add("businessIdentityKey（业务身份键）必填：平台订单填平台单号，非平台订单填 ERP 稳定订单身份");
        }
        // externalWarehouseCode 可空：平台单分仓可由订单规则引擎指派
        // （TC-WP10-012）；无规则命中且无仓在摄入拦截面明示 REJECTED
        if (cmd.lines() == null || cmd.lines().isEmpty()) {
            errors.add("lines（明细行）至少一行");
        } else {
            if (cmd.lines().size() > OutboundService.MAX_LINES_PER_ORDER) {
                errors.add("明细行数不能超过 " + OutboundService.MAX_LINES_PER_ORDER + " 行");
            }
            for (PushLine line : cmd.lines()) {
                if (line.externalSku() == null || line.externalSku().isBlank()) {
                    errors.add("明细 externalSku 不能为空");
                }
                if (line.qty() <= 0) {
                    errors.add("明细 qty 必须为正: " + line.externalSku());
                }
                checkLength(errors, "externalSku", line.externalSku(), 128);
                checkLength(errors, "declaredName", line.declaredName(), 256);
            }
        }
        // 深挖四十八轮（§149 入站字段长度毒单销项）：字段超列长此前落库撞
        // varchar 上限整事务 500、ERP 重推反复毒单无落点；结构校验按列长
        // 明示拒绝（REJECTED 回执+异常落点），不截断业务字段冒充接单。
        checkLength(errors, "externalOrderNo", cmd.externalOrderNo(), 128);
        checkLength(errors, "businessIdentityKey", cmd.businessIdentityKey(), 256);
        checkLength(errors, "platformOrderNo", cmd.platformOrderNo(), 128);
        checkLength(errors, "storeCode", cmd.storeCode(), 128);
        checkLength(errors, "platformFulfillmentRef", cmd.platformFulfillmentRef(), 256);
        checkLength(errors, "externalWarehouseCode", cmd.externalWarehouseCode(), 128);
        checkLength(errors, "externalChannelCode", cmd.externalChannelCode(), 128);
        checkLength(errors, "recipientName", cmd.recipientName(), 128);
        checkLength(errors, "recipientCountry", cmd.recipientCountry(), 64);
        checkLength(errors, "recipientState", cmd.recipientState(), 64);
        checkLength(errors, "recipientCity", cmd.recipientCity(), 64);
        checkLength(errors, "recipientAddress", cmd.recipientAddress(), 256);
        checkLength(errors, "recipientZip", cmd.recipientZip(), 32);
        checkLength(errors, "declaredCurrency", cmd.declaredCurrency(), 8);
        return errors;
    }

    static void checkLength(List<String> errors, String field, String value, int max) {
        if (value != null && value.trim().length() > max) {
            errors.add(field + " 长度超过上限 " + max + "（实际 " + value.trim().length() + "）");
        }
    }

    static String truncateError(String v) {
        return v.length() <= 1000 ? v : v.substring(0, 1000);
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

    private String resolveChannel(IntegrationConnection conn, String externalCode) {
        if (externalCode == null || externalCode.isBlank()) {
            return null;
        }
        var pairing = supportService.findPairing(conn.getTenantId(), conn.getId(),
                IntegrationPairing.PairingType.CHANNEL, externalCode);
        if (pairing.isPresent() && pairing.get().getStatus() == IntegrationPairing.Status.ACTIVE
                && pairing.get().getInternalCode() != null) {
            return pairing.get().getInternalCode();
        }
        return externalCode.trim();
    }

    /** SKU 解析：配对 → 系统 SKU 直达 → 未知自动建档待审核（定案②）。 */
    private OrderPoolLine resolveLine(IntegrationConnection conn, OrderPoolEntry pool,
                                      PushLine pushLine, String operator) {
        Long tenantId = conn.getTenantId();
        OrderPoolLine line = new OrderPoolLine();
        line.setTenantId(tenantId);
        line.setPoolEntryId(pool.getId());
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
            line.setSkuStatus(OrderPoolLine.SkuStatus.AUTO_CREATED_PENDING_REVIEW);
            return line;
        }
        line.setProductId(product.getId());
        line.setSystemSku(product.getSku());
        boolean orderable = product.getStatus() == Product.Status.APPROVED && !product.isRetired();
        line.setSkuStatus(orderable ? OrderPoolLine.SkuStatus.KNOWN
                : OrderPoolLine.SkuStatus.NOT_ORDERABLE);
        return line;
    }

    // ------------------------------------------------------------ 放行

    /**
     * 放行转出库（池放行事务边界重构，承接 §131 登记）：单事务持池单行锁覆盖全程——
     * 复检 SKU 审核态 → 建出库单（外部来源入口）→ 提交（校验不绕过）→ 状态/事件/审计
     * 同事务落定，并发双放行串行化、后到者见 RELEASED 幂等返回，不重复建单/双锁库存。
     * 建单/提交为内层 savepoint 步骤：步骤失败只回滚该步，外层仍提交 RELEASE_HELD +
     * 异常落点 + 已建草稿回填（异常必有落点），随后把原异常抛回调用方。
     * 截断待确认/校验异常/金额不足落 RELEASE_HELD 明示，不假报已提交仓库。
     */
    public OrderPoolEntry release(Long tenantId, Long poolEntryId, String operator) {
        BizException[] pending = new BizException[1];
        OrderPoolEntry result = tx.execute(s -> releaseInTx(tenantId, poolEntryId, operator, pending));
        if (pending[0] != null) {
            throw pending[0];
        }
        return result;
    }

    private OrderPoolEntry releaseInTx(Long tenantId, Long poolEntryId, String operator,
                                       BizException[] pending) {
        OrderPoolEntry pool = poolRepository.findByTenantIdAndIdLocked(tenantId, poolEntryId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "订单池条目不存在: " + poolEntryId));
        if (pool.getStatus() == OrderPoolEntry.Status.RELEASED
                || pool.getStatus() == OrderPoolEntry.Status.SHIPPED) {
            return pool;
        }
        if (pool.getStatus() == OrderPoolEntry.Status.REJECTED
                || pool.getStatus() == OrderPoolEntry.Status.CANCELLED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "当前状态不可放行: " + pool.getStatus());
        }
        // SKU 复检：审核通过后挂起自动解除
        List<OrderPoolLine> lines = lineRepository
                .findByTenantIdAndPoolEntryIdOrderByIdAsc(tenantId, poolEntryId);
        List<String> blocked = new ArrayList<>();
        for (OrderPoolLine line : lines) {
            Product product = productRepository.findByTenantIdAndId(tenantId, line.getProductId())
                    .orElse(null);
            boolean orderable = product != null
                    && product.getStatus() == Product.Status.APPROVED && !product.isRetired();
            if (!orderable) {
                blocked.add(line.getExternalSku() + " 产品未审核通过或已废弃");
            } else if (line.getSkuStatus() != OrderPoolLine.SkuStatus.KNOWN) {
                line.setSkuStatus(OrderPoolLine.SkuStatus.KNOWN);
                line.setUpdatedBy(operator);
                lineRepository.save(line);
            }
        }
        if (!blocked.isEmpty()) {
            pool.setStatus(OrderPoolEntry.Status.HELD_SKU_REVIEW);
            pool.setHoldReason("SKU 待审核挂起: " + String.join("；", blocked));
            pool.setUpdatedBy(operator);
            poolRepository.save(pool);
            pending[0] = new BizException(ErrorCode.VALIDATION_FAILED,
                    "SKU 待审核挂起，不可放行: " + String.join("；", blocked));
            return pool;
        }

        // 建出库单（已有则复用，防重复建单）；savepoint 隔离建单失败
        Long outboundId = pool.getOutboundOrderId();
        if (outboundId == null) {
            entityManager.flush();
            OutboundOrder order;
            OrderPoolEntry poolSnapshot = pool;
            try {
                order = inSavepoint(() -> {
                    OutboundOrder created = outboundService.createOrderForExternalSourceInPoolTx(tenantId,
                            new OutboundService.CreateOutboundCommand(poolSnapshot.getCustomerId(),
                                    poolSnapshot.getWarehouseId(), poolSnapshot.getChannelCode(),
                                    // 规则面单类型映射：自上传面单→UPLOAD_LABEL；平台面单
                                    // 取单链未建（§11.1.7 登记），池单 labelType 留痕，
                                    // 出库暂按仓库面单作业不冒充平台面单已取
                                    "UPLOADED_LABEL".equals(poolSnapshot.getLabelType())
                                            ? OutboundOrder.ChannelType.UPLOAD_LABEL
                                            : OutboundOrder.ChannelType.WAREHOUSE_LABEL,
                                    poolSnapshot.getRecipientName(), poolSnapshot.getRecipientCountry(),
                                    poolSnapshot.getRecipientState(), poolSnapshot.getRecipientCity(),
                                    poolSnapshot.getRecipientAddress(), poolSnapshot.getRecipientZip(),
                                    poolSnapshot.getSettlementCurrency(), null,
                                    lines.stream().map(l -> new OutboundService.LineSpec(
                                            l.getProductId(), l.getQty())).toList()),
                            operator);
                    // 单据双标记回填（§1.3）：来源连接/外部单号/执行类型/结算模式快照
                    created.setSourceType(poolSnapshot.getSourceType().name());
                    created.setSourceConnectionId(poolSnapshot.getConnectionId());
                    created.setExternalOrderNo(poolSnapshot.getExternalOrderNo());
                    created.setExecutionType(poolSnapshot.getExecutionType().name());
                    created.setSettlementMode(poolSnapshot.getSettlementMode().name());
                    created.setUpdatedBy(operator);
                    return outboundOrderRepository.save(created);
                });
            } catch (BizException e) {
                // savepoint 已回滚建单步；清持久化上下文防失败步脏实体随外层提交落库。
                // 深挖五十三轮：建单步失败同提交步落 RELEASE_HELD + 异常队列
                // （此前只回原状态无落点，运营无从发现放行受阻）
                entityManager.clear();
                pool = poolRepository.findByTenantIdAndIdLocked(tenantId, poolEntryId)
                        .orElseThrow();
                pool.setStatus(OrderPoolEntry.Status.RELEASE_HELD);
                pool.setHoldReason("建单受阻: " + e.getMessage());
                pool.setUpdatedBy(operator);
                poolRepository.save(pool);
                IntegrationConnection conn = connectionService.get(tenantId,
                        pool.getConnectionId());
                supportService.raise(tenantId, pool.getConnectionId(), poolEntryId,
                        pool.getWarehouseId(), IntegrationExceptionRecord.Type.RELEASE_BLOCKED,
                        "放行建单受阻（" + pool.getExternalOrderNo() + "）: " + e.getMessage(),
                        ownerOf(conn, operator));
                pending[0] = e;
                return pool;
            }
            outboundId = order.getId();
            pool.setOutboundOrderId(outboundId);
            pool.setOutboundDocNo(order.getDocNo());
            pool.setUpdatedBy(operator);
            poolRepository.save(pool);
        }

        // 提交（savepoint 隔离：失败只回滚提交步，草稿回填与 RELEASE_HELD 随外层提交）
        entityManager.flush();
        OutboundService.SubmitResult result;
        Long submitId = outboundId;
        try {
            result = inSavepoint(() -> outboundService.submitInPoolTx(tenantId, submitId, operator));
        } catch (BizException e) {
            entityManager.clear();
            pool = poolRepository.findByTenantIdAndIdLocked(tenantId, poolEntryId).orElseThrow();
            pool.setStatus(OrderPoolEntry.Status.RELEASE_HELD);
            pool.setHoldReason("提交受阻: " + e.getMessage());
            pool.setUpdatedBy(operator);
            poolRepository.save(pool);
            IntegrationConnection conn = connectionService.get(tenantId, pool.getConnectionId());
            supportService.raise(tenantId, pool.getConnectionId(), poolEntryId,
                    pool.getWarehouseId(), IntegrationExceptionRecord.Type.RELEASE_BLOCKED,
                    "放行提交受阻（" + pool.getExternalOrderNo() + "）: " + e.getMessage(),
                    ownerOf(conn, operator));
            pending[0] = e;
            return pool;
        }
        if (result.outcome() == OutboundService.SubmitOutcome.SUBMITTED) {
            pool.setStatus(OrderPoolEntry.Status.RELEASED);
            pool.setHoldReason(null);
            pool.setReleasedAt(Instant.now());
            pool.setUpdatedBy(operator);
            poolRepository.save(pool);
            IntegrationConnection conn = connectionService.get(tenantId, pool.getConnectionId());
            enqueuePoolEvent(conn, pool,
                    IntegrationCanonical.IntegrationEventType.ORDER_RELEASED, operator);
            auditService.record(tenantId, "EMPLOYEE", operator, "INTEGRATION_POOL_RELEASED",
                    "OrderPoolEntry", String.valueOf(poolEntryId),
                    "poolDocNo=" + pool.getDocNo() + " outbound=" + pool.getOutboundDocNo());
            return pool;
        }
        String reason = result.outcome() == OutboundService.SubmitOutcome.TRUNCATION_CONFIRMATION_REQUIRED
                ? "超量截断待确认: " + result.message()
                : "提交校验异常: " + result.message();
        pool.setStatus(OrderPoolEntry.Status.RELEASE_HELD);
        pool.setHoldReason(reason);
        pool.setUpdatedBy(operator);
        poolRepository.save(pool);
        IntegrationConnection conn = connectionService.get(tenantId, pool.getConnectionId());
        enqueuePoolEvent(conn, pool,
                IntegrationCanonical.IntegrationEventType.ORDER_HELD, operator);
        pending[0] = new BizException(ErrorCode.VALIDATION_FAILED, reason);
        return pool;
    }

    /**
     * 运营拒绝（OMP 对接管理面登记缺口补齐，契约 OMP v1.0.28）：
     * 待放行/挂起待审/放行受阻可拒绝，原因必填留痕（holdReason「运营拒绝: …」
     * 与摄入侧校验拒绝同字段不同前缀，呈现可区分）；REJECTED 为终态不可逆，
     * 已放行/已出库/已拒绝/已取消再拒绝回 409。放行受阻已建出库草稿的连带
     * 取消草稿（与 cancel 同口径），草稿不可取消则整单不可拒绝不假报。
     * 拒绝后名下 OPEN 接口异常随单出清，回传标准事件 ORDER_REJECTED 经 outbox。
     */
    public OrderPoolEntry reject(Long tenantId, Long poolEntryId, String reason, String operator) {
        if (reason == null || reason.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "拒绝原因不能为空");
        }
        String trimmed = reason.trim();
        BizException[] pending = new BizException[1];
        OrderPoolEntry result = tx.execute(s -> {
            // 与放行同一行锁串行化：拒绝/放行并发只一方推进状态机
            OrderPoolEntry pool = poolRepository.findByTenantIdAndIdLocked(tenantId, poolEntryId)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                            "订单池条目不存在: " + poolEntryId));
            requireRejectable(pool);
            if (pool.getOutboundOrderId() != null) {
                entityManager.flush();
                Long outboundId = pool.getOutboundOrderId();
                try {
                    runInSavepoint(() -> outboundService.cancelDraftInPoolTx(tenantId, outboundId, operator));
                } catch (BizException e) {
                    entityManager.clear();
                    pending[0] = new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                            "关联出库单不可取消，不可拒绝: " + e.getMessage());
                    return poolRepository.findByTenantIdAndIdLocked(tenantId, poolEntryId)
                            .orElseThrow();
                }
            }
            String fromStatus = pool.getStatus().name();
            pool.setStatus(OrderPoolEntry.Status.REJECTED);
            pool.setHoldReason("运营拒绝: " + trimmed);
            pool.setUpdatedBy(operator);
            poolRepository.save(pool);
            supportService.resolveOpenForPoolEntry(tenantId, poolEntryId,
                    "订单池运营拒绝出清: " + trimmed, operator);
            IntegrationConnection conn = connectionService.get(tenantId, pool.getConnectionId());
            enqueuePoolEvent(conn, pool,
                    IntegrationCanonical.IntegrationEventType.ORDER_REJECTED, operator);
            auditService.record(tenantId, "EMPLOYEE", operator, "INTEGRATION_POOL_REJECTED",
                    "OrderPoolEntry", String.valueOf(poolEntryId),
                    "poolDocNo=" + pool.getDocNo() + " from=" + fromStatus
                            + " reason=" + trimmed);
            return pool;
        });
        if (pending[0] != null) {
            throw pending[0];
        }
        return result;
    }

    private static void requireRejectable(OrderPoolEntry pool) {
        switch (pool.getStatus()) {
            case PENDING_RELEASE, HELD_SKU_REVIEW, RELEASE_HELD -> {
            }
            default -> throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "当前状态不可拒绝: " + pool.getStatus()
                            + "（已放行/已出库请走截单，已拒绝/已取消为终态不可逆）");
        }
    }

    /** 取消请求：池内未放行直接取消；已建出库未提交连带取消；已提交拒绝（走截单）。 */
    public PushReceipt cancel(IntegrationConnection conn, String externalOrderNo, String operator) {
        Long tenantId = conn.getTenantId();
        Long poolEntryId = poolRepository.findByTenantIdAndConnectionIdAndExternalOrderNo(
                        tenantId, conn.getId(), externalOrderNo)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "订单不存在: " + externalOrderNo)).getId();
        return tx.execute(s -> {
            // 与放行同一行锁串行化：取消/放行并发只一方推进状态机
            OrderPoolEntry pool = poolRepository.findByTenantIdAndIdLocked(tenantId, poolEntryId)
                    .orElseThrow();
            if (pool.getStatus() == OrderPoolEntry.Status.CANCELLED) {
                return receiptOf(pool, "CANCELLED", true, List.of("已取消，重复取消返回原状态"));
            }
            // 深挖二十七轮：运营拒绝为终态不可逆，此前 cancel 可把 REJECTED 变
            // CANCELLED 并发 ORDER_CANCELLED，与 reject 口径矛盾（预报池已正确）。
            if (pool.getStatus() == OrderPoolEntry.Status.REJECTED) {
                return receiptOf(pool, "CANCEL_REJECTED", false,
                        List.of("订单已被运营拒绝（终态），不可取消"));
            }
            if (pool.getStatus() == OrderPoolEntry.Status.SHIPPED
                    || pool.getStatus() == OrderPoolEntry.Status.RELEASED) {
                return receiptOf(pool, "CANCEL_REJECTED", false,
                        List.of("订单已提交仓库，无直接取消路径，请走截单流程"));
            }
            if (pool.getOutboundOrderId() != null) {
                entityManager.flush();
                Long outboundId = pool.getOutboundOrderId();
                try {
                    runInSavepoint(() -> outboundService.cancelDraftInPoolTx(tenantId, outboundId, operator));
                } catch (BizException e) {
                    entityManager.clear();
                    OrderPoolEntry fresh = poolRepository
                            .findByTenantIdAndIdLocked(tenantId, poolEntryId).orElseThrow();
                    return receiptOf(fresh, "CANCEL_REJECTED", false, List.of(e.getMessage()));
                }
            }
            pool.setStatus(OrderPoolEntry.Status.CANCELLED);
            pool.setUpdatedBy(operator);
            poolRepository.save(pool);
            // 深挖二十七轮：取消出清名下 OPEN 异常（此前孤儿异常永挂）
            supportService.resolveOpenForPoolEntry(tenantId, pool.getId(),
                    "订单池取消出清", operator);
            enqueuePoolEvent(conn, pool,
                    IntegrationCanonical.IntegrationEventType.ORDER_CANCELLED, operator);
            return receiptOf(pool, "CANCELLED", false, List.of());
        });
    }

    // ------------------------------------------------------------ 回查/同步

    @Transactional(readOnly = true)
    public OrderStatusView statusOf(IntegrationConnection conn, String externalOrderNo) {
        Long tenantId = conn.getTenantId();
        OrderPoolEntry pool = poolRepository.findByTenantIdAndConnectionIdAndExternalOrderNo(
                        tenantId, conn.getId(), externalOrderNo)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "订单不存在: " + externalOrderNo));
        String omsStatus = null, wmsStatus = null;
        List<String> trackingNos = List.of();
        if (pool.getOutboundOrderId() != null) {
            OutboundOrder order = outboundOrderRepository
                    .findByTenantIdAndId(tenantId, pool.getOutboundOrderId()).orElse(null);
            if (order != null) {
                omsStatus = order.getOmsStatus().name();
                wmsStatus = order.getWmsStatus().name();
            }
            trackingNos = parcelRepository
                    .findByTenantIdAndOutboundOrderIdOrderByParcelNo(tenantId,
                            pool.getOutboundOrderId())
                    .stream().filter(p -> p.getStatus() != OutboundParcel.Status.REMOVED)
                    .map(OutboundParcel::getTrackingNo)
                    .filter(t -> t != null && !t.isBlank()).toList();
        }
        return new OrderStatusView(pool.getDocNo(), pool.getExternalOrderNo(),
                pool.getStatus().name(), pool.getOutboundDocNo(), omsStatus, wmsStatus,
                trackingNos, pool.getHoldReason());
    }

    /**
     * 出库状态同步（轮询兜底通道，§3.9）：RELEASED 池单的出库单已出库 →
     * 池单转 SHIPPED + 回传 ORDER_SHIPPED（跟踪号）。状态只报已确认事实，不假报。
     */
    public int syncShipped(Long tenantId, String operator) {
        List<OrderPoolEntry> released = poolRepository.findByTenantIdAndStatusIn(tenantId,
                List.of(OrderPoolEntry.Status.RELEASED));
        int synced = 0;
        for (OrderPoolEntry snapshot : released) {
            boolean transitioned;
            try {
                transitioned = Boolean.TRUE.equals(tx.execute(
                        s -> syncShippedOne(tenantId, snapshot, operator)));
            } catch (RuntimeException e) {
                // 深挖二十九轮逐单隔离：单单失败只回滚本单并落异常队列，
                // 同批其余单继续同步，不整轮陪葬。
                raiseSyncShippedFailure(tenantId, snapshot, e, operator);
                continue;
            }
            if (transitioned) {
                synced++;
            }
        }
        return synced;
    }

    /**
     * 深挖二十九轮：逐单单事务——锁池单行重读复检（仍 RELEASED、出库单
     * 关联与快照一致、出库单确已 SHIPPED），置 SHIPPED 与 ORDER_SHIPPED
     * 入队同事务落定。此前先提交 SHIPPED 再取连接入队，连接缺失/入队
     * 失败即假报已出库且回传永久丢失、整批中断；现连接缺失整单回滚
     * 保持 RELEASED，下轮巡检可重试。计数只认本事务真迁移（并发双跑
     * 后到者锁后见 SHIPPED 不计数）。平台单（CHANNEL_STORE）发货回传
     * 走自动发货确认（§105），本面不取连接不重复发 ERP 回调。
     */
    private boolean syncShippedOne(Long tenantId, OrderPoolEntry snapshot, String operator) {
        OrderPoolEntry fresh = poolRepository.findByTenantIdAndIdLocked(tenantId, snapshot.getId())
                .orElse(null);
        if (fresh == null || fresh.getStatus() != OrderPoolEntry.Status.RELEASED
                || fresh.getOutboundOrderId() == null
                || !fresh.getOutboundOrderId().equals(snapshot.getOutboundOrderId())) {
            return false;
        }
        OutboundOrder order = outboundOrderRepository
                .findByTenantIdAndId(tenantId, fresh.getOutboundOrderId()).orElse(null);
        if (order == null || order.getOmsStatus() != OutboundOrder.OmsStatus.SHIPPED) {
            return false;
        }
        IntegrationConnection conn = fresh.getSourceType()
                == IntegrationCanonical.SourceType.CHANNEL_STORE
                ? null : connectionService.get(tenantId, fresh.getConnectionId());
        fresh.setStatus(OrderPoolEntry.Status.SHIPPED);
        fresh.setShippedAt(Instant.now());
        fresh.setUpdatedBy(operator);
        poolRepository.save(fresh);
        if (conn != null) {
            enqueuePoolEvent(conn, fresh,
                    IntegrationCanonical.IntegrationEventType.ORDER_SHIPPED, operator);
        }
        return true;
    }

    private void raiseSyncShippedFailure(Long tenantId, OrderPoolEntry snapshot,
                                         RuntimeException e, String operator) {
        try {
            supportService.raiseIndependent(tenantId, snapshot.getConnectionId(),
                    snapshot.getId(), snapshot.getWarehouseId(),
                    IntegrationExceptionRecord.Type.CALLBACK_FAILED,
                    "出库状态同步失败（" + snapshot.getExternalOrderNo() + "）："
                            + e.getClass().getSimpleName()
                            + "，池单保持 RELEASED 未假报出库；出清：恢复连接/回传通道后"
                            + "下轮巡检自动重试",
                    operator);
        } catch (RuntimeException ignored) {
            // 落点本身失败不连坐同批；池单仍 RELEASED 可见，下轮巡检重试
        }
    }

    /**
     * 费用回传同步（盘点 A3，架构设计 §3.3）：RELEASED/SHIPPED 池单名下已计费/
     * 已出账的出库费用单 → 回传 FEE_DETAIL_REPORTED（应收行明细，成本行不对外）。
     * 载荷确定性构造（不含当前时刻），outbox dedup 保证同内容只入队一次；
     * 费用单金额/状态变化（调整、出账）产生新载荷指纹，自动再回传一版。
     * 未计费（UNBILLED）费用单不回传，不把未定金额报给对方。
     *
     * @return 本轮新入队的费用回传条数
     */
    public int syncFeeDetails(Long tenantId, String operator) {
        List<OrderPoolEntry> pools = poolRepository.findByTenantIdAndStatusIn(tenantId,
                List.of(OrderPoolEntry.Status.RELEASED, OrderPoolEntry.Status.SHIPPED));
        int enqueued = 0;
        for (OrderPoolEntry pool : pools) {
            if (pool.getOutboundOrderId() == null) {
                continue;
            }
            for (FeeDocument fee : billedOutboundFees(tenantId, pool.getOutboundOrderId())) {
                String payload = feePayloadJson(pool, fee);
                var result = outboxService.enqueueReturningNew(tenantId, pool,
                        IntegrationCanonical.IntegrationEventType.FEE_DETAIL_REPORTED,
                        payload, operator);
                if (result.created()) {
                    enqueued++;
                }
            }
        }
        return enqueued;
    }

    /** 费用明细拉取面（回传双通道之拉取面，与 webhook 同一读模型）。 */
    @Transactional(readOnly = true)
    public List<FeeDetailView> feeDetailsOf(IntegrationConnection conn, String externalOrderNo) {
        OrderPoolEntry pool = poolRepository
                .findByTenantIdAndConnectionIdAndExternalOrderNo(
                        conn.getTenantId(), conn.getId(), externalOrderNo)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "订单不存在: " + externalOrderNo));
        if (pool.getOutboundOrderId() == null) {
            return List.of();
        }
        return billedOutboundFees(conn.getTenantId(), pool.getOutboundOrderId()).stream()
                .map(fee -> feeDetailView(pool, fee)).toList();
    }

    private List<FeeDocument> billedOutboundFees(Long tenantId, Long outboundOrderId) {
        return feeDocumentRepository
                .findByTenantIdAndSourceTypeAndSourceId(
                        tenantId, FeeDocument.SourceType.OUTBOUND, outboundOrderId)
                .stream()
                .filter(f -> f.getStatus() == FeeDocument.Status.BILLED
                        || f.getStatus() == FeeDocument.Status.POSTED)
                // D-71-01：无应收行费用单不回传、不入拉取面（成本行不对外口径延伸，
                // 不对外呈现 lines: [] 空明细及随单金额）
                .filter(f -> f.getLines().stream().anyMatch(
                        l -> l.getSide() == FeeDocumentLine.Side.RECEIVABLE))
                .toList();
    }

    private FeeDetailView feeDetailView(OrderPoolEntry pool, FeeDocument fee) {
        List<FeeDetailLineView> lines = fee.getLines().stream()
                .filter(l -> l.getSide() == FeeDocumentLine.Side.RECEIVABLE)
                .map(l -> new FeeDetailLineView(l.getFeeItemName(), l.getQty(),
                        l.getUnitPrice(), l.getAmount(), l.isAdjustment()))
                .toList();
        return new FeeDetailView(fee.getDocNo(), pool.getExternalOrderNo(), pool.getDocNo(),
                pool.getOutboundDocNo(), fee.getSourceType().name(), fee.getStatus().name(),
                fee.getCurrency(), fee.getTotalAmount(), fee.getSettlementAmount(),
                fee.getBusinessDate() == null ? null : fee.getBusinessDate().toString(), lines);
    }

    private String feePayloadJson(OrderPoolEntry pool, FeeDocument fee) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventType",
                IntegrationCanonical.IntegrationEventType.FEE_DETAIL_REPORTED.name());
        payload.put("feeDetail", feeDetailView(pool, fee));
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            throw new IllegalStateException("费用回传载荷序列化失败", e);
        }
    }

    /** 库存查询回传面：正品可用口径 + 数据时间标注，不把旧快照当实时承诺（§2.4）。 */
    @Transactional(readOnly = true)
    public List<InventoryView> queryInventory(IntegrationConnection conn, String externalWarehouseCode,
                                              List<String> externalSkus) {
        Long tenantId = conn.getTenantId();
        Warehouse warehouse = resolveWarehouse(conn, externalWarehouseCode);
        if (warehouse == null
                || !connectionService.warehouseInScope(tenantId, conn.getId(), warehouse.getId())) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "仓库配对缺失或不在连接范围内: " + externalWarehouseCode);
        }
        List<InventoryView> views = new ArrayList<>();
        for (String externalSku : externalSkus) {
            Product product = null;
            var pairing = supportService.findPairing(tenantId, conn.getId(),
                    IntegrationPairing.PairingType.SKU, externalSku);
            if (pairing.isPresent() && pairing.get().getInternalRefId() != null) {
                product = productRepository.findByTenantIdAndId(tenantId,
                        pairing.get().getInternalRefId()).orElse(null);
            }
            if (product == null) {
                product = productRepository.findByTenantIdAndCustomerId(tenantId, conn.getCustomerId())
                        .stream().filter(p -> p.getSku().equals(externalSku.trim()))
                        .findFirst().orElse(null);
            }
            if (product == null) {
                views.add(new InventoryView(warehouse.getCode(), externalSku, null,
                        0, 0, 0, 0, "SKU_NOT_FOUND", Instant.now()));
                continue;
            }
            var stock = inventoryQueryService.stockOf(tenantId, conn.getCustomerId(),
                    warehouse.getId(), product.getId());
            views.add(new InventoryView(warehouse.getCode(), externalSku, product.getSku(),
                    stock.positiveAvailable(), stock.positiveLocked(), stock.positiveTotal(),
                    stock.inTransit(), "POSITIVE_AVAILABLE", Instant.now()));
        }
        return views;
    }

    // ------------------------------------------------------------ 规则到期应用

    public record RuleApplyResult(int applied, int autoAuditAttempted, int skipped) {
    }

    /**
     * 延时规则到期应用（TC-WP10-012）：到期未运行单逐单运行动作三件套，
     * 自动审核单随即触发放行链（校验不绕过，受阻落 RELEASE_HELD 明示）；
     * 规则已删除/停用/规则仓移出连接范围则清命中留痕 + 异常落点、单留
     * 待放行等人工（不静默分仓）。
     * customerId 为空 = 全租户（调度面），非空 = 本客户（OMS 手动面）。
     */
    public RuleApplyResult applyDueRules(Long tenantId, Long customerId, String operator) {
        List<OrderPoolEntry> due = poolRepository
                .findByTenantIdAndStatusAndMatchedRuleIdIsNotNullAndRuleAppliedAtIsNullAndRuleDueAtLessThanEqual(
                        tenantId, OrderPoolEntry.Status.PENDING_RELEASE, Instant.now());
        int applied = 0;
        int autoAuditAttempted = 0;
        int skipped = 0;
        for (OrderPoolEntry snapshot : due) {
            if (customerId != null && !customerId.equals(snapshot.getCustomerId())) {
                continue;
            }
            RuleOutcome outcome;
            try {
                outcome = tx.execute(
                        s -> applyDueRuleOne(tenantId, customerId, snapshot, operator));
            } catch (RuntimeException e) {
                // 逐单隔离：单单失败只回滚本单并落异常队列，同批继续
                raiseApplyDueFailure(tenantId, snapshot, e, operator);
                continue;
            }
            if (outcome == null) {
                continue;
            }
            switch (outcome.kind()) {
                case APPLIED -> {
                    applied++;
                    if (outcome.autoAudit()) {
                        autoAuditAttempted++;
                        try {
                            release(tenantId, snapshot.getId(), operator);
                        } catch (RuntimeException e) {
                            // 深挖三十二轮：放行内层事务 rollback-only 时
                            // commit 抛 UnexpectedRollbackException（非
                            // BizException）此前穿透整批——逐单隔离口径
                            // 扩至 RuntimeException，池单保持待放行可见、
                            // 同批继续（release 自身落点不假报）
                        }
                    }
                }
                case SKIPPED -> skipped++;
                case NOOP -> {
                }
            }
        }
        return new RuleApplyResult(applied, autoAuditAttempted, skipped);
    }

    private enum RuleOutcomeKind { APPLIED, SKIPPED, NOOP }

    private record RuleOutcome(RuleOutcomeKind kind, boolean autoAudit) {
    }

    /**
     * 深挖二十九轮：逐单单事务——锁池单行重读复检（仍待放行、命中规则/
     * 到期时刻与快照一致、未运行、确已到期），事务内锁连接行（仓库范围
     * 复检与 updateSettings 收窄同锁串行化）+ 锁规则行重读 enabled 与
     * 发货仓并复检规则仓在连接范围内；不符清命中痕 + 异常落点 + 审计
     * 同事务，计数只认真落动作/真清痕（并发双跑后到者锁后见已运行或
     * 已清痕不计数）。此前拿快照规则直接落动作：摄入后规则停用/改仓/
     * 连接范围收窄到期仍分到范围外仓，且清痕/落动作无状态复检可覆盖
     * 并发已放行单。
     *
     * <p>深挖三十一轮补齐：摄入 MatchContext 快照落列
     * （rule_match_context_json），到期以快照复检现行条件，漂移
     * 清痕+落点；存量无快照单维持本轮口径。
     *
     * <p>深挖三十二轮动作漂移口径落地（§151 登记）：动作摄入定版
     * 快照（rule_action_snapshot_json），到期按快照落仓/渠道/面单/
     * 自动审核，摄入后改规则不改道存量单；规则停用/删除、条件
     * 漂移、快照仓移出连接范围仍拦截清痕。存量无动作快照单维持
     * 现行规则口径。
     */
    private RuleOutcome applyDueRuleOne(Long tenantId, Long customerId,
                                        OrderPoolEntry snapshot, String operator) {
        OrderPoolEntry fresh = poolRepository.findByTenantIdAndIdLocked(tenantId, snapshot.getId())
                .orElse(null);
        if (fresh == null
                || (customerId != null && !customerId.equals(fresh.getCustomerId()))
                || fresh.getStatus() != OrderPoolEntry.Status.PENDING_RELEASE
                || fresh.getRuleAppliedAt() != null
                || !java.util.Objects.equals(fresh.getMatchedRuleId(), snapshot.getMatchedRuleId())
                || !java.util.Objects.equals(fresh.getRuleDueAt(), snapshot.getRuleDueAt())
                || fresh.getRuleDueAt() == null
                || fresh.getRuleDueAt().isAfter(Instant.now())) {
            return new RuleOutcome(RuleOutcomeKind.NOOP, false);
        }
        var conn = connectionService.findLocked(tenantId, fresh.getConnectionId());
        var rule = ruleService.findLocked(tenantId, fresh.getCustomerId(),
                fresh.getMatchedRuleId()).orElse(null);
        String skipReason = null;
        IntegrationExceptionRecord.Type skipType = null;
        String driftReason = rule == null || !rule.isEnabled()
                ? null : conditionDriftReason(fresh, rule);
        // 深挖三十二轮动作快照：有快照按快照落动作（摄入定版），
        // 无快照存量单维持现行规则；快照损坏清痕+落点不猜动作。
        PlatformOrderRuleService.ActionSnapshot actionSnapshot = null;
        boolean actionSnapshotCorrupt = false;
        try {
            actionSnapshot = ruleService.readActionSnapshot(
                    fresh.getRuleActionSnapshotJson());
        } catch (RuntimeException e) {
            actionSnapshotCorrupt = true;
        }
        Long effectiveWarehouseId = actionSnapshot != null
                ? actionSnapshot.warehouseId()
                : rule == null ? null : rule.getWarehouseId();
        if (conn.isEmpty()) {
            skipType = IntegrationExceptionRecord.Type.PAIRING_MISSING;
            skipReason = "延时规则到期应用跳过（" + fresh.getExternalOrderNo()
                    + "）：连接不存在，规则仓范围无法复检，已清命中痕留待人工分配；"
                    + "出清：恢复连接后人工分仓/分渠道放行";
        } else if (rule == null || !rule.isEnabled()) {
            skipType = IntegrationExceptionRecord.Type.RELEASE_BLOCKED;
            skipReason = "延时规则到期应用跳过（" + fresh.getExternalOrderNo()
                    + "）：规则已删除或停用（ruleId=" + fresh.getMatchedRuleId()
                    + "），已清命中痕留待人工分配；出清：人工分仓/分渠道后放行";
        } else if (driftReason != null) {
            skipType = IntegrationExceptionRecord.Type.RELEASE_BLOCKED;
            skipReason = driftReason;
        } else if (actionSnapshotCorrupt) {
            skipType = IntegrationExceptionRecord.Type.RELEASE_BLOCKED;
            skipReason = "延时规则到期应用跳过（" + fresh.getExternalOrderNo()
                    + "）：摄入动作快照损坏无法落动作，已清命中痕留待人工分配；"
                    + "出清：人工分仓/分渠道后放行";
        } else if (!connectionService.warehouseInScope(tenantId, fresh.getConnectionId(),
                effectiveWarehouseId)) {
            skipType = IntegrationExceptionRecord.Type.PAIRING_MISSING;
            skipReason = "延时规则到期应用跳过（" + fresh.getExternalOrderNo()
                    + "）：规则发货仓库不在连接范围内（warehouseId="
                    + effectiveWarehouseId + "），已清命中痕留待人工分配；"
                    + "出清：恢复连接仓库范围或人工分仓后放行";
        }
        String owner = conn.map(c -> c.getApprovedBy() == null ? operator : c.getApprovedBy())
                .orElse(operator);
        if (skipReason != null) {
            Long ruleId = fresh.getMatchedRuleId();
            fresh.setMatchedRuleId(null);
            fresh.setRuleDueAt(null);
            fresh.setRuleActionSnapshotJson(null);
            fresh.setUpdatedBy(operator);
            poolRepository.save(fresh);
            supportService.raise(tenantId, fresh.getConnectionId(), fresh.getId(),
                    fresh.getWarehouseId(), skipType, skipReason, owner);
            auditService.record(tenantId, "INTEGRATION", operator,
                    "PLATFORM_ORDER_RULE_SKIPPED", "OrderPoolEntry",
                    String.valueOf(fresh.getId()),
                    "ruleId=" + ruleId + " " + skipReason);
            return new RuleOutcome(RuleOutcomeKind.SKIPPED, false);
        }
        boolean autoAudit;
        String appliedWarehouse;
        String appliedChannel;
        if (actionSnapshot != null) {
            ruleService.applyActionSnapshot(fresh, actionSnapshot);
            autoAudit = actionSnapshot.autoAudit();
            appliedWarehouse = String.valueOf(actionSnapshot.warehouseId());
            appliedChannel = actionSnapshot.channelCode();
        } else {
            ruleService.applyActions(fresh, rule);
            autoAudit = rule.isAutoAudit();
            appliedWarehouse = String.valueOf(rule.getWarehouseId());
            appliedChannel = rule.getChannelCode();
        }
        fresh.setUpdatedBy(operator);
        poolRepository.save(fresh);
        auditService.record(tenantId, "INTEGRATION", operator,
                "PLATFORM_ORDER_RULE_APPLIED", "OrderPoolEntry",
                String.valueOf(fresh.getId()),
                "ruleId=" + rule.getId() + " warehouseId=" + appliedWarehouse
                        + " channel=" + appliedChannel
                        + " actionSource=" + (actionSnapshot != null
                                ? "INGEST_SNAPSHOT" : "CURRENT_RULE"));
        return new RuleOutcome(RuleOutcomeKind.APPLIED, autoAudit);
    }

    /**
     * 深挖三十一轮规则条件复检：摄入快照存在时以快照复检现行条件，
     * 不符（条件漂移）或快照损坏回跳过原因（清痕+落点）；快照为空
     * （存量单）维持 §150 口径不复检条件。返回 null=可应用。
     */
    private String conditionDriftReason(OrderPoolEntry fresh,
                                        com.fleexspace.integration.domain.PlatformOrderRule rule) {
        if (fresh.getRuleMatchContextJson() == null
                || fresh.getRuleMatchContextJson().isBlank()) {
            return null;
        }
        PlatformOrderRuleService.MatchContext snapshot;
        try {
            snapshot = ruleService.readMatchContext(fresh.getRuleMatchContextJson());
        } catch (RuntimeException e) {
            return "延时规则到期应用跳过（" + fresh.getExternalOrderNo()
                    + "）：摄入条件快照损坏无法复检，已清命中痕留待人工分配；"
                    + "出清：人工分仓/分渠道后放行";
        }
        if (snapshot != null && !ruleService.matches(rule, snapshot)) {
            return "延时规则到期应用跳过（" + fresh.getExternalOrderNo()
                    + "）：规则条件摄入后已变更，摄入快照不符现行条件（ruleId="
                    + rule.getId() + "），已清命中痕留待人工分配；"
                    + "出清：人工分仓/分渠道后放行";
        }
        return null;
    }

    private void raiseApplyDueFailure(Long tenantId, OrderPoolEntry snapshot,
                                      RuntimeException e, String operator) {
        try {
            supportService.raiseIndependent(tenantId, snapshot.getConnectionId(),
                    snapshot.getId(), snapshot.getWarehouseId(),
                    IntegrationExceptionRecord.Type.RELEASE_BLOCKED,
                    "延时规则到期应用失败（" + snapshot.getExternalOrderNo() + "）："
                            + e.getClass().getSimpleName()
                            + "，池单保持待放行；出清：修复后下轮到期应用自动重试",
                    operator);
        } catch (RuntimeException ignored) {
            // 落点本身失败不连坐同批；池单仍待放行可见，下轮重试
        }
    }

    /** 摄入事实 → 规则匹配上下文；平台专属事实经 extAttrs 标准键透传。 */
    private PlatformOrderRuleService.MatchContext matchContext(IntegrationConnection conn,
                                                               PushOrderCommand cmd) {
        Map<String, String> ext = cmd.extAttrs() == null ? Map.of() : cmd.extAttrs();
        String source = conn.getSourceSystemCode() == null ? "" : conn.getSourceSystemCode();
        String platformCode = source.contains(":")
                ? source.substring(0, source.indexOf(':')) : source;
        java.util.Set<String> skus = new java.util.HashSet<>();
        BigDecimal estimated = BigDecimal.ZERO;
        boolean weightKnown = cmd.lines() != null && !cmd.lines().isEmpty();
        if (cmd.lines() != null) {
            for (PushLine line : cmd.lines()) {
                if (line.externalSku() != null) {
                    skus.add(line.externalSku().trim());
                }
                if (line.declaredWeightKg() == null) {
                    weightKnown = false;
                } else {
                    estimated = estimated.add(line.declaredWeightKg()
                            .multiply(BigDecimal.valueOf(line.qty())));
                }
            }
        }
        java.util.Set<String> tags = new java.util.HashSet<>();
        String tagText = ext.get("orderTags");
        if (tagText != null) {
            for (String tag : tagText.split(",")) {
                if (!tag.isBlank()) {
                    tags.add(tag.trim());
                }
            }
        }
        return new PlatformOrderRuleService.MatchContext(
                platformCode, ext.get("siteCode"), cmd.storeCode(),
                cmd.recipientCountry(), cmd.recipientState(), cmd.recipientCity(),
                cmd.recipientZip(), skus, weightKnown ? estimated : null,
                ext.get("trackingNo"), tags,
                ext.get("platformCarrierCode"), ext.get("platformWarehouseCode"));
    }

    // ------------------------------------------------------------ 查询

    @Transactional(readOnly = true)
    public OrderPoolEntry getEntry(Long tenantId, Long poolEntryId) {
        return poolRepository.findByTenantIdAndId(tenantId, poolEntryId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "订单池条目不存在: " + poolEntryId));
    }

    @Transactional(readOnly = true)
    public PoolView getView(Long tenantId, Long poolEntryId) {
        OrderPoolEntry entry = getEntry(tenantId, poolEntryId);
        return new PoolView(entry,
                lineRepository.findByTenantIdAndPoolEntryIdOrderByIdAsc(tenantId, poolEntryId));
    }

    @Transactional(readOnly = true)
    public List<OrderPoolEntry> list(Long tenantId, OrderPoolEntry.Status status) {
        return status == null ? poolRepository.findByTenantIdOrderByIdDesc(tenantId)
                : poolRepository.findByTenantIdAndStatusOrderByIdDesc(tenantId, status);
    }

    // ------------------------------------------------------------ 内部

    private void finishInbox(IntegrationMessage inbox, OrderPoolEntry pool, String outcome,
                             String operator) {
        inbox.setStatus(IntegrationMessage.Status.PROCESSED);
        inbox.setOutcome(outcome);
        inbox.setPoolEntryId(pool.getId());
        inbox.setUpdatedBy(operator);
        messageRepository.save(inbox);
    }

    /** 回传事件载荷：canonical 字段，含跟踪号（已出库时）与口径标注。 */
    private void enqueuePoolEvent(IntegrationConnection conn, OrderPoolEntry pool,
                                  IntegrationCanonical.IntegrationEventType eventType,
                                  String operator) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventType", eventType.name());
        payload.put("poolDocNo", pool.getDocNo());
        payload.put("externalOrderNo", pool.getExternalOrderNo());
        payload.put("businessIdentityKey", pool.getBusinessIdentityKey());
        payload.put("poolStatus", pool.getStatus().name());
        payload.put("outboundDocNo", pool.getOutboundDocNo());
        payload.put("holdReason", pool.getHoldReason());
        payload.put("occurredAt", Instant.now().toString());
        if (eventType == IntegrationCanonical.IntegrationEventType.ORDER_SHIPPED
                && pool.getOutboundOrderId() != null) {
            payload.put("trackingNos", parcelRepository
                    .findByTenantIdAndOutboundOrderIdOrderByParcelNo(conn.getTenantId(),
                            pool.getOutboundOrderId())
                    .stream().filter(p -> p.getStatus() != OutboundParcel.Status.REMOVED)
                    .map(OutboundParcel::getTrackingNo)
                    .filter(t -> t != null && !t.isBlank()).toList());
        }
        try {
            outboxService.enqueue(conn.getTenantId(), pool, eventType,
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

    private PushReceipt receiptOf(OrderPoolEntry pool, String outcome, boolean duplicate,
                                  List<String> errors) {
        return new PushReceipt(outcome, pool.getDocNo(), pool.getExternalOrderNo(),
                pool.getStatus().name(), duplicate, errors, pool.getOutboundDocNo());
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
