package com.fleexspace.api.wms;

import com.fleexspace.api.wms.service.WmsActorResolver;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.domain.WorkTicket;
import com.fleexspace.masterdata.service.WorkTicketService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * WMS 工单仓内处理（深挖三十六轮立项）：只见绑定本仓的工单（他仓 404），
 * 回复与状态流转（解决须结论）口径与 OMP 同源。
 */
@RestController
@RequestMapping("/api/wms/tickets")
public class WmsWorkTicketController {

    private final WorkTicketService ticketService;
    private final WmsActorResolver actorResolver;

    public WmsWorkTicketController(WorkTicketService ticketService,
                                   WmsActorResolver actorResolver) {
        this.ticketService = ticketService;
        this.actorResolver = actorResolver;
    }

    public record ReplyRequest(@NotBlank(message = "回复内容不能为空") String content) {
    }

    public record StatusRequest(WorkTicket.Status status, String resolution) {
    }

    @GetMapping
    public ApiResponse<WorkTicketService.TicketPage> list(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId,
            @RequestParam(required = false) WorkTicket.Status status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(ticketService.page(tenantId, status, null, warehouseId,
                null, page, size));
    }

    @GetMapping("/{id}")
    public ApiResponse<WorkTicketService.TicketDetail> detail(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId, @PathVariable Long id) {
        return ApiResponse.ok(ticketService.detailForWarehouse(tenantId, warehouseId, id));
    }

    @PostMapping("/{id}/replies")
    public ApiResponse<WorkTicket> reply(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam Long warehouseId, @PathVariable Long id,
            @Valid @RequestBody ReplyRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(ticketService.replyForWarehouse(tenantId, warehouseId, id,
                operator, req.content()));
    }

    @PostMapping("/{id}/status")
    public ApiResponse<WorkTicket> status(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam Long warehouseId, @PathVariable Long id,
            @Valid @RequestBody StatusRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        ticketService.detailForWarehouse(tenantId, warehouseId, id);
        return ApiResponse.ok(ticketService.transition(tenantId, id, req.status(),
                req.resolution(), "WMS", operator));
    }
}
