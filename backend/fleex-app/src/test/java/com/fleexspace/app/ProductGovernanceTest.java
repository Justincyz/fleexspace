package com.fleexspace.app;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.masterdata.service.ProductService;
import com.fleexspace.masterdata.service.WarehouseService;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * TC-WP02-006：产品尺寸/重量必填——缺失字段逐项点名报错，不整单静默失败（入库导入逐行报错依赖 WP-04）。
 * TC-WP02-004（部分）：驳回流——原因必填、OMS 侧可见口径（经产品查询回读）、驳回品不进可预报清单；
 * 用例中「OMS 自建 SKU 跨客户唯一」一条与规格 §4.2 及已核验的「SKU 客户内唯一」口径冲突，已上报总控，本类不按冲突口径实现。
 * TC-WP02-003：改 SKU 撞码回显被拒值；被库存引用的产品禁删、只能废弃（废弃后仍在列表、退出可预报口径）。
 * TC-WP02-005：组合产品主数据 + 展开数学；组合品自身不落库存行（按组件出入库的单据行为依赖 WP-04/05）。
 */
class ProductGovernanceTest extends AbstractIntegrationTest {

    @Autowired
    TenantService tenantService;
    @Autowired
    CustomerService customerService;
    @Autowired
    ProductService productService;
    @Autowired
    WarehouseService warehouseService;
    @Autowired
    InventoryService inventoryService;
    @Autowired
    InventoryRepository inventoryRepository;

    private static final AtomicInteger SEQ = new AtomicInteger();

    private record Fx(Long tid, Long exemptCustomerId, Long normalCustomerId) {
    }

    private Fx fixture() {
        int n = SEQ.incrementAndGet();
        Tenant t = tenantService.createTenant("T-PG-" + n, "产品租户" + n, "5PAE");
        Customer exempt = customerService.createCustomer(t.getId(), new CustomerService.CreateCustomerCommand(
                "免审客户", "公司", "US", "pg-admin-e-" + n, "Init#9kQ2x",
                "e@example.com", "13800013333", true, Set.of(), "c@example.com", "13800013333"), "op");
        Customer normal = customerService.createCustomer(t.getId(), new CustomerService.CreateCustomerCommand(
                "需审客户", "公司", "US", "pg-admin-n-" + n, "Init#9kQ2x",
                "n@example.com", "13800014444", false, Set.of(), "c@example.com", "13800014444"), "op");
        return new Fx(t.getId(), exempt.getId(), normal.getId());
    }

    private ProductService.CreateProductCommand cmd(String sku, BigDecimal l, BigDecimal w,
                                                    BigDecimal h, BigDecimal kg) {
        return new ProductService.CreateProductCommand(sku, "BAR-" + sku, "产品" + sku,
                l, w, h, kg, new BigDecimal("10"), "CN", "普通货");
    }

    private ProductService.CreateProductCommand fullCmd(String sku) {
        return cmd(sku, new BigDecimal("10"), new BigDecimal("8"), new BigDecimal("5"), new BigDecimal("0.5"));
    }

    // ------------------------------------------------------------- TC-WP02-006

