package com.fleexspace.app;

import com.fleexspace.inbound.domain.InboundDiscrepancy;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.repo.InboundDiscrepancyRepository;
import com.fleexspace.inbound.repo.InboundLineRepository;
import com.fleexspace.inbound.service.InboundService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.outbound.domain.OutboundParcel;
import com.fleexspace.outbound.repo.OutboundParcelRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 联调轮·行级数据端点包·REST 级（frontend/README §16.6/§16.7 行级限制的后端侧收口）：
 * ① GET /api/wms/inbound-orders/{id}（契约 WMS v1.0.4 新增）：单头 + 明细行（预报/实收/已上架）
 *    + 差异/补收记录行；仓库维度——单据不属入参仓库按 404 处理；
 * ② GET /api/oms/outbound-orders/{id}（契约 OMS v1.0.3 变更）：新增 account 范围守卫，
 *    回订单 + 明细行 + 包裹行；跨客户 403、未知账号 404 ACCOUNT_NOT_FOUND；
 * ③ GET /api/wms/outbound-orders/{id}（契约 WMS v1.0.4 变更）：warehouseId 必填，
 *    回单头 + 停用标记 + 明细行 + 包裹行；跨仓 404。
 * 入库行进度量与包裹为直写造景：本类验详情端点的行级组装与范围语义，状态机由主链测试钉死。
 */
