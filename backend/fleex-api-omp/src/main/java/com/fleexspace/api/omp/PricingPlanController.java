package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.billing.domain.PlanFeeItem;
import com.fleexspace.billing.domain.PlanRentTable;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.freight.domain.PlanFreight;
import com.fleexspace.billing.freight.service.FreightService;
import com.fleexspace.billing.service.PricingPlanService;
import com.fleexspace.billing.service.RentService;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.domain.Customer;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.web.bind.annotation.DeleteMapping;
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
import java.util.Map;

/**
 * OMP：应收/应付总报价方案（WP-07 服务层，WP-10 契约轮次落 REST）。
 * 方案调整「乘 + 百分比输入」未二次确认时，服务层抛 CONFIRMATION_REQUIRED 并明示换算
 * （如实际倍率 ×0.012），经统一异常结构透传前端，前端据此弹二次确认后带 confirmed=true 重提。
 */
@RestController
@RequestMapping("/api/omp/pricing-plans")
public class PricingPlanController {

    private final PricingPlanService planService;
    private final RentService rentService;
    private final FreightService freightService;
    private final OmpActorResolver actorResolver;

    public PricingPlanController(PricingPlanService planService, RentService rentService,
                                 FreightService freightService, OmpActorResolver actorResolver) {
        this.planService = planService;
        this.rentService = rentService;
        this.freightService = freightService;
        this.actorResolver = actorResolver;
    }

    public record CreatePlanRequest(@NotBlank(message = "方案编码不能为空") String code, @NotBlank(message = "方案名称不能为空") String name, PricingPlan.Type type,
                                    @NotNull(message = "客户不能为空") Long customerId, @NotNull(message = "仓库不能为空") Long warehouseId, String currency,
                                    @NotNull(message = "生效起始日期不能为空") LocalDate validFrom, @NotNull(message = "生效结束日期不能为空") LocalDate validTo,
                                    BigDecimal fuelPct) {
    }

    public record AttachFeeItemRequest(@NotNull(message = "费用项不能为空") Long feeItemId, PlanFeeItem.AdjustmentType adjustmentType,
                                       BigDecimal adjustmentValue, PlanFeeItem.AdjustmentInput adjustmentInput,
                                       boolean confirmed) {
    }

    public record AttachFreightRequest(@NotNull(message = "物流费不能为空") Long freightId) {
    }

    public record UpdateValidityRequest(@NotNull(message = "生效起始日期不能为空") LocalDate validFrom, @NotNull(message = "生效结束日期不能为空") LocalDate validTo,
                                        boolean confirmed) {
    }

    public record PreviewAdjustmentRequest(@NotNull(message = "单价不能为空") BigDecimal unitPrice,
                                           PlanFeeItem.AdjustmentType adjustmentType,
                                           BigDecimal adjustmentValue,
                                           PlanFeeItem.AdjustmentInput adjustmentInput, int sampleQty) {
    }

    /** 仓租表一档入参：库龄区间 + 12 个月费率（month → rate/CBM/天，可缺月——缺月在保存结果中报警）。 */
    public record RentTierRequest(@PositiveOrZero(message = "库龄起始天数不得为负") int fromAgeDays, Integer toAgeDays,
                                  Map<Integer, @PositiveOrZero(message = "仓租月费率不得为负") BigDecimal> monthlyRates) {
    }

    /** 仓租表保存入参（TC-WP07-018~021）：按库存类型整表替换（服务层全量替换口径）。 */
    public record SaveRentTableRequest(@NotNull(message = "库存类型不能为空") PlanRentTable.InventoryType inventoryType,
                                       @PositiveOrZero(message = "最小计费体积不得为负") BigDecimal minBillableVolumeCbm,
                                       @NotNull(message = "仓租分档不能为空") @Valid List<RentTierRequest> tiers) {
    }

    @PostMapping
    public ApiResponse<PricingPlan> create(@RequestHeader("X-Tenant-Id") Long tenantId,
                                           @RequestHeader(value = "Authorization", required = false) String authorization,
                                           @Valid @RequestBody CreatePlanRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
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
        return ApiResponse.ok(planService.createPlan(tenantId, plan, operator));
    }

    @GetMapping
    public ApiResponse<List<PricingPlan>> list(@RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(planService.listPlans(tenantId));
    }

    @GetMapping("/{id}")
    public ApiResponse<PricingPlan> get(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(planService.getPlan(tenantId, id));
    }

    public record UpdatePlanRequest(String name, BigDecimal fuelPct, Boolean clearFuelPct) {
    }

    /** 深挖三十四轮：方案本体更新（name/fuelPct，null 不变；已审核保持已审核）。 */
    @PostMapping("/{id}")
    public ApiResponse<PricingPlan> update(@RequestHeader("X-Tenant-Id") Long tenantId,
                                           @RequestHeader(value = "Authorization", required = false) String authorization,
                                           @PathVariable Long id, @Valid @RequestBody UpdatePlanRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(planService.updatePlan(tenantId, id, req.name(), req.fuelPct(),
                Boolean.TRUE.equals(req.clearFuelPct()), operator));
    }

    /** 深挖三十四轮：方案已挂载费用项回读（编辑页回填调整）。 */
    @GetMapping("/{id}/fee-items")
    public ApiResponse<List<PlanFeeItem>> feeItems(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                   @PathVariable Long id) {
        return ApiResponse.ok(planService.listFeeItems(tenantId, id));
    }

