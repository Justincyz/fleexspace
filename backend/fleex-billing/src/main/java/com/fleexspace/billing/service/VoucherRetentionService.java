package com.fleexspace.billing.service;

import com.fleexspace.billing.domain.RechargeVoucherAttachment;
import com.fleexspace.billing.repo.RechargeVoucherAttachmentRepository;
import com.fleexspace.platform.service.AuditService;
import com.fleexspace.platform.service.attachment.AnnouncementAttachmentStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * 充值凭证保留期清理（深挖三十二轮，§148「凭证 REMOVED/保留期」登记
 * 落地）：终态充值单（APPROVED/REJECTED）凭证上传超保留期后标
 * REMOVED + 删文件体，行留痕（removed_at/removed_by，storage_key
 * 保留举证），容量水位随之释放（贡献者只计 READY+QUARANTINED）。
 *
 * <p>安全口径同附件孤儿对账：保留期默认 0 = 关闭（机制先行、数值
 * 待 Justin 定，财务凭证不擅自定年限）、dry-run 默认开（只报候选
 * 不删，env 关后才真清）、单轮上限、逐条短事务行锁复检（状态仍
 * READY/QUARANTINED 才清，防与下载/审核并发误清）、先落 REMOVED
 * 提交再删文件（删失败残留由孤儿对账回收，REMOVED 已排除活引用
 * 集）、聚合审计（不记 storage_key）。待审单凭证永不清理。
 */
@Service
public class VoucherRetentionService {

    private static final Logger log = LoggerFactory.getLogger(VoucherRetentionService.class);

    public record Result(boolean enabled, boolean dryRun, long retentionDays,
                         long candidates, long removed, long removedBytes,
                         long deleteFailures) {
    }

    private final RechargeVoucherAttachmentRepository voucherRepository;
    private final AnnouncementAttachmentStorage storage;
    private final AuditService auditService;
    private final TransactionTemplate tx;
    private final long configuredRetentionDays;
    private final boolean configuredDryRun;
    private final int maxPerRun;

    public VoucherRetentionService(RechargeVoucherAttachmentRepository voucherRepository,
                                   AnnouncementAttachmentStorage storage,
                                   AuditService auditService,
                                   PlatformTransactionManager transactionManager,
                                   @Value("${fleex.billing.voucher.retention-days:0}")
                                   long retentionDays,
                                   @Value("${fleex.billing.voucher.retention-dry-run:true}")
                                   boolean dryRun,
                                   @Value("${fleex.billing.voucher.retention-max-per-run:1000}")
                                   int maxPerRun) {
        this.voucherRepository = voucherRepository;
        this.storage = storage;
        this.auditService = auditService;
        this.tx = new TransactionTemplate(transactionManager);
        this.configuredRetentionDays = retentionDays;
        this.configuredDryRun = dryRun;
        this.maxPerRun = Math.max(1, maxPerRun);
    }

    /** 调度入口：按配置保留期/dry-run 执行（保留期 0 = 关闭直接回）。 */
    public Result cleanupConfigured(String operator) {
        return cleanup(configuredRetentionDays, configuredDryRun, operator);
    }

    public Result cleanup(long retentionDays, boolean dryRun, String operator) {
        return cleanupInternal(null, retentionDays, dryRun, operator);
    }

    /**
     * 深挖三十三轮 OMP 手动清理面（§152 登记接续）：租户隔离（只清
     * 本租户凭证），调用本身落审计（dry-run 亦记，谁在何时以何保留期
     * 触发可查）；真清逐条口径与调度面完全同源。
     */
    public Result cleanupForTenant(long tenantId, long retentionDays, boolean dryRun,
                                   String operator) {
        Result result = cleanupInternal(tenantId, retentionDays, dryRun, operator);
        auditService.record(tenantId, "EMPLOYEE", operator,
                "RECHARGE_VOUCHER_RETENTION_MANUAL",
                "RechargeVoucherAttachment", String.valueOf(tenantId),
                "retentionDays=" + retentionDays + " dryRun=" + dryRun
                        + " candidates=" + result.candidates()
                        + " removed=" + result.removed());
        return result;
    }

    private Result cleanupInternal(Long scopeTenantId, long retentionDays, boolean dryRun,
                                   String operator) {
        if (retentionDays <= 0) {
            return new Result(false, dryRun, retentionDays, 0, 0, 0, 0);
        }
        Instant cutoff = Instant.now().minus(retentionDays, ChronoUnit.DAYS);
        List<RechargeVoucherAttachment> candidates = scopeTenantId == null
                ? voucherRepository.findRetentionCandidates(cutoff,
                        PageRequest.of(0, maxPerRun))
                : voucherRepository.findRetentionCandidatesByTenant(scopeTenantId, cutoff,
                        PageRequest.of(0, maxPerRun));
        if (dryRun) {
            long bytes = candidates.stream()
                    .mapToLong(RechargeVoucherAttachment::getSizeBytes).sum();
            log.info("凭证保留期清理 dry-run retentionDays={} candidates={} bytes={}",
                    retentionDays, candidates.size(), bytes);
            return new Result(true, true, retentionDays, candidates.size(), 0, 0, 0);
        }
        long removed = 0;
        long removedBytes = 0;
        long deleteFailures = 0;
        java.util.Map<Long, long[]> perTenant = new java.util.HashMap<>();
        for (RechargeVoucherAttachment candidate : candidates) {
            String[] storageKey = new String[1];
            long[] size = new long[1];
            Boolean done = tx.execute(status -> {
                RechargeVoucherAttachment fresh = voucherRepository
                        .findByIdLocked(candidate.getId()).orElse(null);
                if (fresh == null
                        || fresh.getStatus() == RechargeVoucherAttachment.Status.REMOVED
                        || fresh.getCreatedAt() == null
                        || !fresh.getCreatedAt().isBefore(cutoff)) {
                    return false;
                }
                storageKey[0] = fresh.getStorageKey();
                size[0] = fresh.getSizeBytes();
                fresh.setStatus(RechargeVoucherAttachment.Status.REMOVED);
                fresh.setRemovedAt(Instant.now());
                fresh.setRemovedBy(operator);
                fresh.setUpdatedBy(operator);
                voucherRepository.save(fresh);
                return true;
            });
            if (!Boolean.TRUE.equals(done)) {
                continue;
            }
            removed++;
            removedBytes += size[0];
            long[] agg = perTenant.computeIfAbsent(candidate.getTenantId(),
                    k -> new long[2]);
            agg[0]++;
            agg[1] += size[0];
            if (storageKey[0] != null) {
                try {
                    storage.delete(storageKey[0]);
                } catch (IOException | RuntimeException e) {
                    // 含非法存储键形态：单条删失败不连坐整批
                    // 行已 REMOVED 提交，残留文件由孤儿对账回收（不回滚留痕）
                    deleteFailures++;
                    log.warn("凭证保留期清理删文件失败 voucherId={} error={}",
                            candidate.getId(), e.getMessage());
                }
            }
        }
        perTenant.forEach((tenantId, agg) -> auditService.record(tenantId,
                "SYSTEM", operator, "RECHARGE_VOUCHER_RETENTION_CLEANED",
                "RechargeVoucherAttachment", String.valueOf(tenantId),
                "retentionDays=" + retentionDays + " removed=" + agg[0]
                        + " removedBytes=" + agg[1]));
        return new Result(true, false, retentionDays, candidates.size(),
                removed, removedBytes, deleteFailures);
    }
}
