package com.fleexspace.app;

import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * D-21-01 + O-21-01 REST 级收口验证：契约 required 字段省略必须回统一信封
 * 400 VALIDATION_FAILED 并明示字段，不得穿透落库回 500、不得漏出 Spring 原生错误体。
 * 覆盖：QA 第 21 轮登记实例（from-template 省略 channelCode）、三端抽样 required 字段、
 * 嵌套明细行级联校验、必填查询参数缺失（O-21-01 实例）、参数级约束（到仓扫描 barcode）、
 * 服务层既有守卫不被 @Valid 遮蔽（费用项适用渠道 F14）、合法请求正对照。
 */
@AutoConfigureMockMvc
class RestRequiredValidationTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TenantService tenantService;
    @Autowired
    WarehouseRepository warehouseRepository;

    private ResultActions expectValidationFailed(ResultActions actions, String fieldName) throws Exception {
        return actions.andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value(containsString(fieldName)));
    }

    // ---------------------------------------------------------- D-21-01 登记实例

    @Test
    void fromTemplate_omitsChannelCode_returns400Envelope() throws Exception {
        // QA 第 21 轮实测实例：修前 HTTP 500（撞 DB NOT NULL），修后应 400 明示 channelCode
        expectValidationFailed(mockMvc.perform(post("/api/omp/freight/freights/from-template")
                        .header("X-Tenant-Id", 1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"templateId\":1,\"name\":\"省略渠道物流费\"}")),
                "channelCode");
    }

    // ---------------------------------------------------------- 抽样 required 字段省略

    @Test
    void createCustomer_omitsName_returns400Envelope() throws Exception {
        expectValidationFailed(mockMvc.perform(post("/api/omp/customers")
                        .header("X-Tenant-Id", 1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"adminAccount\":\"noname\",\"adminPassword\":\"Pass!234567\"}")),
                "name");
    }

    @Test
    void createPlan_omitsCustomerId_returns400Envelope() throws Exception {
        expectValidationFailed(mockMvc.perform(post("/api/omp/pricing-plans")
                        .header("X-Tenant-Id", 1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"P-NOCUST\",\"name\":\"缺客户方案\",\"warehouseId\":1,"
                                + "\"validFrom\":\"2026-01-01\",\"validTo\":\"2026-12-31\"}")),
                "customerId");
    }

    @Test
    void importBands_omitsRows_returns400Envelope() throws Exception {
        expectValidationFailed(mockMvc.perform(post("/api/omp/freight/freights/1/bands/import")
                        .header("X-Tenant-Id", 1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targetUnit\":\"LB\",\"overwriteConfirmed\":true}")),
                "rows");
    }

    @Test
    void omsOutbound_omitsLines_returns400Envelope() throws Exception {
        expectValidationFailed(mockMvc.perform(post("/api/oms/outbound-orders")
                        .header("X-Tenant-Id", 1)
                        .param("account", "anyone")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":1,\"warehouseId\":1,\"channelCode\":\"USPS\"}")),
                "lines");
    }

    @Test
    void omsOutbound_lineOmitsProductId_returns400Envelope() throws Exception {
        // 嵌套级联：明细行内 productId 省略同样拦截（@Valid 级联进 lines 元素）
        expectValidationFailed(mockMvc.perform(post("/api/oms/outbound-orders")
                        .header("X-Tenant-Id", 1)
                        .param("account", "anyone")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":1,\"warehouseId\":1,\"channelCode\":\"USPS\","
                                + "\"lines\":[{\"qty\":1}]}")),
                "productId");
    }

    @Test
    void wmsClaim_omitsTrackingNo_returns400Envelope() throws Exception {
        expectValidationFailed(mockMvc.perform(post("/api/wms/claims")
                        .header("X-Tenant-Id", 1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"warehouseId\":1}")),
                "trackingNo");
    }

    // ---------------------------------------------------------- O-21-01 必填查询参数缺失

    @Test
    void wmsInboundDetail_missingWarehouseIdParam_returns400Envelope() throws Exception {
        // QA 第 21 轮 O-21-01 实例：修前回 Spring 原生错误体，修后应统一信封并明示参数名
        expectValidationFailed(mockMvc.perform(get("/api/wms/inbound-orders/1")
                        .header("X-Tenant-Id", 1)),
                "warehouseId");
    }

    @Test
    void wmsInboundList_missingWarehouseIdParam_returns400Envelope() throws Exception {
        expectValidationFailed(mockMvc.perform(get("/api/wms/inbound-orders")
                        .header("X-Tenant-Id", 1)),
                "warehouseId");
    }

    @Test
    void arrivalScan_blankBarcode_returns400Envelope() throws Exception {
        // 参数级约束（@Validated + @NotBlank）：空条码经 ConstraintViolation 映射回统一信封
        expectValidationFailed(mockMvc.perform(post("/api/wms/arrival-scans")
                        .header("X-Tenant-Id", 1)
                        .param("warehouseId", "1")
                        .param("barcode", "")),
                "barcode");
    }

    // ---------------------------------------------------------- 服务层守卫不被遮蔽

    @Test
    void feeItem_omitsApplicableChannels_serviceGuardStillFires() throws Exception {
        // applicableChannels 契约 required 但口径在服务层（F14：空集明示 400，文案含 ALL_CHANNELS 指引）；
        // @Valid 接入后不得遮蔽该守卫——仍回服务层明示文案而非字段校验默认文案
        mockMvc.perform(post("/api/omp/fee-items")
                        .header("X-Tenant-Id", 1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"缺渠道费用项\",\"category\":\"OUTBOUND_OPERATION\",\"calcVariable\":\"QTY\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value(containsString("适用渠道不能为空")));
    }

    // ---------------------------------------------------------- 正对照（合法请求不受影响）

    @Test
    void createCustomer_validBody_stillSucceeds() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-VAL-" + n, "校验租户" + n, "5PAE").getId();
        mockMvc.perform(post("/api/omp/customers")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"合法客户\",\"adminAccount\":\"validcust" + n + "\","
                                + "\"adminPassword\":\"Pass!234567\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"));
    }

    @Test
    void wmsClaim_validBody_stillSucceeds() throws Exception {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-VALW-" + n, "校验租户W" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("VALWH" + n);
        w.setName("校验仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        warehouseRepository.save(w);
        mockMvc.perform(post("/api/wms/claims")
                        .header("X-Tenant-Id", tid)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"warehouseId\":" + w.getId() + ",\"trackingNo\":\"VAL-TRK-" + n + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"));
    }
}
