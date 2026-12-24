package com.fleexspace.inbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.RelabelWorkRecord;
import com.fleexspace.inbound.domain.ReturnLine;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.RelabelWorkRecordRepository;
import com.fleexspace.inbound.repo.ReturnLineRepository;
import com.fleexspace.inbound.repo.ReturnOrderRepository;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.service.OmsAccountService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 换标作业（TC-WP07-013 落点）：WMS 换标服务队列的服务层——建单 → 开始处理 →
 * 拣货 → 完成（录实际换标件数），状态机与 UI 界面记录页签逐值对齐
 * （待处理 PENDING / 待拣货 TO_PICK / 处理中 PROCESSING / 已处理 COMPLETED）。
 *
 * <p>口径要点：
 * <ul>
 *   <li>建单前置：退件单须已结束清点（COUNTED）——换标对象是清点后的实物，
 *       计划件数以清点正品数为上限（换标是把正品恢复可售，次品走 D0010 处置集）；</li>
 *   <li>同一退件行同时只允许一张未完成作业（防重复建单双收凭证）；</li>
 *   <li>正品已上架处置的行不得再建换标作业（货物已按原标入账）；</li>
 *   <li>完成件数可小于计划（按实际计费，TC-WP07-012），可为 0（作业核销：
 *       结论为无实际换标时以 0 完成，凭证效力等同无作业——见
 *       {@link #actualRelabeledQty} 的口径注记）；</li>
 *   <li>OMS 读面客户定界：账号定归属客户，他人记录按不存在处理（与退件
 *       OMS 面 §60/§64 同口径）。</li>
 * </ul>
 */
@Service
public class RelabelWorkService {

    public record CreateCommand(Long returnOrderId, Long returnLineId, int plannedQty,
                                String newFnsku, String newFnskuBarcode) {
    }

    private final RelabelWorkRecordRepository recordRepository;
    private final ReturnOrderRepository orderRepository;
    private final ReturnLineRepository lineRepository;
    private final InboundDocNoGenerator docNoGenerator;
    private final OmsAccountService omsAccountService;

    public RelabelWorkService(RelabelWorkRecordRepository recordRepository,
                              ReturnOrderRepository orderRepository,
                              ReturnLineRepository lineRepository,
                              InboundDocNoGenerator docNoGenerator,
                              OmsAccountService omsAccountService) {
        this.recordRepository = recordRepository;
        this.orderRepository = orderRepository;
        this.lineRepository = lineRepository;
        this.docNoGenerator = docNoGenerator;
        this.omsAccountService = omsAccountService;
    }

    // ---------------------------------------------------------------- 建单与作业推进（WMS）

    @Transactional
    public RelabelWorkRecord create(Long tenantId, CreateCommand cmd, String operator) {
        ReturnOrder order = orderRepository.findByTenantIdAndIdLocked(tenantId, cmd.returnOrderId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "退件单不存在: " + cmd.returnOrderId()));
        if (order.getStatus() != ReturnOrder.Status.COUNTED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "退件单未完成清点，不可建立换标作业");
        }
        ReturnLine line = lineRepository.findByTenantIdAndId(tenantId, cmd.returnLineId())
                .filter(l -> l.getReturnOrderId().equals(order.getId()))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "退件行不存在: " + cmd.returnLineId()));
        if (line.isGoodProcessed()) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "该行正品已上架处置，不可再建立换标作业");
        }
        if (cmd.plannedQty() <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "计划换标件数必须大于 0");
        }
        // 深挖十六轮：累计口径——已完成作业 completedQty 合计 + 本次计划不得超过
        // 清点正品数，此前只看单张，完成后重建可超实物并多收按件换标费
        int completedSum = recordRepository.findByTenantIdAndReturnLineId(tenantId, line.getId())
                .stream().filter(r -> r.getStatus() == RelabelWorkRecord.Status.COMPLETED)
                .mapToInt(RelabelWorkRecord::getCompletedQty).sum();
        if (completedSum + cmd.plannedQty() > line.getCountedGoodQty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "计划换标件数累计不得超过清点正品数 " + line.getCountedGoodQty()
                            + "（已完成 " + completedSum + "）");
        }
        boolean hasOpen = !recordRepository.findByTenantIdAndReturnLineIdAndStatusNot(
                tenantId, line.getId(), RelabelWorkRecord.Status.COMPLETED).isEmpty();
        if (hasOpen) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "该行已有未完成的换标作业记录");
        }
        RelabelWorkRecord record = new RelabelWorkRecord();
        record.setTenantId(tenantId);
        record.setDocNo(docNoGenerator.docNo(tenantId, "RELABEL_WORK", "FRST"));
        record.setReturnOrderId(order.getId());
        record.setReturnLineId(line.getId());
        record.setCustomerId(order.getCustomerId());
        record.setWarehouseId(order.getWarehouseId());
        record.setProductId(line.getProductId());
        record.setNewFnsku(blankToNull(cmd.newFnsku()));
        record.setNewFnskuBarcode(blankToNull(cmd.newFnskuBarcode()));
        record.setPlannedQty(cmd.plannedQty());
        record.setCompletedQty(0);
        record.setStatus(RelabelWorkRecord.Status.PENDING);
        record.setCreatedBy(operator);
        record.setUpdatedBy(operator);
        return recordRepository.save(record);
    }

    /** 确认并开始处理：待处理 → 待拣货（UI 界面记录原文动作）。 */
    @Transactional
    public RelabelWorkRecord start(Long tenantId, Long recordId, String operator) {
        RelabelWorkRecord record = getForUpdate(tenantId, recordId);
        if (record.getStatus() != RelabelWorkRecord.Status.PENDING) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "只有待处理的换标作业可开始处理");
        }
        record.setStatus(RelabelWorkRecord.Status.TO_PICK);
        record.setUpdatedBy(operator);
        return recordRepository.save(record);
    }

    /** 拣货确认：待拣货 → 处理中（进入装箱/换标执行）。 */
    @Transactional
    public RelabelWorkRecord pick(Long tenantId, Long recordId, String operator) {
        RelabelWorkRecord record = getForUpdate(tenantId, recordId);
        if (record.getStatus() != RelabelWorkRecord.Status.TO_PICK) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "只有待拣货的换标作业可确认拣货");
        }
        record.setStatus(RelabelWorkRecord.Status.PROCESSING);
        record.setUpdatedBy(operator);
        return recordRepository.save(record);
    }

    /** 完成：处理中 → 已处理，录实际换标件数（计费触发量，0 为核销完成）。 */
    @Transactional
    public RelabelWorkRecord complete(Long tenantId, Long recordId, int completedQty, String operator) {
        RelabelWorkRecord record = getForUpdate(tenantId, recordId);
        if (record.getStatus() != RelabelWorkRecord.Status.PROCESSING) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "只有处理中的换标作业可完成");
        }
        if (completedQty < 0 || completedQty > record.getPlannedQty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "实际换标件数须在 0 ~ 计划件数 " + record.getPlannedQty() + " 之间");
        }
        record.setCompletedQty(completedQty);
        record.setStatus(RelabelWorkRecord.Status.COMPLETED);
        record.setUpdatedBy(operator);
        return recordRepository.save(record);
    }

    private RelabelWorkRecord getForUpdate(Long tenantId, Long recordId) {
        return recordRepository.findByTenantIdAndIdLocked(tenantId, recordId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "换标作业记录不存在: " + recordId));
    }

    // ---------------------------------------------------------------- 查询面

    @Transactional(readOnly = true)
    public RelabelWorkRecord get(Long tenantId, Long recordId) {
        return recordRepository.findByTenantIdAndId(tenantId, recordId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "换标作业记录不存在: " + recordId));
    }

    /** WMS 队列：按仓库列（status 为空 = 全部页签）。 */
    @Transactional(readOnly = true)
    public List<RelabelWorkRecord> listForWarehouse(Long tenantId, Long warehouseId,
                                                    RelabelWorkRecord.Status status) {
        if (status != null) {
            return recordRepository.findByTenantIdAndWarehouseIdAndStatusOrderByIdAsc(tenantId, warehouseId, status);
        }
        return recordRepository.findByTenantIdAndWarehouseIdOrderByIdAsc(tenantId, warehouseId);
    }

    @Transactional(readOnly = true)
    public List<RelabelWorkRecord> listForReturnOrder(Long tenantId, Long returnOrderId) {
        return recordRepository.findByTenantIdAndReturnOrderIdOrderByIdAsc(tenantId, returnOrderId);
    }

    /** OMS 读面（客户定界）：只回账号归属客户的作业记录。 */
    @Transactional(readOnly = true)
    public List<RelabelWorkRecord> listForCustomer(Long tenantId, String account) {
        OmsAccount acc = omsAccountService.getAccount(tenantId, account);
        return recordRepository.findByTenantIdAndCustomerIdOrderByIdDesc(tenantId, acc.getCustomerId());
    }

    /** OMS 读面详情（客户定界）：他人记录按不存在处理，不泄露存在性。 */
    @Transactional(readOnly = true)
    public RelabelWorkRecord getForCustomer(Long tenantId, String account, Long recordId) {
        OmsAccount acc = omsAccountService.getAccount(tenantId, account);
        return recordRepository.findByTenantIdAndId(tenantId, recordId)
                .filter(r -> r.getCustomerId().equals(acc.getCustomerId()))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "换标作业记录不存在: " + recordId));
    }

    // ---------------------------------------------------------------- 计费事实口径（TC-WP07-012/013）

    /**
     * 退件单的实际换标件数 = 已完成作业记录的 completedQty 合计。
     * 计费触发口径：合计 &gt; 0 才构成触发凭证（hasRelabelWork）——作业以 0 件
     * 核销完成等同无实际换标，不得据此计收条件费用（TC-WP07-013 原文：
     * 未做换标动作不得收取二次换标费）。
     */
    @Transactional(readOnly = true)
    public int actualRelabeledQty(Long tenantId, Long returnOrderId) {
        return recordRepository.findByTenantIdAndReturnOrderIdOrderByIdAsc(tenantId, returnOrderId).stream()
                .filter(r -> r.getStatus() == RelabelWorkRecord.Status.COMPLETED)
                .mapToInt(RelabelWorkRecord::getCompletedQty)
                .sum();
    }

    /** 该行是否存在未完成作业（ReturnService 上架守卫用）。 */
    @Transactional(readOnly = true)
    public boolean hasOpenRecordForLine(Long tenantId, Long returnLineId) {
        return !recordRepository.findByTenantIdAndReturnLineIdAndStatusNot(
                tenantId, returnLineId, RelabelWorkRecord.Status.COMPLETED).isEmpty();
    }

    private String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }
}
