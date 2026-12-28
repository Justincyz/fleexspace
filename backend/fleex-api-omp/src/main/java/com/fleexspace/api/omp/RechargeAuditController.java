package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.billing.domain.RechargeOrder;
import com.fleexspace.billing.domain.RechargeVoucherAttachment;
import com.fleexspace.billing.service.RechargeService;
import com.fleexspace.billing.service.RechargeVoucherService;
import com.fleexspace.billing.service.VoucherRetentionService;
import com.fleexspace.common.api.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * OMP：充值审核（WP-09 服务层，WP-10 契约轮次落 REST）。线下登记 + OMP 审核口径：
 * 待审列表 → 审核前更正 / 通过（入账走 BalanceLedgerService 唯一入口）/ 驳回。
 */
@RestController
@RequestMapping("/api/omp/recharges")
public class RechargeAuditController {

    private final RechargeService rechargeService;
    private final RechargeVoucherService rechargeVoucherService;
    private final VoucherRetentionService voucherRetentionService;
    private final OmpActorResolver actorResolver;

    public RechargeAuditController(RechargeService rechargeService,
                                   RechargeVoucherService rechargeVoucherService,
                                   VoucherRetentionService voucherRetentionService,
                                   OmpActorResolver actorResolver) {
        this.rechargeService = rechargeService;
        this.rechargeVoucherService = rechargeVoucherService;
        this.voucherRetentionService = voucherRetentionService;
        this.actorResolver = actorResolver;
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
    public ApiResponse<RechargeOrder> correct(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id,
                                              @Valid @RequestBody CorrectRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(rechargeService.correctBeforeAudit(tenantId, id, req.amount(), req.serialNo(),
                operator));
    }

    @PostMapping("/{id}/approve")
    public ApiResponse<RechargeOrder> approve(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(rechargeService.approve(tenantId, id, operator));
    }

    @PostMapping("/{id}/reject")
    public ApiResponse<RechargeOrder> reject(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id,
                                             @Valid @RequestBody RejectRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(rechargeService.reject(tenantId, id, req.note(), operator));
    }

    /**
     * 凭证保留期手动清理请求（深挖三十三轮，§152 登记接续）：
     * retentionDays 须显式给出（1~36500，财务凭证年限不取隐藏默认）；
     * dryRun 省略默认 true（只报候选不删，真清须显式 false）。
     */
    public record VoucherRetentionCleanupRequest(
            @NotNull(message = "保留期天数不能为空")
            @Min(value = 1, message = "保留期天数至少 1 天")
            @Max(value = 36500, message = "保留期天数至多 36500 天")
            Long retentionDays,
            Boolean dryRun) {
    }

    public record VoucherRetentionCleanupView(boolean enabled, boolean dryRun,
                                              long retentionDays, long candidates,
                                              long removed, long removedBytes,
                                              long deleteFailures) {
    }

    /** OMP 凭证保留期手动清理（租户隔离，调用落审计）。 */
    @PostMapping("/voucher-retention/cleanup")
    public ApiResponse<VoucherRetentionCleanupView> cleanupVoucherRetention(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody VoucherRetentionCleanupRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        boolean dryRun = req.dryRun() == null || req.dryRun();
        VoucherRetentionService.Result r = voucherRetentionService.cleanupForTenant(
                tenantId, req.retentionDays(), dryRun, operator);
        return ApiResponse.ok(new VoucherRetentionCleanupView(r.enabled(), r.dryRun(),
                r.retentionDays(), r.candidates(), r.removed(), r.removedBytes(),
                r.deleteFailures()));
    }

    /** 充值凭证附件呈现（最小披露，storage_key 永不回前端）。 */
    public record VoucherDto(Long id, Long rechargeOrderId, String fileName, String extension,
                             String contentType, long sizeBytes, String status, String scanStatus,
                             boolean downloadable) {
        static VoucherDto of(RechargeVoucherAttachment att) {
            return new VoucherDto(att.getId(), att.getRechargeOrderId(), att.getFileName(),
                    att.getExtension(), att.getContentType(), att.getSizeBytes(),
                    att.getStatus().name(), att.getScanStatus().name(), att.isDownloadable());
        }
    }

    /** OMP 审核面凭证清单（深挖五轮）：隔离件呈现状态不可下载。 */
    @GetMapping("/{id}/voucher")
    public ApiResponse<List<VoucherDto>> vouchers(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @PathVariable Long id) {
        return ApiResponse.ok(rechargeVoucherService.listForOmp(tenantId, id)
                .stream().map(VoucherDto::of).toList());
    }

    /** OMP 审核面凭证容量汇总（深挖四十轮，与公告附件 summary 同形）。 */
    @GetMapping("/{id}/voucher/summary")
    public ApiResponse<RechargeVoucherService.Summary> voucherSummary(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(rechargeVoucherService.summaryForOmp(tenantId, id));
    }

    /** OMP 审核面凭证下载代理：仅 READY，隔离 404。 */
    @GetMapping("/{id}/voucher/{attachmentId}/download")
    public ResponseEntity<InputStreamResource> downloadVoucher(
            @RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id,
            @PathVariable Long attachmentId) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        RechargeVoucherService.Download download =
                rechargeVoucherService.downloadForOmp(tenantId, id, attachmentId, operator);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(download.fileName(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .contentType(MediaType.parseMediaType(
                        download.contentType() == null
                                ? MediaType.APPLICATION_OCTET_STREAM_VALUE
                                : download.contentType()))
                .contentLength(download.sizeBytes())
                .body(new InputStreamResource(download.body()));
    }
}
