package com.fleexspace.api.omp;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.CustomerService;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;

/** OMP：客户管理（WP-02）——创建（系统生成代码 + 管理员账号）、状态流转、列表。 */
@RestController
@RequestMapping("/api/omp/customers")
public class CustomerController {

    private final CustomerService customerService;

    public CustomerController(CustomerService customerService) {
        this.customerService = customerService;
    }

    public record CreateCustomerRequest(@NotBlank String name, String company, String country,
                                        @NotBlank String adminAccount, @NotBlank String adminPassword,
                                        String adminEmail, String adminPhone,
                                        boolean productReviewExempt, Set<Long> usableWarehouseIds,
                                        String contactEmail, String contactPhone) {
    }

    public record ChangeStatusRequest(Customer.Status target) {
    }

    @PostMapping
    public ApiResponse<Customer> create(@RequestHeader("X-Tenant-Id") Long tenantId,
                                        @RequestBody CreateCustomerRequest req) {
        CustomerService.CreateCustomerCommand cmd = new CustomerService.CreateCustomerCommand(
                req.name(), req.company(), req.country(), req.adminAccount(), req.adminPassword(),
                req.adminEmail(), req.adminPhone(), req.productReviewExempt(),
                req.usableWarehouseIds(), req.contactEmail(), req.contactPhone());
        return ApiResponse.ok(customerService.createCustomer(tenantId, cmd, "omp-admin"));
    }

    @PostMapping("/{id}/status")
    public ApiResponse<Customer> changeStatus(@RequestHeader("X-Tenant-Id") Long tenantId,
                                              @PathVariable Long id,
                                              @RequestBody ChangeStatusRequest req) {
        return ApiResponse.ok(customerService.changeStatus(tenantId, id, req.target(), "omp-admin"));
    }

    @GetMapping
    public ApiResponse<List<Customer>> list(@RequestHeader("X-Tenant-Id") Long tenantId) {
        return ApiResponse.ok(customerService.listCustomers(tenantId));
    }

    @GetMapping("/{id}")
    public ApiResponse<Customer> get(@RequestHeader("X-Tenant-Id") Long tenantId, @PathVariable Long id) {
        return ApiResponse.ok(customerService.getCustomer(tenantId, id));
    }
}
