package com.fleexspace.api.wms;

import com.fleexspace.api.wms.service.WmsActorResolver;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inbound.domain.RelabelWorkRecord;
import com.fleexspace.inbound.service.RelabelWorkService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * WMS：换标服务作业面（契约 WMS v1.0.20 新增，TC-WP07-013 落点）——换标作业记录
 * 队列（按仓库 + 状态页签）、建单、开始处理（确认并开始处理 → 待拣货）、拣货确认、
 * 完成（录实际换标件数）。作业记录是退件条件费用（二次换标费等）的触发凭证：
 * 无已完成记录不计费、有则按实际件数计（批次 J §J2 / TC-WP07-012/013 复刻口径）。
 */
@RestController
@RequestMapping("/api/wms/relabel-work-records")
public class WmsRelabelController {

    private final RelabelWorkService relabelWorkService;
    private final WmsActorResolver actorResolver;

    public WmsRelabelController(RelabelWorkService relabelWorkService, WmsActorResolver actorResolver) {
        this.relabelWorkService = relabelWorkService;
        this.actorResolver = actorResolver;
    }

    @GetMapping
    public ApiResponse<List<RelabelWorkRecord>> list(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @RequestParam Long warehouseId,
                                                     @RequestParam(required = false) RelabelWorkRecord.Status status) {
        return ApiResponse.ok(relabelWorkService.listForWarehouse(tenantId, warehouseId, status));
    }

    @GetMapping("/{id}")
    public ApiResponse<RelabelWorkRecord> detail(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                 @PathVariable Long id) {
        return ApiResponse.ok(relabelWorkService.get(tenantId, id));
    }

    @GetMapping("/by-return-order/{returnOrderId}")
    public ApiResponse<List<RelabelWorkRecord>> byReturnOrder(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                              @PathVariable Long returnOrderId) {
        return ApiResponse.ok(relabelWorkService.listForReturnOrder(tenantId, returnOrderId));
    }

    public record CreateRelabelWorkRequest(@NotNull(message = "退件单不能为空") Long returnOrderId,
                                           @NotNull(message = "退件行不能为空") Long returnLineId,
                                           int plannedQty,
                                           String newFnsku,
                                           String newFnskuBarcode) {
    }

    @PostMapping
    public ApiResponse<RelabelWorkRecord> create(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                 @RequestHeader(value = "Authorization", required = false) String authorization,
                                                 @Valid @RequestBody CreateRelabelWorkRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(relabelWorkService.create(tenantId, new RelabelWorkService.CreateCommand(
                req.returnOrderId(), req.returnLineId(), req.plannedQty(), req.newFnsku(),
                req.newFnskuBarcode()), operator));
    }

    /** 确认并开始处理：待处理 → 待拣货。 */
    @PostMapping("/{id}/start")
    public ApiResponse<RelabelWorkRecord> start(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @RequestHeader(value = "Authorization", required = false) String authorization,
                                                @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(relabelWorkService.start(tenantId, id, operator));
    }

    /** 拣货确认：待拣货 → 处理中。 */
    @PostMapping("/{id}/pick")
    public ApiResponse<RelabelWorkRecord> pick(@RequestHeader("X-Tenant-Id") Long tenantId,
                                               @RequestHeader(value = "Authorization", required = false) String authorization,
                                               @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(relabelWorkService.pick(tenantId, id, operator));
    }

    public record CompleteRelabelWorkRequest(int completedQty) {
    }

    /** 完成：处理中 → 已处理，录实际换标件数（计费触发量；0 = 核销完成）。 */
    @PostMapping("/{id}/complete")
    public ApiResponse<RelabelWorkRecord> complete(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                   @RequestHeader(value = "Authorization", required = false) String authorization,
                                                   @PathVariable Long id,
                                                   @Valid @RequestBody CompleteRelabelWorkRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(relabelWorkService.complete(tenantId, id, req.completedQty(), operator));
    }
}
