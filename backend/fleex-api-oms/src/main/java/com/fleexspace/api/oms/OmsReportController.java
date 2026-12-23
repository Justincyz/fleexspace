package com.fleexspace.api.oms;

import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inventory.service.InventoryReportService;
import com.fleexspace.inventory.service.OmsScopedStockService;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.domain.OmsRole;
import com.fleexspace.platform.permission.PermissionCatalog;
import com.fleexspace.platform.service.OmsAccountService;
import com.fleexspace.platform.service.OmsRoleService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;

/**
 * OMS：产品库存报表页（/report/stock 的服务端落点）。
 *
 * <p>TC-WP01-005 / 规格 §8.2：菜单隐藏 ≠ 权限——无「产品库存」菜单的账号直链访问本接口，
 * 服务端必须拦截（403 FORBIDDEN），不得仅靠前端不展示菜单。领星原行为是直链可达（缺陷 #16），
 * 复刻在此做服务端校验：账号角色菜单权限须含权限树「仓储服务 / 产品库存」节点（或其任一子节点）。
 *
 * <p>骨架期以 account 参数标识当前账号（与 OmsProfileController 同口径）；
 * 正式鉴权接入后改为从会话令牌取账号，校验逻辑不变。
 */
@RestController
@RequestMapping("/api/oms/report")
public class OmsReportController {

    private final OmsAccountService accountService;
    private final OmsRoleService roleService;
    private final PermissionCatalog permissionCatalog;
    private final InventoryReportService reportService;
    private final OmsScopedStockService scopedStockService;

    public OmsReportController(OmsAccountService accountService,
                               OmsRoleService roleService,
                               PermissionCatalog permissionCatalog,
                               InventoryReportService reportService,
                               OmsScopedStockService scopedStockService) {
        this.accountService = accountService;
        this.roleService = roleService;
        this.permissionCatalog = permissionCatalog;
        this.reportService = reportService;
        this.scopedStockService = scopedStockService;
    }

    @GetMapping("/stock")
    public ApiResponse<Map<String, Object>> stock(@RequestHeader("X-Tenant-Id") Long tenantId,
                                                  @RequestParam String account) {
        OmsAccount acc = accountService.getAccount(tenantId, account);
        assertHasMenu(tenantId, acc, "产品库存", "仓储服务", "产品库存");
        // D-50-01 顺带补齐库存卡数据面（此前为空壳探针）：OMS 口径在库含锁定 + 在途
        // （TC-WP10-007），仓库范围按账号生效集合收窄（TC-WP01-004），客户由账号定界。
        OmsScopedStockService.StockSummary summary =
                scopedStockService.stockSummaryForAccount(tenantId, acc);
        return ApiResponse.ok(Map.of(
                "account", acc.getAccount(),
                "customerId", acc.getCustomerId(),
                "report", "stock",
                "stockInWarehouse", summary.stockInWarehouse(),
                "stockInTransit", summary.stockInTransit(),
                "stockTotalOmsCaliber", summary.stockTotalOmsCaliber(),
                // WP-10 盘点 #1：OMS 可用 SKU = 已审核在册产品数（规格 §6.1/§9.2，
                // 客户口径、退役/驳回不计、子账号仓库权限不收窄产品主数据口径）。
                "approvedProductCount", scopedStockService.approvedSkuCount(tenantId, acc.getCustomerId())));
    }

    /**
     * 逐产品全量库存行（契约缺口三面，frontend §103）：仓 × 产品粒度
     * （可用/锁定/总/在途/次品/主库位），客户由账号定界、仓库范围按账号
     * 生效集合收窄，warehouseId 可选指定单仓；菜单守卫同 /stock 口径。
     */
    @GetMapping("/stock/products")
    public ApiResponse<java.util.List<OmsScopedStockService.ProductStockRow>> stockProducts(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam String account,
            @RequestParam(required = false) Long warehouseId) {
        OmsAccount acc = accountService.getAccount(tenantId, account);
        assertHasMenu(tenantId, acc, "产品库存", "仓储服务", "产品库存");
        return ApiResponse.ok(scopedStockService.productStockRows(tenantId, acc, warehouseId));
    }

