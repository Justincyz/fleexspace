package com.fleexspace.api.omp;

import com.fleexspace.billing.domain.PlanFeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.service.PricingPlanService;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.domain.Customer;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * OMP：应收/应付总报价方案（WP-07 服务层，WP-10 契约轮次落 REST）。
 * 方案调整「乘 + 百分比输入」未二次确认时，服务层抛 CONFIRMATION_REQUIRED 并明示换算
 * （如实际倍率 ×0.012），经统一异常结构透传前端，前端据此弹二次确认后带 confirmed=true 重提。
 */
@RestController
@RequestMapping("/api/omp/pricing-plans")
public class PricingPlanController {

    private final PricingPlanService planService;

    public PricingPlanController(PricingPlanService planService) {
        this.planService = planService;
    }

    public record CreatePlanRequest(@NotBlank String code, @NotBlank String name, PricingPlan.Type type,
                                    @NotNull Long customerId, @NotNull Long warehouseId, String currency,
                                    @NotNull LocalDate validFrom, @NotNull LocalDate validTo,
                                    BigDecimal fuelPct) {
    }

    public record AttachFeeItemRequest(@NotNull Long feeItemId, PlanFeeItem.AdjustmentType adjustmentType,
                                       BigDecimal adjustmentValue, PlanFeeItem.AdjustmentInput adjustmentInput,
                                       boolean confirmed) {
    }

    public record UpdateValidityRequest(@NotNull LocalDate validFrom, @NotNull LocalDate validTo,
                                        boolean confirmed) {
    }

    public record PreviewAdjustmentRequest(@NotNull BigDecimal unitPrice,
                                           PlanFeeItem.AdjustmentType adjustmentType,
                                           BigDecimal adjustmentValue,
                                           PlanFeeItem.AdjustmentInput adjustmentInput, int sampleQty) {
    }

    @PostMapping
    public ApiResponse<PricingPlan> create(@RequestHeader("X-Tenant-Id") Long tenantId,
                                           @RequestBody CreatePlanRequest req) {
        PricingPlan plan = new PricingPlan();
        plan.setCode(req.code());
        plan.setName(req.name());
        plan.setType(req.type() == null ? PricingPlan.Type.RECEIVABLE : req.type());
        plan.setCustomerId(req.customerId());
        plan.setWarehouseId(req.warehouseId());
        plan.setCurrency(req.currency() == null ? "USD" : req.currency());
        plan.setValidFrom(req.validFrom());
        plan.setValidTo(req.validTo());
        plan.setFuelPct(req.fuelPct());
        return ApiResponse.ok(planService.createPlan(tenantId, plan, "omp-admin"));
    }

    @GetMapping
    public ApiResponse<List<PricingPlan>> list(@RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(planService.listPlans(tenantId));
    }

    @GetMapping("/{id}")
    public ApiResponse<PricingPlan> get(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(planService.getPlan(tenantId, id));
    }

    @PostMapping("/{id}/approve")
    public ApiResponse<PricingPlan> approve(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(planService.approvePlan(tenantId, id, "omp-admin"));
    }

    @PostMapping("/{id}/discard")
    public ApiResponse<PricingPlan> discard(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
                                            @RequestParam(defaultValue = "false") boolean confirmed) {
        return ApiResponse.ok(planService.discardPlan(tenantId, id, confirmed, "omp-admin"));
    }

    @PostMapping("/{id}/validity")
    public ApiResponse<PricingPlan> updateValidity(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                   @PathVariable Long id,
                                                   @RequestBody UpdateValidityRequest req) {
        return ApiResponse.ok(planService.updateValidity(tenantId, id, req.validFrom(), req.validTo(),
                req.confirmed(), "omp-admin"));
    }

    @PostMapping("/{id}/fee-items")
    public ApiResponse<PlanFeeItem> attachFeeItem(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @PathVariable Long id,
                                                  @RequestBody AttachFeeItemRequest req) {
        return ApiResponse.ok(planService.attachFeeItem(tenantId, id, req.feeItemId(), req.adjustmentType(),
                req.adjustmentValue(), req.adjustmentInput(), req.confirmed(), "omp-admin"));
    }

    /** 调整换算预览（配置期明示）：前端在保存前调用展示「实际倍率 ×0.012」类文案。 */
    @PostMapping("/adjustment-preview")
    public ApiResponse<PricingPlanService.AdjustmentPreview> previewAdjustment(
            @RequestHeader("X-Tenant-Id") Long tenantId, @RequestBody PreviewAdjustmentRequest req) {
        return ApiResponse.ok(planService.previewAdjustment(req.unitPrice(), req.adjustmentType(),
                req.adjustmentValue(), req.adjustmentInput(), req.sampleQty()));
    }

    /** 无生效方案客户清单（建方案时的客户下拉口径）。 */
    @GetMapping("/customers-without-active-plan")
    public ApiResponse<List<Customer>> customersWithoutActivePlan(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                  @RequestParam Long warehouseId,
                                                                  @RequestParam LocalDate onDate) {
        return ApiResponse.ok(planService.customersWithoutActivePlan(tenantId, warehouseId, onDate));
    }
}
