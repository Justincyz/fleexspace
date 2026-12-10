package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.Announcement;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AnnouncementRepository extends JpaRepository<Announcement, Long> {

    Optional<Announcement> findByTenantIdAndId(Long tenantId, Long id);

    List<Announcement> findByTenantIdAndStatusOrderByPublishedAtDesc(Long tenantId, Announcement.Status status);

    /** OMP 公告设置列表基集：租户内全量、创建时间倒序（筛选在服务层收口，同汇率搜索先例）。 */
    List<Announcement> findByTenantIdOrderByCreatedAtDesc(Long tenantId);
}
