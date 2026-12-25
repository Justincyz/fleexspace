package com.fleexspace.integration.service;

import com.fleexspace.platform.service.AuditService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * 深挖十八轮·审计完整性（backend/README §144）：脱敏驼峰复合键绕过、
 * 配置类动作分类落 OPERATION/连接类污染。TDD 先红后绿。
 */
class DeepSweep18AuditTest {

    @Test
    void sanitizeCoversCamelCaseSensitiveKeys() {
        String out = AuditService.sanitize(
                "reason=authToken=abc123 bindToken=xyz789 newPassword=p@ss serialNo=6222020200");
        assertFalse(out.contains("abc123"), out);
        assertFalse(out.contains("xyz789"), out);
        assertFalse(out.contains("p@ss"), out);
        assertFalse(out.contains("6222020200"), out);
        String json = AuditService.sanitize("{\"authToken\":\"tok-secret-1\",\"note\":\"ok\"}");
        assertFalse(json.contains("tok-secret-1"), json);
    }

    @Test
    void classifyConfigActions() {
        assertEquals(AuditService.CATEGORY_CONFIGURATION,
                AuditService.classify("FEE_ITEM_UPDATED", "FeeItem"));
        assertEquals(AuditService.CATEGORY_CONFIGURATION,
                AuditService.classify("PRICING_PLAN_APPROVED", "PricingPlan"));
        assertEquals(AuditService.CATEGORY_CONFIGURATION,
                AuditService.classify("DISPOSITION_STATE_CREATED", "DispositionState"));
        assertEquals(AuditService.CATEGORY_CONFIGURATION,
                AuditService.classify("PLATFORM_ORDER_RULE_CREATED", "PlatformOrderRule"));
        assertEquals(AuditService.CATEGORY_CONFIGURATION,
                AuditService.classify("RENT_TABLE_SAVED", "PricingPlan"));
        assertEquals(AuditService.CATEGORY_CONFIGURATION,
                AuditService.classify("FREIGHT_SURCHARGE_UPDATED", "Freight"));
        assertEquals(AuditService.CATEGORY_CONNECTION,
                AuditService.classify("PLATFORM_CONNECTION_AUTHORIZED", "PlatformConnection"));
    }
}
