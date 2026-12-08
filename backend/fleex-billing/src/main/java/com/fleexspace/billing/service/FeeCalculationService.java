package com.fleexspace.billing.service;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.FeeItemCondition;
import com.fleexspace.billing.domain.FeeItemRule;
import com.fleexspace.billing.domain.FeeItemTier;
import com.fleexspace.billing.domain.PlanFeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.repo.FeeItemConditionRepository;
import com.fleexspace.billing.repo.FeeItemRepository;
import com.fleexspace.billing.repo.FeeItemRuleRepository;
import com.fleexspace.billing.repo.FeeItemTierRepository;
import com.fleexspace.billing.repo.PlanFeeItemRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * 操作费计算引擎（规格 §7.2）：给定方案与计费事实，逐费用项、逐规则行求值——
 * 条件集 AND 判定 → 计费量 → 落档 → 方案调整（加/减/乘按件字面执行）→ 减免量/最低/最高收费 → 金额行（含 calc_trace）。
 * 口径要点：
 * - 多行规则命中叠加计费；条件费用必须有触发凭证（如换标作业记录）才计（TC-WP07-013）；
 * - 操作费分档重量真正执行体积重取大（weightBasis=MAX_ACTUAL_VOLUMETRIC，除数取费用项 dimDivisor，TC-WP07-009）；
 * - 渠道绑定：费用项适用渠道不含单据渠道时不计此费（TC-WP07-014）；增值服务类不自动计费（手动调整勾选，§7.2）；
 * - 金额 4 位小数 HALF_UP，与费用单展示口径一致；金额偏差容忍度 0（AGENTS.md §1.4）。
 */
@Service
public class FeeCalculationService {

    private static final BigDecimal DEFAULT_DIM_DIVISOR = new BigDecimal("5000");

    private final FeeItemRepository feeItemRepository;
    private final FeeItemRuleRepository ruleRepository;
    private final FeeItemConditionRepository conditionRepository;
    private final FeeItemTierRepository tierRepository;
    private final PlanFeeItemRepository planFeeItemRepository;

    public FeeCalculationService(FeeItemRepository feeItemRepository,
                                 FeeItemRuleRepository ruleRepository,
                                 FeeItemConditionRepository conditionRepository,
                                 FeeItemTierRepository tierRepository,
                                 PlanFeeItemRepository planFeeItemRepository) {
        this.feeItemRepository = feeItemRepository;
        this.ruleRepository = ruleRepository;
        this.conditionRepository = conditionRepository;
        this.tierRepository = tierRepository;
        this.planFeeItemRepository = planFeeItemRepository;
    }

    /** 计算结果行（与费用单行同构，含留痕）。 */
    public record CalculatedLine(Long feeItemId, String feeItemName, int qty,
                                 BigDecimal unitPrice, BigDecimal amount, String calcTrace) {
    }

    /**
     * 按方案计算指定分类的费用项。
     *
     * @param categories 本次计费的费用项分类（如入库时点只算 INBOUND_OPERATION）
     */
    @Transactional(readOnly = true)
    public List<CalculatedLine> calculate(Long tenantId, PricingPlan plan, FeeFacts facts,
                                          Set<FeeItem.Category> categories) {
        List<CalculatedLine> result = new ArrayList<>();
        List<PlanFeeItem> planItems = planFeeItemRepository.findByTenantIdAndPlanId(tenantId, plan.getId());
        planItems.sort(Comparator.comparing(PlanFeeItem::getFeeItemId));
        for (PlanFeeItem planItem : planItems) {
            FeeItem item = feeItemRepository.findByTenantIdAndId(tenantId, planItem.getFeeItemId()).orElse(null);
            if (item == null || !item.isEnabled()) {
                continue;
            }
            if (item.getCategory() == FeeItem.Category.VALUE_ADDED) {
                continue; // 增值服务只在费用单手动调整时勾选计费，不自动计（规格 §7.2）
            }
            if (!categories.contains(item.getCategory())) {
                continue;
            }
            if (!item.appliesToChannel(facts.channelCode())) {
                continue; // 渠道未绑定的费用项不计（TC-WP07-014）
            }
            result.addAll(calculateItem(tenantId, item, planItem, facts));
        }
        return result;
    }

