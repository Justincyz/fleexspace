package com.fleexspace.integration.adapters;

import com.fleexspace.integration.canonical.IntegrationCanonical;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 适配器骨架 + 编译期隔离守门（架构设计 §1.1/§1.5 验收 1）：
 * 本模块 pom 只允许依赖 fleex-integration，禁止核心域模块。
 */
class ErpPushInboundAdapterTest {

    @Test
    void descriptorDeclaresSourceRoleAndCapabilities() {
        ErpPushInboundAdapter adapter = new ErpPushInboundAdapter();
        assertEquals("erp-push-inbound", adapter.adapterId());
        assertEquals(IntegrationCanonical.AdapterRole.SOURCE, adapter.role());
        assertTrue(adapter.capabilities().documentTypes().contains("OUTBOUND_ORDER"));
        assertTrue(adapter.capabilities().documentTypes().contains("INBOUND_FORECAST"));
        assertTrue(adapter.capabilities().documentTypes().contains("RETURN_FORECAST"));
        assertTrue(adapter.capabilities().idempotencyKeySupported());
        assertTrue(adapter.capabilities().callbackSupported());
    }

    @Test
    void pomHasNoCoreDomainDependency() throws Exception {
        Path pom = Path.of("pom.xml");
        if (!Files.exists(pom)) {
            pom = Path.of("fleex-integration-adapters/pom.xml");
        }
        String content = Files.readString(pom);
        for (String core : new String[]{"fleex-platform", "fleex-masterdata", "fleex-inventory",
                "fleex-inbound", "fleex-outbound", "fleex-billing"}) {
            // 描述文字可提及，依赖声明不可出现
            assertFalse(content.contains("<artifactId>" + core + "</artifactId>"),
                    "适配器模块禁止依赖核心域: " + core);
        }
        assertTrue(content.contains("<artifactId>fleex-integration</artifactId>"));
    }
}
