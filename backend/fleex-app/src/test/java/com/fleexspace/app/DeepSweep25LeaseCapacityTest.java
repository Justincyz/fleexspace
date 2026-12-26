package com.fleexspace.app;

import com.fleexspace.billing.domain.RechargeVoucherAttachment;
import com.fleexspace.billing.repo.RechargeVoucherAttachmentRepository;
import com.fleexspace.common.error.BizException;
import com.fleexspace.integration.domain.IntegrationMessage;
import com.fleexspace.integration.repo.IntegrationMessageRepository;
import com.fleexspace.integration.service.PlatformAutoConfirmService;
import com.fleexspace.platform.repo.AuditLogRepository;
import com.fleexspace.platform.service.AttachmentCapacityService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖二十五轮：① 自动确认 lease-CAS（认领恰一成、租约内第二认领 SKIP、
 * 过期可接管、围栏回写防陈旧覆盖）；② 容量含凭证体积（凭证计入水位、
 * 巡检分项、合并超限阻断）。阈值 100 字节同 AttachmentCapacityTest。
 */
@TestPropertySource(properties = {
        "fleex.announcement.attachment.tenant-capacity-bytes=100",
        "fleex.announcement.attachment.capacity-warn-ratio=0.8"})
class DeepSweep25LeaseCapacityTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired TenantService tenantService;
    @Autowired IntegrationMessageRepository messageRepository;
    @Autowired RechargeVoucherAttachmentRepository voucherRepository;
    @Autowired AttachmentCapacityService capacityService;
    @Autowired AuditLogRepository auditLogRepository;

    private IntegrationMessage dueMessage(long tid, String dedup) {
        IntegrationMessage msg = new IntegrationMessage();
        msg.setTenantId(tid);
        msg.setDirection(IntegrationMessage.Direction.OUTBOUND);
        msg.setConnectionId(1L);
        msg.setMessageType(PlatformAutoConfirmService.MESSAGE_TYPE);
        msg.setDedupKey(dedup);
        msg.setStatus(IntegrationMessage.Status.PENDING);
        msg.setPayloadJson("{}");
        msg.setNextRetryAt(Instant.now().minusSeconds(1));
        msg.setCreatedBy("op");
        msg.setUpdatedBy("op");
        return messageRepository.save(msg);
    }

    @Test
    void leaseClaimExactlyOnceAndFencedWriteback() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D25L-" + n, "租约租户" + n, "5PAE").getId();
        IntegrationMessage msg = dueMessage(tid, "D25-LEASE-" + n);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant lease = now.plusSeconds(300);

        assertEquals(1, messageRepository.claimLease(msg.getId(), tid,
                IntegrationMessage.Direction.OUTBOUND,
                PlatformAutoConfirmService.MESSAGE_TYPE,
                IntegrationMessage.Status.PENDING, IntegrationMessage.Status.SENDING,
                now, lease, "op-a"));
        // 租约内第二认领（调度×手动并发）恰 SKIP
        assertEquals(0, messageRepository.claimLease(msg.getId(), tid,
                IntegrationMessage.Direction.OUTBOUND,
                PlatformAutoConfirmService.MESSAGE_TYPE,
                IntegrationMessage.Status.PENDING, IntegrationMessage.Status.SENDING,
                now.plusSeconds(1),
                now.plusSeconds(301), "op-b"));
        // 陈旧围栏（错租约时刻）回写落空，不覆盖
        assertEquals(0, messageRepository.completeSentFenced(msg.getId(), tid,
                IntegrationMessage.Status.SENDING, IntegrationMessage.Status.SENT,
                0, now.plusSeconds(301), Instant.now(), "op-b"));
        // 正确围栏回写 SENT，attempts 自增、nextRetryAt 清空
        assertEquals(1, messageRepository.completeSentFenced(msg.getId(), tid,
                IntegrationMessage.Status.SENDING, IntegrationMessage.Status.SENT,
                0, lease, Instant.now(), "op-a"));
        IntegrationMessage after = messageRepository.findByTenantIdAndId(tid, msg.getId())
                .orElseThrow();
        assertEquals(IntegrationMessage.Status.SENT, after.getStatus());
        assertEquals(1, after.getAttempts());
        assertEquals(null, after.getNextRetryAt());
        // 终态不可再认领
        assertEquals(0, messageRepository.claimLease(msg.getId(), tid,
                IntegrationMessage.Direction.OUTBOUND,
                PlatformAutoConfirmService.MESSAGE_TYPE,
                IntegrationMessage.Status.PENDING, IntegrationMessage.Status.SENDING,
                Instant.now(),
                Instant.now().plusSeconds(300), "op-a"));
    }

    @Test
    void expiredLeaseCanBeTakenOverAndAbandonFencesWriteback() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D25T-" + n, "接管租户" + n, "5PAE").getId();
        IntegrationMessage msg = dueMessage(tid, "D25-TAKEOVER-" + n);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant lease = now.plusSeconds(300);
        assertEquals(1, messageRepository.claimLease(msg.getId(), tid,
                IntegrationMessage.Direction.OUTBOUND,
                PlatformAutoConfirmService.MESSAGE_TYPE,
                IntegrationMessage.Status.PENDING, IntegrationMessage.Status.SENDING,
                now, lease, "op-a"));
        // 租约过期后接管认领成功
        Instant later = lease.plusSeconds(1);
        Instant lease2 = later.plusSeconds(300);
        assertEquals(1, messageRepository.claimLease(msg.getId(), tid,
                IntegrationMessage.Direction.OUTBOUND,
                PlatformAutoConfirmService.MESSAGE_TYPE,
                IntegrationMessage.Status.PENDING, IntegrationMessage.Status.SENDING,
                later, lease2, "op-b"));
        // 原持有者陈旧回写被围栏拦截
        assertEquals(0, messageRepository.rescheduleRetryFenced(msg.getId(), tid,
                IntegrationMessage.Status.SENDING, IntegrationMessage.Status.PENDING,
                0, lease,
                Instant.now().plusSeconds(60), "stale", Instant.now(), "op-a"));
        // 接管者退避回写成功
        assertEquals(1, messageRepository.rescheduleRetryFenced(msg.getId(), tid,
                IntegrationMessage.Status.SENDING, IntegrationMessage.Status.PENDING,
                0, lease2,
                Instant.now().plusSeconds(60), "boom", Instant.now(), "op-b"));
    }

    @Test
    void voucherBytesCountIntoCapacityAndBlock() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D25C-" + n, "容量合并租户" + n, "5PAE").getId();
        RechargeVoucherAttachment voucher = new RechargeVoucherAttachment();
        voucher.setTenantId(tid);
        voucher.setRechargeOrderId(900000L + n);
        voucher.setCustomerId(800000L + n);
        voucher.setFileName("voucher.pdf");
        voucher.setExtension("pdf");
        voucher.setSizeBytes(85);
        voucher.setStorageKey("d25-voucher-" + n);
        voucher.setStatus(RechargeVoucherAttachment.Status.READY);
        voucher.setUploadedBy("cust");
        voucher.setCreatedBy("cust");
        voucherRepository.save(voucher);

        // 凭证体积计入水位：85/100 WARN（此前只计公告为 0 NORMAL）
        AttachmentCapacityService.CapacityStatus status = capacityService.status(tid);
        assertEquals(85, status.usedBytes());
        assertEquals("WARN", status.level());
        // 合并超限阻断（公告/凭证任一上传面同闸）
        assertThrows(BizException.class, () -> capacityService.assertWithinCapacity(tid, 20));
        capacityService.assertWithinCapacity(tid, 15);
        // 巡检告警 detail 带分项
        assertTrue(capacityService.patrol(tid, "op").alertRaised());
        assertTrue(auditLogRepository
                .findByTenantIdAndActionOrderByCreatedAtAsc(
                        tid, "ANNOUNCEMENT_ATTACHMENT_CAPACITY_ALERT")
                .stream().anyMatch(a -> a.getDetail() != null
                        && a.getDetail().contains("voucherBytes=85")
                        && a.getDetail().contains("announcementBytes=0")));
    }
}
