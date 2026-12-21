package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.RechargeVoucherAttachment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RechargeVoucherAttachmentRepository
        extends JpaRepository<RechargeVoucherAttachment, Long> {

    List<RechargeVoucherAttachment> findByTenantIdAndRechargeOrderIdOrderByIdAsc(
            Long tenantId, Long rechargeOrderId);

    Optional<RechargeVoucherAttachment> findByTenantIdAndRechargeOrderIdAndId(
            Long tenantId, Long rechargeOrderId, Long id);

    long countByTenantIdAndRechargeOrderId(Long tenantId, Long rechargeOrderId);
}
