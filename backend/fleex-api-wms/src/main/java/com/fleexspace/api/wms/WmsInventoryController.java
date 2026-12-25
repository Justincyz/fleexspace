package com.fleexspace.api.wms;

import com.fleexspace.api.wms.service.WmsActorResolver;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.inbound.domain.BoxInventory;
import com.fleexspace.inbound.domain.DefectiveDisposal;
import com.fleexspace.inbound.service.BoxInventoryService;
import com.fleexspace.inbound.service.DefectiveDisposalService;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.InventoryTransaction;
import com.fleexspace.inventory.domain.StocktakeOrder;
import com.fleexspace.inventory.domain.TransferOrder;
import com.fleexspace.inventory.service.InventoryQueryService;
import com.fleexspace.inventory.service.InventoryService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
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
 * WMS：库存作业面（WP-03 库存内核，WP-10 契约轮次落 REST）——库存查询、移库、盘点。
 * 盘点与锁定关系修正口径（批次 D）在服务层：盘点不被锁定一票否决、盘点中不放行出库冲突由内核校验。
 * WP-04 缺口补齐（契约 WMS v1.0.10）：箱库存查询与拆箱转产品（BoxInventoryService 此前无控制器）。
 * 目录/列表补齐（契约 WMS v1.0.12）：库位库存列表与库存流水列表——库存页库位/流水两 tab
 * 此前 real 模式无端点可拉、只能提示缺口。
 * 库存调整端点（契约 WMS v1.0.13）：调整提交/调整记录列表（InventoryService.adjust 此前无控制器，
 * TC-WP03-008 REST 不可达）+ 盘点单详情（盘点行留痕此前无 REST 查询面）。
 * 次品弃置端点（契约 WMS v1.0.15，D0010）：弃置申请/审批/驳回/详情/列表——已入次品区库存
 * 经核查判定不可入库后的出仓路径（disposeDefective 此前无生产调用方，TC-WP03-011 末腿不可达）。
 * 盘点单列表端点（契约 WMS v1.0.18）：盘点此前只有发起/详情/提交/取消四端点，
 * 前端盘点链接线包登记 real 模式无列表面，本轮补 GET /stocktakes 仓库维度分页列表。
 */
@RestController
@RequestMapping("/api/wms/inventory")
public class WmsInventoryController {

    private final InventoryQueryService queryService;
    private final InventoryService inventoryService;
    private final BoxInventoryService boxInventoryService;
    private final DefectiveDisposalService defectiveDisposalService;
    private final WmsActorResolver actorResolver;

    public WmsInventoryController(InventoryQueryService queryService, InventoryService inventoryService,
                                  BoxInventoryService boxInventoryService,
                                  DefectiveDisposalService defectiveDisposalService, WmsActorResolver actorResolver) {
        this.queryService = queryService;
        this.inventoryService = inventoryService;
        this.boxInventoryService = boxInventoryService;
        this.defectiveDisposalService = defectiveDisposalService;
        this.actorResolver = actorResolver;
    }

    @GetMapping("/stock")
    public ApiResponse<InventoryQueryService.StockSummary> stockOf(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                                   @RequestParam Long customerId,
                                                                   @RequestParam Long warehouseId,
                                                                   @RequestParam Long productId) {
        return ApiResponse.ok(queryService.stockOf(tenantId, customerId, warehouseId, productId));
    }

