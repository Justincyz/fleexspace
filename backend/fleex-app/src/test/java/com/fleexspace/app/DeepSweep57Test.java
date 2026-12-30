package com.fleexspace.app;

import com.fleexspace.app.web.GlobalExceptionHandler;
import com.fleexspace.common.api.ApiResponse;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.sql.SQLException;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖五十七轮：主数据/账号面唯一约束并发撞库翻译残面。
 * 服务层查重为第一道防线（DUPLICATE_CODE 409 明示），并发竞态漏网撞 DB
 * 唯一约束此前只回通用 400「数据完整性校验未通过」，与串行查重口径不一致、
 * 前端无法按 DUPLICATE_CODE 呈现。现按约束名翻译同口径 409 业务文案，
 * 不泄露约束名/SQL。
 */
class DeepSweep57Test {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    private ResponseEntity<ApiResponse<Void>> translate(String constraintName) {
        var hibernate = new ConstraintViolationException(
                "could not execute statement", new SQLException("raw driver detail"), constraintName);
        return handler.handleDataIntegrityViolation(
                new DataIntegrityViolationException("wrap", hibernate));
    }

    @Test
    void masterDataDuplicateConstraintsTranslateToDuplicateCode409() {
        Map<String, String> cases = Map.ofEntries(
                Map.entry("uq_md_warehouse_tenant_code", "仓库编码已存在"),
                Map.entry("uq_md_zone_tenant_warehouse_code", "库区编码"),
                Map.entry("uq_md_location_tenant_zone_code", "库位编码"),
                Map.entry("uq_md_product_tenant_customer_sku", "SKU"),
                Map.entry("uq_md_box_type_tenant_customer_barcode", "箱条码"),
                Map.entry("uq_md_customer_tenant_code", "客户代码已存在"),
                Map.entry("uq_md_customer_tenant_admin_account", "OMS 管理员账号已存在"),
                Map.entry("uq_md_logistics_carrier_code", "物流商编码已存在"),
                Map.entry("uq_md_logistics_channel_code", "渠道编码已存在"),
                Map.entry("uq_platform_employee_tenant_account", "员工账号已存在"),
                Map.entry("uq_platform_role_tenant_name", "角色名已存在"),
                Map.entry("uq_oms_account_tenant_account", "OMS 账号已存在"),
                Map.entry("uq_oms_role_tenant_customer_name", "角色名"),
                Map.entry("uq_platform_tenant_code", "租户编码已存在"),
                Map.entry("uq_platform_source_platform_tenant_code", "来源代码已存在"),
                Map.entry("uq_in_disposition_state_code", "处置状态代码已存在"),
                Map.entry("uq_int_platform_conn_shop", "店铺已登记"),
                Map.entry("uq_platform_store_tenant_customer_source_shop", "店铺已登记"));
        cases.forEach((constraint, messagePart) -> {
            var resp = translate(constraint);
            assertEquals(HttpStatus.CONFLICT, resp.getStatusCode(), constraint);
            assertEquals("DUPLICATE_CODE", resp.getBody().code(), constraint);
            assertTrue(resp.getBody().message().contains(messagePart),
                    constraint + " -> " + resp.getBody().message());
            assertFalse(resp.getBody().message().contains(constraint), constraint);
            assertFalse(resp.getBody().message().contains("raw driver detail"), constraint);
        });
    }

    @Test
    void duplicateConstraintNameRecoveredFromDriverMessage() {
        var driver = new RuntimeException(
                "ERROR: duplicate key value violates unique constraint \"uq_md_product_tenant_customer_sku\"");
        var resp = handler.handleDataIntegrityViolation(
                new DataIntegrityViolationException("wrap", driver));
        assertEquals(HttpStatus.CONFLICT, resp.getStatusCode());
        assertEquals("DUPLICATE_CODE", resp.getBody().code());
        assertTrue(resp.getBody().message().contains("SKU"), resp.getBody().message());
    }
}
