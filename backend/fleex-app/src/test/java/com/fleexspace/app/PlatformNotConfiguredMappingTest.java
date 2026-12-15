package com.fleexspace.app;

import com.fleexspace.app.web.GlobalExceptionHandler;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.integration.canonical.PlatformCanonical;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 平台应用凭证未配置异常映射（D0017 B2 前端管理面包后端小修）：
 * begin-authorization 在凭证未注入时适配器抛 PlatformNotConfiguredException，
 * 全局处理必须回明示业务错误 PLATFORM_NOT_CONFIGURED + 400，不得漏 500。
 */
class PlatformNotConfiguredMappingTest {

    @Test
    void unconfiguredCredentialsMapToBusinessErrorNot500() {
        var handler = new GlobalExceptionHandler();
        ResponseEntity<ApiResponse<Void>> resp = handler.handlePlatformNotConfigured(
                new PlatformCanonical.PlatformNotConfiguredException(
                        "Shopify 应用凭证未配置（FLEEX_SHOPIFY_CLIENT_ID/SECRET/REDIRECT_URI），"
                                + "完成开发者申请后注入，骨架期不冒充已联通"));
        assertEquals(HttpStatus.BAD_REQUEST, resp.getStatusCode());
        ApiResponse<Void> body = resp.getBody();
        assertEquals("PLATFORM_NOT_CONFIGURED", body.code());
        assertTrue(body.message().contains("Shopify 应用凭证未配置"), body.message());
    }
}
