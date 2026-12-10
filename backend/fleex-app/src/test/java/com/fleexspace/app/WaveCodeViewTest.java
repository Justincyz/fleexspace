package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.domain.WaveOrder;
import com.fleexspace.outbound.repo.OutboundOrderRepository;
import com.fleexspace.outbound.repo.WaveOrderRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 出库队列波次代码回填小包·REST 级：前端目录接线包盘点仅剩一处数值呈现——WMS 出库处理
 * 队列行 waveCode = String(waveId)（frontend/README §20 登记），因视图 DTO 未回波次代码。
 * 本轮 WmsOrderView / WmsOrderDetailView / OmsOrderView 补 waveCode 只读回填字段：
 * 值 = 所属波次单号 WaveOrder.docNo（WAV + 8 位流水，波次实体无独立 code 字段，单号即
 * 其实物代码）；未入波次回 null。契约 WMS v1.0.13 / OMS v1.0.9。
 * 后续（OMS 出库列表 waveCode 回填包，契约 OMS v1.0.19）：OMS 列表由裸实体改回
 * OmsOrderListView{order, waveCode} 视图行，本类 omsList_rowsCarryWaveCode 钉之。
 * 夹具为直写造景（沿 LineDetailEndpointsTest 先例）：本类只验视图组装与回填口径，
 * 波次生成/消散状态机由 fleex-outbound 的 WaveTest 钉死。
 */
