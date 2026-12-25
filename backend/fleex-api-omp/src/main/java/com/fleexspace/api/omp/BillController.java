package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.billing.domain.AsyncTask;
import com.fleexspace.billing.domain.Bill;
import com.fleexspace.billing.domain.GenericFeeRecord;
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
import java.time.LocalDate;
import java.util.List;

/**
 * OMP：账单全生命周期（WP-09 服务层，WP-10 契约轮次落 REST）。
 * 生成→审核→（OMS 确认）→核销；废弃回滚费用单。导出走任务中心异步执行器（WP-10）：
 * 请求提交到 fleex 任务线程池执行，响应携带最终任务记录（字段口径与 WP-09 同步版一致）。
 * 通用费用记录（D0003，契约 OMP v1.0.24）同链汇集：生成请求新增可选
 * genericFeeRecordIds（可与费用单混合、也可只含通用费用），候选与账单内
 * 记录各有只读面。
 */
@RestController
@RequestMapping("/api/omp/bills")
public class BillController {

    private final BillService billService;
    private final AsyncTaskExecutor taskExecutor;
    private final OmpActorResolver actorResolver;

    public BillController(BillService billService, AsyncTaskExecutor taskExecutor, OmpActorResolver actorResolver) {
        this.billService = billService;
        this.taskExecutor = taskExecutor;
        this.actorResolver = actorResolver;
    }

    /** generateDate 可选（契约 OMP v1.0.29）：省略 = 服务端当日，未来日拒绝。 */
    public record GenerateBillRequest(@NotNull(message = "客户不能为空") Long customerId,
                                      List<Long> feeDocIds, List<Long> genericFeeRecordIds,
                                      LocalDate generateDate) {
    }

    public record WriteOffRequest(@NotNull(message = "核销金额不能为空") BigDecimal amount) {
    }

    @GetMapping("/billable-documents")
    public ApiResponse<List<FeeDocument>> billableDocuments(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                            @RequestParam Long customerId) {
        return ApiResponse.ok(billService.billableDocuments(tenantId, customerId));
    }

    /** 可出账通用费用记录（D0003）：客户名下未出账记录，汇集候选与费用单并列。 */
    @GetMapping("/billable-generic-fee-records")
    public ApiResponse<List<GenericFeeRecord>> billableGenericFeeRecords(
            @RequestHeader("X-Tenant-Id") Long tenantId, @RequestParam Long customerId) {
        return ApiResponse.ok(billService.billableGenericFeeRecords(tenantId, customerId));
    }

    @PostMapping
    public ApiResponse<Bill> generate(@RequestHeader("X-Tenant-Id") Long tenantId,
                                      @RequestHeader(value = "Authorization", required = false) String authorization,
                                      @Valid @RequestBody GenerateBillRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(billService.generateBill(tenantId, req.customerId(), req.feeDocIds(),
                req.genericFeeRecordIds(), req.generateDate(), operator));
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

    /** 账单内含通用费用记录（D0003）。 */
    @GetMapping("/{id}/generic-fee-records")
    public ApiResponse<List<GenericFeeRecord>> genericFeeRecords(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                 @PathVariable Long id) {
        return ApiResponse.ok(billService.billGenericFeeRecords(tenantId, id));
    }

    @PostMapping("/{id}/audit")
    public ApiResponse<Bill> audit(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(billService.auditBill(tenantId, id, operator));
    }

    @PostMapping("/{id}/write-off")
    public ApiResponse<Bill> writeOff(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id,
                                      @Valid @RequestBody WriteOffRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(billService.writeOff(tenantId, id, req.amount(), operator));
    }

    @PostMapping("/{id}/discard")
    public ApiResponse<Bill> discard(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(billService.discardBill(tenantId, id, operator));
    }

    /** 账单导出：经任务中心异步执行器执行，响应为任务记录（SUCCESS 时含 fileName/fileContent）。 */
    @PostMapping("/{id}/export")
    public ApiResponse<AsyncTask> export(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        AsyncTask task = taskExecutor.submit(() -> billService.exportBill(tenantId, id, operator)).join();
        return ApiResponse.ok(task);
    }
}
