package com.fleexspace.inventory.service;

import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.OmsAccount;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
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
    private final CustomerService customerService;

    public OmsScopedStockService(InventoryRepository inventoryRepository,
                                 ProductRepository productRepository,
                                 CustomerService customerService) {
        this.inventoryRepository = inventoryRepository;
        this.productRepository = productRepository;
        this.customerService = customerService;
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

    /** 库存汇总（仓库维度口径）：在库与在途均按账号生效仓库集合汇总。 */
    @Transactional(readOnly = true)
    public StockSummary stockSummaryForAccount(Long tenantId, OmsAccount account) {
        Set<Long> effective = effectiveWarehouseIds(tenantId, account);
        long inWarehouse;
        long inTransit;
        if (effective == null) {
            inWarehouse = inventoryRepository.sumQtyTotalByCustomer(tenantId, account.getCustomerId());
            inTransit = inventoryRepository.sumQtyInTransitByCustomer(tenantId, account.getCustomerId());
        } else if (effective.isEmpty()) {
            inWarehouse = 0L;
            inTransit = 0L;
        } else {
            inWarehouse = inventoryRepository.sumQtyTotalByCustomerAndWarehouses(
                    tenantId, account.getCustomerId(), effective);
            inTransit = inventoryRepository.sumQtyInTransitByCustomerAndWarehouses(
                    tenantId, account.getCustomerId(), effective);
        }
        return new StockSummary(inWarehouse, inTransit, inWarehouse + inTransit);
    }

    /** 可用 SKU（产品主数据口径）：客户在册已审核产品数，与仓库范围无关（批次 S 定论）。 */
    @Transactional(readOnly = true)
    public long approvedSkuCount(Long tenantId, Long customerId) {
        return productRepository.findByTenantIdAndCustomerId(tenantId, customerId).stream()
                .filter(p -> p.getStatus() == Product.Status.APPROVED)
                .count();
    }
}
