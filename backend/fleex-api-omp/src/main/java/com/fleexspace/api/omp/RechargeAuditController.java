package com.fleexspace.api.omp;

import com.fleexspace.billing.domain.RechargeOrder;
import com.fleexspace.billing.service.RechargeService;
import com.fleexspace.common.api.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;

/**
 * OMP：充值审核（WP-09 服务层，WP-10 契约轮次落 REST）。线下登记 + OMP 审核口径：
 * 待审列表 → 审核前更正 / 通过（入账走 BalanceLedgerService 唯一入口）/ 驳回。
 */
@RestController
@RequestMapping("/api/omp/recharges")
public class RechargeAuditController {

    private final RechargeService rechargeService;

    public RechargeAuditController(RechargeService rechargeService) {
        this.rechargeService = rechargeService;
    }

    public record CorrectRequest(@NotNull(message = "修正金额不能为空") BigDecimal amount, String serialNo) {
    }

    public record RejectRequest(String note) {
    }

    @GetMapping("/pending")
    public ApiResponse<List<RechargeOrder>> pending(@RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(rechargeService.listPending(tenantId));
    }

    @PostMapping("/{id}/correct")
    public ApiResponse<RechargeOrder> correct(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
                                              @Valid @RequestBody CorrectRequest req) {
        return ApiResponse.ok(rechargeService.correctBeforeAudit(tenantId, id, req.amount(), req.serialNo(),
                "omp-admin"));
    }

    @PostMapping("/{id}/approve")
    public ApiResponse<RechargeOrder> approve(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(rechargeService.approve(tenantId, id, "omp-admin"));
    }

    @PostMapping("/{id}/reject")
    public ApiResponse<RechargeOrder> reject(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
                                             @Valid @RequestBody RejectRequest req) {
        return ApiResponse.ok(rechargeService.reject(tenantId, id, req.note(), "omp-admin"));
    }
}
