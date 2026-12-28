package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.Announcement;
import com.fleexspace.platform.domain.AnnouncementAttachment;
import com.fleexspace.platform.service.AnnouncementAttachmentService;
import com.fleexspace.platform.service.AnnouncementService;
import com.fleexspace.platform.service.AttachmentCapacityService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.core.io.InputStreamResource;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * OMP：系统设置 · 公告设置（P0010 / 规格 §10.4，契约 OMP v1.0.22 新增；
 * 附件文件体通道 v1.0.26 新增，Justin 2026-12-13 批准本地持久卷首发）。
 * 权限树六节点（公告详情 OMP-7.2.1 / 搜索 7.2.2 / 编辑 7.2.3 / 发布 7.2.4 /
 * 废弃 7.2.5 / 新建 7.2.6）：附件上传/移除绑定编辑或新建、追溯下载绑定
 * 公告详情，服务端经 OmpActorResolver 真正校验（评估 §1.3 缺口收口）；
 * 公告本体操作人经 OmpActorResolver 取令牌员工账号落痕（深挖二十五轮，
 * legacy 无令牌回落 omp-admin，旧固定标识 omp-operator 退役）。
 * **公告无删除操作**——废弃即终态；附件移除仅草稿期（行留痕 REMOVED）。
 * 公告保存不再接收附件元数据（双写退役），附件走草稿子资源逐个上传。
 */
@RestController
@RequestMapping("/api/omp/announcements")
public class AnnouncementController {

    private final AnnouncementService announcementService;
    private final AnnouncementAttachmentService attachmentService;
    private final AttachmentCapacityService capacityService;
    private final CustomerService customerService;
    private final OmpActorResolver actorResolver;

    public AnnouncementController(AnnouncementService announcementService,
                                  AnnouncementAttachmentService attachmentService,
                                  AttachmentCapacityService capacityService,
                                  CustomerService customerService,
                                  OmpActorResolver actorResolver) {
        this.announcementService = announcementService;
        this.attachmentService = attachmentService;
        this.capacityService = capacityService;
        this.customerService = customerService;
        this.actorResolver = actorResolver;
    }

    public record AttachmentDto(Long id, String fileName, String extension, String contentType,
                                long sizeBytes, String status, String scanStatus,
                                boolean downloadable) {

        static AttachmentDto of(AnnouncementAttachment att) {
            return new AttachmentDto(att.getId(), att.getFileName(), att.getExtension(),
                    att.getContentType(), att.getSizeBytes(), att.getStatus().name(),
                    att.getScanStatus().name(), att.isDownloadable());
        }
    }

    public record AnnouncementView(Long id, String title, String contentHtml, String pushSystem,
                                   String audience, List<Long> targetCustomerIds, boolean permanent,
                                   List<AttachmentDto> attachments, String status, Instant publishedAt,
                                   String createdBy, Instant createdAt, Instant updatedAt) {

        static AnnouncementView of(Announcement a, List<AnnouncementAttachment> attachments) {
            return new AnnouncementView(a.getId(), a.getTitle(), a.getContentHtml(), a.getPushSystem(),
                    a.getAudience().name(),
                    a.getTargetCustomerIds().stream().sorted().toList(),
                    a.isPermanent(),
                    attachments.stream().map(AttachmentDto::of).toList(),
                    a.getStatus().name(), a.getPublishedAt(), a.getCreatedBy(),
                    a.getCreatedAt(), a.getUpdatedAt());
        }
    }

    public record SaveAnnouncementRequest(
            @NotBlank(message = "公告名称不能为空") String title,
            @NotBlank(message = "公告正文不能为空") String contentHtml,
            Announcement.Audience audience, Set<Long> targetCustomerIds, Boolean permanent) {
    }

    /** 公告搜索（列表）：状态 / 名称 / 创建时间窗筛选（批次X §二实测口径）。 */
    @GetMapping
    public ApiResponse<List<AnnouncementView>> list(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam(required = false) Announcement.Status status,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant createdFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant createdTo) {
        List<Announcement> announcements = announcementService.listForOmp(
                tenantId, status, keyword, createdFrom, createdTo);
        Map<Long, List<AnnouncementAttachment>> attachments = attachmentService.listForOmpBatch(
                tenantId, announcements.stream().map(Announcement::getId).toList());
        return ApiResponse.ok(announcements.stream()
                .map(a -> AnnouncementView.of(a, attachments.getOrDefault(a.getId(), List.of())))
                .toList());
    }

    /** 附件卷租户容量水位（D0014）：已用/阈值/告警水位/等级，公告详情权限。 */
    @GetMapping("/attachment-capacity")
    public ApiResponse<AttachmentCapacityService.CapacityStatus> attachmentCapacity(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        OmpActorResolver.Actor actor = actorResolver.resolve(tenantId, authorization);
        actor.require(actor.covers("OMP-7.2.1"), "无公告详情权限，不可查看附件容量");
        return ApiResponse.ok(capacityService.status(tenantId));
    }

    /** 附件卷容量巡检（手动触发与调度同口径）：达 80% 水位落审计告警去重。 */
    @PostMapping("/attachment-capacity/patrol")
    public ApiResponse<AttachmentCapacityService.PatrolResult> attachmentCapacityPatrol(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        OmpActorResolver.Actor actor = actorResolver.resolve(tenantId, authorization);
        actor.require(actor.covers("OMP-7.2.3") || actor.covers("OMP-7.2.6"),
                "无公告编辑/新建权限，不可巡检附件容量");
        return ApiResponse.ok(capacityService.patrol(tenantId, actor.account()));
    }

