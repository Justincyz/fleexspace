package com.fleexspace.api.omp;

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
import java.util.List;
import java.util.Set;

/**
 * OMP：计费项主数据（WP-07 服务层，WP-10 契约轮次落 REST）。
 * 渠道绑定必填非空（F14 定论）在服务层校验：applicableChannels 为空集时保存被拒，
 * 「全部渠道」必须以显式值提交，不得以空数组表示。
 */
@RestController
@RequestMapping("/api/omp/fee-items")
public class FeeItemController {

    private final FeeItemService feeItemService;

    public FeeItemController(FeeItemService feeItemService) {
        this.feeItemService = feeItemService;
    }

    public record ConditionRequest(FeeItemCondition.Field field, FeeItemCondition.Operator operator,
                                   String value) {
    }

    public record TierRequest(BigDecimal rangeFrom, BigDecimal rangeTo, BigDecimal unitPrice) {
    }

    public record RuleRequest(List<ConditionRequest> conditions, List<TierRequest> tiers) {
    }

    public record SaveFeeItemRequest(@NotBlank String name, @NotNull FeeItem.Category category,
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
                                       @Valid @RequestBody SaveFeeItemRequest req) {
        return ApiResponse.ok(feeItemService.createFeeItem(tenantId, toEntity(req), toRules(req), "omp-admin"));
    }

    @PutMapping("/{id}")
    public ApiResponse<FeeItem> update(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
                                       @Valid @RequestBody SaveFeeItemRequest req) {
        return ApiResponse.ok(feeItemService.updateFeeItem(tenantId, id, toEntity(req), toRules(req), "omp-admin"));
    }

    @GetMapping("/{id}")
    public ApiResponse<FeeItem> get(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(feeItemService.getFeeItem(tenantId, id));
    }

    @GetMapping
    public ApiResponse<List<FeeItem>> list(@RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(feeItemService.listFeeItems(tenantId));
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
