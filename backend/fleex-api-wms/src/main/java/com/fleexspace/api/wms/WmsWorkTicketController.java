package com.fleexspace.api.wms;

import com.fleexspace.api.wms.service.WmsActorResolver;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.domain.WorkTicket;
import com.fleexspace.masterdata.domain.WorkTicketAttachment;
import com.fleexspace.masterdata.service.WorkTicketAttachmentService;
import com.fleexspace.masterdata.service.WorkTicketService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * WMS 工单仓内处理（深挖三十六轮立项）：只见绑定本仓的工单（他仓 404），
 * 回复与状态流转（解决须结论）口径与 OMP 同源。
 */
@RestController
@RequestMapping("/api/wms/tickets")
public class WmsWorkTicketController {

    private final WorkTicketService ticketService;
    private final WorkTicketAttachmentService attachmentService;
    private final WmsActorResolver actorResolver;

    public WmsWorkTicketController(WorkTicketService ticketService,
                                   WorkTicketAttachmentService attachmentService,
                                   WmsActorResolver actorResolver) {
        this.ticketService = ticketService;
        this.attachmentService = attachmentService;
        this.actorResolver = actorResolver;
    }

    public record ReplyRequest(@NotBlank(message = "回复内容不能为空") String content) {
    }

    public record StatusRequest(WorkTicket.Status status, String resolution) {
    }

    @GetMapping
    public ApiResponse<WorkTicketService.TicketPage> list(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId,
            @RequestParam(required = false) WorkTicket.Status status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(ticketService.page(tenantId, status, null, warehouseId,
                null, page, size));
    }

    @GetMapping("/{id}")
    public ApiResponse<WorkTicketService.TicketDetail> detail(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId, @PathVariable Long id) {
        return ApiResponse.ok(ticketService.detailForWarehouse(tenantId, warehouseId, id));
    }

    @PostMapping("/{id}/replies")
    public ApiResponse<WorkTicket> reply(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam Long warehouseId, @PathVariable Long id,
            @Valid @RequestBody ReplyRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(ticketService.replyForWarehouse(tenantId, warehouseId, id,
                operator, req.content()));
    }

    @PostMapping("/{id}/status")
    public ApiResponse<WorkTicket> status(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam Long warehouseId, @PathVariable Long id,
            @Valid @RequestBody StatusRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        ticketService.detailForWarehouse(tenantId, warehouseId, id);
        return ApiResponse.ok(ticketService.transition(tenantId, id, req.status(),
                req.resolution(), "WMS", operator));
    }

    /** 工单附件上传（深挖三十七轮）：本仓非终态工单，同公告附件口径；他仓 404。 */
    @PostMapping(value = "/{id}/attachments",
            consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<WorkTicketAttachment> uploadAttachment(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam Long warehouseId, @PathVariable Long id,
            @org.springframework.web.bind.annotation.RequestPart("file")
            org.springframework.web.multipart.MultipartFile file) throws java.io.IOException {
        if (file == null || file.isEmpty()) {
            throw new com.fleexspace.common.error.BizException(
                    com.fleexspace.common.error.ErrorCode.VALIDATION_FAILED, "工单附件文件为空");
        }
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(attachmentService.upload(tenantId,
                WorkTicketAttachmentService.Scope.WMS, operator, warehouseId, id,
                file.getOriginalFilename(), file.getInputStream()));
    }

    @GetMapping("/{id}/attachments")
    public ApiResponse<java.util.List<WorkTicketAttachment>> attachments(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId, @PathVariable Long id) {
        return ApiResponse.ok(attachmentService.list(tenantId,
                WorkTicketAttachmentService.Scope.WMS, null, warehouseId, id));
    }

    /** 工单附件容量汇总（深挖三十八轮）：本仓定界，他仓 404。 */
    @GetMapping("/{id}/attachments/summary")
    public ApiResponse<WorkTicketAttachmentService.Summary> attachmentSummary(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId, @PathVariable Long id) {
        return ApiResponse.ok(attachmentService.summary(tenantId,
                WorkTicketAttachmentService.Scope.WMS, null, warehouseId, id));
    }

    /** 工单附件下载代理：本仓 + READY，他仓/隔离统一 404。 */
    @GetMapping("/{id}/attachments/{attachmentId}/download")
    public org.springframework.http.ResponseEntity<org.springframework.core.io.InputStreamResource>
    downloadAttachment(@RequestHeader("X-Tenant-Id") Long tenantId,
                       @RequestHeader(value = "Authorization", required = false)
                       String authorization,
                       @RequestParam Long warehouseId, @PathVariable Long id,
                       @PathVariable Long attachmentId) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return attachmentDownloadResponse(attachmentService.download(tenantId,
                WorkTicketAttachmentService.Scope.WMS, operator, warehouseId, id, attachmentId));
    }

    static org.springframework.http.ResponseEntity<org.springframework.core.io.InputStreamResource>
    attachmentDownloadResponse(WorkTicketAttachmentService.Download download) {
        org.springframework.http.ContentDisposition disposition =
                org.springframework.http.ContentDisposition.attachment()
                        .filename(download.fileName(), java.nio.charset.StandardCharsets.UTF_8)
                        .build();
        return org.springframework.http.ResponseEntity.ok()
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION,
                        disposition.toString())
                .header("X-Content-Type-Options", "nosniff")
                .header(org.springframework.http.HttpHeaders.CACHE_CONTROL, "private, no-store")
                .contentType(org.springframework.http.MediaType.parseMediaType(
                        download.contentType() == null
                                ? org.springframework.http.MediaType.APPLICATION_OCTET_STREAM_VALUE
                                : download.contentType()))
                .contentLength(download.sizeBytes())
                .body(new org.springframework.core.io.InputStreamResource(download.body()));
    }
}
