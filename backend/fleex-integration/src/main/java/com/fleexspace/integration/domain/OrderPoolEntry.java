package com.fleexspace.integration.domain;

import com.fleexspace.common.domain.BaseEntity;
import com.fleexspace.integration.canonical.IntegrationCanonical;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 销售订单池（定案①：ERP 推单先进池、规则可配直通；接单 ≠ 已提交仓库）。
 *
 * <p>幂等双键（§2.1/§3.6）：(connection_id, external_order_no) 摄入唯一——重复推单
 * 返回原单不重复建；(customer_id, business_identity_key) 业务身份唯一——平台/ERP
 * 双通道同单去重（定案⑤契约强制业务身份键）。两道唯一约束是最终防线，
 * 不靠应用层先查后插的竞态窗口。
 *
 * <p>source/execution 双标记 + settlement_mode 快照（§1.3/§3.1）；
 * 金额三元组结构位（§3.8）：原币种金额 + 结算币种金额 + 汇率引用，一期结算=原币种。
 */
@Entity
@Table(name = "int_order_pool",
        uniqueConstraints = {
                @UniqueConstraint(name = "uq_int_pool_doc_no",
                        columnNames = {"tenant_id", "doc_no"}),
                @UniqueConstraint(name = "uq_int_pool_connection_external",
                        columnNames = {"tenant_id", "connection_id", "external_order_no"}),
                @UniqueConstraint(name = "uq_int_pool_business_identity",
                        columnNames = {"tenant_id", "customer_id", "business_identity_key"})
        })
public class OrderPoolEntry extends BaseEntity {

    public enum Status {
        /** 待放行（定案①默认落点） */
        PENDING_RELEASE,
        /** 未知 SKU 自动建档待审核挂起（定案②） */
        HELD_SKU_REVIEW,
        /** 放行受阻（截断待确认/校验异常/可下单金额不足等，原因明示） */
        RELEASE_HELD,
        /** 已放行转出库（outboundOrderId 已落） */
        RELEASED,
        /** 已出库（回传同步确认，跟踪号已回） */
        SHIPPED,
        /** 校验失败拦截（结构化错误回执 + 异常队列落点） */
        REJECTED,
        CANCELLED
    }

    @Column(name = "doc_no", nullable = false, length = 32)
    private String docNo;

