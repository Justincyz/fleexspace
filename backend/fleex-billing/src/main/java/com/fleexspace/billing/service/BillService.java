package com.fleexspace.billing.service;

import com.fleexspace.common.domain.CurrencyCodes;

import com.fleexspace.billing.domain.AsyncTask;
import com.fleexspace.billing.domain.BalanceFlow;
import com.fleexspace.billing.domain.Bill;
import com.fleexspace.billing.domain.GenericFeeRecord;
import com.fleexspace.billing.repo.BillRepository;
import com.fleexspace.billing.repo.GenericFeeRecordRepository;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.FeeDocumentLine;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.service.SequenceAllocator;
import com.fleexspace.platform.service.AuditService;
import com.fleexspace.platform.service.OmsAccountService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 账单全链（规格 §5.7 / 批次 M1，WP-09）：
 * 生成（按选中费用单汇集，同客户同币种、仅已计费未出账单据；费用单在生成时点转已出账，
 * 其手动调整金额同时合并过账——批次 C/I 口径）→ 未对账 → OMP 审核 → 对账中
 * → OMS 确认（不可撤销）→ 已对账 → OMP 核销（可部分，核满转已核销）；
 * 废弃仅限未对账/对账中：费用单回滚为已计费、已过账的调整金额等额反向冲回。
 * OMS 可见性：审核前不可见（listForOms 过滤未对账与已废弃）；核销状态/金额同步 OMS
 * （规格修正口径，TC-WP09-004 ★——领星不同步为缺陷）。
 * 导出走任务中心异步口径：生成任务记录 + xlsx 文件，文件名
 * Bill_&lt;客户代码&gt;_&lt;账期起~止&gt;_&lt;时间戳&gt;.xlsx（批次 M1 实测命名）；失败留任务记录与原因。
 * 通用费用记录（D0003 / 规格 §7.8）同链汇集：归客户 × 币种随账单出账，
 * 生成时点转已出账并过账余额（GENERIC_FEE_CHARGE，与手动调整行同口径），
 * 废弃时回滚未出账并等额冲回（GENERIC_FEE_REVERSAL）；账单可只含通用
 * 费用记录（无源单据的头程费用独立出账）。核销口径与费用单一致。
 */
@Service
public class BillService {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final BillRepository billRepository;
    private final GenericFeeRecordRepository genericFeeRecordRepository;
    private final FeeDocumentRepository feeDocumentRepository;
    private final CustomerRepository customerRepository;
    private final BalanceLedgerService ledgerService;
    private final TaskCenterService taskCenterService;
    private final OmsAccountService omsAccountService;
    private final AuditService auditService;
    private final SequenceAllocator sequenceAllocator;

    public BillService(BillRepository billRepository,
                       GenericFeeRecordRepository genericFeeRecordRepository,
                       FeeDocumentRepository feeDocumentRepository,
                       CustomerRepository customerRepository,
                       BalanceLedgerService ledgerService,
                       TaskCenterService taskCenterService,
                       OmsAccountService omsAccountService,
                       AuditService auditService,
                       SequenceAllocator sequenceAllocator) {
        this.billRepository = billRepository;
        this.genericFeeRecordRepository = genericFeeRecordRepository;
        this.feeDocumentRepository = feeDocumentRepository;
        this.customerRepository = customerRepository;
        this.ledgerService = ledgerService;
        this.taskCenterService = taskCenterService;
        this.omsAccountService = omsAccountService;
        this.auditService = auditService;
        this.sequenceAllocator = sequenceAllocator;
    }

    // ---------------------------------------------------------------- 生成

    /** 账单汇集候选：客户名下已计费、未出账的费用单（含日结仓租单，TC-WP09-014 归集口径）。 */
    @Transactional(readOnly = true)
    public List<FeeDocument> billableDocuments(Long tenantId, Long customerId) {
        return feeDocumentRepository.findByTenantIdAndCustomerIdAndStatusAndBillIdIsNullOrderByIdAsc(
                tenantId, customerId, FeeDocument.Status.BILLED);
    }

