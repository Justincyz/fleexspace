package com.fleexspace.masterdata.service;

/**
 * 箱型引用检查 SPI（TC-WP02-008）：箱型被入库单引用后禁止删除。
 * 生产实现在 fleex-inbound（InboundBoxTypeReferenceChecker）：关联键是箱条码——
 * 入库箱（InboundBox）或箱库存（BoxInventory）以该条码留痕即视为被引用；
 * 无实现时（仅主数据场景）视为无引用，删除放行。
 */
public interface BoxTypeReferenceChecker {

    boolean isReferenced(Long tenantId, Long boxTypeId);
}
