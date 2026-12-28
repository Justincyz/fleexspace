package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.domain.WorkTicket;
import com.fleexspace.masterdata.domain.WorkTicketReply;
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
 * OMP 工单监管（深挖三十六轮立项）：全局订单工单页签数据源 + 代建/分派/
 * 回复/状态流转。状态机与落点口径见 WorkTicketService。
 */
@RestController
@RequestMapping("/api/omp/tickets")
public class OmpWorkTicketController {

    private final WorkTicketService ticketService;
    private final WorkTicketAttachmentService attachmentService;
    private final OmpActorResolver actorResolver;

    public OmpWorkTicketController(WorkTicketService ticketService,
                                   WorkTicketAttachmentService attachmentService,
                                   OmpActorResolver actorResolver) {
        this.ticketService = ticketService;
        this.attachmentService = attachmentService;
        this.actorResolver = actorResolver;
    }

    public record CreateTicketRequest(Long customerId, Long warehouseId,
                                      WorkTicket.Category category, WorkTicket.Priority priority,
                                      @NotBlank(message = "工单标题不能为空") String title,
                                      String description, String relatedDocNo) {
    }

    public record AssignRequest(@NotBlank(message = "分派处理人不能为空") String assignee) {
    }

    public record ReplyRequest(@NotBlank(message = "回复内容不能为空") String content) {
    }

    public record StatusRequest(WorkTicket.Status status, String resolution) {
    }

    @GetMapping
    public ApiResponse<WorkTicketService.TicketPage> list(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam(required = false) WorkTicket.Status status,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) Long warehouseId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(ticketService.page(tenantId, status, customerId, warehouseId,
                keyword, page, size));
    }

    @PostMapping
    public ApiResponse<WorkTicket> create(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody CreateTicketRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(ticketService.createByOperator(tenantId,
                new WorkTicketService.CreateCommand(req.customerId(), req.warehouseId(),
                        req.category(), req.priority(), req.title(), req.description(),
                        req.relatedDocNo()), operator));
    }

    @GetMapping("/{id}")
    public ApiResponse<WorkTicketService.TicketDetail> detail(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(ticketService.detail(tenantId, id));
    }

    @PostMapping("/{id}/assign")
    public ApiResponse<WorkTicket> assign(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id, @Valid @RequestBody AssignRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(ticketService.assign(tenantId, id, req.assignee(), operator));
    }

    @PostMapping("/{id}/replies")
    public ApiResponse<WorkTicket> reply(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id, @Valid @RequestBody ReplyRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(ticketService.reply(tenantId, id,
                WorkTicketReply.AuthorEnd.OMP, operator, req.content()));
    }

    @PostMapping("/{id}/status")
    public ApiResponse<WorkTicket> status(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id, @Valid @RequestBody StatusRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(ticketService.transition(tenantId, id, req.status(),
                req.resolution(), "OMP", operator));
    }

    /** 工单附件上传（深挖三十七轮）：监管面，非终态工单，同公告附件口径。 */
    @PostMapping(value = "/{id}/attachments",
            consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<WorkTicketAttachment> uploadAttachment(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id,
            @org.springframework.web.bind.annotation.RequestPart("file")
            org.springframework.web.multipart.MultipartFile file) throws java.io.IOException {
        if (file == null || file.isEmpty()) {
            throw new com.fleexspace.common.error.BizException(
                    com.fleexspace.common.error.ErrorCode.VALIDATION_FAILED, "工单附件文件为空");
        }
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(attachmentService.upload(tenantId,
                WorkTicketAttachmentService.Scope.OMP, operator, null, id,
                file.getOriginalFilename(), file.getInputStream()));
    }

    @GetMapping("/{id}/attachments")
    public ApiResponse<java.util.List<WorkTicketAttachment>> attachments(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(attachmentService.list(tenantId,
                WorkTicketAttachmentService.Scope.OMP, null, null, id));
    }

    /** 工单附件容量汇总（深挖三十八轮）：份数/总字节/上限/剩余，呈现不臆造。 */
    @GetMapping("/{id}/attachments/summary")
    public ApiResponse<WorkTicketAttachmentService.Summary> attachmentSummary(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(attachmentService.summary(tenantId,
                WorkTicketAttachmentService.Scope.OMP, null, null, id));
    }

    /** 工单附件下载代理：监管面 + READY，隔离 404。 */
    @GetMapping("/{id}/attachments/{attachmentId}/download")
    public org.springframework.http.ResponseEntity<org.springframework.core.io.InputStreamResource>
    downloadAttachment(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
                       @PathVariable Long attachmentId,
                       @RequestHeader(value = "Authorization", required = false)
                       String authorization) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return attachmentDownloadResponse(attachmentService.download(tenantId,
                WorkTicketAttachmentService.Scope.OMP, operator, null, id, attachmentId));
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
