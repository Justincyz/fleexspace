package com.fleexspace.inventory.service;

import java.util.Collection;
import java.util.Map;

/**
 * 在途数量接缝（D-53-01，QA 第 53 轮）：在途口径以入库单据为源（规格 §6.1：
 * 已预报未收货 + 已收货未上架，逐行超收钳制；审核通过 SUBMITTED 起计，
 * 草稿/待审/驳回/取消中/已取消/已完成不计），单据与状态机属入库域
 * （fleex-inbound 的 InboundQueryService），库存域只定义本接缝、经
 * ObjectProvider 可选装配——未装配入库域时（如库存模块独立测试上下文）
 * 本部署内不存在入库单据、在途恒 0；全量装配（fleex-app）下本接缝恒有
 * 实现，规格口径恒生效。账本 qty_in_transit 列无生产写入方，不得再作
 * 在途真源（D-53-01 根因）。
 */
public interface InTransitQtyPort {

    /**
     * 客户在途总量（全部产品）：warehouseIds 为 null = 不限仓库；
     * 非空 = 仅集合内仓库（账号仓库范围收窄，TC-WP01-004）；空集 = 0。
     */
    long inTransitQtyForCustomer(Long tenantId, Long customerId, Collection<Long> warehouseIds);

    /** 客户 × 仓 × 产品在途量（OMP/WMS 库存汇总 inTransit，与 OMS 首页同源）。 */
    long inTransitQty(Long tenantId, Long customerId, Long warehouseId, Long productId);

    /** 在途聚合粒度键：仓 × 产品。 */
    record WarehouseProduct(Long warehouseId, Long productId) {
    }

    /**
     * 客户在途逐仓 × 产品聚合（契约缺口三面，frontend §103：OMS 逐产品全量库存行
     * 须含只有在途、无账本行的产品）：warehouseIds 口径同
     * {@link #inTransitQtyForCustomer}，只回在途 > 0 的粒度。默认空集 =
     * 未装配入库域时无在途单据（模块隔离上下文）。
     */
    default Map<WarehouseProduct, Long> inTransitByWarehouseProduct(
            Long tenantId, Long customerId, Collection<Long> warehouseIds) {
        return Map.of();
    }
}
