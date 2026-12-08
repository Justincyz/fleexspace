package com.fleexspace.platform.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 预警规则（P0009 §一.2 / 规格 §10.3）：预警两段式模型的产生侧——
 * 规则 = 条件集 + 阈值 + 提醒方式，命中产生 WarningMessage 并按提醒方式分发；无规则则无消息。
 *
 * <p>提醒对象口径（D0011）：WECOM_WEBHOOK 时 remindTarget = 企业微信群机器人 webhook 地址，
 * 地址本身即凭证——按密钥规格存储，本实体字段永不经 REST 明文回显（视图只出长度 + 固定掩码，
 * 仿 CustomerApiKey 口径），亦不得写入日志。SYSTEM_NOTICE 时 remindTarget 恒为 null
 * （系统提示模式下提醒对象字段形态领星未单独实测，P0009 §四开放项；本实现取「无对象」口径）。
 *
 * <p>conditions 以 JSON 文本存 conditions 列（形态见 WarningConditionSpec），
 * 读写经 WarningConditionsCodec；条件代码全集由 WarningCondition 枚举封闭。
 */
@Entity
@Table(name = "platform_warning_rule")
public class WarningRule extends BaseEntity {

    /** 提醒方式：与领星实测两种一一对应（D0011 第 1 条），不增设实测外渠道。 */
    public enum RemindType {
        /** 系统提示：命中即入预警消息队列呈现，无外部触达。 */
        SYSTEM_NOTICE,
        /** 外部群聊推送：企业微信群机器人 webhook（D0011 第 2 条协议口径）。 */
        WECOM_WEBHOOK
    }

    @Column(nullable = false, length = 128)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "remind_type", nullable = false, length = 24)
    private RemindType remindType;

    /** webhook 地址（密钥规格，仅 WECOM_WEBHOOK 非空）；REST 回显只出长度 + 固定掩码。 */
    @Column(name = "remind_target", length = 512)
    private String remindTarget;

    /** 推送条件集 JSON（[{code, thresholdHours}]），读写经 WarningConditionsCodec。 */
    @Column(name = "conditions", nullable = false, columnDefinition = "text")
    private String conditionsJson;

    @Column(nullable = false)
    private boolean enabled = true;

    /** 最近一次群聊推送成功时间（规则列表「最近推送时间」列；系统提示渠道恒为 null）。 */
    @Column(name = "last_push_at")
    private Instant lastPushAt;

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public RemindType getRemindType() { return remindType; }
    public void setRemindType(RemindType remindType) { this.remindType = remindType; }
    public String getRemindTarget() { return remindTarget; }
    public void setRemindTarget(String remindTarget) { this.remindTarget = remindTarget; }
    public String getConditionsJson() { return conditionsJson; }
    public void setConditionsJson(String conditionsJson) { this.conditionsJson = conditionsJson; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public Instant getLastPushAt() { return lastPushAt; }
    public void setLastPushAt(Instant lastPushAt) { this.lastPushAt = lastPushAt; }
}
