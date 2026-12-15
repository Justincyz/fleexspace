package com.fleexspace.outbound.service;

/**
 * 出库完成事件（§105 自动发货确认接线）：doComplete 事务内发布，
 * 消费方以 AFTER_COMMIT 监听——回传失败不阻断出库完成、不回滚扣减/费用单。
 * 核心域不依赖对接模块，事件只带标识，来源判定归对接管道层。
 */
public record OutboundCompletedEvent(Long tenantId, Long outboundOrderId, String operator) {
}
