package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.WorkTicketAttachment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface WorkTicketAttachmentRepository
        extends JpaRepository<WorkTicketAttachment, Long> {

    List<WorkTicketAttachment> findByTenantIdAndTicketIdOrderByIdAsc(Long tenantId, Long ticketId);

    Optional<WorkTicketAttachment> findByTenantIdAndTicketIdAndId(Long tenantId, Long ticketId,
                                                                   Long id);

    long countByTenantIdAndTicketId(Long tenantId, Long ticketId);

    /** 深挖三十七轮容量合并：工单附件 READY+QUARANTINED size_bytes 合计（同凭证口径）。 */
    @Query("select coalesce(sum(a.sizeBytes), 0) from WorkTicketAttachment a "
            + "where a.tenantId = :tenantId and a.status in "
            + "(com.fleexspace.masterdata.domain.WorkTicketAttachment.Status.READY, "
            + "com.fleexspace.masterdata.domain.WorkTicketAttachment.Status.QUARANTINED)")
    long sumStoredBytesByTenantId(@Param("tenantId") Long tenantId);

    /** 深挖三十七轮孤儿对账全局活引用键（同公告/凭证口径，不误删工单附件文件体）。 */
    @Query("select a.storageKey from WorkTicketAttachment a where a.storageKey is not null")
    List<String> findLiveStorageKeys();
}
