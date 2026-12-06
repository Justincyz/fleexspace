package com.fleexspace.api.omp;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.platform.domain.WarningEvent;
import com.fleexspace.platform.service.WarningEventService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * OMP：预警消息（平台侧 WarningEvent 记录底座，契约 v1.0.2 新增端点）。
 * 预警触发即落记录（余额预警 WP-07、扣负/方案到期 WP-09 等触发源调用 record），
 * 本控制器只做列表筛选与标记已处理——复刻双端都产出，修正领星「OMP 预警消息列表恒空」的套餐缺口。
 */
@RestController
@RequestMapping("/api/omp/warnings")
public class WarningController {

    private final WarningEventService warningEventService;

    public WarningController(WarningEventService warningEventService) {
        this.warningEventService = warningEventService;
    }

    @GetMapping
    public ApiResponse<List<WarningEvent>> list(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @RequestParam(required = false) Long customerId,
                                                @RequestParam(required = false) String warningType,
                                                @RequestParam(required = false) Boolean handled) {
        return ApiResponse.ok(warningEventService.list(tenantId, customerId, warningType, handled));
    }

    @PostMapping("/{id}/handle")
    public ApiResponse<WarningEvent> handle(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(warningEventService.markHandled(tenantId, id));
    }
}
