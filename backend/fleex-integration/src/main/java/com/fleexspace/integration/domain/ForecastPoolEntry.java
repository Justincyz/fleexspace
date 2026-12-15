package com.fleexspace.integration.domain;

import com.fleexspace.common.domain.BaseEntity;
import com.fleexspace.integration.canonical.IntegrationCanonical;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

/**
 * 预报池（盘点 A2：入库预报/退件预报推单面，与销售订单池同管道纪律）：
 * ERP 预报先进池（接单 ≠ 已建入库/退件单）、规则可配直通（连接 directRelease）、
 * 未知 SKU 自动建档待审核挂起、运营放行才转核心单据（入库单推进至待入库
 * SUBMITTED / 退件单 FORECAST 未到仓），核心校验不因来源绕过。
 *
 * <p>幂等双键（与订单池同口径、按预报类型分命名空间）：
 * (connection_id, forecast_type, external_forecast_no) 摄入唯一——重复推单
 * 返回原单不重复建；(customer_id, forecast_type, business_identity_key)
 * 业务身份唯一——跨连接双通道同预报去重。两道唯一约束是最终防线。
 *
 * <p>source/execution 双标记 + settlement_mode 快照（规格 §11.3 第 2 条）；
 * 放行后 document_id/document_doc_no 关联核心单据（入库/退件二选一，
 * 由 forecast_type 定界），取消/拒绝连带处置见 ForecastPoolService。
 */
@Entity
@Table(name = "int_forecast_pool",
        uniqueConstraints = {
                @UniqueConstraint(name = "uq_int_fpool_doc_no",
                        columnNames = {"tenant_id", "doc_no"}),
                @UniqueConstraint(name = "uq_int_fpool_connection_external",
                        columnNames = {"tenant_id", "connection_id", "forecast_type",
                                "external_forecast_no"}),
                @UniqueConstraint(name = "uq_int_fpool_business_identity",
                        columnNames = {"tenant_id", "customer_id", "forecast_type",
                                "business_identity_key"})
        })
public class ForecastPoolEntry extends BaseEntity {

    /** 预报类型：入库预报 / 退件预报（能力矩阵 documentTypes 对应值见 ForecastPoolService）。 */
    public enum ForecastType { INBOUND, RETURN }

    public enum Status {
        /** 待放行（默认落点） */
        PENDING_RELEASE,
        /** 未知 SKU 自动建档待审核挂起（定案②同口径） */
        HELD_SKU_REVIEW,
        /** 放行受阻（核心建单/推进校验受阻，原因明示，可重试放行） */
        RELEASE_HELD,
        /** 已放行转核心单据（documentId 已落） */
        RELEASED,
        /** 校验失败拦截（结构化错误回执 + 异常队列落点） */
        REJECTED,
        CANCELLED
    }

    @Column(name = "doc_no", nullable = false, length = 32)
    private String docNo;

    @Enumerated(EnumType.STRING)
    @Column(name = "forecast_type", nullable = false, length = 16)
    private ForecastType forecastType;

