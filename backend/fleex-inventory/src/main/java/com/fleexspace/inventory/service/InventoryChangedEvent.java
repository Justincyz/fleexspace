package com.fleexspace.inventory.service;

/**
 * 正品库存变动事件（§108）：库存内核一切数量变化落流水时发布，
 * 核心域只带标识、不依赖对接模块；平台库存自动回写在提交后消费
 * （防抖合并），失败不阻断库存作业。次品变动不影响可售量、不发布。
 */
public record InventoryChangedEvent(Long tenantId, Long customerId, Long warehouseId,
                                    Long productId, String operator) {
}
