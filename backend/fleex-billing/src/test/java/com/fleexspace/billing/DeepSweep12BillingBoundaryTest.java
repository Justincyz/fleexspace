package com.fleexspace.billing;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PlanRentTable;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.service.RentService;
import com.fleexspace.common.error.BizException;
import com.fleexspace.inbound.domain.BoxInventory;
import com.fleexspace.inbound.domain.FeeDocument;
import com.fleexspace.inbound.repo.BoxInventoryRepository;
import com.fleexspace.inbound.repo.FeeDocumentRepository;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖十二轮计费边界红测：
 * 1. 仓租三类库存（产品/箱/退货）各按自身库存计费，同一批库存不得被三张表重复收；
 * 2. 最小计费体积按当日合计抬升，不按批次逐个抬升；
 * 3. 仓租表/费用项数值边界保存期明示拦截，不落库成静默错账或运行期 500。
 */
class DeepSweep12BillingBoundaryTest extends AbstractBillingTest {

    @Autowired
    private RentService rentService;
    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private FeeDocumentRepository feeDocumentRepository;
    @Autowired
    private BoxInventoryRepository boxInventoryRepository;

    private static Map<Integer, java.math.BigDecimal> allMonths(String rate) {
        Map<Integer, java.math.BigDecimal> map = new HashMap<>();
        for (int m = 1; m <= 12; m++) {
            map.put(m, bd(rate));
        }
        return map;
    }

    private FeeDocument rentDoc(Customer c, WarehouseFixture fx, LocalDate rentDate, String type) {
        return feeDocumentRepository.findByTenantIdAndSourceTypeAndSourceIdAndSourceRef(
                        TENANT, FeeDocument.SourceType.RENT, c.getId(),
                        fx.warehouse().getId() + "@" + rentDate + "#" + type)
                .orElseThrow(() -> new AssertionError("仓租单未生成: " + type + " " + rentDate));
    }

