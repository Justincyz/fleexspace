package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PlanFeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.freight.domain.Freight;
import com.fleexspace.billing.repo.FeeItemRepository;
import com.fleexspace.billing.repo.PlanFeeItemRepository;
import com.fleexspace.billing.repo.PricingPlanRepository;
import com.fleexspace.billing.freight.repo.FreightRepository;
import com.fleexspace.inbound.domain.ReturnLine;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.ReturnLineRepository;
import com.fleexspace.inbound.repo.ReturnOrderRepository;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 深挖三十四轮（frontend §125 real 假成功余面后端补面）：物流商/渠道实体面、
 * OMS 渠道目录、总报价方案更新与费用项回读/摘除、物流费管线更新、
 * WMS 退件列表/详情。TDD 先红后绿。
 */
@AutoConfigureMockMvc
class DeepSweep34Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "d34-op";
    private final ObjectMapper json = new ObjectMapper();

    @Autowired MockMvc mockMvc;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired FreightRepository freightRepository;
    @Autowired PricingPlanRepository planRepository;
    @Autowired FeeItemRepository feeItemRepository;
    @Autowired PlanFeeItemRepository planFeeItemRepository;
    @Autowired ReturnOrderRepository returnOrderRepository;
    @Autowired ReturnLineRepository returnLineRepository;

    private long tenant() {
        return 990_340_000L + SEQ.incrementAndGet();
    }

    private JsonNode call(MockHttpServletRequestBuilder req, long tid) throws Exception {
        String resp = mockMvc.perform(req.header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return json.readTree(resp);
    }

    private JsonNode callErr(MockHttpServletRequestBuilder req, long tid) throws Exception {
        String resp = mockMvc.perform(req.header("X-Tenant-Id", tid))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return json.readTree(resp);
    }

    private Warehouse warehouse(long tid, String code) {
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode(code);
        w.setName(code + "仓");
        w.setCurrency("USD");
        w.setTimezone("UTC");
        w.setCreatedBy(OP);
        w.setUpdatedBy(OP);
        return warehouseRepository.save(w);
    }

    @Test
    void carrierChannel_crudAndOmsCatalog() throws Exception {
        long tid = tenant();
        warehouse(tid, "D34WH01");
        Freight freight = new Freight();
        freight.setTenantId(tid);
        freight.setName("D34 物流费");
        freight.setChannelCode("D34-CH");
        freight.setCreatedBy(OP);
        freight.setUpdatedBy(OP);
        freight = freightRepository.save(freight);

        JsonNode carrier = call(post("/api/omp/logistics/carriers")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"D34-CAR\",\"name\":\"D34 物流商\",\"kind\":\"CUSTOM\"}"), tid);
        assertEquals(0, carrier.path("code").asInt(), carrier.toString());
        long carrierId = carrier.path("data").path("id").asLong();
        assertTrue(carrierId > 0);
        assertEquals(true, carrier.path("data").path("enabled").asBoolean());

        JsonNode dup = callErr(post("/api/omp/logistics/carriers")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"D34-CAR\",\"name\":\"重复\",\"kind\":\"CUSTOM\"}"), tid);
        assertEquals("DUPLICATE_CODE", dup.path("code").asText(), dup.toString());

        JsonNode channel = call(post("/api/omp/logistics/channels")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"D34-CH\",\"name\":\"D34 渠道\",\"carrierCode\":\"D34-CAR\","
                        + "\"kind\":\"CARRIER\",\"warehouseCodes\":[\"D34WH01\"],\"freightId\":"
                        + freight.getId() + "}"), tid);
        assertEquals(0, channel.path("code").asInt(), channel.toString());
        long channelId = channel.path("data").path("id").asLong();
        assertEquals("D34WH01", channel.path("data").path("warehouseCodes").get(0).asText());

        JsonNode badWh = callErr(post("/api/omp/logistics/channels")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"D34-CH2\",\"name\":\"坏仓渠道\",\"carrierCode\":\"D34-CAR\","
                        + "\"kind\":\"CARRIER\",\"warehouseCodes\":[\"NOPE\"]}"), tid);
        assertTrue(!"0".equals(badWh.path("code").asText()), "未知仓库须明示拒绝: " + badWh);

        JsonNode badFreight = callErr(post("/api/omp/logistics/channels")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"D34-CH3\",\"name\":\"坏费渠道\",\"carrierCode\":\"D34-CAR\","
                        + "\"kind\":\"CARRIER\",\"warehouseCodes\":[\"D34WH01\"],\"freightId\":999999999}"), tid);
        assertTrue(!"0".equals(badFreight.path("code").asText()), "未知物流费须明示拒绝: " + badFreight);

        JsonNode catalog = call(get("/api/oms/logistics/channels")
                .param("warehouseCode", "D34WH01"), tid);
        assertEquals(1, catalog.path("data").size(), catalog.toString());
        assertEquals("D34-CH", catalog.path("data").get(0).path("code").asText());

        // 停用渠道后 OMS 目录不再下发；OMP 列表仍可见
        call(post("/api/omp/logistics/channels/" + channelId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":false}"), tid);
        JsonNode catalogAfter = call(get("/api/oms/logistics/channels")
                .param("warehouseCode", "D34WH01"), tid);
        assertEquals(0, catalogAfter.path("data").size(), catalogAfter.toString());
        JsonNode ompList = call(get("/api/omp/logistics/channels"), tid);
        assertEquals(1, ompList.path("data").size(), ompList.toString());
        assertEquals(false, ompList.path("data").get(0).path("enabled").asBoolean());

        // 物流商改名 + 停用
        JsonNode updated = call(post("/api/omp/logistics/carriers/" + carrierId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"D34 物流商改\",\"enabled\":false}"), tid);
        assertEquals("D34 物流商改", updated.path("data").path("name").asText());
        assertEquals(false, updated.path("data").path("enabled").asBoolean());
    }

    @Test
    void pricingPlan_updateAndFeeItemReadDetach() throws Exception {
        long tid = tenant();
        PricingPlan plan = new PricingPlan();
        plan.setTenantId(tid);
        plan.setCode("D34-PLAN");
        plan.setName("D34 方案");
        plan.setCustomerId(11L);
        plan.setWarehouseId(22L);
        plan.setValidFrom(LocalDate.of(2026, 1, 1));
        plan.setValidTo(LocalDate.of(2026, 12, 31));
        plan.setCreatedBy(OP);
        plan.setUpdatedBy(OP);
        plan = planRepository.save(plan);

        FeeItem item = new FeeItem();
        item.setTenantId(tid);
        item.setName("D34 入库费");
        item.setCategory(FeeItem.Category.INBOUND_OPERATION);
        item.setCalcVariable(FeeItem.CalcVariable.QTY);
        item.setCreatedBy(OP);
        item.setUpdatedBy(OP);
        item = feeItemRepository.save(item);

        PlanFeeItem link = new PlanFeeItem();
        link.setTenantId(tid);
        link.setPlanId(plan.getId());
        link.setFeeItemId(item.getId());
        link.setAdjustmentType(PlanFeeItem.AdjustmentType.MULTIPLY);
        link.setAdjustmentValue(new BigDecimal("90"));
        link.setCreatedBy(OP);
        link.setUpdatedBy(OP);
        planFeeItemRepository.save(link);

        JsonNode items = call(get("/api/omp/pricing-plans/" + plan.getId() + "/fee-items"), tid);
        assertEquals(1, items.path("data").size(), items.toString());
        assertEquals(item.getId(), items.path("data").get(0).path("feeItemId").asLong());
        assertEquals("MULTIPLY", items.path("data").get(0).path("adjustmentType").asText());

        JsonNode updated = call(post("/api/omp/pricing-plans/" + plan.getId())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"D34 方案改\",\"fuelPct\":12.5}"), tid);
        assertEquals("D34 方案改", updated.path("data").path("name").asText());
        assertEquals(0, new BigDecimal("12.5").compareTo(
                new BigDecimal(updated.path("data").path("fuelPct").asText())));

        call(delete("/api/omp/pricing-plans/" + plan.getId() + "/fee-items/" + item.getId()), tid);
        JsonNode after = call(get("/api/omp/pricing-plans/" + plan.getId() + "/fee-items"), tid);
        assertEquals(0, after.path("data").size(), after.toString());
    }

    @Test
    void freight_pipelineUpdate() throws Exception {
        long tid = tenant();
        Freight freight = new Freight();
        freight.setTenantId(tid);
        freight.setName("D34 管线物流费");
        freight.setChannelCode("D34-CH");
        freight.setCreatedBy(OP);
        freight.setUpdatedBy(OP);
        freight = freightRepository.save(freight);

        JsonNode updated = call(post("/api/omp/freight/freights/" + freight.getId())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"D34 管线物流费改\",\"carryStep\":0.5,"
                        + "\"minBillingWeight\":1.0,\"volumetricMultipleThreshold\":2}"), tid);
        assertEquals("D34 管线物流费改", updated.path("data").path("name").asText());
        assertEquals(0, new BigDecimal("0.5").compareTo(
                new BigDecimal(updated.path("data").path("carryStep").asText())));
        assertEquals(0, new BigDecimal("2").compareTo(
                new BigDecimal(updated.path("data").path("volumetricMultipleThreshold").asText())));
    }

    @Test
    void wmsReturn_listAndDetail() throws Exception {
        long tid = tenant();
        Warehouse wh = warehouse(tid, "D34WH02");
        ReturnOrder order = new ReturnOrder();
        order.setTenantId(tid);
        order.setDocNo("D34-RTN-001");
        order.setType(ReturnOrder.Type.BUYER);
        order.setCustomerId(11L);
        order.setWarehouseId(wh.getId());
        order.setTrackingNo("D34-TRK");
        order.setCreatedBy(OP);
        order.setUpdatedBy(OP);
        order = returnOrderRepository.save(order);
        ReturnLine line = new ReturnLine();
        line.setTenantId(tid);
        line.setReturnOrderId(order.getId());
        line.setProductId(99L);
        line.setForecastQty(3);
        line.setCreatedBy(OP);
        line.setUpdatedBy(OP);
        returnLineRepository.save(line);

        JsonNode list = call(get("/api/wms/return-orders")
                .param("warehouseId", String.valueOf(wh.getId())), tid);
        assertEquals(1, list.path("data").path("total").asLong(), list.toString());
        assertEquals("D34-RTN-001",
                list.path("data").path("items").get(0).path("docNo").asText());

        JsonNode detail = call(get("/api/wms/return-orders/" + order.getId()), tid);
        assertEquals("D34-RTN-001", detail.path("data").path("order").path("docNo").asText());
        assertEquals(1, detail.path("data").path("lines").size(), detail.toString());
        assertEquals(3, detail.path("data").path("lines").get(0).path("forecastQty").asInt());
    }
}