    /** 账单汇集候选（通用费用）：客户名下未出账、未挂账单的通用费用记录（D0003）。 */
    @Transactional(readOnly = true)
    public List<GenericFeeRecord> billableGenericFeeRecords(Long tenantId, Long customerId) {
        return genericFeeRecordRepository
                .findByTenantIdAndCustomerIdAndStatusAndBillIdIsNullOrderByIdAsc(
                        tenantId, customerId, GenericFeeRecord.Status.UNBILLED);
    }

    @Transactional
    public Bill generateBill(Long tenantId, Long customerId, List<Long> feeDocIds, String operator) {
        return generateBill(tenantId, customerId, feeDocIds, List.of(), operator);
    }

    /**
     * 生成账单：费用单与通用费用记录可混合汇集（同客户同币种），也可只含
     * 通用费用记录。通用费用在生成时点转已出账并逐条过账余额；账期取全部
     * 汇集行业务日期 min~max；仓维度只看费用单（通用费用无仓，不破单仓判定）。
     */
    @Transactional
    public Bill generateBill(Long tenantId, Long customerId, List<Long> feeDocIds,
                             List<Long> genericFeeRecordIds, String operator) {
        return generateBill(tenantId, customerId, feeDocIds, genericFeeRecordIds, null, operator);
    }

