package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.platform.domain.ExchangeRate;
import com.fleexspace.platform.service.AuditService;
import com.fleexspace.platform.service.SystemSettingService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * OMP：系统设置 · 汇率管理（TC-WP01-014 汇率腿，系统设置面补齐包，契约 OMP v1.0.20 新增）。
 * SystemSettingService 的汇率自维护此前仅服务层（SystemSettingTest 数据口径），无 REST 面
 * （FEATURE-MAP 缺口④：014 未转维持）。本控制器按权限树「汇率管理」五节点开面：
 * 列表搜索 / 新增 / 编辑 / 删除 / 操作日志——服务层口径为「同币对重复维护即原地更新」，
 * 故新增与编辑同走 POST 维护入口（回保存后视图，updatedAt 即上次更新时间留痕，
 * 与审计 EXCHANGE_RATE_UPDATED 双锚）；删除为物理删除 + 审计 EXCHANGE_RATE_DELETED；
 * 操作日志固定 targetType=ExchangeRate 复用审计查询面（分页非法拒绝口径与
 * /api/omp/audit-logs 一致）。
 *
 * <p>范围注记：品牌设置按 D0011 关闭、公告按 P0010 待批——两者服务层虽在，
 * 本控制器不设任何品牌/公告映射。汇率仅为自维护参考表：计费链无跨币种换算
 * （规格 §2.3 / P0008），本面不接任何计费路径。
 * 操作人经 OmpActorResolver 取令牌员工账号落痕（深挖二十五轮，legacy
 * 无令牌回落 omp-admin）。
 */
@RestController
@RequestMapping("/api/omp/exchange-rates")
public class ExchangeRateController {

    private final SystemSettingService settingService;
    private final AuditService auditService;
    private final OmpActorResolver actorResolver;

    public ExchangeRateController(SystemSettingService settingService, AuditService auditService, OmpActorResolver actorResolver) {
        this.settingService = settingService;
        this.auditService = auditService;
        this.actorResolver = actorResolver;
    }

    /** 汇率回读视图：updatedAt = 上次更新时间（TC-WP01-014 留痕要求）。 */
    public record ExchangeRateView(Long id, String fromCurrency, String toCurrency,
                                   BigDecimal rate, Instant createdAt, Instant updatedAt) {

        static ExchangeRateView of(ExchangeRate r) {
            return new ExchangeRateView(r.getId(), r.getFromCurrency(), r.getToCurrency(),
                    r.getRate(), r.getCreatedAt(), r.getUpdatedAt());
        }
    }

    public record SaveExchangeRateRequest(
            @NotBlank(message = "源币种不能为空") String fromCurrency,
            @NotBlank(message = "目标币种不能为空") String toCurrency,
            @NotNull(message = "汇率不能为空")
            @Positive(message = "汇率必须大于 0") BigDecimal rate) {
    }

    /** 汇率列表搜索：keyword 按币种代码包含匹配（不分大小写），缺省全量。 */
    @GetMapping
    public ApiResponse<List<ExchangeRateView>> list(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                    @RequestParam(required = false) String keyword) {
        return ApiResponse.ok(settingService.searchRates(tenantId, keyword).stream()
                .map(ExchangeRateView::of)
                .toList());
    }

    /** 汇率维护（新增/编辑同口径）：同币对已存在即原地更新，返回保存后视图。 */
    @PostMapping
    public ApiResponse<ExchangeRateView> save(@RequestHeader("X-Tenant-Id") Long tenantId,
                                              @RequestHeader(value = "Authorization", required = false) String authorization,
                                              @Valid @RequestBody SaveExchangeRateRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(ExchangeRateView.of(settingService.upsertRate(
                tenantId, req.fromCurrency(), req.toCurrency(), req.rate(), operator)));
    }

    /** 汇率删除：租户内不存在（含他租户 id）回 404「汇率不存在」。 */
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@RequestHeader("X-Tenant-Id") Long tenantId, @RequestHeader(value = "Authorization", required = false) String authorization, @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        settingService.deleteRate(tenantId, id, operator);
        return ApiResponse.ok(null);
    }

    /** 汇率操作日志：固定只查 ExchangeRate 对象的审计记录，分页口径与审计日志面一致。 */
    @GetMapping("/operation-logs")
    public ApiResponse<AuditService.AuditLogPage> operationLogs(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String actorAccount,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(auditService.pageLogs(tenantId, "ExchangeRate", null, action,
                actorAccount, from, to, page, size));
    }
}
