package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.domain.LogisticsChannel;
import com.fleexspace.masterdata.service.LogisticsDirectoryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * OMS 物流渠道目录（深挖三十四轮）：只下发启用渠道，可按仓库编码收窄——
 * 异常单改渠道重提自此有真实目录，不再下发演示渠道码（frontend §125）。
 */
@RestController
@RequestMapping("/api/oms/logistics")
public class OmsLogisticsController {

    private final LogisticsDirectoryService directoryService;

    public OmsLogisticsController(LogisticsDirectoryService directoryService) {
        this.directoryService = directoryService;
    }

    @GetMapping("/channels")
    public ApiResponse<List<LogisticsChannel>> channels(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam(required = false) String warehouseCode) {
        return ApiResponse.ok(directoryService.catalogForOms(tenantId, warehouseCode));
    }
}
