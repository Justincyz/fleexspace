package com.fleexspace.inbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.DefectiveDisposal;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.repo.DefectiveDisposalRepository;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * 次品弃置（D0010 两场景口径之「不可入库 → 弃置」，已入账次品侧）：
 * 人工核查判定不可入库的次品库存，不走出库单、不建独立处理单——以弃置单承接
 * 申请（二次确认）→ 审批 → 执行三段（与销毁三段同一治理口径，不并行造第二套）；
 * 执行接库存层 disposeDefective 出仓，落 DEFECTIVE_DISPOSE 一等流水（单据号 = 弃置单号），
 * 同事务生成弃置费用单（来源类型 DEFECTIVE_DISPOSAL，事实含 disposedQty，
 * 与入库路径在价格表分开计价）。未入账货物的弃置走既有销毁三段链（退件/异常件），不在本服务。
 */
@Service
public class DefectiveDisposalService {

    private final DefectiveDisposalRepository disposalRepository;
    private final InventoryService inventoryService;
    private final FeeDocumentService feeDocumentService;
    private final InboundDocNoGenerator docNoGenerator;

    @PersistenceContext
    private EntityManager entityManager;

    public DefectiveDisposalService(DefectiveDisposalRepository disposalRepository,
                                    InventoryService inventoryService,
                                    FeeDocumentService feeDocumentService,
                                    InboundDocNoGenerator docNoGenerator) {
        this.disposalRepository = disposalRepository;
        this.inventoryService = inventoryService;
        this.feeDocumentService = feeDocumentService;
        this.docNoGenerator = docNoGenerator;
    }

    // ---------------------------------------------------------------- 申请

