package com.fleexspace.inventory.service;

import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.OmsAccount;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * OMS 子账号数据口径（规格 §8.2 / 批次 S 实测 / TC-WP01-004）：
 * 仓库权限只收窄<b>数据口径</b>（在库总数等仓库维度指标），不影响
 * <b>产品主数据口径</b>（可用 SKU = 在册已审核产品数）与<b>客户级口径</b>（账号资产）；
 * 菜单由角色控制、与仓库权限无关（本服务不碰菜单）。
 */
@Service
public class OmsScopedStockService {

    private final InventoryRepository inventoryRepository;
    private final ProductRepository productRepository;
    private final LocationRepository locationRepository;
    private final CustomerService customerService;
    private final org.springframework.beans.factory.ObjectProvider<InTransitQtyPort> inTransitQtyPort;

    public OmsScopedStockService(InventoryRepository inventoryRepository,
                                 ProductRepository productRepository,
                                 LocationRepository locationRepository,
                                 CustomerService customerService,
                                 org.springframework.beans.factory.ObjectProvider<InTransitQtyPort> inTransitQtyPort) {
        this.inventoryRepository = inventoryRepository;
        this.productRepository = productRepository;
        this.locationRepository = locationRepository;
        this.customerService = customerService;
        this.inTransitQtyPort = inTransitQtyPort;
    }

    /**
     * 账号生效的仓库集合：客户可用仓为上限，子账号范围在此之内收窄。
     * 返回 null = 不限制（客户未配可用仓且账号范围为全部）。
     */
    public Set<Long> effectiveWarehouseIds(Long tenantId, OmsAccount account) {
        Customer customer = customerService.getCustomer(tenantId, account.getCustomerId());
        Set<Long> usable = customer.getUsableWarehouseIds();
        if (account.isWarehouseScopeAll()) {
            return usable == null || usable.isEmpty() ? null : new HashSet<>(usable);
        }
        Set<Long> scoped = new HashSet<>(account.getWarehouseIds());
        if (usable != null && !usable.isEmpty()) {
            scoped.retainAll(usable);
        }
        return scoped;
    }

    /** 在库总数（仓库维度口径）：按账号生效仓库集合汇总——收窄后只算范围内仓库。 */
    @Transactional(readOnly = true)
    public long stockTotalForAccount(Long tenantId, OmsAccount account) {
        Set<Long> effective = effectiveWarehouseIds(tenantId, account);
        if (effective == null) {
            return inventoryRepository.sumQtyTotalByCustomer(tenantId, account.getCustomerId());
        }
        if (effective.isEmpty()) {
            return 0L;
        }
        return inventoryRepository.sumQtyTotalByCustomerAndWarehouses(
                tenantId, account.getCustomerId(), effective);
    }


    /** OMS 首页库存卡汇总（TC-WP10-007 OMS 口径：在库含锁定 + 在途，合计明示口径差）。 */
    public record StockSummary(long stockInWarehouse, long stockInTransit, long stockTotalOmsCaliber) {
    }

    /**
     * 库存汇总（仓库维度口径）：在库与在途均按账号生效仓库集合汇总。
     * 在途以入库单据为源（D-53-01，规格 §6.1，经 {@link InTransitQtyPort}
     * 消费入库域口径），不再汇总无生产写入方的账本 qty_in_transit 列；
     * 未装配入库域时本部署内无入库单据、在途恒 0（模块隔离上下文）。
     */
    @Transactional(readOnly = true)
    public StockSummary stockSummaryForAccount(Long tenantId, OmsAccount account) {
        Set<Long> effective = effectiveWarehouseIds(tenantId, account);
        long inWarehouse;
        if (effective == null) {
            inWarehouse = inventoryRepository.sumQtyTotalByCustomer(tenantId, account.getCustomerId());
        } else if (effective.isEmpty()) {
            inWarehouse = 0L;
        } else {
            inWarehouse = inventoryRepository.sumQtyTotalByCustomerAndWarehouses(
                    tenantId, account.getCustomerId(), effective);
        }
        InTransitQtyPort port = inTransitQtyPort.getIfAvailable();
        long inTransit = port == null ? 0L
                : port.inTransitQtyForCustomer(tenantId, account.getCustomerId(), effective);
        return new StockSummary(inWarehouse, inTransit, inWarehouse + inTransit);
    }

    /**
     * OMS 逐产品全量库存行（契约缺口三面，frontend §103）：仓 × 产品粒度，
     * available/locked/total 为正品口径（total = available + locked，不含在途，
     * 与前端产品库存表同列义），defective* 为次品分列，inTransit 以入库单据为源
     * （D-53-01 同汇总口径）；只有在途、无账本行的产品亦出面（在库为 0、主库位 null）。
     * 主库位 = 该粒度存量（全质量 qty_total）最大的库位，同量取编码升序首个。
     * 仓库范围按账号生效集合收窄（TC-WP01-004）；warehouseId 指定范围外仓回空集不泄露。
     * 全零粒度（账本清零且无在途）不出面。按 warehouseId、sku、productId 升序。
     */
    public record ProductStockRow(Long warehouseId, Long productId, String sku, String productName,
                                  int availableQty, int lockedQty, int totalQty,
                                  int defectiveQty, int defectiveAvailableQty, int defectiveLockedQty,
                                  long inTransitQty, Long locationId, String locationCode) {
    }

