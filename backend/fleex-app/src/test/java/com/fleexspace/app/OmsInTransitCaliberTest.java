package com.fleexspace.app;

import com.fleexspace.inbound.domain.InboundLine;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.service.InventoryQueryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.OmsRole;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.permission.PermissionCatalog;
import com.fleexspace.platform.service.OmsAccountService;
import com.fleexspace.platform.service.OmsRoleService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * D-53-01（QA 第 53 轮，S2）：OMS 首页/库存报表在途口径以入库单据为源
 * （规格 §6.1：在途 = 已预报未收货 + 已收货未上架，逐行超收钳制；
 * 审核通过 SUBMITTED 起计，草稿/待审/驳回/取消中/已取消/已完成不计），
 * 不再汇总无生产写入方的账本 qty_in_transit 列；账号仓库范围收窄同口径
 * （TC-WP01-004），OMP/WMS 库存汇总 stockOf 的 inTransit 同源。
 */
@AutoConfigureMockMvc
class OmsInTransitCaliberTest extends AbstractIntegrationTest {

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired CustomerService customerService;
    @Autowired OmsAccountService accountService;
    @Autowired OmsRoleService roleService;
    @Autowired PermissionCatalog permissionCatalog;
    @Autowired InventoryRepository inventoryRepository;
    @Autowired InventoryQueryService inventoryQueryService;
    @Autowired InboundOrderRepository inboundOrderRepository;
    @Autowired InboundLineRepository inboundLineRepository;

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final long W1 = 91001L;
    private static final long W2 = 91002L;
    private static final long PRODUCT = 92001L;

    private record Fx(long tenantId, String admin, long customerId) {
    }

    /**
     * 造景：在途单据口径期望——W1：SUBMITTED 预报 7 未收货 = 7；
     * RECEIVING 预报 10/实收 6/上架 2 = 4+4 = 8。W2：RECEIVED 超收
     * 预报 5/实收 8/上架 3 = 0+5 = 5（超收钳制）；PUTAWAY_IN_PROGRESS
     * 预报 6/实收 6/上架 4 = 2。合计在途 22（W1 15 + W2 7）。
     * 非在途状态与他人客户单各预报 100 均不计；账本 qty_in_transit
     * 诱饵值 999/888 不得计入。在库 W1 10 + W2 6 = 16。
     */
    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        Tenant t = tenantService.createTenant("T-IT-" + n, "在途租户" + n, "5PAE");
        Long tid = t.getId();
        String admin = "it-admin-" + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "在途客户", "公司", "US", admin, "Init#9kQ2x",
                admin + "@example.com", "13800008888", true, Set.of(W1, W2),
                "cust@example.com", "13800008888"), "op");
        Customer other = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "他人客户", "公司", "US", "it-other-" + n, "Init#9kQ2x",
                "it-other-" + n + "@example.com", "13800008888", true, Set.of(W1, W2),
                "cust@example.com", "13800008888"), "op");

        saveLedger(tid, c.getId(), W1, 93001L, 10, 7, 3, 999);
        saveLedger(tid, c.getId(), W2, 93002L, 6, 6, 0, 888);

        saveInbound(tid, c.getId(), W1, InboundOrder.Status.SUBMITTED, 7, 0, 0, n);
        saveInbound(tid, c.getId(), W1, InboundOrder.Status.RECEIVING, 10, 6, 2, n);
        saveInbound(tid, c.getId(), W2, InboundOrder.Status.RECEIVED, 5, 8, 3, n);
        saveInbound(tid, c.getId(), W2, InboundOrder.Status.PUTAWAY_IN_PROGRESS, 6, 6, 4, n);
        for (InboundOrder.Status s : new InboundOrder.Status[]{
                InboundOrder.Status.DRAFT, InboundOrder.Status.PENDING_REVIEW,
                InboundOrder.Status.REJECTED, InboundOrder.Status.CANCELLING,
                InboundOrder.Status.CANCELLED, InboundOrder.Status.COMPLETED}) {
            saveInbound(tid, c.getId(), W1, s, 100, 0, 0, n);
        }
        saveInbound(tid, other.getId(), W1, InboundOrder.Status.SUBMITTED, 100, 0, 0, n);
        return new Fx(tid, admin, c.getId());
    }

    private void saveLedger(long tid, long customerId, long warehouseId, long locationId,
                            int total, int available, int locked, int qtyInTransitDecoy) {
        Inventory row = new Inventory();
        row.setTenantId(tid);
        row.setCustomerId(customerId);
        row.setWarehouseId(warehouseId);
        row.setProductId(PRODUCT);
        row.setLocationId(locationId);
        row.setBatchNo(LocalDate.now());
        row.setQtyTotal(total);
        row.setQtyAvailable(available);
        row.setQtyLocked(locked);
        row.setQtyInTransit(qtyInTransitDecoy);
        inventoryRepository.save(row);
    }

    private void saveInbound(long tid, long customerId, long warehouseId, InboundOrder.Status status,
                             int forecast, int received, int putaway, int n) {
        InboundOrder o = new InboundOrder();
        o.setTenantId(tid);
        o.setDocNo("IT-" + n + "-" + status + "-" + warehouseId + "-" + customerId);
        o.setCustomerId(customerId);
        o.setWarehouseId(warehouseId);
        o.setArrivalType(InboundOrder.ArrivalType.EXPRESS_PARCEL);
        o.setStatus(status);
        o = inboundOrderRepository.save(o);
        InboundLine line = new InboundLine();
        line.setTenantId(tid);
        line.setInboundOrderId(o.getId());
        line.setProductId(PRODUCT);
        line.setForecastQty(forecast);
        line.setReceivedQty(received);
        line.setPutawayQty(putaway);
        inboundLineRepository.save(line);
    }

    @Test
    void reportStock_inTransitFromInboundDocumentsNotLedgerColumn() throws Exception {
        Fx fx = scenario();
        mockMvc.perform(get("/api/oms/report/stock")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", fx.admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.stockInWarehouse").value(16))
                .andExpect(jsonPath("$.data.stockInTransit").value(22))
                .andExpect(jsonPath("$.data.stockTotalOmsCaliber").value(38));
        // OMP/WMS 库存汇总同源：逐仓 inTransit 为单据口径，不读账本诱饵列
        assertThat(inventoryQueryService.stockOf(fx.tenantId(), fx.customerId(), W1, PRODUCT)
                .inTransit()).isEqualTo(15);
        assertThat(inventoryQueryService.stockOf(fx.tenantId(), fx.customerId(), W2, PRODUCT)
                .inTransit()).isEqualTo(7);
    }

    @Test
    void reportStock_subAccountWarehouseScopeNarrowsInTransit() throws Exception {
        Fx fx = scenario();
        int n = SEQ.incrementAndGet();
        String stockNodeCode = permissionCatalog.findByPath(
                PermissionCatalog.Tree.OMS, "仓储服务", "产品库存").code();
        OmsRole role = roleService.createRole(fx.tenantId(), fx.customerId(),
                "在途子角色" + n, Set.of(stockNodeCode), "op");
        String sub = "it-sub-" + n;
        accountService.createSubAccount(fx.tenantId(), fx.customerId(), sub, "Sub#1234x",
                role.getId(), sub + "@example.com", null, false, Set.of(W1));

        mockMvc.perform(get("/api/oms/report/stock")
                        .header("X-Tenant-Id", fx.tenantId()).param("account", sub))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.stockInWarehouse").value(10))
                .andExpect(jsonPath("$.data.stockInTransit").value(15))
                .andExpect(jsonPath("$.data.stockTotalOmsCaliber").value(25));
    }
}
