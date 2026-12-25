package com.fleexspace.billing.service;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.FeeDocumentLine;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.platform.service.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 费用单手动调整（规格 §5.7 / 批次 C、I 实测，WP-09，TC-WP09-008）：
 * - 仅「已计费、未出账」费用单可调整；调整行分两类：增值服务费用项勾选计费
 *   （feeItemId 指向 VALUE_ADDED 类费用项，金额由调用方按次给出——领星口径为
 *   在费用单手动调整中勾选增值服务项按其计费口径产生金额）与人工增减行
 *   （如燃油差额 +0.5、挂单费 +12，金额可正可负）；
 * - 调整前须明示「调整后不可重新计费」（返回值 warning 恒带此文案，UI 侧据此确认）；
 * - 调整行金额立即计入费用单显示总额（OMS 侧金额同步），但**不**实时过账余额——
 *   在费用单出账（账单生成）时才合并过账（BillService 的 ADJUSTMENT_CHARGE，批次 I 证据）；
 * - 调整全程留 OMP 操作日志（AuditService）。
 */
@Service
public class FeeDocumentAdjustmentService {

    public static final String RECALC_FORBIDDEN_WARNING = "调整后不可重新计费";

    private final FeeDocumentRepository feeDocumentRepository;
    private final FeeItemService feeItemService;
    private final AuditService auditService;

    public FeeDocumentAdjustmentService(FeeDocumentRepository feeDocumentRepository,
                                        FeeItemService feeItemService,
                                        AuditService auditService) {
        this.feeDocumentRepository = feeDocumentRepository;
        this.feeItemService = feeItemService;
        this.auditService = auditService;
    }

    public record AdjustmentResult(FeeDocument document, String warning) {
    }

    /**
     * 新增一条调整行：feeItemId 非空时须为启用中的增值服务（VALUE_ADDED）费用项（勾选计费），
     * 行名取费用项名；为空时为人工行，name 必填。amount 为本行金额（增减额，可负）。
     */
    @Transactional
    public AdjustmentResult addAdjustment(Long tenantId, Long feeDocId, Long feeItemId, String name,
                                          BigDecimal amount, String operator) {
        FeeDocument doc = feeDocumentRepository.findByTenantIdAndIdForUpdate(tenantId, feeDocId) // 深挖十轮：费用单行锁，调整/重算 vs 出账串行化
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "费用单不存在: " + feeDocId));
        if (doc.getStatus() != FeeDocument.Status.BILLED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "仅已计费、未出账的费用单可手动调整，当前: " + doc.getStatus());
        }
        if (amount == null || amount.signum() == 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "调整金额不可为 0");
        }
        String lineName;
        if (feeItemId != null) {
            FeeItem item = feeItemService.getFeeItem(tenantId, feeItemId);
            if (item.getCategory() != FeeItem.Category.VALUE_ADDED || !item.isEnabled()) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "手动调整勾选计费仅限启用中的增值服务费用项: " + item.getName());
            }
            lineName = item.getName();
        } else {
            if (name == null || name.isBlank()) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "人工调整行须填写名称");
            }
            lineName = name;
        }
        BigDecimal amt = amount.setScale(4, RoundingMode.HALF_UP);
        if (amt.signum() == 0) {
            // 深挖十八轮：微额舍入归零此前落 0 元调整行且 adjusted=true 锁死重算
            throw new BizException(ErrorCode.VALIDATION_FAILED, "调整金额舍入后为零（行级 4 位）");
        }
        FeeDocumentLine line = new FeeDocumentLine();
        line.setTenantId(tenantId);
        line.setSide(FeeDocumentLine.Side.RECEIVABLE);
        line.setAdjustment(true);
        line.setFeeItemId(feeItemId);
        line.setFeeItemName(lineName);
        line.setQty(1);
        line.setUnitPrice(amt);
        line.setAmount(amt);
        line.setCalcTrace("手动调整（" + operator + "）：调整金额在出账时过账；" + RECALC_FORBIDDEN_WARNING);
        line.setCreatedBy(operator);
        line.setUpdatedBy(operator);
        doc.getLines().add(line);
        doc.setAdjusted(true);
        doc.setTotalAmount(doc.getTotalAmount().add(amt).setScale(4, RoundingMode.HALF_UP));
        doc.setUpdatedBy(operator);
        doc = feeDocumentRepository.save(doc);
        auditService.record(tenantId, "EMPLOYEE", operator, "FEE_DOCUMENT_ADJUSTED",
                "FEE_DOCUMENT", doc.getDocNo(),
                "新增调整行「" + lineName + "」金额 " + amt.toPlainString() + "；调整后不可重新计费；调整金额于出账时过账");
        return new AdjustmentResult(doc, RECALC_FORBIDDEN_WARNING);
    }
}
