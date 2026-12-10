package com.fleexspace.platform.repo;

import com.fleexspace.platform.domain.AnnouncementAck;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AnnouncementAckRepository extends JpaRepository<AnnouncementAck, Long> {

    Optional<AnnouncementAck> findByTenantIdAndAnnouncementIdAndAccount(Long tenantId, Long announcementId,
                                                                          String account);

    /** 某账号已确认的全部公告留痕（弹窗待确认集 = 可见集 − 本集）。 */
    List<AnnouncementAck> findByTenantIdAndAccount(Long tenantId, String account);
}