    private List<CalculatedLine> calculateItem(Long tenantId, FeeItem item, PlanFeeItem planItem, FeeFacts facts) {
        List<CalculatedLine> lines = new ArrayList<>();
        List<FeeItemRule> rules = ruleRepository.findByTenantIdAndFeeItemIdOrderBySortOrderAsc(tenantId, item.getId());
        for (FeeItemRule rule : rules) {
            List<FeeItemCondition> conditions = conditionRepository.findByTenantIdAndRuleId(tenantId, rule.getId());
            if (!conditionsMatch(conditions, facts)) {
                continue;
            }
            BigDecimal measure = measure(item, facts);
            if (measure == null) {
                continue;
            }
            FeeItemTier tier = tierRepository.findByTenantIdAndRuleId(tenantId, rule.getId()).stream()
                    .filter(t -> t.contains(measure))
                    .findFirst()
                    .orElse(null);
            if (tier == null) {
                continue;
            }
            BigDecimal adjustedPrice = planItem.adjustedUnitPrice(tier.getUnitPrice());
            int lineQty;
            BigDecimal amount;
            if (item.getPricingMode() == FeeItem.PricingMode.FLAT_PER_TICKET) {
                lineQty = 1;
                amount = adjustedPrice;
            } else {
                BigDecimal billable = measure.subtract(item.getFreeQty() == null ? BigDecimal.ZERO : item.getFreeQty());
                if (billable.signum() <= 0) {
                    continue; // 减免量覆盖全部计费量 → 不计费
                }
                lineQty = billable.intValueExact();
                amount = adjustedPrice.multiply(billable);
            }
            amount = clamp(item, amount);
            if (amount.signum() == 0 && item.getPricingMode() == FeeItem.PricingMode.PER_UNIT) {
                continue;
            }
            amount = amount.setScale(4, RoundingMode.HALF_UP);
            String trace = trace(item, rule, conditions, measure, tier, adjustedPrice, amount, facts);
            lines.add(new CalculatedLine(item.getId(), item.getName(), lineQty,
                    adjustedPrice.setScale(4, RoundingMode.HALF_UP), amount, trace));
        }
        return lines;
    }

    /** 计费量（按费用项计费变量从事实取值；重量变量按费用项单位/口径换算）。 */
    BigDecimal measure(FeeItem item, FeeFacts facts) {
        return switch (item.getCalcVariable()) {
            case QTY -> BigDecimal.valueOf(facts.qty());
            case BOX_QTY -> BigDecimal.valueOf(facts.boxQty());
            case ELIGIBLE_BOX_QTY -> {
                BigDecimal limit = item.getBoxWeightLimitLb();
                if (limit == null) {
                    yield null;
                }
                long count = facts.boxWeightsLb().stream().filter(w -> w.compareTo(limit) <= 0).count();
                yield BigDecimal.valueOf(count);
            }
            case SKU_KIND_COUNT -> BigDecimal.valueOf(facts.skuKindCount());
            case RELABEL_QTY -> BigDecimal.valueOf(facts.relabelQty());
            case COUNTED_QTY -> BigDecimal.valueOf(facts.countedQty());
            case DISPOSED_QTY -> BigDecimal.valueOf(facts.disposedQty());
            case DISPOSITION_QTY -> BigDecimal.valueOf(facts.dispositionQuantity(item.getDispositionAction()));
            case TICKET -> BigDecimal.ONE;
            case TICKET_WEIGHT -> ticketWeight(item, facts);
            case MAX_SKU_WEIGHT -> item.getWeightUnit() == FeeItem.WeightUnit.LB
                    ? facts.maxSkuWeightLb() : facts.maxSkuWeightKg();
        };
    }

    /** 票总重：实重或实重与体积重取大（体积重 = 总体积 / 费用项除数，kg 口径后按单位换算）。 */
    BigDecimal ticketWeight(FeeItem item, FeeFacts facts) {
        boolean lb = item.getWeightUnit() == FeeItem.WeightUnit.LB;
        BigDecimal actual = lb ? facts.actualWeightLb() : facts.actualWeightKg();
        if (item.getWeightBasis() != FeeItem.WeightBasis.MAX_ACTUAL_VOLUMETRIC) {
            return actual;
        }
        if (facts.totalVolumeCm3() == null) {
            return actual;
        }
        BigDecimal divisor = item.getDimDivisor() == null ? DEFAULT_DIM_DIVISOR : item.getDimDivisor();
        BigDecimal volumetricKg = facts.totalVolumeCm3().divide(divisor, 6, RoundingMode.HALF_UP);
        BigDecimal volumetric = lb ? FeeFacts.kgToLb(volumetricKg) : volumetricKg;
        return actual.max(volumetric);
    }