    @Test
    void missingDimensions_areNamedIndividually() {
        Fx f = fixture();
        assertThatThrownBy(() -> productService.createProduct(f.tid(), f.exemptCustomerId(),
                cmd("PG-DIM-1", new BigDecimal("10"), new BigDecimal("8"), null, new BigDecimal("0.5")), "op"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("heightCm")
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> productService.createProduct(f.tid(), f.exemptCustomerId(),
                cmd("PG-DIM-2", null, new BigDecimal("8"), new BigDecimal("5"), null), "op"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("lengthCm")
                .hasMessageContaining("weightKg");
    }

    // ------------------------------------------------------------- TC-WP02-004

    @Test
    void rejectFlow_reasonRequired_visibleAndExcludedFromInboundList() {
        Fx f = fixture();
        Product p = productService.createProduct(f.tid(), f.normalCustomerId(), fullCmd("PG-REJ-1"), "op");
        assertThat(p.getStatus()).isEqualTo(Product.Status.PENDING_REVIEW);

        assertThatThrownBy(() -> productService.rejectProduct(f.tid(), p.getId(), "  ", "op"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("驳回原因不能为空")
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.VALIDATION_FAILED);

        Product rejected = productService.rejectProduct(f.tid(), p.getId(), "条码不清晰", "op");
        assertThat(rejected.getStatus()).isEqualTo(Product.Status.REJECTED);
        // 驳回原因落库可回读（OMS 侧可见口径的数据源）
        assertThat(productService.getProduct(f.tid(), p.getId()).getReviewReason()).isEqualTo("条码不清晰");
        // 驳回品不进可预报清单；已驳回不可再审核通过
        assertThat(productService.listApprovableForInbound(f.tid(), f.normalCustomerId())).isEmpty();
        assertThatThrownBy(() -> productService.approveProduct(f.tid(), p.getId(), "op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.ILLEGAL_STATE_TRANSITION);
    }

    // ------------------------------------------------------------- TC-WP02-003

    @Test
    void updateSkuCollision_echoesRejectedValue() {
        Fx f = fixture();
        productService.createProduct(f.tid(), f.exemptCustomerId(), fullCmd("PG-SKU-A"), "op");
        Product p2 = productService.createProduct(f.tid(), f.exemptCustomerId(), fullCmd("PG-SKU-B"), "op");
        assertThatThrownBy(() -> productService.updateProduct(f.tid(), p2.getId(), fullCmd("PG-SKU-A"), "op"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("PG-SKU-A")
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.DUPLICATE_CODE);
    }

    @Test
    void referencedProduct_cannotDelete_onlyRetire() {
        Fx f = fixture();
        int n = SEQ.incrementAndGet();
        Warehouse w = warehouseService.createWarehouse(f.tid(), "PGWH-" + n, "产品仓", "USD", "UTC", null, "op");
        Zone zone = warehouseService.createZone(f.tid(), w.getId(), "ZQ", Zone.ZoneType.POSITIVE, "op");
        Location loc = warehouseService.createLocation(f.tid(), zone.getId(), "KW", false, "op");
        Product stocked = productService.createProduct(f.tid(), f.exemptCustomerId(), fullCmd("PG-STK-1"), "op");
        inventoryService.putaway(f.tid(), new InventoryService.PutawayCommand(
                f.exemptCustomerId(), w.getId(), stocked.getId(), loc.getId(),
                LocalDate.now(), null, Inventory.Quality.POSITIVE, 5, "INBOUND", "IN-PG-" + n), "op");

        // 被库存引用 → 禁删
        assertThatThrownBy(() -> productService.deleteProduct(f.tid(), stocked.getId(), "op"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("仅可废弃")
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.VALIDATION_FAILED);
        // 废弃：仍在客户产品列表（历史不断链），但退出可预报口径
        productService.setRetired(f.tid(), stocked.getId(), true, "op");
        assertThat(productService.listByCustomer(f.tid(), f.exemptCustomerId()))
                .extracting(Product::getId).contains(stocked.getId());
        assertThat(productService.listApprovableForInbound(f.tid(), f.exemptCustomerId()))
                .extracting(Product::getId).doesNotContain(stocked.getId());

        // 未被引用的产品可物理删除
        Product free = productService.createProduct(f.tid(), f.exemptCustomerId(), fullCmd("PG-FREE-1"), "op");
        productService.deleteProduct(f.tid(), free.getId(), "op");
        assertThatThrownBy(() -> productService.getProduct(f.tid(), free.getId()))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.NOT_FOUND);
    }

    // ------------------------------------------------------------- TC-WP02-005

    @Test
    void comboProduct_expandsToComponents_andHoldsNoOwnStock() {
        Fx f = fixture();
        int n = SEQ.incrementAndGet();
        Warehouse w = warehouseService.createWarehouse(f.tid(), "PGWH2-" + n, "组合仓", "USD", "UTC", null, "op");
        Zone zone = warehouseService.createZone(f.tid(), w.getId(), "ZQ", Zone.ZoneType.POSITIVE, "op");
        Location loc = warehouseService.createLocation(f.tid(), zone.getId(), "KW", false, "op");
        Product c1 = productService.createProduct(f.tid(), f.exemptCustomerId(), fullCmd("PG-C1"), "op");
        Product c2 = productService.createProduct(f.tid(), f.exemptCustomerId(), fullCmd("PG-C2"), "op");
        inventoryService.putaway(f.tid(), new InventoryService.PutawayCommand(
                f.exemptCustomerId(), w.getId(), c1.getId(), loc.getId(),
                LocalDate.now(), null, Inventory.Quality.POSITIVE, 10, "INBOUND", "IN-PG2-" + n), "op");

        Product combo = productService.createComboProduct(f.tid(), f.exemptCustomerId(), fullCmd("PG-COMBO"),
                List.of(new ProductService.ComponentSpec(c1.getId(), 2),
                        new ProductService.ComponentSpec(c2.getId(), 3)), "op");
        assertThat(combo.getKind()).isEqualTo(Product.Kind.COMBO);

        // 展开数学：组合 ×4 → 组件 8 / 12；普通品展开为自身
        assertThat(productService.expand(f.tid(), combo.getId(), 4))
                .containsExactlyInAnyOrderEntriesOf(Map.of(c1.getId(), 8, c2.getId(), 12));
        assertThat(productService.expand(f.tid(), c1.getId(), 5))
                .containsExactlyInAnyOrderEntriesOf(Map.of(c1.getId(), 5));
        // 组合品自身不落库存行，组件才有
        assertThat(inventoryRepository.existsByTenantIdAndProductId(f.tid(), combo.getId())).isFalse();
        assertThat(inventoryRepository.existsByTenantIdAndProductId(f.tid(), c1.getId())).isTrue();
        // 组合不可嵌套
        assertThatThrownBy(() -> productService.createComboProduct(f.tid(), f.exemptCustomerId(),
                fullCmd("PG-COMBO2"),
                List.of(new ProductService.ComponentSpec(combo.getId(), 1)), "op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.VALIDATION_FAILED);
    }
}
