package com.fleexspace.masterdata.service;

import com.fleexspace.masterdata.repo.WorkTicketAttachmentRepository;
import com.fleexspace.platform.service.AttachmentCapacityContributor;
import org.springframework.stereotype.Component;

/**
 * 工单附件容量贡献者（深挖三十七轮）：工单附件与公告附件/充值凭证共用同一
 * 存储卷，READY+QUARANTINED size_bytes 并入租户容量水位（同凭证口径）。
 */
@Component
public class TicketAttachmentCapacityContributor implements AttachmentCapacityContributor {

    private final WorkTicketAttachmentRepository attachmentRepository;

    public TicketAttachmentCapacityContributor(WorkTicketAttachmentRepository attachmentRepository) {
        this.attachmentRepository = attachmentRepository;
    }

    @Override
    public String name() {
        return "ticket";
    }

    @Override
    public long usedBytes(Long tenantId) {
        return attachmentRepository.sumStoredBytesByTenantId(tenantId);
    }
}
