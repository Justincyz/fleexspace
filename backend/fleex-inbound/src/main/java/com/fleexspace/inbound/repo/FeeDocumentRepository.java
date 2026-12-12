package com.fleexspace.inbound.repo;

import com.fleexspace.inbound.domain.FeeDocument;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface FeeDocumentRepository extends JpaRepository<FeeDocument, Long> {

    Optional<FeeDocument> findByTenantIdAndId(Long tenantId, Long id);

    /** 通用费用记录关联单据存在性校验（D0003）。 */
    Optional<FeeDocument> findByTenantIdAndDocNo(Long tenantId, String docNo);

    List<FeeDocument> findByTenantIdAndSourceTypeAndSourceId(Long tenantId, FeeDocument.SourceType sourceType,
                                                             Long sourceId);

    Optional<FeeDocument> findByTenantIdAndSourceTypeAndSourceIdAndSourceRef(
            Long tenantId, FeeDocument.SourceType sourceType, Long sourceId, String sourceRef);

    /** 账单汇集候选（WP-09）：客户名下已计费、未出账的费用单（含日结仓租单）。 */
    List<FeeDocument> findByTenantIdAndCustomerIdAndStatusAndBillIdIsNullOrderByIdAsc(
            Long tenantId, Long customerId, FeeDocument.Status status);

    /** 账单内含费用单（汇集/废弃回滚/导出明细同源）。 */
    List<FeeDocument> findByTenantIdAndBillIdOrderByIdAsc(Long tenantId, Long billId);

    /** 客户费用单列表（WP-10 REST 查询入口：OMP 监管与 OMS 客户自查同源）。 */
    List<FeeDocument> findByTenantIdAndCustomerIdOrderByIdAsc(Long tenantId, Long customerId);
}
