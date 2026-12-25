package com.fleexspace.app;

import com.fleexspace.common.error.BizException;
import com.fleexspace.integration.service.PlatformConnectionService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.masterdata.service.OmsSessionService;
import com.fleexspace.platform.service.TenantService;
import com.fleexspace.platform.service.attachment.AttachmentContentValidator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 深挖二十七轮·平台/横切面（backend/README §149）：软删客户仍可登录、
 * 同平台同店铺跨客户登记串店、zip 条目超扫描上限加密条目可藏匿。
 * TDD 先红后绿。
 */
class DeepSweep27PlatformCrossTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired TenantService tenantService;
    @Autowired CustomerService customerService;
    @Autowired OmsSessionService omsSessionService;
    @Autowired PlatformConnectionService platformConnectionService;
    @Autowired com.fleexspace.masterdata.repo.WarehouseRepository warehouseRepository;

    private Customer customer(long tid, String admin) {
        return customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "客户" + admin, "公司", "US", admin, "Init#9kQ2x",
                admin + "@example.com", "13800012222", true, Set.of(),
                "cust@example.com", "13800012222"), "op");
    }

    @Test
    void softDeletedCustomer_cannotLogin() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D27-" + n, "深挖二十七租户" + n, "5PAE").getId();
        Customer c = customer(tid, "d27-admin-" + n);
        customerService.softDeleteCustomer(tid, c.getId(), "op");
        BizException e = assertThrows(BizException.class,
                () -> omsSessionService.beginLogin(tid, "d27-admin-" + n, "Init#9kQ2x", "dev-1"),
                "软删客户不得登录");
        org.junit.jupiter.api.Assertions.assertEquals(
                com.fleexspace.common.error.ErrorCode.ACCOUNT_DISABLED, e.errorCode(),
                "软删按停用口径拒绝: " + e.getMessage());
    }

    @Test
    void samePlatformShop_secondCustomer_rejected() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D27S-" + n, "深挖二十七店铺租户" + n, "5PAE").getId();
        var w = new com.fleexspace.masterdata.domain.Warehouse();
        w.setTenantId(tid);
        w.setCode("D27WH" + n);
        w.setName("仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        Customer a = customer(tid, "d27-shop-a-" + n);
        Customer b = customer(tid, "d27-shop-b-" + n);
        var cmdA = new PlatformConnectionService.CreateCommand(a.getId(), "shopify",
                "d27-shop-" + n + ".myshopify.com", "店A", null, List.of(w.getId()), false, null, null);
        platformConnectionService.create(tid, cmdA, "op");
        var cmdB = new PlatformConnectionService.CreateCommand(b.getId(), "shopify",
                "d27-shop-" + n + ".myshopify.com", "店B", null, List.of(w.getId()), false, null, null);
        assertThrows(BizException.class, () -> platformConnectionService.create(tid, cmdB, "op"),
                "webhook 按平台+店铺全局路由，同店跨客户登记须拒绝防串店");
    }

    @Test
    void zipEntriesBeyondScanLimit_rejected() throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            for (int i = 0; i < 1030; i++) {
                zos.putNextEntry(new ZipEntry("f" + i + ".txt"));
                zos.write(1);
                zos.closeEntry();
            }
        }
        byte[] zip = bos.toByteArray();
        assertThrows(BizException.class, () -> AttachmentContentValidator.checkContent(
                "zip", zip.length, new ByteArrayInputStream(zip)),
                "条目超扫描上限无法完整扫描须拒绝");
    }
}
