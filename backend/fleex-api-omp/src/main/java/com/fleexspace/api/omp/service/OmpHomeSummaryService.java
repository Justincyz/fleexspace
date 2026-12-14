package com.fleexspace.api.omp.service;

import com.fleexspace.inventory.repo.InventoryRepository;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import com.fleexspace.platform.domain.Employee;
import com.fleexspace.platform.repo.EmployeeRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * OMP 首页汇总读面（WP-10 盘点 #2/#3/#4，规格 §6.1/§9.2）。
 *
 * <p>范围口径单点：OMP 无仓库切换壳（总控 2026-12-10 裁定，仓库为筛选维度），
 * 首页四卡与库存两值一律<b>全租户</b>汇总，响应 {@code scope=ALL_TENANT} 明示，
 * 前端卡上标注范围。口径名随响应下发，与 OMS 同名不同义分开命名：
 * 可用 SKU = 有可用库存的 SKU 数（OMS 为已审核在册产品数）；
 * 在库总数 = 在库（可用+锁定，含次品），不含在途（OMS 含在途）。
 * 客户总数不含软删；待审核产品按产品状态单点计数（免审客户创建即已审核，
 * 不产生待审核行）。
 */
@Service
public class OmpHomeSummaryService {

    public record HomeSummary(
            String scope,
            long customerTotal, long customerActive, long customerPending, long customerDisabled,
            long warehouseTotal, long warehouseEnabled,
            long zoneTotal, long zoneEnabled,
            long locationTotal, long locationEnabled,
            long pendingReviewProductCount,
            long employeeTotal, long employeeEnabled,
            long availableSkuCount, String availableSkuCaliber,
            long stockInWarehouseTotal, String stockInWarehouseCaliber) {
    }

    private final CustomerRepository customerRepository;
    private final WarehouseRepository warehouseRepository;
    private final ZoneRepository zoneRepository;
    private final LocationRepository locationRepository;
    private final ProductRepository productRepository;
    private final EmployeeRepository employeeRepository;
    private final InventoryRepository inventoryRepository;

    public OmpHomeSummaryService(CustomerRepository customerRepository,
                                 WarehouseRepository warehouseRepository,
                                 ZoneRepository zoneRepository,
                                 LocationRepository locationRepository,
                                 ProductRepository productRepository,
                                 EmployeeRepository employeeRepository,
                                 InventoryRepository inventoryRepository) {
        this.customerRepository = customerRepository;
        this.warehouseRepository = warehouseRepository;
        this.zoneRepository = zoneRepository;
        this.locationRepository = locationRepository;
        this.productRepository = productRepository;
        this.employeeRepository = employeeRepository;
        this.inventoryRepository = inventoryRepository;
    }

    @Transactional(readOnly = true)
    public HomeSummary summary(Long tenantId) {
        return new HomeSummary(
                "ALL_TENANT",
                customerRepository.countByTenantIdAndDeletedFalse(tenantId),
                customerRepository.countByTenantIdAndDeletedFalseAndStatus(tenantId, Customer.Status.ACTIVE),
                customerRepository.countByTenantIdAndDeletedFalseAndStatus(tenantId, Customer.Status.PENDING_ACTIVATION),
                customerRepository.countByTenantIdAndDeletedFalseAndStatus(tenantId, Customer.Status.DISABLED),
                warehouseRepository.countByTenantId(tenantId),
                warehouseRepository.countByTenantIdAndEnabledTrue(tenantId),
                zoneRepository.countByTenantId(tenantId),
                zoneRepository.countByTenantIdAndEnabledTrue(tenantId),
                locationRepository.countByTenantId(tenantId),
                locationRepository.countByTenantIdAndEnabledTrue(tenantId),
                productRepository.countByTenantIdAndStatus(tenantId, Product.Status.PENDING_REVIEW),
                employeeRepository.countByTenantId(tenantId),
                employeeRepository.countByTenantIdAndStatus(tenantId, Employee.Status.ENABLED),
                inventoryRepository.productIdsWithAvailableStock(tenantId, null).size(),
                "有可用库存的SKU数（全租户）",
                inventoryRepository.sumQtyTotal(tenantId, null),
                "在库总数（不含在途，全租户）");
    }
}
