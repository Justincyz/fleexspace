package com.fleexspace.api.omp;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.Announcement;
import com.fleexspace.platform.service.AnnouncementService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * OMP：系统设置 · 公告设置（P0010 / 规格 §10.4，契约 OMP v1.0.22 新增）。
 * 权限树六节点（公告详情 / 搜索 / 编辑 / 发布 / 废弃 / 新建）一一对应本面六个操作；
 * **无删除操作**——公告不设物理删除，废弃即终态（P0010 拍板项 4）。已发布公告的
 * 编辑在服务层拦截（拍板项 5：改内容走废弃 + 新建）。推送系统固定 oms（由页签
 * 决定、不可改），入参不设该字段。指定客户的目标集存在性在本层经 CustomerService
 * 校验（客户不存在回 404 原文），受众语义校验在 AnnouncementService。
 * 附件只收元数据（文件名/扩展名/大小），文件本体上传与存储不在本包范围。
 * 操作人沿本仓 REST 层过渡口径以固定标识落痕（与 WarningRuleController 同款）。
 */
@RestController
@RequestMapping("/api/omp/announcements")
public class AnnouncementController {

    private static final String OPERATOR = "omp-operator";

    private final AnnouncementService announcementService;
    private final CustomerService customerService;

    public AnnouncementController(AnnouncementService announcementService, CustomerService customerService) {
        this.announcementService = announcementService;
        this.customerService = customerService;
    }

    public record AttachmentDto(String fileName, String extension, Long sizeBytes) {
    }

    public record AnnouncementView(Long id, String title, String contentHtml, String pushSystem,
                                   String audience, List<Long> targetCustomerIds, boolean permanent,
                                   List<AttachmentDto> attachments, String status, Instant publishedAt,
                                   String createdBy, Instant createdAt, Instant updatedAt) {

        static AnnouncementView of(Announcement a, List<AnnouncementService.Attachment> attachments) {
            return new AnnouncementView(a.getId(), a.getTitle(), a.getContentHtml(), a.getPushSystem(),
                    a.getAudience().name(),
                    a.getTargetCustomerIds().stream().sorted().toList(),
                    a.isPermanent(),
                    attachments.stream()
                            .map(att -> new AttachmentDto(att.fileName(), att.extension(), att.sizeBytes()))
                            .toList(),
                    a.getStatus().name(), a.getPublishedAt(), a.getCreatedBy(),
                    a.getCreatedAt(), a.getUpdatedAt());
        }
    }

    public record SaveAnnouncementRequest(
            @NotBlank(message = "公告名称不能为空") String title,
            @NotBlank(message = "公告正文不能为空") String contentHtml,
            Announcement.Audience audience, Set<Long> targetCustomerIds, Boolean permanent,
            List<AttachmentDto> attachments) {
    }

    /** 公告搜索（列表）：状态 / 名称 / 创建时间窗筛选（批次X §二实测口径）。 */
    @GetMapping
    public ApiResponse<List<AnnouncementView>> list(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam(required = false) Announcement.Status status,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant createdFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant createdTo) {
        return ApiResponse.ok(announcementService.listForOmp(tenantId, status, keyword, createdFrom, createdTo)
                .stream().map(this::view).toList());
    }

    @GetMapping("/{id}")
    public ApiResponse<AnnouncementView> get(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(view(announcementService.get(tenantId, id)));
    }

    @PostMapping
    public ApiResponse<AnnouncementView> create(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @Valid @RequestBody SaveAnnouncementRequest req) {
        return ApiResponse.ok(view(announcementService.create(tenantId, toCommand(tenantId, req), OPERATOR)));
    }

    /** 编辑：仅草稿可改，已发布/已废弃的拦截原文由服务层回示。 */
    @PutMapping("/{id}")
    public ApiResponse<AnnouncementView> update(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @PathVariable Long id,
                                                @Valid @RequestBody SaveAnnouncementRequest req) {
        return ApiResponse.ok(view(announcementService.update(tenantId, id, toCommand(tenantId, req), OPERATOR)));
    }

    @PostMapping("/{id}/publish")
    public ApiResponse<AnnouncementView> publish(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                 @PathVariable Long id) {
        return ApiResponse.ok(view(announcementService.publish(tenantId, id, OPERATOR)));
    }

    @PostMapping("/{id}/discard")
    public ApiResponse<AnnouncementView> discard(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                 @PathVariable Long id) {
        return ApiResponse.ok(view(announcementService.discard(tenantId, id, OPERATOR)));
    }

    private AnnouncementView view(Announcement a) {
        return AnnouncementView.of(a, announcementService.attachmentsOf(a));
    }

    private AnnouncementService.SaveCommand toCommand(Long tenantId, SaveAnnouncementRequest req) {
        if (req.targetCustomerIds() != null) {
            // 指定客户目标集取自客户主数据：逐个校验存在性，不存在回 404「客户不存在」（CustomerService 原文）
            req.targetCustomerIds().forEach(cid -> customerService.getCustomer(tenantId, cid));
        }
        List<AnnouncementService.Attachment> attachments = req.attachments() == null ? List.of()
                : req.attachments().stream()
                        .map(att -> new AnnouncementService.Attachment(att.fileName(), att.extension(),
                                att.sizeBytes() == null ? 0L : att.sizeBytes()))
                        .toList();
        return new AnnouncementService.SaveCommand(req.title(), req.contentHtml(), req.audience(),
                req.targetCustomerIds(), Boolean.TRUE.equals(req.permanent()), attachments);
    }
}