    /** 深挖三十四轮：方案摘除费用项（未挂载明示）。 */
    @DeleteMapping("/{id}/fee-items/{feeItemId}")
    public ApiResponse<PlanFeeItem> detachFeeItem(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @RequestHeader(value = "Authorization", required = false) String authorization,
                                                  @PathVariable Long id, @PathVariable Long feeItemId) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(planService.detachFeeItem(tenantId, id, feeItemId, operator));
    }

    @PostMapping("/{id}/approve")
    public ApiResponse<PricingPlan> approve(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(planService.approvePlan(tenantId, id, operator));
    }

    @PostMapping("/{id}/discard")
    public ApiResponse<PricingPlan> discard(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id,
                                            @RequestParam(defaultValue = "false") boolean confirmed) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(planService.discardPlan(tenantId, id, confirmed, operator));
    }

    @PostMapping("/{id}/validity")
    public ApiResponse<PricingPlan> updateValidity(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                   @RequestHeader(value = "Authorization", required = false) String authorization,
                                                   @PathVariable Long id,
                                                   @Valid @RequestBody UpdateValidityRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(planService.updateValidity(tenantId, id, req.validFrom(), req.validTo(),
                req.confirmed(), operator));
    }

    @PostMapping("/{id}/fee-items")
    public ApiResponse<PlanFeeItem> attachFeeItem(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @RequestHeader(value = "Authorization", required = false) String authorization,
                                                  @PathVariable Long id,
                                                  @Valid @RequestBody AttachFeeItemRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(planService.attachFeeItem(tenantId, id, req.feeItemId(), req.adjustmentType(),
                req.adjustmentValue(), req.adjustmentInput(), req.confirmed(), operator));
    }

    /** 调整换算预览（配置期明示）：前端在保存前调用展示「实际倍率 ×0.012」类文案。 */
    @PostMapping("/adjustment-preview")
    public ApiResponse<PricingPlanService.AdjustmentPreview> previewAdjustment(
            @RequestHeader("X-Tenant-Id") Long tenantId, @Valid @RequestBody PreviewAdjustmentRequest req) {
        return ApiResponse.ok(planService.previewAdjustment(req.unitPrice(), req.adjustmentType(),
                req.adjustmentValue(), req.adjustmentInput(), req.sampleQty()));
    }

    /**
     * 方案仓租表保存（TC-WP07-018）：整表替换该库存类型的档与费率；缺月不拦截保存，
     * 但在响应 missingMonthWarnings 中逐条明示（禁止静默 0，复刻修正口径）。
     */
    @PostMapping("/{id}/rent-tables")
    public ApiResponse<RentService.RentTableSaveResult> saveRentTable(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                      @RequestHeader(value = "Authorization", required = false) String authorization,
                                                                      @PathVariable Long id,
                                                                      @Valid @RequestBody SaveRentTableRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        List<RentService.TierInput> tiers = req.tiers().stream()
                .map(t -> new RentService.TierInput(t.fromAgeDays(), t.toAgeDays(), t.monthlyRates()))
                .toList();
        return ApiResponse.ok(rentService.saveRentTable(tenantId, id, req.inventoryType(),
                req.minBillableVolumeCbm(), tiers, operator));
    }

    /** 方案仓租表查询（TC-WP07-018~021 回读面）：未配置回 404 明示，不返回空壳。 */
    @GetMapping("/{id}/rent-tables")
    public ApiResponse<RentService.RentTableView> getRentTable(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                               @PathVariable Long id,
                                                               @RequestParam PlanRentTable.InventoryType inventoryType) {
        return ApiResponse.ok(rentService.getRentTable(tenantId, id, inventoryType));
    }

    /**
     * 方案挂载物流费（QA B6 缺口①）：一方案可挂多条、一渠道一条；同渠道他费与同一物流费
     * 重复挂载均由服务层明示拦截（400）。计算面按方案已挂载物流费遍历，此端点是其唯一 REST 入口。
     */
    @PostMapping("/{id}/freights")
    public ApiResponse<PlanFreight> attachFreight(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @RequestHeader(value = "Authorization", required = false) String authorization,
                                                  @PathVariable Long id,
                                                  @Valid @RequestBody AttachFreightRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(freightService.attachToPlan(tenantId, id, req.freightId(), operator));
    }

    /** 方案已挂载物流费清单（回读面）：方案不存在回 400 明示。 */
    @GetMapping("/{id}/freights")
    public ApiResponse<List<PlanFreight>> planFreights(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                       @PathVariable Long id) {
        return ApiResponse.ok(freightService.planFreights(tenantId, id));
    }

    /** 方案解绑物流费：未挂载回 400 明示，不静默成功；回执为被解绑的挂载行。 */
    @DeleteMapping("/{id}/freights/{freightId}")
    public ApiResponse<PlanFreight> detachFreight(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @RequestHeader(value = "Authorization", required = false) String authorization,
                                                  @PathVariable Long id, @PathVariable Long freightId) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(freightService.detachFromPlan(tenantId, id, freightId, operator));
    }

    /** 无生效方案客户清单（建方案时的客户下拉口径）。 */
    @GetMapping("/customers-without-active-plan")
    public ApiResponse<List<Customer>> customersWithoutActivePlan(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                  @RequestParam Long warehouseId,
                                                                  @RequestParam LocalDate onDate) {
        return ApiResponse.ok(planService.customersWithoutActivePlan(tenantId, warehouseId, onDate));
    }
}
