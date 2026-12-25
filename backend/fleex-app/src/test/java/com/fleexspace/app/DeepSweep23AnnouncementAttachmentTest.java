package com.fleexspace.app;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.Announcement;
import com.fleexspace.platform.service.AnnouncementAttachmentService;
import com.fleexspace.platform.service.AnnouncementService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 深挖二十三轮·公告附件两段式（backend/README §147，§146 登记「公告附件
 * 两段式同法」）：此前上传无事务无行锁、计数/草稿校验在落盘+扫描之前，
 * 存量 9 件双并发可落 11 件、扫描中途发布后仍可追加未经发布复检的附件。
 * 阻塞流精确制造竞态窗口。TDD 先红后绿。
 */
class DeepSweep23AnnouncementAttachmentTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final byte[] PDF = "%PDF-1.7\n%deep23\n".getBytes(StandardCharsets.UTF_8);

    @Autowired TenantService tenantService;
    @Autowired AnnouncementService announcementService;
    @Autowired AnnouncementAttachmentService attachmentService;

    /** 首读阻塞至放行，模拟落盘/扫描秒级窗口。 */
    private static final class BlockingStream extends InputStream {
        private final ByteArrayInputStream delegate = new ByteArrayInputStream(PDF);
        private final CountDownLatch entered;
        private final CountDownLatch release;
        private boolean waited;

        BlockingStream(CountDownLatch entered, CountDownLatch release) {
            this.entered = entered;
            this.release = release;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (!waited) {
                waited = true;
                entered.countDown();
                try {
                    if (!release.await(30, TimeUnit.SECONDS)) {
                        throw new IOException("阻塞流放行超时");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                }
            }
            return delegate.read(b, off, len);
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n == -1 ? -1 : one[0] & 0xff;
        }
    }

    private long draft(int n) {
        long tid = tenantService.createTenant("T-D23A-" + n, "深挖二十三租户" + n, "5PAE").getId();
        Announcement a = announcementService.create(tid, new AnnouncementService.SaveCommand(
                "深挖二十三公告" + n, "<p>正文</p>", Announcement.Audience.ALL, Set.of(), false), "op");
        return a.getId() * 1_000_000L + tid;
    }

    @Test
    void concurrentUploadAtLimit_exactlyOneSucceeds_totalCappedAtTen() throws Exception {
        int n = SEQ.incrementAndGet();
        long packed = draft(n);
        long announcementId = packed / 1_000_000L;
        long tid = packed % 1_000_000L;
        for (int i = 0; i < 9; i++) {
            attachmentService.upload(tid, announcementId, "f" + i + ".pdf",
                    new ByteArrayInputStream(PDF), "op");
        }
        CountDownLatch entered = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<String> fa = pool.submit(() -> uploadOutcome(tid, announcementId, "a.pdf",
                    new BlockingStream(entered, release)));
            Future<String> fb = pool.submit(() -> uploadOutcome(tid, announcementId, "b.pdf",
                    new BlockingStream(entered, release)));
            // 双双越过预检、卡在落盘段后放行
            entered.await(30, TimeUnit.SECONDS);
            release.countDown();
            int ok = 0;
            for (Future<String> f : java.util.List.of(fa, fb)) {
                if ("OK".equals(f.get(60, TimeUnit.SECONDS))) {
                    ok++;
                }
            }
            assertEquals(1, ok, "存量 9 件双并发上传恰一成");
        } finally {
            pool.shutdownNow();
        }
        assertEquals(10, attachmentService.listForOmp(tid, announcementId).size(),
                "附件总数不得超上限 10");
    }

    @Test
    void uploadRacingPublish_rejectedAfterPublish_noAttachmentAppended() throws Exception {
        int n = SEQ.incrementAndGet();
        long packed = draft(n);
        long announcementId = packed / 1_000_000L;
        long tid = packed % 1_000_000L;
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<String> f = pool.submit(() -> uploadOutcome(tid, announcementId, "late.pdf",
                    new BlockingStream(entered, release)));
            entered.await(30, TimeUnit.SECONDS);
            announcementService.publish(tid, announcementId, "op");
            release.countDown();
            assertEquals(ErrorCode.ILLEGAL_STATE_TRANSITION.name(), f.get(60, TimeUnit.SECONDS),
                    "发布后落定的上传必须被拒");
        } finally {
            pool.shutdownNow();
        }
        assertEquals(0, attachmentService.listForOmp(tid, announcementId).size(),
                "已发布公告不得被追加附件");
    }

    @Test
    void removeAfterPublish_rejected() {
        int n = SEQ.incrementAndGet();
        long packed = draft(n);
        long announcementId = packed / 1_000_000L;
        long tid = packed % 1_000_000L;
        var att = attachmentService.upload(tid, announcementId, "keep.pdf",
                new ByteArrayInputStream(PDF), "op");
        announcementService.publish(tid, announcementId, "op");
        BizException e = assertThrows(BizException.class,
                () -> attachmentService.remove(tid, announcementId, att.getId(), "op"));
        assertEquals(ErrorCode.ILLEGAL_STATE_TRANSITION, e.errorCode());
        assertEquals(1, attachmentService.listForOmp(tid, announcementId).size());
    }

    private String uploadOutcome(long tid, long announcementId, String name, InputStream body) {
        try {
            attachmentService.upload(tid, announcementId, name, body, "op");
            return "OK";
        } catch (BizException e) {
            return e.errorCode().name();
        }
    }
}