    /**
     * 库位库存列表（库存页库位 tab）：账本行粒度（客户 × 产品 × 库位 × 批次 × 质量，
     * 质量与总/可用/锁定分列）；warehouseId 必填，customerId / productId / locationId
     * 可选筛选，page 0 起、size 1~200 服务端分页（非法回 400 明示）。
     */
    @GetMapping("/location-stock")
    public ApiResponse<InventoryQueryService.InventoryPage> locationStock(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) Long productId,
            @RequestParam(required = false) Long locationId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(queryService.locationStock(
                tenantId, warehouseId, customerId, productId, locationId, page, size));
    }

    /**
     * 库存流水列表（库存页流水 tab）：warehouseId 必填，productId / docNo / type 与
     * occurredAt 时间窗 from/to（ISO-8601 UTC）可选筛选，按 id 降序分页。
     */
    @GetMapping("/transactions")
    public ApiResponse<InventoryQueryService.TransactionPage> transactions(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId,
            @RequestParam(required = false) Long productId,
            @RequestParam(required = false) String docNo,
            @RequestParam(required = false) InventoryTransaction.TxType type,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(queryService.transactions(
                tenantId, warehouseId, productId, docNo, type, from, to, page, size));
    }

    // ---------------------------------------------------------- 库存调整（契约 WMS v1.0.13 新增）

    public record CreateAdjustmentRequest(@NotNull(message = "库存不能为空") Long inventoryId, int delta, String docNo) {
    }

    /**
     * 库存调整提交（TC-WP03-008）：即时生效、流水留痕（type=ADJUST）、不收费；
     * 守卫原文由服务层透出（调整量不可为 0 / 无流水的幽灵行拒绝调整 / 负调整不得击穿
     * 可用量，均 400 VALIDATION_FAILED；库存行不存在/跨租户 404）。
     * docNo 省略时服务端生成 ADJ-<行号>-<毫秒时间戳>，调整记录可按 docNo 回查。
     */
    @PostMapping("/adjustments")
    public ApiResponse<Inventory> createAdjustment(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                   @RequestHeader(value = "Authorization", required = false) String authorization,
                                                   @Valid @RequestBody CreateAdjustmentRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        String docNo = req.docNo() == null || req.docNo().isBlank()
                ? "ADJ-" + req.inventoryId() + "-" + System.currentTimeMillis()
                : req.docNo();
        return ApiResponse.ok(inventoryService.adjust(tenantId, req.inventoryId(), req.delta(), docNo,
                operator));
    }

    /**
     * 调整记录列表：流水 type=ADJUST 子集；warehouseId 必填，productId / docNo 可选筛选，
     * page 0 起、size 1~200 服务端分页（非法回 400 明示），口径与流水列表一致。
     */
    @GetMapping("/adjustments")
    public ApiResponse<InventoryQueryService.TransactionPage> adjustments(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId,
            @RequestParam(required = false) Long productId,
            @RequestParam(required = false) String docNo,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(queryService.adjustments(tenantId, warehouseId, productId, docNo, page, size));
    }

    public record CreateTransferRequest(@NotNull(message = "源库存不能为空") Long fromInventoryId, @NotNull(message = "目标库位不能为空") Long toLocationId, int qty,
                                        String docNo) {
    }

    @PostMapping("/transfers")
    public ApiResponse<TransferOrder> createTransfer(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @RequestHeader(value = "Authorization", required = false) String authorization,
                                                     @Valid @RequestBody CreateTransferRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(inventoryService.createTransfer(tenantId, req.fromInventoryId(), req.toLocationId(),
                req.qty(), req.docNo(), operator));
    }

    /** 深挖十六轮：移库单按仓列表（在途出清找回路径），status 可选；
     *  深挖十七轮加 olderThanHours 在途滞留筛选（超时出清队列）。 */
    @GetMapping("/transfers")
    public ApiResponse<java.util.List<TransferOrder>> listTransfers(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId,
            @RequestParam(required = false) TransferOrder.Status status,
            @RequestParam(required = false) Integer olderThanHours) {
        return ApiResponse.ok(inventoryService.listTransfers(tenantId, warehouseId, status, olderThanHours));
    }

    @PostMapping("/transfers/{id}/complete")
    public ApiResponse<TransferOrder> completeTransfer(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                       @RequestHeader(value = "Authorization", required = false) String authorization,
                                                       @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(inventoryService.completeTransfer(tenantId, id, operator));
    }

    /** 深挖十七轮：移库取消——在途量全量退回源行，终态 CANCELLED。 */
    @PostMapping("/transfers/{id}/cancel")
    public ApiResponse<TransferOrder> cancelTransfer(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @RequestHeader(value = "Authorization", required = false) String authorization,
                                                     @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(inventoryService.cancelTransfer(tenantId, id, operator));
    }

    public record StartStocktakeRequest(@NotNull(message = "客户不能为空") Long customerId, @NotNull(message = "仓库不能为空") Long warehouseId,
                                        @NotNull(message = "盘点范围类型不能为空") StocktakeOrder.ScopeType scopeType, Long productId,
                                        Long locationId) {
    }

    @PostMapping("/stocktakes")
    public ApiResponse<StocktakeOrder> startStocktake(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                      @RequestHeader(value = "Authorization", required = false) String authorization,
                                                      @Valid @RequestBody StartStocktakeRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(inventoryService.startStocktake(tenantId, req.customerId(), req.warehouseId(),
                req.scopeType(), req.productId(), req.locationId(), operator));
    }

    /**
     * 盘点单列表（盘点单列表端点补面包新增）：仓库必填维度（沿 WMS 仓库隔离口径，
     * 与库位库存/流水列表同形），status / scopeType / customerId 与创建时间窗 from/to
     * （ISO-8601 UTC）可选筛选，page 0 起、size 1~200 服务端分页（非法回 400 明示），
     * 按 id 降序回单头集；行明细仍走详情端点。此前盘点只有发起/详情/提交/取消四端点，
     * 前端 real 模式无列表面（frontend/README §33 登记缺口）。
     */
    @GetMapping("/stocktakes")
    public ApiResponse<InventoryQueryService.StocktakePage> listStocktakes(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId,
            @RequestParam(required = false) StocktakeOrder.Status status,
            @RequestParam(required = false) StocktakeOrder.ScopeType scopeType,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(queryService.stocktakes(
                tenantId, warehouseId, status, scopeType, customerId, from, to, page, size));
    }

    /** 盘点单详情（单头 + 全部盘点行留痕：bookQty / countedQty / diffQty）；不存在/跨租户回 404。 */
    @GetMapping("/stocktakes/{id}")
    public ApiResponse<InventoryQueryService.StocktakeDetail> stocktakeDetail(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @PathVariable Long id) {
        return ApiResponse.ok(queryService.stocktakeDetail(tenantId, id));
    }

    @PostMapping("/stocktakes/{id}/submit")
    public ApiResponse<StocktakeOrder> submitStocktake(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                       @RequestHeader(value = "Authorization", required = false) String authorization,
                                                       @PathVariable Long id,
                                                       @Valid @RequestBody Map<Long, Integer> countedByInventoryId) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(inventoryService.submitStocktake(tenantId, id, countedByInventoryId, operator));
    }

    @PostMapping("/stocktakes/{id}/cancel")
    public ApiResponse<StocktakeOrder> cancelStocktake(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                       @RequestHeader(value = "Authorization", required = false) String authorization,
                                                       @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(inventoryService.cancelStocktake(tenantId, id, operator));
    }

    // ---------------------------------------------------------- 箱库存（契约 WMS v1.0.10 新增）

    /** 箱库存查询（TC-WP04-016 查询腿）：客户 × 仓 × 产品维度，只回尚有箱数的行。 */
    @GetMapping("/boxes")
    public ApiResponse<List<BoxInventory>> listBoxes(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                     @RequestParam Long customerId,
                                                     @RequestParam Long warehouseId,
                                                     @RequestParam Long productId) {
        return ApiResponse.ok(boxInventoryService.listAvailable(tenantId, customerId, warehouseId, productId));
    }

    public record ConvertBoxRequest(int boxes) {
    }

    /** 拆箱转产品（TC-WP04-016 转换腿）：按整箱扣减箱库存，件数（箱数 × 每箱件数）入产品库存（同库位、同批次）。 */
    @PostMapping("/boxes/{id}/convert")
    public ApiResponse<BoxInventory> convertBox(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                @RequestHeader(value = "Authorization", required = false) String authorization,
                                                @PathVariable Long id,
                                                @Valid @RequestBody ConvertBoxRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(boxInventoryService.convertToProducts(tenantId, id, req.boxes(), operator));
    }

    // ---------------------------------------------------------- 次品弃置（契约 WMS v1.0.15 新增，D0010）

    public record RequestDisposalRequest(@NotNull(message = "库存不能为空") Long inventoryId, int qty,
                                         @NotBlank(message = "弃置去向不能为空") String destination, String remark, boolean confirmed) {
    }

    /**
     * 次品弃置申请（D0010 两场景之弃置路径，已入次品区库存侧）：人工核查判定不可入库后
     * 申请弃置——须二次确认（confirmed=false 回 DESTRUCTION_APPROVAL_REQUIRED）、去向必填、
     * 仅次品行可申请、数量不超可用；同行已有待审批申请回既有单。提交后进入待审批
     * （弃置队列的可见落点），审批执行才真正出仓。
     */
    @PostMapping("/defective-disposals")
    public ApiResponse<DefectiveDisposal> requestDisposal(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                          @RequestHeader(value = "Authorization", required = false) String authorization,
                                                          @Valid @RequestBody RequestDisposalRequest req) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(defectiveDisposalService.requestDisposal(tenantId, req.inventoryId(), req.qty(),
                req.destination(), req.remark(), req.confirmed(), operator));
    }

    /**
     * 弃置审批通过：同事务执行出仓（DEFECTIVE_DISPOSE 流水，单据号 = 弃置单号）并生成
     * 弃置费用单（费用单号回填弃置单 feeDocNo）；执行时复核可用量，不足回 INSUFFICIENT_STOCK 原文。
     */
    @PostMapping("/defective-disposals/{id}/approve")
    public ApiResponse<DefectiveDisposal> approveDisposal(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                          @RequestHeader(value = "Authorization", required = false) String authorization,
                                                          @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(defectiveDisposalService.approveDisposal(tenantId, id, operator));
    }

    /** 弃置审批驳回：弃置单落 REJECTED 终态，库存不动。 */
    @PostMapping("/defective-disposals/{id}/reject")
    public ApiResponse<DefectiveDisposal> rejectDisposal(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                         @RequestHeader(value = "Authorization", required = false) String authorization,
                                                         @PathVariable Long id) {
        String operator = actorResolver.resolve(tenantId, authorization).account();
        return ApiResponse.ok(defectiveDisposalService.rejectDisposal(tenantId, id, operator));
    }

    /** 弃置单详情；不存在/跨租户回 404。 */
    @GetMapping("/defective-disposals/{id}")
    public ApiResponse<DefectiveDisposal> disposalDetail(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                          @PathVariable Long id) {
        return ApiResponse.ok(defectiveDisposalService.get(tenantId, id));
    }

    /** 弃置单列表（仓库维度，id 降序；status 可选筛选——待审批列表即弃置队列）。 */
    @GetMapping("/defective-disposals")
    public ApiResponse<List<DefectiveDisposal>> listDisposals(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam Long warehouseId,
            @RequestParam(required = false) DefectiveDisposal.Status status) {
        return ApiResponse.ok(defectiveDisposalService.list(tenantId, warehouseId, status));
    }
}
