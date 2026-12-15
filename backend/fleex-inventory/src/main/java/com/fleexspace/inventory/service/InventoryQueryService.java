package com.fleexspace.inventory.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.InventoryTransaction;
import com.fleexspace.inventory.domain.StocktakeLine;
import com.fleexspace.inventory.domain.StocktakeOrder;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.repo.InventoryTransactionRepository;
import com.fleexspace.inventory.repo.StocktakeLineRepository;
import com.fleexspace.inventory.repo.StocktakeOrderRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * 库存查询口径（规格 §6.1）：汇总按 客户 × 仓 × 产品 跨库位/批次求和；
 * 恒等式 总 = 可用 + 锁定（不含在途）由账本 CHECK 约束保证，汇总层只做加总不做修正。
 */
@Service
public class InventoryQueryService {

    private final InventoryRepository inventoryRepository;
    private final InventoryTransactionRepository txRepository;
    private final StocktakeOrderRepository stocktakeOrderRepository;
    private final StocktakeLineRepository stocktakeLineRepository;
    private final org.springframework.beans.factory.ObjectProvider<InTransitQtyPort> inTransitQtyPort;

    public InventoryQueryService(InventoryRepository inventoryRepository,
                                 InventoryTransactionRepository txRepository,
                                 StocktakeOrderRepository stocktakeOrderRepository,
                                 StocktakeLineRepository stocktakeLineRepository,
                                 org.springframework.beans.factory.ObjectProvider<InTransitQtyPort> inTransitQtyPort) {
        this.inventoryRepository = inventoryRepository;
        this.txRepository = txRepository;
        this.stocktakeOrderRepository = stocktakeOrderRepository;
        this.stocktakeLineRepository = stocktakeLineRepository;
        this.inTransitQtyPort = inTransitQtyPort;
    }

    /**
     * 库存汇总：total / available / locked 为账本全质量汇总；inTransit 以入库
     * 单据为源（D-53-01，规格 §6.1，经 {@link InTransitQtyPort} 与 OMS 首页
     * 同源），不再汇总无生产写入方的账本 qty_in_transit 列，未装配入库域时
     * 本部署内无入库单据、在途恒 0。另带分质量呈现（O-23-01 总控裁定）——
     * positive* / defective* 分别汇总正品行与次品行，其中 positiveAvailable
     * 与出库链的正品可用口径（availablePositiveQty）同源，消费方不得再以
     * 全质量 available 推断可出库量。分项之和恒等于全质量汇总。
     */
    public record StockSummary(int total, int available, int locked, int inTransit,
                               int positiveTotal, int positiveAvailable, int positiveLocked,
                               int defectiveTotal, int defectiveAvailable, int defectiveLocked) {
    }

    @Transactional(readOnly = true)
    public StockSummary stockOf(Long tenantId, Long customerId, Long warehouseId, Long productId) {
        List<Inventory> rows = inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(tenantId, customerId, warehouseId, productId);
        int total = 0, available = 0, locked = 0;
        InTransitQtyPort port = inTransitQtyPort.getIfAvailable();
        int inTransit = port == null ? 0
                : (int) port.inTransitQty(tenantId, customerId, warehouseId, productId);
        int posTotal = 0, posAvailable = 0, posLocked = 0;
        int defTotal = 0, defAvailable = 0, defLocked = 0;
        for (Inventory row : rows) {
            total += row.getQtyTotal();
            available += row.getQtyAvailable();
            locked += row.getQtyLocked();
            if (row.getQuality() == Inventory.Quality.DEFECTIVE) {
                defTotal += row.getQtyTotal();
                defAvailable += row.getQtyAvailable();
                defLocked += row.getQtyLocked();
            } else {
                posTotal += row.getQtyTotal();
                posAvailable += row.getQtyAvailable();
                posLocked += row.getQtyLocked();
            }
        }
        return new StockSummary(total, available, locked, inTransit,
                posTotal, posAvailable, posLocked, defTotal, defAvailable, defLocked);
    }

    /**
     * 退货库存列表（盘点 A19，OMP-12.3 全局库存 · 退货库存读面）：退货处置后
     * 落次品库存行（质量 DEFECTIVE，规格 §6.1 次品独立行、不可出库），本面按
     * 客户 × 仓 × 产品回尚有存量（qty_total > 0）的次品账本行（库位/批次粒度），
     * 与产品库存汇总 defective* 三列同源（行集求和 = 汇总次品三列）。FNSKU 维度
     * 本期账本未建模，不在此面冒充。
     */
    @Transactional(readOnly = true)
    public List<Inventory> returnStock(Long tenantId, Long customerId, Long warehouseId, Long productId) {
        return inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(tenantId, customerId, warehouseId, productId)
                .stream()
                .filter(r -> r.getQuality() == Inventory.Quality.DEFECTIVE && r.getQtyTotal() > 0)
                .toList();
    }

    /** 流水重演：某库存行的流水 delta_total 之和（与账本 qty_total 对账用，F4 同源校验） */
    @Transactional(readOnly = true)
    public long replayTotal(Long tenantId, Long inventoryId) {
        return txRepository.sumDeltaTotal(tenantId, inventoryId);
    }

    /** 分页响应（与客户分页 CustomerPage 同形）：items 为本页行，total 为同口径总数。 */
    public record InventoryPage(List<Inventory> items, long total, int page, int size) {
    }

    /** 流水分页响应：同 InventoryPage 之形，行型为库存流水。 */
    public record TransactionPage(List<InventoryTransaction> items, long total, int page, int size) {
    }

