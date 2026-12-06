package com.fleexspace.api.wms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.CustomerService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** WMS：客户筛选（实测口径）——默认隐藏停用客户，includeDisabled=true 才展示。 */
@RestController
@RequestMapping("/api/wms/customers")
public class WmsCustomerController {

    private final CustomerService customerService;

    public WmsCustomerController(CustomerService customerService) {
        this.customerService = customerService;
    }

    @GetMapping
    public ApiResponse<List<Customer>> list(@RequestHeader("X-Tenant-Id") Long tenantId,
                                            @RequestParam(defaultValue = "false") boolean includeDisabled) {
        return ApiResponse.ok(customerService.listForWms(tenantId, includeDisabled));
    }
}
