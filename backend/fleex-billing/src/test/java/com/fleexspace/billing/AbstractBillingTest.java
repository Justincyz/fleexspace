package com.fleexspace.billing;

import com.fleexspace.billing.domain.FeeItem;
import com.fleexspace.billing.domain.PricingPlan;
import com.fleexspace.billing.service.FeeItemService;
import com.fleexspace.billing.service.PricingPlanService;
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
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * WP-07 模块集成测试基类：真实 PostgreSQL 16.4（zonky 内嵌二进制），Hibernate create-drop 建表。
 * 连接走 Unix domain socket；端口 15447 与 app（15439）/inventory（15441）/inbound（15443）/outbound（15445）错开。
 */
@SpringBootTest(classes = BillingTestApplication.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public abstract class AbstractBillingTest {

    private static final int PG_PORT = 15447;
    private static final String SOCKET_PATH = "/tmp/.s.PGSQL." + PG_PORT;
    private static final String SOCKET_FACTORY = "org.newsclub.net.unix.AFUNIXSocketFactory$FactoryArg";

    private static EmbeddedPostgres postgres;

    protected static final long TENANT = 1L;
    protected static final String OPERATOR = "musetestwms";
    protected static final String OMS_OPERATOR = "musetest";

    private static final AtomicInteger SEQ = new AtomicInteger(0);

    @Autowired
    protected WarehouseRepository warehouseRepository;
    @Autowired
    protected ZoneRepository zoneRepository;
    @Autowired
    protected LocationRepository locationRepository;
    @Autowired
    protected CustomerRepository customerRepository;
    @Autowired
    protected ProductRepository productRepository;
    @Autowired
    protected FeeItemService feeItemService;
    @Autowired
    protected PricingPlanService planService;

    private static EmbeddedPostgres startEmbedded() throws IOException {
        return EmbeddedPostgres.builder()
                .setPort(PG_PORT)
                .setServerConfig("unix_socket_directories", "/tmp")
                .setConnectConfig("sslmode", "disable")
                .setConnectConfig("socketFactory", SOCKET_FACTORY)
                .setConnectConfig("socketFactoryArg", SOCKET_PATH)
                .setPGStartupWait(Duration.ofSeconds(120))
                .start();
    }

    @BeforeAll
    static void startPostgres() throws IOException {
        if (postgres == null) {
            postgres = startEmbedded();
        }
    }

    @AfterAll
    static void stopPostgres() throws IOException {
        if (postgres != null) {
            postgres.close();
            postgres = null;
        }
    }

    @DynamicPropertySource
    static void datasourceProps(DynamicPropertyRegistry registry) throws IOException {
        if (postgres == null) {
            postgres = startEmbedded();
        }
        registry.add("spring.datasource.url", () -> postgres.getJdbcUrl("postgres", "postgres")
                + "&sslmode=disable&socketFactory=" + SOCKET_FACTORY + "&socketFactoryArg=" + SOCKET_PATH);
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "create-drop");
    }

    // ---------- 主数据夹具 ----------

    protected record WarehouseFixture(Warehouse warehouse, Zone positiveZone, Location positiveLocation,
                                      Zone defectiveZone, Location defectiveLocation,
                                      Location virtualLocation) {
    }

    protected WarehouseFixture newWarehouseFixture(String code) {
        Warehouse w = new Warehouse();
        w.setTenantId(TENANT);
        w.setCode(code);
        w.setName(code + "仓");
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        warehouseRepository.save(w);

        Zone pz = newZone(w, code + "-ZP", Zone.ZoneType.POSITIVE);
        Location pl = newLocation(pz, code + "-KW01");
        Zone dz = newZone(w, code + "-ZC", Zone.ZoneType.DEFECTIVE);
        Location dl = newLocation(dz, code + "-KW02");
        Location vl = new Location();
        vl.setTenantId(TENANT);
        vl.setZoneId(pz.getId());
        vl.setCode("Virtual_Location");
        vl.setEnabled(true);
        vl.setSystemVirtual(true);
        locationRepository.save(vl);
        return new WarehouseFixture(w, pz, pl, dz, dl, vl);
    }

    protected Zone newZone(Warehouse warehouse, String code, Zone.ZoneType type) {
        Zone z = new Zone();
        z.setTenantId(TENANT);
        z.setWarehouseId(warehouse.getId());
        z.setCode(code);
        z.setType(type);
        z.setEnabled(true);
        return zoneRepository.save(z);
    }

    protected Location newLocation(Zone zone, String code) {
        Location l = new Location();
        l.setTenantId(TENANT);
        l.setZoneId(zone.getId());
        l.setCode(code);
        l.setEnabled(true);
        return locationRepository.save(l);
    }

    protected Customer newCustomer() {
        int n = SEQ.incrementAndGet();
        Customer c = new Customer();
        c.setTenantId(TENANT);
        c.setCode("5PAE9" + String.format("%02d", n));
        c.setName("WP07测试客户" + n);
        c.setAdminAccount("wp07cust" + n);
        c.setStatus(Customer.Status.ACTIVE);
        return customerRepository.save(c);
    }

    protected Product newProduct(Customer customer, String sku, String weightKg,
                                 String lengthCm, String widthCm, String heightCm) {
        Product p = new Product();
        p.setTenantId(TENANT);
        p.setCustomerId(customer.getId());
        p.setSku(sku);
        p.setName(sku + "产品");
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        if (weightKg != null) {
            p.setWeightKg(new BigDecimal(weightKg));
        }
        if (lengthCm != null) {
            p.setLengthCm(new BigDecimal(lengthCm));
            p.setWidthCm(new BigDecimal(widthCm));
            p.setHeightCm(new BigDecimal(heightCm));
        }
        return productRepository.save(p);
    }

    // ---------- 计费夹具 ----------

    protected static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }

    /** 费用项基底（默认全渠道、启用）。 */
    protected FeeItem feeItem(String name, FeeItem.Category category, FeeItem.CalcVariable variable) {
        FeeItem item = new FeeItem();
        item.setName(name);
        item.setCategory(category);
        item.setCalcVariable(variable);
        item.setApplicableChannels(Set.of(FeeItem.ALL_CHANNELS));
        return item;
    }

    protected FeeItemService.TierDraft tier(String from, String to, String price) {
        return new FeeItemService.TierDraft(from == null ? null : bd(from), to == null ? null : bd(to), bd(price));
    }

    protected FeeItemService.RuleDraft rule(List<FeeItemService.TierDraft> tiers) {
        return new FeeItemService.RuleDraft(List.of(), tiers);
    }

    protected FeeItemService.RuleDraft rule(List<FeeItemService.ConditionDraft> conditions,
                                            List<FeeItemService.TierDraft> tiers) {
        return new FeeItemService.RuleDraft(conditions, tiers);
    }

    /** 建已审核应收方案（默认相对日期有效期：装载日 -1 年 ~ +5 年，
     *  深挖九十轮附带修复 D-176-02 同族跨年夹具腐烂——原写死
     *  2026 全年，2027-01-01 起方案全到期、计费金额归零）。 */
    protected PricingPlan approvedPlan(Customer customer, Warehouse warehouse, String code) {
        return approvedPlan(customer, warehouse, code, PricingPlan.Type.RECEIVABLE,
                LocalDate.now().minusYears(1), LocalDate.now().plusYears(5));
    }

    protected PricingPlan approvedPlan(Customer customer, Warehouse warehouse, String code,
                                       PricingPlan.Type type, LocalDate from, LocalDate to) {
        PricingPlan plan = new PricingPlan();
        plan.setCode(code);
        plan.setName(code + "方案");
        plan.setType(type);
        plan.setCustomerId(customer.getId());
        plan.setWarehouseId(warehouse.getId());
        plan.setCurrency("USD");
        plan.setValidFrom(from);
        plan.setValidTo(to);
        plan = planService.createPlan(TENANT, plan, OPERATOR);
        return planService.approvePlan(TENANT, plan.getId(), OPERATOR);
    }
}
