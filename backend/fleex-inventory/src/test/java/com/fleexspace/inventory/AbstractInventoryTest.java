package com.fleexspace.inventory;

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
 * WP-03 模块集成测试基类：真实 PostgreSQL 16.4（zonky 内嵌二进制），Hibernate create-drop 建表。
 * 连接走 Unix domain socket（本开发沙箱拦截 Java 直连 TCP，口径同 fleex-app 测试基类）；
 * 端口 15441 与 fleex-app 的 15439 错开，避免两模块测试 JVM 残留实例互扰。
 * 每类自带 PG 实例 + AFTER_CLASS 强制重建上下文（理由同 fleex-app 基类注释）。
 */
@SpringBootTest(classes = InventoryTestApplication.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public abstract class AbstractInventoryTest {

    private static final int PG_PORT = 15441;
    private static final String SOCKET_PATH = "/tmp/.s.PGSQL." + PG_PORT;
    private static final String SOCKET_FACTORY = "org.newsclub.net.unix.AFUNIXSocketFactory$FactoryArg";

    private static EmbeddedPostgres postgres;

    protected static final long TENANT = 1L;
    protected static final String OPERATOR = "musetestwms";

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

    // ---------- 主数据夹具（直接走 Repository 落库，聚焦库存内核本身） ----------

    protected Warehouse newWarehouse(String code) {
        Warehouse w = new Warehouse();
        w.setTenantId(TENANT);
        w.setCode(code);
        w.setName(code + "仓");
        w.setCurrency("USD");
        w.setTimezone("America/Los_Angeles");
        w.setEnabled(true);
        return warehouseRepository.save(w);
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
        c.setName("WP03测试客户" + n);
        c.setAdminAccount("wp03cust" + n);
        c.setStatus(Customer.Status.ACTIVE);
        return customerRepository.save(c);
    }

    protected Product newProduct(Customer customer, String sku) {
        Product p = new Product();
        p.setTenantId(TENANT);
        p.setCustomerId(customer.getId());
        p.setSku(sku);
        p.setName(sku + "产品");
        p.setStatus(Product.Status.APPROVED);
        p.setNewPending(false);
        return productRepository.save(p);
    }
}
