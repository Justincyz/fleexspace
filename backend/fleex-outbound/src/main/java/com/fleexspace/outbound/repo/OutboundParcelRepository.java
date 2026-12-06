package com.fleexspace.outbound.repo;

import com.fleexspace.outbound.domain.OutboundParcel;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface OutboundParcelRepository extends JpaRepository<OutboundParcel, Long> {

    List<OutboundParcel> findByTenantIdAndOutboundOrderIdOrderByParcelNo(Long tenantId, Long outboundOrderId);

    Optional<OutboundParcel> findByTenantIdAndOutboundOrderIdAndParcelNo(Long tenantId, Long outboundOrderId,
                                                                          int parcelNo);
}
