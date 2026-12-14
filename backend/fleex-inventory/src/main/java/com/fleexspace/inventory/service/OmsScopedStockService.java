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
    private final org.springframework.beans.factory.ObjectProvider<InTransitQtyPort> inTransitQtyPort;

    public OmsScopedStockService(InventoryRepository inventoryRepository,
                                 ProductRepository productRepository,
                                 CustomerService customerService,
                                 org.springframework.beans.factory.ObjectProvider<InTransitQtyPort> inTransitQtyPort) {
        this.inventoryRepository = inventoryRepository;
        this.productRepository = productRepository;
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