    private BigDecimal clamp(FeeItem item, BigDecimal amount) {
        if (amount.signum() <= 0) {
            return amount;
        }
        if (item.getMinCharge() != null && amount.compareTo(item.getMinCharge()) < 0) {
            amount = item.getMinCharge();
        }
        if (item.getMaxCharge() != null && amount.compareTo(item.getMaxCharge()) > 0) {
            amount = item.getMaxCharge();
        }
        return amount;
    }

    boolean conditionsMatch(List<FeeItemCondition> conditions, FeeFacts facts) {
        for (FeeItemCondition condition : conditions) {
            if (!conditionMatches(condition, facts)) {
                return false;
            }
        }
        return true;
    }

    boolean conditionMatches(FeeItemCondition c, FeeFacts facts) {
        return switch (c.getField()) {
            case ARRIVAL_TYPE -> stringMatches(c, facts.arrivalType());
            case LOADING_TYPE -> stringMatches(c, facts.loadingType());
            case CHANNEL_CODE -> stringMatches(c, facts.channelCode());
            case CHANNEL_TYPE -> stringMatches(c, facts.channelType());
            case MAX_SKU_WEIGHT_KG -> numericMatches(c, facts.maxSkuWeightKg());
            case MAX_SKU_WEIGHT_LB -> numericMatches(c, facts.maxSkuWeightLb());
            case HAS_RELABEL_WORK -> booleanMatches(c, facts.hasRelabelWork());
            case CONTAINER_NO -> false; // 无录入字段：永假（保存时已被死规则校验拦截，此处兜底）
        };
    }

    private boolean stringMatches(FeeItemCondition c, String actual) {
        if (actual == null) {
            return false;
        }
        return switch (c.getOperator()) {
            case EQ -> actual.equals(c.getValue());
            case NE -> !actual.equals(c.getValue());
            default -> false;
        };
    }

    private boolean numericMatches(FeeItemCondition c, BigDecimal actual) {
        if (actual == null) {
            return false;
        }
        int cmp = actual.compareTo(new BigDecimal(c.getValue()));
        return switch (c.getOperator()) {
            case EQ -> cmp == 0;
            case NE -> cmp != 0;
            case GT -> cmp > 0;
            case GTE -> cmp >= 0;
            case LT -> cmp < 0;
            case LTE -> cmp <= 0;
        };
    }

    private boolean booleanMatches(FeeItemCondition c, boolean actual) {
        boolean expected = Boolean.parseBoolean(c.getValue());
        return switch (c.getOperator()) {
            case EQ -> actual == expected;
            case NE -> actual != expected;
            default -> false;
        };
    }

    private String trace(FeeItem item, FeeItemRule rule, List<FeeItemCondition> conditions,
                         BigDecimal measure, FeeItemTier tier, BigDecimal adjustedPrice,
                         BigDecimal amount, FeeFacts facts) {
        StringBuilder sb = new StringBuilder();
        sb.append("费用项「").append(item.getName()).append("」规则#").append(rule.getSortOrder());
        sb.append(" 条件[");
        if (conditions.isEmpty()) {
            sb.append("无");
        } else {
            for (int i = 0; i < conditions.size(); i++) {
                FeeItemCondition c = conditions.get(i);
                if (i > 0) {
                    sb.append(" AND ");
                }
                sb.append(c.getField()).append(' ').append(c.getOperator()).append(' ').append(c.getValue());
            }
        }
        sb.append("] 计费变量=").append(item.getCalcVariable())
                .append(" 计费量=").append(measure.stripTrailingZeros().toPlainString());
        if (item.getCalcVariable() == FeeItem.CalcVariable.TICKET_WEIGHT
                || item.getCalcVariable() == FeeItem.CalcVariable.MAX_SKU_WEIGHT) {
            sb.append(item.getWeightUnit());
            if (item.getWeightBasis() == FeeItem.WeightBasis.MAX_ACTUAL_VOLUMETRIC) {
                sb.append("(实重与体积重取大,除数")
                        .append(item.getDimDivisor() == null ? DEFAULT_DIM_DIVISOR : item.getDimDivisor())
                        .append(')');
            }
        }
        sb.append(" 落档(")
                .append(tier.getRangeFrom() == null ? "-∞" : tier.getRangeFrom().stripTrailingZeros().toPlainString())
                .append(',')
                .append(tier.getRangeTo() == null ? "+∞" : tier.getRangeTo().stripTrailingZeros().toPlainString())
                .append("] 单价=").append(tier.getUnitPrice().stripTrailingZeros().toPlainString())
                .append(" 调整后单价=").append(adjustedPrice.stripTrailingZeros().toPlainString())
                .append(" 金额=").append(amount.stripTrailingZeros().toPlainString());
        return sb.toString();
    }
}