    /**
     * 弃置申请：须二次确认后提交审批（未确认直接拦截，口径同销毁申请）。
     * 校验：库存行存在、质量为次品、数量为正且不超当前可用量、弃置去向必填。
     * 同一行已有待审批申请时回既有申请（不重复建单，口径同销毁申请）。
     */
    @Transactional
    public DefectiveDisposal requestDisposal(Long tenantId, Long inventoryId, int qty, String destination,
                                             String remark, boolean confirmed, String operator) {
        if (!confirmed) {
            throw new BizException(ErrorCode.DESTRUCTION_APPROVAL_REQUIRED,
                    "弃置为不可逆操作，须二次确认后提交审批（口径同销毁，D0010）");
        }
        if (qty <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "弃置数量必须为正: " + qty);
        }
        if (destination == null || destination.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "弃置必须指定去向（弃置必有落点）");
        }
        Inventory row = inventoryService.getRow(tenantId, inventoryId);
        requireDefectiveRow(row, qty);
        // 深挖四十七轮（§149 次品弃置双申请销项）：先查后插无锁时并发同行申请
        // 双落 PENDING_APPROVAL，审批可两次出仓/双费用单。advisory 事务锁按
        // 租户+库存行串行化复查（同认领单/公告确认手法），输家命中既有申请返回。
        entityManager.createNativeQuery("select pg_advisory_xact_lock(hashtextextended(:k, 0))")
                .setParameter("k", "defective-disposal:" + tenantId + ":" + inventoryId)
                .getSingleResult();
        return disposalRepository
                .findByTenantIdAndInventoryIdAndStatus(tenantId, inventoryId, DefectiveDisposal.Status.PENDING_APPROVAL)
                .stream().findFirst()
                .orElseGet(() -> {
                    DefectiveDisposal disposal = new DefectiveDisposal();
                    disposal.setTenantId(tenantId);
                    disposal.setDocNo(docNoGenerator.docNo(tenantId, "DEFECTIVE_DISPOSAL", "DSP"));
                    disposal.setInventoryId(row.getId());
                    disposal.setCustomerId(row.getCustomerId());
                    disposal.setWarehouseId(row.getWarehouseId());
                    disposal.setProductId(row.getProductId());
                    disposal.setLocationId(row.getLocationId());
                    disposal.setQty(qty);
                    disposal.setDestination(destination);
                    disposal.setRemark(remark);
                    disposal.setOperator(operator);
                    disposal.setStatus(DefectiveDisposal.Status.PENDING_APPROVAL);
                    disposal.setRequestedAt(Instant.now());
                    disposal.setCreatedBy(operator);
                    disposal.setUpdatedBy(operator);
                    return disposalRepository.save(disposal);
                });
    }

    // ---------------------------------------------------------------- 审批执行

    /** 审批通过 → 同一事务内执行：次品出仓（DEFECTIVE_DISPOSE 流水）+ 生成弃置费用单 + 留痕闭环。 */
    @Transactional
    public DefectiveDisposal approveDisposal(Long tenantId, Long disposalId, String approver) {
        DefectiveDisposal disposal = getForUpdate(tenantId, disposalId);
        if (disposal.getStatus() != DefectiveDisposal.Status.PENDING_APPROVAL) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "弃置单已处理，不可重复审批");
        }
        // 执行时复核可用量（申请后账面可能变化）：不足时由库存层守卫原文拦截，弃置单保持待审批不推进
        inventoryService.disposeDefective(tenantId, disposal.getInventoryId(), disposal.getQty(),
                disposal.getDocNo(), approver);
        FeeDocument feeDoc = feeDocumentService.generateForDefectiveDisposal(tenantId, disposal, approver);
        disposal.setStatus(DefectiveDisposal.Status.EXECUTED);
        disposal.setApprover(approver);
        disposal.setExecutedAt(Instant.now());
        disposal.setFeeDocNo(feeDoc.getDocNo());
        disposal.setUpdatedBy(approver);
        return disposalRepository.save(disposal);
    }

    @Transactional
    public DefectiveDisposal rejectDisposal(Long tenantId, Long disposalId, String approver) {
        DefectiveDisposal disposal = getForUpdate(tenantId, disposalId);
        if (disposal.getStatus() != DefectiveDisposal.Status.PENDING_APPROVAL) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "弃置单已处理，不可重复审批");
        }
        disposal.setStatus(DefectiveDisposal.Status.REJECTED);
        disposal.setApprover(approver);
        disposal.setUpdatedBy(approver);
        return disposalRepository.save(disposal);
    }

    // ---------------------------------------------------------------- 查询

    @Transactional(readOnly = true)
    public DefectiveDisposal get(Long tenantId, Long disposalId) {
        return disposalRepository.findByTenantIdAndId(tenantId, disposalId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "弃置单不存在: " + disposalId));
    }

    /** 弃置单列表（仓库维度，待审批即弃置队列的可见落点；status 可选筛选）。 */
    @Transactional(readOnly = true)
    public List<DefectiveDisposal> list(Long tenantId, Long warehouseId, DefectiveDisposal.Status status) {
        if (status == null) {
            return disposalRepository.findByTenantIdAndWarehouseIdOrderByIdDesc(tenantId, warehouseId);
        }
        return disposalRepository.findByTenantIdAndWarehouseIdAndStatusOrderByIdDesc(tenantId, warehouseId, status);
    }

    private DefectiveDisposal getForUpdate(Long tenantId, Long disposalId) {
        // 深挖十轮：弃置单行锁——并发双审批恰一执行出仓
        return disposalRepository.findByTenantIdAndIdLocked(tenantId, disposalId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "弃置单不存在: " + disposalId));
    }

    // ---------------------------------------------------------------- 内部

    private void requireDefectiveRow(Inventory row, int qty) {
        if (row.getQuality() != Inventory.Quality.DEFECTIVE) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "仅次品库存可弃置（inventory=" + row.getId() + "）");
        }
        if (row.getQtyAvailable() < qty) {
            throw new BizException(ErrorCode.INSUFFICIENT_STOCK,
                    "次品可用库存不足：可用 " + row.getQtyAvailable() + "，需 " + qty);
        }
    }
}
