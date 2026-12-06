package com.fleexspace.inbound.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.BoxInventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 转运卡点守卫（TC-WP04-017，批次 I 卡点 6 的服务层口径）：转运全链状态机属 WP-05，
 * 本服务只落两个已定口径——① FBA 目的地建单前必须有附件（把领星的出库后置拦截前移并明示）；
 * ② 按箱出库选箱框：有箱库存给箱框、无箱库存但有散件给「按产品出库 + 散件库位」引导、
 * 两者皆无明确 NONE——任何情况下不留空框无路。
 */
@Service
public class TransshipmentGuardService {

    public enum DestinationType { FBA, OTHER }

    public enum BoxFrameKind { BOX_FRAME, LOOSE_PRODUCT_GUIDANCE, NONE }

    public record BoxFrameSelection(BoxFrameKind kind, List<Long> boxInventoryIds, List<Long> productLocationIds) {
    }

    private final BoxInventoryService boxInventoryService;
    private final InventoryRepository inventoryRepository;

    public TransshipmentGuardService(BoxInventoryService boxInventoryService,
                                     InventoryRepository inventoryRepository) {
        this.boxInventoryService = boxInventoryService;
        this.inventoryRepository = inventoryRepository;
    }

    public void validateDraft(DestinationType destination, int attachmentCount) {
        if (destination == DestinationType.FBA && attachmentCount <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "转运目的地为 FBA 时必须先上传附件（装箱单/标签），无附件不可建单");
        }
    }

    @Transactional(readOnly = true)
    public BoxFrameSelection selectBoxFrame(Long tenantId, Long customerId, Long warehouseId, Long productId) {
        List<BoxInventory> boxes = boxInventoryService.listAvailable(tenantId, customerId, warehouseId, productId);
        if (!boxes.isEmpty()) {
            return new BoxFrameSelection(BoxFrameKind.BOX_FRAME,
                    boxes.stream().map(BoxInventory::getId).toList(), List.of());
        }
        List<Long> looseLocations = inventoryRepository
                .findByTenantIdAndCustomerIdAndWarehouseIdAndProductId(tenantId, customerId, warehouseId, productId)
                .stream()
                .filter(r -> r.getQtyAvailable() > 0)
                .map(r -> r.getLocationId())
                .distinct()
                .toList();
        if (!looseLocations.isEmpty()) {
            return new BoxFrameSelection(BoxFrameKind.LOOSE_PRODUCT_GUIDANCE, List.of(), looseLocations);
        }
        return new BoxFrameSelection(BoxFrameKind.NONE, List.of(), List.of());
    }
}
