package com.fleexspace.platform.service;

import com.fleexspace.platform.domain.Employee;
import org.springframework.stereotype.Service;

import java.util.Set;

/**
 * 员工数据范围判定（规格 §8.2 / TC-WP01-002）：三维独立生效、互不串扰。
 *
 * <ul>
 *   <li>WMS 可见仓与 OMP 可见仓是两套独立集合：判定某端可见仓只查该端维度，
 *       同一员工两端可见仓集合可以不同（复核 F10）。</li>
 *   <li>可见客户维度只用于客户数据（如 OMP 客户列表、报表），
 *       <b>不参与 WMS 作业端判定</b>：领星原行为口径含糊，复刻定死——
 *       WMS 作业只看 WMS 可见仓，不得被「可见客户」范围误挡。</li>
 *   <li>某维集合为空 = 该维不限制（全部可见）；非空 = 仅集合内可见。</li>
 * </ul>
 */
@Service
public class EmployeeDataScopeService {

    public enum End { OMP, WMS }

    /** 某端是否可见指定仓库：只查该端自己的仓库维度。 */
    public boolean canAccessWarehouse(Employee employee, End end, Long warehouseId) {
        Set<Long> scope = end == End.WMS
                ? employee.getWmsVisibleWarehouseIds()
                : employee.getOmpVisibleWarehouseIds();
        return scope == null || scope.isEmpty() || scope.contains(warehouseId);
    }

    /** 是否可见指定客户：只查可见客户维度。 */
    public boolean canAccessCustomer(Employee employee, Long customerId) {
        Set<Long> scope = employee.getVisibleCustomerIds();
        return scope == null || scope.isEmpty() || scope.contains(customerId);
    }

    /**
     * WMS 作业放行判定：只看 WMS 可见仓，签名上就不接受客户参数——
     * 从结构上保证「可见客户」范围永远挡不住仓库作业（TC-WP01-002 关键 corner）。
     */
    public boolean canDoWmsWork(Employee employee, Long warehouseId) {
        return canAccessWarehouse(employee, End.WMS, warehouseId);
    }
}
