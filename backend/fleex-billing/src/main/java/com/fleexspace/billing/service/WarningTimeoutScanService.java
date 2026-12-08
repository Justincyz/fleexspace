package com.fleexspace.billing.service;

import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.domain.TransshipmentOrder;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.repo.TransshipmentOrderRepository;
import com.fleexspace.platform.domain.WarningCondition;
import com.fleexspace.platform.domain.WarningConditionSpec;
import com.fleexspace.platform.domain.WarningRule;
import com.fleexspace.platform.repo.WarningRuleRepository;
import com.fleexspace.platform.service.WarningConditionsCodec;
import com.fleexspace.platform.service.WarningEvaluationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 预警超时扫描（P0009 超时类条件的产生侧）：由调度（ScheduledJobs warning-scan，
 * 总开关 fleex.scheduling.enabled 门控、间隔走 cron 配置）逐租户调用；也可服务级直调。
 * 本服务只负责「找候选单据 + 组装超时事实」，命中/阈值/去重统一归 WarningEvaluationService。
 *
 * <p><b>暂行口径（总控裁定，P0009 §四开放项，待领星实测证据修订）</b>：
 * <ul>
 *   <li>起算点 = 单据的最近状态时间 updatedAt（各单据无逐节点时间戳字段，本口径以
 *       状态推进时间近似节点进入时间）；状态推进即刷新起算点，单据完结离开候选状态
 *       集后不再产生，已产生消息不自动消警（处理闭环归队列侧）。</li>
 *   <li>候选状态映射（本系统状态机可判定的节点）：
 *       入库上架超时 = 入库单 RECEIVED / PUTAWAY_IN_PROGRESS；
 *       生成波次超时 = 出库单 WMS PENDING（已同步未成波次）；
 *       拣货超时 = WMS PICKING；出库超时 = WMS PENDING_OUTBOUND；
 *       截单处理超时 = 截单状态 REQUESTED / PROCESSING；
 *       备货中转出库超时 = 转运单 RECEIVED / PARTIALLY_SHIPPED。</li>
 *   <li>暂无数据源、不产生候选的条件（规则可配、评估不命中，待数据源接入后补）：
 *       揽收/签收/滞留/退件签收（双类型共 8 项，承运商轨迹未接入）；
 *       备货中转截单处理（转运单无截单状态建模）；
 *       波次单拣货超时（波次跨多客户、无单一客户落点，与 P0009 落点口径冲突，待裁定）。</li>
 * </ul>
 */
@Service
public class WarningTimeoutScanService {

    private static final Logger log = LoggerFactory.getLogger(WarningTimeoutScanService.class);
    private static final String OPERATOR = "warning-scan";

    private final WarningRuleRepository ruleRepository;
    private final WarningEvaluationService evaluationService;
    private final InboundOrderRepository inboundOrderRepository;
    private final OutboundOrderRepository outboundOrderRepository;
    private final TransshipmentOrderRepository transshipmentOrderRepository;

    public WarningTimeoutScanService(WarningRuleRepository ruleRepository,
                                     WarningEvaluationService evaluationService,
                                     InboundOrderRepository inboundOrderRepository,
                                     OutboundOrderRepository outboundOrderRepository,
                                     TransshipmentOrderRepository transshipmentOrderRepository) {
        this.ruleRepository = ruleRepository;
        this.evaluationService = evaluationService;
        this.inboundOrderRepository = inboundOrderRepository;
        this.outboundOrderRepository = outboundOrderRepository;
        this.transshipmentOrderRepository = transshipmentOrderRepository;
    }

    /**
     * 扫描一个租户，返回新生成的预警消息数。
     * 先按全部启用规则汇总各超时条件的最小阈值（查询下界），逐条件查候选单据后交评估
     * （评估按各规则自己的阈值再判，避免小阈值规则替大阈值规则抢跑）。
     */
    @Transactional
    public int scanTenant(Long tenantId, Instant now) {
        List<WarningRule> rules = ruleRepository.findByTenantIdAndEnabledTrueOrderByIdAsc(tenantId);
        if (rules.isEmpty()) {
            return 0;
        }
        Map<WarningCondition, Integer> minThresholds = new EnumMap<>(WarningCondition.class);
        for (WarningRule rule : rules) {
            for (WarningConditionSpec spec : WarningConditionsCodec.decode(rule.getConditionsJson())) {
                if (spec.code().isThresholdRequired() && spec.thresholdHours() != null) {
                    minThresholds.merge(spec.code(), spec.thresholdHours(), Math::min);
                }
            }
        }
        int created = 0;
        for (Map.Entry<WarningCondition, Integer> e : minThresholds.entrySet()) {
            Instant cutoff = now.minusSeconds(e.getValue() * 3600L);
            created += scanCondition(tenantId, e.getKey(), cutoff);
        }
        if (created > 0) {
            log.info("预警超时扫描：租户 {} 新生成 {} 条", tenantId, created);
        }
        return created;
    }

