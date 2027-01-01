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
import com.fleexspace.outbound.domain.OutboundException;
import com.fleexspace.outbound.repo.OutboundExceptionRepository;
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
    private final OutboundExceptionRepository exceptionRepository;

    public WaveService(WaveOrderRepository waveRepository,
                       WaveRuleRepository ruleRepository,
                       WavePickLineRepository pickLineRepository,
                       OutboundOrderRepository orderRepository,
                       OutboundLineRepository lineRepository,
                       InventoryLockRepository lockRepository,
                       InventoryRepository inventoryRepository,
                       OutboundDocNoGenerator docNoGenerator,
                       OutboundExceptionRepository exceptionRepository) {
        this.waveRepository = waveRepository;
        this.ruleRepository = ruleRepository;
        this.pickLineRepository = pickLineRepository;
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
        this.lockRepository = lockRepository;
        this.inventoryRepository = inventoryRepository;
        this.docNoGenerator = docNoGenerator;
        this.exceptionRepository = exceptionRepository;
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
        // 深挖十轮：重复勾选同一单明示拒绝（拣货行不得双倍）；订单按 id 升序行锁取单，
        // 并发双建波/建波 vs 截单串行化且不互等死锁。
        if (orderIds.stream().distinct().count() != orderIds.size()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "手工波次勾选含重复出库单");
        }
        List<OutboundOrder> orders = new ArrayList<>();
        Long warehouseId = null;
        for (Long orderId : orderIds.stream().sorted().toList()) {
            OutboundOrder order = orderRepository.findByTenantIdAndIdLocked(tenantId, orderId)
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
        // 深挖十轮：候选快照后逐单行锁复检（并发截单/建波后状态已变者剔除，不重复入波）
        List<OutboundOrder> picked = new ArrayList<>();
        for (OutboundOrder candidate : candidates.stream()
                .sorted(java.util.Comparator.comparing(OutboundOrder::getId)).toList()) {
            if (picked.size() >= rule.getMaxOrdersPerWave()) {
                break;
            }
            OutboundOrder locked = orderRepository.findByTenantIdAndIdLocked(tenantId, candidate.getId())
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "出库单不存在: " + candidate.getId()));
            if (locked.getWmsStatus() == OutboundOrder.WmsStatus.PENDING
                    && locked.getInterceptionStatus() == OutboundOrder.InterceptionStatus.NONE) {
                picked.add(locked);
            }
        }
        if (picked.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "当前无待处理出库单可成波（仓库 " + rule.getWarehouseId() + "）");
        }
        // 深挖二十七轮：复检剔除后不足量同样受规则约束（此前并发下生成违规小波次）
        if (picked.size() < rule.getMaxOrdersPerWave() && !rule.isAllowPartialWave()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "复检后可成波单量 " + picked.size() + " 小于每波上限 " + rule.getMaxOrdersPerWave()
                            + "，且规则「" + rule.getName() + "」未勾选不足量单独成波，本次不生成波次");
        }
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
        // 深挖十轮：订单（id 升序）→波次行锁序与标记异常/截单摘单一致；
        // 已消散/已完成波次不可再完成拣货，已拣货完成重复触发幂等返回。
        List<OutboundOrder> waveOrders = orderRepository.findByTenantIdAndWaveId(tenantId, waveId).stream()
                .map(OutboundOrder::getId).sorted()
                .map(id -> orderRepository.findByTenantIdAndIdLocked(tenantId, id).orElseThrow())
                .toList();
        WaveOrder wave = waveRepository.findByTenantIdAndIdLocked(tenantId, waveId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "波次不存在: " + waveId));
        if (wave.getStatus() == WaveOrder.Status.PICKING_DONE) {
            return wave;
        }
        if (wave.getStatus() != WaveOrder.Status.OPEN) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "波次当前状态不可完成拣货: " + wave.getStatus());
        }
        for (OutboundOrder order : waveOrders) {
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
        OutboundOrder order = orderRepository.findByTenantIdAndIdLocked(tenantId, orderId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "出库单不存在: " + orderId));
        if (order.getWaveId() == null) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "订单不在波次内，不可标记异常");
        }
        // 深挖十轮：仅拣货中订单可标记异常——已复核/已打包/已出库订单 waveId 仍在，
        // 不得被打回异常挂起（状态机完整性）。
        if (order.getWmsStatus() != OutboundOrder.WmsStatus.PICKING) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "仅拣货中订单可标记异常，当前: " + order.getWmsStatus());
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
        OutboundOrder order = orderRepository.findByTenantIdAndIdLocked(tenantId, orderId)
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
        OutboundOrder order = orderRepository.findByTenantIdAndIdLocked(tenantId, orderId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "出库单不存在: " + orderId));
        if (order.getWmsStatus() != OutboundOrder.WmsStatus.ABNORMAL_HOLD) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "订单未处于异常挂起状态: " + order.getWmsStatus());
        }
        // 深挖十轮：已确认异常（OPEN 异常单在队）必须经异常单处置出清，
        // 不得经移除异常绕过回主线（否则异常单处置时可释放取消已回主线订单）。
        if (exceptionRepository.existsByTenantIdAndOutboundOrderIdAndStatus(
                tenantId, orderId, OutboundException.Status.OPEN)) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "本单已有待处置异常单，请经异常单处置出清，不可直接移除异常");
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
            WaveOrder wave = waveRepository.findByTenantIdAndIdLocked(tenantId, waveId)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "波次不存在: " + waveId));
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

    /** 波次列表行（契约 WMS v1.0.28）：波次本体 + 波内订单数（空波次如实 0）。 */
    public record WaveListView(WaveOrder wave, long orderCount) {
    }

    /**
     * WMS 波次列表（frontend/README §108 登记销项）：按仓全量台账含空波次
     * （此前前端由出库单行派生、空波次不可见），status 可选筛选，id 降序；
     * 订单数批量回填不逐波查询。
     */
    @Transactional(readOnly = true)
    public List<WaveListView> listWaves(Long tenantId, Long warehouseId, WaveOrder.Status status) {
        List<WaveOrder> waves = status == null
                ? waveRepository.findByTenantIdAndWarehouseIdOrderByIdDesc(tenantId, warehouseId)
                : waveRepository.findByTenantIdAndWarehouseIdAndStatusOrderByIdDesc(
                        tenantId, warehouseId, status);
        if (waves.isEmpty()) {
            return List.of();
        }
        java.util.Map<Long, Long> counts = new java.util.HashMap<>();
        for (Object[] row : orderRepository.countByWaveIds(
                tenantId, waves.stream().map(WaveOrder::getId).toList())) {
            counts.put((Long) row[0], (Long) row[1]);
        }
        return waves.stream()
                .map(w -> new WaveListView(w, counts.getOrDefault(w.getId(), 0L)))
                .toList();
    }

    @Transactional(readOnly = true)
    public WaveOrder getWave(Long tenantId, Long waveId) {
        return waveRepository.findByTenantIdAndId(tenantId, waveId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "波次不存在: " + waveId));
    }

    @Transactional(readOnly = true)
    public List<WavePickLine> pickList(Long tenantId, Long waveId, WavePickLine.ViewType viewType) {
        // 矩阵四批 C 组实测修复：波次不存在/他租户此前静默回空清单，冒充「无拣货行」
        // （PDA 拣货确认亦误判为产品不在清单）；先校验波次存在明示 404，
        // PDA 侧 BizException 转 REJECTED 回执口径不变。
        getWave(tenantId, waveId);
        return pickLineRepository.findByTenantIdAndWaveIdAndViewType(tenantId, waveId, viewType);
    }
}
