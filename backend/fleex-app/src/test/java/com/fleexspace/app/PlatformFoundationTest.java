package com.fleexspace.app;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.Employee;
import com.fleexspace.platform.domain.PlatformRole;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.repo.AuditLogRepository;
import com.fleexspace.platform.service.EmployeeService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** WP-01 平台地基：租户 / 员工 / 双权限树角色 / 审计留痕 / 租户隔离。 */
class PlatformFoundationTest extends AbstractIntegrationTest {

    @Autowired
    TenantService tenantService;
    @Autowired
    EmployeeService employeeService;
    @Autowired
    AuditLogRepository auditLogRepository;

    private static final AtomicInteger SEQ = new AtomicInteger();

    private Tenant newTenant() {
        int n = SEQ.incrementAndGet();
        return tenantService.createTenant("T-PF-" + n, "测试租户" + n, "5PAE");
    }

    @Test
    void tenantCreate_andDuplicateCodeRejected() {
        Tenant t = newTenant();
        assertThat(t.getId()).isNotNull();
        assertThat(t.getCustomerCodePrefix()).isEqualTo("5PAE");
        assertThatThrownBy(() -> tenantService.createTenant(t.getCode(), "重复", "5PAE"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.DUPLICATE_CODE);
    }

    @Test
    void tenantCreationWritesAuditLog() {
        Tenant t = newTenant();
        assertThat(auditLogRepository.findByTenantIdAndActionOrderByCreatedAtAsc(t.getId(), "TENANT_CREATED"))
                .isNotEmpty();
    }

    @Test
    void employeeCreate_duplicateAccountSameTenantRejected_otherTenantAllowed() {
        Tenant t1 = newTenant();
        Tenant t2 = newTenant();
        employeeService.createEmployee(t1.getId(), "staff01", "员工一", "Passw0rd!", null);
        // 同租户同账号 → 拒绝
        assertThatThrownBy(() -> employeeService.createEmployee(t1.getId(), "staff01", "员工二", "Passw0rd!", null))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.DUPLICATE_CODE);
        // 不同租户同账号 → 允许（租户隔离）
        Employee other = employeeService.createEmployee(t2.getId(), "staff01", "员工三", "Passw0rd!", null);
        assertThat(other.getId()).isNotNull();
        // 密码必须哈希存储，不得明文
        assertThat(other.getPasswordHash()).isNotEqualTo("Passw0rd!");
    }

    @Test
    void roleKeepsTwoIndependentPermissionTrees() {
        Tenant t = newTenant();
        PlatformRole role = employeeService.createRole(t.getId(), "全端角色" + SEQ.incrementAndGet(),
                Set.of("omp:customer:list", "omp:warehouse:edit"),
                Set.of("wms:inbound:receive"));
        assertThat(role.getOmpPermissions()).containsExactlyInAnyOrder("omp:customer:list", "omp:warehouse:edit");
        assertThat(role.getWmsPermissions()).containsExactly("wms:inbound:receive");
    }

    @Test
    void employeeStatusChange_writesAudit() {
        Tenant t = newTenant();
        Employee e = employeeService.createEmployee(t.getId(), "staff02", "员工", "Passw0rd!", null);
        employeeService.setEmployeeStatus(t.getId(), e.getId(), Employee.Status.DISABLED, "admin");
        assertThat(employeeService.getEmployee(t.getId(), "staff02").getStatus())
                .isEqualTo(Employee.Status.DISABLED);
        assertThat(auditLogRepository.findByTenantIdAndActionOrderByCreatedAtAsc(t.getId(), "EMPLOYEE_STATUS_CHANGED"))
                .isNotEmpty();
    }

    @Test
    void baseEntityCarriesTenantAndAuditFields() {
        Tenant t = newTenant();
        Employee e = employeeService.createEmployee(t.getId(), "staff03", "员工", "Passw0rd!", null);
        assertThat(e.getTenantId()).isEqualTo(t.getId());
        assertThat(e.getCreatedAt()).isNotNull();
        assertThat(e.getUpdatedAt()).isNotNull();
    }
}