    private int scanCondition(Long tenantId, WarningCondition condition, Instant cutoff) {
        return switch (condition) {
            case INBOUND_PUTAWAY_TIMEOUT -> {
                int n = 0;
                for (InboundOrder o : inboundOrderRepository.findByTenantIdAndStatusInAndUpdatedAtBefore(
                        tenantId, List.of(InboundOrder.Status.RECEIVED, InboundOrder.Status.PUTAWAY_IN_PROGRESS),
                        cutoff)) {
                    n += evaluationService.evaluate(tenantId, new WarningEvaluationService.Fact(
                            condition, o.getDocNo(), "INBOUND_ORDER", o.getWarehouseId(), o.getCustomerId(),
                            WarningEvaluationService.JobTimestamps.received(o.getUpdatedAt()), o.getUpdatedAt()),
                            OPERATOR);
                }
                yield n;
            }
            case DROPSHIP_WAVE_TIMEOUT -> scanOutboundByWmsStatus(tenantId, condition,
                    OutboundOrder.WmsStatus.PENDING, cutoff);
            case DROPSHIP_PICKING_TIMEOUT -> scanOutboundByWmsStatus(tenantId, condition,
                    OutboundOrder.WmsStatus.PICKING, cutoff);
            case DROPSHIP_OUTBOUND_TIMEOUT -> scanOutboundByWmsStatus(tenantId, condition,
                    OutboundOrder.WmsStatus.PENDING_OUTBOUND, cutoff);
            case DROPSHIP_INTERCEPT_TIMEOUT -> {
                int n = 0;
                for (OutboundOrder o : outboundOrderRepository
                        .findByTenantIdAndInterceptionStatusInAndUpdatedAtBefore(tenantId,
                                List.of(OutboundOrder.InterceptionStatus.REQUESTED,
                                        OutboundOrder.InterceptionStatus.PROCESSING), cutoff)) {
                    n += evaluateOutbound(tenantId, condition, o);
                }
                yield n;
            }
            case TRANSFER_OUTBOUND_TIMEOUT -> {
                int n = 0;
                for (TransshipmentOrder o : transshipmentOrderRepository
                        .findByTenantIdAndStatusInAndUpdatedAtBefore(tenantId,
                                List.of(TransshipmentOrder.Status.RECEIVED,
                                        TransshipmentOrder.Status.PARTIALLY_SHIPPED), cutoff)) {
                    n += evaluationService.evaluate(tenantId, new WarningEvaluationService.Fact(
                            condition, o.getDocNo(), "TRANSSHIPMENT_ORDER", o.getWarehouseId(), o.getCustomerId(),
                            WarningEvaluationService.JobTimestamps.empty(), o.getUpdatedAt()),
                            OPERATOR);
                }
                yield n;
            }
            // 无数据源条件（类注释口径）：不产生候选，评估自然不命中。
            default -> 0;
        };
    }

    private int scanOutboundByWmsStatus(Long tenantId, WarningCondition condition,
                                        OutboundOrder.WmsStatus status, Instant cutoff) {
        int n = 0;
        for (OutboundOrder o : outboundOrderRepository
                .findByTenantIdAndWmsStatusAndUpdatedAtBefore(tenantId, status, cutoff)) {
            n += evaluateOutbound(tenantId, condition, o);
        }
        return n;
    }

    private int evaluateOutbound(Long tenantId, WarningCondition condition, OutboundOrder o) {
        return evaluationService.evaluate(tenantId, new WarningEvaluationService.Fact(
                condition, o.getDocNo(), "OUTBOUND_ORDER", o.getWarehouseId(), o.getCustomerId(),
                WarningEvaluationService.JobTimestamps.empty(), o.getUpdatedAt()),
                OPERATOR);
    }
}
