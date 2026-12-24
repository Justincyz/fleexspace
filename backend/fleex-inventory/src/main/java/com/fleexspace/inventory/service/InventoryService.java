package com.fleexspace.inventory.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.InventoryLock;
import com.fleexspace.inventory.domain.InventoryTransaction;
import com.fleexspace.inventory.domain.StocktakeLine;
import com.fleexspace.inventory.domain.StocktakeOrder;
import com.fleexspace.inventory.domain.TransferOrder;
import com.fleexspace.inventory.repo.InventoryLockRepository;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.repo.InventoryTransactionRepository;
import com.fleexspace.inventory.repo.StocktakeLineRepository;
import com.fleexspace.inventory.repo.StocktakeOrderRepository;
import com.fleexspace.inventory.repo.TransferOrderRepository;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * WP-03 库存内核（规格 §5.2 / §5.8 / §6）：账本一切变更的唯一入口。
 * 不变量（任何方法退出时都成立）：
 *  1. 每行 qty_total = qty_available + qty_locked（另有 DB CHECK 兜底）；
 *  2. 每行 qty_locked = 该行 ACTIVE 锁定明细之和；
 *  3. 一切数量变化（含锁定/释放）必落一条带 before/after 快照的流水；
 *  4. 锁定整单原子：量不足整单回滚，绝不部分锁定（领星超量静默截断为缺陷，不复刻）。
 * 并发口径：账本行变更一律经悲观行锁（PG SELECT ... FOR UPDATE）串行化，不依赖 Redis。
 * 校验与锁定顺序（F1）：对外口径是 lockWithPreCheck —— 先校验、后锁定；
 * lockForOrder 仅供已完成校验的调用方使用，异常落单走 releaseForAbnormal 自动释放并留痕。
 */
@Service
public class InventoryService {

    private final InventoryRepository inventoryRepository;
    private final InventoryTransactionRepository txRepository;
    private final InventoryLockRepository lockRepository;
    private final TransferOrderRepository transferRepository;
    private final StocktakeOrderRepository stocktakeRepository;
    private final StocktakeLineRepository stocktakeLineRepository;
    private final WarehouseRepository warehouseRepository;
    private final ZoneRepository zoneRepository;
    private final LocationRepository locationRepository;
    private final ProductRepository productRepository;
    private final org.springframework.context.ApplicationEventPublisher eventPublisher;

    public InventoryService(InventoryRepository inventoryRepository,
                            InventoryTransactionRepository txRepository,
                            InventoryLockRepository lockRepository,
                            TransferOrderRepository transferRepository,
                            StocktakeOrderRepository stocktakeRepository,
                            StocktakeLineRepository stocktakeLineRepository,
                            WarehouseRepository warehouseRepository,
                            ZoneRepository zoneRepository,
                            LocationRepository locationRepository,
                            ProductRepository productRepository,
                            org.springframework.context.ApplicationEventPublisher eventPublisher) {
        this.inventoryRepository = inventoryRepository;
        this.txRepository = txRepository;
        this.lockRepository = lockRepository;
        this.transferRepository = transferRepository;
        this.stocktakeRepository = stocktakeRepository;
        this.stocktakeLineRepository = stocktakeLineRepository;
        this.warehouseRepository = warehouseRepository;
        this.zoneRepository = zoneRepository;
        this.locationRepository = locationRepository;
        this.productRepository = productRepository;
        this.eventPublisher = eventPublisher;
    }

    public record PutawayCommand(Long customerId, Long warehouseId, Long productId, Long locationId,
                                 LocalDate batchDate, LocalDate expiryDate, Inventory.Quality quality,
                                 int qty, String docType, String docNo) {
    }

    public record LockCommand(String docNo, String docType, Long customerId, Long warehouseId,
                              Long productId, int qty) {
    }

    // ---------------------------------------------------------------- 上架

