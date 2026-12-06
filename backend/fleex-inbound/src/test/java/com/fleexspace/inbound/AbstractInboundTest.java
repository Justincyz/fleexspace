package com.fleexspace.inbound;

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
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * WP-04 模块集成测试基类：真实 PostgreSQL 16.4（zonky 内嵌二进制），Hibernate create-drop 建表。
 * 连接走 Unix domain socket（本开发沙箱拦截 Java 直连 TCP，口径同 fleex-inventory 测试基类）；
 * 端口 15443 与 fleex-app（15439）、fleex-inventory（15441）错开，避免多模块测试 JVM 残留实例互扰。
 */
@SpringBootTest(classes = InboundTestApplication.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public abstract class AbstractInboundTest {

    private static final int PG_PORT = 15443;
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

    /** 一仓全套：正品区+库位、次品区+库位、系统虚拟库位（异常/暂存落点）。 */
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
        c.setCode("5PAE8" + String.format("%02d", n));
        c.setName("WP04测试客户" + n);
        c.setAdminAccount("wp04cust" + n);
        c.setStatus(Customer.Status.ACTIVE);
        return customerRepository.save(c);
    }

    /** 已审核、已完成新品维护的产品（常规收货对象）。 */
    protected Product newProduct(Customer customer, String sku) {
        return newProduct(customer, sku, false);
    }

    protected Product newProduct(Customer customer, String sku, boolean newPending) {
        Product p = new Product();
        p.setTenantId(TENANT);
        p.setCustomerId(customer.getId());
        p.setSku(sku);
        p.setName(sku + "产品");
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(newPending);
        return productRepository.save(p);
    }
}
