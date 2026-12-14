package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.PutawayOrder;
import com.fleexspace.inbound.domain.RelabelWorkRecord;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inbound.repo.PutawayOrderRepository;
import com.fleexspace.inbound.repo.RelabelWorkRecordRepository;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.outbound.domain.InterceptionRequest;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.repo.InterceptionRequestRepository;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.platform.domain.Employee;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.repo.EmployeeRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 首页汇总读面（WP-10 盘点 #1–#5，规格 §6.1/§9.2）：
 * OMS report/stock approvedProductCount（已审核在册、退役/待审/驳回不计）；
 * OMP home/summary 全租户四卡 + 有可用库存 SKU 数 + 在库总数（不含在途）；
 * WMS home/summary 当前仓库两值 + 队列计数（待收货/待上架/待出库/截单/换标，
 * 状态集合后端单点，终态与他仓不计）。
 */
@AutoConfigureMockMvc
class HomeSummaryEndpointsTest extends AbstractIntegrationTest {

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired CustomerService customerService;
    @Autowired CustomerRepository customerRepository;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired ZoneRepository zoneRepository;
    @Autowired LocationRepository locationRepository;
    @Autowired ProductRepository productRepository;
    @Autowired EmployeeRepository employeeRepository;
    @Autowired InventoryRepository inventoryRepository;
    @Autowired InboundOrderRepository inboundOrderRepository;
    @Autowired PutawayOrderRepository putawayOrderRepository;
    @Autowired RelabelWorkRecordRepository relabelWorkRecordRepository;
    @Autowired OutboundOrderRepository outboundOrderRepository;
    @Autowired InterceptionRequestRepository interceptionRequestRepository;

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private JsonNode data(String path, Long tid, String... params) throws Exception {
        var req = get(path).header("X-Tenant-Id", tid);
        for (int i = 0; i < params.length; i += 2) {
            req = req.param(params[i], params[i + 1]);
        }
        String body = mockMvc.perform(req).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(body).path("data");
    }

