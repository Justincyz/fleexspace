package com.fleexspace.app;

import com.fleexspace.masterdata.domain.Warehouse;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.service.WarehouseService;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA 第 1 轮 G3 补测：tenant_id 不可改的行为级回归锚 + 跨租户查询不可见。
 *
 * 背景：BaseEntity 的 tenant_id 此前只有 JPA {@code updatable=false} 映射声明，
 * 没有任何测试真的改过已落库实体的 tenantId 并断言库内值不变。本类把该行为锚住：
 * 断言一律走 JdbcTemplate 直查数据库原始列值，不经 JPA 一级缓存 / 实体状态——
 * 因为 merge 后内存实体的 tenantId 会显示为新值，唯有库内列值能证明不可改成立。
 *
 * 跨租户部分：当前隔离靠各 Repository 方法手写 tenantId 条件（无框架级租户过滤），
 * 本类先把「现状行为」锚成测试；后续若改租户身份口径（见 README §4），此锚必须继续绿。
 */
class TenantIdImmutabilityTest extends AbstractIntegrationTest {

    @Autowired
    TenantService tenantService;
    @Autowired
    WarehouseService warehouseService;
    @Autowired
    WarehouseRepository warehouseRepository;
    @Autowired
    JdbcTemplate jdbcTemplate;

    private static final AtomicInteger SEQ = new AtomicInteger();

    private Tenant newTenant() {
        int n = SEQ.incrementAndGet();
        return tenantService.createTenant("T-TI-" + n, "租户隔离测试" + n, "5PAE");
    }

    @Test
    void tenantIdImmutable_modifyAfterPersist_dbValueUnchanged() {
        Tenant t1 = newTenant();
        Tenant t2 = newTenant();
        Warehouse w = warehouseService.createWarehouse(t1.getId(), "WH-TI-" + SEQ.incrementAndGet(),
                "原名仓", "USD", "America/Los_Angeles", "LA", "op");
        Long id = w.getId();

        // 落库基线（直查库内原始列值）
        Long tenantInDbBefore = jdbcTemplate.queryForObject(
                "SELECT tenant_id FROM md_warehouse WHERE id = ?", Long.class, id);
        assertThat(tenantInDbBefore).isEqualTo(t1.getId());

        // 尝试把已落库实体的 tenantId 改成另一租户，并同时改一个可变字段，
        // 以证明 UPDATE 语句确实发出并落库——排除「压根没更新所以没变」的假绿。
        w.setTenantId(t2.getId());
        w.setName("改名后");
        warehouseRepository.saveAndFlush(w);

        String nameInDb = jdbcTemplate.queryForObject(
                "SELECT name FROM md_warehouse WHERE id = ?", String.class, id);
        Long tenantInDbAfter = jdbcTemplate.queryForObject(
                "SELECT tenant_id FROM md_warehouse WHERE id = ?", Long.class, id);
        assertThat(nameInDb).isEqualTo("改名后");            // UPDATE 已真实落库
        assertThat(tenantInDbAfter).isEqualTo(t1.getId());   // tenant_id 库内值纹丝不动
    }

    @Test
    void crossTenantQuery_invisible() {
        Tenant t1 = newTenant();
        Tenant t2 = newTenant();
        String code = "WH-XT-" + SEQ.incrementAndGet();
        Warehouse w = warehouseService.createWarehouse(t1.getId(), code,
                "甲租户仓", "USD", "America/Los_Angeles", null, "op");

        // 正对照：本租户按租户条件查询可见（排除查询本身失效造成的假绿）
        assertThat(warehouseRepository.findByTenantIdAndCode(t1.getId(), code)).isPresent();
        assertThat(warehouseRepository.findByTenantId(t1.getId()))
                .extracting(Warehouse::getId).contains(w.getId());

        // 跨租户：同一 code 在另一租户名下不可见——单查为空、exists 为假、列表不含
        assertThat(warehouseRepository.findByTenantIdAndCode(t2.getId(), code)).isEmpty();
        assertThat(warehouseRepository.existsByTenantIdAndCode(t2.getId(), code)).isFalse();
        assertThat(warehouseRepository.findByTenantId(t2.getId()))
                .extracting(Warehouse::getId).doesNotContain(w.getId());
    }
}