    @Transactional(readOnly = true)
    public List<ProductStockRow> productStockRows(Long tenantId, OmsAccount account, Long warehouseId) {
        Set<Long> effective = effectiveWarehouseIds(tenantId, account);
        if (warehouseId != null) {
            if (effective != null && !effective.contains(warehouseId)) {
                return List.of();
            }
            effective = Set.of(warehouseId);
        }
        if (effective != null && effective.isEmpty()) {
            return List.of();
        }
        Map<InTransitQtyPort.WarehouseProduct, Acc> acc = new HashMap<>();
        for (Inventory row : inventoryRepository.findByTenantIdAndCustomerId(tenantId, account.getCustomerId())) {
            if (effective != null && !effective.contains(row.getWarehouseId())) {
                continue;
            }
            Acc a = acc.computeIfAbsent(new InTransitQtyPort.WarehouseProduct(
                    row.getWarehouseId(), row.getProductId()), k -> new Acc());
            if (row.getQuality() == Inventory.Quality.DEFECTIVE) {
                a.defectiveTotal += row.getQtyTotal();
                a.defectiveAvailable += row.getQtyAvailable();
                a.defectiveLocked += row.getQtyLocked();
            } else {
                a.positiveTotal += row.getQtyTotal();
                a.positiveAvailable += row.getQtyAvailable();
                a.positiveLocked += row.getQtyLocked();
            }
            a.qtyByLocation.merge(row.getLocationId(), row.getQtyTotal(), Integer::sum);
        }
        InTransitQtyPort port = inTransitQtyPort.getIfAvailable();
        if (port != null) {
            port.inTransitByWarehouseProduct(tenantId, account.getCustomerId(), effective)
                    .forEach((key, qty) -> acc.computeIfAbsent(key, k -> new Acc()).inTransit = qty);
        }
        Map<Long, Product> products = new HashMap<>();
        productRepository.findByTenantIdAndCustomerId(tenantId, account.getCustomerId())
                .forEach(p -> products.put(p.getId(), p));
        Map<Long, String> locationCodes = new HashMap<>();
        return acc.entrySet().stream()
                .filter(e -> e.getValue().positiveTotal > 0 || e.getValue().defectiveTotal > 0
                        || e.getValue().inTransit > 0)
                .map(e -> {
                    Acc a = e.getValue();
                    Product product = products.get(e.getKey().productId());
                    Long mainLocationId = a.qtyByLocation.entrySet().stream()
                            .filter(en -> en.getValue() > 0)
                            .max(Comparator.<Map.Entry<Long, Integer>>comparingInt(Map.Entry::getValue)
                                    .thenComparing(en -> locationCode(tenantId, en.getKey(), locationCodes),
                                            Comparator.nullsFirst(Comparator.reverseOrder())))
                            .map(Map.Entry::getKey)
                            .orElse(null);
                    return new ProductStockRow(e.getKey().warehouseId(), e.getKey().productId(),
                            product == null ? null : product.getSku(),
                            product == null ? null : product.getName(),
                            a.positiveAvailable, a.positiveLocked, a.positiveTotal,
                            a.defectiveTotal, a.defectiveAvailable, a.defectiveLocked,
                            a.inTransit, mainLocationId,
                            mainLocationId == null ? null
                                    : locationCode(tenantId, mainLocationId, locationCodes));
                })
                .sorted(Comparator.comparing(ProductStockRow::warehouseId)
                        .thenComparing(ProductStockRow::sku,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(ProductStockRow::productId))
                .toList();
    }

    private String locationCode(Long tenantId, Long locationId, Map<Long, String> cache) {
        return cache.computeIfAbsent(locationId, id -> locationRepository
                .findByTenantIdAndId(tenantId, id).map(Location::getCode).orElse(null));
    }

    private static final class Acc {
        int positiveTotal;
        int positiveAvailable;
        int positiveLocked;
        int defectiveTotal;
        int defectiveAvailable;
        int defectiveLocked;
        long inTransit;
        final Map<Long, Integer> qtyByLocation = new HashMap<>();
    }

    /**
     * 可用 SKU（产品主数据口径）：客户在册已审核产品数，与仓库范围无关（批次 S 定论）；
     * 退役不计（WP-10 盘点 #1，与 ProductService 可售口径同源）。
     */
    @Transactional(readOnly = true)
    public long approvedSkuCount(Long tenantId, Long customerId) {
        return productRepository.findByTenantIdAndCustomerId(tenantId, customerId).stream()
                .filter(p -> p.getStatus() == Product.Status.APPROVED && !p.isRetired())
                .count();
    }
}