    @Column(name = "connection_id", nullable = false)
    private Long connectionId;

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "warehouse_id")
    private Long warehouseId;

    /** ERP 订单号（摄入幂等键组成）。 */
    @Column(name = "external_order_no", nullable = false, length = 128)
    private String externalOrderNo;

    /**
     * 业务身份键（定案⑤，契约必填）：平台订单为平台单号（建议含店铺标识），
     * 非平台订单为 ERP 侧稳定订单身份。跨来源去重的唯一依据。
     */
    @Column(name = "business_identity_key", nullable = false, length = 256)
    private String businessIdentityKey;

    @Column(name = "platform_order_no", length = 128)
    private String platformOrderNo;

    @Column(name = "store_code", length = 128)
    private String storeCode;

    /** 平台履约引用（§92/§105 登记清扫）：拉单/webhook 摄入时持久化，
     * 自动发货确认回传原样携带（Shopify FulfillmentOrder gid 等）；ERP 单为空。 */
    @Column(name = "platform_fulfillment_ref", length = 256)
    private String platformFulfillmentRef;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private Status status = Status.PENDING_RELEASE;

    @Enumerated(EnumType.STRING)
    @Column(name = "source_type", nullable = false, length = 24)
    private IntegrationCanonical.SourceType sourceType = IntegrationCanonical.SourceType.ERP_CONNECTION;

    @Enumerated(EnumType.STRING)
    @Column(name = "execution_type", nullable = false, length = 32)
    private IntegrationCanonical.ExecutionType executionType =
            IntegrationCanonical.ExecutionType.SELF_OPERATED_WAREHOUSE;

    /** 生效时结算模式快照（§3.1：模式后改不影响存量单据口径）。 */
    @Enumerated(EnumType.STRING)
    @Column(name = "settlement_mode", nullable = false, length = 24)
    private IntegrationCanonical.SettlementMode settlementMode =
            IntegrationCanonical.SettlementMode.PLATFORM_SETTLED;

    @Column(name = "external_warehouse_code", length = 128)
    private String externalWarehouseCode;

    @Column(name = "external_channel_code", length = 128)
    private String externalChannelCode;

    /** 解析后的我方渠道编码（渠道配对命中或原样透传，提交校验把关）。 */
    @Column(name = "channel_code", length = 64)
    private String channelCode;

    @Column(name = "recipient_name", length = 128)
    private String recipientName;
    @Column(name = "recipient_country", length = 64)
    private String recipientCountry;
    @Column(name = "recipient_state", length = 64)
    private String recipientState;
    @Column(name = "recipient_city", length = 64)
    private String recipientCity;
    @Column(name = "recipient_address", length = 256)
    private String recipientAddress;
    @Column(name = "recipient_zip", length = 32)
    private String recipientZip;

    // 金额三元组（§3.8 预留）：原币种 / 结算币种 / 汇率引用
    @Column(name = "declared_amount", precision = 19, scale = 4)
    private BigDecimal declaredAmount;
    @Column(name = "declared_currency", length = 8)
    private String declaredCurrency;
    @Column(name = "settlement_amount", precision = 19, scale = 4)
    private BigDecimal settlementAmount;
    @Column(name = "settlement_currency", length = 8)
    private String settlementCurrency;
    @Column(name = "fx_rate_ref", length = 128)
    private String fxRateRef;

    /** 放行后关联出库单（RELEASED 起落值）。 */
    @Column(name = "outbound_order_id")
    private Long outboundOrderId;
    @Column(name = "outbound_doc_no", length = 32)
    private String outboundDocNo;

    /** 挂起/拒绝/受阻原因（结构化回执与异常队列同源文案）。 */
    @Column(name = "hold_reason", length = 1024)
    private String holdReason;

    /** 摄入载荷指纹（同键内容变更检出：禁止「重推即覆盖」，§2.1）。 */
    @Column(name = "payload_fingerprint", nullable = false, length = 64)
    private String payloadFingerprint;

    /** canonical 载荷留痕（脱敏口径见 §2.9；举证与重放依据）。 */
    @Column(name = "payload_json", length = 8192)
    private String payloadJson;

    /** 命中的平台订单规则（TC-WP10-012，规格 §11.1.5；未命中为空）。 */
    @Column(name = "matched_rule_id")
    private Long matchedRuleId;

    /**
     * 摄入时规则匹配上下文快照 JSON（深挖三十一轮，§150 登记）：延时
     * 规则到期应用前以此复检现行条件，条件漂移清痕+落点不静默分仓；
     * 存量单为空维持 §150 口径（只复检状态/enabled/仓库范围）。
     */
    @Column(name = "rule_match_context_json", length = 8192)
    private String ruleMatchContextJson;

    /**
     * 摄入时规则动作快照 JSON（深挖三十二轮，§151 动作漂移登记落地）：
     * 命中即定版发货仓/渠道/面单/自动审核，延时到期按快照落动作，
     * 摄入后改规则动作不静默改道存量单；规则停用/删除、条件漂移、
     * 快照仓移出连接范围仍拦截清痕（安全阀）。存量单为空维持现行
     * 规则口径。口径裁定见 backend/README §152。
     */
    @Column(name = "rule_action_snapshot_json", length = 1024)
    private String ruleActionSnapshotJson;

    /** 延时规则运行到期时刻（摄入 + delayHours；即时规则为空）。 */
    @Column(name = "rule_due_at")
    private Instant ruleDueAt;

    /** 规则动作实际运行时刻（分仓/分物流落定留痕）。 */
    @Column(name = "rule_applied_at")
    private Instant ruleAppliedAt;

    /** 规则选定的面单类型（PLATFORM_LABEL/WAREHOUSE_LABEL/UPLOADED_LABEL）。 */
    @Column(name = "label_type", length = 24)
    private String labelType;

    /** 命中规则的自动审核快照（规则后改不影响存量单口径）。 */
    @Column(name = "rule_auto_audit", nullable = false)
    private boolean ruleAutoAudit;

    @Column(name = "released_at")
    private Instant releasedAt;
    @Column(name = "shipped_at")
    private Instant shippedAt;

    public String getDocNo() { return docNo; }
    public void setDocNo(String v) { this.docNo = v; }
    public Long getConnectionId() { return connectionId; }
    public void setConnectionId(Long v) { this.connectionId = v; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public String getExternalOrderNo() { return externalOrderNo; }
    public void setExternalOrderNo(String v) { this.externalOrderNo = v; }
    public String getBusinessIdentityKey() { return businessIdentityKey; }
    public void setBusinessIdentityKey(String v) { this.businessIdentityKey = v; }
    public String getPlatformOrderNo() { return platformOrderNo; }
    public void setPlatformOrderNo(String v) { this.platformOrderNo = v; }
    public String getStoreCode() { return storeCode; }
    public void setStoreCode(String v) { this.storeCode = v; }
    public String getPlatformFulfillmentRef() { return platformFulfillmentRef; }
    public void setPlatformFulfillmentRef(String v) { this.platformFulfillmentRef = v; }
    public Status getStatus() { return status; }
    public void setStatus(Status v) { this.status = v; }
    public IntegrationCanonical.SourceType getSourceType() { return sourceType; }
    public void setSourceType(IntegrationCanonical.SourceType v) { this.sourceType = v; }
    public IntegrationCanonical.ExecutionType getExecutionType() { return executionType; }
    public void setExecutionType(IntegrationCanonical.ExecutionType v) { this.executionType = v; }
    public IntegrationCanonical.SettlementMode getSettlementMode() { return settlementMode; }
    public void setSettlementMode(IntegrationCanonical.SettlementMode v) { this.settlementMode = v; }
    public String getExternalWarehouseCode() { return externalWarehouseCode; }
    public void setExternalWarehouseCode(String v) { this.externalWarehouseCode = v; }
    public String getExternalChannelCode() { return externalChannelCode; }
    public void setExternalChannelCode(String v) { this.externalChannelCode = v; }
    public String getChannelCode() { return channelCode; }
    public void setChannelCode(String v) { this.channelCode = v; }
    public String getRecipientName() { return recipientName; }
    public void setRecipientName(String v) { this.recipientName = v; }
    public String getRecipientCountry() { return recipientCountry; }
    public void setRecipientCountry(String v) { this.recipientCountry = v; }
    public String getRecipientState() { return recipientState; }
    public void setRecipientState(String v) { this.recipientState = v; }
    public String getRecipientCity() { return recipientCity; }
    public void setRecipientCity(String v) { this.recipientCity = v; }
    public String getRecipientAddress() { return recipientAddress; }
    public void setRecipientAddress(String v) { this.recipientAddress = v; }
    public String getRecipientZip() { return recipientZip; }
    public void setRecipientZip(String v) { this.recipientZip = v; }
    public BigDecimal getDeclaredAmount() { return declaredAmount; }
    public void setDeclaredAmount(BigDecimal v) { this.declaredAmount = v; }
    public String getDeclaredCurrency() { return declaredCurrency; }
    public void setDeclaredCurrency(String v) { this.declaredCurrency = v; }
    public BigDecimal getSettlementAmount() { return settlementAmount; }
    public void setSettlementAmount(BigDecimal v) { this.settlementAmount = v; }
    public String getSettlementCurrency() { return settlementCurrency; }
    public void setSettlementCurrency(String v) { this.settlementCurrency = v; }
    public String getFxRateRef() { return fxRateRef; }
    public void setFxRateRef(String v) { this.fxRateRef = v; }
    public Long getOutboundOrderId() { return outboundOrderId; }
    public void setOutboundOrderId(Long v) { this.outboundOrderId = v; }
    public String getOutboundDocNo() { return outboundDocNo; }
    public void setOutboundDocNo(String v) { this.outboundDocNo = v; }
    public String getHoldReason() { return holdReason; }
    public void setHoldReason(String v) { this.holdReason = v; }
    public String getPayloadFingerprint() { return payloadFingerprint; }
    public void setPayloadFingerprint(String v) { this.payloadFingerprint = v; }
    public String getPayloadJson() { return payloadJson; }
    public void setPayloadJson(String v) { this.payloadJson = v; }
    public Long getMatchedRuleId() { return matchedRuleId; }
    public void setMatchedRuleId(Long v) { this.matchedRuleId = v; }
    public String getRuleMatchContextJson() { return ruleMatchContextJson; }
    public void setRuleMatchContextJson(String v) { this.ruleMatchContextJson = v; }
    public String getRuleActionSnapshotJson() { return ruleActionSnapshotJson; }
    public void setRuleActionSnapshotJson(String v) { this.ruleActionSnapshotJson = v; }
    public Instant getRuleDueAt() { return ruleDueAt; }
    public void setRuleDueAt(Instant v) { this.ruleDueAt = v; }
    public Instant getRuleAppliedAt() { return ruleAppliedAt; }
    public void setRuleAppliedAt(Instant v) { this.ruleAppliedAt = v; }
    public String getLabelType() { return labelType; }
    public void setLabelType(String v) { this.labelType = v; }
    public boolean isRuleAutoAudit() { return ruleAutoAudit; }
    public void setRuleAutoAudit(boolean v) { this.ruleAutoAudit = v; }
    public Instant getReleasedAt() { return releasedAt; }
    public void setReleasedAt(Instant v) { this.releasedAt = v; }
    public Instant getShippedAt() { return shippedAt; }
    public void setShippedAt(Instant v) { this.shippedAt = v; }
}
