package com.fleexspace.inventory;

import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.domain.InventoryTransaction;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.repo.InventoryTransactionRepository;
import com.fleexspace.inventory.service.InventoryQueryService;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WP-03 次品一等流水：TC-WP03-011（复核 F4，规格 §6.1）。
 * 领星根因：次品流水缺失导致 OMS 期间统计算出负期末；复刻要求次品生成/销毁/处置
 * 与正品出入库同为一等流水类型，账本与流水重演同源、期末不得为负。
 */
class DefectiveFlowTest extends AbstractInventoryTest {

    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private InventoryQueryService queryService;
    @Autowired
    private InventoryRepository inventoryRepository;
    @Autowired
    private InventoryTransactionRepository txRepository;

    /** TC-WP03-011：次品生成 → 销毁 → 处置全流程，流水类型齐全且账本 = 流水重演、期末非负。 */
    @Test
    void tc011_defectiveLifecycleFirstClassTransactions() {
        Warehouse wh = newWarehouse("W011");
        Zone defZone = newZone(wh, "W011-AQ02", Zone.ZoneType.DEFECTIVE);
        Location defLoc = newLocation(defZone, "MUSEKW02");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "MUSETESTSKU01");

        // 次品生成（退件清点落次品行）
        Inventory row = inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                customer.getId(), wh.getId(), product.getId(), defLoc.getId(),
                LocalDate.of(2026, 11, 22), null, Inventory.Quality.DEFECTIVE, 4, "RETURN", "RT-011"), OPERATOR);
        // 次品销毁 1、次品处置 1
        inventoryService.destroyDefective(TENANT, row.getId(), 1, "DES-011", OPERATOR);
        inventoryService.disposeDefective(TENANT, row.getId(), 1, "DSP-011", OPERATOR);

        Inventory after = inventoryRepository.findByTenantIdAndId(TENANT, row.getId()).orElseThrow();
        assertEquals(2, after.getQtyTotal());
        assertEquals(2, after.getQtyAvailable());
        assertEquals(0, after.getQtyLocked());

        List<InventoryTransaction> txs = txRepository.findByTenantIdAndInventoryIdOrderByIdAsc(TENANT, row.getId());
        Set<InventoryTransaction.TxType> types = txs.stream()
                .map(InventoryTransaction::getType).collect(Collectors.toSet());
        assertTrue(types.contains(InventoryTransaction.TxType.DEFECTIVE_IN), "次品生成必须是一等流水类型");
        assertTrue(types.contains(InventoryTransaction.TxType.DEFECTIVE_DESTROY), "次品销毁必须是一等流水类型");
        assertTrue(types.contains(InventoryTransaction.TxType.DEFECTIVE_DISPOSE), "次品处置必须是一等流水类型");

        long replayed = queryService.replayTotal(TENANT, row.getId());
        assertEquals(after.getQtyTotal(), replayed, "账本必须等于流水重演（同源），统计口径才不会漂移");
        assertTrue(replayed >= 0, "任何期间统计不得算出负期末（F4）");
    }
}
