package com.fleexspace.api.wms.pda;

import com.fleexspace.api.wms.service.WmsActorResolver;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.domain.PdaDevice;
import com.fleexspace.masterdata.service.PdaDeviceService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * WMS PDA 扫码面（契约 WMS v1.0.27 新增 6 操作，设计 开发文档/PDA联动设计-20261220.md §5.2）：
 * 设备注册/心跳、条码解析、动作统一提交（幂等）、离线批量补传、任务队列。
 * 双因子：员工令牌（TokenAuthFilter）+ 设备凭证头（X-Pda-Device-Id / X-Pda-Device-Credential），
 * 注册端点以一次性绑定令牌替代设备凭证。设备绑定仓库与请求仓库不一致明示拒绝。
 */
@RestController
@RequestMapping("/api/wms/pda")
@Validated
public class PdaController {

    private final PdaDeviceService deviceService;
    private final PdaScanService scanService;
    private final WmsActorResolver actorResolver;

    public PdaController(PdaDeviceService deviceService, PdaScanService scanService,
                         WmsActorResolver actorResolver) {
        this.deviceService = deviceService;
        this.scanService = scanService;
        this.actorResolver = actorResolver;
    }

    public record RegisterRequest(@NotBlank(message = "绑定令牌不能为空") String bindToken,
                                  @NotBlank(message = "设备序列号不能为空") String deviceSerial,
                                  @NotBlank(message = "厂商不能为空") String vendor,
                                  String model, String appVersion) {}

    @PostMapping("/devices/register")
    public ApiResponse<PdaDeviceService.RegisterResult> register(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody RegisterRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(deviceService.register(tenantId, req.bindToken(), req.deviceSerial(),
                req.vendor(), req.model(), req.appVersion(), operator));
    }

    public record HeartbeatRequest(@NotBlank(message = "应用版本不能为空") String appVersion,
                                   Integer batteryPercent, Integer pendingSyncCount) {}

    @PostMapping("/devices/heartbeat")
    public ApiResponse<PdaDeviceService.HeartbeatResult> heartbeat(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "X-Pda-Device-Id", required = false) Long deviceId,
            @RequestHeader(value = "X-Pda-Device-Credential", required = false) String credential,
            @Valid @RequestBody HeartbeatRequest req) {
        return ApiResponse.ok(deviceService.heartbeat(tenantId, deviceId, credential,
                req.appVersion(), req.batteryPercent(), req.pendingSyncCount()));
    }

    public record ResolveRequest(@NotNull(message = "仓库不能为空") Long warehouseId,
                                 @NotBlank(message = "条码不能为空") String barcode,
                                 String symbology, String context) {}

    @PostMapping("/scan/resolve")
    public ApiResponse<PdaScanService.ResolveResult> resolve(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "X-Pda-Device-Id", required = false) Long deviceId,
            @RequestHeader(value = "X-Pda-Device-Credential", required = false) String credential,
            @Valid @RequestBody ResolveRequest req) {
        PdaDevice device = deviceService.authenticate(tenantId, deviceId, credential);
        requireWarehouse(device, req.warehouseId());
        return ApiResponse.ok(scanService.resolve(tenantId, req.warehouseId(), req.barcode(), req.context()));
    }

    public record ActionRequest(@NotBlank(message = "clientActionId 不能为空") String clientActionId,
                                @NotBlank(message = "动作不能为空") String action,
                                @NotBlank(message = "条码不能为空") String barcode,
                                Long refId, Integer qty, String locationBarcode, Instant scannedAt) {
        PdaScanService.ActionCommand toCommand() {
            return new PdaScanService.ActionCommand(clientActionId, action, barcode, refId, qty,
                    locationBarcode, scannedAt);
        }
    }

    @PostMapping("/scan/actions")
    public ApiResponse<PdaScanService.Receipt> submitAction(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Pda-Device-Id", required = false) Long deviceId,
            @RequestHeader(value = "X-Pda-Device-Credential", required = false) String credential,
            @Valid @RequestBody ActionRequest req) {
        PdaDevice device = deviceService.authenticate(tenantId, deviceId, credential);
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(scanService.submit(tenantId, device, operator, req.toCommand()));
    }

    public record BatchSyncRequest(@NotNull(message = "actions 不能为空")
                                   @Size(max = 200, message = "单批补传上限 200 条")
                                   List<@Valid ActionRequest> actions) {}

    @PostMapping("/sync/batch")
    public ApiResponse<Map<String, List<PdaScanService.Receipt>>> batchSync(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "X-Pda-Device-Id", required = false) Long deviceId,
            @RequestHeader(value = "X-Pda-Device-Credential", required = false) String credential,
            @Valid @RequestBody BatchSyncRequest req) {
        PdaDevice device = deviceService.authenticate(tenantId, deviceId, credential);
        String operator = actorResolver.resolve(tenantId, authorization).account();
        List<PdaScanService.Receipt> receipts = scanService.batchSync(tenantId, device, operator,
                req.actions().stream().map(ActionRequest::toCommand).toList());
        return ApiResponse.ok(Map.of("receipts", receipts));
    }

    @GetMapping("/tasks/next")
    public ApiResponse<Map<String, List<PdaScanService.TaskItem>>> nextTasks(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "X-Pda-Device-Id", required = false) Long deviceId,
            @RequestHeader(value = "X-Pda-Device-Credential", required = false) String credential,
            @RequestParam Long warehouseId,
            @RequestParam(defaultValue = "50") int limit) {
        PdaDevice device = deviceService.authenticate(tenantId, deviceId, credential);
        requireWarehouse(device, warehouseId);
        return ApiResponse.ok(Map.of("tasks", scanService.nextTasks(tenantId, warehouseId, limit)));
    }

    private void requireWarehouse(PdaDevice device, Long warehouseId) {
        if (!device.getWarehouseId().equals(warehouseId)) {
            throw new com.fleexspace.common.error.BizException(
                    com.fleexspace.common.error.ErrorCode.FORBIDDEN, "设备绑定仓库与请求仓库不一致");
        }
    }
}
