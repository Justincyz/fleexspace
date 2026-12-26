package com.fleexspace.api.omp;

import com.fleexspace.api.omp.service.OmpActorResolver;
import com.fleexspace.billing.freight.service.FreightService;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.domain.LogisticsCarrier;
import com.fleexspace.masterdata.domain.LogisticsChannel;
import com.fleexspace.masterdata.service.LogisticsDirectoryService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * OMP 物流商账号 / 物流渠道目录（深挖三十四轮，frontend §125 余面补面）：
 * 此前 real 恒演示数据锁藏。渠道绑物流费时以物流费服务校验存在性，
 * 未知 freightId 明示拒绝不落悬空引用。
 */
@RestController
@RequestMapping("/api/omp/logistics")
public class LogisticsDirectoryController {

    private final LogisticsDirectoryService directoryService;
    private final FreightService freightService;
    private final OmpActorResolver actorResolver;

    public LogisticsDirectoryController(LogisticsDirectoryService directoryService,
                                        FreightService freightService,
                                        OmpActorResolver actorResolver) {
        this.directoryService = directoryService;
        this.freightService = freightService;
        this.actorResolver = actorResolver;
    }

    public record CreateCarrierRequest(@NotBlank(message = "物流商编码不能为空") String code,
                                       @NotBlank(message = "物流商名称不能为空") String name,
                                       LogisticsCarrier.Kind kind, Boolean enabled) {
    }

    public record UpdateCarrierRequest(String name, LogisticsCarrier.Kind kind, Boolean enabled) {
    }

    public record CreateChannelRequest(@NotBlank(message = "渠道编码不能为空") String code,
                                       @NotBlank(message = "渠道名称不能为空") String name,
                                       String carrierCode, LogisticsChannel.Kind kind,
                                       List<String> warehouseCodes, Long freightId,
                                       Boolean enabled) {
    }

    public record UpdateChannelRequest(String name, String carrierCode,
                                       LogisticsChannel.Kind kind,
                                       List<String> warehouseCodes, Long freightId,
                                       Boolean clearFreight, Boolean enabled) {
    }

    @GetMapping("/carriers")
    public ApiResponse<List<LogisticsCarrier>> listCarriers(
            @RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(directoryService.listCarriers(tenantId));
    }

    @PostMapping("/carriers")
    public ApiResponse<LogisticsCarrier> createCarrier(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody CreateCarrierRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(directoryService.createCarrier(tenantId, req.code(), req.name(),
                req.kind(), req.enabled(), operator));
    }

    @PostMapping("/carriers/{id}")
    public ApiResponse<LogisticsCarrier> updateCarrier(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id, @Valid @RequestBody UpdateCarrierRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(directoryService.updateCarrier(tenantId, id, req.name(),
                req.kind(), req.enabled(), operator));
    }

    @GetMapping("/channels")
    public ApiResponse<List<LogisticsChannel>> listChannels(
            @RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(directoryService.listChannels(tenantId));
    }

    @PostMapping("/channels")
    public ApiResponse<LogisticsChannel> createChannel(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody CreateChannelRequest req) {
        if (req.freightId() != null) {
            freightService.get(tenantId, req.freightId());
        }
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(directoryService.createChannel(tenantId, req.code(), req.name(),
                req.carrierCode(), req.kind(), req.warehouseCodes(), req.freightId(),
                req.enabled(), operator));
    }

    @PostMapping("/channels/{id}")
    public ApiResponse<LogisticsChannel> updateChannel(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable Long id, @Valid @RequestBody UpdateChannelRequest req) {
        if (req.freightId() != null) {
            freightService.get(tenantId, req.freightId());
        }
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(directoryService.updateChannel(tenantId, id, req.name(),
                req.carrierCode(), req.kind(), req.warehouseCodes(), req.freightId(),
                req.clearFreight(), req.enabled(), operator));
    }
}
