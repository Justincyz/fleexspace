package com.fleexspace.inbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.BoxInventory;
import com.fleexspace.inbound.repo.BoxInventoryRepository;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/**
 * 箱库存（批次 J8 修正口径做成可达路径）：以箱记账（箱数 × 每箱件数），粒度 =
 * 客户 × 仓 × 产品 × 库位 × 批次（上架日） × 箱条码；拆箱转产品按整箱件数入产品库存账本（TC-WP04-016）。
 */
@Service
public class BoxInventoryService {

    public record PutawayBoxCommand(Long customerId, Long warehouseId, Long productId, Long locationId,
                                    String boxBarcode, int qtyBoxes, int qtyPerBox, String docNo) {
    }

    private final BoxInventoryRepository boxRepository;
    private final InventoryService inventoryService;
    private final WarehouseRepository warehouseRepository;
    private final LocationRepository locationRepository;

    public BoxInventoryService(BoxInventoryRepository boxRepository, InventoryService inventoryService,
                               WarehouseRepository warehouseRepository,
                               LocationRepository locationRepository) {
        this.boxRepository = boxRepository;
        this.inventoryService = inventoryService;
        this.warehouseRepository = warehouseRepository;
        this.locationRepository = locationRepository;
    }

    @Transactional
    public BoxInventory putawayBox(Long tenantId, PutawayBoxCommand cmd, String operator) {
        if (cmd.qtyBoxes() <= 0 || cmd.qtyPerBox() <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "箱数与每箱件数必须为正");
        }
        // 箱库存承载的是正品货物：入账落点同受内核质量↔库区守卫约束（D-23-01），
        // 防止整箱误入次品区后拆箱转产品时被内核守卫卡死成无落点状态。
        inventoryService.assertLocationInWarehouse(tenantId, cmd.warehouseId(), cmd.locationId());
        inventoryService.assertQualityMatchesZone(tenantId, cmd.locationId(), Inventory.Quality.POSITIVE);
        LocalDate batchDate = warehouseToday(tenantId, cmd.warehouseId());
        // 粒度防重（Infra 评审异议②、总控口径：同粒度至多一行）：写入前按粒度
        // （租户×客户×仓×产品×库位×批次×箱条码）查存——命中则并入既有行（箱数累加、
        // updatedBy 留痕、行 id 不变），不新建第二行；同粒度每箱件数不一致则拒绝
        // （防重不得掩盖口径冲突）。选「并入」而非「拒绝」的理由：同箱条码分批到仓、
        // 分次上架是正常作业形态，拒绝会把合法补上架打成异常；件数冲突才是真异常。
        // DB 层唯一约束由 Infra 后续追加迁移兜底并发，本轮应用层先行。
        // 深挖十轮：库位行锁作 grain find-or-create 互斥，既有行行锁取行防丢更新
        locationRepository.findByTenantIdAndIdLocked(tenantId, cmd.locationId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "库位不存在: " + cmd.locationId()));
        // 深挖十七轮：箱上架不走账本 putaway，此前绕过盘点范围冻结——
        // 产品行锁（锁序 库位→产品）+ 范围守卫与账本入账同口径收口。
        inventoryService.lockProductRow(tenantId, cmd.productId());
        inventoryService.assertNotInStocktakeScope(tenantId, cmd.customerId(), cmd.warehouseId(),
                cmd.productId(), cmd.locationId(), "箱上架入账");
        BoxInventory row = boxRepository
                .findByGrainLocked(
                        tenantId, cmd.customerId(), cmd.warehouseId(), cmd.productId(), cmd.locationId(),
                        batchDate, cmd.boxBarcode())
                .orElseGet(() -> {
                    BoxInventory created = new BoxInventory();
                    created.setTenantId(tenantId);
                    created.setCustomerId(cmd.customerId());
                    created.setWarehouseId(cmd.warehouseId());
                    created.setProductId(cmd.productId());
                    created.setLocationId(cmd.locationId());
                    created.setBatchNo(batchDate);
                    created.setBoxBarcode(cmd.boxBarcode());
                    created.setQtyPerBox(cmd.qtyPerBox());
                    created.setCreatedBy(operator);
                    return created;
                });
        if (row.getQtyPerBox() != cmd.qtyPerBox()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "同箱条码每箱件数不一致: 既有 " + row.getQtyPerBox() + "，本次 " + cmd.qtyPerBox());
        }
        row.setQtyBoxes(row.getQtyBoxes() + cmd.qtyBoxes());
        row.setStatus(BoxInventory.Status.IN_STOCK);
        row.setUpdatedBy(operator);
        return boxRepository.save(row);
    }

    /** 拆箱转产品：按整箱扣减箱库存，件数（箱数 × 每箱件数）入产品库存（同库位、同批次）。 */
    @Transactional
    public BoxInventory convertToProducts(Long tenantId, Long boxInventoryId, int boxes, String operator) {
        // 深挖十轮：锁序与箱上架/产品上架一致（库位→箱行→账本行），防交叉死锁；
        // 先只读定位库位，锁库位后再行锁取箱行复检数量。
        BoxInventory probe = boxRepository.findByTenantIdAndId(tenantId, boxInventoryId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "箱库存不存在: " + boxInventoryId));
        locationRepository.findByTenantIdAndIdLocked(tenantId, probe.getLocationId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "库位不存在: " + probe.getLocationId()));
        BoxInventory row = boxRepository.findByTenantIdAndIdLocked(tenantId, boxInventoryId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "箱库存不存在: " + boxInventoryId));
        if (boxes <= 0 || boxes > row.getQtyBoxes()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "拆箱数量必须在 1.." + row.getQtyBoxes() + " 之间: " + boxes);
        }
        row.setQtyBoxes(row.getQtyBoxes() - boxes);
        if (row.getQtyBoxes() == 0) {
            row.setStatus(BoxInventory.Status.DEPLETED);
        }
        row.setUpdatedBy(operator);
        boxRepository.save(row);
        inventoryService.putaway(tenantId, new InventoryService.PutawayCommand(
                row.getCustomerId(), row.getWarehouseId(), row.getProductId(), row.getLocationId(),
                row.getBatchNo(), null, Inventory.Quality.POSITIVE, boxes * row.getQtyPerBox(),
                "BOX_CONVERT", "BOX-" + row.getId()), operator);
        return row;
    }

    @Transactional(readOnly = true)
    public List<BoxInventory> listAvailable(Long tenantId, Long customerId, Long warehouseId, Long productId) {
        return boxRepository.findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(
                        tenantId, customerId, warehouseId, productId).stream()
                .filter(r -> r.getQtyBoxes() > 0)
                .toList();
    }

    private LocalDate warehouseToday(Long tenantId, Long warehouseId) {
        Warehouse warehouse = warehouseRepository.findByTenantIdAndId(tenantId, warehouseId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "仓库不存在: " + warehouseId));
        return LocalDate.now(ZoneId.of(warehouse.getTimezone()));
    }
}