    private void stock(WarehouseFixture fx, Customer c, Product p, LocalDate batchDate,
                       Inventory.Quality quality, int qty, Long locationId) {
        inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                c.getId(), fx.warehouse().getId(), p.getId(), locationId,
                batchDate, null, quality, qty, "TEST", "DEEP12-" + p.getSku() + "-" + quality), OPERATOR);
    }

    @Test
    void rentTablesChargeOwnInventoryTypeOnly_noTripleCharge() {
        var fx = newWarehouseFixture("WD12A");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-D12-A");
        for (PlanRentTable.InventoryType type : PlanRentTable.InventoryType.values()) {
            rentService.saveRentTable(TENANT, plan.getId(), type, null,
                    List.of(new RentService.TierInput(1, null, allMonths("1.0"))), OPERATOR);
        }
        // 产品 10×10×10cm = 0.001 CBM/件；正品 10 件、次品（退货库存）10 件、箱库存 2 箱×5 件
        Product p = newProduct(c, "SKU-D12A", "0.1", "10", "10", "10");
        LocalDate rentDate = LocalDate.of(2026, 6, 15);
        LocalDate batch = rentDate.minusDays(2);
        stock(fx, c, p, batch, Inventory.Quality.POSITIVE, 10, fx.positiveLocation().getId());
        stock(fx, c, p, batch, Inventory.Quality.DEFECTIVE, 10, fx.defectiveLocation().getId());
        BoxInventory box = new BoxInventory();
        box.setTenantId(TENANT);
        box.setCustomerId(c.getId());
        box.setWarehouseId(fx.warehouse().getId());
        box.setProductId(p.getId());
        box.setLocationId(fx.positiveLocation().getId());
        box.setBatchNo(batch);
        box.setBoxBarcode("BOX-D12A");
        box.setQtyBoxes(2);
        box.setQtyPerBox(5);
        box.setStatus(BoxInventory.Status.IN_STOCK);
        boxInventoryRepository.save(box);

        rentService.generateDailyRent(TENANT, rentDate, OPERATOR);

        // 每类各 10 件 × 0.001 CBM × 费率 1.0 = 0.0100；修复前三张表各收正品+次品 20 件 = 0.0200
        for (String type : List.of("PRODUCT", "BOX", "RETURN")) {
            FeeDocument doc = rentDoc(c, fx, rentDate, type);
            assertEquals(0, bd("0.0100").compareTo(doc.getTotalAmount()),
                    type + " 仓租须只收自身库存类型，实际 " + doc.getTotalAmount());
        }
    }

    @Test
    void minBillableVolumeAppliesToDailyTotalNotPerBatch() {
        var fx = newWarehouseFixture("WD12B");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-D12-B");
        rentService.saveRentTable(TENANT, plan.getId(), PlanRentTable.InventoryType.PRODUCT,
                bd("0.1"), List.of(new RentService.TierInput(1, null, allMonths("1.0"))), OPERATOR);
        Product p = newProduct(c, "SKU-D12B", "0.1", "10", "10", "10");
        LocalDate rentDate = LocalDate.of(2026, 6, 15);
        // 两批次各 10 件 = 各 0.01 CBM，当日合计 0.02 < 最小计费体积 0.1 → 按 0.1 计 = 0.1000
        stock(fx, c, p, rentDate.minusDays(2), Inventory.Quality.POSITIVE, 10, fx.positiveLocation().getId());
        stock(fx, c, p, rentDate.minusDays(3), Inventory.Quality.POSITIVE, 10, fx.positiveLocation().getId());

        rentService.generateDailyRent(TENANT, rentDate, OPERATOR);

        FeeDocument doc = rentDoc(c, fx, rentDate, "PRODUCT");
        assertEquals(0, bd("0.1000").compareTo(doc.getTotalAmount()),
                "最小计费体积须按当日合计抬升一次，实际 " + doc.getTotalAmount());
    }

    @Test
    void rentTableInvalidBoundariesRejectedAtSave() {
        var fx = newWarehouseFixture("WD12C");
        Customer c = newCustomer();
        PricingPlan plan = approvedPlan(c, fx.warehouse(), "QS-D12-C");

        // 档区间重叠（1–45 与 30–90）：命中档不确定，须拦截
        assertThrows(BizException.class, () -> rentService.saveRentTable(TENANT, plan.getId(),
                PlanRentTable.InventoryType.PRODUCT, null,
                List.of(new RentService.TierInput(1, 45, allMonths("0")),
                        new RentService.TierInput(30, 90, allMonths("0.5"))), OPERATOR));
        // 起始天数 < 1
        assertThrows(BizException.class, () -> rentService.saveRentTable(TENANT, plan.getId(),
                PlanRentTable.InventoryType.PRODUCT, null,
                List.of(new RentService.TierInput(0, 45, allMonths("0"))), OPERATOR));
        // 结束天数 < 起始天数（空档永不命中）
        assertThrows(BizException.class, () -> rentService.saveRentTable(TENANT, plan.getId(),
                PlanRentTable.InventoryType.PRODUCT, null,
                List.of(new RentService.TierInput(46, 45, allMonths("0"))), OPERATOR));
        // 负费率（日结倒贴客户）
        assertThrows(BizException.class, () -> rentService.saveRentTable(TENANT, plan.getId(),
                PlanRentTable.InventoryType.PRODUCT, null,
                List.of(new RentService.TierInput(1, null, allMonths("-1"))), OPERATOR));
        // 最小计费体积为负
        assertThrows(BizException.class, () -> rentService.saveRentTable(TENANT, plan.getId(),
                PlanRentTable.InventoryType.PRODUCT, bd("-0.1"),
                List.of(new RentService.TierInput(1, null, allMonths("1"))), OPERATOR));
        // 月份键越界（13 月）不得静默忽略
        Map<Integer, java.math.BigDecimal> badMonth = allMonths("1");
        badMonth.put(13, bd("1"));
        assertThrows(BizException.class, () -> rentService.saveRentTable(TENANT, plan.getId(),
                PlanRentTable.InventoryType.PRODUCT, null,
                List.of(new RentService.TierInput(1, null, badMonth)), OPERATOR));
    }

    @Test
    void feeItemInvalidNumericBoundariesRejectedAtSave() {
        // 小数免费数量：PER_UNIT 行数量整数口径，运行期 intValueExact 抛 ArithmeticException 回 500
        FeeItem fractionalFree = feeItem("D12-小数免费量", FeeItem.Category.INBOUND_OPERATION,
                FeeItem.CalcVariable.QTY);
        fractionalFree.setFreeQty(bd("0.5"));
        BizException ex = assertThrows(BizException.class, () -> feeItemService.createFeeItem(
                TENANT, fractionalFree, List.of(rule(List.of(tier(null, null, "1")))), OPERATOR));
        assertTrue(ex.getMessage().contains("免费"), ex.getMessage());

        // 负免费数量 = 凭空多收
        FeeItem negativeFree = feeItem("D12-负免费量", FeeItem.Category.INBOUND_OPERATION,
                FeeItem.CalcVariable.QTY);
        negativeFree.setFreeQty(bd("-1"));
        assertThrows(BizException.class, () -> feeItemService.createFeeItem(
                TENANT, negativeFree, List.of(rule(List.of(tier(null, null, "1")))), OPERATOR));

        // 负单价
        FeeItem negativePrice = feeItem("D12-负单价", FeeItem.Category.INBOUND_OPERATION,
                FeeItem.CalcVariable.QTY);
        assertThrows(BizException.class, () -> feeItemService.createFeeItem(
                TENANT, negativePrice, List.of(rule(List.of(tier(null, null, "-1")))), OPERATOR));

        // 最低收费 > 最高收费（clamp 顺序决定金额，配置自相矛盾）
        FeeItem minGtMax = feeItem("D12-保底超封顶", FeeItem.Category.INBOUND_OPERATION,
                FeeItem.CalcVariable.QTY);
        minGtMax.setMinCharge(bd("10"));
        minGtMax.setMaxCharge(bd("5"));
        assertThrows(BizException.class, () -> feeItemService.createFeeItem(
                TENANT, minGtMax, List.of(rule(List.of(tier(null, null, "1")))), OPERATOR));

        // 体积重除数 0：票重计算除零
        FeeItem zeroDivisor = feeItem("D12-除数零", FeeItem.Category.OUTBOUND_OPERATION,
                FeeItem.CalcVariable.TICKET_WEIGHT);
        zeroDivisor.setPricingMode(FeeItem.PricingMode.FLAT_PER_TICKET);
        zeroDivisor.setDimDivisor(bd("0"));
        assertThrows(BizException.class, () -> feeItemService.createFeeItem(
                TENANT, zeroDivisor, List.of(rule(List.of(tier(null, null, "1")))), OPERATOR));

        // 分档区间倒置（from > to 永不命中，静默 0 费）
        FeeItem invertedTier = feeItem("D12-分档倒置", FeeItem.Category.INBOUND_OPERATION,
                FeeItem.CalcVariable.QTY);
        assertThrows(BizException.class, () -> feeItemService.createFeeItem(
                TENANT, invertedTier, List.of(rule(List.of(tier("10", "5", "1")))), OPERATOR));
    }
}
