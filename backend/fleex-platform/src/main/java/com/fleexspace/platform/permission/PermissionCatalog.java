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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 三端权限树目录（规格 §8.1 / 批次 L2 实测枚举《权限树完整清单》）。
 *
 * <p>种子文件 {@code permission-catalog.tsv} 由清单生成，领星实测基线与规格 §8.1 一致：
 * OMP 418（一级 15 / 二级 58 / 按钮 345）、WMS 509（14 / 75 / 420）、OMS 348（17 / 50 / 281），
 * 合计 1,275 节点。深挖三十八轮增量（飞思博自有面）：OMP 系统设置/PDA设备管理
 * （二级 1 + 按钮 6，尾插不 renumber 既有代码），OMP 425（15/59/351），合计 1,282。
 * 三棵树相互独立（代码空间以树名为前缀，互不串扰）。
 *
 * <p>节点代码 = {@code <树>-<一级序号>[.<二级序号>[.<按钮序号>]]}，如 {@code OMP-1}、{@code OMP-1.1}、
 * {@code OMP-1.1.3}，由清单顺序决定、稳定不变。角色勾选父级时级联展开全部子孙节点
 * （{@link #expandSelection}），对应 TC-WP01-001 的「勾选父级级联子项」口径。
 */
@Component
public class PermissionCatalog {

    public enum Tree { OMP, WMS, OMS }

    /** 权限节点：level 1 = 一级、2 = 二级、3 = 按钮级。 */
    public record Node(String code, Tree tree, int level, String name, String parentCode) {
        public boolean isLeaf() {
            return level == 3;
        }
    }

    private final Map<String, Node> byCode = new LinkedHashMap<>();
    private final Map<String, List<Node>> childrenByParent = new LinkedHashMap<>();
    private final List<Node> roots = new ArrayList<>();

    public PermissionCatalog() {
        load();
    }

    private void load() {
        List<String[]> rows = new ArrayList<>();
        try (InputStream in = getClass().getResourceAsStream("/permission-catalog.tsv")) {
            if (in == null) {
                throw new IllegalStateException("permission-catalog.tsv 不在 classpath");
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank() || line.startsWith("#")) {
                        continue;
                    }
                    rows.add(line.split("\t", -1));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        // 按文档顺序用序号生成代码；层级栈维护当前父节点
        Map<Tree, int[]> counters = new LinkedHashMap<>();
        Node[] stack = new Node[4];
        for (String[] row : rows) {
            Tree tree = Tree.valueOf(row[0]);
            int level = Integer.parseInt(row[1]);
            String name = row[2];
            int[] c = counters.computeIfAbsent(tree, t -> new int[4]);
            c[level]++;
            for (int deeper = level + 1; deeper <= 3; deeper++) {
                c[deeper] = 0;
            }
            String code = switch (level) {
                case 1 -> tree.name() + "-" + c[1];
                case 2 -> tree.name() + "-" + c[1] + "." + c[2];
                default -> tree.name() + "-" + c[1] + "." + c[2] + "." + c[3];
            };
            Node parent = level == 1 ? null : stack[level - 1];
            Node node = new Node(code, tree, level, name, parent == null ? null : parent.code());
            byCode.put(code, node);
            if (parent == null) {
                roots.add(node);
            } else {
                childrenByParent.computeIfAbsent(parent.code(), k -> new ArrayList<>()).add(node);
            }
            stack[level] = node;
        }
    }

    public int totalCount() {
        return byCode.size();
    }

    public long count(Tree tree) {
        return byCode.values().stream().filter(n -> n.tree() == tree).count();
    }

    public long count(Tree tree, int level) {
        return byCode.values().stream().filter(n -> n.tree() == tree && n.level() == level).count();
    }

    public Node node(String code) {
        return byCode.get(code);
    }

    public boolean contains(String code) {
        return byCode.containsKey(code);
    }

    public List<Node> children(String parentCode) {
        return childrenByParent.getOrDefault(parentCode, List.of());
    }

    public List<Node> roots() {
        return List.copyOf(roots);
    }

    /** 按 一级名[/二级名[/按钮名]] 路径查找节点（同名取第一个命中）。 */
    public Node findByPath(Tree tree, String... names) {
        List<Node> scope = roots.stream().filter(n -> n.tree() == tree).toList();
        Node current = null;
        for (String name : names) {
            current = scope.stream().filter(n -> n.name().equals(name)).findFirst().orElse(null);
            if (current == null) {
                return null;
            }
            scope = children(current.code());
        }
        return current;
    }

    /** 全部子孙节点（含跨级，不含自身）。 */
    public List<Node> descendants(String code) {
        List<Node> out = new ArrayList<>();
        collect(code, out);
        return out;
    }

    private void collect(String code, List<Node> out) {
        for (Node child : children(code)) {
            out.add(child);
            collect(child.code(), out);
        }
    }

    /**
     * 角色勾选级联：把选中集合展开为「选中 ∪ 全部子孙」。
     * 不在目录中的自由字符串原样保留（骨架期角色曾用自由节点名，不因此失效）。
     */
    public Set<String> expandSelection(Set<String> selected) {
        Set<String> out = new LinkedHashSet<>();
        if (selected == null) {
            return out;
        }
        for (String code : selected) {
            out.add(code);
            if (byCode.containsKey(code)) {
                for (Node d : descendants(code)) {
                    out.add(d.code());
                }
            }
        }
        return out;
    }
}
