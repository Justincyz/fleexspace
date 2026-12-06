package com.fleexspace.app;

import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.Announcement;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.repo.AuditLogRepository;
import com.fleexspace.platform.service.OmsAccountService;
import com.fleexspace.platform.service.OmsRoleService;
import com.fleexspace.platform.service.SystemSettingService;
import com.fleexspace.platform.service.TenantService;
import com.fleexspace.platform.service.WarningEventService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TC-WP01-014（后端部分）：系统设置自维护——汇率原地更新且留痕、品牌读回、公告草稿不可见/发布后 OMS 可见
 * （品牌与公告在 OMS 页面的呈现效果属前端波次，后端只保证数据口径）。
 * TC-WP01-015（后端部分）：预警事件有记录落点（记录/待处理队列/处理闭环）；
 * 关键操作审计齐全（密码重置、客户状态变更均可查）——余额预警的触发源在 WP-07/09 计费链，另行标注。
 */
class SystemSettingTest extends AbstractIntegrationTest {

    @Autowired
    TenantService tenantService;
    @Autowired
    SystemSettingService settingService;
    @Autowired
    WarningEventService warningEventService;
    @Autowired
    CustomerService customerService;
    @Autowired
    OmsAccountService accountService;
    @Autowired
    OmsRoleService roleService;
    @Autowired
    AuditLogRepository auditLogRepository;

    private static final AtomicInteger SEQ = new AtomicInteger();

    private Long newTenantId() {
        int n = SEQ.incrementAndGet();
        return tenantService.createTenant("T-SS-" + n, "设置租户" + n, "5PAE").getId();
    }

    @Test
    void exchangeRate_upsertUpdatesInPlace_andLeavesTrace() {
        Long tid = newTenantId();
        settingService.upsertRate(tid, "USD", "EUR", new BigDecimal("0.92"), "op");
        settingService.upsertRate(tid, "USD", "EUR", new BigDecimal("0.93"), "op");
        assertThat(settingService.listRates(tid)).hasSize(1);
        assertThat(settingService.listRates(tid).get(0).getRate()).isEqualByComparingTo("0.93");
        // 两次写入都有审计痕迹（更新留痕）
        assertThat(auditLogRepository.findByTenantIdAndActionOrderByCreatedAtAsc(tid, "EXCHANGE_RATE_UPDATED"))
                .hasSize(2);
    }

    @Test
    void brandSetting_roundTrips() {
        Long tid = newTenantId();
        settingService.saveBrand(tid, "logo.png", "oms.example.com", "#1890ff", "op");
        assertThat(settingService.getBrand(tid).getThemeColor()).isEqualTo("#1890ff");
        assertThat(settingService.getBrand(tid).getLogoUrl()).isEqualTo("logo.png");
    }

    @Test
    void announcement_draftInvisible_publishedVisibleToOms() {
        Long tid = newTenantId();
        Announcement a = settingService.createAnnouncement(tid, "系统维护通知", "<p>周日维护</p>", "op");
        assertThat(a.getStatus()).isEqualTo(Announcement.Status.DRAFT);
        assertThat(settingService.listPublishedForOms(tid)).isEmpty();
        settingService.publishAnnouncement(tid, a.getId(), "op");
        assertThat(settingService.listPublishedForOms(tid))
                .extracting(Announcement::getTitle)
                .containsExactly("系统维护通知");
    }

    @Test
    void warningEvent_recordQueueAndHandleClosure() {
        Long tid = newTenantId();
        int n = SEQ.incrementAndGet();
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "预警客户", "公司", "US", "ss-admin-" + n, "Init#9kQ2x",
                "ss-admin-" + n + "@example.com", "13800009999", true, Set.of(),
                "cust@example.com", "13800009999"), "op");
        var event = warningEventService.record(tid, "BALANCE", c.getId(), "可下单金额低于预警余额");
        assertThat(warningEventService.listUnhandled(tid)).extracting(e -> e.getId()).contains(event.getId());
        warningEventService.markHandled(tid, event.getId());
        assertThat(warningEventService.listUnhandled(tid)).isEmpty();
        assertThat(warningEventService.listByCustomer(tid, c.getId()))
                .singleElement()
                .satisfies(e -> assertThat(e.isHandled()).isTrue());
    }

    @Test
    void keyOperations_areAudited() {
        Long tid = newTenantId();
        int n = SEQ.incrementAndGet();
        String admin = "ss-admin-k-" + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "审计客户", "公司", "US", admin, "Init#9kQ2x",
                admin + "@example.com", "13800009999", true, Set.of(),
                "cust@example.com", "13800009999"), "op");
        var role = roleService.createRole(tid, c.getId(), "审计角色" + n, Set.of(), "op");
        String sub = "ss-sub-k-" + n;
        accountService.createSubAccount(tid, c.getId(), sub, "Sub#1234x",
                role.getId(), sub + "@example.com", null, true, Set.of());

        accountService.resetPassword(tid, sub, "Tmp#9kQ2x", "op");
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, "op");

        assertThat(auditLogRepository.findByTenantIdAndActionOrderByCreatedAtAsc(tid, "OMS_PASSWORD_RESET"))
                .isNotEmpty();
        assertThat(auditLogRepository.findByTenantIdAndActionOrderByCreatedAtAsc(tid, "CUSTOMER_STATUS_CHANGED"))
                .isNotEmpty();
        assertThat(auditLogRepository.findByTenantIdAndActionOrderByCreatedAtAsc(tid, "CUSTOMER_CREATED"))
                .isNotEmpty();
    }
}
