package com.fleexspace.app;

import com.fleexspace.billing.freight.domain.FreightBand;
import com.fleexspace.billing.freight.domain.WeightUnit;
import com.fleexspace.billing.freight.service.BandImportService;
import com.fleexspace.billing.freight.service.FreightService;
import com.fleexspace.billing.freight.service.FreightTemplateService;
import com.fleexspace.billing.freight.service.ZoneSchemeService;
import com.fleexspace.integration.canonical.IntegrationCanonical;
import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.service.IntegrationConnectionService;
import com.fleexspace.integration.service.OrderPoolService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.platform.repo.AuditLogRepository;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 深挖四十八轮（§149 登记销项两项）：① 入站字段长度毒单——推单字段超列长
 * （externalOrderNo>128/recipientAddress>256 等）此前结构校验不查长度，落库撞
 * 列长整事务 500、ERP 重推反复毒单；现结构校验明示 REJECTED 回执+异常落点。
 * ② 计价配置审计缺口——分区方案保存/段表导入/物流费分区行替换/模板同步
 * 四处整表替换零审计，谁改的计价配置查不到。TDD 先红后绿。
 */
class DeepSweep48Test extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "d48-op";

    @Autowired TenantService tenantService;
    @Autowired CustomerRepository customerRepository;
    @Autowired WarehouseRepository warehouseRepository;
    @Autowired IntegrationConnectionService connectionService;
    @Autowired OrderPoolService poolService;
    @Autowired ZoneSchemeService zoneSchemeService;
    @Autowired BandImportService bandImportService;
    @Autowired FreightService freightService;
    @Autowired FreightTemplateService freightTemplateService;
    @Autowired AuditLogRepository auditLogRepository;

    @Test
    void oversizedInboundFields_rejectedReceiptNotPoison500() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D48-" + n, "深挖四十八租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("D48WH" + n);
        w.setName("仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        Customer c = new Customer();
        c.setTenantId(tid);
        c.setCode("5PAE9" + String.format("%02d", n));
        c.setName("池客户" + n);
        c.setAdminAccount("d48pool" + n);
        c.setStatus(Customer.Status.ACTIVE);
        c = customerRepository.save(c);
        IntegrationConnection conn = connectionService.create(tid,
                new IntegrationConnectionService.CreateConnectionCommand(c.getId(),
                        "ERP-D48", IntegrationCanonical.Environment.PRODUCTION,
                        List.of(w.getId()), false, null, null), OP);
        connectionService.approve(tid, conn.getId(), OP);
        conn = connectionService.get(tid, conn.getId());

        // externalOrderNo 200 字符超列长 128：须 REJECTED 回执而非落库 500
        var longNo = poolService.push(conn, new OrderPoolService.PushOrderCommand(
                "X".repeat(200), "ID-LONG", null, null, w.getCode(), "USPS",
                "Buyer", "US", "CA", "LA", "1 Main", "90001",
                new BigDecimal("9.99"), "USD",
                List.of(new OrderPoolService.PushLine("SKU-D48", 1, "Widget",
                        null, null, null, null, new BigDecimal("9.99"))),
                null, Map.of()), "body-long");
        assertEquals("REJECTED", longNo.outcome(), longNo.errors().toString());
        assertTrue(longNo.errors().stream().anyMatch(e -> e.contains("externalOrderNo")),
                longNo.errors().toString());

        // recipientAddress 300 字符超列长 256：同口径明示拒绝
        var longAddr = poolService.push(conn, new OrderPoolService.PushOrderCommand(
                "EXT-D48-ADDR", "ID-ADDR", null, null, w.getCode(), "USPS",
                "Buyer", "US", "CA", "LA", "A".repeat(300), "90001",
                new BigDecimal("9.99"), "USD",
                List.of(new OrderPoolService.PushLine("SKU-D48", 1, "Widget",
                        null, null, null, null, new BigDecimal("9.99"))),
                null, Map.of()), "body-addr");
        assertEquals("REJECTED", longAddr.outcome(), longAddr.errors().toString());
        assertTrue(longAddr.errors().stream().anyMatch(e -> e.contains("recipientAddress")),
                longAddr.errors().toString());
    }

    @Test
    void pricingConfigReplacements_writeAudit() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D48B-" + n, "深挖四十八计价租户" + n, "5PAE").getId();

        var scheme = zoneSchemeService.saveScheme(tid, null, "D48分区" + n, "US",
                List.of(new ZoneSchemeService.RowInput("Z1", "90000", "99999",
                        com.fleexspace.billing.freight.domain.ZoneMatchType.RANGE, null)), OP);
        assertEquals(1, auditLogRepository
                .findByTenantIdAndActionOrderByCreatedAtAsc(tid, "ZONE_SCHEME_SAVED").size(),
                "分区方案保存须落审计");

        var template = freightTemplateService.save(tid, null,
                new FreightTemplateService.TemplateInput("D48模板" + n,
                        com.fleexspace.billing.freight.domain.FreightMethod.BAND_TOTAL,
                        WeightUnit.LB, 6000, false, scheme.scheme().getId(), null, null), OP);
        bandImportService.importBands(tid, FreightBand.OwnerType.TEMPLATE, template.getId(),
                WeightUnit.LB,
                List.of(new BandImportService.ImportRow(1, new BigDecimal("1"),
                        BandImportService.RowUnit.LB, Map.of("Z1", new BigDecimal("5.00")))),
                false, OP);
        assertEquals(1, auditLogRepository
                .findByTenantIdAndActionOrderByCreatedAtAsc(tid, "FREIGHT_BANDS_IMPORTED").size(),
                "段表导入须落审计");

        var freight = freightService.createFromTemplate(tid, template.getId(), "D48物流费" + n, "USPS", OP);
        freightService.replaceZoneRows(tid, freight.getId(),
                List.of(new ZoneSchemeService.RowInput("Z1", "90000", "99999",
                        com.fleexspace.billing.freight.domain.ZoneMatchType.RANGE, null)), OP);
        assertEquals(1, auditLogRepository
                .findByTenantIdAndActionOrderByCreatedAtAsc(tid, "FREIGHT_ZONE_ROWS_REPLACED").size(),
                "物流费分区行替换须落审计");

        freightService.syncFromTemplate(tid, freight.getId(), OP);
        assertEquals(1, auditLogRepository
                .findByTenantIdAndActionOrderByCreatedAtAsc(tid, "FREIGHT_SYNCED_FROM_TEMPLATE").size(),
                "模板同步须落审计");
    }
}
