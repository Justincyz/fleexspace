package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.platform.permission.PermissionCatalog;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * OMS：权限树目录只读枚举（OMS 账号/角色管理 REST 面补齐包，契约 OMS v1.0.12）。
 * QA 自动化 B8 缺口①：OMS 权限树（348 节点）此前无枚举面，TC-WP01-001 的 OMS 树计数
 * 无法黑盒钉死。本端点把 {@link PermissionCatalog} 的 OMS 树原样下发（扁平节点表 +
 * 分级计数），供角色配置勾选与计数核对；目录为静态口径数据，不含任何账号信息，
 * 任意已登录 OMS 账号可读（鉴权由令牌过滤器统一把守）。
 */
@RestController
@RequestMapping("/api/oms/permissions")
public class OmsPermissionCatalogController {

    private final PermissionCatalog permissionCatalog;

    public OmsPermissionCatalogController(PermissionCatalog permissionCatalog) {
        this.permissionCatalog = permissionCatalog;
    }

    public record NodeView(String code, int level, String name, String parentCode) {
    }

    /** OMS 权限树全量视图：total 与分级计数（level1/2/3）+ 扁平节点表（目录顺序）。 */
    public record PermissionTreeView(String tree, long total, long level1Count, long level2Count,
                                     long level3Count, List<NodeView> nodes) {
    }

    @GetMapping("/tree")
    public ApiResponse<PermissionTreeView> tree() {
        PermissionCatalog.Tree tree = PermissionCatalog.Tree.OMS;
        List<NodeView> nodes = new java.util.ArrayList<>();
        collect(PermissionCatalog.Tree.OMS, nodes);
        return ApiResponse.ok(new PermissionTreeView(tree.name(),
                permissionCatalog.count(tree),
                permissionCatalog.count(tree, 1),
                permissionCatalog.count(tree, 2),
                permissionCatalog.count(tree, 3),
                nodes));
    }

    /** 按目录顺序（一级 → 其子孙，深度优先）展开整棵树，与目录文件顺序一致。 */
    private void collect(PermissionCatalog.Tree tree, List<NodeView> out) {
        for (PermissionCatalog.Node root : permissionCatalog.roots()) {
            if (root.tree() == tree) {
                append(root, out);
            }
        }
    }

    private void append(PermissionCatalog.Node node, List<NodeView> out) {
        out.add(new NodeView(node.code(), node.level(), node.name(), node.parentCode()));
        for (PermissionCatalog.Node child : permissionCatalog.children(node.code())) {
            append(child, out);
        }
    }
}
