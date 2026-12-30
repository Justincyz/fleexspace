package com.fleexspace.platform.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 预警消息（P0009 §一.3 / 规格 §10.3）：预警两段式模型的队列侧——规则命中产生，
 * 本队列只做呈现与处理闭环（待处理 / 已处理，可回退）。
 *
 * <p>与「异常必有落点」的衔接：每条消息必须绑定单据（docNo + docType）+ 仓库 + 客户
 * 与来源规则（ruleId），处理闭环即出清路径。唯一例外（总控裁定 2026-12-08）：波次单
 * 拣货超时（WAVE_PICKING_TIMEOUT）的消息绑波次单据 + 仓库、customerId 为空，落点
 * 队列为 WMS 波次作业面。作业时间戳组（生成波次/拣货/出库/上网/
 * 妥投/收货/清点）按批次X §六列表列登记，呈现随单据类型取舍、无来源者为 null。
 *
 * <p>推送留痕（D0011）：群聊推送的成败只落本消息的 pushStatus / pushError / pushedAt，
 * 可查可追；webhook 地址与 key 永不入本表与日志。系统提示渠道 pushStatus = NOT_REQUIRED。
 */
@Entity
@Table(name = "platform_warning_message")
public class WarningMessage extends BaseEntity {

    public enum Status { PENDING, HANDLED }

    /** 群聊推送状态：NOT_REQUIRED（系统提示渠道）/ PENDING（待推送）/ SENDING（已认领发送中）/ SENT / FAILED。 */
    public enum PushStatus { NOT_REQUIRED, PENDING, SENDING, SENT, FAILED }

    @Column(name = "rule_id", nullable = false)
    private Long ruleId;

    /** 预警类型 = 触发条件代码（WarningCondition 名）。 */
    @Column(name = "warning_type", nullable = false, length = 48)
    private String warningType;

    @Column(name = "doc_no", nullable = false, length = 64)
    private String docNo;

    /** 单据类型：INBOUND_ORDER / OUTBOUND_ORDER / EXCEPTION_PARCEL / WAVE_ORDER / TEST（测试推送）等。 */
    @Column(name = "doc_type", nullable = false, length = 32)
    private String docType;

    /** 仓库落点：真实单据消息必填（评估入口强制）；仅测试推送消息（docType=TEST）可空。 */
    @Column(name = "warehouse_id")
    private Long warehouseId;

    /** 客户落点：除波次单拣货超时（docType=WAVE_ORDER，总控裁定 2026-12-08）外必填，评估入口按条件类型分流强制。 */
    @Column(name = "customer_id")
    private Long customerId;

    /** 预警摘要（规则名 + 单据 + 类型 + 时间的文本形态，队列呈现与推送内容同源）。 */
    @Column(nullable = false, length = 1024)
    private String summary;

    @Column(name = "warned_at", nullable = false)
    private Instant warnedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private Status status = Status.PENDING;

    /** 处理人（员工 id；REST 层从登录身份解析，见 WarningMessageController）。 */
    @Column(name = "handler_id")
    private Long handlerId;

    @Column(name = "handler_name", length = 64)
    private String handlerName;

    @Column(name = "handled_at")
    private Instant handledAt;

    // ---- 单据作业时间戳组（批次X §六列；无来源为 null） ----
    @Column(name = "wave_at")
    private Instant waveAt;
    @Column(name = "picked_at")
    private Instant pickedAt;
    @Column(name = "outbound_at")
    private Instant outboundAt;
    @Column(name = "online_at")
    private Instant onlineAt;
    @Column(name = "delivered_at")
    private Instant deliveredAt;
    @Column(name = "received_at")
    private Instant receivedAt;
    @Column(name = "counted_at")
    private Instant countedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "push_status", nullable = false, length = 12)
    private PushStatus pushStatus = PushStatus.NOT_REQUIRED;

    /** 推送失败原因（errcode/errmsg 原文，不含 webhook 地址与 key）。 */
    @Column(name = "push_error", length = 512)
    private String pushError;

    @Column(name = "pushed_at")
    private Instant pushedAt;

    /**
     * 深挖五十八轮（§176 登记接续）：推送认领时刻——SENDING 租约锚点，多实例
     * 并发冲刷以条件更新认领防双发；认领过期（发送实例崩溃）可被回收重发。
     * SENT/FAILED 回写时清空。
     */
    @Column(name = "push_claimed_at")
    private Instant pushClaimedAt;

    public Long getRuleId() { return ruleId; }
    public void setRuleId(Long ruleId) { this.ruleId = ruleId; }
    public String getWarningType() { return warningType; }
    public void setWarningType(String warningType) { this.warningType = warningType; }
    public String getDocNo() { return docNo; }
    public void setDocNo(String docNo) { this.docNo = docNo; }
    public String getDocType() { return docType; }
    public void setDocType(String docType) { this.docType = docType; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long warehouseId) { this.warehouseId = warehouseId; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public String getSummary() { return summary; }
    public void setSummary(String summary) { this.summary = summary; }
    public Instant getWarnedAt() { return warnedAt; }
    public void setWarnedAt(Instant warnedAt) { this.warnedAt = warnedAt; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Long getHandlerId() { return handlerId; }
    public void setHandlerId(Long handlerId) { this.handlerId = handlerId; }
    public String getHandlerName() { return handlerName; }
    public void setHandlerName(String handlerName) { this.handlerName = handlerName; }
    public Instant getHandledAt() { return handledAt; }
    public void setHandledAt(Instant handledAt) { this.handledAt = handledAt; }
    public Instant getWaveAt() { return waveAt; }
    public void setWaveAt(Instant waveAt) { this.waveAt = waveAt; }
    public Instant getPickedAt() { return pickedAt; }
    public void setPickedAt(Instant pickedAt) { this.pickedAt = pickedAt; }
    public Instant getOutboundAt() { return outboundAt; }
    public void setOutboundAt(Instant outboundAt) { this.outboundAt = outboundAt; }
    public Instant getOnlineAt() { return onlineAt; }
    public void setOnlineAt(Instant onlineAt) { this.onlineAt = onlineAt; }
    public Instant getDeliveredAt() { return deliveredAt; }
    public void setDeliveredAt(Instant deliveredAt) { this.deliveredAt = deliveredAt; }
    public Instant getReceivedAt() { return receivedAt; }
    public void setReceivedAt(Instant receivedAt) { this.receivedAt = receivedAt; }
    public Instant getCountedAt() { return countedAt; }
    public void setCountedAt(Instant countedAt) { this.countedAt = countedAt; }
    public PushStatus getPushStatus() { return pushStatus; }
    public void setPushStatus(PushStatus pushStatus) { this.pushStatus = pushStatus; }
    public String getPushError() { return pushError; }
    public void setPushError(String pushError) { this.pushError = pushError; }
    public Instant getPushedAt() { return pushedAt; }
    public void setPushedAt(Instant pushedAt) { this.pushedAt = pushedAt; }
    public Instant getPushClaimedAt() { return pushClaimedAt; }
    public void setPushClaimedAt(Instant pushClaimedAt) { this.pushClaimedAt = pushClaimedAt; }
}