@AutoConfigureMockMvc
class LineDetailEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "line-op";

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    WarehouseRepository warehouseRepository;
    @Autowired
    CustomerService customerService;
    @Autowired
    ProductRepository productRepository;
    @Autowired
    InboundService inboundService;
    @Autowired
    InboundLineRepository inboundLineRepository;
    @Autowired
    InboundDiscrepancyRepository discrepancyRepository;
    @Autowired
    OutboundParcelRepository parcelRepository;

    private record Fx(long tenantId, long warehouseId, long otherWarehouseId, Customer customer,
                      Customer otherCustomer, Product sku, Product sku2) {
    }

    private Warehouse newWarehouse(long tid, String code) {
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode(code);
        w.setName(code);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        return warehouseRepository.save(w);
    }

    private Customer newCustomer(long tid, String account, Set<Long> warehouseIds) {
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "行级客户-" + account, "Line Co.", "US", account, "Line!234567",
                account + "@example.com", "18900000011", true,
                warehouseIds, account + "@example.com", "18900000011"), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);
        return c;
    }

    private Product newProduct(long tid, long customerId, String sku) {
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(customerId);
        p.setSku(sku);
        p.setName(sku);
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        return productRepository.save(p);
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-LINE-" + n, "行级租户" + n, "5PAE").getId();
        Warehouse w = newWarehouse(tid, "LINEWH" + n);
        Warehouse w2 = newWarehouse(tid, "LINEWHX" + n);
        Customer customer = newCustomer(tid, "linecust" + n, Set.of(w.getId()));
        Customer other = newCustomer(tid, "linecustx" + n, Set.of(w.getId()));
        Product sku = newProduct(tid, customer.getId(), "LINE-SKU-" + n);
        Product sku2 = newProduct(tid, customer.getId(), "LINE-SKU2-" + n);
        return new Fx(tid, w.getId(), w2.getId(), customer, other, sku, sku2);
    }

    private long createOutboundViaRest(Fx fx) throws Exception {
        String body = """
                {"customerId":%d,"warehouseId":%d,"channelCode":"USPS","channelType":"WAREHOUSE_LABEL",
                 "recipientName":"Tom","recipientCountry":"US","recipientState":"CA","recipientCity":"Los Angeles",
                 "recipientAddress":"1 Main St","recipientZip":"90001","currency":"USD",
                 "lines":[{"productId":%d,"qty":3}]}
                """.formatted(fx.customer().getId(), fx.warehouseId(), fx.sku().getId());
        String resp = mockMvc.perform(post("/api/oms/outbound-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andReturn().getResponse().getContentAsString();
        return Long.parseLong(resp.replaceAll(".*\"id\":(\\d+).*", "$1"));
    }

    private void addParcel(Fx fx, long orderId) {
        OutboundParcel parcel = new OutboundParcel();
        parcel.setTenantId(fx.tenantId());
        parcel.setOutboundOrderId(orderId);
        parcel.setParcelNo(1);
        parcel.setWeightKg(new BigDecimal("0.500"));
        parcel.setLengthCm(new BigDecimal("10"));
        parcel.setWidthCm(new BigDecimal("8"));
        parcel.setHeightCm(new BigDecimal("5"));
        parcel.setTrackingNo("LINE-TRK-1");
        parcel.setStatus(OutboundParcel.Status.PACKED);
        parcelRepository.save(parcel);
    }

    // ---------------------------------------------------------- ① WMS 入库单行级详情

    @Test
    void wmsInboundDetail_returnsLinesAndDiscrepancies() throws Exception {
        Fx fx = scenario();
        InboundOrder order = inboundService.createOrder(fx.tenantId(), new InboundService.CreateInboundCommand(
                fx.customer().getId(), fx.warehouseId(), InboundOrder.ArrivalType.CARTON, "LINE-IN-1", null,
                List.of(new InboundService.LineSpec(fx.sku().getId(), 5),
                        new InboundService.LineSpec(fx.sku2().getId(), 7))), OP);
        // 直写行进度量造景：第一行实收 3 / 已上架 2，并落一条少收差异行
        var lines = inboundLineRepository.findByTenantIdAndInboundOrderId(fx.tenantId(), order.getId());
        var first = lines.get(0);
        first.setReceivedQty(3);
        first.setPutawayQty(2);
        inboundLineRepository.save(first);
        InboundDiscrepancy d = new InboundDiscrepancy();
        d.setTenantId(fx.tenantId());
        d.setInboundOrderId(order.getId());
        d.setInboundLineId(first.getId());
        d.setCustomerId(fx.customer().getId());
        d.setWarehouseId(fx.warehouseId());
        d.setType(InboundDiscrepancy.Type.SHORTAGE);
        d.setForecastQty(5);
        d.setReceivedQty(3);
        d.setDiffQty(2);
        d.setStatus(InboundDiscrepancy.Status.PENDING_CONFIRM);
        discrepancyRepository.save(d);

        mockMvc.perform(get("/api/wms/inbound-orders/" + order.getId())
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andExpect(jsonPath("$.data.order.id").value(order.getId()))
                .andExpect(jsonPath("$.data.lines.length()").value(2))
                .andExpect(jsonPath("$.data.lines[*].productId",
                        hasItems(fx.sku().getId().intValue(), fx.sku2().getId().intValue())))
                .andExpect(jsonPath("$.data.lines[*].forecastQty", hasItems(5, 7)))
                .andExpect(jsonPath("$.data.lines[*].receivedQty", hasItem(3)))
                .andExpect(jsonPath("$.data.lines[*].putawayQty", hasItem(2)))
                .andExpect(jsonPath("$.data.discrepancies.length()").value(1))
                .andExpect(jsonPath("$.data.discrepancies[0].type").value("SHORTAGE"))
                .andExpect(jsonPath("$.data.discrepancies[0].diffQty").value(2));
    }

    @Test
    void wmsInboundDetail_emptyLinesOrder() throws Exception {
        Fx fx = scenario();
        InboundOrder order = inboundService.createOrder(fx.tenantId(), new InboundService.CreateInboundCommand(
                fx.customer().getId(), fx.warehouseId(), InboundOrder.ArrivalType.CARTON, "LINE-IN-EMPTY", null,
                List.of()), OP);

        mockMvc.perform(get("/api/wms/inbound-orders/" + order.getId())
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.lines.length()").value(0))
                .andExpect(jsonPath("$.data.discrepancies.length()").value(0));
    }

    @Test
    void wmsInboundDetail_crossWarehouseAndMissing_return404() throws Exception {
        Fx fx = scenario();
        InboundOrder order = inboundService.createOrder(fx.tenantId(), new InboundService.CreateInboundCommand(
                fx.customer().getId(), fx.warehouseId(), InboundOrder.ArrivalType.CARTON, "LINE-IN-2", null,
                List.of(new InboundService.LineSpec(fx.sku().getId(), 1))), OP);

        // 跨仓：单据不属入参仓库 → 404 NOT_FOUND（不泄露他仓单据存在性）
        mockMvc.perform(get("/api/wms/inbound-orders/" + order.getId())
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.otherWarehouseId())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));

        // 不存在单据 → 404 NOT_FOUND
        mockMvc.perform(get("/api/wms/inbound-orders/999999999")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    // ---------------------------------------------------------- ② OMS 出库单行级详情（账号守卫）

    @Test
    void omsOutboundDetail_returnsLinesAndParcels() throws Exception {
        Fx fx = scenario();
        long orderId = createOutboundViaRest(fx);
        addParcel(fx, orderId);

        mockMvc.perform(get("/api/oms/outbound-orders/" + orderId)
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andExpect(jsonPath("$.data.order.id").value(orderId))
                .andExpect(jsonPath("$.data.lines.length()").value(1))
                .andExpect(jsonPath("$.data.lines[0].sku").value(fx.sku().getSku()))
                .andExpect(jsonPath("$.data.lines[0].requestedQty").value(3))
                .andExpect(jsonPath("$.data.parcels.length()").value(1))
                .andExpect(jsonPath("$.data.parcels[0].parcelNo").value(1))
                .andExpect(jsonPath("$.data.parcels[0].trackingNo").value("LINE-TRK-1"));
    }

    @Test
    void omsOutboundDetail_scopeGuard_crossCustomer403_unknownAccount404_missing404() throws Exception {
        Fx fx = scenario();
        long orderId = createOutboundViaRest(fx);

        // 跨客户：他人账号看本单 → 403 FORBIDDEN
        mockMvc.perform(get("/api/oms/outbound-orders/" + orderId)
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.otherCustomer().getAdminAccount()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // 未知账号 → 404 ACCOUNT_NOT_FOUND（与列表端点一致）
        mockMvc.perform(get("/api/oms/outbound-orders/" + orderId)
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", "no-such-account"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));

        // 不存在单据（本客户账号）→ 404 NOT_FOUND
        mockMvc.perform(get("/api/oms/outbound-orders/999999999")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    // ---------------------------------------------------------- ③ WMS 出库单行级详情

    @Test
    void wmsOutboundDetail_returnsLinesAndParcels() throws Exception {
        Fx fx = scenario();
        long orderId = createOutboundViaRest(fx);
        addParcel(fx, orderId);

        mockMvc.perform(get("/api/wms/outbound-orders/" + orderId)
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andExpect(jsonPath("$.data.order.id").value(orderId))
                .andExpect(jsonPath("$.data.customerDisabled").value(false))
                .andExpect(jsonPath("$.data.lines.length()").value(1))
                .andExpect(jsonPath("$.data.lines[0].sku").value(fx.sku().getSku()))
                .andExpect(jsonPath("$.data.lines[0].requestedQty").value(3))
                .andExpect(jsonPath("$.data.lines[0].confirmedQty").value(3))
                .andExpect(jsonPath("$.data.parcels.length()").value(1))
                .andExpect(jsonPath("$.data.parcels[0].weightKg").value(0.5));
    }

    @Test
    void wmsOutboundDetail_crossWarehouseAndMissing_return404() throws Exception {
        Fx fx = scenario();
        long orderId = createOutboundViaRest(fx);

        mockMvc.perform(get("/api/wms/outbound-orders/" + orderId)
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.otherWarehouseId())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));

        mockMvc.perform(get("/api/wms/outbound-orders/999999999")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }
}
