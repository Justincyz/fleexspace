package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.FeeItemCondition;
import com.fleexspace.billing.service.FeeItemService;
import com.fleexspace.common.api.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * OMP：计费项主数据（WP-07 服务层，WP-10 契约轮次落 REST）。
 * 渠道绑定必填非空（F14 定论）在服务层校验：applicableChannels 为空集时保存被拒，
 * 「全部渠道」必须以显式值提交，不得以空数组表示。
 * 回读面（契约 OMP v1.0.18）：GET 单查/列表统一回 FeeItemView（实体全部字段 + rules），
 * rules 形状与写入面 RuleRequest 逐字段同源对称，使编辑回读无损；POST/PUT 仍回保存后实体，
 * 写入面语义不变（规则整体替换）。
 */
@RestController
@RequestMapping("/api/omp/fee-items")
public class FeeItemController {

    private final FeeItemService feeItemService;
    private final OmpActorResolver actorResolver;

    public FeeItemController(FeeItemService feeItemService, OmpActorResolver actorResolver) {
        this.feeItemService = feeItemService;
        this.actorResolver = actorResolver;
    }

    public record ConditionRequest(FeeItemCondition.Field field, FeeItemCondition.Operator operator,
                                   String value) {
    }

    public record TierRequest(BigDecimal rangeFrom, BigDecimal rangeTo, BigDecimal unitPrice) {
    }

    public record RuleRequest(List<ConditionRequest> conditions, List<TierRequest> tiers) {
    }

    public record SaveFeeItemRequest(@NotBlank(message = "费用项名称不能为空") String name, @NotNull(message = "费用项类别不能为空") FeeItem.Category category,
                                     FeeItem.CalcVariable calcVariable, FeeItem.PricingMode pricingMode,
                                     FeeItem.WeightUnit weightUnit, FeeItem.WeightBasis weightBasis,
                                     BigDecimal dimDivisor, BigDecimal boxWeightLimitLb, BigDecimal freeQty,
                                     BigDecimal minCharge, BigDecimal maxCharge,
                                     Set<String> applicableChannels, Boolean enabled,
                                     String dispositionAction,
                                     List<RuleRequest> rules) {
    }

    @PostMapping
    public ApiResponse<FeeItem> create(@RequestHeader("X-Tenant-Id") Long tenantId,
                                       @RequestHeader(value = "Authorization", required = false) String authorization,
                                       @Valid @RequestBody SaveFeeItemRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(feeItemService.createFeeItem(tenantId, toEntity(req), toRules(req), operator));
    }

    @PutMapping("/{id}")
    public ApiResponse<FeeItem> update(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id,
                                       @Valid @RequestBody SaveFeeItemRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(feeItemService.updateFeeItem(tenantId, id, toEntity(req), toRules(req), operator));
    }

    /** 回读条件视图：与 ConditionRequest 同形（field/operator/value）。 */
    public record ConditionView(FeeItemCondition.Field field, FeeItemCondition.Operator operator, String value) {
    }

    /** 回读分档视图：与 TierRequest 同形（rangeFrom/rangeTo/unitPrice）。 */
    public record TierView(BigDecimal rangeFrom, BigDecimal rangeTo, BigDecimal unitPrice) {
    }

    /** 回读规则视图：与 RuleRequest 同形（conditions + tiers）。 */
    public record RuleView(List<ConditionView> conditions, List<TierView> tiers) {
    }

    /**
     * 费用项回读视图：实体全部字段 + rules（规则/条件/分档）。
     * 无规则费用项 rules 为空数组（非 null）；条件算子为落库生效值。
     */
    public record FeeItemView(Long id, Long tenantId, String name, FeeItem.Category category,
                              FeeItem.CalcVariable calcVariable, String dispositionAction,
                              FeeItem.PricingMode pricingMode, FeeItem.WeightUnit weightUnit,
                              FeeItem.WeightBasis weightBasis, BigDecimal dimDivisor,
                              BigDecimal boxWeightLimitLb, BigDecimal freeQty, BigDecimal minCharge,
                              BigDecimal maxCharge, Set<String> applicableChannels, boolean enabled,
                              Instant createdAt, Instant updatedAt,
                              String createdBy, String updatedBy, List<RuleView> rules) {
    }

