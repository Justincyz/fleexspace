package com.fleexspace.outbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.math.BigDecimal;

/**
 * 一件代发出库单（规格 §5.2 状态机）：
 * OMS: 草稿 → 待提交 → 仓库处理中 → 已出库；异常为旁支（校验失败/波次异常确认），处理后回主线或取消；
 * WMS: 待处理 → （波次）拣货中 → 待复核 → 待出库 → 已出库（快捷出库可跳过波次/拣货中间态，复核门槛不跳，见 TC-WP05-007）。
 * 两端状态同一事务内同步推进（规格 §5.2 复刻要求：事件驱动、秒级一致；OMS 视图以本单据为准，
 * 财务口径以 OMP 费用单为权威）。
 *
 * <p>截单（WP-06）只在本实体留状态位 {@link InterceptionStatus}，本包不实现截单流程；
 * 波次候选选择会硬排除非 NONE 的订单（TC-WP06-008 的前置接线）。
 */
@Entity
@Table(name = "out_outbound_order")
public class OutboundOrder extends BaseEntity {

    /** OMS 侧状态。 */
    public enum OmsStatus { DRAFT, PENDING_SUBMIT, WAREHOUSE_PROCESSING, SHIPPED, ABNORMAL, CANCELLED }

    /** WMS 侧状态。 */
    public enum WmsStatus { NOT_SYNCED, PENDING, PICKING, PENDING_REVIEW, PENDING_OUTBOUND, SHIPPED, ABNORMAL_HOLD }

    /** 物流渠道取面单方式：仓库面单 / 自上传面单 / 无需物流服务等（异常单改渠道校验用，TC-WP05-011）。 */
    public enum ChannelType { WAREHOUSE_LABEL, UPLOAD_LABEL, NO_SERVICE }

    /**
     * 收件地址类型（WP-08，规格 §7.5 复刻要求）：「区分商业/住宅」附加费的触发来源——
     * 领星 OMS 建单无此字段导致该类附加费永不触发（批次 U 实证）；复刻在建单/API 层提供，
     * 为空时区分型附加费不计并在 calc_trace 留痕（TC-WP08-024）。
     */
    public enum AddressType { RESIDENTIAL, COMMERCIAL }

    /** 截单状态位（WP-06 实现流程；本包只落字段与波次硬排除）。 */
    public enum InterceptionStatus { NONE, REQUESTED, PROCESSING }

    @Column(nullable = false, length = 32)
    private String docNo;

    @Column(nullable = false)
    private Long customerId;

    @Column(nullable = false)
    private Long warehouseId;

    /** 物流渠道编码（分区/称重校验按渠道覆盖表判定，见 ChannelCoverage）。 */
    @Column(nullable = false, length = 64)
    private String channelCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private ChannelType channelType = ChannelType.WAREHOUSE_LABEL;

    @Column(length = 128)
    private String recipientName;

    @Column(length = 64)
    private String recipientCountry;

    @Column(length = 64)
    private String recipientState;

    @Column(length = 64)
    private String recipientCity;

    @Column(length = 256)
    private String recipientAddress;

    /** 收件邮编：分区校验的命中键。 */
    @Column(length = 32)
    private String recipientZip;

    /** 收件地址类型（住宅/商业）：区分型附加费的来源字段，可空（见 AddressType 注释）。 */
    @Enumerated(EnumType.STRING)
    @Column(name = "address_type", length = 16)
    private AddressType addressType;

    @Column(nullable = false, length = 8)
    private String currency = "USD";

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private OmsStatus omsStatus = OmsStatus.DRAFT;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private WmsStatus wmsStatus = WmsStatus.NOT_SYNCED;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private InterceptionStatus interceptionStatus = InterceptionStatus.NONE;

    /**
     * 已复核标记：包裹复核（扫码）与复核/验货两条路径写同一字段、同一语义（TC-WP05-006）；
     * 出库完成（含快捷出库）以此为硬门槛（TC-WP05-007）。
     */
    @Column(nullable = false)
    private boolean reviewed;

    /** 最近一次复核路径（留痕用，不改变 reviewed 语义）。 */
    @Column(length = 24)
    private String reviewChannel;

    /** 称重实重（kg）：称重台录入后成为计费依据（TC-WP05-009）。 */
    @Column(precision = 12, scale = 3)
    private BigDecimal actualWeightKg;

    /** 计费重（kg）= max(实重, 体积重)：提交校验与费用接缝的共同输入。 */
    @Column(precision = 12, scale = 3)
    private BigDecimal billingWeightKg;

    /** 超量截断提示（逐行「申请 N → 截断至可用 M」明示，TC-WP05-001；未截断为空）。 */
    @Column(length = 1024)
    private String truncationNotice;

    /** 客户已确认截断口径（确认后按可用量成单）。 */
    @Column(nullable = false)
    private boolean truncationConfirmed;

    /** 自上传面单文件引用（channelType=UPLOAD_LABEL 时必填，TC-WP05-011）。 */
    @Column(length = 256)
    private String labelFileRef;

