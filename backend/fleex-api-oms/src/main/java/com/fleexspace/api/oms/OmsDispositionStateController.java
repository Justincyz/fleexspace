package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inbound.domain.DispositionState;
import com.fleexspace.inbound.service.DispositionStateService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * OMS：处置状态配置只读面（契约 OMS v1.0.17 新增，D0010 处置状态集的客户侧回读腿）。
 * 背景：OMS 异常件只读页（契约 v1.0.16）关闭去向只回 dispositionCode，名称解析此前
 * 无 OMS 读取面（配置端点仅 WMS 端），前端对自定义态只能回落代码原文
 * （frontend/README §36 登记限制）。本面与 WMS 配置面同一服务出口
 * （DispositionStateService.list，含首访懒种子），回当前租户处置状态配置集的
 * 客户可见子集，供 OMS 各只读页按 code 解析名称。
 *
 * <p><b>最小披露裁定</b>：回读只出 code / name / scope / actionType（落点动作）/
 * enabled / sortOrder 六字段。运营侧字段不出客户面——billingAction（计费动作标识，
 * 属运营计费配置，客户无从据此对账且易被误读为收费承诺）、destinationRequired
 * （处置执行约束，由仓库处置时把守，客户只读页无处置动作）、builtIn（配置治理
 * 标记）、targetPart（仓库清点分流维度，异常件面恒 DEFECTIVE、退货面分流属仓库
 * 作业细节）。停用态照常回读（enabled=false）——历史单据去向名称解析不断链。
 * 本控制器只有集合路径一个 GET：配置的增改停仍走 WMS 面，OMS 面无任何写端点
 * （集合路径写方法回 405；/{id} 单条路径无映射、回 404）。
 * 处置状态为租户级配置目录（非客户自有数据），不按 account 分范围；鉴权由统一
 * 令牌过滤器把守（无令牌 401）。</p>
 */
@RestController
@RequestMapping("/api/oms/disposition-states")
public class OmsDispositionStateController {

    private final DispositionStateService dispositionStateService;

    public OmsDispositionStateController(DispositionStateService dispositionStateService) {
        this.dispositionStateService = dispositionStateService;
    }

    /** 客户可见子集：代码 / 名称 / 适用面 / 落点动作 / 启用态 / 排序（运营侧字段不出面，见类注）。 */
    public record DispositionStateView(String code, String name, DispositionState.Scope scope,
                                       DispositionState.ActionType actionType, boolean enabled,
                                       int sortOrder) {
    }

    /**
     * 处置状态列表（客户只读）：当前租户配置集全量（sortOrder 升序、同序 id 升序，
     * 与 WMS 面一致）；scope 可选筛选（RETURN_LINE / EXCEPTION_PARCEL，缺省两面全回）。
     */
    @GetMapping
    public ApiResponse<List<DispositionStateView>> list(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam(required = false) DispositionState.Scope scope) {
        return ApiResponse.ok(dispositionStateService.list(tenantId, scope).stream()
                .map(state -> new DispositionStateView(state.getCode(), state.getName(), state.getScope(),
                        state.getActionType(), state.isEnabled(), state.getSortOrder()))
                .toList());
    }
}
