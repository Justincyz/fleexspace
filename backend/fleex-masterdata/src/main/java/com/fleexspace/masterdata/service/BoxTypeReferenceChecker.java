package com.fleexspace.masterdata.service;

/**
 * 箱型引用检查 SPI（TC-WP02-008）：箱型被入库单引用后禁止删除。
 * 引用方（入库单）在 WP-04，届时提供实现；当前无实现 = 尚无引用源，删除放行。
 */
public interface BoxTypeReferenceChecker {

    boolean isReferenced(Long tenantId, Long boxTypeId);
}
