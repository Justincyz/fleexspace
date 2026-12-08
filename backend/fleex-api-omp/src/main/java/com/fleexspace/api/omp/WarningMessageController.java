package com.fleexspace.api.omp;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.service.AuthTokenService;
import com.fleexspace.platform.domain.WarningMessage;
import com.fleexspace.platform.service.WarningMessageService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * OMP：预警消息队列（P0009 / 契约 OMP v1.0.16）——呈现与处理闭环。
 * 与既有 /api/omp/warnings（WarningEvent 平台记录底座：余额预警等）分工不同：
 * 本面是规则引擎产生的预警消息（绑单据 + 仓库 + 客户 + 来源规则），两面并存不互替。
 *
 * <p>处理人解析（标记已处理时）：优先令牌过滤器挂在请求属性上的登录身份
 * （TokenAuthFilter.PRINCIPAL_ATTRIBUTE，严格口径）；过渡口径（legacy 头模式）下
 * 取 X-Operator 头；皆无时回落固定标识 "omp-operator"（与 WMS 面同款过渡口径）。
 */
@RestController
@RequestMapping("/api/omp/warning-messages")
public class WarningMessageController {

    /** 与 fleex-app TokenAuthFilter.PRINCIPAL_ATTRIBUTE 同值（api 层不反向依赖 app 装配层，以字面量对齐）。 */
    private static final String PRINCIPAL_ATTRIBUTE = "com.fleexspace.auth.principal";
    private static final String FALLBACK_OPERATOR = "omp-operator";

    private final WarningMessageService messageService;

    public WarningMessageController(WarningMessageService messageService) {
        this.messageService = messageService;
    }

    @GetMapping
    public ApiResponse<List<WarningMessage>> list(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam(required = false) String warningType,
            @RequestParam(required = false) WarningMessage.Status status,
            @RequestParam(required = false) Long handlerId,
            @RequestParam(required = false) Long warehouseId,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) Long ruleId,
            @RequestParam(required = false) String docNo,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant warnedFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant warnedTo) {
        return ApiResponse.ok(messageService.list(tenantId, new WarningMessageService.MessageFilter(
                warningType, status, handlerId, warehouseId, customerId, ruleId, docNo, warnedFrom, warnedTo)));
    }

    @GetMapping("/{id}")
    public ApiResponse<WarningMessage> get(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(messageService.get(tenantId, id));
    }

    /** 标记已处理：处理人 = 当前登录员工（解析口径见类注释）。 */
    @PostMapping("/{id}/handle")
    public ApiResponse<WarningMessage> handle(@RequestHeader("X-Tenant-Id") Long tenantId,
                                              @PathVariable Long id,
                                              @RequestHeader(value = "X-Operator", required = false) String operatorHeader,
                                              HttpServletRequest request) {
        Handler handler = resolveHandler(request, operatorHeader);
        return ApiResponse.ok(messageService.markHandled(tenantId, id, handler.id(), handler.name()));
    }

    /** 标记待处理（回退）：清空处理痕，消息重回待处理队列。 */
    @PostMapping("/{id}/unhandle")
    public ApiResponse<WarningMessage> unhandle(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @PathVariable Long id,
                                                @RequestHeader(value = "X-Operator", required = false) String operatorHeader,
                                                HttpServletRequest request) {
        Handler handler = resolveHandler(request, operatorHeader);
        return ApiResponse.ok(messageService.markPending(tenantId, id, handler.name()));
    }

    private record Handler(Long id, String name) {
    }

    private Handler resolveHandler(HttpServletRequest request, String operatorHeader) {
        Object attribute = request.getAttribute(PRINCIPAL_ATTRIBUTE);
        if (attribute instanceof AuthTokenService.AuthPrincipal principal) {
            return new Handler(principal.principalId(), principal.account());
        }
        if (operatorHeader != null && !operatorHeader.isBlank()) {
            return new Handler(null, operatorHeader);
        }
        return new Handler(null, FALLBACK_OPERATOR);
    }
}
