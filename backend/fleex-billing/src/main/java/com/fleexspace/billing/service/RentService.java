package com.fleexspace.billing.service;

import com.fleexspace.billing.domain.PlanRentTable;
import com.fleexspace.billing.domain.PlanRentTier;
import com.fleexspace.billing.domain.PlanRentTierRate;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.repo.PlanRentTableRepository;
import com.fleexspace.billing.repo.PlanRentTierRateRepository;
import com.fleexspace.billing.repo.PlanRentTierRepository;
import com.fleexspace.billing.repo.PricingPlanRepository;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.BoxInventory;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.FeeDocumentLine;
import com.fleexspace.inbound.repo.BoxInventoryRepository;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.platform.service.AuditService;
import com.fleexspace.platform.service.WarningEventService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import com.fleexspace.inbound.service.InboundDocNoGenerator;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.repo.ProductRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 仓租（规格 §7.3）：仓租表 = 库龄分档 × 12 个日历月费率矩阵，按库存类型分表挂在方案上。
 * 复刻修正两条：① 保存时缺月费率必须报警（TC-WP07-018——领星对无费率月份静默 0 元出单）；
 * ② 出单时缺月批次金额 0 并在 calc_trace 标注「无费率」原因，禁止静默 0。
 * 日结口径：按实际操作批次计（规格 §7.6 全局值）——逐库存批次行计价：库龄 = 仓租日 − 批次日（上架日）+ 1，
 * 计费体积 = 在库件数 × 产品单件体积（实测优先），当日费率 = 命中档 × 仓租日所在月费率；
 * 免费期以「低库龄档费率 = 0」表达（如代发 1–45 天档费率 0），0 元单照常生成（TC-WP07-020）。
 * 费用单明细行带齐四要素：仓租日期 / 库存类型 / 计算单位（CBM·天）/ 计费体积（TC-WP07-021）。
 */
@Service
public class RentService {

    private final PlanRentTableRepository rentTableRepository;
    private final PlanRentTierRepository rentTierRepository;
    private final PlanRentTierRateRepository rentTierRateRepository;
    private final PricingPlanRepository planRepository;
    private final InventoryRepository inventoryRepository;
    private final BoxInventoryRepository boxInventoryRepository;
    private final ProductRepository productRepository;
    private final FeeDocumentRepository feeDocumentRepository;
    private final InboundDocNoGenerator docNoGenerator;
    private final BalanceLedgerService ledgerService;
    private final AuditService auditService;
    private final WarningEventService warningEventService;
    private final TransactionTemplate unitTx;