    @Column(name = "connection_id", nullable = false)
    private Long connectionId;

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "warehouse_id")
    private Long warehouseId;

    /** ERP 预报单号（摄入幂等键组成）。 */
    @Column(name = "external_forecast_no", nullable = false, length = 128)
    private String externalForecastNo;

    /** 业务身份键（契约必填）：同类型内跨来源去重的唯一依据。 */
    @Column(name = "business_identity_key", nullable = false, length = 256)
    private String businessIdentityKey;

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

    /** 生效时结算模式快照（模式后改不影响存量单据口径）。 */
    @Enumerated(EnumType.STRING)
    @Column(name = "settlement_mode", nullable = false, length = 24)
    private IntegrationCanonical.SettlementMode settlementMode =
            IntegrationCanonical.SettlementMode.PLATFORM_SETTLED;

    @Column(name = "external_warehouse_code", length = 128)
    private String externalWarehouseCode;

    /** 到仓跟踪号（入库/退件共用，核心单据 trackingNo 同源）。 */
    @Column(name = "tracking_no", length = 64)
    private String trackingNo;

    // 入库预报专属（退件预报恒空）：到仓方式 / 装柜方式（核心枚举名字面，摄入时校验值域）
    @Column(name = "arrival_type", length = 24)
    private String arrivalType;
    /** 预计到达日期（盘点 B11/A25）：入库预报申报值，放行转核心入库单同源落库；退件恒空。 */
    @Column(name = "expected_arrival_date")
    private java.time.LocalDate expectedArrivalDate;
    @Column(name = "loading_type", length = 24)
    private String loadingType;

    // 退件预报专属（入库预报恒空）：退件类型 BUYER/PLATFORM（PROVIDER 无推单入口，摄入拒绝）
    // / 平台移除单号 / FBA 标记
    @Column(name = "return_type", length = 16)
    private String returnType;
    @Column(name = "removal_order_no", length = 64)
    private String removalOrderNo;
    @Column(nullable = false)
    private boolean fba;

    /** 放行后关联核心单据（入库单或退件单 ID，forecast_type 定界；RELEASED 起落值，
     *  RELEASE_HELD 时已建单亦保留关联供重试续推）。 */
    @Column(name = "document_id")
    private Long documentId;
    @Column(name = "document_doc_no", length = 32)
    private String documentDocNo;

    /** 挂起/拒绝/受阻原因（结构化回执与异常队列同源文案）。 */
    @Column(name = "hold_reason", length = 1024)
    private String holdReason;

    /** 摄入载荷指纹（同键内容变更检出：禁止「重推即覆盖」）。 */
    @Column(name = "payload_fingerprint", nullable = false, length = 64)
    private String payloadFingerprint;

    /** canonical 载荷留痕（举证与重放依据）。 */
    @Column(name = "payload_json", length = 8192)
    private String payloadJson;

    @Column(name = "released_at")
    private Instant releasedAt;

    public String getDocNo() { return docNo; }
    public void setDocNo(String v) { this.docNo = v; }
    public ForecastType getForecastType() { return forecastType; }
    public void setForecastType(ForecastType v) { this.forecastType = v; }
    public Long getConnectionId() { return connectionId; }
    public void setConnectionId(Long v) { this.connectionId = v; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public String getExternalForecastNo() { return externalForecastNo; }
    public void setExternalForecastNo(String v) { this.externalForecastNo = v; }
    public String getBusinessIdentityKey() { return businessIdentityKey; }
    public void setBusinessIdentityKey(String v) { this.businessIdentityKey = v; }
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
    public String getTrackingNo() { return trackingNo; }
    public void setTrackingNo(String v) { this.trackingNo = v; }
    public String getArrivalType() { return arrivalType; }
    public void setArrivalType(String v) { this.arrivalType = v; }
    public java.time.LocalDate getExpectedArrivalDate() { return expectedArrivalDate; }
    public void setExpectedArrivalDate(java.time.LocalDate v) { this.expectedArrivalDate = v; }
    public String getLoadingType() { return loadingType; }
    public void setLoadingType(String v) { this.loadingType = v; }
    public String getReturnType() { return returnType; }
    public void setReturnType(String v) { this.returnType = v; }
    public String getRemovalOrderNo() { return removalOrderNo; }
    public void setRemovalOrderNo(String v) { this.removalOrderNo = v; }
    public boolean isFba() { return fba; }
    public void setFba(boolean v) { this.fba = v; }
    public Long getDocumentId() { return documentId; }
    public void setDocumentId(Long v) { this.documentId = v; }
    public String getDocumentDocNo() { return documentDocNo; }
    public void setDocumentDocNo(String v) { this.documentDocNo = v; }
    public String getHoldReason() { return holdReason; }
    public void setHoldReason(String v) { this.holdReason = v; }
    public String getPayloadFingerprint() { return payloadFingerprint; }
    public void setPayloadFingerprint(String v) { this.payloadFingerprint = v; }
    public String getPayloadJson() { return payloadJson; }
    public void setPayloadJson(String v) { this.payloadJson = v; }
    public Instant getReleasedAt() { return releasedAt; }
    public void setReleasedAt(Instant v) { this.releasedAt = v; }
}
