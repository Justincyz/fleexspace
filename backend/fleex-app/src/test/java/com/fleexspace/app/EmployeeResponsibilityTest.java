package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.api.omp.service.EmployeeResponsibilityService;
import com.fleexspace.billing.domain.RechargeOrder;
import com.fleexspace.billing.repo.RechargeOrderRepository;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.service.AuthTokenService;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.AuthSession;
import com.fleexspace.platform.domain.Employee;
import com.fleexspace.platform.domain.EmployeeCustomerBinding;
import com.fleexspace.platform.domain.PlatformRole;
import com.fleexspace.platform.repo.EmployeeCustomerBindingChangeRepository;
import com.fleexspace.platform.repo.EmployeeCustomerBindingRepository;
import com.fleexspace.platform.repo.EmployeeRepository;
import com.fleexspace.platform.service.EmployeeService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P0011 员工停用客户绑定转交（TC-WP01-011 后端口径）：上级维护、客户绑定权限、
 * 停用预览/确认/紧急停用、唯一可见人三维、目标可达、兜底解析、并发复检、
 * 幂等、重新启用不拉回、绑定唯一约束撞库。服务级为主 + REST 面抽验。
 */
@AutoConfigureMockMvc
class EmployeeResponsibilityTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String EMP_PW = "Emp#9kQ2xYz";
    private static final EmployeeResponsibilityService.Actor SYS =
            EmployeeResponsibilityService.Actor.system();

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired EmployeeService employeeService;
    @Autowired EmployeeResponsibilityService responsibilityService;
    @Autowired CustomerService customerService;
    @Autowired EmployeeRepository employeeRepository;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired EmployeeCustomerBindingRepository bindingRepository;
    @Autowired EmployeeCustomerBindingChangeRepository changeRepository;
    @Autowired InboundOrderRepository inboundOrderRepository;
    @Autowired FeeDocumentRepository feeDocumentRepository;
    @Autowired RechargeOrderRepository rechargeOrderRepository;
    @Autowired AuthTokenService authTokenService;

    private long newTenant() {
        int n = SEQ.incrementAndGet();
        return tenantService.createTenant("T-P11-" + n, "P0011租户" + n, "5PAE").getId();
    }

    private Employee employee(long tid, String account) {
        return employeeService.createEmployee(tid, account, "员工" + account, EMP_PW, null);
    }

    private Employee employee(long tid, String account, Long superiorId) {
        return employeeService.createEmployee(tid, account, "员工" + account, EMP_PW, null, superiorId);
    }

    private Employee reload(long tid, long employeeId) {
        return employeeRepository.findByTenantIdAndId(tid, employeeId).orElseThrow();
    }

    private void scopes(long tid, long employeeId, Set<Long> wms, Set<Long> omp, Set<Long> customers) {
        Employee e = reload(tid, employeeId);
        e.setWmsVisibleWarehouseIds(new java.util.HashSet<>(wms));
        e.setOmpVisibleWarehouseIds(new java.util.HashSet<>(omp));
        e.setVisibleCustomerIds(new java.util.HashSet<>(customers));
        employeeRepository.save(e);
    }

    private void forceStatus(long tid, long employeeId, Employee.Status status) {
        Employee e = reload(tid, employeeId);
        e.setStatus(status);
        employeeRepository.save(e);
    }

    private Customer customer(long tid, String tag, Set<Long> usableWarehouses) {
        int n = SEQ.incrementAndGet();
        String admin = "p11cust" + tag + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "P0011客户" + tag + n, "Co.", "US", admin, "Cust!23456789",
                admin + "@example.com", "18900001111", true, usableWarehouses,
                admin + "@example.com", "18900001111"), "op");
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, "op");
        return customerService.getCustomer(tid, c.getId());
    }

    private Warehouse warehouse(long tid, String code) {
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode(code);
        w.setName("仓" + code);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        return warehouseRepository.save(w);
    }

    private void bind(long tid, long customerId, long employeeId) {
        responsibilityService.setCustomerBinding(tid, customerId, employeeId, SYS);
    }

    private Long boundEmployee(long tid, long customerId) {
        return bindingRepository.findByTenantIdAndCustomerId(tid, customerId)
                .map(EmployeeCustomerBinding::getEmployeeId).orElse(null);
    }

    private EmployeeResponsibilityService.Actor actor(Employee e, Set<String> perms) {
        return new EmployeeResponsibilityService.Actor(e.getId(), e.getAccount(), false, perms);
    }

    private void inbound(long tid, long customerId, long warehouseId, InboundOrder.Status status) {
        InboundOrder o = new InboundOrder();
        o.setTenantId(tid);
        o.setDocNo("IB-P11-" + SEQ.incrementAndGet());
        o.setCustomerId(customerId);
        o.setWarehouseId(warehouseId);
        o.setArrivalType(InboundOrder.ArrivalType.CARTON);
        o.setStatus(status);
        inboundOrderRepository.save(o);
    }

    // ---------------------------------------------------------- 上级维护

    @Test
    void superiorMaintenance_validationCountsAndFilters() throws Exception {
        long tid = newTenant();
        Employee boss = employee(tid, "p11-boss-a");
        Employee emp = employee(tid, "p11-emp-a", boss.getId());
        Employee sub = employee(tid, "p11-sub-a", emp.getId());

        // 视图回读：上级账号/直属下属数
        var view = responsibilityService.employeeView(tid, reload(tid, emp.getId()));
        assertEquals(boss.getId(), view.superiorEmployeeId());
        assertEquals("p11-boss-a", view.superiorAccount());
        assertEquals(1, view.directSubordinateCount());

        // 非本人 / 防环（下属不可为上级）/ 停用上级不可指派
        BizException self = assertThrows(BizException.class, () ->
                responsibilityService.setSuperior(tid, emp.getId(), emp.getId(), SYS));
        assertTrue(self.getMessage().contains("自己"), self.getMessage());
        BizException cycle = assertThrows(BizException.class, () ->
                responsibilityService.setSuperior(tid, boss.getId(), sub.getId(), SYS));
        assertTrue(cycle.getMessage().contains("成环"), cycle.getMessage());
        Employee off = employee(tid, "p11-off-a");
        forceStatus(tid, off.getId(), Employee.Status.DISABLED);
        BizException disabled = assertThrows(BizException.class, () ->
                responsibilityService.setSuperior(tid, emp.getId(), off.getId(), SYS));
        assertTrue(disabled.getMessage().contains("已停用"), disabled.getMessage());
        // 无员工管理权限的令牌员工不可维护上级
        BizException forbidden = assertThrows(BizException.class, () ->
                responsibilityService.setSuperior(tid, emp.getId(), null, actor(emp, Set.of())));
        assertEquals(ErrorCode.FORBIDDEN, forbidden.errorCode());

        // 清除上级 + REST 未设上级筛选
        responsibilityService.setSuperior(tid, emp.getId(), null, SYS);
        assertNull(reload(tid, emp.getId()).getSuperiorEmployeeId());
        String resp = mockMvc.perform(get("/api/omp/employees").header("X-Tenant-Id", tid)
                        .param("withoutSuperior", "true"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode items = MAPPER.readTree(resp).path("data").path("items");
        boolean empListed = false;
        for (JsonNode item : items) {
            assertTrue(item.path("superiorEmployeeId").isNull(), item.toString());
            if (item.path("id").asLong() == emp.getId()) {
                empListed = true;
            }
        }
        assertTrue(empListed);
        // 直属下属筛选
        mockMvc.perform(get("/api/omp/employees").header("X-Tenant-Id", tid)
                        .param("superiorEmployeeId", String.valueOf(emp.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].account").value("p11-sub-a"));
    }

    // ---------------------------------------------------------- 绑定维护

    @Test
    void bindingMaintenance_permissionsWarningsAndTrace() {
        long tid = newTenant();
        Warehouse w1 = warehouse(tid, "P11W1-" + SEQ.incrementAndGet());
        Warehouse w2 = warehouse(tid, "P11W2-" + SEQ.incrementAndGet());
        Employee boss = employee(tid, "p11-boss-b");
        Employee emp = employee(tid, "p11-emp-b", boss.getId());
        Employee other = employee(tid, "p11-other-b");
        Customer cust = customer(tid, "B", Set.of(w1.getId(), w2.getId()));
        Customer cust2 = customer(tid, "B2", Set.of());

        // 未绑定显式状态 + 未绑定清单
        assertNull(responsibilityService.getCustomerBinding(tid, cust.getId()).employeeId());
        assertEquals(2, responsibilityService.pageBindings(tid, null, true, 0, 50).total());

        // 目标 OMP 可见仓不覆盖可用仓 → 警告不拦；绑定成功
        scopes(tid, emp.getId(), Set.of(), Set.of(w1.getId()), Set.of());
        var bound = responsibilityService.setCustomerBinding(tid, cust.getId(), emp.getId(), SYS);
        assertEquals(emp.getId(), bound.employeeId());
        assertEquals(1, bound.warnings().size());
        assertTrue(bound.warnings().get(0).contains("可用仓"), bound.warnings().toString());
        assertEquals(1, responsibilityService.employeeView(tid, reload(tid, emp.getId()))
                .boundCustomerCount());

        // 负责员工本人不得自解绑；无关员工不得改绑
        BizException selfUnbind = assertThrows(BizException.class, () ->
                responsibilityService.setCustomerBinding(tid, cust.getId(), null, actor(emp, Set.of())));
        assertEquals(ErrorCode.FORBIDDEN, selfUnbind.errorCode());
        assertTrue(selfUnbind.getMessage().contains("自解绑"), selfUnbind.getMessage());
        assertThrows(BizException.class, () ->
                responsibilityService.setCustomerBinding(tid, cust.getId(), other.getId(),
                        actor(other, Set.of())));

        // 直属上级可改绑直属下属名下客户
        var rebound = responsibilityService.setCustomerBinding(
                tid, cust.getId(), other.getId(), actor(boss, Set.of()));
        assertEquals(other.getId(), rebound.employeeId());

        // 目标可见客户维不可达 → 拒绝绑定
        scopes(tid, emp.getId(), Set.of(), Set.of(), Set.of(cust2.getId()));
        BizException invisible = assertThrows(BizException.class, () ->
                responsibilityService.setCustomerBinding(tid, cust.getId(), emp.getId(), SYS));
        assertTrue(invisible.getMessage().contains("看不见该客户"), invisible.getMessage());

        // 管理员解绑 + 逐条留痕（绑/改绑/解绑三条）
        responsibilityService.setCustomerBinding(tid, cust.getId(), null, SYS);
        assertNull(boundEmployee(tid, cust.getId()));
        var changes = changeRepository.findByTenantIdAndCustomerIdOrderByIdAsc(tid, cust.getId());
        assertEquals(3, changes.size());
        assertEquals("MANUAL_BIND", changes.get(0).getTrigger().name());
        assertEquals("MANUAL_REBIND", changes.get(1).getTrigger().name());
        assertEquals("MANUAL_UNBIND", changes.get(2).getTrigger().name());
    }

    @Test
    void bindingUniqueConstraint_collisionTranslates() {
        long tid = newTenant();
        Employee a = employee(tid, "p11-uniq-a");
        Employee b = employee(tid, "p11-uniq-b");
        Customer cust = customer(tid, "U", Set.of());
        bind(tid, cust.getId(), a.getId());
        EmployeeCustomerBinding dup = new EmployeeCustomerBinding();
        dup.setTenantId(tid);
        dup.setCustomerId(cust.getId());
        dup.setEmployeeId(b.getId());
        DataIntegrityViolationException ex = assertThrows(DataIntegrityViolationException.class,
                () -> bindingRepository.saveAndFlush(dup));
        // 撞库异常链含约束名，翻译层据此回业务文案（翻译断言见 DataIntegrityTranslationTest）
        StringBuilder chain = new StringBuilder();
        for (Throwable t = ex; t != null; t = t.getCause()) {
            chain.append(t.getMessage()).append('\n');
        }
        assertTrue(chain.toString().contains("uq_platform_employee_customer_binding_customer"),
                chain.toString());
    }

    // ---------------------------------------------------------- 停用转交解析链

    @Test
    void disable_directSuperiorTransfer_inFlightCount_idempotent_reenableNoPullBack() {
        long tid = newTenant();
        Warehouse w = warehouse(tid, "P11WD-" + SEQ.incrementAndGet());
        Employee boss = employee(tid, "p11-boss-d");
        Employee emp = employee(tid, "p11-emp-d", boss.getId());
        Customer cust = customer(tid, "D", Set.of(w.getId()));
        bind(tid, cust.getId(), emp.getId());
        inbound(tid, cust.getId(), w.getId(), InboundOrder.Status.SUBMITTED);
        inbound(tid, cust.getId(), w.getId(), InboundOrder.Status.COMPLETED);
        FeeDocument fee = new FeeDocument();
        fee.setTenantId(tid);
        fee.setDocNo("FD-P11-" + SEQ.incrementAndGet());
        fee.setSourceType(FeeDocument.SourceType.INBOUND);
        fee.setSourceId(1L);
        fee.setCustomerId(cust.getId());
        fee.setWarehouseId(w.getId());
        fee.setStatus(FeeDocument.Status.UNBILLED);
        feeDocumentRepository.save(fee);
        RechargeOrder recharge = new RechargeOrder();
        recharge.setTenantId(tid);
        recharge.setDocNo("RC-P11-" + SEQ.incrementAndGet());
        recharge.setCustomerId(cust.getId());
        recharge.setCurrency("USD");
        recharge.setAmount(new BigDecimal("100.0000"));
        recharge.setStatus(RechargeOrder.Status.PENDING);
        rechargeOrderRepository.save(recharge);

        var preview = responsibilityService.previewDisable(tid, emp.getId(), null, null, SYS);
        assertTrue(preview.canDisable(), preview.blockers().toString());
        assertEquals("DIRECT_SUPERIOR", preview.transferTarget().resolution());
        assertEquals(boss.getId(), preview.transferTarget().employeeId());
        assertEquals(1, preview.boundCustomerCount());
        // 在途 = 入库 SUBMITTED 1 + 费用单 UNBILLED 1 + 充值 PENDING 1；COMPLETED 不计
        assertEquals(3, preview.inFlightDocumentCount());
        assertEquals(3, preview.transferCustomers().get(0).inFlightDocumentCount());
        assertTrue(preview.transferCustomers().get(0).reachable());

        var result = responsibilityService.disable(tid, emp.getId(), null, null, SYS);
        assertFalse(result.alreadyDisabled());
        assertEquals(1, result.transferredCustomerCount());
        assertNotNull(result.transferBatchNo());
        assertEquals(boss.getId(), boundEmployee(tid, cust.getId()));
        assertEquals(Employee.Status.DISABLED, reload(tid, emp.getId()).getStatus());
        var changes = changeRepository.findByTenantIdAndTransferBatchNoOrderByIdAsc(
                tid, result.transferBatchNo());
        assertEquals(1, changes.size());
        assertEquals("DISABLE_TRANSFER", changes.get(0).getTrigger().name());

        // 幂等：重复停用不重复转交
        var again = responsibilityService.disable(tid, emp.getId(), null, null, SYS);
        assertTrue(again.alreadyDisabled());
        assertEquals(0, again.transferredCustomerCount());
        assertEquals(boss.getId(), boundEmployee(tid, cust.getId()));

        // 重新启用不拉回
        responsibilityService.enableEmployee(tid, emp.getId(), SYS);
        assertEquals(Employee.Status.ENABLED, reload(tid, emp.getId()).getStatus());
        assertEquals(boss.getId(), boundEmployee(tid, cust.getId()));
    }

    @Test
    void disable_disabledSuperiorSkippedToNearestEnabledAncestor() {
        long tid = newTenant();
        Employee grand = employee(tid, "p11-grand-e");
        Employee boss = employee(tid, "p11-boss-e", grand.getId());
        Employee emp = employee(tid, "p11-emp-e", boss.getId());
        Customer cust = customer(tid, "E", Set.of());
        bind(tid, cust.getId(), emp.getId());
        forceStatus(tid, boss.getId(), Employee.Status.DISABLED);

        var preview = responsibilityService.previewDisable(tid, emp.getId(), null, null, SYS);
        assertTrue(preview.canDisable(), preview.blockers().toString());
        assertEquals("NEAREST_ENABLED_ANCESTOR", preview.transferTarget().resolution());
        assertEquals(grand.getId(), preview.transferTarget().employeeId());
        assertTrue(preview.warnings().stream().anyMatch(s -> s.contains("已停用")),
                preview.warnings().toString());

        responsibilityService.disable(tid, emp.getId(), null, null, SYS);
        assertEquals(grand.getId(), boundEmployee(tid, cust.getId()));
    }

    @Test
    void disable_noSuperior_fallbackMissingBlocks_thenDesignateInConfirm() {
        long tid = newTenant();
        Employee emp = employee(tid, "p11-emp-f");
        Employee fallback = employee(tid, "p11-fallback-f");
        Customer cust = customer(tid, "F", Set.of());
        bind(tid, cust.getId(), emp.getId());

        var preview = responsibilityService.previewDisable(tid, emp.getId(), null, null, SYS);
        assertFalse(preview.canDisable());
        assertNull(preview.transferTarget());
        assertTrue(preview.blockers().stream()
                .anyMatch(b -> b.code().equals("FALLBACK_NOT_DESIGNATED")), preview.blockers().toString());

        BizException blocked = assertThrows(BizException.class, () ->
                responsibilityService.disable(tid, emp.getId(), null, null, SYS));
        assertEquals(ErrorCode.EMPLOYEE_DISABLE_BLOCKED, blocked.errorCode());
        // 拦截时不转交、不变更状态
        assertEquals(emp.getId(), boundEmployee(tid, cust.getId()));
        assertEquals(Employee.Status.ENABLED, reload(tid, emp.getId()).getStatus());

        // 确认时同事务指定兜底 → 转交至兜底且兜底落定
        var result = responsibilityService.disable(tid, emp.getId(), null, fallback.getId(), SYS);
        assertEquals(fallback.getId(), result.transferTargetEmployeeId());
        assertEquals(fallback.getId(), boundEmployee(tid, cust.getId()));
        assertEquals(fallback.getId(), responsibilityService.getFallback(tid).employeeId());

        // 已有兜底时无上级员工停用直达兜底
        Employee emp2 = employee(tid, "p11-emp-f2");
        Customer cust2 = customer(tid, "F2", Set.of());
        bind(tid, cust2.getId(), emp2.getId());
        var preview2 = responsibilityService.previewDisable(tid, emp2.getId(), null, null, SYS);
        assertEquals("FALLBACK_ADMINISTRATOR", preview2.transferTarget().resolution());
        assertTrue(preview2.canDisable(), preview2.blockers().toString());
    }

    @Test
    void disable_fallbackSelf_requiresSuccessor() {
        long tid = newTenant();
        Employee fallback = employee(tid, "p11-fallback-g");
        Employee successor = employee(tid, "p11-successor-g");
        responsibilityService.setFallback(tid, fallback.getId(), SYS);
        Customer cust = customer(tid, "G", Set.of());
        bind(tid, cust.getId(), fallback.getId());

        var preview = responsibilityService.previewDisable(tid, fallback.getId(), null, null, SYS);
        assertFalse(preview.canDisable());
        assertTrue(preview.fallbackAdministrator());
        assertTrue(preview.blockers().stream()
                .anyMatch(b -> b.code().equals("FALLBACK_SUCCESSOR_REQUIRED")),
                preview.blockers().toString());
        assertThrows(BizException.class, () ->
                responsibilityService.disable(tid, fallback.getId(), null, null, SYS));
        assertEquals(Employee.Status.ENABLED, reload(tid, fallback.getId()).getStatus());

        var result = responsibilityService.disable(
                tid, fallback.getId(), null, successor.getId(), SYS);
        assertEquals(successor.getId(), boundEmployee(tid, cust.getId()));
        assertEquals(successor.getId(), responsibilityService.getFallback(tid).employeeId());
        assertEquals(successor.getId(), result.fallbackAdministratorId());
    }

    @Test
    void disable_targetUnreachable_customerAndWarehouse_manualFallbackRescues() {
        long tid = newTenant();
        Warehouse w1 = warehouse(tid, "P11WH1-" + SEQ.incrementAndGet());
        Warehouse w2 = warehouse(tid, "P11WH2-" + SEQ.incrementAndGet());
        Employee boss = employee(tid, "p11-boss-h");
        Employee emp = employee(tid, "p11-emp-h", boss.getId());
        Employee fallback = employee(tid, "p11-fallback-h");
        responsibilityService.setFallback(tid, fallback.getId(), SYS);
        Customer cust = customer(tid, "H", Set.of(w1.getId()));
        Customer otherCust = customer(tid, "H2", Set.of());
        bind(tid, cust.getId(), emp.getId());
        inbound(tid, cust.getId(), w1.getId(), InboundOrder.Status.SUBMITTED);

        // 上级可见客户维看不见绑定客户 → 不可达拦截
        scopes(tid, boss.getId(), Set.of(), Set.of(), Set.of(otherCust.getId()));
        var preview = responsibilityService.previewDisable(tid, emp.getId(), null, null, SYS);
        assertFalse(preview.canDisable());
        assertFalse(preview.transferCustomers().get(0).reachable());
        assertTrue(preview.blockers().stream()
                .anyMatch(b -> b.code().equals("TRANSFER_TARGET_UNREACHABLE")),
                preview.blockers().toString());
        assertThrows(BizException.class, () ->
                responsibilityService.disable(tid, emp.getId(), null, null, SYS));
        assertEquals(emp.getId(), boundEmployee(tid, cust.getId()));
        assertEquals(Employee.Status.ENABLED, reload(tid, emp.getId()).getStatus());

        // 客户维放开但 WMS 维看不见在途单据所在仓 → 仍不可达
        scopes(tid, boss.getId(), Set.of(w2.getId()), Set.of(), Set.of());
        var preview2 = responsibilityService.previewDisable(tid, emp.getId(), null, null, SYS);
        assertFalse(preview2.transferCustomers().get(0).reachable());
        assertTrue(preview2.transferCustomers().get(0).unreachableReasons().stream()
                .anyMatch(s -> s.contains("WMS_WAREHOUSE")), preview2.toString());

        // 改选兜底管理员（全可见）→ 可停用并转交至兜底
        var preview3 = responsibilityService.previewDisable(
                tid, emp.getId(), fallback.getId(), null, SYS);
        assertTrue(preview3.canDisable(), preview3.blockers().toString());
        assertEquals("MANUAL_FALLBACK", preview3.transferTarget().resolution());
        responsibilityService.disable(tid, emp.getId(), fallback.getId(), null, SYS);
        assertEquals(fallback.getId(), boundEmployee(tid, cust.getId()));

        // 改选非祖先非兜底员工被拒
        Employee emp2 = employee(tid, "p11-emp-h2", boss.getId());
        Employee stranger = employee(tid, "p11-stranger-h");
        assertThrows(BizException.class, () ->
                responsibilityService.previewDisable(tid, emp2.getId(), stranger.getId(), null, SYS));
    }

    // ---------------------------------------------------------- 唯一可见人

    @Test
    void soleVisible_threeDimensionsHit_emptySetMeansAllReachable() {
        long tid = newTenant();
        Warehouse w1 = warehouse(tid, "P11WI1-" + SEQ.incrementAndGet());
        Warehouse w2 = warehouse(tid, "P11WI2-" + SEQ.incrementAndGet());
        Customer c1 = customer(tid, "I1", Set.of());
        Customer c2 = customer(tid, "I2", Set.of());
        Employee a = employee(tid, "p11-sole-a");
        Employee b = employee(tid, "p11-sole-b");
        scopes(tid, a.getId(), Set.of(w1.getId()), Set.of(w2.getId()), Set.of(c1.getId()));
        scopes(tid, b.getId(), Set.of(w2.getId()), Set.of(w1.getId()), Set.of(c2.getId()));

        var preview = responsibilityService.previewDisable(tid, a.getId(), null, null, SYS);
        assertFalse(preview.canDisable());
        assertEquals(3, preview.interceptions().size(), preview.interceptions().toString());
        assertTrue(preview.interceptions().stream()
                .anyMatch(i -> i.dimension().equals("WMS_WAREHOUSE") && i.objectId().equals(w1.getId())));
        assertTrue(preview.interceptions().stream()
                .anyMatch(i -> i.dimension().equals("OMP_WAREHOUSE") && i.objectId().equals(w2.getId())));
        assertTrue(preview.interceptions().stream()
                .anyMatch(i -> i.dimension().equals("VISIBLE_CUSTOMER") && i.objectId().equals(c1.getId())));
        // 无绑定客户也拦截（与绑定无关），确认被拒且状态不变
        assertThrows(BizException.class, () ->
                responsibilityService.disable(tid, a.getId(), null, null, SYS));
        assertEquals(Employee.Status.ENABLED, reload(tid, a.getId()).getStatus());

        // 空集合 = 全部可达：新增全可见员工后三维唯一可见全部解除
        employee(tid, "p11-sole-c");
        var preview2 = responsibilityService.previewDisable(tid, a.getId(), null, null, SYS);
        assertTrue(preview2.interceptions().isEmpty(), preview2.interceptions().toString());
        assertTrue(preview2.canDisable(), preview2.blockers().toString());
    }

    @Test
    void disable_confirmRechecksAfterPreview_newBindingAndNewSoleVisible() {
        long tid = newTenant();
        Employee boss = employee(tid, "p11-boss-j");
        Employee emp = employee(tid, "p11-emp-j", boss.getId());
        Customer c1 = customer(tid, "J1", Set.of());
        Customer c2 = customer(tid, "J2", Set.of());
        bind(tid, c1.getId(), emp.getId());
        var preview = responsibilityService.previewDisable(tid, emp.getId(), null, null, SYS);
        assertEquals(1, preview.boundCustomerCount());
        // 预览后新绑客户：确认复检整批纳入
        bind(tid, c2.getId(), emp.getId());
        var result = responsibilityService.disable(tid, emp.getId(), null, null, SYS);
        assertEquals(2, result.transferredCustomerCount());
        assertEquals(boss.getId(), boundEmployee(tid, c1.getId()));
        assertEquals(boss.getId(), boundEmployee(tid, c2.getId()));

        // 预览可停用后数据范围变化产生唯一可见：确认复检拦截
        long tid2 = newTenant();
        Warehouse w1 = warehouse(tid2, "P11WJ1-" + SEQ.incrementAndGet());
        Warehouse w2 = warehouse(tid2, "P11WJ2-" + SEQ.incrementAndGet());
        Employee boss2 = employee(tid2, "p11-boss-j2");
        Employee emp2 = employee(tid2, "p11-emp-j2", boss2.getId());
        scopes(tid2, emp2.getId(), Set.of(w1.getId()), Set.of(), Set.of());
        var preview2 = responsibilityService.previewDisable(tid2, emp2.getId(), null, null, SYS);
        assertTrue(preview2.canDisable(), preview2.blockers().toString());
        scopes(tid2, boss2.getId(), Set.of(w2.getId()), Set.of(), Set.of());
        BizException blocked = assertThrows(BizException.class, () ->
                responsibilityService.disable(tid2, emp2.getId(), null, null, SYS));
        assertEquals(ErrorCode.EMPLOYEE_DISABLE_BLOCKED, blocked.errorCode());
        assertEquals(Employee.Status.ENABLED, reload(tid2, emp2.getId()).getStatus());
    }

    // ---------------------------------------------------------- 紧急停用

    @Test
    void emergencyDisable_transfersAndLandsVacuumTodos_permissions() {
        long tid = newTenant();
        Warehouse w1 = warehouse(tid, "P11WK1-" + SEQ.incrementAndGet());
        Warehouse w2 = warehouse(tid, "P11WK2-" + SEQ.incrementAndGet());
        Employee boss = employee(tid, "p11-boss-k");
        Employee emp = employee(tid, "p11-emp-k", boss.getId());
        Customer cust = customer(tid, "K", Set.of(w1.getId()));
        Customer otherCust = customer(tid, "K2", Set.of());
        bind(tid, cust.getId(), emp.getId());
        // emp WMS 维唯一可见 w1；boss 可见客户维看不见绑定客户（不可达）
        scopes(tid, emp.getId(), Set.of(w1.getId()), Set.of(), Set.of());
        scopes(tid, boss.getId(), Set.of(w2.getId()), Set.of(), Set.of(otherCust.getId()));
        var preview = responsibilityService.previewDisable(tid, emp.getId(), null, null, SYS);
        assertFalse(preview.canDisable());

        // 非最高管理员不可紧急停用；原因必填
        BizException forbidden = assertThrows(BizException.class, () ->
                responsibilityService.emergencyDisable(tid, emp.getId(), "紧急",
                        null, null, actor(boss, Set.of("OMP-4.1.7"))));
        assertEquals(ErrorCode.FORBIDDEN, forbidden.errorCode());
        assertThrows(BizException.class, () ->
                responsibilityService.emergencyDisable(tid, emp.getId(), "  ", null, null, SYS));

        var result = responsibilityService.emergencyDisable(
                tid, emp.getId(), "员工突发离职", null, null, SYS);
        assertTrue(result.emergency());
        assertEquals(Employee.Status.DISABLED, reload(tid, emp.getId()).getStatus());
        assertEquals(boss.getId(), boundEmployee(tid, cust.getId()));
        // 真空待办：WMS 仓唯一可见 1 + 绑定客户不可达 1
        assertEquals(2, result.vacuumTodoCount());
        var todos = responsibilityService.listVacuumTodos(tid, "PENDING", boss.getId(), SYS);
        assertEquals(2, todos.size());
        assertTrue(todos.stream().anyMatch(t -> t.dimension().equals("WMS_WAREHOUSE")
                && w1.getId().equals(t.warehouseId())));
        assertTrue(todos.stream().anyMatch(t -> t.dimension().equals("VISIBLE_CUSTOMER")
                && cust.getId().equals(t.customerId())));

        // 待办责任人出清 + 幂等
        long todoId = todos.get(0).id();
        var resolved = responsibilityService.resolveVacuumTodo(
                tid, todoId, "已扩数据范围", actor(boss, Set.of()));
        assertEquals("RESOLVED", resolved.status());
        var resolvedAgain = responsibilityService.resolveVacuumTodo(
                tid, todoId, null, actor(boss, Set.of()));
        assertEquals("RESOLVED", resolvedAgain.status());
        assertEquals(resolved.resolvedAt().toEpochMilli(), resolvedAgain.resolvedAt().toEpochMilli());
    }

    // ---------------------------------------------------------- REST 面

    @Test
    void restEndpoints_previewDisableFallbackBindingAndStatusLeg() throws Exception {
        long tid = newTenant();
        Employee boss = employee(tid, "p11-boss-r");
        Employee emp = employee(tid, "p11-emp-r", boss.getId());
        Customer cust = customer(tid, "R", Set.of());

        // 兜底读面未指定显式 null → 指定 → 回读
        mockMvc.perform(get("/api/omp/employees/responsibility-fallback").header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.employeeId").value(org.hamcrest.Matchers.nullValue()));
        mockMvc.perform(post("/api/omp/employees/responsibility-fallback").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employeeId\":" + boss.getId() + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.account").value("p11-boss-r"));

        // 绑定维护 + 清单 + 员工视图绑定数
        mockMvc.perform(post("/api/omp/customers/" + cust.getId() + "/responsible-employee")
                        .header("X-Tenant-Id", tid).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employeeId\":" + emp.getId() + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.employeeAccount").value("p11-emp-r"));
        mockMvc.perform(get("/api/omp/employee-customer-bindings").header("X-Tenant-Id", tid)
                        .param("employeeId", String.valueOf(emp.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].customerId").value(cust.getId().intValue()));
        mockMvc.perform(get("/api/omp/employees/" + emp.getId()).header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.boundCustomerCount").value(1))
                .andExpect(jsonPath("$.data.superiorAccount").value("p11-boss-r"))
                .andExpect(jsonPath("$.data.fallbackAdministrator").value(false));

        // 预览 → 确认停用
        mockMvc.perform(get("/api/omp/employees/" + emp.getId() + "/disable-preview")
                        .header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.canDisable").value(true))
                .andExpect(jsonPath("$.data.transferTarget.resolution").value("DIRECT_SUPERIOR"));
        mockMvc.perform(post("/api/omp/employees/" + emp.getId() + "/disable")
                        .header("X-Tenant-Id", tid).contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.transferredCustomerCount").value(1))
                .andExpect(jsonPath("$.data.status").value("DISABLED"));
        assertEquals(boss.getId(), boundEmployee(tid, cust.getId()));

        // status 端点 DISABLED 腿走同一拦截：唯一可见员工经 status 停用回 409
        long tid2 = newTenant();
        Warehouse w1 = warehouse(tid2, "P11WR1-" + SEQ.incrementAndGet());
        Warehouse w2 = warehouse(tid2, "P11WR2-" + SEQ.incrementAndGet());
        Employee sole = employee(tid2, "p11-sole-r");
        Employee peer = employee(tid2, "p11-peer-r");
        scopes(tid2, sole.getId(), Set.of(w1.getId()), Set.of(), Set.of());
        scopes(tid2, peer.getId(), Set.of(w2.getId()), Set.of(), Set.of());
        mockMvc.perform(post("/api/omp/employees/" + sole.getId() + "/status")
                        .header("X-Tenant-Id", tid2).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"DISABLED\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMPLOYEE_DISABLE_BLOCKED"));
        assertEquals(Employee.Status.ENABLED, reload(tid2, sole.getId()).getStatus());
    }

    @Test
    void restEmergencyDisable_tokenHighestAdminGate() throws Exception {
        long tid = newTenant();
        PlatformRole adminRole = employeeService.createRole(tid, "P0011最高管理员",
                Set.of("OMP-4.1.2", "OMP-4.2.2"), Set.of());
        Employee admin = employeeService.createEmployee(
                tid, "p11-admin-t", "管理员", EMP_PW, adminRole.getId());
        PlatformRole plainRole = employeeService.createRole(tid, "P0011普通角色",
                Set.of("OMP-4.1.7"), Set.of());
        Employee plain = employeeService.createEmployee(
                tid, "p11-plain-t", "普通员工", EMP_PW, plainRole.getId());
        Employee target = employee(tid, "p11-target-t");
        String adminToken = authTokenService.issueForEmployee(
                tid, admin, AuthSession.ClientEnd.OMP, "test").rawToken();
        String plainToken = authTokenService.issueForEmployee(
                tid, plain, AuthSession.ClientEnd.OMP, "test").rawToken();

        // 普通禁用权限不足以紧急停用
        mockMvc.perform(post("/api/omp/employees/" + target.getId() + "/emergency-disable")
                        .header("X-Tenant-Id", tid)
                        .header("Authorization", "Bearer " + plainToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"紧急\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        // 最高管理员（账号编辑+角色编辑）可紧急停用；无绑定无真空
        mockMvc.perform(post("/api/omp/employees/" + target.getId() + "/emergency-disable")
                        .header("X-Tenant-Id", tid)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"紧急处置\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.emergency").value(true))
                .andExpect(jsonPath("$.data.status").value("DISABLED"));
    }

    // ---------------------------------------------------------- A7/A8 分页与候选

    /**
     * 盘点 A7+A8：绑定清单服务端分页（items/total/page/size 与员工列表同形，
     * 筛选口径不变、软删客户不入清单、分页参数非法回 400）；员工候选专用
     * 端点全量下发不受员工列表 size=200 上限截断（205 名种子员工 + 2 名
     * 常规员工），status/keyword 可选收窄，视图不含 passwordHash。
     */
    @Test
    void bindingsPaginationAndEmployeeCandidates_a7a8() throws Exception {
        long tid = newTenant();
        Employee empA = employee(tid, "p11-cand-a");
        employee(tid, "p11-cand-b");
        Customer c1 = customer(tid, "PG1", Set.of());
        Customer c2 = customer(tid, "PG2", Set.of());
        Customer c3 = customer(tid, "PG3", Set.of());
        Customer c4 = customer(tid, "PG4", Set.of());
        Customer c5 = customer(tid, "PG5", Set.of());
        bind(tid, c1.getId(), empA.getId());
        bind(tid, c3.getId(), empA.getId());
        customerService.softDeleteCustomer(tid, c5.getId(), "op");

        // 全量分页：宇宙 = 未软删客户 4 行，id 升序逐页不重不漏
        mockMvc.perform(get("/api/omp/employee-customer-bindings").header("X-Tenant-Id", tid)
                        .param("page", "0").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(4))
                .andExpect(jsonPath("$.data.page").value(0))
                .andExpect(jsonPath("$.data.size").value(2))
                .andExpect(jsonPath("$.data.items.length()").value(2))
                .andExpect(jsonPath("$.data.items[0].customerId").value(c1.getId().intValue()))
                .andExpect(jsonPath("$.data.items[0].employeeAccount").value("p11-cand-a"))
                .andExpect(jsonPath("$.data.items[1].customerId").value(c2.getId().intValue()))
                .andExpect(jsonPath("$.data.items[1].employeeId")
                        .value(org.hamcrest.Matchers.nullValue()));
        mockMvc.perform(get("/api/omp/employee-customer-bindings").header("X-Tenant-Id", tid)
                        .param("page", "1").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(4))
                .andExpect(jsonPath("$.data.items[0].customerId").value(c3.getId().intValue()))
                .andExpect(jsonPath("$.data.items[1].customerId").value(c4.getId().intValue()));
        // 越界页：空 items、total 不变
        mockMvc.perform(get("/api/omp/employee-customer-bindings").header("X-Tenant-Id", tid)
                        .param("page", "9").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(4))
                .andExpect(jsonPath("$.data.items.length()").value(0));
        // 未绑定筛选分页
        mockMvc.perform(get("/api/omp/employee-customer-bindings").header("X-Tenant-Id", tid)
                        .param("unboundOnly", "true").param("page", "0").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.items[0].customerId").value(c2.getId().intValue()));
        // 按员工筛选分页
        mockMvc.perform(get("/api/omp/employee-customer-bindings").header("X-Tenant-Id", tid)
                        .param("employeeId", String.valueOf(empA.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.items[1].customerId").value(c3.getId().intValue()));
        // 筛选互斥与分页参数非法：400 明示不静默钳制
        mockMvc.perform(get("/api/omp/employee-customer-bindings").header("X-Tenant-Id", tid)
                        .param("employeeId", String.valueOf(empA.getId()))
                        .param("unboundOnly", "true"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/omp/employee-customer-bindings").header("X-Tenant-Id", tid)
                        .param("size", "201"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/omp/employee-customer-bindings").header("X-Tenant-Id", tid)
                        .param("size", "0"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/omp/employee-customer-bindings").header("X-Tenant-Id", tid)
                        .param("page", "-1"))
                .andExpect(status().isBadRequest());

        // 候选全量：直落 205 名种子员工（绕过建号哈希，仅验候选集完整性）
        for (int i = 0; i < 205; i++) {
            Employee seed = new Employee();
            seed.setTenantId(tid);
            seed.setAccount(String.format("cand-%03d", i));
            seed.setName("候选员工" + i);
            seed.setPasswordHash("x");
            seed.setStatus(i == 0 ? Employee.Status.DISABLED : Employee.Status.ENABLED);
            employeeRepository.save(seed);
        }
        mockMvc.perform(get("/api/omp/employees/candidates").header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(207))
                .andExpect(jsonPath("$.data[206].account").value("cand-204"))
                .andExpect(jsonPath("$.data[0].passwordHash").doesNotExist());
        mockMvc.perform(get("/api/omp/employees/candidates").header("X-Tenant-Id", tid)
                        .param("status", "ENABLED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(206));
        mockMvc.perform(get("/api/omp/employees/candidates").header("X-Tenant-Id", tid)
                        .param("keyword", "cand-20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(5))
                .andExpect(jsonPath("$.data[4].account").value("cand-204"));
    }
}
