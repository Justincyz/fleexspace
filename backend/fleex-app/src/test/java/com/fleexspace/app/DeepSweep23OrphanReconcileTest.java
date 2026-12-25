package com.fleexspace.app;

import com.fleexspace.billing.service.AttachmentOrphanReconcileService;
import com.fleexspace.platform.domain.Announcement;
import com.fleexspace.platform.repo.AnnouncementAttachmentRepository;
import com.fleexspace.platform.service.AnnouncementAttachmentService;
import com.fleexspace.platform.service.AnnouncementService;
import com.fleexspace.platform.service.TenantService;
import com.fleexspace.platform.service.attachment.AnnouncementAttachmentStorage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖二十三轮·附件孤儿文件对账（backend/README §147，§146 登记「凭证
 * 孤儿文件对账」）：两段式下进程落盘后定版前崩溃、删文件失败均留无行
 * 文件，容量巡检只算 DB 字节看不见。全局对账：活引用集（公告 READY/
 * QUARANTINED ∪ 凭证全部）外、超宽限期的对象与老 .tmp 清理；新鲜孤儿
 * （可能在途上传）保留；行无文件只报不删行；未知文件只报不删；dry-run
 * 全不删。TDD 先红后绿。
 */
class DeepSweep23OrphanReconcileTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final byte[] PDF = "%PDF-1.7\n%deep23-orphan\n".getBytes(StandardCharsets.UTF_8);

    @Autowired TenantService tenantService;
    @Autowired AnnouncementService announcementService;
    @Autowired AnnouncementAttachmentService attachmentService;
    @Autowired AnnouncementAttachmentRepository attachmentRepository;
    @Autowired AnnouncementAttachmentStorage storage;
    @Autowired AttachmentOrphanReconcileService reconcileService;

    @Value("${fleex.announcement.attachment.storage-root}")
    String storageRoot;

    private Path objectPath(String key) {
        return Path.of(storageRoot).resolve(key.substring(0, 2)).resolve(key);
    }

    private void backdate(Path path) throws Exception {
        Files.setLastModifiedTime(path,
                java.nio.file.attribute.FileTime.from(Instant.now().minus(Duration.ofHours(48))));
    }

    @Test
    void reconcile_deletesAgedOrphans_keepsFreshReferencedUnknown_reportsMissing()
            throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D23O-" + n, "深挖二十三对账租户" + n, "5PAE").getId();
        Announcement a = announcementService.create(tid, new AnnouncementService.SaveCommand(
                "对账公告" + n, "<p>正文</p>", Announcement.Audience.ALL, Set.of(), false), "op");
        var referenced = attachmentService.upload(tid, a.getId(), "keep.pdf",
                new ByteArrayInputStream(PDF), "op");
        String referencedKey = attachmentRepository.findById(referenced.getId())
                .orElseThrow().getStorageKey();
        backdate(objectPath(referencedKey));

        // 行无文件：上传后删文件体
        var missing = attachmentService.upload(tid, a.getId(), "missing.pdf",
                new ByteArrayInputStream(PDF), "op");
        String missingKey = attachmentRepository.findById(missing.getId())
                .orElseThrow().getStorageKey();
        storage.delete(missingKey);

        // 老孤儿 / 新鲜孤儿 / 老临时文件 / 未知文件
        var agedOrphan = storage.store(new ByteArrayInputStream(PDF), 1_000_000);
        backdate(objectPath(agedOrphan.storageKey()));
        var freshOrphan = storage.store(new ByteArrayInputStream(PDF), 1_000_000);
        Path tmpDir = Path.of(storageRoot).resolve(".tmp");
        Files.createDirectories(tmpDir);
        Path agedTmp = tmpDir.resolve("upload-deep23-" + n + ".part");
        Files.write(agedTmp, PDF);
        backdate(agedTmp);
        Path unknown = Path.of(storageRoot).resolve("unknown-deep23-" + n + ".txt");
        Files.write(unknown, PDF);
        backdate(unknown);

        try {
            var dry = reconcileService.reconcile(true, Duration.ofHours(24), "op");
            assertTrue(dry.dryRun());
            assertTrue(dry.orphanObjects() >= 1, "dry-run 应报出老孤儿");
            assertTrue(dry.missingAnnouncementFiles() >= 1, "行无文件应报出");
            assertEquals(0, dry.deletedObjects(), "dry-run 不删");
            assertTrue(Files.exists(objectPath(agedOrphan.storageKey())), "dry-run 后老孤儿仍在");

            var result = reconcileService.reconcile(false, Duration.ofHours(24), "op");
            assertFalse(Files.exists(objectPath(agedOrphan.storageKey())), "老孤儿应删除");
            assertFalse(Files.exists(agedTmp), "老临时文件应删除");
            assertTrue(Files.exists(objectPath(freshOrphan.storageKey())),
                    "宽限期内孤儿可能在途上传，必须保留");
            assertTrue(Files.exists(objectPath(referencedKey)), "被引用文件必须保留");
            assertTrue(Files.exists(unknown), "未知文件只报不删");
            assertTrue(result.deletedObjects() >= 2);
            assertTrue(result.missingAnnouncementFiles() >= 1);
            // 行无文件只报不删行
            assertEquals(2, attachmentService.listForOmp(tid, a.getId()).size());
        } finally {
            Files.deleteIfExists(unknown);
            Files.deleteIfExists(objectPath(freshOrphan.storageKey()));
        }
    }
}
