package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.billing.domain.AsyncTask;
import com.fleexspace.billing.service.AsyncTaskExecutor;
import com.fleexspace.billing.service.FeeDocumentAdjustmentService;
import com.fleexspace.billing.service.FeeDocumentRecalculationService;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.service.FeeDocumentService;
import jakarta.validation.Valid;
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
import java.util.List;

/**
 * OMP：费用单查询 / 手动调整 / 重新计费（WP-09 服务层，WP-10 契约轮次落 REST）。
 * 手动调整后不可重新计费的口径在服务层拦截（失败任务记录原因明示）；重新计费经任务中心
 * 异步执行器执行，响应携带最终任务记录，失败原因逐字透传（如「未找到对应的方案」）。
 */
@RestController
@RequestMapping("/api/omp/fee-documents")
public class FeeDocumentController {

    private final FeeDocumentService feeDocumentService;
    private final FeeDocumentAdjustmentService adjustmentService;
    private final FeeDocumentRecalculationService recalculationService;
    private final AsyncTaskExecutor taskExecutor;
    private final OmpActorResolver actorResolver;

    public FeeDocumentController(FeeDocumentService feeDocumentService,
                                 FeeDocumentAdjustmentService adjustmentService,
                                 FeeDocumentRecalculationService recalculationService,
                                 AsyncTaskExecutor taskExecutor, OmpActorResolver actorResolver) {
        this.feeDocumentService = feeDocumentService;
        this.adjustmentService = adjustmentService;
        this.recalculationService = recalculationService;
        this.taskExecutor = taskExecutor;
        this.actorResolver = actorResolver;
    }

    public record AddAdjustmentRequest(Long feeItemId, @NotBlank(message = "费用名称不能为空") String name, @NotNull(message = "金额不能为空") BigDecimal amount) {
    }

    @GetMapping("/{id}")
    public ApiResponse<FeeDocument> get(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(feeDocumentService.getDocument(tenantId, id));
    }

    @GetMapping
    public ApiResponse<List<FeeDocument>> listForCustomer(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                          @RequestParam Long customerId) {
        return ApiResponse.ok(feeDocumentService.listForCustomer(tenantId, customerId));
    }

    @PostMapping("/{id}/adjustments")
    public ApiResponse<FeeDocumentAdjustmentService.AdjustmentResult> addAdjustment(
            @RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id,
            @Valid @RequestBody AddAdjustmentRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(adjustmentService.addAdjustment(tenantId, id, req.feeItemId(), req.name(),
                req.amount(), operator));
    }

    /** 重新计费：经任务中心异步执行器执行，响应为任务记录（失败时 failureReason 明示原因）。 */
    @PostMapping("/{id}/recalculate")
    public ApiResponse<AsyncTask> recalculate(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        AsyncTask task = taskExecutor.submit(() -> recalculationService.recalculate(tenantId, id, operator)).join();
        return ApiResponse.ok(task);
    }
}
