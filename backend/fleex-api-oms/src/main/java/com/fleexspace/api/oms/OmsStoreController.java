package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.Store;
import com.fleexspace.platform.service.StoreService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * OMS：店铺主数据（规格 §4.5 / TC-WP02-010，主数据 REST 面补齐包，契约 OMS v1.0.13）——
 * 此前 StoreService 服务层完整但无任何控制器（B9 缺口③）。店铺是客户自有主数据
 * （服务层审计主体 OMS_ACCOUNT），归 OMS 客户面：建 / 改 / 查 / 列表。
 * 口径：shopCode 创建后不可改（改码回 400 IMMUTABLE_FIELD，服务层硬校验）；
 * credentialRef 只存保险库引用——回读面一律走 StoreView 掩码（只出掩码与在册标记，
 * 与客户 API Key 查询面同口径，引用全文不出服务端回读面）。客户范围守卫：
 * 店铺不属该客户回 404，不泄露存在性。来源（平台/ERP）维度维护在 OMP 面。
 */
@RestController
@RequestMapping("/api/oms/stores")
public class OmsStoreController {

    private final StoreService storeService;

    public OmsStoreController(StoreService storeService) {
        this.storeService = storeService;
    }

    /** 店铺回读视图：credentialRef 只出掩码（末 4 位）与在册标记，全文不回显。 */
    public record StoreView(Long id, Long customerId, String sourceCode, String shopCode, String name,
                            String siteRegion, Store.AuthStatus authStatus, Store.SyncStatus syncStatus,
                            String connectionId, String credentialRefMasked, boolean credentialRefPresent,
                            Map<String, String> extAttrs, boolean inventorySyncEnabled) {
        static StoreView of(Store s) {
            String ref = s.getCredentialRef();
            String masked = ref == null ? null : (ref.length() <= 4 ? "****" : "****" + ref.substring(ref.length() - 4));
            return new StoreView(s.getId(), s.getCustomerId(), s.getSourceCode(), s.getShopCode(), s.getName(),
                    s.getSiteRegion(), s.getAuthStatus(), s.getSyncStatus(), s.getConnectionId(),
                    masked, ref != null, s.getExtAttrs(), s.isInventorySyncEnabled());
        }
    }

    public record CreateStoreRequest(@NotNull(message = "客户不能为空") Long customerId, @NotBlank(message = "来源编码不能为空") String sourceCode,
                                     @NotBlank(message = "店铺编码不能为空") String shopCode, @NotBlank(message = "店铺名称不能为空") String name,
                                     String siteRegion, String connectionId, String credentialRef,
                                     Map<String, String> extAttrs, boolean inventorySyncEnabled) {
    }

    public record UpdateStoreRequest(String shopCode, String name, String siteRegion,
                                     Map<String, String> extAttrs, Store.AuthStatus authStatus,
                                     Store.SyncStatus syncStatus, String credentialRef) {
    }

    @PostMapping
    public ApiResponse<StoreView> create(@RequestHeader("X-Tenant-Id") Long tenantId,
                                         @RequestParam String account,
                                         @Valid @RequestBody CreateStoreRequest req) {
        StoreService.CreateStoreCommand cmd = new StoreService.CreateStoreCommand(
                req.customerId(), req.sourceCode(), req.shopCode(), req.name(), req.siteRegion(),
                req.connectionId(), req.credentialRef(), req.extAttrs(), req.inventorySyncEnabled());
        return ApiResponse.ok(StoreView.of(storeService.createStore(tenantId, cmd, account)));
    }

    @GetMapping
    public ApiResponse<List<StoreView>> list(@RequestHeader("X-Tenant-Id") Long tenantId,
                                             @RequestParam Long customerId) {
        return ApiResponse.ok(storeService.listStores(tenantId, customerId).stream()
                .map(StoreView::of).toList());
    }

    @GetMapping("/{id}")
    public ApiResponse<StoreView> get(@RequestHeader("X-Tenant-Id") Long tenantId,
                                      @PathVariable Long id,
                                      @RequestParam Long customerId) {
        return ApiResponse.ok(StoreView.of(scopedStore(tenantId, customerId, id)));
    }

    /** 更新店铺：shopCode 携带异值回 400 IMMUTABLE_FIELD（服务层）；凭证只允许换引用。 */
    @PutMapping("/{id}")
    public ApiResponse<StoreView> update(@RequestHeader("X-Tenant-Id") Long tenantId,
                                         @PathVariable Long id,
                                         @RequestParam Long customerId,
                                         @RequestParam String account,
                                         @Valid @RequestBody UpdateStoreRequest req) {
        scopedStore(tenantId, customerId, id);
        return ApiResponse.ok(StoreView.of(storeService.updateStore(tenantId, id, req.shopCode(), req.name(),
                req.siteRegion(), req.extAttrs(), req.authStatus(), req.syncStatus(),
                req.credentialRef(), account)));
    }

    private Store scopedStore(Long tenantId, Long customerId, Long storeId) {
        Store s = storeService.getStore(tenantId, storeId);
        if (!s.getCustomerId().equals(customerId)) {
            throw new BizException(ErrorCode.NOT_FOUND, "店铺不存在: " + storeId);
        }
        return s;
    }
}
