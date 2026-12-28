package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.platform.domain.Announcement;
import com.fleexspace.platform.domain.AnnouncementAck;
import com.fleexspace.platform.domain.AnnouncementAttachment;
import com.fleexspace.platform.service.AnnouncementAttachmentService;
import com.fleexspace.platform.service.AnnouncementService;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * OMS：公告展示面（P0010 / 规格 §10.4，契约 OMS v1.0.22 新增；附件下载
 * v1.0.26 新增，Justin 2026-12-13 批准本地持久卷首发）。
 * 客户范围由账号归属决定（account 定客户，不接受自报 customerId，与 OMS 既有
 * 客户面同口径）；客户内全账号同见、不做角色过滤（P0010 拍板项 7）。
 * 三个展示面：公告区列表、弹窗待确认集、确认回写；附件下载每次按账号归属
 * 客户复检已发布 + 受众可见 + 附件 READY，废弃后立即失权，不可见统一 404
 * 不泄露存在性，后端鉴权代理流式回文件体（不暴露存储路径/公开直链）。
 * 回读视图只出展示字段（最小披露）；存量元数据附件标 downloadable=false，
 * 不伪造下载入口。
 */
@RestController
@RequestMapping("/api/oms/announcements")
public class OmsAnnouncementController {

    private final AnnouncementService announcementService;
    private final AnnouncementAttachmentService attachmentService;

    public OmsAnnouncementController(AnnouncementService announcementService,
                                     AnnouncementAttachmentService attachmentService) {
        this.announcementService = announcementService;
        this.attachmentService = attachmentService;
    }

    public record AttachmentDto(Long id, String fileName, String extension, String contentType,
                                long sizeBytes, String status, boolean downloadable) {

        static AttachmentDto of(AnnouncementAttachment att) {
            return new AttachmentDto(att.getId(), att.getFileName(), att.getExtension(),
                    att.getContentType(), att.getSizeBytes(), att.getStatus().name(),
                    att.isDownloadable());
        }
    }

    public record OmsAnnouncementView(Long id, String title, String contentHtml, boolean permanent,
                                      List<AttachmentDto> attachments, Instant publishedAt) {

        static OmsAnnouncementView of(Announcement a, List<AnnouncementAttachment> attachments) {
            return new OmsAnnouncementView(a.getId(), a.getTitle(), a.getContentHtml(), a.isPermanent(),
                    attachments.stream().map(AttachmentDto::of).toList(),
                    a.getPublishedAt());
        }
    }

    public record AckView(Long announcementId, String account, Instant confirmedAt) {
    }

    /** 公告区列表：本客户可见的已发布公告（发布时间倒序）。 */
    @GetMapping
    public ApiResponse<List<OmsAnnouncementView>> list(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                       @RequestParam String account) {
        return ApiResponse.ok(views(tenantId, announcementService.listVisibleForOms(tenantId, account)));
    }

    /** 弹窗待确认集：可见且本账号尚未确认的已发布公告（确认后不再出现于本集）。 */
    @GetMapping("/popup-pending")
    public ApiResponse<List<OmsAnnouncementView>> popupPending(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                               @RequestParam String account) {
        return ApiResponse.ok(views(tenantId, announcementService.listPopupPending(tenantId, account)));
    }

    /** 弹窗确认回写（「我知道了」）：账号维度落痕，重复确认幂等。 */
    @PostMapping("/{id}/ack")
    public ApiResponse<AckView> ack(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
                                    @RequestParam String account) {
        AnnouncementAck ack = announcementService.acknowledge(tenantId, account, id);
        return ApiResponse.ok(new AckView(ack.getAnnouncementId(), ack.getAccount(), ack.getConfirmedAt()));
    }

    /** 附件容量汇总（深挖三十九轮）：定界同下载，不可见统一 404。 */
    @GetMapping("/{id}/attachments/summary")
    public ApiResponse<AnnouncementAttachmentService.Summary> attachmentSummary(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
            @RequestParam String account) {
        return ApiResponse.ok(attachmentService.summaryForOms(tenantId, account, id));
    }

    /** 附件下载：后端鉴权代理，账号归属客户复检（已发布 + 受众可见 + READY）。 */
    @GetMapping("/{id}/attachments/{attachmentId}/download")
    public ResponseEntity<InputStreamResource> downloadAttachment(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
            @PathVariable Long attachmentId, @RequestParam String account) {
        AnnouncementAttachmentService.Download download =
                attachmentService.downloadForOms(tenantId, account, id, attachmentId);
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

    private List<OmsAnnouncementView> views(Long tenantId, List<Announcement> announcements) {
        Map<Long, List<AnnouncementAttachment>> attachments = attachmentService.listForOmsBatch(
                tenantId, announcements.stream().map(Announcement::getId).toList());
        return announcements.stream()
                .map(a -> OmsAnnouncementView.of(a, attachments.getOrDefault(a.getId(), List.of())))
                .toList();
    }
}