    private static void checkPage(int page, int size) {
        if (page < 0 || size < 1 || size > 200) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "分页参数非法：page 须 ≥ 0、size 须在 1~200 之间（收到 page=" + page + ", size=" + size + "）");
        }
    }

    /**
     * 库位库存列表（WMS 库存页库位 tab，目录/列表端点补齐包新增）：账本行粒度 =
     * 客户 × 产品 × 库位 × 批次 × 质量，质量与总/可用/锁定量都在行上分列；
     * 仓库为必填维度，customerId / productId / locationId 可选筛选，服务端分页。
     * 此前 WMS 只有 客户 × 仓 × 产品 的汇总端点，库位级行无从取数（前端 real 模式只能提示缺口）。
     */
    @Transactional(readOnly = true)
    public InventoryPage locationStock(Long tenantId, Long warehouseId, Long customerId, Long productId,
                                       Long locationId, int page, int size) {
        checkPage(page, size);
        Page<Inventory> result = inventoryRepository.pageLocationStock(
                tenantId, warehouseId, customerId, productId, locationId, PageRequest.of(page, size));
        return new InventoryPage(result.getContent(), result.getTotalElements(), page, size);
    }

    /**
     * 库存流水列表（WMS 库存页流水 tab，目录/列表端点补齐包新增）：仓库为必填维度，
     * productId / docNo / type 与 occurredAt 时间窗 [from, to]（UTC）可选筛选，
     * 按 id 降序（最新在前）服务端分页。只读呈现，不改变流水口径。
     */
    @Transactional(readOnly = true)
    public TransactionPage transactions(Long tenantId, Long warehouseId, Long productId, String docNo,
                                        InventoryTransaction.TxType type, Instant from, Instant to,
                                        int page, int size) {
        checkPage(page, size);
        // 时间窗未给的一端以哨兵收口：occurred_at 非空列，[EPOCH, 9999-12-31] 与不过滤等价
        Instant fromBound = from == null ? Instant.EPOCH : from;
        Instant toBound = to == null ? Instant.parse("9999-12-31T23:59:59Z") : to;
        Page<InventoryTransaction> result = txRepository.pageTransactions(
                tenantId, warehouseId, productId, docNo, type, fromBound, toBound, PageRequest.of(page, size));
        return new TransactionPage(result.getContent(), result.getTotalElements(), page, size);
    }

    /**
     * 调整记录列表（库存调整 REST 端点小包新增）：流水中 type=ADJUST 的子集，
     * 口径与流水列表完全一致（仓库必填维度、productId / docNo 可选筛选、id 降序分页），
     * 供 TC-WP03-008 的调整留痕按单据号回查。
     */
    @Transactional(readOnly = true)
    public TransactionPage adjustments(Long tenantId, Long warehouseId, Long productId, String docNo,
                                       int page, int size) {
        return transactions(tenantId, warehouseId, productId, docNo,
                InventoryTransaction.TxType.ADJUST, null, null, page, size);
    }

    /** 盘点单分页响应：同 InventoryPage 之形，行型为盘点单单头。 */
    public record StocktakePage(List<StocktakeOrder> items, long total, int page, int size) {
    }

    /**
     * 盘点单列表（盘点单列表端点补面包新增）：仓库为必填维度（沿 WMS 仓库隔离口径，
     * 与库位库存/流水列表同形），status / scopeType / customerId 与 createdAt 时间窗
     * [from, to]（UTC）可选筛选，按 id 降序服务端分页。只回单头集——行明细
     * （账面/实盘/差异）仍走盘点单详情，不塞进列表。此前盘点只有发起/详情/提交/取消
     * 四端点，前端 real 模式无列表面（frontend/README §33 登记缺口）。
     */
    @Transactional(readOnly = true)
    public StocktakePage stocktakes(Long tenantId, Long warehouseId, StocktakeOrder.Status status,
                                    StocktakeOrder.ScopeType scopeType, Long customerId,
                                    Instant from, Instant to, int page, int size) {
        checkPage(page, size);
        // 时间窗未给的一端以哨兵收口：created_at 非空列，[EPOCH, 9999-12-31] 与不过滤等价（同流水列表口径）
        Instant fromBound = from == null ? Instant.EPOCH : from;
        Instant toBound = to == null ? Instant.parse("9999-12-31T23:59:59Z") : to;
        Page<StocktakeOrder> result = stocktakeOrderRepository.pageStocktakes(
                tenantId, warehouseId, status, scopeType, customerId, fromBound, toBound,
                PageRequest.of(page, size));
        return new StocktakePage(result.getContent(), result.getTotalElements(), page, size);
    }

    /** 盘点单详情视图：单头 + 全部盘点行（账面/实盘/差异留痕）。 */
    public record StocktakeDetail(StocktakeOrder order, List<StocktakeLine> lines) {
    }

    /**
     * 盘点单详情（库存调整 REST 端点小包新增）：盘点行留痕此前无 REST 查询面，
     * QA 只能以 DbTool 只读代偿；本查询只读呈现，不改变盘点口径。
     * 单据不存在/跨租户回 NOT_FOUND（文案与服务层一致）。
     */
    @Transactional(readOnly = true)
    public StocktakeDetail stocktakeDetail(Long tenantId, Long stocktakeId) {
        StocktakeOrder order = stocktakeOrderRepository.findByTenantIdAndId(tenantId, stocktakeId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "盘点单不存在: " + stocktakeId));
        return new StocktakeDetail(order,
                stocktakeLineRepository.findByTenantIdAndStocktakeId(tenantId, stocktakeId));
    }
}
