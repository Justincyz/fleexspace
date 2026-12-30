package com.fleexspace.billing.service;

import com.fleexspace.common.domain.CurrencyCodes;

import com.fleexspace.billing.domain.GenericFeeRecord;
import com.fleexspace.billing.repo.BillRepository;
import com.fleexspace.billing.repo.GenericFeeRecordRepository;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inbound.repo.ReturnOrderRepository;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.service.SequenceAllocator;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.platform.service.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * 通用费用记录服务（决策 D0003 / P0012 项三 c / 规格 §7.8，契约 OMP v1.0.24）：
 * 头程等未结构化费用的独立记账——创建只记账不扣款（未出账），随账单汇集
 * 出账时由 BillService 过账（与费用单手动调整行同口径），账单废弃回滚。
 * 校验：客户存在、金额非零且行级四舍五入 4 位（D0008）、币种三位字母
 * 代码（归一化大写）、关联单据类型与单号同有同无且单据存在并归属同一
 * 客户。作废仅限未出账、为终态、不物理删除（仿公告口径 P0010）；
 * 已出账须先废弃所属账单回滚后再作废。创建/作废全程留审计日志。
 * 权限挂点在 REST 层（创建补入费用 OMP-10.1.7 / 搜索 OMP-10.1.1 /
 * 作废 OMP-10.1.7 或手动调整费用 OMP-10.1.5），本层只管业务口径。
 */
@Service
public class GenericFeeRecordService {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final GenericFeeRecordRepository repository;
    private final CustomerRepository customerRepository;
    private final InboundOrderRepository inboundOrderRepository;
    private final OutboundOrderRepository outboundOrderRepository;
    private final ReturnOrderRepository returnOrderRepository;
    private final FeeDocumentRepository feeDocumentRepository;
    private final BillRepository billRepository;
    private final AuditService auditService;
    private final SequenceAllocator sequenceAllocator;

    public GenericFeeRecordService(GenericFeeRecordRepository repository,
                                   CustomerRepository customerRepository,
                                   InboundOrderRepository inboundOrderRepository,
                                   OutboundOrderRepository outboundOrderRepository,
                                   ReturnOrderRepository returnOrderRepository,
                                   FeeDocumentRepository feeDocumentRepository,
                                   BillRepository billRepository,
                                   AuditService auditService,
                                   SequenceAllocator sequenceAllocator) {
        this.repository = repository;
        this.customerRepository = customerRepository;
        this.inboundOrderRepository = inboundOrderRepository;
        this.outboundOrderRepository = outboundOrderRepository;
        this.returnOrderRepository = returnOrderRepository;
        this.feeDocumentRepository = feeDocumentRepository;
        this.billRepository = billRepository;
        this.auditService = auditService;
        this.sequenceAllocator = sequenceAllocator;
    }

    public record CreateCommand(Long customerId, BigDecimal amount, String currency, String remark,
                                GenericFeeRecord.RelatedDocType relatedDocType, String relatedDocNo,
                                LocalDate businessDate) {
    }