    @GetMapping("/{id}")
    public ApiResponse<AnnouncementView> get(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(view(tenantId, announcementService.get(tenantId, id)));
    }

    @PostMapping
    public ApiResponse<AnnouncementView> create(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @RequestHeader(value = "Authorization", required = false) String authorization,
                                                @Valid @RequestBody SaveAnnouncementRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(view(tenantId,
                announcementService.create(tenantId, toCommand(tenantId, req), operator)));
    }

    /** 编辑：仅草稿可改，已发布/已废弃的拦截原文由服务层回示。 */
    @PutMapping("/{id}")
    public ApiResponse<AnnouncementView> update(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @RequestHeader(value = "Authorization", required = false) String authorization,
                                                @PathVariable Long id,
                                                @Valid @RequestBody SaveAnnouncementRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(view(tenantId,
                announcementService.update(tenantId, id, toCommand(tenantId, req), operator)));
    }

    @PostMapping("/{id}/publish")
    public ApiResponse<AnnouncementView> publish(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                 @RequestHeader(value = "Authorization", required = false) String authorization,
                                                 @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(view(tenantId, announcementService.publish(tenantId, id, operator)));
    }

    @PostMapping("/{id}/discard")
    public ApiResponse<AnnouncementView> discard(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                 @RequestHeader(value = "Authorization", required = false) String authorization,
                                                 @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(view(tenantId, announcementService.discard(tenantId, id, operator)));
    }

    // ---------- 附件子资源（草稿上传/移除、追溯下载） ----------

    /** 草稿附件上传（multipart 单文件）：流式接收、实际字节与内容校验、扫描落状态。 */
    @PostMapping(value = "/{id}/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<AttachmentDto> uploadAttachment(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id,
            @RequestPart("file") MultipartFile file) throws IOException {
        OmpActorResolver.Actor actor = actorResolver.resolve(tenantId, authorization);
        actor.require(actor.covers("OMP-7.2.3") || actor.covers("OMP-7.2.6"),
                "无公告编辑/新建权限，不可上传附件");
        if (file == null || file.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "附件文件为空");
        }
        AnnouncementAttachment saved = attachmentService.upload(
                tenantId, id, file.getOriginalFilename(), file.getInputStream(), actor.account());
        return ApiResponse.ok(AttachmentDto.of(saved));
    }

    /** 附件容量汇总（深挖三十九轮，与工单附件 summary 同形）：count/总字节/上限/剩余。 */
    @GetMapping("/{id}/attachments/summary")
    public ApiResponse<AnnouncementAttachmentService.Summary> attachmentSummary(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id) {
        OmpActorResolver.Actor actor = actorResolver.resolve(tenantId, authorization);
        actor.require(actor.covers("OMP-7.2.1"), "无公告详情权限，不可查看附件汇总");
        return ApiResponse.ok(attachmentService.summaryForOmp(tenantId, id));
    }

    /** 草稿附件移除：行留痕 REMOVED + 文件体删除；已发布/已废弃不可移除。 */
    @DeleteMapping("/{id}/attachments/{attachmentId}")
    public ApiResponse<AttachmentDto> removeAttachment(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id, @PathVariable Long attachmentId) {
        OmpActorResolver.Actor actor = actorResolver.resolve(tenantId, authorization);
        actor.require(actor.covers("OMP-7.2.3") || actor.covers("OMP-7.2.6"),
                "无公告编辑/新建权限，不可移除附件");
        return ApiResponse.ok(AttachmentDto.of(
                attachmentService.remove(tenantId, id, attachmentId, actor.account())));
    }

    /** OMP 追溯下载：草稿/已发布/已废弃均可（公告详情权限），后端鉴权代理流式回文件体。 */
    @GetMapping("/{id}/attachments/{attachmentId}/download")
    public ResponseEntity<InputStreamResource> downloadAttachment(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id, @PathVariable Long attachmentId) {
        OmpActorResolver.Actor actor = actorResolver.resolve(tenantId, authorization);
        actor.require(actor.covers("OMP-7.2.1"), "无公告详情权限，不可下载附件");
        AnnouncementAttachmentService.Download download =
                attachmentService.downloadForOmp(tenantId, id, attachmentId, actor.account());
        return downloadResponse(download);
    }

    static ResponseEntity<InputStreamResource> downloadResponse(
            AnnouncementAttachmentService.Download download) {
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

    private AnnouncementView view(Long tenantId, Announcement a) {
        return AnnouncementView.of(a, attachmentService.listForOmp(tenantId, a.getId()));
    }

    private AnnouncementService.SaveCommand toCommand(Long tenantId, SaveAnnouncementRequest req) {
        if (req.targetCustomerIds() != null) {
            // 指定客户目标集取自客户主数据：逐个校验存在性，不存在回 404「客户不存在」（CustomerService 原文）
            req.targetCustomerIds().forEach(cid -> customerService.getCustomer(tenantId, cid));
        }
        return new AnnouncementService.SaveCommand(req.title(), req.contentHtml(), req.audience(),
                req.targetCustomerIds(), Boolean.TRUE.equals(req.permanent()));
    }
}
