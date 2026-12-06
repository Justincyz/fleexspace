package com.fleexspace.outbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.InventoryLock;
import com.fleexspace.inventory.repo.InventoryLockRepository;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.outbound.domain.OutboundLine;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.domain.WaveOrder;
import com.fleexspace.outbound.domain.WavePickLine;
import com.fleexspace.outbound.domain.WaveRule;
import com.fleexspace.outbound.repo.OutboundLineRepository;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.repo.WaveOrderRepository;
import com.fleexspace.outbound.repo.WavePickLineRepository;
import com.fleexspace.outbound.repo.WaveRuleRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 波次（规格 §5.3 / TC-WP05-003/004/005）：手工勾选建波与规则生成；
 * 成波时按锁定分配生成汇总（同 SKU 同库位合并）+ 分拣（逐单）两套拣货行。
 * 截单状态位非 NONE 的订单硬排除在候选之外（TC-WP06-008 前置接线，复刻修正：禁止仅软警告）。
 */
@Service
public class WaveService {

    private final WaveOrderRepository waveRepository;
    private final WaveRuleRepository ruleRepository;
    private final WavePickLineRepository pickLineRepository;
    private final OutboundOrderRepository orderRepository;
    private final OutboundLineRepository lineRepository;
    private final InventoryLockRepository lockRepository;
    private final InventoryRepository inventoryRepository;
    private final OutboundDocNoGenerator docNoGenerator;

    public WaveService(WaveOrderRepository waveRepository,
                       WaveRuleRepository ruleRepository,
                       WavePickLineRepository pickLineRepository,
                       OutboundOrderRepository orderRepository,
                       OutboundLineRepository lineRepository,
                       InventoryLockRepository lockRepository,
                       InventoryRepository inventoryRepository,
                       OutboundDocNoGenerator docNoGenerator) {
        this.waveRepository = waveRepository;
        this.ruleRepository = ruleRepository;
        this.pickLineRepository = pickLineRepository;
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
        this.lockRepository = lockRepository;
        this.inventoryRepository = inventoryRepository;
        this.docNoGenerator = docNoGenerator;
    }

    public WaveRule createRule(Long tenantId, String name, Long warehouseId, int maxOrdersPerWave,
                               boolean allowPartialWave, String operator) {
        WaveRule rule = new WaveRule();
        rule.setTenantId(tenantId);
        rule.setName(name);
        rule.setWarehouseId(warehouseId);
        rule.setMaxOrdersPerWave(maxOrdersPerWave);
        rule.setAllowPartialWave(allowPartialWave);
        rule.setEnabled(true);
        rule.setCreatedBy(operator);
        rule.setUpdatedBy(operator);
        return ruleRepository.save(rule);
    }

