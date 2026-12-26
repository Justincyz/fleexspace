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

    /**
     * 深挖二十三轮孤儿对账全局活引用键；三十二轮 REMOVED 排除——
     * 保留期清理删文件失败的残留按孤儿回收，缺文件不再误报。
     */
    @Query("select a.storageKey from RechargeVoucherAttachment a "
            + "where a.storageKey is not null and a.status <> "
            + "com.fleexspace.billing.domain.RechargeVoucherAttachment.Status.REMOVED")
    List<String> findLiveStorageKeys();

    /**
     * 深挖三十二轮保留期候选：终态充值单（APPROVED/REJECTED）下
     * READY/QUARANTINED 且上传时刻早于保留期界的凭证，id 升序限量。
     * 待审单凭证永不清理（审核举证中）。
     */
    @Query("select a from RechargeVoucherAttachment a, "
            + "com.fleexspace.billing.domain.RechargeOrder o "
            + "where o.id = a.rechargeOrderId and o.tenantId = a.tenantId "
            + "and o.status in (com.fleexspace.billing.domain.RechargeOrder.Status.APPROVED, "
            + "com.fleexspace.billing.domain.RechargeOrder.Status.REJECTED) "
            + "and a.status in (com.fleexspace.billing.domain.RechargeVoucherAttachment.Status.READY, "
            + "com.fleexspace.billing.domain.RechargeVoucherAttachment.Status.QUARANTINED) "
            + "and a.createdAt < :cutoff order by a.id asc")
    List<RechargeVoucherAttachment> findRetentionCandidates(
            @org.springframework.data.repository.query.Param("cutoff")
            java.time.Instant cutoff,
            org.springframework.data.domain.Pageable pageable);

    /**
     * 深挖三十三轮：OMP 手动清理面租户隔离候选（同终态/状态/时界口径，
     * 只扫本租户——手动面不得连坐他租户凭证）。
     */
    @Query("select a from RechargeVoucherAttachment a, "
            + "com.fleexspace.billing.domain.RechargeOrder o "
            + "where o.id = a.rechargeOrderId and o.tenantId = a.tenantId "
            + "and a.tenantId = :tenantId "
            + "and o.status in (com.fleexspace.billing.domain.RechargeOrder.Status.APPROVED, "
            + "com.fleexspace.billing.domain.RechargeOrder.Status.REJECTED) "
            + "and a.status in (com.fleexspace.billing.domain.RechargeVoucherAttachment.Status.READY, "
            + "com.fleexspace.billing.domain.RechargeVoucherAttachment.Status.QUARANTINED) "
            + "and a.createdAt < :cutoff order by a.id asc")
    List<RechargeVoucherAttachment> findRetentionCandidatesByTenant(
            @org.springframework.data.repository.query.Param("tenantId") Long tenantId,
            @org.springframework.data.repository.query.Param("cutoff")
            java.time.Instant cutoff,
            org.springframework.data.domain.Pageable pageable);

    /** 深挖三十二轮：清理逐条行锁复检（Locked 结尾纳入 refresh 切面）。 */
    @org.springframework.data.jpa.repository.Lock(
            jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from RechargeVoucherAttachment a where a.id = :id")
    Optional<RechargeVoucherAttachment> findByIdLocked(
            @org.springframework.data.repository.query.Param("id") Long id);
}
