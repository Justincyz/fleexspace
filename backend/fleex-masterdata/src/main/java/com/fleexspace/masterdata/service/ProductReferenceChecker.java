package com.fleexspace.masterdata.service;

/**
 * 产品引用检查 SPI（TC-WP02-003）：产品被库存/单据引用后禁止删除、仅可废弃。
 * masterdata 不反向依赖库存模块，引用判定由库存模块提供实现（fleex-inventory 的
 * InventoryProductReferenceChecker）；无实现时视为无引用（仅主数据场景）。
 */
public interface ProductReferenceChecker {

    boolean isReferenced(Long tenantId, Long productId);
}
