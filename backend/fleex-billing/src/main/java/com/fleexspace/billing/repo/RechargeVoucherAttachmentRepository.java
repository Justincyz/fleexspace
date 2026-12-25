package com.fleexspace.billing.repo;

import com.fleexspace.billing.domain.RechargeVoucherAttachment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface RechargeVoucherAttachmentRepository
        extends JpaRepository<RechargeVoucherAttachment, Long> {

    List<RechargeVoucherAttachment> findByTenantIdAndRechargeOrderIdOrderByIdAsc(
            Long tenantId, Long rechargeOrderId);

    Optional<RechargeVoucherAttachment> findByTenantIdAndRechargeOrderIdAndId(
            Long tenantId, Long rechargeOrderId, Long id);

    long countByTenantIdAndRechargeOrderId(Long tenantId, Long rechargeOrderId);

    /**
     * 深挖二十五轮容量合并：凭证 READY+QUARANTINED size_bytes 合计
     * （显式状态集，为将来 REMOVED 态预留正确口径；同公告仓储形态）。
     */
    @Query("select coalesce(sum(a.sizeBytes), 0) from RechargeVoucherAttachment a "
            + "where a.tenantId = :tenantId and a.status in "
            + "(com.fleexspace.billing.domain.RechargeVoucherAttachment.Status.READY, "
            + "com.fleexspace.billing.domain.RechargeVoucherAttachment.Status.QUARANTINED)")
    long sumStoredBytesByTenantId(@org.springframework.data.repository.query.Param("tenantId")
                                  Long tenantId);

    /** 深挖二十三轮孤儿对账：凭证全部状态文件均保留，全局活引用键。 */
    @Query("select a.storageKey from RechargeVoucherAttachment a where a.storageKey is not null")
    List<String> findLiveStorageKeys();
}
