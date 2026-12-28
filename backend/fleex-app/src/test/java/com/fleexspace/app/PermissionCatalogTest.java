package com.fleexspace.app;

import com.fleexspace.platform.domain.PlatformRole;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.permission.PermissionCatalog;
import com.fleexspace.platform.service.EmployeeService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TC-WP01-001：权限树以领星实测清单（权限树完整清单.md）为准入种子——
 * 领星实测基线 OMP 418 / WMS 509 / OMS 348 = 1,275 节点；深挖三十八轮
 * OMP PDA设备管理增量 +7（尾插不 renumber）→ OMP 425、合计 1,282；
 * 角色授权按「选中节点 + 全部子孙」级联展开；三棵树互不串扰。
 */
class PermissionCatalogTest extends AbstractIntegrationTest {

    @Autowired
    PermissionCatalog catalog;
    @Autowired
    TenantService tenantService;
    @Autowired
    EmployeeService employeeService;

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Test
    void catalogCounts_matchMeasuredPermissionTrees() {
        assertThat(catalog.count(PermissionCatalog.Tree.OMP)).isEqualTo(425);
        assertThat(catalog.count(PermissionCatalog.Tree.WMS)).isEqualTo(509);
        assertThat(catalog.count(PermissionCatalog.Tree.OMS)).isEqualTo(348);
        assertThat(catalog.totalCount()).isEqualTo(1282);

        assertThat(catalog.count(PermissionCatalog.Tree.OMP, 1)).isEqualTo(15);
        assertThat(catalog.count(PermissionCatalog.Tree.OMP, 2)).isEqualTo(59);
        assertThat(catalog.count(PermissionCatalog.Tree.OMP, 3)).isEqualTo(351);
        assertThat(catalog.count(PermissionCatalog.Tree.WMS, 1)).isEqualTo(14);
        assertThat(catalog.count(PermissionCatalog.Tree.WMS, 2)).isEqualTo(75);
        assertThat(catalog.count(PermissionCatalog.Tree.WMS, 3)).isEqualTo(420);
        assertThat(catalog.count(PermissionCatalog.Tree.OMS, 1)).isEqualTo(17);
        assertThat(catalog.count(PermissionCatalog.Tree.OMS, 2)).isEqualTo(50);
        assertThat(catalog.count(PermissionCatalog.Tree.OMS, 3)).isEqualTo(281);
    }

    @Test
    void expandSelection_cascadesToAllDescendants() {
        PermissionCatalog.Node root = catalog.roots().stream()
                .filter(n -> n.tree() == PermissionCatalog.Tree.OMP)
                .findFirst().orElseThrow();
        List<PermissionCatalog.Node> descendants = catalog.descendants(root.code());
        assertThat(descendants).isNotEmpty();

        Set<String> expanded = catalog.expandSelection(Set.of(root.code()));
        assertThat(expanded).hasSize(1 + descendants.size());
        assertThat(expanded).contains(root.code());
        assertThat(expanded).containsAll(descendants.stream().map(PermissionCatalog.Node::code).toList());
    }

    @Test
    void expandSelection_treesAreIndependent() {
        PermissionCatalog.Node omsRoot = catalog.roots().stream()
                .filter(n -> n.tree() == PermissionCatalog.Tree.OMS)
                .findFirst().orElseThrow();
        Set<String> expanded = catalog.expandSelection(Set.of(omsRoot.code()));
        assertThat(expanded).allSatisfy(code ->
                assertThat(catalog.node(code).tree()).isEqualTo(PermissionCatalog.Tree.OMS));
    }

    @Test
    void roleCreation_expandsCatalogCodesButKeepsFreeFormCodes() {
        Tenant t = tenantService.createTenant("T-PC-" + SEQ.incrementAndGet(), "目录租户", "5PAE");
        PermissionCatalog.Node root = catalog.roots().stream()
                .filter(n -> n.tree() == PermissionCatalog.Tree.OMP)
                .findFirst().orElseThrow();
        PlatformRole role = employeeService.createRole(t.getId(), "目录角色" + SEQ.incrementAndGet(),
                Set.of(root.code()), Set.of("wms:free-form"));
        // 目录编码被级联展开
        assertThat(role.getOmpPermissions()).contains(root.code());
        assertThat(role.getOmpPermissions().size()).isGreaterThan(1);
        // 非目录的自由编码原样保留（与既有骨架口径兼容）
        assertThat(role.getWmsPermissions()).containsExactly("wms:free-form");
    }

    @Test
    void findByPath_resolvesMeasuredNode() {
        PermissionCatalog.Node stock = catalog.findByPath(
                PermissionCatalog.Tree.OMS, "仓储服务", "产品库存");
        assertThat(stock).isNotNull();
        assertThat(stock.level()).isEqualTo(2);
        assertThat(catalog.children(stock.code())).isNotEmpty();
    }
}
