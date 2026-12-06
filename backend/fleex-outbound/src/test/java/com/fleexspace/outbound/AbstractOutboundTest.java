package com.fleexspace.outbound;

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
import com.fleexspace.outbound.domain.ChannelCoverage;
import com.fleexspace.outbound.repo.ChannelCoverageRepository;
import com.fleexspace.platform.service.OmsAccountService;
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
import java.util.concurrent.atomic.AtomicInteger;

/**
 * WP-05 模块集成测试基类：真实 PostgreSQL 16.4（zonky 内嵌二进制），Hibernate create-drop 建表。
 * 连接走 Unix domain socket；端口 15445 与 fleex-app（15439）、fleex-inventory（15441）、
 * fleex-inbound（15443）错开。**跨 worktree 不要同时跑后端测试**（内嵌 PG 端口/ socket 同号互扰）。
 */
@SpringBootTest(classes = OutboundTestApplication.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public abstract class AbstractOutboundTest {

    private static final int PG_PORT = 15445;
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
    protected ChannelCoverageRepository coverageRepository;
    @Autowired
    protected InventoryService inventoryService;
    @Autowired
    protected OmsAccountService omsAccountService;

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

    /** 客户：默认 USD 余额 100（可下单为正），测试可再改余额/授信。同步建 OMS 管理员账号（账号名 = 客户 adminAccount）。 */
    protected Customer newCustomer() {
        int n = SEQ.incrementAndGet();
        Customer c = new Customer();
        c.setTenantId(TENANT);
        c.setCode("5PAE9" + String.format("%02d", n));
        c.setName("WP05测试客户" + n);
        c.setAdminAccount("wp05cust" + n);
        c.setStatus(Customer.Status.ACTIVE);
        c.getBalances().put("USD", new BigDecimal("100.0000"));
        c = customerRepository.save(c);
        omsAccountService.createAdminAccount(TENANT, c.getId(), c.getAdminAccount(),
                "Wp05Init!234", "wp05@example.com", "18900000000");
        return c;
    }

    protected Product newProduct(Customer customer, String sku, String barcode,
                                 String lengthCm, String widthCm, String heightCm, String weightKg) {
        Product p = new Product();
        p.setTenantId(TENANT);
        p.setCustomerId(customer.getId());
        p.setSku(sku);
        p.setBarcode(barcode);
        p.setName(sku + "产品");
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        if (lengthCm != null) {
            p.setLengthCm(new BigDecimal(lengthCm));
            p.setWidthCm(new BigDecimal(widthCm));
            p.setHeightCm(new BigDecimal(heightCm));
            p.setWeightKg(new BigDecimal(weightKg));
        }
        return productRepository.save(p);
    }

    /** 上架正品库存（经 WP-03 内核 putaway，批次 = 上架日）。 */
    protected void stockPositive(WarehouseFixture fx, Customer customer, Product product, int qty) {
        inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                customer.getId(), fx.warehouse().getId(), product.getId(), fx.positiveLocation().getId(),
                LocalDate.now(), null, Inventory.Quality.POSITIVE, qty, "TEST", "SEED-" + product.getSku()),
                OPERATOR);
    }

    /** 上架次品库存。 */
    protected void stockDefective(WarehouseFixture fx, Customer customer, Product product, int qty) {
        inventoryService.putaway(TENANT, new InventoryService.PutawayCommand(
                customer.getId(), fx.warehouse().getId(), product.getId(), fx.defectiveLocation().getId(),
                LocalDate.now(), null, Inventory.Quality.DEFECTIVE, qty, "TEST", "SEED-D-" + product.getSku()),
                OPERATOR);
    }

    /** 渠道覆盖段：邮编 [zipFrom, zipTo]、计费重上限 kg、体积除数 5000。 */
    protected ChannelCoverage newCoverage(String channelCode, String zipFrom, String zipTo, String maxKg) {
        ChannelCoverage c = new ChannelCoverage();
        c.setTenantId(TENANT);
        c.setChannelCode(channelCode);
        c.setZipFrom(zipFrom);
        c.setZipTo(zipTo);
        c.setMaxBillingWeightKg(new BigDecimal(maxKg));
        c.setVolumetricDivisor(5000);
        c.setCreatedBy(OPERATOR);
        c.setUpdatedBy(OPERATOR);
        return coverageRepository.save(c);
    }
}
