package com.fleexspace.app;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 全仓 Bean Validation 文案中文化扫尾验证（承 O-30-02）：
 * 各模块抽代表端点，断言校验失败回统一信封 400 VALIDATION_FAILED + 中文字段文案，
 * 且不得出现 Bean Validation 英文默认文案（must not be blank / null / empty、must be greater…）。
 * 其余未抽样字段的文案以盘点清单为准（backend/README §52），本类只钉代表面。
 */
@AutoConfigureMockMvc
class BvChineseMessageTest extends AbstractIntegrationTest {

    @Autowired
    MockMvc mockMvc;

    private ResultActions expectChineseValidation(ResultActions actions, String chinese, String englishDefault)
            throws Exception {
        return actions.andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value(containsString(chinese)))
                .andExpect(jsonPath("$.message").value(not(containsString(englishDefault))));
    }

    private ResultActions postJson(String url, String body) throws Exception {
        return mockMvc.perform(post(url)
                .header("X-Tenant-Id", 1)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    // ---------------------------------------------------------- OMP

    @Test
    void ompWarehouse_blankCode_chineseMessage() throws Exception {
        expectChineseValidation(
                postJson("/api/omp/warehouses",
                        "{\"name\":\"中文文案仓\",\"currency\":\"USD\",\"timezone\":\"UTC\"}"),
                "仓库编码不能为空", "must not be blank");
    }

    @Test
    void ompPlan_blankName_chineseMessage() throws Exception {
        expectChineseValidation(
                postJson("/api/omp/pricing-plans",
                        "{\"code\":\"P-BV1\",\"name\":\" \",\"customerId\":1,\"warehouseId\":1,"
                                + "\"validFrom\":\"2026-01-01\",\"validTo\":\"2026-12-31\"}"),
                "方案名称不能为空", "must not be blank");
    }

    @Test
    void ompCreditLimit_negative_chineseMessage() throws Exception {
        expectChineseValidation(
                postJson("/api/omp/customers/1/credit-limits",
                        "{\"currency\":\"USD\",\"limitAmount\":-1}"),
                "信用额度不得为负", "must be greater than or equal to 0");
    }

    @Test
    void ompProductReject_blankReason_chineseMessage() throws Exception {
        // 与服务层既有原文「驳回原因不能为空」同源对齐
        expectChineseValidation(
                postJson("/api/omp/products/1/reject", "{\"reason\":\" \"}"),
                "驳回原因不能为空", "must not be blank");
    }

    @Test
    void ompEmployee_blankAccount_chineseMessage() throws Exception {
        expectChineseValidation(
                postJson("/api/omp/employees",
                        "{\"account\":\" \",\"name\":\"张三\",\"password\":\"Pass!234\"}"),
                "员工账号不能为空", "must not be blank");
    }

    @Test
    void ompLogin_blankAccount_chineseMessage() throws Exception {
        expectChineseValidation(
                postJson("/api/omp/auth/login", "{\"account\":\" \",\"password\":\"x\"}"),
                "账号不能为空", "must not be blank");
    }

    // ---------------------------------------------------------- OMS

    @Test
    void omsLogin_blankPassword_chineseMessage() throws Exception {
        expectChineseValidation(
                postJson("/api/oms/auth/login", "{\"account\":\"cust\",\"password\":\" \"}"),
                "密码不能为空", "must not be blank");
    }

    @Test
    void omsStore_blankShopCode_chineseMessage() throws Exception {
        expectChineseValidation(
                mockMvc.perform(post("/api/oms/stores")
                        .header("X-Tenant-Id", 1)
                        .param("account", "anyone")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":1,\"sourceCode\":\"tiktok_shop\",\"shopCode\":\" \",\"name\":\"店\"}")),
                "店铺编码不能为空", "must not be blank");
    }

    @Test
    void omsCombo_emptyComponents_chineseMessage() throws Exception {
        expectChineseValidation(
                mockMvc.perform(post("/api/oms/products/combo")
                        .header("X-Tenant-Id", 1)
                        .param("customerId", "1")
                        .param("account", "anyone")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"CB-BV1\",\"name\":\"组合\",\"components\":[]}")),
                "组件明细不能为空", "must not be empty");
    }

    @Test
    void omsCombo_zeroQtyPerCombo_chineseMessage() throws Exception {
        expectChineseValidation(
                mockMvc.perform(post("/api/oms/products/combo")
                        .header("X-Tenant-Id", 1)
                        .param("customerId", "1")
                        .param("account", "anyone")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"CB-BV2\",\"name\":\"组合\","
                                + "\"components\":[{\"componentProductId\":1,\"qtyPerCombo\":0}]}")),
                "每套组件数量必须大于 0", "must be greater than 0");
    }

    @Test
    void omsRecharge_nullCurrency_chineseMessage() throws Exception {
        // 充值 currency 校验统一（§52 登记项①裁定）：@NotNull → @NotBlank，
        // 文案与服务层 RechargeService 既有原文「充值币种必选」逐字对齐，null 与空串两路同文案
        expectChineseValidation(
                mockMvc.perform(post("/api/oms/billing/recharges")
                        .header("X-Tenant-Id", 1)
                        .param("customerId", "1")
                        .param("account", "anyone")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":100}")),
                "充值币种必选", "must not be blank");
    }

    @Test
    void omsRecharge_blankCurrency_chineseMessage() throws Exception {
        expectChineseValidation(
                mockMvc.perform(post("/api/oms/billing/recharges")
                        .header("X-Tenant-Id", 1)
                        .param("customerId", "1")
                        .param("account", "anyone")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currency\":\"\",\"amount\":100}")),
                "充值币种必选", "must not be blank");
    }

    // ---------------------------------------------------------- WMS

    @Test
    void wmsDispositionState_blankCode_chineseMessage() throws Exception {
        expectChineseValidation(
                postJson("/api/wms/disposition-states",
                        "{\"code\":\" \",\"name\":\"状态\",\"actionType\":\"DISPOSE\",\"targetPart\":\"GOOD\"}"),
                "处置状态编码不能为空", "must not be blank");
    }

    @Test
    void wmsExceptionParcel_missingType_chineseMessage() throws Exception {
        expectChineseValidation(
                postJson("/api/wms/exception-parcels", "{\"warehouseId\":1,\"locationId\":1}"),
                "异常类型不能为空", "must not be null");
    }

    @Test
    void wmsReceive_missingOrderId_chineseMessage() throws Exception {
        expectChineseValidation(
                postJson("/api/wms/inbound-orders/receive", "{\"lines\":[]}"),
                "入库单不能为空", "must not be null");
    }

    @Test
    void wmsArrivalScan_blankBarcode_chineseMessage() throws Exception {
        // 参数级约束（ConstraintViolation 路径）：口径与请求体字段校验一致
        expectChineseValidation(
                mockMvc.perform(post("/api/wms/arrival-scans")
                        .header("X-Tenant-Id", 1)
                        .param("warehouseId", "1")
                        .param("barcode", "")),
                "条码不能为空", "must not be blank");
    }
}
