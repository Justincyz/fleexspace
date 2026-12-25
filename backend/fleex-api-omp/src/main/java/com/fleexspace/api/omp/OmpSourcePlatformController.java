package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.platform.domain.SourcePlatform;
import com.fleexspace.platform.service.StoreService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * OMP：来源平台/ERP 维度（规格 §4.5 / TC-WP01-016 平台面，主数据 REST 面补齐包，
 * 契约 OMP v1.0.13）——平台与 ERP 共用 SourcePlatform 一个维度（sourceType 区分），
 * 是运营侧维护的全局维度（服务层审计主体 EMPLOYEE），归 OMP；店铺本体在 OMS 客户面。
 * 代码租户内唯一（撞码回 409 DUPLICATE_CODE，服务层既有口径）。
 */
@RestController
@RequestMapping("/api/omp/source-platforms")
public class OmpSourcePlatformController {

    private final StoreService storeService;
    private final OmpActorResolver actorResolver;

    public OmpSourcePlatformController(StoreService storeService, OmpActorResolver actorResolver) {
        this.storeService = storeService;
        this.actorResolver = actorResolver;
    }

    public record CreateSourceRequest(@NotBlank(message = "来源编码不能为空") String code, @NotBlank(message = "来源名称不能为空") String name,
                                      @NotNull(message = "来源类型不能为空") SourcePlatform.SourceType sourceType,
                                      String adapterId, boolean authorizable) {
    }

    @PostMapping
    public ApiResponse<SourcePlatform> create(@RequestHeader("X-Tenant-Id") Long tenantId,
                                              @RequestHeader(value = "Authorization", required = false) String authorization,
                                              @Valid @RequestBody CreateSourceRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(storeService.createSource(tenantId, req.code(), req.name(),
                req.sourceType(), req.adapterId(), req.authorizable(), operator));
    }

    /** 来源列表：sourceType 必填（PLATFORM / ERP 分面读取，与服务层口径一致）。 */
    @GetMapping
    public ApiResponse<List<SourcePlatform>> list(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @RequestParam SourcePlatform.SourceType sourceType) {
        return ApiResponse.ok(storeService.listSources(tenantId, sourceType));
    }
}
