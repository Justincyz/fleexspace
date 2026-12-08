package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.domain.CustomerApiKey;
import com.fleexspace.masterdata.service.CustomerService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * OMS：客户 API Key 查询面（TC-WP02-002 API 信息面，主数据 REST 面补齐包，
 * 契约 OMS v1.0.13）——此前 listApiKeys 仅服务层，B9 以 DbTool 只读回读代偿，本面包转正。
 * 安全口径：appKey 为公开标识可全文回读；appSecret 只回长度与掩码，原文永不出服务端
 * （与店铺 credentialRef 回读面同口径）。客户不存在回 404（getCustomer 口径先行校验）。
 */
@RestController
@RequestMapping("/api/oms/api-keys")
public class OmsApiKeyController {

    private final CustomerService customerService;

    public OmsApiKeyController(CustomerService customerService) {
        this.customerService = customerService;
    }

    /** API Key 回读视图：secret 只出长度 + 固定掩码，不含原文任何片段。 */
    public record ApiKeyView(Long id, Long customerId, String appKey, int appSecretLength,
                             String appSecretMasked, String remark, Instant createdAt, String createdBy) {
        static ApiKeyView of(CustomerApiKey k) {
            String secret = k.getAppSecret();
            return new ApiKeyView(k.getId(), k.getCustomerId(), k.getAppKey(),
                    secret == null ? 0 : secret.length(), "********",
                    k.getRemark(), k.getCreatedAt(), k.getCreatedBy());
        }
    }

    @GetMapping
    public ApiResponse<List<ApiKeyView>> list(@RequestHeader("X-Tenant-Id") Long tenantId,
                                              @RequestParam Long customerId) {
        customerService.getCustomer(tenantId, customerId);
        return ApiResponse.ok(customerService.listApiKeys(tenantId, customerId).stream()
                .map(ApiKeyView::of).toList());
    }
}
