package com.fleexspace.app;

import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.masterdata.service.WarehouseService;
import com.fleexspace.platform.domain.Employee;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.repo.AuditLogRepository;
import com.fleexspace.platform.service.EmployeeDataScopeService;
import com.fleexspace.platform.service.EmployeeService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TC-WP01-002：员工数据范围三维独立（WMS 可见仓 / OMP 可见仓 / 可见客户，规格 §8.2）——
 * 改一维不动另两维；可见客户维度永不拦截 WMS 作业（方法签名上即无客户参数）。
 * TC-WP01-011（部分）：员工禁用即时生效 + 状态变更写审计（名下单据接管落点依赖 WP-04/05 单据，另行标注）。
 */
class EmployeeDataScopeTest extends AbstractIntegrationTest {

    @Autowired
    TenantService tenantService;
    @Autowired
    EmployeeService employeeService;
    @Autowired
    EmployeeDataScopeService scopeService;
    @Autowired
    WarehouseService warehouseService;
    @Autowired
    CustomerService customerService;
    @Autowired
    AuditLogRepository auditLogRepository;

    private static final AtomicInteger SEQ = new AtomicInteger();

    private Tenant newTenant() {
        int n = SEQ.incrementAndGet();
        return tenantService.createTenant("T-DS-" + n, "范围租户" + n, "5PAE");
    }

    @Test
    void threeDimensions_areIndependent() {
        Tenant t = newTenant();
        Warehouse w1 = warehouseService.createWarehouse(t.getId(), "DSW1-" + SEQ.incrementAndGet(),
                "仓一", "USD", "UTC", null, "op");
        Warehouse w2 = warehouseService.createWarehouse(t.getId(), "DSW2-" + SEQ.incrementAndGet(),
                "仓二", "USD", "UTC", null, "op");
        Customer c1 = customerService.createCustomer(t.getId(), new CustomerService.CreateCustomerCommand(
                "客户一", "公司一", "US", "ds-admin-1-" + SEQ.incrementAndGet(), "Init#9kQ2x",
                "a1@example.com", "13800000001", true, Set.of(), "c1@example.com", "13800000001"), "op");
        Customer c2 = customerService.createCustomer(t.getId(), new CustomerService.CreateCustomerCommand(
                "客户二", "公司二", "US", "ds-admin-2-" + SEQ.incrementAndGet(), "Init#9kQ2x",
                "a2@example.com", "13800000002", true, Set.of(), "c2@example.com", "13800000002"), "op");
        Employee emp = employeeService.createEmployee(t.getId(), "ds-emp-" + SEQ.incrementAndGet(),
                "范围员工", "Passw0rd!", null);

        // 未设范围 = 三维全放行（空集口径）
        assertThat(scopeService.canAccessWarehouse(emp, EmployeeDataScopeService.End.WMS, w1.getId())).isTrue();
        assertThat(scopeService.canAccessWarehouse(emp, EmployeeDataScopeService.End.OMP, w2.getId())).isTrue();
        assertThat(scopeService.canAccessCustomer(emp, c2.getId())).isTrue();

        employeeService.updateDataScope(t.getId(), emp.getId(),
                Set.of(w1.getId()), Set.of(w2.getId()), Set.of(c1.getId()), "op");
        Employee scoped = employeeService.getEmployee(t.getId(), emp.getAccount());

        // WMS 维只认 WMS 集，OMP 维只认 OMP 集——互不串扰
        assertThat(scopeService.canAccessWarehouse(scoped, EmployeeDataScopeService.End.WMS, w1.getId())).isTrue();
        assertThat(scopeService.canAccessWarehouse(scoped, EmployeeDataScopeService.End.WMS, w2.getId())).isFalse();
        assertThat(scopeService.canAccessWarehouse(scoped, EmployeeDataScopeService.End.OMP, w2.getId())).isTrue();
        assertThat(scopeService.canAccessWarehouse(scoped, EmployeeDataScopeService.End.OMP, w1.getId())).isFalse();
        // 客户维独立
        assertThat(scopeService.canAccessCustomer(scoped, c1.getId())).isTrue();
        assertThat(scopeService.canAccessCustomer(scoped, c2.getId())).isFalse();
        // WMS 作业只看 WMS 仓维：客户维收窄不拦截已授权仓的作业
        assertThat(scopeService.canDoWmsWork(scoped, w1.getId())).isTrue();
        assertThat(scopeService.canDoWmsWork(scoped, w2.getId())).isFalse();
        // 范围变更写审计
        assertThat(auditLogRepository.findByTenantIdAndActionOrderByCreatedAtAsc(
                t.getId(), "EMPLOYEE_DATA_SCOPE_CHANGED")).isNotEmpty();
    }

    @Test
    void disableEmployee_takesEffectImmediately_andIsAudited() {
        Tenant t = newTenant();
        Employee emp = employeeService.createEmployee(t.getId(), "ds-emp-dis-" + SEQ.incrementAndGet(),
                "待禁用员工", "Passw0rd!", null);
        employeeService.setEmployeeStatus(t.getId(), emp.getId(), Employee.Status.DISABLED, "op");
        Employee after = employeeService.getEmployee(t.getId(), emp.getAccount());
        assertThat(after.getStatus()).isEqualTo(Employee.Status.DISABLED);
        assertThat(auditLogRepository.findByTenantIdAndActionOrderByCreatedAtAsc(
                t.getId(), "EMPLOYEE_STATUS_CHANGED")).isNotEmpty();
    }
}