@AutoConfigureMockMvc
class WaveCodeViewTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "wave-op";

    @Autowired
    MockMvc mockMvc;
    @Autowired
    ObjectMapper objectMapper;
    @Autowired
    TenantService tenantService;
    @Autowired
    WarehouseRepository warehouseRepository;
    @Autowired
    CustomerService customerService;
    @Autowired
    WaveOrderRepository waveRepository;
    @Autowired
    OutboundOrderRepository orderRepository;

    private record Fx(long tenantId, long warehouseId, Customer customer, WaveOrder wave,
                      OutboundOrder inWaveA, OutboundOrder inWaveB, OutboundOrder noWave) {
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
                "波次客户-" + account, "Wave Co.", "US", account, "Wave!234567",
                account + "@example.com", "18900000033", true,
                warehouseIds, account + "@example.com", "18900000033"), OP);
        customerService.changeStatus(tid, c.getId(), Customer.Status.ACTIVE, OP);
        return c;
    }

    private OutboundOrder newOrder(FxBase base, String docNo, OutboundOrder.WmsStatus wmsStatus, Long waveId) {
        OutboundOrder o = new OutboundOrder();
        o.setTenantId(base.tenantId());
        o.setDocNo(docNo);
        o.setCustomerId(base.customer().getId());
        o.setWarehouseId(base.warehouseId());
        o.setChannelCode("USPS");
        o.setChannelType(OutboundOrder.ChannelType.WAREHOUSE_LABEL);
        o.setCurrency("USD");
        o.setOmsStatus(OutboundOrder.OmsStatus.WAREHOUSE_PROCESSING);
        o.setWmsStatus(wmsStatus);
        o.setWaveId(waveId);
        return orderRepository.save(o);
    }

    private record FxBase(long tenantId, long warehouseId, Customer customer) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-WAVE-" + n, "波次租户" + n, "5PAE").getId();
        Warehouse w = newWarehouse(tid, "WAVEWH" + n);
        Customer customer = newCustomer(tid, "wavecust" + n, Set.of(w.getId()));
        FxBase base = new FxBase(tid, w.getId(), customer);

        WaveOrder wave = new WaveOrder();
        wave.setTenantId(tid);
        wave.setDocNo("WAV" + String.format("%08d", n));
        wave.setWarehouseId(w.getId());
        wave.setType(WaveOrder.Type.MANUAL);
        wave.setStatus(WaveOrder.Status.OPEN);
        wave = waveRepository.save(wave);

        OutboundOrder inWaveA = newOrder(base, "OBS-WAVE-A-" + n, OutboundOrder.WmsStatus.PICKING, wave.getId());
        OutboundOrder inWaveB = newOrder(base, "OBS-WAVE-B-" + n, OutboundOrder.WmsStatus.PENDING_REVIEW, wave.getId());
        OutboundOrder noWave = newOrder(base, "OBS-NOWAVE-" + n, OutboundOrder.WmsStatus.PENDING, null);
        return new Fx(tid, w.getId(), customer, wave, inWaveA, inWaveB, noWave);
    }

    /** 在队列/列表响应数组中按订单 id 找行，返回其 waveCode（缺字段直接失败）。 */
    private String waveCodeOfRow(String responseBody, long orderId) throws Exception {
        JsonNode rows = objectMapper.readTree(responseBody).path("data");
        for (JsonNode row : rows) {
            if (row.path("order").path("id").asLong() == orderId) {
                assertTrue(row.has("waveCode"), "视图行必须携带 waveCode 字段");
                JsonNode code = row.path("waveCode");
                return code.isNull() ? null : code.asText();
            }
        }
        throw new AssertionError("响应中未找到订单行: " + orderId);
    }

    @Test
    void processingQueue_rowsCarryWaveCodeMatchingWaveDocNo() throws Exception {
        Fx fx = scenario();

        String body = mockMvc.perform(get("/api/wms/outbound-orders/processing-queue")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andReturn().getResponse().getContentAsString();

        // 队列行 waveCode 与波次实体代码（docNo）一致；同波次两单同值（批量回填路径）
        assertEquals(fx.wave().getDocNo(), waveCodeOfRow(body, fx.inWaveA().getId()));
        assertEquals(fx.wave().getDocNo(), waveCodeOfRow(body, fx.inWaveB().getId()));
        // 未入波次订单 waveCode 为 null（不回 waveId 数值冒充）
        assertEquals(null, waveCodeOfRow(body, fx.noWave().getId()));
    }

    @Test
    void wmsList_rowsCarryWaveCode() throws Exception {
        Fx fx = scenario();

        String body = mockMvc.perform(get("/api/wms/outbound-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId())))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertEquals(fx.wave().getDocNo(), waveCodeOfRow(body, fx.inWaveA().getId()));
        assertEquals(null, waveCodeOfRow(body, fx.noWave().getId()));
    }

    @Test
    void wmsDetail_carriesWaveCode() throws Exception {
        Fx fx = scenario();

        mockMvc.perform(get("/api/wms/outbound-orders/" + fx.inWaveA().getId())
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.waveCode").value(fx.wave().getDocNo()));

        String body = mockMvc.perform(get("/api/wms/outbound-orders/" + fx.noWave().getId())
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("warehouseId", String.valueOf(fx.warehouseId())))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode waveCode = objectMapper.readTree(body).path("data").path("waveCode");
        assertTrue(waveCode.isNull() || waveCode.isMissingNode(),
                "未入波次订单详情 waveCode 必须为 null，实际: " + waveCode);
    }

    @Test
    void omsDetail_carriesWaveCode() throws Exception {
        Fx fx = scenario();

        mockMvc.perform(get("/api/oms/outbound-orders/" + fx.inWaveA().getId())
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.waveCode").value(fx.wave().getDocNo()));
    }

    /**
     * OMS 列表行波次回填（契约 OMS v1.0.19）：listOmsOrders 改回视图行
     * OmsOrderListView{order, waveCode}（批量回填 waveCodesOf，与 WMS 列表同构）——
     * 已入波次两单 waveCode 与波次 docNo 逐字一致（同波次同值 = 批量回填路径），
     * 未入波次为 null（不回 waveId 数值冒充）；列表客户定界不变（三单均为本客户）。
     */
    @Test
    void omsList_rowsCarryWaveCode() throws Exception {
        Fx fx = scenario();

        String body = mockMvc.perform(get("/api/oms/outbound-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andReturn().getResponse().getContentAsString();

        assertEquals(fx.wave().getDocNo(), waveCodeOfRow(body, fx.inWaveA().getId()));
        assertEquals(fx.wave().getDocNo(), waveCodeOfRow(body, fx.inWaveB().getId()));
        assertEquals(null, waveCodeOfRow(body, fx.noWave().getId()));
    }
}
