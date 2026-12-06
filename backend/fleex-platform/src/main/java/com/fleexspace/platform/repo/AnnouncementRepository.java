package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.Announcement;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AnnouncementRepository extends JpaRepository<Announcement, Long> {

    Optional<Announcement> findByTenantIdAndId(Long tenantId, Long id);

    List<Announcement> findByTenantIdAndStatusOrderByPublishedAtDesc(Long tenantId, Announcement.Status status);
}
