package com.fleexspace.platform.domain;

/**
 * 规则的一条推送条件（P0009 §一.2）：条件代码 + 超时小时阈值。
 * 阈值型条件（WarningCondition.isThresholdRequired）thresholdHours 必填且＞0；
 * 事件型条件 thresholdHours 必须为 null（保存时由 WarningRuleService 归一化校验）。
 * 本记录是 WarningRule.conditions 的 JSON 序列化形态（见 WarningConditionsCodec）。
 */
public record WarningConditionSpec(WarningCondition code, Integer thresholdHours) {
}
