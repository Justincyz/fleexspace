package com.fleexspace.api.oms;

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
 * OMS 工单（深挖三十六轮立项）：客户建单/查单/回复/确认关闭，账号定归属
 * 客户、不接受自报 customerId，他人单 404（与退件面 §55 同口径）。
 */
@RestController
@RequestMapping("/api/oms/tickets")
public class OmsWorkTicketController {

    private final WorkTicketService ticketService;
    private final WorkTicketAttachmentService attachmentService;

    public OmsWorkTicketController(WorkTicketService ticketService,
                                   WorkTicketAttachmentService attachmentService) {
        this.ticketService = ticketService;
        this.attachmentService = attachmentService;
    }

    public record CreateTicketRequest(Long warehouseId, WorkTicket.Category category,
                                      WorkTicket.Priority priority,
                                      @NotBlank(message = "工单标题不能为空") String title,
                                      String description, String relatedDocNo) {
    }

    public record ReplyRequest(@NotBlank(message = "回复内容不能为空") String content) {
    }

    @PostMapping
    public ApiResponse<WorkTicket> create(@RequestHeader("X-Tenant-Id") Long tenantId,
                                          @RequestParam String account,
                                          @Valid @RequestBody CreateTicketRequest req) {
        return ApiResponse.ok(ticketService.createForCustomer(tenantId, account,
                new WorkTicketService.CreateCommand(null, req.warehouseId(), req.category(),
                        req.priority(), req.title(), req.description(), req.relatedDocNo())));
    }

    @GetMapping
    public ApiResponse<WorkTicketService.TicketPage> list(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam String account,
            @RequestParam(required = false) WorkTicket.Status status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(ticketService.pageForCustomer(tenantId, account, status, page, size));
    }

    @GetMapping("/{id}")
    public ApiResponse<WorkTicketService.TicketDetail> detail(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam String account, @PathVariable Long id) {
        return ApiResponse.ok(ticketService.detailForCustomer(tenantId, account, id));
    }

    @PostMapping("/{id}/replies")
    public ApiResponse<WorkTicket> reply(@RequestHeader("X-Tenant-Id") Long tenantId,
                                         @RequestParam String account, @PathVariable Long id,
                                         @Valid @RequestBody ReplyRequest req) {
        return ApiResponse.ok(ticketService.replyForCustomer(tenantId, account, id, req.content()));
    }

    public record RatingRequest(Integer score, String comment) {
    }

    /** 满意度评价（深挖三十七轮）：已解决/已关闭工单一次评价 1~5 分，定版不可改。 */
    @PostMapping("/{id}/rating")
    public ApiResponse<WorkTicket> rating(@RequestHeader("X-Tenant-Id") Long tenantId,
                                          @RequestParam String account, @PathVariable Long id,
                                          @Valid @RequestBody RatingRequest req) {
        return ApiResponse.ok(ticketService.rateForCustomer(tenantId, account, id,
                req.score(), req.comment()));
    }

    /** 工单附件上传（深挖三十七轮，同公告附件口径）：本客户非终态工单，multipart
     * 单文件流式 ≤10MB + 文件头校验 + ClamAV fail-closed；他客户单 404。单单最多 10 份。 */
    @PostMapping(value = "/{id}/attachments",
            consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<WorkTicketAttachment> uploadAttachment(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
            @RequestParam String account,
            @org.springframework.web.bind.annotation.RequestPart("file")
            org.springframework.web.multipart.MultipartFile file) throws java.io.IOException {
        if (file == null || file.isEmpty()) {
            throw new com.fleexspace.common.error.BizException(
                    com.fleexspace.common.error.ErrorCode.VALIDATION_FAILED, "工单附件文件为空");
        }
        return ApiResponse.ok(attachmentService.upload(tenantId,
                WorkTicketAttachmentService.Scope.OMS, account, null, id,
                file.getOriginalFilename(), file.getInputStream()));
    }

    @GetMapping("/{id}/attachments")
    public ApiResponse<java.util.List<WorkTicketAttachment>> attachments(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
            @RequestParam String account) {
        return ApiResponse.ok(attachmentService.list(tenantId,
                WorkTicketAttachmentService.Scope.OMS, account, null, id));
    }

    /** 工单附件容量汇总（深挖三十八轮）：本客户定界，他客户 404。 */
    @GetMapping("/{id}/attachments/summary")
    public ApiResponse<WorkTicketAttachmentService.Summary> attachmentSummary(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
            @RequestParam String account) {
        return ApiResponse.ok(attachmentService.summary(tenantId,
                WorkTicketAttachmentService.Scope.OMS, account, null, id));
    }

    /** 工单附件下载代理：本客户 + READY，他客户/隔离统一 404。 */
    @GetMapping("/{id}/attachments/{attachmentId}/download")
    public org.springframework.http.ResponseEntity<org.springframework.core.io.InputStreamResource>
    downloadAttachment(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
                       @PathVariable Long attachmentId, @RequestParam String account) {
        return attachmentDownloadResponse(attachmentService.download(tenantId,
                WorkTicketAttachmentService.Scope.OMS, account, null, id, attachmentId));
    }

    @PostMapping("/{id}/close")
    public ApiResponse<WorkTicket> close(@RequestHeader("X-Tenant-Id") Long tenantId,
                                         @RequestParam String account, @PathVariable Long id) {
        return ApiResponse.ok(ticketService.closeForCustomer(tenantId, account, id));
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