    /**
     * 库存分析（期间统计，报表 F4 口径补全）：客户范围由账号定界（不接受自报 customerId），
     * 窗口 [from, to] 必填。响应含明细行（正品/次品分行）、合计行（= 明细逐列之和）
     * 与 anomalies 异常清单（负统计值行，页面标记的后端落点）。
     * 服务端权限校验同 /stock 口径：无「库存流水分析」菜单的子账号直链访问回 403。
     */
    @GetMapping("/inventory-analysis")
    public ApiResponse<InventoryReportService.PeriodAnalysis> inventoryAnalysis(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam String account,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(required = false) Long warehouseId,
            @RequestParam(required = false) Long productId) {
        OmsAccount acc = accountService.getAccount(tenantId, account);
        assertHasMenu(tenantId, acc, "库存流水分析", "统计分析", "库存流水分析");
        // 深挖十五轮：按子账号生效仓库范围收窄（此前漏收窄，可越仓看数）
        return ApiResponse.ok(reportService.periodAnalysis(
                tenantId, acc.getCustomerId(), warehouseId, productId, from, to,
                scopedStockService.effectiveWarehouseIds(tenantId, acc)));
    }

    /**
     * 库龄分析（报表 F4 口径补全）：客户范围由账号定界；asOf 缺省为当日（UTC）。
     * 明细行按 客户 × 仓 × 产品 × 质量 分行（次品单独列行），合计行 = 明细逐列之和。
     */
    @GetMapping("/age-analysis")
    public ApiResponse<InventoryReportService.AgeAnalysis> ageAnalysis(
            @RequestHeader("X-Tenant-Id") Long tenantId,
            @RequestParam String account,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
            @RequestParam(required = false) Long warehouseId,
            @RequestParam(required = false) Long productId) {
        OmsAccount acc = accountService.getAccount(tenantId, account);
        assertHasMenu(tenantId, acc, "库龄分析", "统计分析", "库龄分析");
        return ApiResponse.ok(reportService.ageAnalysis(
                tenantId, acc.getCustomerId(), warehouseId, productId,
                asOf == null ? LocalDate.now(ZoneOffset.UTC) : asOf,
                scopedStockService.effectiveWarehouseIds(tenantId, acc)));
    }

    /** 服务端权限校验：管理员直通；子账号查其角色菜单权限是否含目标节点/子节点/祖先节点。 */
    private void assertHasMenu(Long tenantId, OmsAccount acc, String label, String... nodePath) {
        if (acc.getType() == OmsAccount.Type.ADMIN) {
            return;
        }
        PermissionCatalog.Node node = permissionCatalog.findByPath(PermissionCatalog.Tree.OMS, nodePath);
        boolean allowed = false;
        if (acc.getOmsRoleId() != null && node != null) {
            OmsRole role = roleService.getRole(tenantId, acc.getOmsRoleId());
            for (String granted : role.getMenuPermissions()) {
                if (granted.equals(node.code())
                        || permissionCatalog.descendants(node.code()).stream()
                                .anyMatch(d -> d.code().equals(granted))
                        || isAncestorOf(granted, node.code())) {
                    allowed = true;
                    break;
                }
            }
        }
        if (!allowed) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权限：当前账号无" + label + "菜单");
        }
    }

    /** 选中的是产品库存的祖先节点（如「仓储服务」）时，级联口径下同样放行。 */
    private boolean isAncestorOf(String grantedCode, String nodeCode) {
        PermissionCatalog.Node granted = permissionCatalog.node(grantedCode);
        if (granted == null) {
            return false;
        }
        return permissionCatalog.descendants(grantedCode).stream()
                .anyMatch(d -> d.code().equals(nodeCode));
    }
}