    /** 手工波次：按勾选建波，ruleName 为空属正常（TC-WP05-004）。 */
    @Transactional
    public WaveOrder createManualWave(Long tenantId, List<Long> orderIds, String operator) {
        if (orderIds == null || orderIds.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "手工波次至少勾选一单");
        }
        List<OutboundOrder> orders = new ArrayList<>();
        Long warehouseId = null;
        for (Long orderId : orderIds) {
            OutboundOrder order = orderRepository.findByTenantIdAndId(tenantId, orderId)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "出库单不存在: " + orderId));
            assertWaveCandidate(order);
            if (warehouseId == null) {
                warehouseId = order.getWarehouseId();
            } else if (!warehouseId.equals(order.getWarehouseId())) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "波次内订单须同仓");
            }
            orders.add(order);
        }
        return buildWave(tenantId, warehouseId, WaveOrder.Type.MANUAL, null, orders, operator);
    }

    /**
     * 规则波次（TC-WP05-003）：候选 = 本仓待处理且未截单的订单；
     * 候选量 < 每波上限且规则未允许不足量单独成波时，生成失败且提示与真实原因一致。
     */
    @Transactional
    public WaveOrder generateRuleWave(Long tenantId, Long ruleId, String operator) {
        WaveRule rule = ruleRepository.findByTenantIdAndId(tenantId, ruleId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "波次规则不存在: " + ruleId));
        if (!rule.isEnabled()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "波次规则已停用: " + rule.getName());
        }
        List<OutboundOrder> candidates = orderRepository
                .findByTenantIdAndWarehouseIdAndWmsStatus(tenantId, rule.getWarehouseId(),
                        OutboundOrder.WmsStatus.PENDING)
                .stream()
                .filter(o -> o.getInterceptionStatus() == OutboundOrder.InterceptionStatus.NONE)
                .toList();
        if (candidates.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "当前无待处理出库单可成波（仓库 " + rule.getWarehouseId() + "）");
        }
        if (candidates.size() < rule.getMaxOrdersPerWave() && !rule.isAllowPartialWave()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "待波次单量 " + candidates.size() + " 小于每波上限 " + rule.getMaxOrdersPerWave()
                            + "，且规则「" + rule.getName() + "」未勾选不足量单独成波，本次不生成波次");
        }
        List<OutboundOrder> picked = candidates.stream().limit(rule.getMaxOrdersPerWave()).toList();
        return buildWave(tenantId, rule.getWarehouseId(), WaveOrder.Type.RULE, rule.getName(), picked, operator);
    }

    private WaveOrder buildWave(Long tenantId, Long warehouseId, WaveOrder.Type type, String ruleName,
                                List<OutboundOrder> orders, String operator) {
        WaveOrder wave = new WaveOrder();
        wave.setTenantId(tenantId);
        wave.setDocNo(docNoGenerator.docNo(tenantId, "WAVE", "WAV"));
        wave.setWarehouseId(warehouseId);
        wave.setType(type);
        wave.setRuleName(ruleName);
        wave.setStatus(WaveOrder.Status.OPEN);
        wave.setCreatedBy(operator);
        wave.setUpdatedBy(operator);
        wave = waveRepository.save(wave);
        final Long waveIdFinal = wave.getId();
        // 汇总拣货行：同 SKU 同库位合并（key = productId|locationId）
        Map<String, WavePickLine> summary = new LinkedHashMap<>();
        for (OutboundOrder order : orders) {
            order.setWaveId(wave.getId());
            order.setWmsStatus(OutboundOrder.WmsStatus.PICKING);
            order.setUpdatedBy(operator);
            orderRepository.save(order);
            Map<Long, String> skuByProduct = new LinkedHashMap<>();
            for (OutboundLine line : lineRepository.findByTenantIdAndOutboundOrderId(tenantId, order.getId())) {
                skuByProduct.put(line.getProductId(), line.getSku());
            }
            for (InventoryLock lock : lockRepository.findByTenantIdAndDocNoAndStatus(
                    tenantId, order.getDocNo(), InventoryLock.Status.ACTIVE)) {
                Inventory row = inventoryRepository.findByTenantIdAndId(tenantId, lock.getInventoryId())
                        .orElseThrow();
                final String sku = skuByProduct.getOrDefault(lock.getProductId(), "");
                WavePickLine perOrder = new WavePickLine();
                perOrder.setTenantId(tenantId);
                perOrder.setWaveId(wave.getId());
                perOrder.setViewType(WavePickLine.ViewType.PER_ORDER);
                perOrder.setOutboundOrderId(order.getId());
                perOrder.setProductId(lock.getProductId());
                perOrder.setSku(sku);
                perOrder.setLocationId(row.getLocationId());
                perOrder.setQty(lock.getQty());
                perOrder.setCreatedBy(operator);
                perOrder.setUpdatedBy(operator);
                pickLineRepository.save(perOrder);
                String key = lock.getProductId() + "|" + row.getLocationId();
                WavePickLine sum = summary.computeIfAbsent(key, k -> {
                    WavePickLine s = new WavePickLine();
                    s.setTenantId(tenantId);
                    s.setWaveId(waveIdFinal);
                    s.setViewType(WavePickLine.ViewType.SUMMARY);
                    s.setProductId(lock.getProductId());
                    s.setSku(sku);
                    s.setLocationId(row.getLocationId());
                    s.setQty(0);
                    s.setCreatedBy(operator);
                    s.setUpdatedBy(operator);
                    return s;
                });
                sum.setQty(sum.getQty() + lock.getQty());
            }
        }
        summary.values().forEach(pickLineRepository::save);
        return wave;
    }

    /** 拣货完成：波次内全部订单转待复核。 */
    @Transactional
    public WaveOrder completePicking(Long tenantId, Long waveId, String operator) {
        WaveOrder wave = getWave(tenantId, waveId);
        for (OutboundOrder order : orderRepository.findByTenantIdAndWaveId(tenantId, waveId)) {
            // 截单处理中的订单不推进作业（TC-WP06-008 硬拦截）：留在拣货中，待截单终态后继续或摘单
            if (order.getWmsStatus() == OutboundOrder.WmsStatus.PICKING
                    && order.getInterceptionStatus() == OutboundOrder.InterceptionStatus.NONE) {
                order.setWmsStatus(OutboundOrder.WmsStatus.PENDING_REVIEW);
                order.setUpdatedBy(operator);
                orderRepository.save(order);
            }
        }
        wave.setStatus(WaveOrder.Status.PICKING_DONE);
        wave.setUpdatedBy(operator);
        return waveRepository.save(wave);
    }

    /**
     * 波次内标记异常（TC-WP05-005）：单据移出波次、置异常挂起（锁定保留，货仍在锁定库位，
     * 物理落点不变）；波次归零自动消散。后续二选一：移除异常回待处理重建波次，
     * 或确认异常落异常单（OutboundExceptionService）。
     */
    @Transactional
    public OutboundOrder markAbnormalInWave(Long tenantId, Long orderId, String operator) {
        OutboundOrder order = orderRepository.findByTenantIdAndId(tenantId, orderId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "出库单不存在: " + orderId));
        if (order.getWaveId() == null) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "订单不在波次内，不可标记异常");
        }
        Long waveId = order.getWaveId();
        detachFromWave(tenantId, order, operator);
        order.setWmsStatus(OutboundOrder.WmsStatus.ABNORMAL_HOLD);
        orderRepository.save(order);
        dissolveIfEmpty(tenantId, waveId, operator);
        return order;
    }

    /**
     * 截单确认摘单（WP-06）：把订单移出波次并重算汇总、空波自动消散；
     * 不改订单状态——状态收口（取消/释放锁定）由截单流程在同一事务内完成。
     */
    @Transactional
    public void detachOrderForInterception(Long tenantId, Long orderId, String operator) {
        OutboundOrder order = orderRepository.findByTenantIdAndId(tenantId, orderId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "出库单不存在: " + orderId));
        if (order.getWaveId() == null) {
            return;
        }
        Long waveId = order.getWaveId();
        detachFromWave(tenantId, order, operator);
        dissolveIfEmpty(tenantId, waveId, operator);
    }

    /** 移除异常：异常挂起 → 回待处理，可重新建波（TC-WP05-005）。 */
    @Transactional
    public OutboundOrder removeAbnormal(Long tenantId, Long orderId, String operator) {
        OutboundOrder order = orderRepository.findByTenantIdAndId(tenantId, orderId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "出库单不存在: " + orderId));
        if (order.getWmsStatus() != OutboundOrder.WmsStatus.ABNORMAL_HOLD) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "订单未处于异常挂起状态: " + order.getWmsStatus());
        }
        order.setWmsStatus(OutboundOrder.WmsStatus.PENDING);
        order.setUpdatedBy(operator);
        return orderRepository.save(order);
    }

    private void detachFromWave(Long tenantId, OutboundOrder order, String operator) {
        pickLineRepository.deleteByTenantIdAndWaveIdAndOutboundOrderId(
                tenantId, order.getWaveId(), order.getId());
        // 汇总行按剩余订单重算：删除本波次全部汇总行后按 PER_ORDER 剩余行重新汇总
        Long waveId = order.getWaveId();
        order.setWaveId(null);
        order.setUpdatedBy(operator);
        orderRepository.save(order);
        rebuildSummary(tenantId, waveId, operator);
    }

    private void rebuildSummary(Long tenantId, Long waveId, String operator) {
        List<WavePickLine> perOrder = pickLineRepository
                .findByTenantIdAndWaveIdAndViewType(tenantId, waveId, WavePickLine.ViewType.PER_ORDER);
        pickLineRepository.findByTenantIdAndWaveIdAndViewType(tenantId, waveId, WavePickLine.ViewType.SUMMARY)
                .forEach(pickLineRepository::delete);
        Map<String, WavePickLine> summary = new LinkedHashMap<>();
        for (WavePickLine line : perOrder) {
            String key = line.getProductId() + "|" + line.getLocationId();
            WavePickLine sum = summary.computeIfAbsent(key, k -> {
                WavePickLine s = new WavePickLine();
                s.setTenantId(tenantId);
                s.setWaveId(waveId);
                s.setViewType(WavePickLine.ViewType.SUMMARY);
                s.setProductId(line.getProductId());
                s.setSku(line.getSku());
                s.setLocationId(line.getLocationId());
                s.setQty(0);
                s.setCreatedBy(operator);
                s.setUpdatedBy(operator);
                return s;
            });
            sum.setQty(sum.getQty() + line.getQty());
        }
        summary.values().forEach(pickLineRepository::save);
    }

    private void dissolveIfEmpty(Long tenantId, Long waveId, String operator) {
        if (orderRepository.findByTenantIdAndWaveId(tenantId, waveId).isEmpty()) {
            WaveOrder wave = getWave(tenantId, waveId);
            wave.setStatus(WaveOrder.Status.DISSOLVED);
            wave.setUpdatedBy(operator);
            waveRepository.save(wave);
        }
    }

    private void assertWaveCandidate(OutboundOrder order) {
        if (order.getWmsStatus() != OutboundOrder.WmsStatus.PENDING) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "仅 WMS 待处理订单可入波，当前: " + order.getWmsStatus());
        }
        if (order.getInterceptionStatus() != OutboundOrder.InterceptionStatus.NONE) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "截单流程中的订单禁止入波（硬拦截）");
        }
    }

    @Transactional(readOnly = true)
    public WaveOrder getWave(Long tenantId, Long waveId) {
        return waveRepository.findByTenantIdAndId(tenantId, waveId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "波次不存在: " + waveId));
    }

    @Transactional(readOnly = true)
    public List<WavePickLine> pickList(Long tenantId, Long waveId, WavePickLine.ViewType viewType) {
        return pickLineRepository.findByTenantIdAndWaveIdAndViewType(tenantId, waveId, viewType);
    }
}
