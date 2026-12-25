package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.outbound.domain.OutboundException;
import com.fleexspace.outbound.domain.InterceptionRequest;
import com.fleexspace.outbound.domain.OutboundOrder;
import com.fleexspace.outbound.service.InterceptionService;
import com.fleexspace.outbound.service.OutboundService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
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
 * OMS：出库单（WP-05/WP-06/WP-09 服务层，WP-10 契约轮次落 REST）。
 * 权限守卫在服务层：建单校验账号↔客户归属（批次 S 教训：不靠菜单隐藏，服务端拦截）。
 * 提交口径 D0007：可下单金额须覆盖本单试算，不足抛 ORDERABLE_INSUFFICIENT 明示文案；
 * 超量截断返回 TRUNCATION_CONFIRMATION_REQUIRED 结果，须经 confirm-truncation 确认。
 * addressType（WP-08 字段）随建单入参落库，供地址类附加费判定。
 * 建单行口径（多行建单包，契约 OMS v1.0.23）：lines 为行数组、1–100 行；
 * 同单同 SKU 重复行由服务层拦截（VALIDATION_FAILED 明示合并提示），不静默合并。
 */
@RestController
@RequestMapping("/api/oms/outbound-orders")
public class OmsOutboundController {

    private final OutboundService outboundService;
    private final InterceptionService interceptionService;

    public OmsOutboundController(OutboundService outboundService,
                                 InterceptionService interceptionService) {
        this.outboundService = outboundService;
        this.interceptionService = interceptionService;
    }

    public record LineRequest(@NotNull(message = "产品不能为空") Long productId, int qty) {
    }

    public record CreateOutboundRequest(@NotNull(message = "客户不能为空") Long customerId, @NotNull(message = "仓库不能为空") Long warehouseId,
                                        @NotBlank(message = "渠道编码不能为空") String channelCode, OutboundOrder.ChannelType channelType,
                                        String recipientName, String recipientCountry, String recipientState,
                                        String recipientCity, String recipientAddress, String recipientZip,
                                        String currency, String labelFileRef,
                                        OutboundOrder.AddressType addressType,
                                        @NotNull(message = "明细行不能为空")
                                        @Size(max = OutboundService.MAX_LINES_PER_ORDER,
                                                message = "出库单明细行数不能超过 100 行")
                                        @Valid List<LineRequest> lines) {
    }

    /**
     * 出库单列表（客户维度，契约 OMS v1.0.2 新增）：范围由账号归属客户决定，
     * status 可按 OMS 状态筛选；客户只能见自己的单。
     * v1.0.19 起行为 OmsOrderListView{order, waveCode}（waveCode = 波次单号
     * WaveOrder.docNo，未入波次为 null），不再回裸 OutboundOrder 实体。
     */
    @GetMapping
    public ApiResponse<List<OutboundService.OmsOrderListView>> list(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                    @RequestParam String account,
                                                                    @RequestParam(required = false) OutboundOrder.OmsStatus status) {
        return ApiResponse.ok(outboundService.listOmsOrders(tenantId, account, status));
    }

    @PostMapping
    public ApiResponse<OutboundOrder> create(@RequestHeader("X-Tenant-Id") Long tenantId,
                                             @RequestParam String account,
                                             @Valid @RequestBody CreateOutboundRequest req) {
        OutboundService.CreateOutboundCommand cmd = new OutboundService.CreateOutboundCommand(
                req.customerId(), req.warehouseId(), req.channelCode(), req.channelType(), req.recipientName(),
                req.recipientCountry(), req.recipientState(), req.recipientCity(), req.recipientAddress(),
                req.recipientZip(), req.currency(), req.labelFileRef(),
                req.lines() == null ? List.of() : req.lines().stream()
                        .map(l -> new OutboundService.LineSpec(l.productId(), l.qty())).toList(),
                req.addressType());
        return ApiResponse.ok(outboundService.createOrder(tenantId, cmd, account, account));
    }

    @PostMapping("/{id}/submit")
    public ApiResponse<OutboundService.SubmitResult> submit(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                            @PathVariable Long id, @RequestParam String account) {
        return ApiResponse.ok(outboundService.submitForCustomer(tenantId, account, id));
    }

    @PostMapping("/{id}/confirm-truncation")
    public ApiResponse<OutboundOrder> confirmTruncation(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                        @PathVariable Long id, @RequestParam String account) {
        return ApiResponse.ok(outboundService.confirmTruncationForCustomer(tenantId, account, id));
    }

    @PostMapping("/{id}/cancel")
    public ApiResponse<OutboundOrder> cancelDraft(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @PathVariable Long id, @RequestParam String account) {
        return ApiResponse.ok(outboundService.cancelDraftForCustomer(tenantId, account, id));
    }

    /**
     * OMS 发起截单（深挖二十轮，契约 OMS v1.0.39）：本客户仓库处理中订单落
     * WMS 截单队列；他客户 id 404；重复发起/已出库/异常中由服务层明示拒绝。
     */
    @PostMapping("/{id}/request-interception")
    public ApiResponse<InterceptionRequest> requestInterception(
            @RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
            @RequestParam String account,
            @RequestParam(required = false) String reason) {
        return ApiResponse.ok(interceptionService.requestInterceptionForCustomer(
                tenantId, account, id, reason));
    }

    @PostMapping("/{id}/change-zip")
    public ApiResponse<OutboundOrder> changeZip(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id,
                                                @RequestParam String account, @RequestParam String newZip) {
        return ApiResponse.ok(outboundService.changeRecipientZipForCustomer(tenantId, account, id, newZip));
    }

    @PostMapping("/{id}/change-channel")
    public ApiResponse<OutboundOrder> changeChannel(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                    @PathVariable Long id, @RequestParam String account,
                                                    @RequestParam String channelCode,
                                                    @RequestParam OutboundOrder.ChannelType channelType,
                                                    @RequestParam(required = false) String labelFileRef) {
        return ApiResponse.ok(outboundService.changeChannelForCustomer(tenantId, account, id,
                channelCode, channelType, labelFileRef));
    }

    /**
     * 出库单行级详情（契约 OMS v1.0.3 变更）：订单 + 明细行 + 包裹行 + 异常行（原有视图内容不变），
     * 新增 account 必填参数做范围守卫——客户范围由账号归属决定（与列表同口径）：
     * 账号不存在 404 ACCOUNT_NOT_FOUND；单据不存在 404 NOT_FOUND；单据属他人客户 403 FORBIDDEN。
     */
    @GetMapping("/{id}")
    public ApiResponse<OutboundService.OmsOrderView> get(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                         @PathVariable Long id, @RequestParam String account) {
        return ApiResponse.ok(outboundService.getOmsViewForAccount(tenantId, account, id));
    }

    @GetMapping("/exceptions")
    public ApiResponse<List<OutboundException>> exceptions(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                           @RequestParam Long customerId) {
        return ApiResponse.ok(outboundService.omsExceptionQueue(tenantId, customerId));
    }

    @GetMapping("/selectable-products")
    public ApiResponse<List<OutboundService.SelectableProduct>> selectableProducts(
            @RequestHeader("X-Tenant-Id") Long tenantId, @RequestParam Long customerId,
            @RequestParam Long warehouseId) {
        return ApiResponse.ok(outboundService.listSelectableProducts(tenantId, customerId, warehouseId));
    }
}
