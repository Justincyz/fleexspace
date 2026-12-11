package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * OMS 出库多行建单·REST 面（多行建单包，契约 OMS v1.0.23；backend/README §69）：
 * 建单请求 lines 为行数组——多行建单成功且详情逐行回读；同单同 SKU 重复行回
 * 400 VALIDATION_FAILED 并明示合并提示（不静默合并改数量，保守口径待总控裁定）；
 * 101 行回 400（BV @Size 上限 100 行中文文案，服务层同口径纵深拦截）。
 */
@AutoConfigureMockMvc
class OmsOutboundMultiLineEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "ml-op";

    @Autowired
    MockMvc mockMvc;
    @Autowired
    ObjectMapper objectMapper;
    @Autowired
    TenantService tenantService;
    @Autowired
    WarehouseRepository warehouseRepository;
    @Autowired
    CustomerService customerService;
    @Autowired
    ProductRepository productRepository;

    private record Fx(long tenantId, long warehouseId, Customer customer, Product skuA, Product skuB) {
    }

    private Product newProduct(long tid, long customerId, String sku) {
        Product p = new Product();
        p.setTenantId(tid);
        p.setCustomerId(customerId);
        p.setSku(sku);
        p.setName(sku + "产品");
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        return productRepository.save(p);
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-ML-" + n, "多行租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("MLWH" + n);
        w.setName("多行仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        String account = "mlcust" + n;
        Customer customer = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "多行客户" + n, "ML Co.", "US", account, "Ml!234567",
                account + "@example.com", "18900000021", true,
                Set.of(w.getId()), account + "@example.com", "18900000021"), OP);
        customerService.changeStatus(tid, customer.getId(), Customer.Status.ACTIVE, OP);
        return new Fx(tid, w.getId(), customer,
                newProduct(tid, customer.getId(), "ML-SKU-A-" + n),
                newProduct(tid, customer.getId(), "ML-SKU-B-" + n));
    }

    private String body(Fx fx, String linesJson) {
        return """
                {"customerId":%d,"warehouseId":%d,"channelCode":"USPS","channelType":"WAREHOUSE_LABEL",
                 "recipientName":"Tom","recipientCountry":"US","recipientState":"CA","recipientCity":"Los Angeles",
                 "recipientAddress":"1 Main St","recipientZip":"90001","currency":"USD",
                 "lines":%s}
                """.formatted(fx.customer().getId(), fx.warehouseId(), linesJson);
    }

    @Test
    void createMultiLine_thenDetailReturnsAllLines() throws Exception {
        Fx fx = scenario();
        String lines = "[{\"productId\":%d,\"qty\":2},{\"productId\":%d,\"qty\":3}]"
                .formatted(fx.skuA().getId(), fx.skuB().getId());
        String resp = mockMvc.perform(post("/api/oms/outbound-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(fx, lines)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        long orderId = objectMapper.readTree(resp).path("data").path("id").asLong();

        String detail = mockMvc.perform(get("/api/oms/outbound-orders/" + orderId)
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode linesNode = objectMapper.readTree(detail).path("data").path("lines");
        assertEquals(2, linesNode.size());
        assertEquals(fx.skuA().getSku(), linesNode.get(0).path("sku").asText());
        assertEquals(2, linesNode.get(0).path("requestedQty").asInt());
        assertEquals(fx.skuB().getSku(), linesNode.get(1).path("sku").asText());
        assertEquals(3, linesNode.get(1).path("requestedQty").asInt());
    }

    @Test
    void createDuplicateSkuLines_rejected400WithMergeHint() throws Exception {
        Fx fx = scenario();
        String lines = "[{\"productId\":%d,\"qty\":1},{\"productId\":%d,\"qty\":2}]"
                .formatted(fx.skuA().getId(), fx.skuA().getId());
        mockMvc.perform(post("/api/oms/outbound-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(fx, lines)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value(containsString("只能出现一行")))
                .andExpect(jsonPath("$.message").value(containsString("合并")));
    }

    @Test
    void create101Lines_rejected400BySizeLimit() throws Exception {
        Fx fx = scenario();
        String lines = IntStream.rangeClosed(1, 101)
                .mapToObj(i -> newProduct(fx.tenantId(), fx.customer().getId(), "ML-BULK-" + i))
                .map(p -> "{\"productId\":" + p.getId() + ",\"qty\":1}")
                .collect(Collectors.joining(",", "[", "]"));
        mockMvc.perform(post("/api/oms/outbound-orders")
                        .header("X-Tenant-Id", fx.tenantId())
                        .param("account", fx.customer().getAdminAccount())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(fx, lines)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("出库单明细行数不能超过 100 行")));
    }
}
