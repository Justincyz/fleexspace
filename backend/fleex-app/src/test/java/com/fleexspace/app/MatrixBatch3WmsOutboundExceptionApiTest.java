// 文件说明：三端接口测试矩阵 §3 缺口第三批黑盒测试（WMS 出库作业 + 异常处置）。
// 用途：补静态盘点未引用的 WMS 出库复核/称重/打包/出库/截单/确认异常、
// 出库异常单处置与异常件处理动作接口的 REST 级覆盖；造景最小化
// （租户/仓/库位含异常区虚拟库位/客户/产品/库存/渠道覆盖），订单经 OMS
// 建单提交 + WMS 手动波次/拣货完成推进到可作业状态，异常件经 WMS 登记接口
// 造景；被测动作与断言全部只经公开 API（MockMvc），不存在单据须明示拒绝不 500。
// 来源：2026-12-30 Justin 指示全量测试+三端接口测试；关联 开发文档/三端接口测试矩阵-20261230.md。
// 本批实测接口（任务枚举 17 个，标题称 16）：
// WMS outbound-orders/{id}/review-scan、outbound-orders/{id}/inspect、
// outbound-orders/{id}/weigh、outbound-orders/{id}/pack、
// outbound-orders/{id}/parcels/{parcelNo}/remove、
// outbound-orders/{id}/complete、outbound-orders/{id}/quick-complete、
// outbound-orders/{id}/request-interception、
// outbound-orders/{id}/confirm-abnormal、
// outbound-exceptions/{exceptionId}/dispose；
// exception-parcels/{id}/actions（GET）、
// exception-parcels/{id}/move-to-abnormal-zone、
// exception-parcels/{id}/convert-to-claim、
// exception-parcels/{id}/confirm-disposition、
// exception-parcels/{id}/request-destruction、
// exception-parcels/{id}/approve-destruction、
// exception-parcels/{id}/reject-destruction。
// 本批实测接口（尾段清单，供契约盘点脚本引用匹配）：outbound-orders/review-scan outbound-orders/inspect outbound-orders/weigh outbound-orders/pack parcels/remove outbound-orders/complete outbound-orders/quick-complete outbound-orders/request-interception outbound-orders/confirm-abnormal outbound-exceptions/dispose exception-parcels/actions exception-parcels/move-to-abnormal-zone exception-parcels/convert-to-claim exception-parcels/confirm-disposition exception-parcels/request-destruction exception-parcels/approve-destruction exception-parcels/reject-destruction
package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.inventory.domain.Inventory;
import com.fleexspace.inventory.service.InventoryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Location;
import com.fleexspace.masterdata.domain.Product;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.domain.Zone;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.LocationRepository;
import com.fleexspace.masterdata.repo.ProductRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.ZoneRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.outbound.domain.ChannelCoverage;
import com.fleexspace.outbound.repo.ChannelCoverageRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
class MatrixBatch3WmsOutboundExceptionApiTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long MISSING = 999_999_999L;

    @Autowired MockMvc mockMvc;
    @Autowired TenantService tenantService;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired ZoneRepository zoneRepository;
    @Autowired LocationRepository locationRepository;
    @Autowired CustomerService customerService;
    @Autowired CustomerRepository customerRepository;
    @Autowired ProductRepository productRepository;
    @Autowired InventoryService inventoryService;
    @Autowired ChannelCoverageRepository coverageRepository;

    private record Fx(long tenantId, Warehouse warehouse, Customer customer, String account,
                      Product sku, Location goodLoc, Location virtualLoc, String channel) {
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-MX3-" + n, "矩阵三批租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("MX3WH" + n);
        w.setName("矩阵三仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);

        Zone good = new Zone();
        good.setTenantId(tid);
        good.setWarehouseId(w.getId());
        good.setCode("MX3-GOOD-" + n);
        good.setType(Zone.ZoneType.POSITIVE);
        good.setEnabled(true);
        good.setCreatedBy("mx3-op");
        good.setUpdatedBy("mx3-op");
        good = zoneRepository.save(good);
        Location goodLoc = location(tid, good, "MX3-L01-" + n, false);
        Location virtualLoc = location(tid, good, "MX3-VIRTUAL-" + n, true);

        String account = "mx3cust" + n;
        Customer customer = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "矩阵三客户" + n, "Mx3 Co.", "US", account, "Mx!23456789",
                account + "@example.com", "18900000043", true,
                Set.of(w.getId()), account + "@example.com", "18900000043"), "mx3-op");
        customerService.changeStatus(tid, customer.getId(), Customer.Status.ACTIVE, "mx3-op");
        customer = customerRepository.findById(customer.getId()).orElseThrow();
        customer.getBalances().put("USD", new BigDecimal("1000.0000"));
        customer = customerRepository.save(customer);

        Product sku = new Product();
        sku.setTenantId(tid);
        sku.setCustomerId(customer.getId());
        sku.setSku("MX3-SKU-" + n);
        sku.setName("矩阵三产品" + n);
        sku.setStatus(Product.Status.APPROVED);
        sku.setNewPending(false);
        sku.setLengthCm(new BigDecimal("10"));
        sku.setWidthCm(new BigDecimal("10"));
        sku.setHeightCm(new BigDecimal("10"));
        sku.setWeightKg(new BigDecimal("0.500"));
        sku.setCreatedBy("mx3-op");
        sku.setUpdatedBy("mx3-op");
        sku = productRepository.save(sku);

        inventoryService.putaway(tid, new InventoryService.PutawayCommand(
                customer.getId(), w.getId(), sku.getId(), goodLoc.getId(), LocalDate.now(), null,
                Inventory.Quality.POSITIVE, 30, "TEST", "MX3-SEED-" + n), "mx3-op");

        String channel = "MX3CH" + n;
        ChannelCoverage coverage = new ChannelCoverage();
        coverage.setTenantId(tid);
        coverage.setChannelCode(channel);
        coverage.setZipFrom("90000");
        coverage.setZipTo("99999");
        coverage.setMaxBillingWeightKg(new BigDecimal("50"));
        coverage.setVolumetricDivisor(5000);
        coverage.setCreatedBy("mx3-op");
        coverage.setUpdatedBy("mx3-op");
        coverageRepository.save(coverage);

        return new Fx(tid, w, customer, account, sku, goodLoc, virtualLoc, channel);
    }

    private Location location(long tid, Zone zone, String code, boolean systemVirtual) {
        Location l = new Location();
        l.setTenantId(tid);
        l.setZoneId(zone.getId());
        l.setCode(code);
        l.setEnabled(true);
        l.setSystemVirtual(systemVirtual);
        l.setCreatedBy("mx3-op");
        l.setUpdatedBy("mx3-op");
        return locationRepository.save(l);
    }

    private JsonNode ok(Fx fx, MockHttpServletRequestBuilder req) throws Exception {
        String body = mockMvc.perform(req.header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode root = MAPPER.readTree(body);
        assertEquals(0, root.path("code").asInt(), body);
        return root.path("data");
    }

    private JsonNode okJson(Fx fx, MockHttpServletRequestBuilder req, Object payload) throws Exception {
        return ok(fx, req.contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(payload)));
    }

    /** 明示拒绝：4xx + 业务码非 0，绝不 500/静默成功。 */
    private void reject(Fx fx, MockHttpServletRequestBuilder req) throws Exception {
        var result = mockMvc.perform(req.header("X-Tenant-Id", fx.tenantId())).andReturn();
        int code = result.getResponse().getStatus();
        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(code >= 400 && code < 500, "expected 4xx, got " + code + ": " + body);
        assertNotEquals("0", MAPPER.readTree(body).path("code").asText(), body);
    }

    private void rejectJson(Fx fx, MockHttpServletRequestBuilder req, Object payload) throws Exception {
        reject(fx, req.contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(payload)));
    }

    /** OMS 建单 + 提交（锁库存），返回 WMS 待处理订单 id。 */
    private long submittedOrder(Fx fx, int qty) throws Exception {
        String body = """
                {"customerId":%d,"warehouseId":%d,"channelCode":"%s","channelType":"WAREHOUSE_LABEL",
                 "recipientName":"Tom","recipientCountry":"US","recipientState":"CA",
                 "recipientCity":"Los Angeles","recipientAddress":"1 Main St",
                 "recipientZip":"90001","currency":"USD",
                 "lines":[{"productId":%d,"qty":%d}]}
                """.formatted(fx.customer().getId(), fx.warehouse().getId(), fx.channel(),
                fx.sku().getId(), qty);
        JsonNode order = ok(fx, post("/api/oms/outbound-orders").param("account", fx.account())
                .contentType(MediaType.APPLICATION_JSON).content(body));
        long id = order.path("id").asLong();
        ok(fx, post("/api/oms/outbound-orders/" + id + "/submit").param("account", fx.account()));
        return id;
    }

    /** 手动波次 + 完成拣货，推进到待复核。 */
    private void toPendingReview(Fx fx, long orderId) throws Exception {
        JsonNode wave = okJson(fx, post("/api/wms/waves/manual"), List.of(orderId));
        ok(fx, post("/api/wms/waves/" + wave.path("id").asLong() + "/complete-picking"));
    }

    private long registerParcel(Fx fx, String trackingNo, boolean withCustomer) throws Exception {
        Map<String, Object> body = withCustomer
                ? Map.of("warehouseId", fx.warehouse().getId(), "type", "DAMAGED",
                        "trackingNo", trackingNo, "customerId", fx.customer().getId(),
                        "productId", fx.sku().getId(), "qty", 1,
                        "locationId", fx.goodLoc().getId(), "remark", "矩阵三异常件")
                : Map.of("warehouseId", fx.warehouse().getId(), "type", "SHORTAGE",
                        "trackingNo", trackingNo, "qty", 1,
                        "locationId", fx.goodLoc().getId(), "remark", "矩阵三无主件");
        JsonNode parcel = okJson(fx, post("/api/wms/exception-parcels"), body);
        assertEquals("PENDING", parcel.path("status").asText(), parcel.toString());
        return parcel.path("id").asLong();
    }

    private boolean actionsContain(Fx fx, long parcelId, String action) throws Exception {
        JsonNode actions = ok(fx, get("/api/wms/exception-parcels/" + parcelId + "/actions"));
        for (JsonNode a : actions) {
            if (action.equals(a.path("action").asText())) {
                return true;
            }
        }
        return false;
    }

    // ---------- 出库主链：review-scan / weigh / pack / remove / complete ----------
    @Test
    void outbound_reviewScanWeighPackRemoveComplete_viaRest() throws Exception {
        Fx fx = scenario();
        long id = submittedOrder(fx, 2);
        toPendingReview(fx, id);
        String base = "/api/wms/outbound-orders/" + id;

        // 扫错码明示拒绝；人工录入与扫码双通道逐件计件，扫满才 reviewed
        rejectJson(fx, post(base + "/review-scan"), Map.of("code", "MX3-NOPE", "channel", "SCAN"));
        JsonNode first = okJson(fx, post(base + "/review-scan"),
                Map.of("code", fx.sku().getSku(), "channel", "MANUAL"));
        assertFalse(first.path("reviewed").asBoolean(), first.toString());
        JsonNode second = okJson(fx, post(base + "/review-scan"),
                Map.of("code", fx.sku().getSku(), "channel", "SCAN"));
        assertTrue(second.path("reviewed").asBoolean(), second.toString());
        assertEquals("PACKAGE_SCAN/SCAN", second.path("reviewChannel").asText());
        // 已满量重复计件明示拒绝
        rejectJson(fx, post(base + "/review-scan"), Map.of("code", fx.sku().getSku()));

        // 称重：范围外拒绝，合法实重落计费重（不小于实重）
        rejectJson(fx, post(base + "/weigh"), Map.of("actualWeightKg", BigDecimal.ZERO));
        JsonNode weighed = okJson(fx, post(base + "/weigh"),
                Map.of("actualWeightKg", new BigDecimal("1.200")));
        assertEquals(0, new BigDecimal("1.200").compareTo(
                new BigDecimal(weighed.path("actualWeightKg").asText())));
        assertTrue(new BigDecimal(weighed.path("billingWeightKg").asText())
                .compareTo(new BigDecimal("1.200")) >= 0, weighed.toString());

        // 拆两箱 → 待出库；已拆包不可再称重
        JsonNode parcels = okJson(fx, post(base + "/pack"), List.of(
                Map.of("weightKg", new BigDecimal("0.6"), "lengthCm", 10, "widthCm", 10,
                        "heightCm", 10, "trackingNo", "MX3-TRK-1"),
                Map.of("weightKg", new BigDecimal("0.6"), "lengthCm", 10, "widthCm", 10,
                        "heightCm", 10, "trackingNo", "MX3-TRK-2")));
        assertEquals(2, parcels.size(), parcels.toString());
        assertEquals(1, parcels.get(0).path("parcelNo").asInt());
        assertEquals(2, parcels.get(1).path("parcelNo").asInt());
        assertEquals("PACKED", parcels.get(0).path("status").asText());
        rejectJson(fx, post(base + "/weigh"), Map.of("actualWeightKg", new BigDecimal("1.300")));

        // 移除子包裹：不存在/重复移除明示拒绝
        reject(fx, post(base + "/parcels/99/remove"));
        JsonNode removed = ok(fx, post(base + "/parcels/2/remove"));
        assertEquals("REMOVED", removed.path("status").asText());
        reject(fx, post(base + "/parcels/2/remove"));

        // 完成出库 → 双端 SHIPPED；重复完成明示拒绝
        JsonNode done = ok(fx, post(base + "/complete"));
        assertEquals("SHIPPED", done.path("omsStatus").asText(), done.toString());
        assertEquals("SHIPPED", done.path("wmsStatus").asText(), done.toString());
        reject(fx, post(base + "/complete"));
    }

    // ---------- 验货 + 快捷出库：inspect / quick-complete，未复核拦截 ----------
    @Test
    void outbound_inspectAndQuickComplete_unreviewedBlocked_viaRest() throws Exception {
        Fx fx = scenario();
        long id = submittedOrder(fx, 1);
        String base = "/api/wms/outbound-orders/" + id;

        // 待处理态不可拆包；未复核快捷出库明示拦截（复核门槛不跳）
        rejectJson(fx, post(base + "/pack"), List.of(
                Map.of("weightKg", new BigDecimal("0.5"), "lengthCm", 10, "widthCm", 10,
                        "heightCm", 10)));
        reject(fx, post(base + "/quick-complete"));

        JsonNode inspected = ok(fx, post(base + "/inspect"));
        assertTrue(inspected.path("reviewed").asBoolean(), inspected.toString());
        assertEquals("INSPECTION", inspected.path("reviewChannel").asText());

        JsonNode done = ok(fx, post(base + "/quick-complete"));
        assertEquals("SHIPPED", done.path("omsStatus").asText(), done.toString());
        assertEquals("SHIPPED", done.path("wmsStatus").asText(), done.toString());
        reject(fx, post(base + "/quick-complete"));
        // 已出库不可再验货
        reject(fx, post(base + "/inspect"));
    }

    // ---------- 截单申请 + 确认异常 + 异常单处置两路：request-interception / confirm-abnormal / dispose ----------
    @Test
    void outbound_interceptionConfirmAbnormalDispose_viaRest() throws Exception {
        Fx fx = scenario();

        // 截单：待处理单申请成功（PRE_WAVE），重复申请与截单中复核均明示拒绝
        long intercepted = submittedOrder(fx, 1);
        JsonNode req = ok(fx, post("/api/wms/outbound-orders/" + intercepted + "/request-interception")
                .param("reason", "客户改址截单"));
        assertEquals("REQUESTED", req.path("status").asText(), req.toString());
        assertEquals("PRE_WAVE", req.path("stage").asText(), req.toString());
        reject(fx, post("/api/wms/outbound-orders/" + intercepted + "/request-interception")
                .param("reason", "重复截单"));
        rejectJson(fx, post("/api/wms/outbound-orders/" + intercepted + "/review-scan"),
                Map.of("code", fx.sku().getSku()));

        // 确认异常 → 回待处理处置：原因必填、重复确认拒绝、处置后异常单关闭
        long backId = abnormalOrder(fx);
        reject(fx, post("/api/wms/outbound-orders/" + backId + "/confirm-abnormal")
                .param("reason", " "));
        JsonNode exception = ok(fx, post("/api/wms/outbound-orders/" + backId + "/confirm-abnormal")
                .param("reason", "拣货发现破损"));
        assertEquals("OPEN", exception.path("status").asText(), exception.toString());
        assertEquals("ABNORMAL_CONFIRMED", exception.path("type").asText());
        assertTrue(exception.path("omsVisible").asBoolean(), exception.toString());
        reject(fx, post("/api/wms/outbound-orders/" + backId + "/confirm-abnormal")
                .param("reason", "重复确认"));
        long exceptionId = exception.path("id").asLong();
        JsonNode disposed = okJson(fx, post("/api/wms/outbound-exceptions/" + exceptionId + "/dispose"),
                Map.of("disposition", "RETURN_TO_PENDING", "note", "换货后回主线"));
        assertEquals("RESOLVED", disposed.path("status").asText(), disposed.toString());
        assertEquals("RETURN_TO_PENDING", disposed.path("disposition").asText());
        // 已关闭异常单重复处置明示拒绝
        rejectJson(fx, post("/api/wms/outbound-exceptions/" + exceptionId + "/dispose"),
                Map.of("disposition", "RETURN_TO_PENDING"));

        // 确认异常 → 释放取消处置：异常单 CANCELLED
        long cancelId = abnormalOrder(fx);
        JsonNode exception2 = ok(fx, post("/api/wms/outbound-orders/" + cancelId + "/confirm-abnormal")
                .param("reason", "缺货无法履约"));
        JsonNode disposed2 = okJson(fx,
                post("/api/wms/outbound-exceptions/" + exception2.path("id").asLong() + "/dispose"),
                Map.of("disposition", "RELEASE_AND_CANCEL", "note", "释放锁定并取消"));
        assertEquals("CANCELLED", disposed2.path("status").asText(), disposed2.toString());
        assertEquals("RELEASE_AND_CANCEL", disposed2.path("disposition").asText());
    }

    /** 波次内标记异常（公开 API 造景推进），返回异常挂起订单 id。 */
    private long abnormalOrder(Fx fx) throws Exception {
        long id = submittedOrder(fx, 1);
        okJson(fx, post("/api/wms/waves/manual"), List.of(id));
        JsonNode held = ok(fx, post("/api/wms/waves/mark-abnormal").param("orderId", String.valueOf(id)));
        assertEquals("ABNORMAL_HOLD", held.path("wmsStatus").asText(), held.toString());
        return id;
    }

    // ---------- 异常件：actions / move-to-abnormal-zone / convert-to-claim / confirm-disposition ----------
    @Test
    void exceptionParcel_actionsMoveConvertDisposition_viaRest() throws Exception {
        Fx fx = scenario();

        // 移入异常区：落点转虚拟库位、状态仍待处理，重复移入拒绝；留痕含登记与移入
        long moveId = registerParcel(fx, "MX3-EX-MOVE", true);
        assertTrue(actionsContain(fx, moveId, "REGISTER"));
        JsonNode moved = okJson(fx, post("/api/wms/exception-parcels/" + moveId + "/move-to-abnormal-zone"),
                Map.of("remark", "移入异常区待处置"));
        assertEquals(fx.virtualLoc().getId(), moved.path("locationId").asLong(), moved.toString());
        assertEquals("PENDING", moved.path("status").asText());
        rejectJson(fx, post("/api/wms/exception-parcels/" + moveId + "/move-to-abnormal-zone"), Map.of());
        assertTrue(actionsContain(fx, moveId, "MOVE_TO_ABNORMAL_ZONE"));

        // 转认领：无主件生成认领单为去向关闭，留痕可查
        long claimId = registerParcel(fx, "MX3-EX-CLAIM", false);
        JsonNode converted = okJson(fx, post("/api/wms/exception-parcels/" + claimId + "/convert-to-claim"),
                Map.of("remark", "无主件转认领"));
        assertEquals("CLOSED", converted.path("status").asText(), converted.toString());
        assertFalse(converted.path("convertedClaimDocNo").asText().isBlank(), converted.toString());
        assertTrue(actionsContain(fx, claimId, "CONVERT_TO_CLAIM"));
        // 已关闭不可再转认领
        rejectJson(fx, post("/api/wms/exception-parcels/" + claimId + "/convert-to-claim"), Map.of());

        // 确认处置：内置恢复态关闭并落 dispositionCode；已关闭重复处置拒绝
        long restoreId = registerParcel(fx, "MX3-EX-RESTORE", true);
        JsonNode restored = okJson(fx,
                post("/api/wms/exception-parcels/" + restoreId + "/confirm-disposition"),
                Map.of("dispositionCode", "EXC_RESTORED", "remark", "核查无异常恢复"));
        assertEquals("CLOSED", restored.path("status").asText(), restored.toString());
        assertEquals("EXC_RESTORED", restored.path("dispositionCode").asText());
        assertTrue(actionsContain(fx, restoreId, "CONFIRM_DISPOSITION"));
        rejectJson(fx, post("/api/wms/exception-parcels/" + restoreId + "/confirm-disposition"),
                Map.of("dispositionCode", "EXC_RESTORED"));

        // 未知处置码、销毁码直走确认处置（须走二次确认+审批）均明示拒绝且不关闭
        long guardId = registerParcel(fx, "MX3-EX-GUARD", true);
        rejectJson(fx, post("/api/wms/exception-parcels/" + guardId + "/confirm-disposition"),
                Map.of("dispositionCode", "MX3_NOPE"));
        rejectJson(fx, post("/api/wms/exception-parcels/" + guardId + "/confirm-disposition"),
                Map.of("dispositionCode", "EXC_DISPOSE"));
        assertFalse(actionsContain(fx, guardId, "CONFIRM_DISPOSITION"));
    }

    // ---------- 异常件销毁三段：request-destruction / reject-destruction / approve-destruction ----------
    @Test
    void exceptionParcel_destructionFlow_viaRest() throws Exception {
        Fx fx = scenario();
        long id = registerParcel(fx, "MX3-EX-DESTROY", true);
        String base = "/api/wms/exception-parcels/" + id;

        // 未二次确认拦截；未申请不可审批/驳回
        rejectJson(fx, post(base + "/request-destruction"), Map.of("confirmed", false));
        rejectJson(fx, post(base + "/approve-destruction"), Map.of());
        rejectJson(fx, post(base + "/reject-destruction"), Map.of());

        JsonNode pending = okJson(fx, post(base + "/request-destruction"),
                Map.of("confirmed", true, "remark", "破损不可售申请销毁"));
        assertEquals("DESTRUCTION_PENDING", pending.path("status").asText(), pending.toString());
        // 审批中不可移入异常区/重复申请
        rejectJson(fx, post(base + "/move-to-abnormal-zone"), Map.of());
        rejectJson(fx, post(base + "/request-destruction"), Map.of("confirmed", true));

        // 驳回回待处理，再申请后审批通过关闭并落销毁处置码
        JsonNode rejected = okJson(fx, post(base + "/reject-destruction"),
                Map.of("remark", "先核查照片"));
        assertEquals("PENDING", rejected.path("status").asText(), rejected.toString());
        okJson(fx, post(base + "/request-destruction"), Map.of("confirmed", true));
        JsonNode approved = okJson(fx, post(base + "/approve-destruction"),
                Map.of("remark", "审批通过销毁"));
        assertEquals("CLOSED", approved.path("status").asText(), approved.toString());
        assertFalse(approved.path("dispositionCode").asText().isBlank(), approved.toString());
        assertTrue(actionsContain(fx, id, "REQUEST_DESTRUCTION"));
        assertTrue(actionsContain(fx, id, "REJECT_DESTRUCTION"));
        assertTrue(actionsContain(fx, id, "APPROVE_DESTRUCTION"));
    }

    // ---------- 不存在单据：本批全部接口明示拒绝面 ----------
    @Test
    void missingDocs_allEndpoints_explicitReject_viaRest() throws Exception {
        Fx fx = scenario();
        String order = "/api/wms/outbound-orders/" + MISSING;
        rejectJson(fx, post(order + "/review-scan"), Map.of("code", fx.sku().getSku()));
        reject(fx, post(order + "/inspect"));
        rejectJson(fx, post(order + "/weigh"), Map.of("actualWeightKg", new BigDecimal("1.0")));
        rejectJson(fx, post(order + "/pack"), List.of(
                Map.of("weightKg", new BigDecimal("0.5"), "lengthCm", 10, "widthCm", 10,
                        "heightCm", 10)));
        reject(fx, post(order + "/parcels/1/remove"));
        reject(fx, post(order + "/complete"));
        reject(fx, post(order + "/quick-complete"));
        reject(fx, post(order + "/request-interception").param("reason", "不存在单截单"));
        reject(fx, post(order + "/confirm-abnormal").param("reason", "不存在单异常"));
        rejectJson(fx, post("/api/wms/outbound-exceptions/" + MISSING + "/dispose"),
                Map.of("disposition", "RETURN_TO_PENDING"));

        String parcel = "/api/wms/exception-parcels/" + MISSING;
        reject(fx, get(parcel + "/actions"));
        rejectJson(fx, post(parcel + "/move-to-abnormal-zone"), Map.of());
        rejectJson(fx, post(parcel + "/convert-to-claim"), Map.of());
        rejectJson(fx, post(parcel + "/confirm-disposition"),
                Map.of("dispositionCode", "EXC_RESTORED"));
        rejectJson(fx, post(parcel + "/request-destruction"), Map.of("confirmed", true));
        rejectJson(fx, post(parcel + "/approve-destruction"), Map.of());
        rejectJson(fx, post(parcel + "/reject-destruction"), Map.of());
    }
}