    @Transactional
    public GenericFeeRecord create(Long tenantId, CreateCommand cmd, String operator) {
        if (cmd.customerId() == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "客户不能为空");
        }
        customerRepository.findByTenantIdAndId(tenantId, cmd.customerId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "客户不存在: " + cmd.customerId()));
        if (cmd.amount() == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "金额不能为空");
        }
        BigDecimal amount = cmd.amount().setScale(4, RoundingMode.HALF_UP);
        if (amount.signum() == 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "通用费用金额不能为零");
        }
        String currency = normalizeCurrency(cmd.currency());
        String relatedDocNo = cmd.relatedDocNo() == null || cmd.relatedDocNo().isBlank()
                ? null : cmd.relatedDocNo().trim();
        if ((cmd.relatedDocType() == null) != (relatedDocNo == null)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "关联单据类型与单号须同时填写或同时为空");
        }
        if (cmd.relatedDocType() != null) {
            validateRelatedDoc(tenantId, cmd.customerId(), cmd.relatedDocType(), relatedDocNo);
        }
        GenericFeeRecord record = new GenericFeeRecord();
        record.setTenantId(tenantId);
        // 深挖五十四轮（§149 单号碰撞销项）：同 RechargeService，改序列分配。
        record.setDocNo("GF" + LocalDateTime.now().format(TS)
                + String.format("%06d", sequenceAllocator.next(tenantId, "GENERIC_FEE")));
        record.setCustomerId(cmd.customerId());
        record.setAmount(amount);
        record.setCurrency(currency);
        record.setRemark(cmd.remark() == null || cmd.remark().isBlank() ? null : cmd.remark().trim());
        record.setRelatedDocType(cmd.relatedDocType());
        record.setRelatedDocNo(relatedDocNo);
        record.setBusinessDate(cmd.businessDate() != null ? cmd.businessDate() : LocalDate.now());
        record.setStatus(GenericFeeRecord.Status.UNBILLED);
        record.setCreatedBy(operator);
        record.setUpdatedBy(operator);
        record = repository.save(record);
        auditService.record(tenantId, "EMPLOYEE", operator, "GENERIC_FEE_RECORD_CREATE",
                "GENERIC_FEE_RECORD", String.valueOf(record.getId()),
                "记通用费用 " + record.getDocNo() + "：客户 " + cmd.customerId() + "，金额 "
                        + amount.toPlainString() + " " + currency
                        + (record.getRemark() == null ? "" : "，备注 " + record.getRemark())
                        + (relatedDocNo == null ? "" : "，关联 " + cmd.relatedDocType() + " " + relatedDocNo));
        return record;
    }

    /** 列表：客户必填、状态可选筛选（null = 全部状态，含已作废——作废不删、须可查）。 */
    @Transactional(readOnly = true)
    public List<GenericFeeRecord> list(Long tenantId, Long customerId, GenericFeeRecord.Status status) {
        if (customerId == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "客户不能为空");
        }
        return status == null
                ? repository.findByTenantIdAndCustomerIdOrderByIdAsc(tenantId, customerId)
                : repository.findByTenantIdAndCustomerIdAndStatusOrderByIdAsc(tenantId, customerId, status);
    }

    /**
     * OMS 客户可见明细（盘点 A21）：本客户未作废记录（未出账 + 已出账），
     * 已作废为运营终态留痕、不出客户面；已出账行带 billId 与账单总额对账。
     */
    @Transactional(readOnly = true)
    public List<GenericFeeRecord> listForOms(Long tenantId, Long customerId) {
        return list(tenantId, customerId, null).stream()
                .filter(r -> r.getStatus() != GenericFeeRecord.Status.VOIDED)
                .toList();
    }

    @Transactional(readOnly = true)
    public GenericFeeRecord get(Long tenantId, Long id) {
        return load(tenantId, id);
    }

    /**
     * 作废：仅未出账可作废，作废即终态、不物理删除；已出账拦截（先废弃账单
     * 回滚）、已作废重复作废拦截。作废不产生余额变动（未出账从未扣款）。
     */
    @Transactional
    public GenericFeeRecord voidRecord(Long tenantId, Long id, String reason, String operator) {
        // 深挖十八轮：作废此前普通加载无行锁，与账单汇集（锁单过账）并发可
        // 「已扣款但已作废」。与汇集侧同锁串行化（§129 口径补齐作废侧）。
        GenericFeeRecord record = repository.findByTenantIdAndIdForUpdate(tenantId, id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "通用费用记录不存在: " + id));
        if (record.getStatus() == GenericFeeRecord.Status.BILLED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "通用费用记录 " + record.getDocNo() + " 已出账，不可直接作废，请先废弃所属账单回滚后再作废");
        }
        if (record.getStatus() == GenericFeeRecord.Status.VOIDED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "通用费用记录 " + record.getDocNo() + " 已作废，作废为终态不可重复作废");
        }
        record.setStatus(GenericFeeRecord.Status.VOIDED);
        record.setVoidedBy(operator);
        record.setVoidedAt(Instant.now());
        record.setVoidReason(reason == null || reason.isBlank() ? null : reason.trim());
        record.setUpdatedBy(operator);
        record = repository.save(record);
        auditService.record(tenantId, "EMPLOYEE", operator, "GENERIC_FEE_RECORD_VOID",
                "GENERIC_FEE_RECORD", String.valueOf(record.getId()),
                "作废通用费用 " + record.getDocNo() + "：金额 " + record.getAmount().toPlainString()
                        + " " + record.getCurrency()
                        + (record.getVoidReason() == null ? "" : "，原因 " + record.getVoidReason()));
        return record;
    }

    private GenericFeeRecord load(Long tenantId, Long id) {
        return repository.findByTenantIdAndId(tenantId, id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "通用费用记录不存在: " + id));
    }

    private String normalizeCurrency(String currency) {
        return CurrencyCodes.normalize(currency);
    }

    /** 关联单据存在性 + 客户归属校验：单据不存在回 404、归属他人回 400，不静默放行。 */
    private void validateRelatedDoc(Long tenantId, Long customerId,
                                    GenericFeeRecord.RelatedDocType type, String docNo) {
        Long ownerCustomerId = switch (type) {
            case INBOUND_ORDER -> inboundOrderRepository.findByTenantIdAndDocNo(tenantId, docNo)
                    .map(o -> o.getCustomerId()).orElse(null);
            case OUTBOUND_ORDER -> outboundOrderRepository.findByTenantIdAndDocNo(tenantId, docNo)
                    .map(o -> o.getCustomerId()).orElse(null);
            case RETURN_ORDER -> returnOrderRepository.findByTenantIdAndDocNo(tenantId, docNo)
                    .map(o -> o.getCustomerId()).orElse(null);
            case FEE_DOCUMENT -> feeDocumentRepository.findByTenantIdAndDocNo(tenantId, docNo)
                    .map(o -> o.getCustomerId()).orElse(null);
            case BILL -> billRepository.findByTenantIdAndDocNo(tenantId, docNo)
                    .map(o -> o.getCustomerId()).orElse(null);
        };
        if (ownerCustomerId == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "关联单据不存在: " + type + " " + docNo);
        }
        if (!ownerCustomerId.equals(customerId)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "关联单据 " + docNo + " 不属于该客户，不可关联记账");
        }
    }
}
