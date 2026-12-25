package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.billing.domain.RechargeOrder;
import com.fleexspace.billing.domain.RechargeVoucherAttachment;
import com.fleexspace.billing.service.RechargeService;
import com.fleexspace.billing.service.RechargeVoucherService;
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
    private final OmpActorResolver actorResolver;

    public RechargeAuditController(RechargeService rechargeService,
                                   RechargeVoucherService rechargeVoucherService, OmpActorResolver actorResolver) {
        this.rechargeService = rechargeService;
        this.rechargeVoucherService = rechargeVoucherService;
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
