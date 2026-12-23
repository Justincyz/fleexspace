package com.fleexspace.inventory;

import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryReportService;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖十五轮·后端（backend/README §141）：库存分析/库龄分析按生效仓库集合收窄
 * （OMS 子账号仓库范围，TC-WP01-004；此前两报表端点漏收窄可越仓看数）。
 */
class DeepSweep15ReportTest extends AbstractInventoryTest {

    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private InventoryReportService reportService;

    @Test
    void reportWarehouseScopeNarrowsPeriodAndAgeAnalysis() {
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU1521");
        Warehouse whA = newWarehouse("W1521A");
        Location locA = newLocation(newZone(whA, "W1521A-PQ", Zone.ZoneType.POSITIVE), "W1521A-KW01");
        Warehouse whB = newWarehouse("W1521B");
        Location locB = newLocation(newZone(whB, "W1521B-PQ", Zone.ZoneType.POSITIVE), "W1521B-KW01");
        for (var e : java.util.Map.of(whA, locA, whB, locB).entrySet()) {
            inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                    customer.getId(), e.getKey().getId(), product.getId(), e.getValue().getId(),
                    LocalDate.now(), null, Inventory.Quality.POSITIVE, 7, "INBOUND", "IB1521"), OPERATOR);
        }

        Instant from = Instant.now().minus(1, ChronoUnit.DAYS);
        Instant to = Instant.now().plus(1, ChronoUnit.DAYS);
        var scoped = reportService.periodAnalysis(TENANT, customer.getId(), null, product.getId(),
                from, to, Set.of(whA.getId()));
        assertEquals(1, scoped.rows().size());
        assertEquals(whA.getId(), scoped.rows().get(0).warehouseId());
        assertEquals(7, scoped.totals().closingQty());

        var outOfScope = reportService.periodAnalysis(TENANT, customer.getId(), whB.getId(), product.getId(),
                from, to, Set.of(whA.getId()));
        assertTrue(outOfScope.rows().isEmpty(), "指定范围外仓须回空集");

        var age = reportService.ageAnalysis(TENANT, customer.getId(), null, product.getId(),
                LocalDate.now(), Set.of(whA.getId()));
        assertEquals(1, age.rows().size());
        assertEquals(7, age.totals().totalQty());
    }
}
