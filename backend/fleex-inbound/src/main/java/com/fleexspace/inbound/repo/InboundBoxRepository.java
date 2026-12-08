package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.InboundBox;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface InboundBoxRepository extends JpaRepository<InboundBox, Long> {

    Optional<InboundBox> findByTenantIdAndId(Long tenantId, Long id);

    List<InboundBox> findByTenantIdAndInboundOrderId(Long tenantId, Long inboundOrderId);

    List<InboundBox> findByTenantIdAndBoxMarkNo(Long tenantId, String boxMarkNo);

    /**
     * 箱型引用判定（TC-WP02-008）：入库箱自身无客户字段，客户归属经其入库单判定——
     * 该客户的入库单下只要有以此箱条码收货的入库箱即视为被引用。
     */
    @Query("select count(b) > 0 from InboundBox b, InboundOrder o "
            + "where b.inboundOrderId = o.id and b.tenantId = o.tenantId "
            + "and b.tenantId = :tenantId and o.customerId = :customerId and b.boxBarcode = :boxBarcode")
    boolean existsByTenantIdAndCustomerIdAndBoxBarcode(@Param("tenantId") Long tenantId,
                                                       @Param("customerId") Long customerId,
                                                       @Param("boxBarcode") String boxBarcode);
}
