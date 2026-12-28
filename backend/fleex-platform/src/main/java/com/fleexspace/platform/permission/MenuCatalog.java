package com.fleexspace.platform.permission;

import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 三端菜单目录（权威源）：菜单树 + 菜单节点 ↔ 权限目录节点对应关系。
 *
 * <p>背景：前端此前以本地 {@code menu-catalog.ts} 维护对应表（MENU_CATALOG_CODES），
 * 靠完备性断言与权限树清单人工对齐；本目录把映射收归后端权威——种子文件
 * {@code menu-catalog.tsv} 由前端基线（mock.ts 三端菜单树 + menu-catalog.ts 对应表）
 * 于 2026-12-09 机械提取逐项对齐：菜单节点 OMP 63 / WMS 55 / OMS 45 = 163（深挖三十九轮尾插 PDA设备管理 ↔ OMP-7.12），
 * 页内入口键 3（均属 OMP：审计日志 / 预警消息队列 / 来源平台维护，非菜单节点、
 * 经页内入口进入），合计 166 条。与前端基线的逐项比对由 fleex-app 测试
 * {@code MenuCatalogBaselineTest} 以夹具固化，任一侧变更须同步另一侧。
 *
 * <p>节点字段以前端现行目录为准绳：菜单码（语义码，如 {@code omp.customer.list}）、
 * 标题、路由、呈现位置（缺省左侧菜单 / {@code topbar} 顶栏入口）、套餐锁定标记、
 * 同级排序（种子行序）、对应权限目录节点码（{@link PermissionCatalog} 一级/二级码，
 * 可空——目录中无对应节点时呈现层不设门，授权边界仍在服务端各业务端点，规格 §8.2）。
 *
 * <p>过滤口径与前端 {@code filterMenusByCatalogGrants} 逐条同源（呈现层收口）：
 * 叶子——授权集含菜单码本身（骨架期自由字符串兼容）、或与对应目录节点同链覆盖
 * （相等 / 子孙 / 祖先，{@link #catalogCodeCovers}）、或无对应节点（恒显示）时可见；
 * 分组——授权集含菜单码本身或恰含其对应目录节点本身、或任一子节点可见时可见
 * （子孙级授予只经子项显形，不把分组撑成空壳）。
 */
@Component
public class MenuCatalog {

    public enum Kind { MENU, PAGE_ENTRY }

    /** 菜单节点：children 经 {@link #children(String)} 取得；sortOrder 为同级出现序（0 起）。 */
    public record Node(String code, PermissionCatalog.Tree end, Kind kind, String parentCode,
                       String title, String path, String placement, boolean locked,
                       String catalogCode, int sortOrder) {
    }

    /** 页内入口键的可见性判定结果（条目本身 + 是否可见）。 */
    public record PageEntryVisibility(Node entry, boolean visible) {
    }

    private final Map<String, Node> byCode = new LinkedHashMap<>();
    private final Map<String, List<Node>> childrenByParent = new LinkedHashMap<>();
    private final Map<PermissionCatalog.Tree, List<Node>> rootsByEnd = new LinkedHashMap<>();
    private final Map<PermissionCatalog.Tree, List<Node>> pageEntriesByEnd = new LinkedHashMap<>();
    private final Map<PermissionCatalog.Tree, List<Node>> allByEnd = new LinkedHashMap<>();

    public MenuCatalog() {
        load();
    }

    private void load() {
        Map<String, Integer> siblingCounters = new LinkedHashMap<>();
        try (InputStream in = getClass().getResourceAsStream("/menu-catalog.tsv")) {
            if (in == null) {
                throw new IllegalStateException("menu-catalog.tsv 不在 classpath");
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank() || line.startsWith("#")) {
                        continue;
                    }
                    String[] row = line.split("\t", -1);
                    if (row.length != 9) {
                        throw new IllegalStateException("menu-catalog.tsv 行列数不为 9: " + line);
                    }
                    PermissionCatalog.Tree end = PermissionCatalog.Tree.valueOf(row[0]);
                    Kind kind = Kind.valueOf(row[1]);
                    String code = row[2];
                    String parentCode = emptyToNull(row[3]);
                    int sortOrder = siblingCounters.merge(end + "|" + kind + "|" + parentCode, 1, Integer::sum) - 1;
                    Node node = new Node(code, end, kind, parentCode,
                            emptyToNull(row[4]), emptyToNull(row[5]), emptyToNull(row[6]),
                            "true".equals(row[7]), emptyToNull(row[8]), sortOrder);
                    if (byCode.put(code, node) != null) {
                        throw new IllegalStateException("menu-catalog.tsv 菜单码重复: " + code);
                    }
                    allByEnd.computeIfAbsent(end, k -> new ArrayList<>()).add(node);
                    if (kind == Kind.PAGE_ENTRY) {
                        pageEntriesByEnd.computeIfAbsent(end, k -> new ArrayList<>()).add(node);
                    } else if (parentCode == null) {
                        rootsByEnd.computeIfAbsent(end, k -> new ArrayList<>()).add(node);
                    } else {
                        childrenByParent.computeIfAbsent(parentCode, k -> new ArrayList<>()).add(node);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        // 父节点完整性：子行父码必须已登记（种子父行恒先于子行，此处兜底校验）
        for (Node node : byCode.values()) {
            if (node.kind() == Kind.MENU && node.parentCode() != null && !byCode.containsKey(node.parentCode())) {
                throw new IllegalStateException("menu-catalog.tsv 父菜单码未登记: " + node.parentCode());
            }
        }
    }

    private static String emptyToNull(String s) {
        return s == null || s.isEmpty() ? null : s;
    }

    public int totalCount() {
        return byCode.size();
    }

    public Node node(String code) {
        return byCode.get(code);
    }

    /** 某端全部条目（菜单节点 + 页内入口键，种子顺序）。 */
    public List<Node> all(PermissionCatalog.Tree end) {
        return List.copyOf(allByEnd.getOrDefault(end, List.of()));
    }

    /** 某端菜单一级节点（种子顺序）。 */
    public List<Node> roots(PermissionCatalog.Tree end) {
        return List.copyOf(rootsByEnd.getOrDefault(end, List.of()));
    }

    public List<Node> children(String parentCode) {
        return childrenByParent.getOrDefault(parentCode, List.of());
    }

    /** 某端页内入口键（种子顺序）。 */
    public List<Node> pageEntries(PermissionCatalog.Tree end) {
        return List.copyOf(pageEntriesByEnd.getOrDefault(end, List.of()));
    }

    /**
     * 目录码同链覆盖判定（前端 catalogCodeCovers 逐条同源）：授权集任一码与目标码
     * 相等、为其子孙或为其祖先即覆盖；点分层级带点边界，序号不串扰
     * （OMP-12 与 OMP-1.2 互不覆盖）。
     */
    public static boolean catalogCodeCovers(Set<String> granted, String catalogCode) {
        for (String code : granted) {
            if (code.equals(catalogCode)
                    || code.startsWith(catalogCode + ".")
                    || catalogCode.startsWith(code + ".")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 按授权集（权限目录节点码集，可含骨架期自由字符串）过滤某端菜单树，
     * 口径见类注（与前端 filterMenusByCatalogGrants 逐条同源）。
     * 返回节点为原目录节点（children 关系经 {@link #children(String)} 另行展开，
     * 过滤结果以 {@link FilteredNode} 树形承载）。
     */
    public List<FilteredNode> filterMenus(PermissionCatalog.Tree end, Set<String> granted) {
        return filterNodes(roots(end), granted);
    }

    /** 过滤后的菜单树节点（children 已按同一规则过滤）。 */
    public record FilteredNode(Node node, List<FilteredNode> children) {
    }

    private List<FilteredNode> filterNodes(List<Node> nodes, Set<String> granted) {
        List<FilteredNode> result = new ArrayList<>();
        for (Node node : nodes) {
            List<Node> rawChildren = children(node.code());
            if (!rawChildren.isEmpty()) {
                List<FilteredNode> children = filterNodes(rawChildren, granted);
                if (groupGranted(node, granted) || !children.isEmpty()) {
                    result.add(new FilteredNode(node, children));
                }
            } else if (leafGranted(node, granted) || node.catalogCode() == null) {
                result.add(new FilteredNode(node, List.of()));
            }
        }
        return result;
    }

    private boolean groupGranted(Node node, Set<String> granted) {
        if (granted.contains(node.code())) {
            return true;
        }
        return node.catalogCode() != null && granted.contains(node.catalogCode());
    }

    private boolean leafGranted(Node node, Set<String> granted) {
        if (granted.contains(node.code())) {
            return true;
        }
        return node.catalogCode() != null && catalogCodeCovers(granted, node.catalogCode());
    }

    /** 页内入口键可见性：按叶子口径判定（无对应节点恒可见）。 */
    public List<PageEntryVisibility> pageEntryVisibilities(PermissionCatalog.Tree end, Set<String> granted) {
        return pageEntries(end).stream()
                .map(entry -> new PageEntryVisibility(entry,
                        leafGranted(entry, granted) || entry.catalogCode() == null))
                .toList();
    }

    /** 全量可见（OMS 管理员直通口径）：菜单树不过滤、页内入口键全可见。 */
    public List<FilteredNode> fullMenus(PermissionCatalog.Tree end) {
        return roots(end).stream().map(this::unfiltered).toList();
    }

    private FilteredNode unfiltered(Node node) {
        return new FilteredNode(node, children(node.code()).stream().map(this::unfiltered).toList());
    }

    public List<PageEntryVisibility> fullPageEntryVisibilities(PermissionCatalog.Tree end) {
        return pageEntries(end).stream().map(entry -> new PageEntryVisibility(entry, true)).toList();
    }
}
