package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.repo.FeeItemRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 费用项回读面补规则/分档（契约 OMP v1.0.18）：GET 单查/列表统一回 FeeItemView
 * （实体字段 + rules），rules 形状与写入面 FeeItemSave.rules 逐字段同源对称——
 * 写什么、读得回什么；无规则费用项 rules 回空数组（非 null）。
 * 背景：前端主数据簇包实证 GET 只回实体无 rules，real 编辑回读分档只能置空。
 */
@AutoConfigureMockMvc
class FeeItemReadBackTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    FeeItemRepository feeItemRepository;

    /** 两行规则：规则一 2 条件 + 2 档（提交序故意不按区间排序，钉回读顺序 = 落库序稳定）；规则二 1 条件 + 1 档。 */
    private static final String CREATE_JSON = """
            {
              "name": "回读测试费用项",
              "category": "INBOUND_OPERATION",
              "calcVariable": "QTY",
              "pricingMode": "PER_UNIT",
              "applicableChannels": ["ALL_CHANNELS"],
              "rules": [
                {
                  "conditions": [
                    {"field": "ARRIVAL_TYPE", "operator": "EQ", "value": "CARTON"},
                    {"field": "CHANNEL_TYPE", "operator": "NE", "value": "EXPRESS"}
                  ],
                  "tiers": [
                    {"rangeFrom": 10, "rangeTo": null, "unitPrice": 2.5},
                    {"rangeFrom": null, "rangeTo": 10, "unitPrice": 1.5}
                  ]
                },
                {
                  "conditions": [
                    {"field": "CHANNEL_CODE", "operator": "EQ", "value": "DHL"}
                  ],
                  "tiers": [
                    {"rangeFrom": 0, "rangeTo": 5, "unitPrice": 0.8}
                  ]
                }
              ]
            }
            """;

    private long newTenant() {
        int n = SEQ.incrementAndGet();
        return tenantService.createTenant("T-FIRB-" + n, "费用项回读租户" + n, "5PAE").getId();
    }

    private JsonNode dataOf(String response) throws Exception {
        return MAPPER.readTree(response).path("data");
    }

    private long createFeeItem(long tid, String json) throws Exception {
        String resp = mockMvc.perform(post("/api/omp/fee-items").header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return dataOf(resp).path("id").asLong();
    }

    private JsonNode getSingle(long tid, long id) throws Exception {
        String resp = mockMvc.perform(get("/api/omp/fee-items/" + id).header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return dataOf(resp);
    }

    private JsonNode getList(long tid) throws Exception {
        String resp = mockMvc.perform(get("/api/omp/fee-items").header("X-Tenant-Id", tid))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return dataOf(resp);
    }

    private static void assertDecimal(String expected, JsonNode node) {
        assertTrue(node.isNumber(), "应为数字节点: " + node);
        assertEquals(0, new BigDecimal(expected).compareTo(node.decimalValue()),
                "数值应一致: " + expected + " vs " + node.decimalValue());
    }

    /** 逐字段对照 CREATE_JSON 的规则结构（条件 field/operator/value、分档区间与单价、行序与档序）。 */
    private static void assertCreatedRules(JsonNode rules) {
        assertTrue(rules.isArray(), "rules 应为数组");
        assertEquals(2, rules.size(), "规则行数应为 2");

        JsonNode rule0 = rules.get(0);
        assertEquals(2, rule0.path("conditions").size());
        assertEquals("ARRIVAL_TYPE", rule0.path("conditions").get(0).path("field").asText());
        assertEquals("EQ", rule0.path("conditions").get(0).path("operator").asText());
        assertEquals("CARTON", rule0.path("conditions").get(0).path("value").asText());
        assertEquals("CHANNEL_TYPE", rule0.path("conditions").get(1).path("field").asText());
        assertEquals("NE", rule0.path("conditions").get(1).path("operator").asText());
        assertEquals("EXPRESS", rule0.path("conditions").get(1).path("value").asText());
        // 分档回读顺序 = 提交/落库序（第二档 rangeFrom 为空排在提交序第二位），不被重排
        assertEquals(2, rule0.path("tiers").size());
        assertDecimal("10", rule0.path("tiers").get(0).path("rangeFrom"));
        assertTrue(rule0.path("tiers").get(0).path("rangeTo").isNull(), "第一档 rangeTo 应为 null（无上限）");
        assertDecimal("2.5", rule0.path("tiers").get(0).path("unitPrice"));
        assertTrue(rule0.path("tiers").get(1).path("rangeFrom").isNull(), "第二档 rangeFrom 应为 null（无下限）");
        assertDecimal("10", rule0.path("tiers").get(1).path("rangeTo"));
        assertDecimal("1.5", rule0.path("tiers").get(1).path("unitPrice"));

        JsonNode rule1 = rules.get(1);
        assertEquals(1, rule1.path("conditions").size());
        assertEquals("CHANNEL_CODE", rule1.path("conditions").get(0).path("field").asText());
        assertEquals("EQ", rule1.path("conditions").get(0).path("operator").asText());
        assertEquals("DHL", rule1.path("conditions").get(0).path("value").asText());
        assertEquals(1, rule1.path("tiers").size());
        assertDecimal("0", rule1.path("tiers").get(0).path("rangeFrom"));
        assertDecimal("5", rule1.path("tiers").get(0).path("rangeTo"));
        assertDecimal("0.8", rule1.path("tiers").get(0).path("unitPrice"));
    }

    // ---------------------------------------------------------- 单查回读

    @Test
    void getSingle_returnsRulesFieldByField() throws Exception {
        long tid = newTenant();
        long id = createFeeItem(tid, CREATE_JSON);

        JsonNode data = getSingle(tid, id);
        // 实体字段面不缩水
        assertEquals("回读测试费用项", data.path("name").asText());
        assertEquals("INBOUND_OPERATION", data.path("category").asText());
        assertEquals("QTY", data.path("calcVariable").asText());
        assertEquals("PER_UNIT", data.path("pricingMode").asText());
        assertTrue(data.path("applicableChannels").toString().contains("ALL_CHANNELS"));
        assertCreatedRules(data.path("rules"));

        // 顺序稳定性：同一费用项两次回读 rules 结构逐字一致
        JsonNode again = getSingle(tid, id);
        assertEquals(data.path("rules"), again.path("rules"), "两次回读 rules 应完全一致");
    }

    // ---------------------------------------------------------- 列表回读

    @Test
    void getList_itemsCarrySameRulesAsSingle() throws Exception {
        long tid = newTenant();
        long id = createFeeItem(tid, CREATE_JSON);

        JsonNode single = getSingle(tid, id);
        JsonNode list = getList(tid);
        JsonNode found = null;
        for (JsonNode item : list) {
            if (item.path("id").asLong() == id) {
                found = item;
            }
        }
        assertTrue(found != null, "列表应含新建费用项");
        assertEquals(single.path("rules"), found.path("rules"), "列表项 rules 应与单查逐字段一致");
        assertCreatedRules(found.path("rules"));
    }

    // ---------------------------------------------------------- 更新整体替换后回读无损

    @Test
    void update_replacesRules_getReflectsNewRulesOnly() throws Exception {
        long tid = newTenant();
        long id = createFeeItem(tid, CREATE_JSON);

        String updateJson = """
                {
                  "name": "回读测试费用项-改",
                  "category": "INBOUND_OPERATION",
                  "calcVariable": "QTY",
                  "pricingMode": "PER_UNIT",
                  "applicableChannels": ["ALL_CHANNELS"],
                  "rules": [
                    {
                      "conditions": [
                        {"field": "ARRIVAL_TYPE", "operator": "EQ", "value": "PALLET"}
                      ],
                      "tiers": [
                        {"rangeFrom": null, "rangeTo": null, "unitPrice": 3.2}
                      ]
                    }
                  ]
                }
                """;
        mockMvc.perform(put("/api/omp/fee-items/" + id).header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON).content(updateJson))
                .andExpect(status().isOk());

        JsonNode data = getSingle(tid, id);
        assertEquals("回读测试费用项-改", data.path("name").asText());
        JsonNode rules = data.path("rules");
        assertEquals(1, rules.size(), "整体替换后只应剩新规则一行");
        assertEquals("PALLET", rules.get(0).path("conditions").get(0).path("value").asText());
        assertEquals(1, rules.get(0).path("tiers").size());
        assertTrue(rules.get(0).path("tiers").get(0).path("rangeFrom").isNull());
        assertTrue(rules.get(0).path("tiers").get(0).path("rangeTo").isNull());
        assertDecimal("3.2", rules.get(0).path("tiers").get(0).path("unitPrice"));
    }

    // ---------------------------------------------------------- 无规则费用项回空集

    @Test
    void feeItemWithoutRules_getReturnsEmptyRulesArray() throws Exception {
        long tid = newTenant();
        // 保存面校验要求至少一行规则，无规则费用项只能来自保存面之外的数据（直落库 fixture 模拟存量数据）
        FeeItem orphan = new FeeItem();
        orphan.setTenantId(tid);
        orphan.setName("无规则存量费用项");
        orphan.setCategory(FeeItem.Category.INBOUND_OPERATION);
        orphan.setCalcVariable(FeeItem.CalcVariable.QTY);
        orphan.setApplicableChannels(Set.of(FeeItem.ALL_CHANNELS));
        orphan.setCreatedBy("test-fixture");
        orphan.setUpdatedBy("test-fixture");
        long id = feeItemRepository.save(orphan).getId();

        JsonNode data = getSingle(tid, id);
        assertTrue(data.path("rules").isArray(), "无规则费用项 rules 应为空数组而非 null/缺失");
        assertEquals(0, data.path("rules").size());

        JsonNode list = getList(tid);
        boolean seen = false;
        for (JsonNode item : list) {
            if (item.path("id").asLong() == id) {
                seen = true;
                assertTrue(item.path("rules").isArray());
                assertEquals(0, item.path("rules").size());
            }
        }
        assertTrue(seen, "列表应含无规则费用项");
    }
}
