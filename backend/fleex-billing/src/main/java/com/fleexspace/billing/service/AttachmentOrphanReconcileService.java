package com.fleexspace.billing.service;

import com.fleexspace.billing.repo.RechargeVoucherAttachmentRepository;
import com.fleexspace.masterdata.repo.WorkTicketAttachmentRepository;
import com.fleexspace.platform.repo.AnnouncementAttachmentRepository;
import com.fleexspace.platform.service.attachment.AnnouncementAttachmentStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 附件卷孤儿文件对账清理（深挖二十三轮，§146 登记「凭证孤儿文件对账」）。
 *
 * <p>三类附件（公告/充值凭证/工单，深挖三十七轮工单附件入活引用集）共用同一存储根、键空间全局，故对账是全局
 * 任务而非逐租户巡检（逐租户视角会把别租户文件误判孤儿）；容量巡检只算
 * DB 字节，孤儿文件填满盘时仍报 NORMAL，本服务补文件系统侧对账。
 * 放 fleex-billing 因其同时可见公告附件表（platform）与凭证表（billing）。
 *
 * <p>口径：活引用集 = 公告 READY/QUARANTINED 键 ∪ 凭证全部键（REMOVED
 * 行文件应已删，残留即孤儿）。活引用集外且超宽限期（默认 24h，远大于
 * 最长上传+扫描时长，在途上传文件天然无行不误删）的正式对象与临时文件
 * 可删，删前即时复查引用集，单轮删除上限防误删放大；宽限期内孤儿保留
 * 计数。行无文件（活引用键在盘上缺失）只报不删行——已发布公告/凭证是
 * 证据面，出清走备份恢复/草稿移除/废弃重建。未知形态文件只报不删。
 * dry-run 默认开（env 关闭后才真删），先观察一轮再放行删除。
 *
 * <p>审计落点：全局任务无租户归属，不伪造租户审计、不记 storage_key
 * （沿现行口径），结果落结构化日志供调度面呈现；租户级审计落点待总控定。
 */
@Service
public class AttachmentOrphanReconcileService {

    private static final Logger log = LoggerFactory.getLogger(AttachmentOrphanReconcileService.class);

    public record Result(boolean dryRun, long scannedObjects, long orphanObjects,
                         long orphanBytes, long freshOrphansKept, long deletedObjects,
                         long deletedBytes, long missingAnnouncementFiles,
                         long missingVoucherFiles, long missingTicketFiles,
                         long unknownObjects) {
    }

    private final AnnouncementAttachmentRepository announcementAttachmentRepository;
    private final RechargeVoucherAttachmentRepository voucherRepository;
    private final WorkTicketAttachmentRepository ticketAttachmentRepository;
    private final AnnouncementAttachmentStorage storage;
    private final boolean configuredDryRun;
    private final Duration configuredGrace;
    private final int maxDeletesPerRun;

    public AttachmentOrphanReconcileService(
            AnnouncementAttachmentRepository announcementAttachmentRepository,
            RechargeVoucherAttachmentRepository voucherRepository,
            WorkTicketAttachmentRepository ticketAttachmentRepository,
            AnnouncementAttachmentStorage storage,
            @Value("${fleex.announcement.attachment.orphan-reconcile.dry-run:true}")
            boolean dryRun,
            @Value("${fleex.announcement.attachment.orphan-reconcile.grace-hours:24}")
            long graceHours,
            @Value("${fleex.announcement.attachment.orphan-reconcile.max-deletes-per-run:1000}")
            int maxDeletesPerRun) {
        this.announcementAttachmentRepository = announcementAttachmentRepository;
        this.voucherRepository = voucherRepository;
        this.ticketAttachmentRepository = ticketAttachmentRepository;
        this.storage = storage;
        this.configuredDryRun = dryRun;
        this.configuredGrace = Duration.ofHours(Math.max(1, graceHours));
        this.maxDeletesPerRun = Math.max(1, maxDeletesPerRun);
    }

    /** 调度入口：按配置 dry-run/宽限期执行。 */
    public Result reconcileConfigured(String operator) {
        return reconcile(configuredDryRun, configuredGrace, operator);
    }

