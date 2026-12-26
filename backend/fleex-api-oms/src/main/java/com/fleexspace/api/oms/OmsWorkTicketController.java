package com.fleexspace.api.oms;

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
 * OMS 工单（深挖三十六轮立项）：客户建单/查单/回复/确认关闭，账号定归属
 * 客户、不接受自报 customerId，他人单 404（与退件面 §55 同口径）。
 */
@RestController
@RequestMapping("/api/oms/tickets")
public class OmsWorkTicketController {

    private final WorkTicketService ticketService;

    public OmsWorkTicketController(WorkTicketService ticketService) {
        this.ticketService = ticketService;
    }

    public record CreateTicketRequest(Long warehouseId, WorkTicket.Category category,
                                      WorkTicket.Priority priority,
                                      @NotBlank(message = "工单标题不能为空") String title,
                                      String description, String relatedDocNo) {
    }

    public record ReplyRequest(@NotBlank(message = "回复内容不能为空") String content) {
    }

    @PostMapping
    public ApiResponse<WorkTicket> create(@RequestHeader("X-Tenant-Id") Long tenantId,
                                          @RequestParam String account,
                                          @Valid @RequestBody CreateTicketRequest req) {
        return ApiResponse.ok(ticketService.createForCustomer(tenantId, account,
                new WorkTicketService.CreateCommand(null, req.warehouseId(), req.category(),
                        req.priority(), req.title(), req.description(), req.relatedDocNo())));
    }

    @GetMapping
    public ApiResponse<WorkTicketService.TicketPage> list(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam String account,
            @RequestParam(required = false) WorkTicket.Status status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(ticketService.pageForCustomer(tenantId, account, status, page, size));
    }

    @GetMapping("/{id}")
    public ApiResponse<WorkTicketService.TicketDetail> detail(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam String account, @PathVariable Long id) {
        return ApiResponse.ok(ticketService.detailForCustomer(tenantId, account, id));
    }

    @PostMapping("/{id}/replies")
    public ApiResponse<WorkTicket> reply(@RequestHeader("X-Tenant-Id") Long tenantId,
                                         @RequestParam String account, @PathVariable Long id,
                                         @Valid @RequestBody ReplyRequest req) {
        return ApiResponse.ok(ticketService.replyForCustomer(tenantId, account, id, req.content()));
    }

    @PostMapping("/{id}/close")
    public ApiResponse<WorkTicket> close(@RequestHeader("X-Tenant-Id") Long tenantId,
                                         @RequestParam String account, @PathVariable Long id) {
        return ApiResponse.ok(ticketService.closeForCustomer(tenantId, account, id));
    }
}
