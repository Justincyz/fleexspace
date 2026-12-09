package com.fleexspace.api.omp;

import com.fleexspace.billing.domain.AsyncTask;
import com.fleexspace.billing.domain.Bill;
import com.fleexspace.billing.service.AsyncTaskExecutor;
import com.fleexspace.billing.service.BillService;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inbound.domain.FeeDocument;
import jakarta.validation.Valid;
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
 * OMP：账单全生命周期（WP-09 服务层，WP-10 契约轮次落 REST）。
 * 生成→审核→（OMS 确认）→核销；废弃回滚费用单。导出走任务中心异步执行器（WP-10）：
 * 请求提交到 fleex 任务线程池执行，响应携带最终任务记录（字段口径与 WP-09 同步版一致）。
 */
@RestController
@RequestMapping("/api/omp/bills")
public class BillController {

    private final BillService billService;
    private final AsyncTaskExecutor taskExecutor;

    public BillController(BillService billService, AsyncTaskExecutor taskExecutor) {
        this.billService = billService;
        this.taskExecutor = taskExecutor;
    }

    public record GenerateBillRequest(@NotNull(message = "客户不能为空") Long customerId, @NotNull(message = "费用单不能为空") List<Long> feeDocIds) {
    }

    public record WriteOffRequest(@NotNull(message = "核销金额不能为空") BigDecimal amount) {
    }

    @GetMapping("/billable-documents")
    public ApiResponse<List<FeeDocument>> billableDocuments(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                            @RequestParam Long customerId) {
        return ApiResponse.ok(billService.billableDocuments(tenantId, customerId));
    }

    @PostMapping
    public ApiResponse<Bill> generate(@RequestHeader("X-Tenant-Id") Long tenantId,
                                      @Valid @RequestBody GenerateBillRequest req) {
        return ApiResponse.ok(billService.generateBill(tenantId, req.customerId(), req.feeDocIds(), "omp-admin"));
    }

    @GetMapping
    public ApiResponse<List<Bill>> list(@RequestHeader("X-Tenant-Id") Long tenantId,
                                        @RequestParam Long customerId) {
        return ApiResponse.ok(billService.listForOmp(tenantId, customerId));
    }

    @GetMapping("/{id}")
    public ApiResponse<Bill> get(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(billService.getBill(tenantId, id));
    }

    @GetMapping("/{id}/documents")
    public ApiResponse<List<FeeDocument>> documents(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                    @PathVariable Long id) {
        return ApiResponse.ok(billService.billDocuments(tenantId, id));
    }

    @PostMapping("/{id}/audit")
    public ApiResponse<Bill> audit(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(billService.auditBill(tenantId, id, "omp-admin"));
    }

    @PostMapping("/{id}/write-off")
    public ApiResponse<Bill> writeOff(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
                                      @Valid @RequestBody WriteOffRequest req) {
        return ApiResponse.ok(billService.writeOff(tenantId, id, req.amount(), "omp-admin"));
    }

    @PostMapping("/{id}/discard")
    public ApiResponse<Bill> discard(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(billService.discardBill(tenantId, id, "omp-admin"));
    }

    /** 账单导出：经任务中心异步执行器执行，响应为任务记录（SUCCESS 时含 fileName/fileContent）。 */
    @PostMapping("/{id}/export")
    public ApiResponse<AsyncTask> export(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        AsyncTask task = taskExecutor.submit(() -> billService.exportBill(tenantId, id, "omp-admin")).join();
        return ApiResponse.ok(task);
    }
}