    public RentService(PlanRentTableRepository rentTableRepository,
                       PlanRentTierRepository rentTierRepository,
                       PlanRentTierRateRepository rentTierRateRepository,
                       PricingPlanRepository planRepository,
                       InventoryRepository inventoryRepository,
                       BoxInventoryRepository boxInventoryRepository,
                       ProductRepository productRepository,
                       FeeDocumentRepository feeDocumentRepository,
                       InboundDocNoGenerator docNoGenerator,
                       BalanceLedgerService ledgerService,
                       AuditService auditService,
                       WarningEventService warningEventService,
                       PlatformTransactionManager transactionManager) {
        this.rentTableRepository = rentTableRepository;
        this.rentTierRepository = rentTierRepository;
        this.rentTierRateRepository = rentTierRateRepository;
        this.planRepository = planRepository;
        this.inventoryRepository = inventoryRepository;
        this.boxInventoryRepository = boxInventoryRepository;
        this.productRepository = productRepository;
        this.feeDocumentRepository = feeDocumentRepository;
        this.docNoGenerator = docNoGenerator;
        this.ledgerService = ledgerService;
        this.auditService = auditService;
        this.warningEventService = warningEventService;
        // 深挖二十一轮：日结逐（方案×仓租表）独立事务（沿 PlatformAutoConfirmService 先例）
        this.unitTx = new TransactionTemplate(transactionManager);
        this.unitTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** 仓租表的一档定义（保存入参）：库龄区间 + 12 个月费率（month → rate/CBM/天，可缺月）。 */
    public record TierInput(int fromAgeDays, Integer toAgeDays, Map<Integer, BigDecimal> monthlyRates) {
    }

    /** 保存结果：仓租表 + 缺月报警清单（缺月不拦截保存，但必须明示——TC-WP07-018）。 */
    public record RentTableSaveResult(PlanRentTable table, List<String> missingMonthWarnings) {
    }

    /** 仓租表一档的回读视图：库龄区间 + 月费率矩阵（month → rate，仅含已配置月份，缺月即不在 map 中）。 */
    public record RentTierView(int fromAgeDays, Integer toAgeDays, Map<Integer, BigDecimal> monthlyRates) {
    }

    /** 仓租表回读视图（REST 查询面，计费侧端点补齐包）：表头 + 全部档（按起始库龄升序）。 */
    public record RentTableView(PlanRentTable table, List<RentTierView> tiers) {
    }

    /**
     * 仓租表回读（REST 查询面）：方案不存在回 404（与 saveRentTable 同口径）；
     * 方案存在但该库存类型未配表回 404 明示「未配置」，不返回空壳视图冒充已配置。
     */
    @Transactional(readOnly = true)
    public RentTableView getRentTable(Long tenantId, Long planId, PlanRentTable.InventoryType inventoryType) {
        planRepository.findByTenantIdAndId(tenantId, planId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "报价方案不存在: " + planId));
        PlanRentTable table = rentTableRepository
                .findByTenantIdAndPlanIdAndInventoryType(tenantId, planId, inventoryType)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "方案仓租表未配置: planId=" + planId + ", inventoryType=" + inventoryType));
        List<RentTierView> tiers = rentTierRepository.findByTenantIdAndRentTableId(tenantId, table.getId()).stream()
                .sorted(java.util.Comparator.comparingInt(PlanRentTier::getAgeFromDay))
                .map(tier -> {
                    Map<Integer, BigDecimal> rates = new TreeMap<>();
                    for (PlanRentTierRate rate : rentTierRateRepository.findByTenantIdAndTierId(tenantId, tier.getId())) {
                        rates.put(rate.getMonth(), rate.getRate());
                    }
                    return new RentTierView(tier.getAgeFromDay(), tier.getAgeToDay(), rates);
                })
                .toList();
        return new RentTableView(table, tiers);
    }

    @Transactional
    public RentTableSaveResult saveRentTable(Long tenantId, Long planId, PlanRentTable.InventoryType inventoryType,
                                             BigDecimal minBillableVolumeCbm, List<TierInput> tiers, String operator) {
        // 深挖二十九轮：锁方案行串行化仓租表保存——首建 check-then-act 无锁双建两表、
        // 整表替换无锁档集并集；方案行是首建前唯一存在的父行。
        PricingPlan plan = planRepository.findByTenantIdAndIdLocked(tenantId, planId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "报价方案不存在: " + planId));
        if (tiers == null || tiers.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "仓租表至少需要一档库龄费率");
        }
        // 请求内档起始日重复前置拦截（第十九支 DB 兜底 uq_bl_plan_rent_tier_table_from 的
        // 服务层配合）：同起始日两档费率命中不确定，保存前明示 400，不许落库撞约束回 500。
        Set<Integer> seenFromDays = new HashSet<>();
        for (TierInput input : tiers) {
            if (!seenFromDays.add(input.fromAgeDays())) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "仓租表库龄档起始天数重复: " + input.fromAgeDays() + " 天（同表内各档起始天数须唯一）");
            }
        }
        // 深挖十二轮数值边界：此前仅查起始日重复——档区间重叠（命中档取排序首个，
        // 金额随档序漂移）、空档/负费率/负最小体积/月份键越界静默忽略均可落库成错账。
        if (inventoryType == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "仓租表库存类型不能为空");
        }
        if (minBillableVolumeCbm != null && minBillableVolumeCbm.signum() < 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "仓租表最小计费体积不得为负");
        }
        List<TierInput> sortedTiers = tiers.stream()
                .sorted(java.util.Comparator.comparingInt(TierInput::fromAgeDays)).toList();
        for (int i = 0; i < sortedTiers.size(); i++) {
            TierInput input = sortedTiers.get(i);
            if (input.fromAgeDays() < 1) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "仓租表库龄档起始天数须 ≥ 1: " + input.fromAgeDays());
            }
            if (input.toAgeDays() != null && input.toAgeDays() < input.fromAgeDays()) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "仓租表库龄档区间倒置: " + input.fromAgeDays() + "~" + input.toAgeDays()
                                + " 天（空档永不命中，须修正）");
            }
            if (i > 0) {
                Integer prevTo = sortedTiers.get(i - 1).toAgeDays();
                if (prevTo == null || input.fromAgeDays() <= prevTo) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED,
                            "仓租表库龄档区间重叠: 第 " + input.fromAgeDays()
                                    + " 天起与前一档重叠（命中档不确定，须修正）");
                }
            }
            if (input.monthlyRates() != null) {
                for (Map.Entry<Integer, BigDecimal> e : input.monthlyRates().entrySet()) {
                    if (e.getKey() == null || e.getKey() < 1 || e.getKey() > 12) {
                        throw new BizException(ErrorCode.VALIDATION_FAILED,
                                "仓租表月费率月份须在 1–12: " + e.getKey());
                    }
                    if (e.getValue() != null && e.getValue().signum() < 0) {
                        throw new BizException(ErrorCode.VALIDATION_FAILED,
                                "仓租表月费率不得为负: " + e.getKey() + " 月 " + e.getValue());
                    }
                }
            }
        }
        PlanRentTable table = rentTableRepository
                .findByTenantIdAndPlanIdAndInventoryType(tenantId, planId, inventoryType)
                .orElseGet(PlanRentTable::new);
        table.setTenantId(tenantId);
        table.setPlanId(planId);
        table.setInventoryType(inventoryType);
        table.setMinBillableVolumeCbm(minBillableVolumeCbm);
        table.setCreatedBy(operator);
        table.setUpdatedBy(operator);
        table = rentTableRepository.save(table);
        // 全量替换档与费率
        for (PlanRentTier old : rentTierRepository.findByTenantIdAndRentTableId(tenantId, table.getId())) {
            rentTierRateRepository.deleteAll(rentTierRateRepository.findByTenantIdAndTierId(tenantId, old.getId()));
            rentTierRepository.delete(old);
        }
        // D-45-01：实体删除默认排在新实体插入之后冲刷，同档起始日二次保存会
        // 先撞 uq_bl_plan_rent_tier_table_from。插入新档前显式 flush 旧档删除。
        rentTierRepository.flush();
        List<String> warnings = new ArrayList<>();
        for (TierInput input : tiers) {
            PlanRentTier tier = new PlanRentTier();
            tier.setTenantId(tenantId);
            tier.setRentTableId(table.getId());
            tier.setAgeFromDay(input.fromAgeDays());
            tier.setAgeToDay(input.toAgeDays());
            tier.setCreatedBy(operator);
            tier.setUpdatedBy(operator);
            tier = rentTierRepository.save(tier);
            for (int month = 1; month <= 12; month++) {
                BigDecimal rate = input.monthlyRates() == null ? null : input.monthlyRates().get(month);
                if (rate == null) {
                    warnings.add("库龄档 " + input.fromAgeDays() + "~"
                            + (input.toAgeDays() == null ? "∞" : input.toAgeDays())
                            + " 天缺 " + month + " 月费率：该月仓租将按 0 计并在费用单标注原因（禁止静默 0，请补齐费率）");
                    continue;
                }
                PlanRentTierRate tierRate = new PlanRentTierRate();
                tierRate.setTenantId(tenantId);
                tierRate.setTierId(tier.getId());
                tierRate.setMonth(month);
                tierRate.setRate(rate);
                tierRate.setCreatedBy(operator);
                tierRate.setUpdatedBy(operator);
                rentTierRateRepository.save(tierRate);
            }
        }
        // 深挖十八轮审计完整性：仓租表定价全量替换此前零审计，改价无从追责
        auditService.record(tenantId, "EMPLOYEE", operator, "RENT_TABLE_SAVED",
                "PricingPlan", String.valueOf(planId),
                "inventoryType=" + inventoryType + " tiers=" + tiers.size()
                        + " minBillableVolumeCbm=" + minBillableVolumeCbm);
        return new RentTableSaveResult(table, warnings);
    }

    /**
     * 生成某仓租日的仓租费用单（T+1 定时任务入口）：遍历生效应收方案的仓租表，
     * 客户在该仓有在库批次才出单；同（客户， 仓， 日， 表）重复调用不重复出单。返回新生成的单据数。
     *
     * <p>深挖二十一轮分段事务：此前整租户单事务，任一户坏数据（客户不存在/
     * 币种非法/明细超列长）整日全部回滚且次日不自动补结。现逐（方案×仓租表）
     * 独立事务：单元内 sourceRef 复查→出单→过账原子完成；单元失败只回滚
     * 本单元，失败落预警队列（RENT_DAILY_FAILED，未处理同键去重防重跑刷屏），
     * 其余户照常出单——返回值变为部分成功计数，失败可见性靠预警队列，
     * 人工重跑靠 sourceRef 幂等只补失败户。并发同源唯一索引冲突且对方已
     * 落单时视为已结跳过，不报预警。
     */
    public int generateDailyRent(Long tenantId, LocalDate rentDate, String operator) {
        // 深挖十八轮：未来日此前按当前库存立即出单过账并占 sourceRef，
        // 到真那天日结跳过不再纠正——未来日明示拒绝（补结过去日维持原口径）
        if (rentDate == null || rentDate.isAfter(LocalDate.now())) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "仓租日结日期不得为未来日: " + rentDate);
        }
        List<PricingPlan> plans = planRepository
                .findByTenantIdAndStatus(tenantId, PricingPlan.Status.APPROVED).stream()
                .filter(plan -> plan.getType() == PricingPlan.Type.RECEIVABLE && plan.covers(rentDate))
                // 按客户排序：与手动触发并发时客户行锁取序一致，降低死锁概率
                .sorted(java.util.Comparator.comparing(PricingPlan::getCustomerId)
                        .thenComparing(PricingPlan::getId))
                .toList();
        int created = 0;
        for (PricingPlan plan : plans) {
            for (PlanRentTable table : rentTableRepository.findByTenantIdAndPlanId(tenantId, plan.getId())) {
                String sourceRef = plan.getWarehouseId() + "@" + rentDate + "#" + table.getInventoryType();
                try {
                    Boolean made = unitTx.execute(status -> {
                        if (feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceIdAndSourceRef(
                                tenantId, FeeDocument.SourceType.RENT, plan.getCustomerId(), sourceRef)
                                .isPresent()) {
                            return false;
                        }
                        FeeDocument doc = buildRentDocument(tenantId, plan, table, rentDate, sourceRef, operator);
                        if (doc == null) {
                            return false;
                        }
                        doc = feeDocumentRepository.saveAndFlush(doc);
                        // WP-09：仓租单生成即已计费并过账余额（与其它费用单同一过账时点口径），
                        // 后续进入账单汇集（findBillable 候选含 RENT，TC-WP09-014）。
                        ledgerService.postFeeCharge(tenantId, doc, operator);
                        return true;
                    });
                    if (Boolean.TRUE.equals(made)) {
                        created++;
                    }
                } catch (RuntimeException e) {
                    if (e instanceof DataIntegrityViolationException
                            && feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceIdAndSourceRef(
                                    tenantId, FeeDocument.SourceType.RENT, plan.getCustomerId(), sourceRef)
                                    .isPresent()) {
                        continue; // 并发同源对方已落单：已结跳过
                    }
                    try {
                        recordRentFailure(tenantId, plan, rentDate, sourceRef, e);
                    } catch (RuntimeException landingFailure) {
                        // 深挖四十三轮（§149 登记仓租失败落点抛错中断整轮）：
                        // 预警落点本身失败不得连坐其余户日结；本户未出单，
                        // 次日/重跑 sourceRef 幂等补结，落点失败随调度日志可见
                        org.slf4j.LoggerFactory.getLogger(RentService.class)
                                .error("仓租日结失败落点写入失败 tenantId={} sourceRef={}",
                                        tenantId, sourceRef, landingFailure);
                    }
                }
            }
        }
        return created;
    }

    /** 日结单元失败落点：预警队列（异常必有落点），未处理同（客户×sourceRef）去重。 */
    private void recordRentFailure(Long tenantId, PricingPlan plan, LocalDate rentDate,
                                   String sourceRef, RuntimeException cause) {
        String key = "sourceRef=" + sourceRef;
        boolean already = warningEventService.listByCustomer(tenantId, plan.getCustomerId()).stream()
                .anyMatch(w -> "RENT_DAILY_FAILED".equals(w.getWarningType()) && !w.isHandled()
                        && w.getMessage() != null && w.getMessage().contains(key));
        if (already) {
            return;
        }
        String reason = String.valueOf(cause.getMessage());
        if (reason.length() > 300) {
            reason = reason.substring(0, 300);
        }
        warningEventService.record(tenantId, "RENT_DAILY_FAILED", plan.getCustomerId(),
                "仓租日结失败 rentDate=" + rentDate + " " + key + " planId=" + plan.getId()
                        + " 原因: " + cause.getClass().getSimpleName() + ": " + reason
                        + "（修复后重跑日结即可补结，sourceRef 幂等不重复扣款）");
    }

    /** 仓租计费批次（深挖十二轮三类库存统一形态）：产品/退货走库存台账行，箱走箱库存行。 */
    private record RentBatch(Long productId, LocalDate batchNo, long qtyPieces) {
    }

    /**
     * 深挖十二轮实锤修复（规格 §7.3 三种库存类型分别定价）：此前 buildRentDocument
     * 不分表类型一律取全部产品库存行——方案同时配 PRODUCT/BOX/RETURN 三张表时，
     * 同一批正品+次品库存被三张表各收一遍（三重收费），箱库存反而从未计费。
     * 分账口径与既有读面同源：PRODUCT=正品台账行、RETURN=次品台账行
     * （InventoryQueryService.returnStock 同定义）、BOX=箱库存 IN_STOCK 行
     * （件数=箱数×每箱件数，批次日=上架日，体积按产品单件体积——箱行无箱型尺寸）。
     */
    private List<RentBatch> rentBatches(Long tenantId, PricingPlan plan, PlanRentTable table,
                                        LocalDate rentDate) {
        List<RentBatch> batches = new ArrayList<>();
        if (table.getInventoryType() == PlanRentTable.InventoryType.BOX) {
            for (BoxInventory box : boxInventoryRepository.findByTenantIdAndCustomerIdAndWarehouseId(
                    tenantId, plan.getCustomerId(), plan.getWarehouseId())) {
                long pieces = (long) box.getQtyBoxes() * box.getQtyPerBox();
                if (box.getStatus() != BoxInventory.Status.IN_STOCK || pieces <= 0
                        || box.getBatchNo() == null || box.getBatchNo().isAfter(rentDate)) {
                    continue;
                }
                batches.add(new RentBatch(box.getProductId(), box.getBatchNo(), pieces));
            }
            return batches;
        }
        Inventory.Quality quality = table.getInventoryType() == PlanRentTable.InventoryType.RETURN
                ? Inventory.Quality.DEFECTIVE : Inventory.Quality.POSITIVE;
        for (Inventory row : inventoryRepository.findByTenantIdAndCustomerId(tenantId, plan.getCustomerId())) {
            if (!row.getWarehouseId().equals(plan.getWarehouseId()) || row.getQuality() != quality
                    || row.getQtyTotal() <= 0
                    || row.getBatchNo() == null || row.getBatchNo().isAfter(rentDate)) {
                continue;
            }
            batches.add(new RentBatch(row.getProductId(), row.getBatchNo(), row.getQtyTotal()));
        }
        return batches;
    }

    private FeeDocument buildRentDocument(Long tenantId, PricingPlan plan, PlanRentTable table,
                                          LocalDate rentDate, String sourceRef, String operator) {
        List<RentBatch> rows = rentBatches(tenantId, plan, table, rentDate);
        List<PlanRentTier> tiers = rentTierRepository
                .findByTenantIdAndRentTableId(tenantId, table.getId()).stream()
                .sorted(java.util.Comparator.comparingInt(PlanRentTier::getAgeFromDay))
                .toList();
        int month = rentDate.getMonthValue();
        BigDecimal totalAmount = BigDecimal.ZERO;
        BigDecimal totalVolumeCbm = BigDecimal.ZERO;
        BigDecimal billableVolumeCbm = BigDecimal.ZERO;
        List<String> traces = new ArrayList<>();
        boolean anyBatch = false;
        Map<Long, Product> productCache = new TreeMap<>();
        for (RentBatch row : rows) {
            Product product = productCache.computeIfAbsent(row.productId(),
                    id -> productRepository.findByTenantIdAndId(tenantId, id).orElse(null));
            if (product == null) {
                continue;
            }
            anyBatch = true;
            long age = ChronoUnit.DAYS.between(row.batchNo(), rentDate) + 1;
            BigDecimal volumeCbm = BillingFactsFactory.unitVolumeCm3(product)
                    .multiply(BigDecimal.valueOf(row.qtyPieces()))
                    .movePointLeft(6); // cm³ → m³
            totalVolumeCbm = totalVolumeCbm.add(volumeCbm);
            PlanRentTier tier = tiers.stream().filter(t -> t.containsAge((int) age)).findFirst().orElse(null);
            if (tier == null) {
                traces.add("批次 " + row.batchNo() + " 库龄 " + age + " 天未命中任何库龄档，金额 0");
                continue;
            }
            BigDecimal rate = rentTierRateRepository.findByTenantIdAndTierIdAndMonth(tenantId, tier.getId(), month)
                    .map(PlanRentTierRate::getRate).orElse(null);
            if (rate == null) {
                traces.add("批次 " + row.batchNo() + " 库龄 " + age + " 天命中档 " + tier.getAgeFromDay() + "~"
                        + (tier.getAgeToDay() == null ? "∞" : tier.getAgeToDay()) + "，但 " + month
                        + " 月无费率 → 金额 0（原因：缺月费率，禁止静默 0）");
                continue;
            }
            // 深挖十二轮：最小计费体积按当日合计抬升（实体口径「当日计费体积低于
            // 此值时按此值计」），不在此逐批次抬升——逐批抬升会把 N 个小批次
            // 各按最小体积收费（实测 2 批次各 0.01、最小 0.1 → 收 0.2 而非 0.1）。
            billableVolumeCbm = billableVolumeCbm.add(volumeCbm);
            BigDecimal amount = volumeCbm.multiply(rate).setScale(4, RoundingMode.HALF_UP);
            totalAmount = totalAmount.add(amount);
            traces.add("批次 " + row.batchNo() + " 库龄 " + age + " 天，体积 "
                    + volumeCbm.setScale(4, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
                    + " CBM × 费率 " + rate.stripTrailingZeros().toPlainString() + "（" + month + " 月档 "
                    + tier.getAgeFromDay() + "~" + (tier.getAgeToDay() == null ? "∞" : tier.getAgeToDay())
                    + "）= " + amount.stripTrailingZeros().toPlainString());
        }
        if (!anyBatch) {
            return null;
        }
        // 最小计费体积当日合计抬升：命中费率批次体积合计低于最小值时，金额按
        // 体积比等比抬升（保留各库龄档费率配比），留痕明示，不静默改账。
        if (table.getMinBillableVolumeCbm() != null
                && billableVolumeCbm.signum() > 0
                && billableVolumeCbm.compareTo(table.getMinBillableVolumeCbm()) < 0) {
            BigDecimal uplifted = totalAmount.multiply(table.getMinBillableVolumeCbm())
                    .divide(billableVolumeCbm, 4, RoundingMode.HALF_UP);
            traces.add("当日计费体积合计 "
                    + billableVolumeCbm.setScale(4, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
                    + " CBM 低于最小计费体积 "
                    + table.getMinBillableVolumeCbm().stripTrailingZeros().toPlainString()
                    + " CBM，按最小计费体积等比抬升："
                    + totalAmount.stripTrailingZeros().toPlainString() + " → "
                    + uplifted.stripTrailingZeros().toPlainString());
            totalAmount = uplifted;
        }
        FeeDocument doc = new FeeDocument();
        doc.setTenantId(tenantId);
        doc.setDocNo(docNoGenerator.feeDocNo(tenantId));
        doc.setSourceType(FeeDocument.SourceType.RENT);
        doc.setSourceId(plan.getCustomerId());
        doc.setSourceRef(sourceRef);
        doc.setCustomerId(plan.getCustomerId());
        doc.setWarehouseId(plan.getWarehouseId());
        doc.setBusinessDate(rentDate);
        doc.setPlanId(plan.getId());
        doc.setTotalAmount(totalAmount.setScale(4, RoundingMode.HALF_UP));
        // WP-09 状态口径（TC-WP09-014）：仓租单出单即「已计费、未出账」——status=BILLED、
        // 币种与结算金额落痕，供过账与账单汇集；0 元单同样出单（批次 F 口径）。
        doc.setStatus(FeeDocument.Status.BILLED);
        doc.setCurrency(plan.getCurrency());
        doc.setSettlementAmount(doc.getTotalAmount());
        // 明细四要素（TC-WP07-021）：仓租日期 / 库存类型 / 计算单位 / 计费体积——随明细行 calc_trace 落痕，
        // 不得出现表头体积与实计体积不一致（领星缺陷：详情总体积显示 0.0000 而实计 2.0096 CBM）。
        traces.add(0, "仓租日期 " + rentDate + "；库存类型 " + table.getInventoryType()
                + "；计算单位 CBM·天；计费体积合计 "
                + totalVolumeCbm.setScale(4, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + " CBM");
        doc.setCreatedBy(operator);
        doc.setUpdatedBy(operator);
        FeeDocumentLine line = new FeeDocumentLine();
        line.setTenantId(tenantId);
        line.setSide(FeeDocumentLine.Side.RECEIVABLE);
        line.setFeeItemName("仓租");
        line.setQty(1);
        line.setUnitPrice(doc.getTotalAmount());
        line.setAmount(doc.getTotalAmount());
        // 深挖二十一轮：calc_trace 列长 2048，批次多时逐批 trace 必溢出成
        // 确定性毒丸——封顶截断保留四要素头行并明示截断批次总数
        String calcTrace = String.join("；", traces);
        if (calcTrace.length() > 2048) {
            String suffix = "；…（批次明细过长已截断，共 " + (traces.size() - 1) + " 条批次记录）";
            calcTrace = calcTrace.substring(0, 2048 - suffix.length()) + suffix;
        }
        line.setCalcTrace(calcTrace);
        line.setCreatedBy(operator);
        line.setUpdatedBy(operator);
        doc.getLines().add(line);
        return doc;
    }
}
