package com.fleexspace.billing.service;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.FeeItemCondition;
import com.fleexspace.billing.domain.FeeItemRule;
import com.fleexspace.billing.domain.FeeItemTier;
import com.fleexspace.billing.repo.FeeItemConditionRepository;
import com.fleexspace.billing.repo.FeeItemRepository;
import com.fleexspace.billing.repo.FeeItemRuleRepository;
import com.fleexspace.billing.repo.FeeItemTierRepository;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.service.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 费用项主数据维护（规格 §7.2）：保存时执行配置期校验——
 * 0. 必填明示（D-20-01 同类排查）：计费变量、条件字段/条件值、分档单价均落 NOT NULL 列且
 * 无自然缺省，省略一律明示拦截（400），不许直传 null 落库回 500；
 * 1. 适用渠道必填非空（F14 定论：领星渠道字段必填、默认全选、清空被拦截；「全部渠道」须显式选 ALL_CHANNELS）；
 * 2. 死规则校验（TC-WP07-011 ★）：条件变量必须有单据录入字段，无录入字段的条件保存时报警拦截，不得静默成为永假规则；
 * 3. 结构校验：每规则条件 ≤3 个（规格上限）、分档至少 1 行且区间不重叠、按量计价只用于计数型变量（费用单行数量为整数口径）。
 */
@Service
public class FeeItemService {

    public record ConditionDraft(FeeItemCondition.Field field, FeeItemCondition.Operator operator, String value) {
    }

    public record TierDraft(BigDecimal rangeFrom, BigDecimal rangeTo, BigDecimal unitPrice) {
    }

    public record RuleDraft(List<ConditionDraft> conditions, List<TierDraft> tiers) {
    }

    private final FeeItemRepository feeItemRepository;
    private final FeeItemRuleRepository ruleRepository;
    private final FeeItemConditionRepository conditionRepository;
    private final FeeItemTierRepository tierRepository;
    private final AuditService auditService;

    public FeeItemService(FeeItemRepository feeItemRepository,
                          FeeItemRuleRepository ruleRepository,
                          FeeItemConditionRepository conditionRepository,
                          FeeItemTierRepository tierRepository,
                          AuditService auditService) {
        this.feeItemRepository = feeItemRepository;
        this.ruleRepository = ruleRepository;
        this.conditionRepository = conditionRepository;
        this.tierRepository = tierRepository;
        this.auditService = auditService;
    }

    /** 深挖八轮审计完整性：费用项为计费配置，创建/更新统一留痕。 */
    private void auditFeeItem(Long tenantId, FeeItem item, String operator, String action) {
        auditService.record(tenantId, "EMPLOYEE", operator, action,
                "FeeItem", String.valueOf(item.getId()),
                "name=" + item.getName() + " category=" + item.getCategory()
                        + " calcVariable=" + item.getCalcVariable() + " enabled=" + item.isEnabled());
    }

    @Transactional
    public FeeItem createFeeItem(Long tenantId, FeeItem item, List<RuleDraft> rules, String operator) {
        validate(item, rules);
        item.setTenantId(tenantId);
        item.setCreatedBy(operator);
        item.setUpdatedBy(operator);
        FeeItem saved = feeItemRepository.save(item);
        persistRules(tenantId, saved.getId(), rules, operator);
        auditFeeItem(tenantId, saved, operator, "FEE_ITEM_CREATED");
        return saved;
    }

