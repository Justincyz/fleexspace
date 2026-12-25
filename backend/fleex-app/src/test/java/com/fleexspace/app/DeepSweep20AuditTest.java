package com.fleexspace.app;

import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.service.PdaDeviceService;
import com.fleexspace.platform.domain.AuditLog;
import com.fleexspace.platform.repo.AuditLogRepository;
import com.fleexspace.platform.service.AuditService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 深挖二十轮·审计接续（§144 登记）：
 * ① PDA 注册/凭证轮换此前零审计——同序列号重注册即轮换凭证并复活已停用
 *    设备，无痕不可追责。现首注册 PDA_DEVICE_REGISTERED、重注册
 *    PDA_CREDENTIAL_ROTATED（带 wasEnabled 复活标记），detail 永不落
 *    凭证/绑定令牌原文；createdBy 仅首注册写。
 * ② 审计 keyword 此前对 detail 原文列 LIKE——存量行未脱敏改写，子串命中
 *    与否即敏感值存在性预言机。现 keyword 只搜动作/对象/操作者，
 *    detail 子串零命中，动作子串仍命中，回读仍脱敏。
 */
class DeepSweep20AuditTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired TenantService tenantService;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired PdaDeviceService pdaDeviceService;
    @Autowired AuditService auditService;
    @Autowired AuditLogRepository auditLogRepository;

    @Test
    void pdaRegisterAndRotate_auditedWithoutSecrets_reviveMarked() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D20A-" + n, "深挖二十审计租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("D20AW" + n);
        w.setName("审计仓");
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w = warehouseRepository.save(w);
        String serial = "D20-SERIAL-" + n;

        String bind1 = pdaDeviceService.issueBindToken(tid, w.getId(), "issuer-a");
        var first = pdaDeviceService.register(tid, bind1, serial, "Urovo", "DT50", "1.0.0", "emp-a");

        var registered = auditLogRepository.findAll().stream()
                .filter(l -> l.getTenantId() != null && l.getTenantId() == tid
                        && "PDA_DEVICE_REGISTERED".equals(l.getAction()))
                .toList();
        assertThat(registered).hasSize(1);
        assertThat(registered.get(0).getActorAccount()).isEqualTo("emp-a");
        assertThat(registered.get(0).getDetail())
                .doesNotContain(first.deviceCredential()).doesNotContain(bind1);

        // 停用后重注册：轮换凭证 + 复活，审计带 wasEnabled=false，旧凭证失效
        pdaDeviceService.setEnabled(tid, first.deviceId(), false, "emp-b");
        String bind2 = pdaDeviceService.issueBindToken(tid, w.getId(), "issuer-a");
        var second = pdaDeviceService.register(tid, bind2, serial, "Urovo", "DT50", "1.0.1", "emp-c");
        assertThat(second.deviceId()).isEqualTo(first.deviceId());
        assertThat(second.deviceCredential()).isNotEqualTo(first.deviceCredential());

        var rotated = auditLogRepository.findAll().stream()
                .filter(l -> l.getTenantId() != null && l.getTenantId() == tid
                        && "PDA_CREDENTIAL_ROTATED".equals(l.getAction()))
                .toList();
        assertThat(rotated).hasSize(1);
        assertThat(rotated.get(0).getActorAccount()).isEqualTo("emp-c");
        assertThat(rotated.get(0).getDetail()).contains("wasEnabled=false")
                .doesNotContain(second.deviceCredential()).doesNotContain(bind2);

        // 旧凭证 403、新凭证可用（复活后 authenticate 放行）
        assertThatThrownBy(() -> pdaDeviceService.authenticate(tid, first.deviceId(),
                first.deviceCredential())).hasMessageContaining("设备凭证无效");
        assertThat(pdaDeviceService.authenticate(tid, second.deviceId(),
                second.deviceCredential()).isEnabled()).isTrue();
    }

    @Test
    void auditKeyword_noLongerSearchesDetailRawText() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D20K-" + n, "深挖二十关键词租户" + n, "5PAE").getId();
        // 直插存量行：detail 含未脱敏敏感子串（模拟脱敏上线前存量）
        AuditLog legacy = new AuditLog();
        legacy.setTenantId(tid);
        legacy.setActorType("EMPLOYEE");
        legacy.setActorAccount("legacy-op");
        legacy.setAction("LEGACY_ACTION_" + n);
        legacy.setTargetType("Customer");
        legacy.setTargetId("42");
        legacy.setDetail("password=secret123-" + n);
        auditLogRepository.save(legacy);

        // detail 子串：零命中（此前命中 = 存在性预言机）
        var bySecret = auditService.pageLogs(tid, null, null, "secret123-" + n,
                null, null, null, null, null, null, 0, 20);
        assertThat(bySecret.total()).isZero();

        // 动作子串：仍命中，且回读 detail 脱敏
        var byAction = auditService.pageLogs(tid, null, null, "LEGACY_ACTION_" + n,
                null, null, null, null, null, null, 0, 20);
        assertThat(byAction.total()).isEqualTo(1);
        assertThat(byAction.items().get(0).detail()).doesNotContain("secret123")
                .contains("[REDACTED]");
    }
}