    /**
     * 质量↔库区守卫（D-23-01，总控裁定内核一处收口）：POSITIVE 质量只能入 POSITIVE 库区、
     * DEFECTIVE 只能入 DEFECTIVE 库区（规格 §4.1 库区类型 / TC-WP02-009）。
     * 系统虚拟库位/库区是异常与暂存的既定落点（规格 §1.2 第一原则「异常必有落点」），
     * 物理上承载未定质量的异常件，豁免匹配、质量不限。
     * 一切入账路径（putaway 本体、箱库存 putawayBox 以正品口径）共用本守卫，不在各服务层散补；
     * 移库 completeTransfer 的目标质量由目标库区反推、天然匹配；盘点/调整只动既有行不换落点，
     * 均不在本守卫范围。
     */
    /**
     * 库位归属守卫（盘点 A5，backend §33 相邻观察收口）：库位须属单据仓库，
     * locationId ↔ warehouseId 一致性在内核一处收口——putaway 入账、移库目标库位、
     * 按库位盘点范围、按箱上架（BoxInventoryService 同调本守卫）共用；
     * 异常件路径服务层 requireLocationInWarehouse 先行校验、文案与本守卫同式。
     * 系统虚拟库位是异常落点（规格 §1.2 第一原则「异常必有落点」）：归属不豁免——
     * 本仓虚拟库位照常放行（质量豁免见 assertQualityMatchesZone），他仓虚拟库位同样拦截，
     * 异常落点不跨仓。库位/库区不存在回 NOT_FOUND（与质量守卫同式）。
     */
    public void assertLocationInWarehouse(Long tenantId, Long warehouseId, Long locationId) {
        Location location = locationRepository.findByTenantIdAndId(tenantId, locationId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "库位不存在: " + locationId));
        Zone zone = zoneRepository.findByTenantIdAndId(tenantId, location.getZoneId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "库区不存在: " + location.getZoneId()));
        if (!zone.getWarehouseId().equals(warehouseId)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "库位不属于该仓库");
        }
    }

    public void assertQualityMatchesZone(Long tenantId, Long locationId, Inventory.Quality quality) {
        Location location = locationRepository.findByTenantIdAndId(tenantId, locationId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "库位不存在: " + locationId));
        Zone zone = zoneRepository.findByTenantIdAndId(tenantId, location.getZoneId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "库区不存在: " + location.getZoneId()));
        if (location.isSystemVirtual() || zone.isSystemVirtual()) {
            return;
        }
        if (quality == Inventory.Quality.DEFECTIVE && zone.getType() != Zone.ZoneType.DEFECTIVE) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "次品库存只能入次品区库位（目标库位 " + location.getCode() + " 位于正品区）");
        }
        if (quality == Inventory.Quality.POSITIVE && zone.getType() != Zone.ZoneType.POSITIVE) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "正品库存只能入正品区库位（目标库位 " + location.getCode() + " 位于次品区）");
        }
    }

    /**
     * 上架入库（WP-04 入库链的落点）：同 客户×仓×产品×库位×批次×质量 归并一行；
     * 批次号 = 上架日期（batchDate 由上架完成日传入）。次品落 DEFECTIVE_IN 流水（F4 一等类型）。
     * 入账前先过库位归属守卫（盘点 A5）与质量↔库区守卫（D-23-01），被拦时账本与流水分毫不动。
     */
    @Transactional
    public Inventory putaway(Long tenantId, PutawayCommand cmd, String operator) {
        if (cmd.qty() <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "上架数量必须为正: " + cmd.qty());
        }
        assertLocationInWarehouse(tenantId, cmd.warehouseId(), cmd.locationId());
        assertQualityMatchesZone(tenantId, cmd.locationId(), cmd.quality());
        // 深挖十轮：库位行锁作 grain find-or-create 互斥（并发同 grain 双建撞唯一键/丢更新），
        // 既有行再经行锁取行后查盘点冻结——与盘点开始/提交同临界区串行化。
        locationRepository.findByTenantIdAndIdLocked(tenantId, cmd.locationId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "库位不存在: " + cmd.locationId()));
        // 深挖十七轮：产品行锁与按产品盘点开始同互斥（锁序 库位→产品），
        // 范围存在性检查与盘点快照纳入同临界区，新粒度行不再并发逃逸冻结。
        lockProductRow(tenantId, cmd.productId());
        assertNotInStocktakeScope(tenantId, cmd.customerId(), cmd.warehouseId(),
                cmd.productId(), cmd.locationId(), "上架入账");
        Inventory row = inventoryRepository
                .findByGrainLocked(
                        tenantId, cmd.customerId(), cmd.warehouseId(), cmd.productId(),
                        cmd.locationId(), cmd.batchDate(), cmd.quality())
                .orElseGet(() -> {
                    Inventory fresh = new Inventory();
                    fresh.setTenantId(tenantId);
                    fresh.setCustomerId(cmd.customerId());
                    fresh.setWarehouseId(cmd.warehouseId());
                    fresh.setProductId(cmd.productId());
                    fresh.setLocationId(cmd.locationId());
                    fresh.setBatchNo(cmd.batchDate());
                    fresh.setExpiryDate(cmd.expiryDate());
                    fresh.setQuality(cmd.quality());
                    fresh.setCreatedBy(operator);
                    return fresh;
                });
        assertNotStocktakeFrozen(row, "上架入账");
        int[] before = snapshot(row);
        row.setQtyTotal(row.getQtyTotal() + cmd.qty());
        row.setQtyAvailable(row.getQtyAvailable() + cmd.qty());
        row.setUpdatedBy(operator);
        Inventory saved = inventoryRepository.save(row);
        writeTx(tenantId, saved, cmd.quality() == Inventory.Quality.DEFECTIVE
                        ? InventoryTransaction.TxType.DEFECTIVE_IN : InventoryTransaction.TxType.PUTAWAY_IN,
                cmd.docType(), cmd.docNo(), cmd.qty(), cmd.qty(), 0, before, operator, null);
        return saved;
    }

    // ---------------------------------------------------------------- 锁定

    /**
     * 先校验后锁定（F1 对外口径）：validator 抛异常则直接上抛，库存分毫未动。
     * 出库链（WP-05）在 OMS 提交同步 WMS 时调用本方法（§5.2 锁定时点）。
     */
    @Transactional
    public List<InventoryLock> lockWithPreCheck(Long tenantId, LockCommand cmd,
                                                PreLockValidator validator, String operator) {
        validator.validate();
        return lockForOrder(tenantId, cmd, operator);
    }

    /**
     * 出库锁定（调用方须已完成校验，或经 lockWithPreCheck）：
     * FIFO 分配（失效日期 > 批次号 > 可用数量 > 库位名称，跳过无可用量与盘点冻结行，仅正品）；
     * 量不足整单回滚抛 INSUFFICIENT_STOCK；每次锁定落 LOCK 流水 + 锁定明细。
     */
    @Transactional
    public List<InventoryLock> lockForOrder(Long tenantId, LockCommand cmd, String operator) {
        if (cmd.qty() <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "锁定数量必须为正: " + cmd.qty());
        }
        List<Inventory> candidates = inventoryRepository.findLockCandidatesLocked(
                tenantId, cmd.customerId(), cmd.warehouseId(), cmd.productId(), Inventory.Quality.POSITIVE);
        int remaining = cmd.qty();
        List<InventoryLock> result = new ArrayList<>();
        for (Inventory row : candidates) {
            if (remaining == 0) {
                break;
            }
            int take = Math.min(row.getQtyAvailable(), remaining);
            int[] before = snapshot(row);
            row.setQtyAvailable(row.getQtyAvailable() - take);
            row.setQtyLocked(row.getQtyLocked() + take);
            row.setUpdatedBy(operator);
            inventoryRepository.save(row);
            writeTx(tenantId, row, InventoryTransaction.TxType.LOCK,
                    cmd.docType(), cmd.docNo(), 0, -take, take, before, operator, null);
            InventoryLock lock = new InventoryLock();
            lock.setTenantId(tenantId);
            lock.setInventoryId(row.getId());
            lock.setCustomerId(cmd.customerId());
            lock.setWarehouseId(cmd.warehouseId());
            lock.setProductId(cmd.productId());
            lock.setDocType(cmd.docType());
            lock.setDocNo(cmd.docNo());
            lock.setQty(take);
            lock.setStatus(InventoryLock.Status.ACTIVE);
            lock.setCreatedBy(operator);
            result.add(lockRepository.save(lock));
            remaining -= take;
        }
        if (remaining > 0) {
            // 整单回滚（事务异常）：绝不部分锁定、绝不静默截断到可用量（领星缺陷口径，不复刻）
            throw new BizException(ErrorCode.INSUFFICIENT_STOCK,
                    "可用库存不足：需 " + cmd.qty() + "，差 " + remaining + "（docNo=" + cmd.docNo() + "）");
        }
        return result;
    }

    /** 释放锁定（截单回库上架 / 订单取消，规格 §6.2）。 */
    @Transactional
    public void releaseLock(Long tenantId, String docNo, String operator) {
        doRelease(tenantId, docNo, null, operator);
    }

    /** 异常落单自动释放（F1 / §10.1）：释放该单全部 ACTIVE 锁定，异常原因写入流水备注与锁定明细。 */
    @Transactional
    public void releaseForAbnormal(Long tenantId, String docNo, String reason, String operator) {
        doRelease(tenantId, docNo, reason, operator);
    }

    private void doRelease(Long tenantId, String docNo, String reason, String operator) {
        // 深挖十轮：明细行锁串行化释放 vs 扣减/双释放，后到者只见仍 ACTIVE 者
        List<InventoryLock> locks = lockRepository.findByTenantIdAndDocNoAndStatusLocked(
                tenantId, docNo, InventoryLock.Status.ACTIVE);
        if (locks.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "无可释放的锁定: " + docNo);
        }
        for (InventoryLock lock : locks) {
            Inventory row = getRowForUpdate(tenantId, lock.getInventoryId());
            int[] before = snapshot(row);
            row.setQtyAvailable(row.getQtyAvailable() + lock.getQty());
            row.setQtyLocked(row.getQtyLocked() - lock.getQty());
            row.setUpdatedBy(operator);
            inventoryRepository.save(row);
            writeTx(tenantId, row, InventoryTransaction.TxType.RELEASE,
                    lock.getDocType(), docNo, 0, lock.getQty(), -lock.getQty(), before, operator,
                    reason == null ? null : "异常释放：" + reason);
            lock.setStatus(InventoryLock.Status.RELEASED);
            lock.setReleaseReason(reason);
            lock.setUpdatedBy(operator);
            lockRepository.save(lock);
        }
    }

    // ---------------------------------------------------------------- 扣减

    /** 出库完成扣减（规格 §6.2：扣减时点 = 出库完成，锁定 → 出仓）；盘点冻结中的行禁止扣减（§5.8）。 */
    @Transactional
    public void deductForOutbound(Long tenantId, String docNo, String operator) {
        List<InventoryLock> locks = lockRepository.findByTenantIdAndDocNoAndStatusLocked(
                tenantId, docNo, InventoryLock.Status.ACTIVE);
        if (locks.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "无可扣减的锁定: " + docNo);
        }
        for (InventoryLock lock : locks) {
            Inventory row = getRowForUpdate(tenantId, lock.getInventoryId());
            if (row.getStocktakeId() != null) {
                throw new BizException(ErrorCode.INVENTORY_FROZEN,
                        "库存行处于盘点冻结中，不可出库扣减（inventory=" + row.getId() + "）");
            }
            int[] before = snapshot(row);
            row.setQtyLocked(row.getQtyLocked() - lock.getQty());
            row.setQtyTotal(row.getQtyTotal() - lock.getQty());
            row.setUpdatedBy(operator);
            inventoryRepository.save(row);
            writeTx(tenantId, row, InventoryTransaction.TxType.DEDUCT_OUT,
                    lock.getDocType(), docNo, -lock.getQty(), 0, -lock.getQty(), before, operator, null);
            lock.setStatus(InventoryLock.Status.DEDUCTED);
            lock.setUpdatedBy(operator);
            lockRepository.save(lock);
        }
    }

    // ---------------------------------------------------------------- 查询

    /** 库存行只读回读（单据层校验/装配用，如次品弃置申请时核对行质量与可用量）；不存在回 404。 */
    @Transactional(readOnly = true)
    public Inventory getRow(Long tenantId, Long inventoryId) {
        return inventoryRepository.findByTenantIdAndId(tenantId, inventoryId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "库存行不存在: " + inventoryId));
    }

    // ---------------------------------------------------------------- 调整

    /**
     * 库存调整（TC-WP03-008）：即时生效、流水留痕、不收费；
     * 仅可调整产生过流水的库存（无流水的幽灵行拒绝调整）；负调整不得击穿可用量。
     */
    @Transactional
    public Inventory adjust(Long tenantId, Long inventoryId, int delta, String docNo, String operator) {
        if (delta == 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "调整量不可为 0");
        }
        Inventory row = getRowForUpdate(tenantId, inventoryId);
        assertNotStocktakeFrozen(row, "调整");
        if (!txRepository.existsByTenantIdAndInventoryId(tenantId, inventoryId)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "仅可调整产生过流水的库存（inventory=" + inventoryId + "）");
        }
        if (row.getQtyAvailable() + delta < 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "调整后可用库存为负（available=" + row.getQtyAvailable() + ", delta=" + delta + "）");
        }
        int[] before = snapshot(row);
        row.setQtyTotal(row.getQtyTotal() + delta);
        row.setQtyAvailable(row.getQtyAvailable() + delta);
        row.setUpdatedBy(operator);
        Inventory saved = inventoryRepository.save(row);
        writeTx(tenantId, saved, InventoryTransaction.TxType.ADJUST,
                "ADJUST", docNo, delta, delta, 0, before, operator, null);
        return saved;
    }

    // ---------------------------------------------------------------- 移库

    /**
     * 移库创建（两段式第一步）：源行立即可用量扣出、总量离行，在途量由移库单承载
     * （不进任何账本行 → 不可被锁定、不双算，TC-WP03-007）；目标质量按目标库区类型定死。
     */
    @Transactional
    public TransferOrder createTransfer(Long tenantId, Long fromInventoryId, Long toLocationId,
                                        int qty, String docNo, String operator) {
        if (qty <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "移库数量必须为正: " + qty);
        }
        Inventory source = getRowForUpdate(tenantId, fromInventoryId);
        if (source.getStocktakeId() != null) {
            throw new BizException(ErrorCode.INVENTORY_FROZEN,
                    "源库存行处于盘点冻结中，不可移库（inventory=" + fromInventoryId + "）");
        }
        if (source.getQtyAvailable() < qty) {
            throw new BizException(ErrorCode.INSUFFICIENT_STOCK,
                    "源行可用库存不足：可用 " + source.getQtyAvailable() + "，需 " + qty);
        }
        // 移库为仓内动作：目标库位须属源行仓库（盘点 A5），被拦时源行分毫不动
        assertLocationInWarehouse(tenantId, source.getWarehouseId(), toLocationId);
        Location targetLocation = locationRepository.findByTenantIdAndId(tenantId, toLocationId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "目标库位不存在: " + toLocationId));
        Zone targetZone = zoneRepository.findByTenantIdAndId(tenantId, targetLocation.getZoneId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "目标库区不存在: " + targetLocation.getZoneId()));
        Inventory.Quality toQuality = targetZone.getType() == Zone.ZoneType.DEFECTIVE
                ? Inventory.Quality.DEFECTIVE : Inventory.Quality.POSITIVE;

        int[] before = snapshot(source);
        source.setQtyTotal(source.getQtyTotal() - qty);
        source.setQtyAvailable(source.getQtyAvailable() - qty);
        source.setUpdatedBy(operator);
        inventoryRepository.save(source);
        writeTx(tenantId, source, InventoryTransaction.TxType.TRANSFER_OUT,
                "TRANSFER", docNo, -qty, -qty, 0, before, operator, null);

        TransferOrder order = new TransferOrder();
        order.setTenantId(tenantId);
        order.setFromInventoryId(fromInventoryId);
        order.setToLocationId(toLocationId);
        order.setCustomerId(source.getCustomerId());
        order.setWarehouseId(source.getWarehouseId());
        order.setProductId(source.getProductId());
        order.setBatchNo(source.getBatchNo());
        order.setExpiryDate(source.getExpiryDate());
        order.setFromQuality(source.getQuality());
        order.setToQuality(toQuality);
        order.setQty(qty);
        order.setStatus(TransferOrder.Status.IN_TRANSIT);
        order.setDocNo(docNo);
        order.setCreatedBy(operator);
        return transferRepository.save(order);
    }

    /** 移库完成（第二步）：落目标库位行（同批次、同失效日期、目标质量），总量守恒。 */
    @Transactional
    public TransferOrder completeTransfer(Long tenantId, Long transferId, String operator) {
        // 深挖十轮：移库单行锁——并发双完成恰一入账，另一被状态检查拦下
        TransferOrder order = transferRepository.findByTenantIdAndIdLocked(tenantId, transferId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "移库单不存在: " + transferId));
        if (order.getStatus() != TransferOrder.Status.IN_TRANSIT) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "只有在途移库单可完成，当前状态: " + order.getStatus());
        }
        locationRepository.findByTenantIdAndIdLocked(tenantId, order.getToLocationId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "目标库位不存在: " + order.getToLocationId()));
        lockProductRow(tenantId, order.getProductId());
        assertNotInStocktakeScope(tenantId, order.getCustomerId(), order.getWarehouseId(),
                order.getProductId(), order.getToLocationId(), "移库落入");
        Inventory target = inventoryRepository
                .findByGrainLocked(
                        tenantId, order.getCustomerId(), order.getWarehouseId(), order.getProductId(),
                        order.getToLocationId(), order.getBatchNo(), order.getToQuality())
                .orElseGet(() -> {
                    Inventory fresh = new Inventory();
                    fresh.setTenantId(tenantId);
                    fresh.setCustomerId(order.getCustomerId());
                    fresh.setWarehouseId(order.getWarehouseId());
                    fresh.setProductId(order.getProductId());
                    fresh.setLocationId(order.getToLocationId());
                    fresh.setBatchNo(order.getBatchNo());
                    fresh.setExpiryDate(order.getExpiryDate());
                    fresh.setQuality(order.getToQuality());
                    fresh.setCreatedBy(operator);
                    return fresh;
                });
        assertNotStocktakeFrozen(target, "移库落入");
        int[] before = snapshot(target);
        target.setQtyTotal(target.getQtyTotal() + order.getQty());
        target.setQtyAvailable(target.getQtyAvailable() + order.getQty());
        target.setUpdatedBy(operator);
        Inventory saved = inventoryRepository.save(target);
        writeTx(tenantId, saved, InventoryTransaction.TxType.TRANSFER_IN,
                "TRANSFER", order.getDocNo(), order.getQty(), order.getQty(), 0, before, operator, null);
        order.setStatus(TransferOrder.Status.COMPLETED);
        order.setUpdatedBy(operator);
        return transferRepository.save(order);
    }

    /**
     * 移库取消（深挖十七轮 §143，承接 §142 登记）：在途量全量退回源行
     * （原批次/原质量随源行粒度），落 TRANSFER_IN 流水留痕，单据入终态
     * CANCELLED。源行处于盘点冻结/范围内时拒绝——退回会击穿账面快照，
     * 待盘点出清后取消或完成。锁序：移库单→源库位→产品→源行，与上架一致。
     */
    @Transactional
    public TransferOrder cancelTransfer(Long tenantId, Long transferId, String operator) {
        TransferOrder order = transferRepository.findByTenantIdAndIdLocked(tenantId, transferId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "移库单不存在: " + transferId));
        if (order.getStatus() != TransferOrder.Status.IN_TRANSIT) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "只有在途移库单可取消，当前状态: " + order.getStatus());
        }
        Inventory probe = inventoryRepository.findByTenantIdAndId(tenantId, order.getFromInventoryId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "源库存行不存在: " + order.getFromInventoryId()));
        locationRepository.findByTenantIdAndIdLocked(tenantId, probe.getLocationId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "源库位不存在: " + probe.getLocationId()));
        lockProductRow(tenantId, order.getProductId());
        assertNotInStocktakeScope(tenantId, order.getCustomerId(), order.getWarehouseId(),
                order.getProductId(), probe.getLocationId(), "移库取消退回");
        Inventory source = getRowForUpdate(tenantId, order.getFromInventoryId());
        assertNotStocktakeFrozen(source, "移库取消退回");
        int[] before = snapshot(source);
        source.setQtyTotal(source.getQtyTotal() + order.getQty());
        source.setQtyAvailable(source.getQtyAvailable() + order.getQty());
        source.setUpdatedBy(operator);
        Inventory saved = inventoryRepository.save(source);
        writeTx(tenantId, saved, InventoryTransaction.TxType.TRANSFER_IN,
                "TRANSFER", order.getDocNo(), order.getQty(), order.getQty(), 0, before, operator,
                "移库取消退回");
        order.setStatus(TransferOrder.Status.CANCELLED);
        order.setUpdatedBy(operator);
        return transferRepository.save(order);
    }

    // ---------------------------------------------------------------- 盘点

    /**
     * 盘点开始（§5.8 正置）：有锁定库存也允许开始；范围内库存行即时冻结
     * （冻结行不进锁定候选、不得扣减/移库）；账面数快照进盘点行留痕。
     */
    @Transactional
    public StocktakeOrder startStocktake(Long tenantId, Long customerId, Long warehouseId,
                                         StocktakeOrder.ScopeType scopeType, Long productId, Long locationId,
                                         String operator) {
        List<Inventory> rows = switch (scopeType) {
            case PRODUCT -> {
                if (productId == null) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED, "按产品盘点必须给 productId");
                }
                // 深挖十七轮：产品行锁与上架/移库落入/箱上架同互斥——快照行集
                // 与并发入账串行化（此前无共同锁，新粒度行可逃逸冻结）。
                lockProductRow(tenantId, productId);
                yield inventoryRepository.findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
                        tenantId, customerId, warehouseId, productId);
            }
            case LOCATION -> {
                if (locationId == null) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED, "按库位盘点必须给 locationId");
                }
                // 盘点库位须属盘点仓（盘点 A5）：归属不一致明示，不以「范围内无库存」掩盖
                assertLocationInWarehouse(tenantId, warehouseId, locationId);
                // 深挖十轮：库位行锁与上架入账同互斥，范围内行集快照不被并发上架击穿
                locationRepository.findByTenantIdAndIdLocked(tenantId, locationId)
                        .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "库位不存在: " + locationId));
                yield inventoryRepository.findByTenantIdAndCustomerIdAndWarehouseIdAndLocationId(
                        tenantId, customerId, warehouseId, locationId);
            }
        };
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "盘点范围内无库存");
        }
        // 深挖十轮：范围内行按 id 升序行锁后复检冻结——并发双盘点/盘点 vs 上架串行化，
        // 账面快照取锁后行值。
        rows = rows.stream().map(Inventory::getId).sorted()
                .map(id -> getRowForUpdate(tenantId, id)).toList();
        for (Inventory row : rows) {
            if (row.getStocktakeId() != null) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "范围内已有进行中的盘点（inventory=" + row.getId() + "）");
            }
        }
        StocktakeOrder order = new StocktakeOrder();
        order.setTenantId(tenantId);
        order.setScopeType(scopeType);
        order.setCustomerId(customerId);
        order.setWarehouseId(warehouseId);
        order.setProductId(productId);
        order.setLocationId(locationId);
        order.setStatus(StocktakeOrder.Status.IN_PROGRESS);
        order.setCreatedBy(operator);
        StocktakeOrder saved = stocktakeRepository.save(order);
        for (Inventory row : rows) {
            StocktakeLine line = new StocktakeLine();
            line.setTenantId(tenantId);
            line.setStocktakeId(saved.getId());
            line.setInventoryId(row.getId());
            line.setBookQty(row.getQtyTotal());
            line.setCreatedBy(operator);
            stocktakeLineRepository.save(line);
            row.setStocktakeId(saved.getId());
            row.setUpdatedBy(operator);
            inventoryRepository.save(row);
        }
        return saved;
    }

    /**
     * 盘点提交：差异即时落账（盘亏 = 盘亏出库流水、盘盈 = 盘盈入库流水，同步可见，TC-WP03-009），
     * 差异留痕于盘点行；提交后解冻。盘亏超过可用量（被锁定占用）时拒绝并提示先处理锁定单据。
     */
    @Transactional
    public StocktakeOrder submitStocktake(Long tenantId, Long stocktakeId,
                                          Map<Long, Integer> countedByInventoryId, String operator) {
        // 深挖十轮：盘点单行锁——并发双提交/提交 vs 取消恰一落账
        StocktakeOrder order = stocktakeRepository.findByTenantIdAndIdLocked(tenantId, stocktakeId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "盘点单不存在: " + stocktakeId));
        if (order.getStatus() != StocktakeOrder.Status.IN_PROGRESS) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "只有进行中的盘点单可提交，当前状态: " + order.getStatus());
        }
        // 深挖十轮：盘点行按 inventoryId 升序处理，与盘点开始的行锁序一致防死锁
        List<StocktakeLine> lines = stocktakeLineRepository.findByTenantIdAndStocktakeId(tenantId, stocktakeId)
                .stream().sorted(java.util.Comparator.comparing(StocktakeLine::getInventoryId)).toList();
        for (StocktakeLine line : lines) {
            Integer counted = countedByInventoryId.get(line.getInventoryId());
            if (counted == null || counted < 0) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "缺合法实盘数（inventory=" + line.getInventoryId() + "）");
            }
            Inventory row = getRowForUpdate(tenantId, line.getInventoryId());
            int diff = counted - line.getBookQty();
            if (diff != 0) {
                if (row.getQtyAvailable() + diff < 0) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED,
                            "盘亏超过可用库存（部分被锁定占用），请先处理锁定单据（inventory=" + row.getId() + "）");
                }
                int[] before = snapshot(row);
                row.setQtyTotal(row.getQtyTotal() + diff);
                row.setQtyAvailable(row.getQtyAvailable() + diff);
                writeTx(tenantId, row, diff < 0
                                ? InventoryTransaction.TxType.STOCKTAKE_LOSS : InventoryTransaction.TxType.STOCKTAKE_GAIN,
                        "STOCKTAKE", "ST-" + stocktakeId, diff, diff, 0, before, operator, null);
            }
            line.setCountedQty(counted);
            line.setDiffQty(diff);
            line.setUpdatedBy(operator);
            stocktakeLineRepository.save(line);
            row.setStocktakeId(null);
            row.setUpdatedBy(operator);
            inventoryRepository.save(row);
        }
        order.setStatus(StocktakeOrder.Status.COMPLETED);
        order.setUpdatedBy(operator);
        return stocktakeRepository.save(order);
    }

    /** 盘点取消：解冻全部范围内行，不落账。 */
    @Transactional
    public StocktakeOrder cancelStocktake(Long tenantId, Long stocktakeId, String operator) {
        StocktakeOrder order = stocktakeRepository.findByTenantIdAndIdLocked(tenantId, stocktakeId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "盘点单不存在: " + stocktakeId));
        if (order.getStatus() != StocktakeOrder.Status.IN_PROGRESS) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "只有进行中的盘点单可取消，当前状态: " + order.getStatus());
        }
        for (StocktakeLine line : stocktakeLineRepository.findByTenantIdAndStocktakeId(tenantId, stocktakeId)
                .stream().sorted(java.util.Comparator.comparing(StocktakeLine::getInventoryId)).toList()) {
            Inventory row = getRowForUpdate(tenantId, line.getInventoryId());
            row.setStocktakeId(null);
            row.setUpdatedBy(operator);
            inventoryRepository.save(row);
        }
        order.setStatus(StocktakeOrder.Status.CANCELLED);
        order.setUpdatedBy(operator);
        return stocktakeRepository.save(order);
    }

    // ---------------------------------------------------------------- 次品出仓

    /** 次品销毁（库存动作层；二次确认/审批/审计在单据层，规格 §10.2 #10，流水即留痕）。 */
    @Transactional
    public Inventory destroyDefective(Long tenantId, Long inventoryId, int qty, String docNo, String operator) {
        return defectiveOut(tenantId, inventoryId, qty, docNo,
                InventoryTransaction.TxType.DEFECTIVE_DESTROY, "DESTRUCTION", operator);
    }

    /** 次品处置（退回/转售等出仓处理）。 */
    @Transactional
    public Inventory disposeDefective(Long tenantId, Long inventoryId, int qty, String docNo, String operator) {
        return defectiveOut(tenantId, inventoryId, qty, docNo,
                InventoryTransaction.TxType.DEFECTIVE_DISPOSE, "DISPOSAL", operator);
    }

    private Inventory defectiveOut(Long tenantId, Long inventoryId, int qty, String docNo,
                                   InventoryTransaction.TxType type, String docType, String operator) {
        if (qty <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "数量必须为正: " + qty);
        }
        Inventory row = getRowForUpdate(tenantId, inventoryId);
        assertNotStocktakeFrozen(row, "次品出仓");
        if (row.getQuality() != Inventory.Quality.DEFECTIVE) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "仅次品库存可销毁/处置（inventory=" + inventoryId + "）");
        }
        if (row.getQtyAvailable() < qty) {
            throw new BizException(ErrorCode.INSUFFICIENT_STOCK,
                    "次品可用库存不足：可用 " + row.getQtyAvailable() + "，需 " + qty);
        }
        int[] before = snapshot(row);
        row.setQtyTotal(row.getQtyTotal() - qty);
        row.setQtyAvailable(row.getQtyAvailable() - qty);
        row.setUpdatedBy(operator);
        Inventory saved = inventoryRepository.save(row);
        writeTx(tenantId, saved, type, docType, docNo, -qty, -qty, 0, before, operator, null);
        return saved;
    }

    // ---------------------------------------------------------------- 内部

    /** 深挖十轮：盘点冻结守卫收口——冻结行一切数量变更（调整/次品出仓/上架/移库落入）一律拒绝，
     *  与锁定候选排除、扣减/移库源行既有口径一致，保护账面快照不被击穿。 */
    /**
     * 深挖十六轮：盘点冻结范围级守卫——冻结原为行级标记，新粒度行（换库位/
     * 新批次/新产品）id=null 恒绕过，账面快照被击穿。入账前按盘点范围
     * （产品/库位）查进行中盘点，覆盖即拒绝；行级守卫保留。
     */
    /** 深挖十七轮：产品行锁收口（锁序 库位→产品→账本行），箱上架同调。 */
    public void lockProductRow(Long tenantId, Long productId) {
        productRepository.findByTenantIdAndIdLocked(tenantId, productId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "产品不存在: " + productId));
    }

    public void assertNotInStocktakeScope(Long tenantId, Long customerId, Long warehouseId,
                                           Long productId, Long locationId, String action) {
        if (stocktakeRepository.existsInProgressCovering(tenantId, customerId, warehouseId,
                productId, locationId)) {
            throw new BizException(ErrorCode.INVENTORY_FROZEN,
                    "目标处于盘点冻结范围内，不可" + action);
        }
    }

    /** 深挖十六轮：移库单按仓列表——在途量脱离账本，须有列表找回凭 id 出清。 */
    @Transactional(readOnly = true)
    public java.util.List<TransferOrder> listTransfers(Long tenantId, Long warehouseId,
                                                       TransferOrder.Status status) {
        return listTransfers(tenantId, warehouseId, status, null);
    }

    /**
     * 深挖十七轮：在途滞留筛选——olderThanHours 非空时只回创建时间早于
     * now-olderThanHours 的单（超时出清队列；预警条件为领星实测闭集、
     * 无移库超时条件，不自创，滞留可见性走列表面）。
     */
    @Transactional(readOnly = true)
    public java.util.List<TransferOrder> listTransfers(Long tenantId, Long warehouseId,
                                                       TransferOrder.Status status,
                                                       Integer olderThanHours) {
        if (olderThanHours == null) {
            return transferRepository.listByWarehouse(tenantId, warehouseId, status);
        }
        if (olderThanHours < 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "olderThanHours 不得为负: " + olderThanHours);
        }
        return transferRepository.listByWarehouseCreatedBefore(tenantId, warehouseId, status,
                Instant.now().minusSeconds(olderThanHours * 3600L));
    }

    private void assertNotStocktakeFrozen(Inventory row, String action) {
        if (row.getId() != null && row.getStocktakeId() != null) {
            throw new BizException(ErrorCode.INVENTORY_FROZEN,
                    "库存行处于盘点冻结中，不可" + action + "（inventory=" + row.getId() + "）");
        }
    }

    private Inventory getRowForUpdate(Long tenantId, Long inventoryId) {
        return inventoryRepository.findByTenantIdAndIdLocked(tenantId, inventoryId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "库存行不存在: " + inventoryId));
    }

    private int[] snapshot(Inventory row) {
        return new int[]{row.getQtyTotal(), row.getQtyAvailable(), row.getQtyLocked()};
    }

    /** 落流水：before 为变更前快照，after 取变更后行值；时间双存 UTC + 仓库时区（规格 §2.3/§4.2）。 */
    private void writeTx(Long tenantId, Inventory row, InventoryTransaction.TxType type,
                         String docType, String docNo, int deltaTotal, int deltaAvailable, int deltaLocked,
                         int[] before, String operator, String remark) {
        InventoryTransaction tx = new InventoryTransaction();
        tx.setTenantId(tenantId);
        tx.setInventoryId(row.getId());
        tx.setCustomerId(row.getCustomerId());
        tx.setWarehouseId(row.getWarehouseId());
        tx.setProductId(row.getProductId());
        tx.setType(type);
        tx.setDocType(docType);
        tx.setDocNo(docNo);
        tx.setDeltaTotal(deltaTotal);
        tx.setDeltaAvailable(deltaAvailable);
        tx.setDeltaLocked(deltaLocked);
        tx.setBeforeTotal(before[0]);
        tx.setBeforeAvailable(before[1]);
        tx.setBeforeLocked(before[2]);
        tx.setAfterTotal(row.getQtyTotal());
        tx.setAfterAvailable(row.getQtyAvailable());
        tx.setAfterLocked(row.getQtyLocked());
        tx.setOperator(operator);
        tx.setRemark(remark);
        Instant now = Instant.now();
        tx.setOccurredAt(now);
        tx.setWarehouseLocalTime(warehouseLocalTime(tenantId, row.getWarehouseId(), now));
        tx.setCreatedBy(operator);
        txRepository.save(tx);
        // §108：正品数量变化发布变动事件，平台库存自动回写提交后防抖合并消费；
        // 次品不影响可售量不发布。事件只带标识，内核不依赖对接模块。
        if (row.getQuality() == Inventory.Quality.POSITIVE) {
            eventPublisher.publishEvent(new InventoryChangedEvent(tenantId,
                    row.getCustomerId(), row.getWarehouseId(), row.getProductId(), operator));
        }
    }

    private LocalDateTime warehouseLocalTime(Long tenantId, Long warehouseId, Instant instant) {
        Warehouse warehouse = warehouseRepository.findByTenantIdAndId(tenantId, warehouseId).orElse(null);
        if (warehouse == null || warehouse.getTimezone() == null) {
            return LocalDateTime.ofInstant(instant, ZoneId.of("UTC"));
        }
        return LocalDateTime.ofInstant(instant, ZoneId.of(warehouse.getTimezone()));
    }
}