    /** 当前所属波次（移出波次/波次消散时清空）。 */
    private Long waveId;

    /**
     * 来源/执行双标记结构位（对接架构设计 2026-12-13 §1.3/§3.1 预留）：
     * sourceType 来源类型（OMS_MANUAL/OMS_API/CHANNEL_STORE/ERP_CONNECTION，
     * 存量回填 OMS_MANUAL）；executionType 执行类型（SELF_OPERATED_WAREHOUSE/
     * THIRD_PARTY_WAREHOUSE，存量回填自营）；settlementMode 结算模式快照
     * （PLATFORM_SETTLED/CUSTOMER_DIRECT，一期恒平台结算）。
     * 字符串列而非枚举：canonical 词汇归对接管道层，核心域不依赖对接模块。
     */
    @Column(name = "source_type", nullable = false, length = 24)
    private String sourceType = "OMS_MANUAL";

    @Column(name = "source_connection_id")
    private Long sourceConnectionId;

    @Column(name = "external_order_no", length = 128)
    private String externalOrderNo;

    @Column(name = "execution_type", nullable = false, length = 32)
    private String executionType = "SELF_OPERATED_WAREHOUSE";

    @Column(name = "settlement_mode", nullable = false, length = 24)
    private String settlementMode = "PLATFORM_SETTLED";

    /**
     * 多仓选仓留痕（D0018 / 规格 §5.9）：选仓启用时落比较承运商、选中 zone 与
     * 全候选依据（有货仓集合/各仓 zone/选中理由）；未启用选仓为空。
     * warehouseId 即选仓结果发货仓，锁定落在该仓。
     */
    @Column(name = "routing_carrier", length = 32)
    private String routingCarrier;

    @Column(name = "routing_zone")
    private Integer routingZone;

    @Column(name = "routing_trace", length = 2048)
    private String routingTrace;

    public String getRoutingCarrier() { return routingCarrier; }
    public void setRoutingCarrier(String v) { this.routingCarrier = v; }
    public Integer getRoutingZone() { return routingZone; }
    public void setRoutingZone(Integer v) { this.routingZone = v; }
    public String getRoutingTrace() { return routingTrace; }
    public void setRoutingTrace(String v) { this.routingTrace = v; }
    public String getDocNo() { return docNo; }
    public void setDocNo(String v) { this.docNo = v; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long v) { this.customerId = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public String getChannelCode() { return channelCode; }
    public void setChannelCode(String v) { this.channelCode = v; }
    public ChannelType getChannelType() { return channelType; }
    public void setChannelType(ChannelType v) { this.channelType = v; }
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
    public AddressType getAddressType() { return addressType; }
    public void setAddressType(AddressType v) { this.addressType = v; }
    public String getCurrency() { return currency; }
    public void setCurrency(String v) { this.currency = v; }
    public OmsStatus getOmsStatus() { return omsStatus; }
    public void setOmsStatus(OmsStatus v) { this.omsStatus = v; }
    public WmsStatus getWmsStatus() { return wmsStatus; }
    public void setWmsStatus(WmsStatus v) { this.wmsStatus = v; }
    public InterceptionStatus getInterceptionStatus() { return interceptionStatus; }
    public void setInterceptionStatus(InterceptionStatus v) { this.interceptionStatus = v; }
    public boolean isReviewed() { return reviewed; }
    public void setReviewed(boolean v) { this.reviewed = v; }
    public String getReviewChannel() { return reviewChannel; }
    public void setReviewChannel(String v) { this.reviewChannel = v; }
    public BigDecimal getActualWeightKg() { return actualWeightKg; }
    public void setActualWeightKg(BigDecimal v) { this.actualWeightKg = v; }
    public BigDecimal getBillingWeightKg() { return billingWeightKg; }
    public void setBillingWeightKg(BigDecimal v) { this.billingWeightKg = v; }
    public String getTruncationNotice() { return truncationNotice; }
    public void setTruncationNotice(String v) { this.truncationNotice = v; }
    public boolean isTruncationConfirmed() { return truncationConfirmed; }
    public void setTruncationConfirmed(boolean v) { this.truncationConfirmed = v; }
    public String getLabelFileRef() { return labelFileRef; }
    public void setLabelFileRef(String v) { this.labelFileRef = v; }
    public Long getWaveId() { return waveId; }
    public void setWaveId(Long v) { this.waveId = v; }
    public String getSourceType() { return sourceType; }
    public void setSourceType(String v) { this.sourceType = v; }
    public Long getSourceConnectionId() { return sourceConnectionId; }
    public void setSourceConnectionId(Long v) { this.sourceConnectionId = v; }
    public String getExternalOrderNo() { return externalOrderNo; }
    public void setExternalOrderNo(String v) { this.externalOrderNo = v; }
    public String getExecutionType() { return executionType; }
    public void setExecutionType(String v) { this.executionType = v; }
    public String getSettlementMode() { return settlementMode; }
    public void setSettlementMode(String v) { this.settlementMode = v; }
}