    private Customer customer(Long tid, String admin) {
        return customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "首页客户", "公司", "US", admin, "Init#9kQ2x",
                admin + "@example.com", "13800008888", true, Set.of(),
                "cust@example.com", "13800008888"), "op");
    }

    private Warehouse warehouse(Long tid, String code, boolean enabled) {
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode(code);
        w.setName(code + "仓");
        w.setCurrency("USD");
        w.setTimezone("UTC");
        w.setEnabled(enabled);
        return warehouseRepository.save(w);
    }

    private Product product(Long tid, Long customerId, String sku, Product.Status status, boolean retired) {
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(customerId);
        p.setSku(sku);
        p.setName(sku);
        p.setStatus(status);
        p.setRetired(retired);
        return productRepository.save(p);
    }

    private void stock(Long tid, Long customerId, Long warehouseId, Long productId,
                       int total, int available) {
        Inventory row = new Inventory();
        row.setTenantId(tid);
        row.setCustomerId(customerId);
        row.setWarehouseId(warehouseId);
        row.setProductId(productId);
        row.setLocationId(93001L);
        row.setBatchNo(LocalDate.now());
        row.setQtyTotal(total);
        row.setQtyAvailable(available);
        row.setQtyLocked(total - available);
        inventoryRepository.save(row);
    }

    private InboundOrder inbound(Long tid, Long customerId, Long warehouseId,
                                 String docNo, InboundOrder.Status status) {
        InboundOrder o = new InboundOrder();
        o.setTenantId(tid);
        o.setDocNo(docNo);
        o.setCustomerId(customerId);
        o.setWarehouseId(warehouseId);
        o.setArrivalType(InboundOrder.ArrivalType.CARTON);
        o.setStatus(status);
        return inboundOrderRepository.save(o);
    }

    @Test
    void homeSummaries_ompWmsOms_calibersAndQueues() throws Exception {
        int n = SEQ.incrementAndGet();
        Tenant t = tenantService.createTenant("T-HOME-" + n, "首页租户" + n, "5PAE");
        Long tid = t.getId();
        String admin = "home-admin-" + n;

        // 客户：可用 1（主客户）+ 待激活 1 + 停用 1 + 软删 1（不计总数）
        Customer main = customer(tid, admin);
        main.setStatus(Customer.Status.ACTIVE);
        customerRepository.save(main);
        Customer pending = customer(tid, "home-p-" + n);
        pending.setStatus(Customer.Status.PENDING_ACTIVATION);
        customerRepository.save(pending);
        Customer disabled = customer(tid, "home-d-" + n);
        disabled.setStatus(Customer.Status.DISABLED);
        customerRepository.save(disabled);
        Customer deleted = customer(tid, "home-x-" + n);
        deleted.setDeleted(true);
        customerRepository.save(deleted);

        // 仓/区/位：仓 2（启用 1）、区 2（启用 1）、位 3（启用 2）
        Warehouse wh1 = warehouse(tid, "HOMEWH1-" + n, true);
        Warehouse wh2 = warehouse(tid, "HOMEWH2-" + n, false);
        Zone z1 = new Zone();
        z1.setTenantId(tid);
        z1.setWarehouseId(wh1.getId());
        z1.setCode("Z1");
        z1.setType(Zone.ZoneType.POSITIVE);
        z1.setEnabled(true);
        zoneRepository.save(z1);
        Zone z2 = new Zone();
        z2.setTenantId(tid);
        z2.setWarehouseId(wh1.getId());
        z2.setCode("Z2");
        z2.setType(Zone.ZoneType.POSITIVE);
        z2.setEnabled(false);
        zoneRepository.save(z2);
        for (int i = 0; i < 3; i++) {
            Location loc = new Location();
            loc.setTenantId(tid);
            loc.setZoneId(z1.getId());
            loc.setCode("L" + i);
            loc.setEnabled(i < 2);
            locationRepository.save(loc);
        }

        // 产品（主客户）：已审核在册 2、已审核退役 1、待审核 1、驳回 1
        Product p1 = product(tid, main.getId(), "HOME-SKU-1", Product.Status.APPROVED, false);
        Product p2 = product(tid, main.getId(), "HOME-SKU-2", Product.Status.APPROVED, false);
        product(tid, main.getId(), "HOME-SKU-3", Product.Status.APPROVED, true);
        product(tid, main.getId(), "HOME-SKU-4", Product.Status.PENDING_REVIEW, false);
        product(tid, main.getId(), "HOME-SKU-5", Product.Status.REJECTED, false);

        // 员工：启用 1 + 停用 1
        for (Employee.Status st : new Employee.Status[]{Employee.Status.ENABLED, Employee.Status.DISABLED}) {
            Employee e = new Employee();
            e.setTenantId(tid);
            e.setAccount("home-emp-" + st + "-" + n);
            e.setName("员工" + st);
            e.setPasswordHash("x");
            e.setStatus(st);
            employeeRepository.save(e);
        }

        // 库存：wh1 p1 可用 7/在库 10、p2 可用 0/在库 4（全锁定）；
        // wh2 p2 可用 3/在库 3。OMP 有可用 SKU=2、在库=17；WMS wh1 可用 SKU=1、在库=14。
        stock(tid, main.getId(), wh1.getId(), p1.getId(), 10, 7);
        stock(tid, main.getId(), wh1.getId(), p2.getId(), 4, 0);
        stock(tid, main.getId(), wh2.getId(), p2.getId(), 3, 3);

        // WMS 队列（wh1）：待收货 2（SUBMITTED+RECEIVING，COMPLETED 不计、wh2 不计）
        InboundOrder ib1 = inbound(tid, main.getId(), wh1.getId(), "HOME-IB1-" + n, InboundOrder.Status.SUBMITTED);
        inbound(tid, main.getId(), wh1.getId(), "HOME-IB2-" + n, InboundOrder.Status.RECEIVING);
        inbound(tid, main.getId(), wh1.getId(), "HOME-IB3-" + n, InboundOrder.Status.COMPLETED);
        inbound(tid, main.getId(), wh2.getId(), "HOME-IB4-" + n, InboundOrder.Status.SUBMITTED);
        // 待上架 2（PENDING+IN_PROGRESS，COMPLETED 不计）
        for (PutawayOrder.Status st : new PutawayOrder.Status[]{
                PutawayOrder.Status.PENDING, PutawayOrder.Status.IN_PROGRESS, PutawayOrder.Status.COMPLETED}) {
            PutawayOrder po = new PutawayOrder();
            po.setTenantId(tid);
            po.setDocNo("HOME-PA-" + st + "-" + n);
            po.setInboundOrderId(ib1.getId());
            po.setStatus(st);
            putawayOrderRepository.save(po);
        }
        // 待出库 2（PENDING+PICKING，SHIPPED/ABNORMAL_HOLD 不计）
        for (OutboundOrder.WmsStatus st : new OutboundOrder.WmsStatus[]{
                OutboundOrder.WmsStatus.PENDING, OutboundOrder.WmsStatus.PICKING,
                OutboundOrder.WmsStatus.SHIPPED, OutboundOrder.WmsStatus.ABNORMAL_HOLD}) {
            OutboundOrder o = new OutboundOrder();
            o.setTenantId(tid);
            o.setDocNo("HOME-OB-" + st + "-" + n);
            o.setCustomerId(main.getId());
            o.setWarehouseId(wh1.getId());
            o.setChannelCode("HOME-CH");
            o.setWmsStatus(st);
            outboundOrderRepository.save(o);
        }
        // 截单待处理 1（REQUESTED，COMPLETED 不计）
        for (InterceptionRequest.Status st : new InterceptionRequest.Status[]{
                InterceptionRequest.Status.REQUESTED, InterceptionRequest.Status.COMPLETED}) {
            InterceptionRequest r = new InterceptionRequest();
            r.setTenantId(tid);
            r.setDocNo("HOME-IC-" + st + "-" + n);
            r.setOutboundOrderId(1L);
            r.setCustomerId(main.getId());
            r.setWarehouseId(wh1.getId());
            r.setStage(InterceptionRequest.Stage.PRE_WAVE);
            r.setStatus(st);
            interceptionRequestRepository.save(r);
        }
        // 换标待处理 2（PENDING+PROCESSING，COMPLETED 不计）
        for (RelabelWorkRecord.Status st : new RelabelWorkRecord.Status[]{
                RelabelWorkRecord.Status.PENDING, RelabelWorkRecord.Status.PROCESSING,
                RelabelWorkRecord.Status.COMPLETED}) {
            RelabelWorkRecord r = new RelabelWorkRecord();
            r.setTenantId(tid);
            r.setDocNo("HOME-FR-" + st + "-" + n);
            r.setReturnOrderId(1L);
            r.setReturnLineId(1L);
            r.setCustomerId(main.getId());
            r.setWarehouseId(wh1.getId());
            r.setProductId(p1.getId());
            r.setPlannedQty(1);
            r.setStatus(st);
            relabelWorkRecordRepository.save(r);
        }

        // #1 OMS：approvedProductCount = 2（退役/待审/驳回不计）
        JsonNode oms = data("/api/oms/report/stock", tid, "account", admin);
        assertEquals(2, oms.path("approvedProductCount").asLong());

        // #2/#3/#4 OMP：全租户四卡 + 两值 + 口径名
        JsonNode omp = data("/api/omp/home/summary", tid);
        assertEquals("ALL_TENANT", omp.path("scope").asText());
        assertEquals(3, omp.path("customerTotal").asLong());
        assertEquals(1, omp.path("customerActive").asLong());
        assertEquals(1, omp.path("customerPending").asLong());
        assertEquals(1, omp.path("customerDisabled").asLong());
        assertEquals(2, omp.path("warehouseTotal").asLong());
        assertEquals(1, omp.path("warehouseEnabled").asLong());
        assertEquals(2, omp.path("zoneTotal").asLong());
        assertEquals(1, omp.path("zoneEnabled").asLong());
        assertEquals(3, omp.path("locationTotal").asLong());
        assertEquals(2, omp.path("locationEnabled").asLong());
        assertEquals(1, omp.path("pendingReviewProductCount").asLong());
        assertEquals(2, omp.path("employeeTotal").asLong());
        assertEquals(1, omp.path("employeeEnabled").asLong());
        assertEquals(2, omp.path("availableSkuCount").asLong());
        assertEquals(17, omp.path("stockInWarehouseTotal").asLong());
        assertEquals("有可用库存的SKU数（全租户）", omp.path("availableSkuCaliber").asText());
        assertEquals("在库总数（不含在途，全租户）", omp.path("stockInWarehouseCaliber").asText());

        // #2/#3/#5 WMS：当前仓库两值 + 队列计数
        JsonNode wms = data("/api/wms/home/summary", tid, "warehouseId", String.valueOf(wh1.getId()));
        assertEquals("WAREHOUSE", wms.path("scope").asText());
        assertEquals(wh1.getId().longValue(), wms.path("warehouseId").asLong());
        assertEquals(1, wms.path("availableSkuCount").asLong());
        assertEquals(14, wms.path("stockInWarehouseTotal").asLong());
        assertEquals(2, wms.path("pendingReceivingCount").asLong());
        assertEquals(2, wms.path("pendingPutawayCount").asLong());
        assertEquals(2, wms.path("pendingOutboundCount").asLong());
        assertEquals(1, wms.path("pendingInterceptionCount").asLong());
        assertEquals(2, wms.path("pendingRelabelCount").asLong());
    }
}
