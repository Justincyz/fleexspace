package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.AnnouncementAttachment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface AnnouncementAttachmentRepository extends JpaRepository<AnnouncementAttachment, Long> {

    /** 公告附件清单（排序号、id 升序）；状态过滤在服务层收口（OMP/OMS 口径不同）。 */
    List<AnnouncementAttachment> findByTenantIdAndAnnouncementIdOrderBySortOrderAscIdAsc(
            Long tenantId, Long announcementId);

    /** 列表页批量取附件，避免逐公告 N+1。 */
    List<AnnouncementAttachment> findByTenantIdAndAnnouncementIdInOrderBySortOrderAscIdAsc(
            Long tenantId, Collection<Long> announcementIds);

    Optional<AnnouncementAttachment> findByTenantIdAndAnnouncementIdAndId(
            Long tenantId, Long announcementId, Long id);

    long countByTenantIdAndAnnouncementIdAndStatusNot(
            Long tenantId, Long announcementId, AnnouncementAttachment.Status status);
}
