package com.fleexspace.app;

import com.fleexspace.app.web.GlobalExceptionHandler;
import com.fleexspace.common.api.ApiResponse;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DB 完整性约束兜底翻译（第十九支完整性兜底服务层配合包）：第十九支六条约束撞库时
 * GlobalExceptionHandler 必须按约束名回业务原文——不回 500、不泄露 SQL/约束名。
 * 本包不应用第十九支迁移，撞库以模拟异常钉（Hibernate 约束名路径 + PG 驱动消息检索路径）。
 */
class DataIntegrityTranslationTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    private ResponseEntity<ApiResponse<Void>> translateViaHibernateName(String constraintName) {
        var hibernate = new ConstraintViolationException(
                "could not execute statement", new SQLException("raw driver detail"), constraintName);
        return handler.handleDataIntegrityViolation(
                new DataIntegrityViolationException("wrap", hibernate));
    }

    private void assertTranslation(ResponseEntity<ApiResponse<Void>> resp, HttpStatus status,
                                   String errorCode, String messagePart) {
        assertEquals(status, resp.getStatusCode());
        ApiResponse<Void> body = resp.getBody();
        assertEquals(errorCode, body.code());
        assertTrue(body.message().contains(messagePart), body.message());
        // 兜底翻译不得向前端泄露底层细节：约束名与驱动原文一律不出面
        assertFalse(body.message().contains("uq_bl_"), body.message());
        assertFalse(body.message().contains("ck_inv_"), body.message());
        assertFalse(body.message().contains("raw driver detail"), body.message());
    }

    @Test
    void planCodeConstraintTranslatesToDuplicateCode409() {
        assertTranslation(translateViaHibernateName("uq_bl_pricing_plan_code"),
                HttpStatus.CONFLICT, "DUPLICATE_CODE", "方案编码在该租户内已存在");
    }

    @Test
    void rentTableConstraintTranslatesToDuplicateCode409() {
        assertTranslation(translateViaHibernateName("uq_bl_plan_rent_table_plan_type"),
                HttpStatus.CONFLICT, "DUPLICATE_CODE", "仓租表已存在");
    }

    @Test
    void rentTierConstraintTranslatesToValidation400() {
        assertTranslation(translateViaHibernateName("uq_bl_plan_rent_tier_table_from"),
                HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "库龄档起始天数重复");
    }

    @Test
    void freightBandConstraintTranslatesToValidation400() {
        assertTranslation(translateViaHibernateName("uq_bl_freight_band_owner_zone_end"),
                HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "重量段段界重复");
    }

    @Test
    void surchargeProvinceConstraintTranslatesToValidation400() {
        assertTranslation(translateViaHibernateName("uq_bl_surcharge_province_rate_surcharge_province"),
                HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "省州费率省份重复");
    }

    @Test
    void countedQtyCheckConstraintTranslatesToValidation400() {
        assertTranslation(translateViaHibernateName("ck_inv_stocktake_line_counted_qty_nonneg"),
                HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "实盘数不得为负");
    }

    /** P0011 绑定客户唯一约束（第二十支草案）：撞库回 409 业务文案，不泄露约束名。 */
    @Test
    void employeeCustomerBindingConstraintTranslatesToDuplicateCode409() {
        var resp = translateViaHibernateName("uq_platform_employee_customer_binding_customer");
        assertEquals(HttpStatus.CONFLICT, resp.getStatusCode());
        assertEquals("DUPLICATE_CODE", resp.getBody().code());
        assertTrue(resp.getBody().message().contains("已绑定负责员工"), resp.getBody().message());
        assertFalse(resp.getBody().message()
                .contains("uq_platform_employee_customer_binding_customer"), resp.getBody().message());
    }

    /** 约束名不在 Hibernate 异常上时，回退到异常链消息检索（PG 驱动原文含约束名）。 */
    @Test
    void constraintNameRecoveredFromDriverMessage() {
        var driver = new RuntimeException(
                "ERROR: duplicate key value violates unique constraint \"uq_bl_pricing_plan_code\"");
        var resp = handler.handleDataIntegrityViolation(
                new DataIntegrityViolationException("wrap", driver));
        assertEquals(HttpStatus.CONFLICT, resp.getStatusCode());
        assertEquals("DUPLICATE_CODE", resp.getBody().code());
    }

    /** 未知约束：回通用校验文案（400），不回 500、不泄露约束名。 */
    @Test
    void unknownConstraintFallsBackToGenericValidation() {
        var resp = translateViaHibernateName("uq_some_future_constraint");
        assertEquals(HttpStatus.BAD_REQUEST, resp.getStatusCode());
        assertEquals("VALIDATION_FAILED", resp.getBody().code());
        assertTrue(resp.getBody().message().contains("数据完整性校验未通过"), resp.getBody().message());
        assertFalse(resp.getBody().message().contains("uq_some_future_constraint"), resp.getBody().message());
    }

    /** 无任何约束信息的完整性异常同样落通用文案，不回 500。 */
    @Test
    void bareIntegrityViolationFallsBackToGenericValidation() {
        var resp = handler.handleDataIntegrityViolation(new DataIntegrityViolationException("boom"));
        assertEquals(HttpStatus.BAD_REQUEST, resp.getStatusCode());
        assertEquals("VALIDATION_FAILED", resp.getBody().code());
    }
}
