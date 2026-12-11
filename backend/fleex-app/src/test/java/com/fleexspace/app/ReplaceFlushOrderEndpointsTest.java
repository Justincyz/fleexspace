package com.fleexspace.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.freight.domain.Freight;
import com.fleexspace.billing.freight.domain.FreightBand;
import com.fleexspace.billing.freight.domain.FreightMethod;
import com.fleexspace.billing.freight.domain.FreightSurcharge;
import com.fleexspace.billing.freight.domain.FreightTemplate;
import com.fleexspace.billing.freight.domain.FreightZoneParam;
import com.fleexspace.billing.freight.domain.SurchargeProvinceRate;
import com.fleexspace.billing.freight.domain.WeightUnit;
import com.fleexspace.billing.freight.repo.FreightBandRepository;
import com.fleexspace.billing.freight.repo.FreightZoneParamRepository;
import com.fleexspace.billing.freight.repo.SurchargeProvinceRateRepository;
import com.fleexspace.billing.freight.service.FreightService;
import com.fleexspace.billing.freight.service.FreightTemplateService;
import com.fleexspace.billing.freight.service.ZoneSchemeService;
import com.fleexspace.billing.service.PricingPlanService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * D-45-01 回归钉：第十九支迁移的唯一约束只在 Flyway DDL 中、实体未声明，
 * 而集成测试基类走 Hibernate create-drop，故本类先按迁移原文补齐同名约束，
 * 再以真实 REST / 服务调用走「删旧行后同键插新行」的全量替换路径。
 * 修复前新行 INSERT 先于旧行 DELETE 冲刷，会被翻译层误拦为段界/档起始日重复；
 * 修复后删除先落库，同键替换应成功且回读恰为新值。约束本身不放宽。
 */
