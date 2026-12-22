package com.fleexspace.masterdata.service;

/**
 * 库位引用判定 SPI（D-102-01 同类删除面排查）：库位是否已被库存账本引用。
 * 生产实现在 fleex-inventory（InventoryLocationReferenceChecker）；无实现时视为无引用
 * （仅主数据场景），与 ProductReferenceChecker / BoxTypeReferenceChecker 同口径。
 */
public interface LocationReferenceChecker {
    boolean isReferenced(Long tenantId, Long locationId);
}
