package com.fleexspace.integration.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.integration.canonical.PlatformCanonical;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 平台适配器注册表：按 platformCode 路由到 fleex-integration-adapters
 * 的具体适配器（Shopify 首发）。未实现平台明示拒绝，不冒充已对接；
 * 新增平台只加适配器 bean，通用层零改动（规格 §11.1.1 解耦）。
 */
@Component
public class PlatformAdapterRegistry {

    private final Map<String, PlatformCanonical.PlatformAdapter> adapters;

    public PlatformAdapterRegistry(List<PlatformCanonical.PlatformAdapter> adapters) {
        this.adapters = adapters.stream().collect(Collectors.toMap(
                PlatformCanonical.PlatformAdapter::platformCode, Function.identity(),
                (a, b) -> {
                    throw new IllegalStateException("平台适配器重复注册: " + a.platformCode());
                }));
    }

    public PlatformCanonical.PlatformAdapter require(String platformCode) {
        PlatformCanonical.PlatformAdapter adapter = adapters.get(platformCode);
        if (adapter == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "平台适配器未实现（排期 Shopify → TikTok → eBay → Amazon → Walmart → Temu → Shopline）: "
                            + platformCode);
        }
        return adapter;
    }

    public boolean supports(String platformCode) {
        return adapters.containsKey(platformCode);
    }
}