    /**
     * 生成账单（带生成日期，契约 OMP v1.0.29）：generateDate 为运营选定的
     * 账单生成日期（规格 §9.1，允许选今日）；null = 服务端当日；未来日拒绝。
     * 落 bl_bill.generate_date 持久化，账单读面回读。
     */
    @Transactional
    public Bill generateBill(Long tenantId, Long customerId, List<Long> feeDocIds,
                             List<Long> genericFeeRecordIds, LocalDate generateDate, String operator) {
        LocalDate effectiveGenerateDate = generateDate == null ? LocalDate.now() : generateDate;
        if (effectiveGenerateDate.isAfter(LocalDate.now())) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "账单生成日期不能晚于今日");
        }
        List<Long> docIds = feeDocIds == null ? List.of() : feeDocIds;
        List<Long> recordIds = genericFeeRecordIds == null ? List.of() : genericFeeRecordIds;
        // 深挖十八轮：重复 id 此前只 sorted 不去重——同一单据两份都过状态校验，
        // 总额双计、调整/通用费用双过账，废弃只冲回一遍差额永久留余额。明示拒绝。
        if (docIds.size() != new java.util.HashSet<>(docIds).size()
                || recordIds.size() != new java.util.HashSet<>(recordIds).size()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "生成账单的费用单/通用费用记录 id 不得重复");
        }
        if (docIds.isEmpty() && recordIds.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "生成账单须至少选择一张费用单或一条通用费用记录");
        }
        // 深挖六轮：汇集先按 id 升序锁单再查状态，防并发双汇集重复过账（升序防死锁）
        List<FeeDocument> docs = docIds.stream().sorted()
                .map(id -> feeDocumentRepository.findByTenantIdAndIdForUpdate(tenantId, id)
                        .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "费用单不存在: " + id)))
                .toList();
        List<GenericFeeRecord> records = recordIds.stream().sorted()
                .map(id -> genericFeeRecordRepository.findByTenantIdAndIdForUpdate(tenantId, id)
                        .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "通用费用记录不存在: " + id)))
                .toList();
        String currency = null;
        LocalDate periodStart = null;
        LocalDate periodEnd = null;
        Long warehouseId = null;
        boolean singleWarehouse = true;
        BigDecimal total = BigDecimal.ZERO;
        for (FeeDocument doc : docs) {
            if (!doc.getCustomerId().equals(customerId)) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "费用单 " + doc.getDocNo() + " 不属于该客户，不可汇集同一账单");
            }
            if (doc.getStatus() != FeeDocument.Status.BILLED || doc.getBillId() != null) {
                throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                        "费用单 " + doc.getDocNo() + " 非已计费未出账状态（" + doc.getStatus() + "），不可汇集");
            }
            if (doc.getCurrency() == null) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "费用单 " + doc.getDocNo() + " 无计费币种落痕，不可汇集");
            }
            if (currency == null) {
                currency = CurrencyCodes.normalize(doc.getCurrency());
            } else if (!currency.equals(CurrencyCodes.normalize(doc.getCurrency()))) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "汇集费用单币种不一致，不可生成同一账单");
            }
            LocalDate date = doc.getBusinessDate() != null ? doc.getBusinessDate() : LocalDate.now();
            periodStart = periodStart == null || date.isBefore(periodStart) ? date : periodStart;
            periodEnd = periodEnd == null || date.isAfter(periodEnd) ? date : periodEnd;
            if (warehouseId == null) {
                warehouseId = doc.getWarehouseId();
            } else if (!warehouseId.equals(doc.getWarehouseId())) {
                singleWarehouse = false;
            }
            total = total.add(doc.getTotalAmount());
        }
        for (GenericFeeRecord record : records) {
            if (!record.getCustomerId().equals(customerId)) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "通用费用记录 " + record.getDocNo() + " 不属于该客户，不可汇集同一账单");
            }
            if (record.getStatus() != GenericFeeRecord.Status.UNBILLED || record.getBillId() != null) {
                throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                        "通用费用记录 " + record.getDocNo() + " 非未出账状态（" + record.getStatus() + "），不可汇集");
            }
            if (currency == null) {
                currency = CurrencyCodes.normalize(record.getCurrency());
            } else if (!currency.equals(CurrencyCodes.normalize(record.getCurrency()))) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "汇集单据币种不一致，不可生成同一账单");
            }
            LocalDate date = record.getBusinessDate();
            periodStart = periodStart == null || date.isBefore(periodStart) ? date : periodStart;
            periodEnd = periodEnd == null || date.isAfter(periodEnd) ? date : periodEnd;
            total = total.add(record.getAmount());
        }
        Bill bill = new Bill();
        bill.setTenantId(tenantId);
        // 深挖五十四轮（§149 单号碰撞销项）：同 RechargeService，改序列分配。
        bill.setDocNo("BL" + LocalDateTime.now().format(TS)
                + String.format("%06d", sequenceAllocator.next(tenantId, "BILL")));
        bill.setCustomerId(customerId);
        bill.setWarehouseId(singleWarehouse ? warehouseId : null);
        bill.setCurrency(currency);
        bill.setPeriodStart(periodStart);
        bill.setPeriodEnd(periodEnd);
        bill.setGenerateDate(effectiveGenerateDate);
        bill.setTotalAmount(total.setScale(4, RoundingMode.HALF_UP));
        bill.setStatus(Bill.Status.UNRECONCILED);
        bill.setCreatedBy(operator);
        bill.setUpdatedBy(operator);
        bill = billRepository.save(bill);
        for (FeeDocument doc : docs) {
            doc.setStatus(FeeDocument.Status.POSTED);
            doc.setBillId(bill.getId());
            doc.setUpdatedBy(operator);
            feeDocumentRepository.save(doc);
            // 手动调整金额在出账（账单生成）时点才过账（批次 I 口径）：逐单合并其调整行
            BigDecimal adjustmentSum = doc.getLines().stream()
                    .filter(FeeDocumentLine::isAdjustment)
                    .map(FeeDocumentLine::getAmount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (adjustmentSum.signum() != 0) {
                ledgerService.post(tenantId, customerId, doc.getCurrency(), BalanceFlow.Type.ADJUSTMENT_CHARGE,
                        adjustmentSum.negate(), "BILL", bill.getId(), bill.getDocNo(),
                        "费用补收：费用单 " + doc.getDocNo() + " 手动调整金额于出账时过账", operator);
            }
        }
        for (GenericFeeRecord record : records) {
            record.setStatus(GenericFeeRecord.Status.BILLED);
            record.setBillId(bill.getId());
            record.setUpdatedBy(operator);
            genericFeeRecordRepository.save(record);
            ledgerService.post(tenantId, customerId, record.getCurrency(),
                    BalanceFlow.Type.GENERIC_FEE_CHARGE, record.getAmount().negate(),
                    "GENERIC_FEE_RECORD", record.getId(), record.getDocNo(),
                    "通用费用出账过账：" + record.getDocNo()
                            + (record.getRemark() == null ? "" : "（" + record.getRemark() + "）")
                            + "，账单 " + bill.getDocNo(), operator);
        }
        // 深挖十八轮审计完整性：账单五动作中生成此前唯一无审计（汇集+过账无痕）
        auditService.record(tenantId, "EMPLOYEE", operator, "BILL_GENERATED",
                "Bill", String.valueOf(bill.getId()),
                "docNo=" + bill.getDocNo() + " customerId=" + customerId
                        + " total=" + bill.getTotalAmount().toPlainString()
                        + " currency=" + bill.getCurrency()
                        + " feeDocs=" + docs.size() + " genericFees=" + records.size());
        return bill;
    }

    // ---------------------------------------------------------------- 生命周期

    /** OMP 审核：未对账 → 对账中；审核后 OMS 才可见（批次 M1）。 */
    @Transactional
    public Bill auditBill(Long tenantId, Long billId, String operator) {
        Bill bill = loadForUpdate(tenantId, billId);
        if (bill.getStatus() != Bill.Status.UNRECONCILED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "仅未对账账单可审核，当前: " + bill.getStatus());
        }
        bill.setStatus(Bill.Status.RECONCILING);
        bill.setUpdatedBy(operator);
        bill = billRepository.save(bill);
        auditService.record(tenantId, "EMPLOYEE", operator, "BILL_AUDITED",
                "Bill", String.valueOf(billId), "docNo=" + bill.getDocNo());
        return bill;
    }

    /** OMS 确认：对账中 → 已对账；确认不可撤销（无反向流转，批次 M1）。 */
    @Transactional
    public Bill confirmBill(Long tenantId, Long billId, String operator) {
        Bill bill = loadForUpdate(tenantId, billId);
        if (bill.getStatus() != Bill.Status.RECONCILING) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "仅对账中账单可由 OMS 确认（须先经 OMP 审核），当前: " + bill.getStatus());
        }
        // 深挖十八轮：零/负总额账单无应收可核，确认即关闭（此前确认后任何正核销
        // 都超总额、又不可废弃，永停 RECONCILED 无出清路径）
        bill.setStatus(bill.getTotalAmount().signum() <= 0
                ? Bill.Status.WRITTEN_OFF : Bill.Status.RECONCILED);
        bill.setUpdatedBy(operator);
        bill = billRepository.save(bill);
        auditService.record(tenantId, "CUSTOMER", operator, "BILL_CONFIRMED",
                "Bill", String.valueOf(billId), "docNo=" + bill.getDocNo());
        return bill;
    }

    /**
     * OMS 确认（深挖三轮 id 型端点归属）：账号定归属客户，他客户账单按不存在
     * 处理（404，不泄露存在性）；确认语义沿 {@link #confirmBill}。
     */
    @Transactional
    public Bill confirmBillForCustomer(Long tenantId, String account, Long billId) {
        var acc = omsAccountService.getAccount(tenantId, account);
        billRepository.findByTenantIdAndId(tenantId, billId)
                .filter(b -> b.getCustomerId().equals(acc.getCustomerId()))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "账单不存在: " + billId));
        return confirmBill(tenantId, billId, account);
    }

    /** OMP 核销：仅已对账（含部分核销后）可核；金额须为正且累计不超账单总额；核满转已核销。 */
    @Transactional
    public Bill writeOff(Long tenantId, Long billId, BigDecimal amount, String operator) {
        Bill bill = loadForUpdate(tenantId, billId);
        if (bill.getStatus() != Bill.Status.RECONCILED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "仅已对账账单可核销，当前: " + bill.getStatus());
        }
        if (amount == null || amount.signum() <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "核销金额必须为正");
        }
        // 深挖十八轮：先行级舍入再校验——此前未舍入比总额、落库才 setScale，
        // 9.99999 落 10.0000 转全额核销而审计记 9.99999；0.00001 落 0 无进展报成功
        amount = amount.setScale(4, RoundingMode.HALF_UP);
        if (amount.signum() == 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "核销金额舍入后为零（行级 4 位）");
        }
        BigDecimal after = bill.getWrittenOffAmount().add(amount);
        if (after.compareTo(bill.getTotalAmount()) > 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "核销累计 " + after.toPlainString() + " 超过账单总额 " + bill.getTotalAmount().toPlainString());
        }
        bill.setWrittenOffAmount(after.setScale(4, RoundingMode.HALF_UP));
        if (bill.writeOffState() == Bill.WriteOffState.FULL) {
            bill.setStatus(Bill.Status.WRITTEN_OFF);
        }
        bill.setUpdatedBy(operator);
        bill = billRepository.save(bill);
        auditService.record(tenantId, "EMPLOYEE", operator, "BILL_WRITTEN_OFF",
                "Bill", String.valueOf(billId),
                "docNo=" + bill.getDocNo() + " amount=" + amount.toPlainString()
                        + " writtenOff=" + bill.getWrittenOffAmount().toPlainString());
        return bill;
    }

    /** 废弃：仅未对账/对账中（OMS 确认后不可撤销、不可废弃）；费用单回滚已计费，调整过账等额冲回。 */
    @Transactional
    public Bill discardBill(Long tenantId, Long billId, String operator) {
        Bill bill = loadForUpdate(tenantId, billId);
        if (bill.getStatus() != Bill.Status.UNRECONCILED && bill.getStatus() != Bill.Status.RECONCILING) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "仅未对账/对账中账单可废弃（OMS 确认后不可撤销），当前: " + bill.getStatus());
        }
        for (FeeDocument doc : feeDocumentRepository.findByTenantIdAndBillIdOrderByIdAsc(tenantId, billId)) {
            BigDecimal adjustmentSum = doc.getLines().stream()
                    .filter(FeeDocumentLine::isAdjustment)
                    .map(FeeDocumentLine::getAmount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (adjustmentSum.signum() != 0) {
                ledgerService.post(tenantId, bill.getCustomerId(), doc.getCurrency(),
                        BalanceFlow.Type.ADJUSTMENT_REVERSAL, adjustmentSum, "BILL", bill.getId(),
                        bill.getDocNo(), "账单废弃回滚：费用单 " + doc.getDocNo() + " 调整过账冲回", operator);
            }
            doc.setStatus(FeeDocument.Status.BILLED);
            doc.setBillId(null);
            doc.setUpdatedBy(operator);
            feeDocumentRepository.save(doc);
        }
        for (GenericFeeRecord record : genericFeeRecordRepository
                .findByTenantIdAndBillIdOrderByIdAsc(tenantId, billId)) {
            ledgerService.post(tenantId, bill.getCustomerId(), record.getCurrency(),
                    BalanceFlow.Type.GENERIC_FEE_REVERSAL, record.getAmount(),
                    "GENERIC_FEE_RECORD", record.getId(), record.getDocNo(),
                    "账单废弃回滚：通用费用 " + record.getDocNo() + " 出账过账冲回", operator);
            record.setStatus(GenericFeeRecord.Status.UNBILLED);
            record.setBillId(null);
            record.setUpdatedBy(operator);
            genericFeeRecordRepository.save(record);
        }
        bill.setStatus(Bill.Status.DISCARDED);
        bill.setUpdatedBy(operator);
        bill = billRepository.save(bill);
        auditService.record(tenantId, "EMPLOYEE", operator, "BILL_DISCARDED",
                "Bill", String.valueOf(billId), "docNo=" + bill.getDocNo());
        return bill;
    }

    // ---------------------------------------------------------------- 视图与导出

    @Transactional(readOnly = true)
    public Bill getBill(Long tenantId, Long billId) {
        return load(tenantId, billId);
    }

    @Transactional(readOnly = true)
    public List<FeeDocument> billDocuments(Long tenantId, Long billId) {
        load(tenantId, billId); // 矩阵一批：账单不存在明示 404，不静默回空列表冒充无费用
        return feeDocumentRepository.findByTenantIdAndBillIdOrderByIdAsc(tenantId, billId);
    }

    /** 账单内含通用费用记录（D0003；与 billDocuments 同源回查）。 */
    @Transactional(readOnly = true)
    public List<GenericFeeRecord> billGenericFeeRecords(Long tenantId, Long billId) {
        load(tenantId, billId); // 同 billDocuments：不存在账单明示拒绝
        return genericFeeRecordRepository.findByTenantIdAndBillIdOrderByIdAsc(tenantId, billId);
    }

    /** OMP 账单列表（全部状态，含未对账与已废弃）。 */
    @Transactional(readOnly = true)
    public List<Bill> listForOmp(Long tenantId, Long customerId) {
        return billRepository.findByTenantIdAndCustomerIdOrderByIdAsc(tenantId, customerId);
    }

    /**
     * OMS 账单列表：OMP 审核前不可见（排除未对账），已废弃不可见；
     * 核销状态与已核销金额随账单本体同步（TC-WP09-004 ★ 修正口径）。
     */
    @Transactional(readOnly = true)
    public List<Bill> listForOms(Long tenantId, Long customerId) {
        return billRepository.findByTenantIdAndCustomerIdOrderByIdAsc(tenantId, customerId).stream()
                .filter(b -> b.getStatus() != Bill.Status.UNRECONCILED
                        && b.getStatus() != Bill.Status.DISCARDED)
                .toList();
    }

    /**
     * 账单导出（任务中心异步口径，TC-WP09-006）：成功/失败都落任务记录；
     * 文件名 Bill_&lt;客户代码&gt;_&lt;账期起~止&gt;_&lt;时间戳&gt;.xlsx；文件字节随任务保存供下载。
     */
    @Transactional
    public AsyncTask exportBill(Long tenantId, Long billId, String operator) {
        try {
            Bill bill = load(tenantId, billId);
            Customer customer = customerRepository.findByTenantIdAndId(tenantId, bill.getCustomerId())
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "客户不存在: " + bill.getCustomerId()));
            List<FeeDocument> docs = billDocuments(tenantId, billId);
            // 深挖四十二轮（§149 登记）：通用费用计入总额，导出须含其明细行
            List<GenericFeeRecord> records = billGenericFeeRecords(tenantId, billId);
            byte[] content = BillXlsxWriter.write(bill, customer, docs, records);
            String fileName = "Bill_" + customer.getCode() + "_" + bill.getPeriodStart() + "~"
                    + bill.getPeriodEnd() + "_" + LocalDateTime.now().format(TS) + ".xlsx";
            return taskCenterService.record(tenantId, AsyncTask.Type.BILL_EXPORT, AsyncTask.Status.SUCCESS,
                    "账单导出 " + bill.getDocNo(), docs.size() + records.size(),
                    docs.size() + records.size(), 0, null,
                    fileName, content, operator);
        } catch (RuntimeException e) {
            return taskCenterService.record(tenantId, AsyncTask.Type.BILL_EXPORT, AsyncTask.Status.FAILED,
                    "账单导出 billId=" + billId, 0, 0, 1,
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(),
                    null, null, operator);
        }
    }

    /** 资金动作行锁加载（深挖六轮）：审核/确认/核销/废弃先锁账单再查状态。 */
    private Bill loadForUpdate(Long tenantId, Long billId) {
        return billRepository.findByTenantIdAndIdForUpdate(tenantId, billId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "账单不存在: " + billId));
    }

    private Bill load(Long tenantId, Long billId) {
        return billRepository.findByTenantIdAndId(tenantId, billId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "账单不存在: " + billId));
    }
}
