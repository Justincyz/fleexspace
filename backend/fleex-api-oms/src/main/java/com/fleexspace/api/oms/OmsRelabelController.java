package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inbound.domain.RelabelWorkRecord;
import com.fleexspace.inbound.service.RelabelWorkService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * OMS：换标服务只读可见面（契约 OMS v1.0.21 新增，菜单节点 oms.fba-returns.relabel
 * 「换标服务」）——客户查看自己退件的换标作业进度（状态/计划件数/实际件数）。
 * 客户范围由账号归属决定（account 定客户，不接受自报 customerId 扩权，与 OMS
 * 异常件/退件读面同口径）；他人记录详情回 404 不泄露存在性。
 * 本控制器只有 GET：建单与作业推进走 WMS 换标服务面，OMS 面无任何写端点。
 */
@RestController
@RequestMapping("/api/oms/relabel-work-records")
public class OmsRelabelController {

    private final RelabelWorkService relabelWorkService;

    public OmsRelabelController(RelabelWorkService relabelWorkService) {
        this.relabelWorkService = relabelWorkService;
    }

    @GetMapping
    public ApiResponse<List<RelabelWorkRecord>> list(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @RequestParam String account) {
        return ApiResponse.ok(relabelWorkService.listForCustomer(tenantId, account));
    }

    @GetMapping("/{id}")
    public ApiResponse<RelabelWorkRecord> detail(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                 @PathVariable Long id,
                                                 @RequestParam String account) {
        return ApiResponse.ok(relabelWorkService.getForCustomer(tenantId, account, id));
    }
}
