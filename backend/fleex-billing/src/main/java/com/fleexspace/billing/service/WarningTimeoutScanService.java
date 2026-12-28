package com.fleexspace.billing.service;

import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.masterdata.domain.WorkTicket;
import com.fleexspace.masterdata.repo.WorkTicketRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.domain.TransshipmentOrder;
import com.fleexspace.outbound.domain.WaveOrder;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.repo.TransshipmentOrderRepository;
import com.fleexspace.outbound.repo.WaveOrderRepository;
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
 *       拣货超时 = WMS PICKING / PENDING_REVIEW（拣货 + 拣后复核，见下条）；
 *       出库超时 = WMS PENDING_OUTBOUND；
 *       截单处理超时 = 截单状态 REQUESTED / PROCESSING；
 *       备货中转出库超时 = 转运单 RECEIVED / PARTIALLY_SHIPPED；
 *       波次单拣货超时 = 波次 OPEN（已生成、拣货未完成）。</li>
 *   <li>拣货超时的状态集扩围（总控再裁定 2026-12-09，O-30-01）：出库超时类条件全为
 *       单作业节点口径、无订单级整体条件，PENDING_REVIEW（拣后复核）原落在拣货与
 *       待出库两节点之间无超时落点；裁定不自创条件（条件全集源于领星实测枚举），
 *       将 PENDING_REVIEW 并入拣货超时状态集——复核为拣选作业段的收尾环节、语义
 *       最近，该条件节点语义由「拣货中」扩为「拣货 + 拣后复核」；起算点在进入复核
 *       时刷新，复核段须独立滞满阈值才触发，与各节点现行口径一致。</li>
 *   <li>波次单拣货超时的落点（总控裁定 2026-12-08）：波次跨多客户、无单一客户
 *       落点——消息绑波次单据（docNo = 波次号、docType = WAVE_ORDER）+ 波次所属仓，
 *       customerId 为空（仅限该条件类型），落点队列为 WMS 波次作业面；起算点沿
 *       通则取波次最近状态时间 updatedAt，去重键沿通则 = 规则 × 波次单据 × 条件。</li>
 *   <li>暂无数据源、不产生候选的条件（规则可配、评估不命中，待数据源接入后补）：
 *       揽收/签收/滞留/退件签收（双类型共 8 项，承运商轨迹未接入）；
 *       备货中转截单处理（转运单无截单状态建模）。</li>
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
    private final WaveOrderRepository waveOrderRepository;
    private final WorkTicketRepository ticketRepository;

    public WarningTimeoutScanService(WarningRuleRepository ruleRepository,
                                     WarningEvaluationService evaluationService,
                                     InboundOrderRepository inboundOrderRepository,
                                     OutboundOrderRepository outboundOrderRepository,
                                     TransshipmentOrderRepository transshipmentOrderRepository,
                                     WaveOrderRepository waveOrderRepository,
                                     WorkTicketRepository ticketRepository) {
        this.ruleRepository = ruleRepository;
        this.evaluationService = evaluationService;
        this.inboundOrderRepository = inboundOrderRepository;
        this.outboundOrderRepository = outboundOrderRepository;
        this.transshipmentOrderRepository = transshipmentOrderRepository;
        this.waveOrderRepository = waveOrderRepository;
        this.ticketRepository = ticketRepository;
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
            case DROPSHIP_PICKING_TIMEOUT -> scanOutboundByWmsStatuses(tenantId, condition,
                    List.of(OutboundOrder.WmsStatus.PICKING, OutboundOrder.WmsStatus.PENDING_REVIEW),
                    cutoff);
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
            case WAVE_PICKING_TIMEOUT -> {
                int n = 0;
                for (WaveOrder w : waveOrderRepository.findByTenantIdAndStatusInAndUpdatedAtBefore(
                        tenantId, List.of(WaveOrder.Status.OPEN), cutoff)) {
                    // 落点（总控裁定 2026-12-08）：波次单据 + 仓库，客户为空（仅此条件类型）。
                    n += evaluationService.evaluate(tenantId, new WarningEvaluationService.Fact(
                            condition, w.getDocNo(), "WAVE_ORDER", w.getWarehouseId(), null,
                            new WarningEvaluationService.JobTimestamps(
                                    w.getCreatedAt(), null, null, null, null, null, null),
                            w.getUpdatedAt()),
                            OPERATOR);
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
            case WORK_TICKET_SLA_TIMEOUT -> {
                int n = 0;
                for (WorkTicket t : ticketRepository.findByTenantIdAndStatusInAndUpdatedAtBefore(
                        tenantId, List.of(WorkTicket.Status.OPEN,
                                WorkTicket.Status.IN_PROGRESS), cutoff)) {
                    n += evaluationService.evaluate(tenantId, new WarningEvaluationService.Fact(
                            condition, t.getDocNo(), "WORK_TICKET", t.getWarehouseId(),
                            t.getCustomerId(), WarningEvaluationService.JobTimestamps.empty(),
                            t.getUpdatedAt()), OPERATOR);
                }
                yield n;
            }
            // 无数据源条件（类注释口径）：不产生候选，评估自然不命中。
            default -> 0;
        };
    }

    private int scanOutboundByWmsStatus(Long tenantId, WarningCondition condition,
                                        OutboundOrder.WmsStatus status, Instant cutoff) {
        return scanOutboundByWmsStatuses(tenantId, condition, List.of(status), cutoff);
    }

    private int scanOutboundByWmsStatuses(Long tenantId, WarningCondition condition,
                                          List<OutboundOrder.WmsStatus> statuses, Instant cutoff) {
        int n = 0;
        for (OutboundOrder o : outboundOrderRepository
                .findByTenantIdAndWmsStatusInAndUpdatedAtBefore(tenantId, statuses, cutoff)) {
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
