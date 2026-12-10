package com.fleexspace.app;

import com.fleexspace.platform.permission.MenuCatalog;
import com.fleexspace.platform.permission.PermissionCatalog;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 后端菜单↔权限目录权威映射包·基线比对：后端权威菜单目录（menu-catalog.tsv）与
 * 前端基线夹具（menu-catalog-frontend-baseline.tsv，2026-12-09 自前端 mock.ts 菜单树 +
 * menu-catalog.ts 对应表机械提取固化）逐行逐字段比对——任一侧变更未同步另一侧即红。
 * 另钉：对应目录码必须真实存在于权限目录且为一级/二级码；同链覆盖判定点分边界不串扰。
 */
class MenuCatalogBaselineTest extends AbstractIntegrationTest {

    @Autowired
    MenuCatalog menuCatalog;
    @Autowired
    PermissionCatalog permissionCatalog;

    private record FixtureRow(String end, String kind, String code, String parentCode, String title,
                              String path, String placement, boolean locked, String catalogCode,
                              int sortOrder) {
    }

    private List<FixtureRow> loadFixture() throws Exception {
        List<FixtureRow> rows = new ArrayList<>();
        Map<String, Integer> siblingCounters = new LinkedHashMap<>();
        try (InputStream in = getClass().getResourceAsStream("/menu-catalog-frontend-baseline.tsv")) {
            assertThat(in).as("基线夹具必须在测试 classpath").isNotNull();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank() || line.startsWith("#")) {
                        continue;
                    }
                    String[] f = line.split("\t", -1);
                    assertThat(f).hasSize(9);
                    String parent = f[3].isEmpty() ? null : f[3];
                    int sortOrder = siblingCounters.merge(f[0] + "|" + f[1] + "|" + parent, 1, Integer::sum) - 1;
                    rows.add(new FixtureRow(f[0], f[1], f[2], parent,
                            f[4].isEmpty() ? null : f[4], f[5].isEmpty() ? null : f[5],
                            f[6].isEmpty() ? null : f[6], "true".equals(f[7]),
                            f[8].isEmpty() ? null : f[8], sortOrder));
                }
            }
        }
        return rows;
    }

    @Test
    void menuCatalog_matchesFrontendBaselineRowByRow() throws Exception {
        List<FixtureRow> fixture = loadFixture();
        assertThat(fixture).hasSize(165);
        assertThat(menuCatalog.totalCount()).isEqualTo(fixture.size());

        for (FixtureRow row : fixture) {
            MenuCatalog.Node node = menuCatalog.node(row.code());
            assertThat(node).as("菜单码 %s 必须在后端目录中", row.code()).isNotNull();
            assertThat(node.end().name()).as("%s end", row.code()).isEqualTo(row.end());
            assertThat(node.kind().name()).as("%s kind", row.code()).isEqualTo(row.kind());
            assertThat(node.parentCode()).as("%s parentCode", row.code()).isEqualTo(row.parentCode());
            assertThat(node.title()).as("%s title", row.code()).isEqualTo(row.title());
            assertThat(node.path()).as("%s path", row.code()).isEqualTo(row.path());
            assertThat(node.placement()).as("%s placement", row.code()).isEqualTo(row.placement());
            assertThat(node.locked()).as("%s locked", row.code()).isEqualTo(row.locked());
            assertThat(node.catalogCode()).as("%s catalogCode", row.code()).isEqualTo(row.catalogCode());
            assertThat(node.sortOrder()).as("%s sortOrder", row.code()).isEqualTo(row.sortOrder());
        }

        // 逐端计数：菜单节点 OMP 62 / WMS 55 / OMS 45，页内入口键 3（均属 OMP）
        assertThat(menuCatalog.all(PermissionCatalog.Tree.OMP)).hasSize(65);
        assertThat(menuCatalog.all(PermissionCatalog.Tree.WMS)).hasSize(55);
        assertThat(menuCatalog.all(PermissionCatalog.Tree.OMS)).hasSize(45);
        assertThat(menuCatalog.pageEntries(PermissionCatalog.Tree.OMP))
                .extracting(MenuCatalog.Node::code)
                .containsExactly("omp.tools.audit-logs", "omp.system.warning-messages", "omp.tools.source-platforms");
        assertThat(menuCatalog.pageEntries(PermissionCatalog.Tree.WMS)).isEmpty();
        assertThat(menuCatalog.pageEntries(PermissionCatalog.Tree.OMS)).isEmpty();
        // 树形完整性：一级节点数与前端菜单树一致（OMP 14 / WMS 11 / OMS 12）
        assertThat(menuCatalog.roots(PermissionCatalog.Tree.OMP)).hasSize(14);
        assertThat(menuCatalog.roots(PermissionCatalog.Tree.WMS)).hasSize(11);
        assertThat(menuCatalog.roots(PermissionCatalog.Tree.OMS)).hasSize(12);
    }

    @Test
    void mappedCatalogCodes_existInPermissionCatalogAsLevel1Or2() throws Exception {
        for (FixtureRow row : loadFixture()) {
            if (row.catalogCode() == null) {
                continue;
            }
            PermissionCatalog.Node target = permissionCatalog.node(row.catalogCode());
            assertThat(target).as("%s 对应目录码 %s 必须存在", row.code(), row.catalogCode()).isNotNull();
            assertThat(target.level()).as("%s 对应目录码 %s 层级", row.code(), row.catalogCode())
                    .isLessThanOrEqualTo(2);
            assertThat(target.tree().name()).as("%s 对应目录码树别", row.code()).isEqualTo(row.end());
        }
        // 无对应节点（catalogCode 为空）恰为前端基线的 3 个已知条目
        assertThat(loadFixture().stream().filter(r -> r.catalogCode() == null).map(FixtureRow::code).toList())
                .containsExactlyInAnyOrder("omp.product.serial-numbers", "oms.home", "oms.inventory");
    }

    @Test
    void catalogCodeCovers_chainSemanticsWithDotBoundaries() {
        assertThat(MenuCatalog.catalogCodeCovers(Set.of("OMP-1.1"), "OMP-1.1")).isTrue();
        assertThat(MenuCatalog.catalogCodeCovers(Set.of("OMP-1.1.3"), "OMP-1.1")).isTrue();
        assertThat(MenuCatalog.catalogCodeCovers(Set.of("OMP-1"), "OMP-1.1")).isTrue();
        // 序号点分边界不串扰（前端 menu-catalog.test.ts 同名用例同口径）
        assertThat(MenuCatalog.catalogCodeCovers(Set.of("OMP-12"), "OMP-1.2")).isFalse();
        assertThat(MenuCatalog.catalogCodeCovers(Set.of("OMP-1.2"), "OMP-12")).isFalse();
        assertThat(MenuCatalog.catalogCodeCovers(Set.of("OMP-12.1"), "OMP-1")).isFalse();
        // 异树不覆盖
        assertThat(MenuCatalog.catalogCodeCovers(Set.of("WMS-1"), "OMP-1")).isFalse();
    }
}