    @Transactional
    public FeeItem updateFeeItem(Long tenantId, Long feeItemId, FeeItem item, List<RuleDraft> rules, String operator) {
        // 深挖二十九轮：规则整表替换先锁费用项父行——无锁时两路各删旧集各写新集，
        // 终态并集双收（或删行撞乐观锁 500）；锁后后到者读到的是先行者终态再替换。
        FeeItem existing = feeItemRepository.findByTenantIdAndIdLocked(tenantId, feeItemId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "费用项不存在: " + feeItemId));
        validate(item, rules);
        existing.setName(item.getName());
        existing.setCategory(item.getCategory());
        existing.setCalcVariable(item.getCalcVariable());
        existing.setDispositionAction(item.getDispositionAction());
        existing.setPricingMode(item.getPricingMode());
        existing.setWeightUnit(item.getWeightUnit());
        existing.setWeightBasis(item.getWeightBasis());
        existing.setDimDivisor(item.getDimDivisor());
        existing.setBoxWeightLimitLb(item.getBoxWeightLimitLb());
        existing.setFreeQty(item.getFreeQty());
        existing.setMinCharge(item.getMinCharge());
        existing.setMaxCharge(item.getMaxCharge());
        existing.setApplicableChannels(item.getApplicableChannels());
        existing.setEnabled(item.isEnabled());
        existing.setUpdatedBy(operator);
        feeItemRepository.save(existing);
        // 规则整体替换
        for (FeeItemRule rule : ruleRepository.findByTenantIdAndFeeItemIdOrderBySortOrderAsc(tenantId, feeItemId)) {
            conditionRepository.deleteAll(conditionRepository.findByTenantIdAndRuleId(tenantId, rule.getId()));
            tierRepository.deleteAll(tierRepository.findByTenantIdAndRuleId(tenantId, rule.getId()));
            ruleRepository.delete(rule);
        }
        persistRules(tenantId, feeItemId, rules, operator);
        auditFeeItem(tenantId, existing, operator, "FEE_ITEM_UPDATED");
        return existing;
    }

    @Transactional(readOnly = true)
    public FeeItem getFeeItem(Long tenantId, Long feeItemId) {
        return feeItemRepository.findByTenantIdAndId(tenantId, feeItemId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "费用项不存在: " + feeItemId));
    }

    @Transactional(readOnly = true)
    public List<FeeItem> listFeeItems(Long tenantId) {
        return feeItemRepository.findByTenantId(tenantId);
    }

    /**
     * 回读装配（契约 OMP v1.0.18）：某费用项的规则结构，形状与写入面 RuleDraft 逐字段同源对称
     * （写什么、读得回什么）。规则按 sortOrder、条件/分档按落库序（id 升序 = 提交序）回读，
     * 顺序稳定；无规则回空集（非 null）。条件算子回读为落库生效值（保存时省略算子已按 EQ 落库）。
     */
    @Transactional(readOnly = true)
    public List<RuleDraft> loadRules(Long tenantId, Long feeItemId) {
        List<RuleDraft> result = new ArrayList<>();
        for (FeeItemRule rule : ruleRepository.findByTenantIdAndFeeItemIdOrderBySortOrderAsc(tenantId, feeItemId)) {
            result.add(new RuleDraft(
                    conditionRepository.findByTenantIdAndRuleIdOrderByIdAsc(tenantId, rule.getId()).stream()
                            .map(c -> new ConditionDraft(c.getField(), c.getOperator(), c.getValue()))
                            .toList(),
                    tierRepository.findByTenantIdAndRuleIdOrderByIdAsc(tenantId, rule.getId()).stream()
                            .map(t -> new TierDraft(t.getRangeFrom(), t.getRangeTo(), t.getUnitPrice()))
                            .toList()));
        }
        return result;
    }

    /**
     * 列表回读批量装配：整租户规则/条件/分档各一次查询后内存分组，避免逐费用项查询（N+1）。
     * 返回 feeItemId → 规则结构；无规则的费用项不在映射中，调用方以空集兜底。
     */
    @Transactional(readOnly = true)
    public Map<Long, List<RuleDraft>> loadRulesByFeeItem(Long tenantId) {
        Map<Long, List<FeeItemCondition>> conditionsByRule = new HashMap<>();
        for (FeeItemCondition c : conditionRepository.findByTenantId(tenantId)) {
            conditionsByRule.computeIfAbsent(c.getRuleId(), k -> new ArrayList<>()).add(c);
        }
        Map<Long, List<FeeItemTier>> tiersByRule = new HashMap<>();
        for (FeeItemTier t : tierRepository.findByTenantId(tenantId)) {
            tiersByRule.computeIfAbsent(t.getRuleId(), k -> new ArrayList<>()).add(t);
        }
        List<FeeItemRule> rules = new ArrayList<>(ruleRepository.findByTenantId(tenantId));
        rules.sort(Comparator.comparingLong(FeeItemRule::getFeeItemId)
                .thenComparingInt(FeeItemRule::getSortOrder));
        Map<Long, List<RuleDraft>> result = new HashMap<>();
        for (FeeItemRule rule : rules) {
            List<FeeItemCondition> conditions = conditionsByRule.getOrDefault(rule.getId(), List.of()).stream()
                    .sorted(Comparator.comparingLong(FeeItemCondition::getId)).toList();
            List<FeeItemTier> tiers = tiersByRule.getOrDefault(rule.getId(), List.of()).stream()
                    .sorted(Comparator.comparingLong(FeeItemTier::getId)).toList();
            result.computeIfAbsent(rule.getFeeItemId(), k -> new ArrayList<>()).add(new RuleDraft(
                    conditions.stream()
                            .map(c -> new ConditionDraft(c.getField(), c.getOperator(), c.getValue()))
                            .toList(),
                    tiers.stream()
                            .map(t -> new TierDraft(t.getRangeFrom(), t.getRangeTo(), t.getUnitPrice()))
                            .toList()));
        }
        return result;
    }

    private void persistRules(Long tenantId, Long feeItemId, List<RuleDraft> rules, String operator) {
        int order = 0;
        for (RuleDraft draft : rules) {
            FeeItemRule rule = new FeeItemRule();
            rule.setTenantId(tenantId);
            rule.setFeeItemId(feeItemId);
            rule.setSortOrder(++order);
            rule.setCreatedBy(operator);
            rule.setUpdatedBy(operator);
            rule = ruleRepository.save(rule);
            for (ConditionDraft cd : draft.conditions()) {
                FeeItemCondition condition = new FeeItemCondition();
                condition.setTenantId(tenantId);
                condition.setRuleId(rule.getId());
                condition.setField(cd.field());
                condition.setOperator(cd.operator() == null ? FeeItemCondition.Operator.EQ : cd.operator());
                condition.setValue(cd.value());
                condition.setCreatedBy(operator);
                condition.setUpdatedBy(operator);
                conditionRepository.save(condition);
            }
            for (TierDraft td : draft.tiers()) {
                FeeItemTier tier = new FeeItemTier();
                tier.setTenantId(tenantId);
                tier.setRuleId(rule.getId());
                tier.setRangeFrom(td.rangeFrom());
                tier.setRangeTo(td.rangeTo());
                tier.setUnitPrice(td.unitPrice());
                tier.setCreatedBy(operator);
                tier.setUpdatedBy(operator);
                tierRepository.save(tier);
            }
        }
    }

    private void validate(FeeItem item, List<RuleDraft> rules) {
        // 校验 0（D-20-01 同类排查）：计费变量落 bl_fee_item.calc_variable NOT NULL 列且无
        // 自然缺省值（十余种变量无「常规」一项），省略必须明示拦截，不得直传 null 落库回 500。
        if (item.getCalcVariable() == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "费用项「" + item.getName() + "」计费变量不能为空");
        }
        // 校验 0b（D0010）：按处置状态计费必须绑定计费动作标识，否则永远命中 0 量、静默不计费
        if (item.getCalcVariable() == FeeItem.CalcVariable.DISPOSITION_QTY
                && (item.getDispositionAction() == null || item.getDispositionAction().isBlank())) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "费用项「" + item.getName() + "」按处置状态计费（DISPOSITION_QTY）必须指定计费动作标识 dispositionAction");
        }
        // 校验 1：适用渠道必填非空（F14）
        if (item.getApplicableChannels() == null || item.getApplicableChannels().isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "费用项「" + item.getName() + "」适用渠道不能为空：渠道为必填项，全部渠道须显式选择 ALL_CHANNELS（F14 口径）");
        }
        if (rules == null || rules.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "费用项「" + item.getName() + "」至少需要一行规则");
        }
        // 按量计价的计费量落费用单行数量（整数）：重量型变量必须用每票固定额定价
        if (item.getPricingMode() == FeeItem.PricingMode.PER_UNIT
                && (item.getCalcVariable() == FeeItem.CalcVariable.TICKET_WEIGHT
                || item.getCalcVariable() == FeeItem.CalcVariable.MAX_SKU_WEIGHT)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "费用项「" + item.getName() + "」重量型计费变量须使用每票固定额（FLAT_PER_TICKET）分档定价");
        }
        if (item.getCalcVariable() == FeeItem.CalcVariable.ELIGIBLE_BOX_QTY && item.getBoxWeightLimitLb() == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "费用项「" + item.getName() + "」按合格箱数计费须设置单箱重量上限（lb）");
        }
        // 深挖十二轮数值边界：此前数值字段无下限校验——小数免费量在 PER_UNIT
        // 计算期 intValueExact 抛 ArithmeticException 回 500、负免费量凭空多收、
        // 负单价/保底超封顶/体积重除数 0（票重除零）/负单箱上限均可落库成错账。
        if (item.getFreeQty() != null) {
            if (item.getFreeQty().signum() < 0) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "费用项「" + item.getName() + "」免费数量不得为负");
            }
            if (item.getFreeQty().stripTrailingZeros().scale() > 0) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "费用项「" + item.getName() + "」免费数量须为整数（计费量落费用单行数量为整数口径）");
            }
        }
        if (item.getMinCharge() != null && item.getMinCharge().signum() < 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "费用项「" + item.getName() + "」最低收费不得为负");
        }
        if (item.getMaxCharge() != null && item.getMaxCharge().signum() < 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "费用项「" + item.getName() + "」最高收费不得为负");
        }
        if (item.getMinCharge() != null && item.getMaxCharge() != null
                && item.getMinCharge().compareTo(item.getMaxCharge()) > 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "费用项「" + item.getName() + "」最低收费不得高于最高收费");
        }
        if (item.getDimDivisor() != null && item.getDimDivisor().signum() <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "费用项「" + item.getName() + "」体积重除数须大于 0");
        }
        if (item.getBoxWeightLimitLb() != null && item.getBoxWeightLimitLb().signum() <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "费用项「" + item.getName() + "」单箱重量上限须大于 0");
        }
        for (RuleDraft rule : rules) {
            // 校验 2（结构）：条件 ≤3
            if (rule.conditions() != null && rule.conditions().size() > 3) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "费用项「" + item.getName() + "」单行规则条件变量不得超过 3 个（规格 §7.2）");
            }
            // 校验 2（死规则）：条件字段必须有单据录入字段
            if (rule.conditions() != null) {
                for (ConditionDraft cd : rule.conditions()) {
                    // D-20-01 同类排查：条件字段/条件值落 NOT NULL 列——字段省略时注册表
                    // EnumMap 查 null 会 NPE、值省略会落库回 500，均须先明示拦截。
                    if (cd.field() == null) {
                        throw new BizException(ErrorCode.VALIDATION_FAILED,
                                "费用项「" + item.getName() + "」规则条件变量不能为空");
                    }
                    if (cd.value() == null || cd.value().isBlank()) {
                        throw new BizException(ErrorCode.VALIDATION_FAILED,
                                "费用项「" + item.getName() + "」条件变量「" + cd.field() + "」的条件值不能为空");
                    }
                    // 深挖二十七轮：条件值类型保存期校验——数值非数字此前计费期
                    // NumberFormatException 整单崩，布尔 yes/字符串 GT 静默永假。
                    switch (cd.field()) {
                        case MAX_SKU_WEIGHT_KG, MAX_SKU_WEIGHT_LB -> {
                            try {
                                new BigDecimal(cd.value().trim());
                            } catch (NumberFormatException e) {
                                throw new BizException(ErrorCode.VALIDATION_FAILED,
                                        "费用项「" + item.getName() + "」条件变量「" + cd.field()
                                                + "」为数值型，条件值须为数字: " + cd.value());
                            }
                        }
                        case HAS_RELABEL_WORK -> {
                            if (!"true".equalsIgnoreCase(cd.value().trim())
                                    && !"false".equalsIgnoreCase(cd.value().trim())) {
                                throw new BizException(ErrorCode.VALIDATION_FAILED,
                                        "费用项「" + item.getName() + "」条件变量「" + cd.field()
                                                + "」为布尔型，条件值须为 true/false: " + cd.value());
                            }
                            if (cd.operator() != FeeItemCondition.Operator.EQ
                                    && cd.operator() != FeeItemCondition.Operator.NE) {
                                throw new BizException(ErrorCode.VALIDATION_FAILED,
                                        "费用项「" + item.getName() + "」布尔条件仅支持 EQ/NE 算子");
                            }
                        }
                        default -> {
                            if (cd.operator() != FeeItemCondition.Operator.EQ
                                    && cd.operator() != FeeItemCondition.Operator.NE) {
                                throw new BizException(ErrorCode.VALIDATION_FAILED,
                                        "费用项「" + item.getName() + "」条件变量「" + cd.field()
                                                + "」为字符串型，仅支持 EQ/NE 算子（其余永假）");
                            }
                        }
                    }
                    if (!BillableFieldRegistry.isEnterable(cd.field())) {
                        BillableFieldRegistry.FieldMeta meta = BillableFieldRegistry.meta(cd.field());
                        throw new BizException(ErrorCode.VALIDATION_FAILED,
                                "费用项「" + item.getName() + "」条件变量「" + cd.field() + "」在单据上无录入字段（"
                                        + (meta == null ? "" : meta.note())
                                        + "），该规则将永假成为死规则，禁止保存（TC-WP07-011）");
                    }
                }
            }
            // 校验 3：分档至少 1 行且不重叠
            if (rule.tiers() == null || rule.tiers().isEmpty()) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "费用项「" + item.getName() + "」每行规则至少需要一档价格");
            }
            // D-20-01 同类排查：分档单价落 bl_fee_item_tier.unit_price NOT NULL 列且无缺省，
            // 省略须明示拦截，不得直传 null 落库回 500。
            for (TierDraft td : rule.tiers()) {
                if (td.unitPrice() == null) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED,
                            "费用项「" + item.getName() + "」分档单价不能为空");
                }
                // 深挖十二轮：负单价倒贴、分档区间倒置（from>to 永不命中静默 0 费）、
                // 负区间下限均保存期明示拦截。
                if (td.unitPrice().signum() < 0) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED,
                            "费用项「" + item.getName() + "」分档单价不得为负");
                }
                // 深挖二十三轮：rangeTo 负值（rangeFrom=null 时倒置检查不触发）永不命中静默 0 费
                if (td.rangeTo() != null && td.rangeTo().signum() <= 0) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED,
                            "费用项「" + item.getName() + "」分档区间上限必须为正数");
                }
                if (td.rangeFrom() != null && td.rangeFrom().signum() < 0) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED,
                            "费用项「" + item.getName() + "」分档区间下限不得为负");
                }
                if (td.rangeFrom() != null && td.rangeTo() != null
                        && td.rangeFrom().compareTo(td.rangeTo()) > 0) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED,
                            "费用项「" + item.getName() + "」分档区间倒置（下限高于上限，永不命中）");
                }
            }
            List<TierDraft> sorted = new ArrayList<>(rule.tiers());
            sorted.sort(Comparator.comparing(t -> t.rangeFrom() == null ? new BigDecimal("-1E+18") : t.rangeFrom()));
            for (int i = 1; i < sorted.size(); i++) {
                BigDecimal prevTo = sorted.get(i - 1).rangeTo();
                BigDecimal curFrom = sorted.get(i).rangeFrom();
                if (prevTo == null || (curFrom != null && curFrom.compareTo(prevTo) < 0)) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED,
                            "费用项「" + item.getName() + "」分档区间重叠");
                }
            }
        }
    }
}