    @Transactional(readOnly = true)
    public Result reconcile(boolean dryRun, Duration grace, String operator) {
        List<AnnouncementAttachmentStorage.StoredObjectInfo> objects;
        try {
            objects = storage.listObjects();
        } catch (IOException e) {
            throw new UncheckedIOException("附件卷枚举失败", e);
        }
        Set<String> announcementKeys =
                new HashSet<>(announcementAttachmentRepository.findLiveStorageKeys());
        Set<String> voucherKeys = new HashSet<>(voucherRepository.findLiveStorageKeys());
        Set<String> ticketKeys = new HashSet<>(ticketAttachmentRepository.findLiveStorageKeys());
        Set<String> liveKeys = new HashSet<>(announcementKeys);
        liveKeys.addAll(voucherKeys);
        liveKeys.addAll(ticketKeys);

        Instant cutoff = Instant.now().minus(grace);
        Set<String> presentKeys = new HashSet<>();
        long orphanObjects = 0;
        long orphanBytes = 0;
        long freshKept = 0;
        long unknown = 0;
        List<AnnouncementAttachmentStorage.StoredObjectInfo> deletable =
                new java.util.ArrayList<>();
        for (var obj : objects) {
            switch (obj.kind()) {
                case UNKNOWN -> unknown++;
                case TEMPORARY -> {
                    if (obj.lastModified().isBefore(cutoff)) {
                        orphanObjects++;
                        orphanBytes += obj.sizeBytes();
                        deletable.add(obj);
                    } else {
                        freshKept++;
                    }
                }
                case OBJECT -> {
                    presentKeys.add(obj.key());
                    if (!liveKeys.contains(obj.key())) {
                        if (obj.lastModified().isBefore(cutoff)) {
                            orphanObjects++;
                            orphanBytes += obj.sizeBytes();
                            deletable.add(obj);
                        } else {
                            freshKept++;
                        }
                    }
                }
            }
        }
        long missingAnnouncement = announcementKeys.stream()
                .filter(k -> !presentKeys.contains(k)).count();
        long missingVoucher = voucherKeys.stream()
                .filter(k -> !presentKeys.contains(k)).count();
        long missingTicket = ticketKeys.stream()
                .filter(k -> !presentKeys.contains(k)).count();

        long deleted = 0;
        long deletedBytes = 0;
        if (!dryRun && !deletable.isEmpty()) {
            // 删前即时复查引用集：扫描与删除之间新提交的行不误删
            Set<String> liveNow = new HashSet<>(
                    announcementAttachmentRepository.findLiveStorageKeys());
            liveNow.addAll(voucherRepository.findLiveStorageKeys());
            liveNow.addAll(ticketAttachmentRepository.findLiveStorageKeys());
            for (var obj : deletable) {
                if (deleted >= maxDeletesPerRun) {
                    break;
                }
                if (obj.kind() == AnnouncementAttachmentStorage.ObjectKind.OBJECT
                        && liveNow.contains(obj.key())) {
                    continue;
                }
                try {
                    storage.delete(obj.deleteKey());
                    deleted++;
                    deletedBytes += obj.sizeBytes();
                } catch (IOException e) {
                    log.warn("孤儿附件删除失败 kind={} sizeBytes={}", obj.kind(), obj.sizeBytes(), e);
                }
            }
        }
        Result result = new Result(dryRun, objects.size(), orphanObjects, orphanBytes,
                freshKept, deleted, deletedBytes, missingAnnouncement, missingVoucher, missingTicket, unknown);
        log.info("附件孤儿对账 operator={} dryRun={} scanned={} orphans={} orphanBytes={} "
                        + "freshKept={} deleted={} deletedBytes={} missingAnnouncement={} "
                        + "missingVoucher={} missingTicket={} unknown={}",
                operator, dryRun, result.scannedObjects(), orphanObjects, orphanBytes,
                freshKept, deleted, deletedBytes, missingAnnouncement, missingVoucher, missingTicket, unknown);
        return result;
    }
}