@AutoConfigureMockMvc
class ReplaceFlushOrderEndpointsTest extends AbstractIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String OP = "d4501-op";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired
    MockMvc mockMvc;
    @Autowired
    JdbcTemplate jdbcTemplate;
    @Autowired
    TenantService tenantService;
    @Autowired
    WarehouseRepository warehouseRepository;
    @Autowired
    CustomerService customerService;
    @Autowired
    PricingPlanService planService;
    @Autowired
    ZoneSchemeService zoneSchemeService;
    @Autowired
    FreightTemplateService templateService;
    @Autowired
    FreightService freightService;
    @Autowired
    FreightBandRepository bandRepository;
    @Autowired
    FreightZoneParamRepository paramRepository;
    @Autowired
    SurchargeProvinceRateRepository provinceRateRepository;

    private record Fx(long tenantId, long warehouseId, Customer customer) {
    }

    @BeforeEach
    void installMigrationUniqueConstraints() {
        addConstraintIfAbsent("uq_bl_freight_band_owner_zone_end",
                "alter table bl_freight_band add constraint uq_bl_freight_band_owner_zone_end "
                        + "unique (tenant_id, owner_type, owner_id, zone_code, end_weight)");
        addConstraintIfAbsent("uq_bl_plan_rent_tier_table_from",
                "alter table bl_plan_rent_tier add constraint uq_bl_plan_rent_tier_table_from "
                        + "unique (tenant_id, rent_table_id, age_from_day)");
        addConstraintIfAbsent("uq_bl_freight_zone_param_owner_zone",
                "alter table bl_freight_zone_param add constraint uq_bl_freight_zone_param_owner_zone "
                        + "unique (tenant_id, owner_type, owner_id, zone_code)");
        addConstraintIfAbsent("uq_bl_surcharge_province_rate_surcharge_province",
                "alter table bl_surcharge_province_rate "
                        + "add constraint uq_bl_surcharge_province_rate_surcharge_province "
                        + "unique (tenant_id, surcharge_id, province)");
        addConstraintIfAbsent("platform_announcement_target_pkey",
                "alter table platform_announcement_target "
                        + "add constraint platform_announcement_target_pkey "
                        + "primary key (announcement_id, customer_id)");
    }

    @AfterEach
    void removeMigrationUniqueConstraints() {
        // 集成测试库为多类共享的 create-drop 库；本类临时补齐的迁移约束在
        // 每例后撤下，避免改变后续测试类的建表口径。生产迁移约束不受影响。
        jdbcTemplate.execute("alter table bl_freight_band "
                + "drop constraint if exists uq_bl_freight_band_owner_zone_end");
        jdbcTemplate.execute("alter table bl_plan_rent_tier "
                + "drop constraint if exists uq_bl_plan_rent_tier_table_from");
        jdbcTemplate.execute("alter table bl_freight_zone_param "
                + "drop constraint if exists uq_bl_freight_zone_param_owner_zone");
        jdbcTemplate.execute("alter table bl_surcharge_province_rate "
                + "drop constraint if exists uq_bl_surcharge_province_rate_surcharge_province");
        jdbcTemplate.execute("alter table platform_announcement_target "
                + "drop constraint if exists platform_announcement_target_pkey");
    }

    private void addConstraintIfAbsent(String constraintName, String ddl) {
        jdbcTemplate.execute("""
                do $$
                begin
                    if not exists (
                        select 1 from pg_constraint where conname = '%s'
                    ) then
                        execute '%s';
                    end if;
                end
                $$
                """.formatted(constraintName, ddl.replace("'", "''")));
    }

    private Fx scenario() {
        int n = SEQ.incrementAndGet();
        long tid = tenantService.createTenant("T-D4501-" + n, "D4501租户" + n, "5PAE").getId();
        Warehouse w = new Warehouse();
        w.setTenantId(tid);
        w.setCode("D4501WH" + n);
        w.setName("D4501仓" + n);
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        w = warehouseRepository.save(w);
        String account = "d4501cust" + n;
        Customer customer = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "D4501客户" + n, "D4501 Co.", "US", account, "D4501!234567",
                account + "@example.com", "18900000045", true,
                Set.of(w.getId()), account + "@example.com", "18900000045"), OP);
        customerService.changeStatus(tid, customer.getId(), Customer.Status.ACTIVE, OP);
        return new Fx(tid, w.getId(), customer);
    }

    private PricingPlan approvedPlan(Fx fx, String code) {
        PricingPlan plan = new PricingPlan();
        plan.setCode(code);
        plan.setName("D4501方案-" + code);
        plan.setType(PricingPlan.Type.RECEIVABLE);
        plan.setCustomerId(fx.customer().getId());
        plan.setWarehouseId(fx.warehouseId());
        plan.setCurrency("USD");
        plan.setValidFrom(LocalDate.of(2026, 1, 1));
        plan.setValidTo(LocalDate.of(2026, 12, 31));
        plan = planService.createPlan(fx.tenantId(), plan, OP);
        return planService.approvePlan(fx.tenantId(), plan.getId(), OP);
    }

    private static JsonNode dataOf(ResultActions actions) throws Exception {
        String content = actions.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(content).path("data");
    }

    private static void assertAmount(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual),
                "期望 " + expected + "，实际 " + actual);
    }

    private void importTemplateBands(Fx fx, long templateId, boolean overwrite, String price1, String price2)
            throws Exception {
        String body = """
                {"targetUnit": "KG", "overwriteConfirmed": %s, "rows": [
                  {"rowNo": 1, "endWeight": 1, "unit": "KG", "priceByZone": {"Z2": %s}},
                  {"rowNo": 2, "endWeight": 2, "unit": "KG", "priceByZone": {"Z2": %s}}
                ]}
                """.formatted(overwrite, price1, price2);
        mockMvc.perform(post("/api/omp/freight/templates/{id}/bands/import", templateId)
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rowsWritten").value(2))
                .andExpect(jsonPath("$.data.bandsWritten").value(2));
    }

    private FreightZoneParam zoneParam(String zoneCode, String baseFee) {
        FreightZoneParam param = new FreightZoneParam();
        param.setZoneCode(zoneCode);
        param.setBaseFee(new BigDecimal(baseFee));
        param.setUnitPrice(new BigDecimal("1.5"));
        return param;
    }

    /** TC-WP08-010 / TC-WP08-009 等价路径：同段界整表覆盖 + 同分区参数随模板同步。 */
    @Test
    void bandOverwriteAndTemplateSync_sameKeysViaRest() throws Exception {
        Fx fx = scenario();
        var scheme = zoneSchemeService.saveScheme(fx.tenantId(), null, "D4501分区", "US",
                List.of(new ZoneSchemeService.RowInput("Z2", "90000", "99999")), OP);
        FreightTemplate template = templateService.save(fx.tenantId(), null,
                new FreightTemplateService.TemplateInput("D4501模板", FreightMethod.BAND_TOTAL,
                        WeightUnit.KG, 5000, false, scheme.scheme().getId(), null, null), OP);

        importTemplateBands(fx, template.getId(), false, "5", "7");
        freightService.saveZoneParam(fx.tenantId(), FreightBand.OwnerType.TEMPLATE,
                template.getId(), zoneParam("Z2", "3"), OP);
        Freight freight = freightService.createFromTemplate(fx.tenantId(), template.getId(),
                "D4501物流费", "D4501CH", OP);

        // 同 (分区, 段末重量) 整表覆盖只改价格：修复前撞 uq_bl_freight_band_owner_zone_end。
        importTemplateBands(fx, template.getId(), true, "9", "11");
        freightService.saveZoneParam(fx.tenantId(), FreightBand.OwnerType.TEMPLATE,
                template.getId(), zoneParam("Z2", "4"), OP);

        // 同步时物流费侧旧段表/旧分区参数与模板新行同键：两类拷贝都须先删后插。
        mockMvc.perform(post("/api/omp/freight/freights/{id}/sync-from-template", freight.getId())
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk());

        List<FreightBand> bands = bandRepository.findByTenantIdAndOwnerTypeAndOwnerId(
                fx.tenantId(), FreightBand.OwnerType.FREIGHT, freight.getId());
        assertEquals(2, bands.size());
        assertAmount("9", bands.stream()
                .filter(b -> b.getEndWeight().compareTo(new BigDecimal("1")) == 0)
                .findFirst().orElseThrow().getPrice());
        assertAmount("11", bands.stream()
                .filter(b -> b.getEndWeight().compareTo(new BigDecimal("2")) == 0)
                .findFirst().orElseThrow().getPrice());
        List<FreightZoneParam> params = paramRepository.findByTenantIdAndOwnerTypeAndOwnerId(
                fx.tenantId(), FreightBand.OwnerType.FREIGHT, freight.getId());
        assertEquals(1, params.size());
        assertAmount("4", params.get(0).getBaseFee());

        // 物流费侧直接整表覆盖与模板侧共用 BandImportService，但 ownerType 不同；
        // 单独走一遍端点，确保两种 owner 的同键替换都被回归钉覆盖。
        String freightImport = """
                {"targetUnit": "KG", "overwriteConfirmed": true, "rows": [
                  {"rowNo": 1, "endWeight": 1, "unit": "KG", "priceByZone": {"Z2": 13}},
                  {"rowNo": 2, "endWeight": 2, "unit": "KG", "priceByZone": {"Z2": 15}}
                ]}
                """;
        mockMvc.perform(post("/api/omp/freight/freights/{id}/bands/import", freight.getId())
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content(freightImport))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rowsWritten").value(2))
                .andExpect(jsonPath("$.data.bandsWritten").value(2));
        List<FreightBand> overwritten = bandRepository.findByTenantIdAndOwnerTypeAndOwnerId(
                fx.tenantId(), FreightBand.OwnerType.FREIGHT, freight.getId());
        assertEquals(2, overwritten.size());
        assertAmount("13", overwritten.stream()
                .filter(b -> b.getEndWeight().compareTo(new BigDecimal("1")) == 0)
                .findFirst().orElseThrow().getPrice());
        assertAmount("15", overwritten.stream()
                .filter(b -> b.getEndWeight().compareTo(new BigDecimal("2")) == 0)
                .findFirst().orElseThrow().getPrice());
    }

    /** R45-07 等价路径：仓租表同档起始日二次全量保存。 */
    @Test
    void rentTableSecondSave_sameTierStartsViaRest() throws Exception {
        Fx fx = scenario();
        PricingPlan plan = approvedPlan(fx, "QS-D4501-RENT");
        String first = """
                {"inventoryType": "PRODUCT", "tiers": [
                  {"fromAgeDays": 1, "toAgeDays": 45, "monthlyRates": {"1": 0}},
                  {"fromAgeDays": 46, "toAgeDays": null, "monthlyRates": {"1": 0.5}}
                ]}
                """;
        String second = """
                {"inventoryType": "PRODUCT", "tiers": [
                  {"fromAgeDays": 1, "toAgeDays": 45, "monthlyRates": {"1": 0.1}},
                  {"fromAgeDays": 46, "toAgeDays": null, "monthlyRates": {"1": 0.6}}
                ]}
                """;
        mockMvc.perform(post("/api/omp/pricing-plans/{id}/rent-tables", plan.getId())
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content(first))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/omp/pricing-plans/{id}/rent-tables", plan.getId())
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content(second))
                .andExpect(status().isOk());

        JsonNode view = dataOf(mockMvc.perform(get("/api/omp/pricing-plans/{id}/rent-tables", plan.getId())
                        .param("inventoryType", "PRODUCT")
                        .header("X-Tenant-Id", fx.tenantId()))
                .andExpect(status().isOk()));
        assertEquals(2, view.path("tiers").size());
        assertEquals(1, view.path("tiers").get(0).path("fromAgeDays").asInt());
        assertEquals(46, view.path("tiers").get(1).path("fromAgeDays").asInt());
        assertEquals(0, new BigDecimal("0.1").compareTo(
                view.path("tiers").get(0).path("monthlyRates").path("1").decimalValue()));
        assertEquals(0, new BigDecimal("0.6").compareTo(
                view.path("tiers").get(1).path("monthlyRates").path("1").decimalValue()));
    }

    /**
     * 同族排查：REST 保存附加费恒新建（删除面为空集），但服务层 saveSurcharge
     * 接受既有附加费时同样先删省州行再同省插入；修复须覆盖这一潜在路径。
     */
    @Test
    void surchargeProvinceRateReplacement_sameProvinceViaService() {
        Fx fx = scenario();
        Freight freight = new Freight();
        freight.setName("D4501附加费物流费");
        freight.setChannelCode("D4501SUR");
        freight.setMethod(FreightMethod.BAND_TOTAL);
        freight.setUnitSystem(WeightUnit.KG);
        freight.setDivisor(5000);
        freight = freightService.createDirect(fx.tenantId(), freight, OP);

        FreightSurcharge surcharge = new FreightSurcharge();
        surcharge.setFreightId(freight.getId());
        surcharge.setName("D4501省州税");
        surcharge.setCategory(FreightSurcharge.Category.TAX);
        surcharge.setCalcType(FreightSurcharge.CalcType.PERCENT);
        surcharge.setRatePct(new BigDecimal("5"));
        surcharge.setConditionType(FreightSurcharge.ConditionType.ALL);
        surcharge.setEnabled(true);
        freightService.saveSurcharge(fx.tenantId(), surcharge, List.of(),
                List.of(provinceRate("CA", "8")), OP);

        freightService.saveSurcharge(fx.tenantId(), surcharge, List.of(),
                List.of(provinceRate("CA", "9")), OP);

        List<SurchargeProvinceRate> rates = provinceRateRepository
                .findByTenantIdAndSurchargeId(fx.tenantId(), surcharge.getId());
        assertEquals(1, rates.size());
        assertEquals("CA", rates.get(0).getProvince());
        assertAmount("9", rates.get(0).getRatePct());
    }

    private SurchargeProvinceRate provinceRate(String province, String ratePct) {
        SurchargeProvinceRate rate = new SurchargeProvinceRate();
        rate.setProvince(province);
        rate.setRatePct(new BigDecimal(ratePct));
        return rate;
    }

    /** 同族排查：公告目标集是带复合主键的 ElementCollection，草稿同目标集编辑。 */
    @Test
    void announcementDraftUpdate_sameTargetsViaRest() throws Exception {
        Fx fx = scenario();
        String body = """
                {"title": "D4501定向公告", "contentHtml": "<p>x</p>", "audience": "SPECIFIC",
                 "targetCustomerIds": [%d]}
                """.formatted(fx.customer().getId());
        JsonNode created = dataOf(mockMvc.perform(post("/api/omp/announcements")
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()));
        long announcementId = created.path("id").asLong();

        JsonNode updated = dataOf(mockMvc.perform(put("/api/omp/announcements/{id}", announcementId)
                        .header("X-Tenant-Id", fx.tenantId())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()));
        assertEquals(1, updated.path("targetCustomerIds").size());
        assertEquals(fx.customer().getId(), updated.path("targetCustomerIds").get(0).asLong());
    }
}
