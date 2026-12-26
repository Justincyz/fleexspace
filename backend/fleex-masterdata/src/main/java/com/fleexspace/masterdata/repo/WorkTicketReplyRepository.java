package com.fleexspace.masterdata.repo;

import com.fleexspace.masterdata.domain.WorkTicketReply;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface WorkTicketReplyRepository extends JpaRepository<WorkTicketReply, Long> {
    List<WorkTicketReply> findByTenantIdAndTicketIdOrderByIdAsc(Long tenantId, Long ticketId);
}