    @GetMapping("/{id}")
    public ApiResponse<FeeItemView> get(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        FeeItem item = feeItemService.getFeeItem(tenantId, id);
        return ApiResponse.ok(view(item, feeItemService.loadRules(tenantId, id)));
    }

    @GetMapping
    public ApiResponse<List<FeeItemView>> list(@RequestHeader("X-Tenant-Id") Long tenantId) {
        List<FeeItem> items = feeItemService.listFeeItems(tenantId);
        Map<Long, List<FeeItemService.RuleDraft>> rulesByItem =
                feeItemService.loadRulesByFeeItem(tenantId);
        return ApiResponse.ok(items.stream()
                .map(item -> view(item, rulesByItem.getOrDefault(item.getId(), List.of())))
                .toList());
    }

    private static FeeItemView view(FeeItem item, List<FeeItemService.RuleDraft> rules) {
        return new FeeItemView(item.getId(), item.getTenantId(), item.getName(), item.getCategory(),
                item.getCalcVariable(), item.getDispositionAction(), item.getPricingMode(),
                item.getWeightUnit(), item.getWeightBasis(), item.getDimDivisor(),
                item.getBoxWeightLimitLb(), item.getFreeQty(), item.getMinCharge(), item.getMaxCharge(),
                item.getApplicableChannels(), item.isEnabled(), item.getCreatedAt(), item.getUpdatedAt(),
                item.getCreatedBy(), item.getUpdatedBy(),
                rules.stream()
                        .map(r -> new RuleView(
                                r.conditions().stream()
                                        .map(c -> new ConditionView(c.field(), c.operator(), c.value()))
                                        .toList(),
                                r.tiers().stream()
                                        .map(t -> new TierView(t.rangeFrom(), t.rangeTo(), t.unitPrice()))
                                        .toList()))
                        .toList());
    }

    private FeeItem toEntity(SaveFeeItemRequest req) {
        FeeItem item = new FeeItem();
        item.setName(req.name());
        item.setCategory(req.category());
        item.setCalcVariable(req.calcVariable());
        if (req.pricingMode() != null) {
            item.setPricingMode(req.pricingMode());
        }
        if (req.weightUnit() != null) {
            item.setWeightUnit(req.weightUnit());
        }
        if (req.weightBasis() != null) {
            item.setWeightBasis(req.weightBasis());
        }
        item.setDimDivisor(req.dimDivisor());
        item.setBoxWeightLimitLb(req.boxWeightLimitLb());
        if (req.freeQty() != null) {
            item.setFreeQty(req.freeQty());
        }
        item.setMinCharge(req.minCharge());
        item.setMaxCharge(req.maxCharge());
        item.setDispositionAction(req.dispositionAction());
        item.setApplicableChannels(req.applicableChannels() == null ? Set.of() : req.applicableChannels());
        if (req.enabled() != null) {
            item.setEnabled(req.enabled());
        }
        return item;
    }

    private List<FeeItemService.RuleDraft> toRules(SaveFeeItemRequest req) {
        if (req.rules() == null) {
            return List.of();
        }
        return req.rules().stream()
                .map(r -> new FeeItemService.RuleDraft(
                        r.conditions() == null ? List.of() : r.conditions().stream()
                                .map(c -> new FeeItemService.ConditionDraft(c.field(), c.operator(), c.value()))
                                .toList(),
                        r.tiers() == null ? List.of() : r.tiers().stream()
                                .map(t -> new FeeItemService.TierDraft(t.rangeFrom(), t.rangeTo(), t.unitPrice()))
                                .toList()))
                .toList();
    }
}
