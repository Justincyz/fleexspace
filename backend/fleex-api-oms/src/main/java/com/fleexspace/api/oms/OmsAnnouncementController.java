package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.platform.domain.Announcement;
import com.fleexspace.platform.domain.AnnouncementAck;
import com.fleexspace.platform.service.AnnouncementService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * OMS：公告展示面（P0010 / 规格 §10.4，契约 OMS v1.0.22 新增）。
 * 客户范围由账号归属决定（account 定客户，不接受自报 customerId，与 OMS 既有
 * 客户面同口径）；客户内全账号同见、不做角色过滤（P0010 拍板项 7）。
 * 三个面：公告区列表（可见已发布公告，永久展示者常驻于此）、弹窗待确认集
 * （可见且本账号未确认者，登录弹窗一次）、确认回写（账号维度落痕，幂等）。
 * 草稿/已废弃/受众外公告一律不可见；确认回写对不可见公告回 404 不泄露存在性。
 * 回读视图只出展示字段（标题/正文/永久标记/附件元数据/发布时间），运营侧字段
 * （创建人等）不出客户面（最小披露，同 OMS 处置状态只读面先例）。
 */
@RestController
@RequestMapping("/api/oms/announcements")
public class OmsAnnouncementController {

    private final AnnouncementService announcementService;

    public OmsAnnouncementController(AnnouncementService announcementService) {
        this.announcementService = announcementService;
    }

    public record AttachmentDto(String fileName, String extension, long sizeBytes) {
    }

    public record OmsAnnouncementView(Long id, String title, String contentHtml, boolean permanent,
                                      List<AttachmentDto> attachments, Instant publishedAt) {

        static OmsAnnouncementView of(Announcement a, List<AnnouncementService.Attachment> attachments) {
            return new OmsAnnouncementView(a.getId(), a.getTitle(), a.getContentHtml(), a.isPermanent(),
                    attachments.stream()
                            .map(att -> new AttachmentDto(att.fileName(), att.extension(), att.sizeBytes()))
                            .toList(),
                    a.getPublishedAt());
        }
    }

    public record AckView(Long announcementId, String account, Instant confirmedAt) {
    }

    /** 公告区列表：本客户可见的已发布公告（发布时间倒序）。 */
    @GetMapping
    public ApiResponse<List<OmsAnnouncementView>> list(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                       @RequestParam String account) {
        return ApiResponse.ok(announcementService.listVisibleForOms(tenantId, account)
                .stream().map(this::view).toList());
    }

    /** 弹窗待确认集：可见且本账号尚未确认的已发布公告（确认后不再出现于本集）。 */
    @GetMapping("/popup-pending")
    public ApiResponse<List<OmsAnnouncementView>> popupPending(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                               @RequestParam String account) {
        return ApiResponse.ok(announcementService.listPopupPending(tenantId, account)
                .stream().map(this::view).toList());
    }

    /** 弹窗确认回写（「我知道了」）：账号维度落痕，重复确认幂等。 */
    @PostMapping("/{id}/ack")
    public ApiResponse<AckView> ack(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
                                    @RequestParam String account) {
        AnnouncementAck ack = announcementService.acknowledge(tenantId, account, id);
        return ApiResponse.ok(new AckView(ack.getAnnouncementId(), ack.getAccount(), ack.getConfirmedAt()));
    }

    private OmsAnnouncementView view(Announcement a) {
        return OmsAnnouncementView.of(a, announcementService.attachmentsOf(a));
    }
}
