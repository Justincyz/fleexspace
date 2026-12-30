package com.fleexspace.billing.dashboard;

import com.fleexspace.common.jpa.AdvisoryLock;
import org.springframework.beans.factory.annotation.Autowired;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.billing.dashboard.DashboardFieldCatalog.End;
import com.fleexspace.billing.dashboard.DashboardFieldCatalog.FieldDef;
import com.fleexspace.billing.domain.DashboardConfig;
import com.fleexspace.billing.repo.DashboardConfigRepository;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inventory.service.InTransitQtyPort;
import com.fleexspace.platform.service.AuditService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Query;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 看板字段目录/勾选配置/取值面（决策 D0017 B5 / 补丁 P0017 / 规格 §9.2）。
 *
 * <p>三端同源同一字段目录（{@link DashboardFieldCatalog}），不各端自维护
 * 字段集；范围口径同首页：OMP 全租户（ALL_TENANT）、WMS 当前仓库
 * （WAREHOUSE）、OMS 本客户且子账号按生效仓库范围收窄（CUSTOMER）。
 * 勾选配置按（端 × 归属）保存：OMS=客户账号、OMP=租户、WMS=仓库；
 * 无保存记录回目录默认勾选（customized=false 明示）。
 *
 * <p>取值：显式 keys 优先；未给 keys 按保存配置的可见项（顺序同配置）；
 * 无配置按默认可见项。区间默认近 7 日、服务端日期归日（同 D0016 首页
 * 口径）；公式字段分母为 0 时 value=null 并在 note 明示，不臆造数字；
 * 人效字段采集面未定 value=null + valueStatus=NOT_COLLECTED 明示。
 * 报表负值维持响应级 anomaly 标记（P0017），不另设预警条件类型。
 */
@Service
public class DashboardService {

    @Autowired AdvisoryLock advisoryLock;

    public record ConfigItem(String key, boolean visible, int sortOrder,
                             Map<String, Object> params) {
    }

    public record DashboardConfigView(String end, String ownerKey, boolean customized,
                                      List<ConfigItem> items) {
    }

    public record FieldCatalogView(String end, List<FieldDef> fields) {
    }

    public record CurrencyAmount(String currency, BigDecimal amount, long documentCount) {
    }

    public record FieldValue(String key, String name, String unit, String valueType,
                             BigDecimal value, List<CurrencyAmount> valuesByCurrency,
                             String valueStatus, String note, boolean anomaly) {
    }

    public record DashboardValues(String end, String scope, Long warehouseId, Long customerId,
                                  LocalDate from, LocalDate to, String serverTimezone,
                                  String dayAttribution, List<FieldValue> values) {
    }

    /** 取值范围：warehouseIds=null 不限仓，空集=无可见仓（恒 0）；customerId=null 全客户。 */
    public record Scope(End end, String scopeLabel, Long warehouseId, Long customerId,
                        Collection<Long> warehouseIds, boolean includeGenericFees,
                        String ownerKey) {
    }

    private static final int MAX_RANGE_DAYS = 366;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @PersistenceContext
    private EntityManager em;

    private final DashboardConfigRepository configRepository;
    private final ObjectProvider<InTransitQtyPort> inTransitQtyPort;
    private final AuditService auditService;

    public DashboardService(DashboardConfigRepository configRepository,
                            ObjectProvider<InTransitQtyPort> inTransitQtyPort,
                            AuditService auditService) {
        this.configRepository = configRepository;
        this.inTransitQtyPort = inTransitQtyPort;
        this.auditService = auditService;
    }

    public FieldCatalogView fields(End end) {
        return new FieldCatalogView(end.name(), DashboardFieldCatalog.forEnd(end));
    }

    @Transactional(readOnly = true)
    public DashboardConfigView config(Long tenantId, End end, String ownerKey) {
        return configRepository.findByTenantIdAndEndCodeAndOwnerKey(tenantId, end.name(), ownerKey)
                .map(saved -> new DashboardConfigView(end.name(), ownerKey, true,
                        parseItems(saved.getItemsJson())))
                .orElseGet(() -> new DashboardConfigView(end.name(), ownerKey, false,
                        defaultItems(end)));
    }

    @Transactional
    public DashboardConfigView saveConfig(Long tenantId, End end, String ownerKey,
                                          List<ConfigItem> items) {
        if (items == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "看板配置 items 不能为空");
        }
        Set<String> applicable = DashboardFieldCatalog.keysForEnd(end);
        Set<String> seen = new java.util.HashSet<>();
        List<ConfigItem> normalized = new ArrayList<>();
        for (ConfigItem item : items) {
            if (item == null || item.key() == null || item.key().isBlank()) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, "看板字段 key 不能为空");
            }
            if (DashboardFieldCatalog.byKey(item.key()) == null) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "看板字段不在目录内：" + item.key());
            }
            if (!applicable.contains(item.key())) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "看板字段不适用于本端（" + end.name() + "）：" + item.key());
            }
            if (!seen.add(item.key())) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "看板字段重复勾选：" + item.key());
            }
            validateParams(DashboardFieldCatalog.byKey(item.key()),
                    item.params() == null ? Map.of() : item.params());
            normalized.add(new ConfigItem(item.key(), item.visible(), item.sortOrder(),
                    item.params() == null ? Map.of() : item.params()));
        }
        normalized.sort(Comparator.comparingInt(ConfigItem::sortOrder));
        advisoryLock.lock("dashboard-config:" + tenantId + ":" + end.name() + ":" + ownerKey); // 深挖五十五
        DashboardConfig saved = configRepository
                .findByTenantIdAndEndCodeAndOwnerKey(tenantId, end.name(), ownerKey)
                .orElseGet(() -> {
                    DashboardConfig created = new DashboardConfig();
                    created.setTenantId(tenantId);
                    created.setEndCode(end.name());
                    created.setOwnerKey(ownerKey);
                    return created;
                });
        saved.setItemsJson(writeItems(normalized));
        configRepository.save(saved);
        auditService.record(tenantId, end == End.OMS ? "OMS_ACCOUNT" : "EMPLOYEE", ownerKey,
                "DASHBOARD_CONFIG_UPDATED", "DashboardConfig", end.name() + ":" + ownerKey,
                "visibleKeys=" + normalized.stream().filter(ConfigItem::visible)
                        .map(ConfigItem::key).toList());
        return new DashboardConfigView(end.name(), ownerKey, true, normalized);
    }

    /**
     * 深挖十六轮：看板参数保存期校验——未知参数、整数参数越界、枚举参数非法
     * 一律明示拒绝，不静默落库后取值面忽略/误读。
     */
    private void validateParams(FieldDef def, Map<String, Object> params) {
        Map<String, DashboardFieldCatalog.ParamDef> allowed = new java.util.HashMap<>();
        def.configurableParams().forEach(pd -> allowed.put(pd.name(), pd));
        for (Map.Entry<String, Object> e : params.entrySet()) {
            DashboardFieldCatalog.ParamDef pd = allowed.get(e.getKey());
            if (pd == null) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "看板字段 " + def.key() + " 无可配参数 " + e.getKey());
            }
            if ("INTEGER".equals(pd.type())) {
                int value = intParam(params, e.getKey(), 0);
                int max = switch (e.getKey()) {
                    case "windowDays" -> MAX_RANGE_DAYS;
                    case "overdueHours" -> 8760;
                    default -> 3650;
                };
                if (value < (e.getKey().equals("windowDays") ? 1 : 0) || value > max) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED,
                            "看板字段参数 " + e.getKey() + " 超出合法范围: " + value);
                }
            } else if ("ENUM".equals(pd.type())
                    && !"INCURRED".equals(String.valueOf(e.getValue()))
                    && !"SETTLED".equals(String.valueOf(e.getValue()))) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "看板字段参数 " + e.getKey() + " 取值非法: " + e.getValue());
            }
        }
    }

    @Transactional(readOnly = true)
    public DashboardValues values(Long tenantId, Scope scope, LocalDate from, LocalDate to,
                                  List<String> requestedKeys) {
        ZoneId serverZone = ZoneId.systemDefault();
        LocalDate[] range = resolveRange(from, to, serverZone);
        List<ConfigItem> items = resolveItems(tenantId, scope, requestedKeys);
        Ctx ctx = new Ctx(tenantId, scope, range[0], range[1], serverZone, from != null || to != null);
        List<FieldValue> values = new ArrayList<>();
        for (ConfigItem item : items) {
            FieldDef def = DashboardFieldCatalog.byKey(item.key());
            values.add(compute(ctx, def, item.params() == null ? Map.of() : item.params()));
        }
        return new DashboardValues(scope.end().name(), scope.scopeLabel(), scope.warehouseId(),
                scope.customerId(), range[0], range[1], serverZone.getId(), "SERVER_DATE", values);
    }

    private List<ConfigItem> defaultItems(End end) {
        return DashboardFieldCatalog.forEnd(end).stream()
                .filter(FieldDef::defaultVisible)
                .sorted(Comparator.comparingInt(FieldDef::defaultSortOrder))
                .map(d -> new ConfigItem(d.key(), true, d.defaultSortOrder(), Map.of()))
                .toList();
    }

    private List<ConfigItem> resolveItems(Long tenantId, Scope scope, List<String> requestedKeys) {
        if (requestedKeys != null && !requestedKeys.isEmpty()) {
            Set<String> applicable = DashboardFieldCatalog.keysForEnd(scope.end());
            List<ConfigItem> items = new ArrayList<>();
            int sort = 0;
            for (String key : requestedKeys) {
                if (DashboardFieldCatalog.byKey(key) == null) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED,
                            "看板字段不在目录内：" + key);
                }
                if (!applicable.contains(key)) {
                    throw new BizException(ErrorCode.VALIDATION_FAILED,
                            "看板字段不适用于本端（" + scope.end().name() + "）：" + key);
                }
                items.add(new ConfigItem(key, true, ++sort, Map.of()));
            }
            return items;
        }
        DashboardConfigView config = config(tenantId, scope.end(), scope.ownerKey());
        return config.items().stream().filter(ConfigItem::visible).toList();
    }

    private LocalDate[] resolveRange(LocalDate from, LocalDate to, ZoneId serverZone) {
        LocalDate today = LocalDate.now(serverZone);
        LocalDate resolvedFrom = from;
        LocalDate resolvedTo = to;
        if (resolvedFrom == null && resolvedTo == null) {
            resolvedTo = today;
            resolvedFrom = today.minusDays(6);
        } else if (resolvedFrom == null) {
            resolvedFrom = resolvedTo.minusDays(6);
        } else if (resolvedTo == null) {
            resolvedTo = resolvedFrom.plusDays(6);
        }
        if (resolvedTo.isBefore(resolvedFrom)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "区间结束日期不能早于起始日期");
        }
        if (ChronoUnit.DAYS.between(resolvedFrom, resolvedTo) + 1 > MAX_RANGE_DAYS) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "自定义区间最长 " + MAX_RANGE_DAYS + " 日");
        }
        return new LocalDate[]{resolvedFrom, resolvedTo};
    }

    // ---------- 取值上下文与通用查询 ----------

    private record Ctx(Long tenantId, Scope scope, LocalDate from, LocalDate to, ZoneId zone,
                       boolean explicitRange) {
        Instant fromInstant() { return from.atStartOfDay(zone).toInstant(); }
        Instant toExclusiveInstant() { return to.plusDays(1).atStartOfDay(zone).toInstant(); }
        long rangeDays() { return ChronoUnit.DAYS.between(from, to) + 1; }
        boolean noVisibleWarehouse() {
            return scope.warehouseIds() != null && scope.warehouseIds().isEmpty();
        }
    }

    /** 范围过滤片段：customerId / warehouseId 列名由调用方给（实体别名已含）。 */
    private String scopeWhere(Ctx ctx, String customerColumn, String warehouseColumn,
                              Map<String, Object> params) {
        StringBuilder where = new StringBuilder();
        if (customerColumn != null && ctx.scope().customerId() != null) {
            where.append(" and ").append(customerColumn).append(" = :customerId");
            params.put("customerId", ctx.scope().customerId());
        }
        if (warehouseColumn != null && ctx.scope().warehouseIds() != null) {
            where.append(" and ").append(warehouseColumn).append(" in :warehouseIds");
            params.put("warehouseIds", ctx.scope().warehouseIds());
        }
        return where.toString();
    }

    private Query query(String jpql, Ctx ctx, Map<String, Object> params) {
        Query q = em.createQuery(jpql);
        q.setParameter("tenantId", ctx.tenantId());
        params.forEach(q::setParameter);
        return q;
    }

    private long count(Ctx ctx, String entity, String alias, String customerColumn,
                       String warehouseColumn, String extraWhere, Map<String, Object> params) {
        if (ctx.noVisibleWarehouse() && warehouseColumn != null) {
            return 0;
        }
        String jpql = "select count(" + alias + ") from " + entity + " " + alias
                + " where " + alias + ".tenantId = :tenantId"
                + scopeWhere(ctx, customerColumn, warehouseColumn, params)
                + (extraWhere == null ? "" : " and " + extraWhere);
        return ((Number) query(jpql, ctx, params).getSingleResult()).longValue();
    }

    private long sumLong(Ctx ctx, String selectExpr, String entity, String alias,
                         String customerColumn, String warehouseColumn,
                         String extraWhere, Map<String, Object> params) {
        if (ctx.noVisibleWarehouse() && warehouseColumn != null) {
            return 0;
        }
        String jpql = "select coalesce(sum(" + selectExpr + "), 0) from " + entity + " " + alias
                + " where " + alias + ".tenantId = :tenantId"
                + scopeWhere(ctx, customerColumn, warehouseColumn, params)
                + (extraWhere == null ? "" : " and " + extraWhere);
        return ((Number) query(jpql, ctx, params).getSingleResult()).longValue();
    }

    private Map<String, Object> rangeParams(Ctx ctx) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("fromInstant", ctx.fromInstant());
        params.put("toExclusive", ctx.toExclusiveInstant());
        return params;
    }

    private int intParam(Map<String, Object> params, String name, int defaultValue) {
        Object raw = params.get(name);
        if (raw == null) {
            return defaultValue;
        }
        if (raw instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "看板字段参数 " + name + " 须为整数：" + raw);
        }
    }

    // ---------- 逐字段取值 ----------

    private FieldValue compute(Ctx ctx, FieldDef def, Map<String, Object> params) {
        if ("NOT_COLLECTED".equals(def.valueStatus())) {
            return new FieldValue(def.key(), def.name(), def.unit(), def.valueType(), null,
                    null, "NOT_COLLECTED", "作业人归属采集面未定（D0016 本期不做），字段已入目录待采集面", false);
        }
        return switch (def.key()) {
            case "inbound_order_count" -> num(def, count(ctx, "InboundOrder", "o",
                    "o.customerId", "o.warehouseId",
                    "o.createdAt >= :fromInstant and o.createdAt < :toExclusive", rangeParams(ctx)));
            case "outbound_order_count" -> num(def, count(ctx, "OutboundOrder", "o",
                    "o.customerId", "o.warehouseId",
                    "o.createdAt >= :fromInstant and o.createdAt < :toExclusive", rangeParams(ctx)));
            case "inbound_completed_count" -> num(def, count(ctx, "InboundOrder", "o",
                    "o.customerId", "o.warehouseId",
                    "o.status = com.fleexspace.inbound.domain.InboundOrder.Status.COMPLETED"
                            + " and o.createdAt >= :fromInstant and o.createdAt < :toExclusive",
                    rangeParams(ctx)));
            case "outbound_shipped_count" -> num(def, count(ctx, "OutboundOrder", "o",
                    "o.customerId", "o.warehouseId",
                    "o.wmsStatus = com.fleexspace.outbound.domain.OutboundOrder.WmsStatus.SHIPPED"
                            + " and o.createdAt >= :fromInstant and o.createdAt < :toExclusive",
                    rangeParams(ctx)));
            case "outbound_cancelled_count" -> num(def, count(ctx, "OutboundOrder", "o",
                    "o.customerId", "o.warehouseId",
                    "o.omsStatus = com.fleexspace.outbound.domain.OutboundOrder.OmsStatus.CANCELLED"
                            + " and o.createdAt >= :fromInstant and o.createdAt < :toExclusive",
                    rangeParams(ctx)));
            case "return_order_count" -> num(def, count(ctx, "ReturnOrder", "o",
                    "o.customerId", "o.warehouseId",
                    "o.createdAt >= :fromInstant and o.createdAt < :toExclusive", rangeParams(ctx)));
            case "pending_receiving_count" -> num(def, count(ctx, "InboundOrder", "o",
                    "o.customerId", "o.warehouseId",
                    "o.status in (com.fleexspace.inbound.domain.InboundOrder.Status.SUBMITTED,"
                            + " com.fleexspace.inbound.domain.InboundOrder.Status.RECEIVING)",
                    new LinkedHashMap<>()));
            case "pending_putaway_count" -> num(def, pendingPutaway(ctx));
            case "pending_outbound_count" -> num(def, count(ctx, "OutboundOrder", "o",
                    "o.customerId", "o.warehouseId",
                    "o.wmsStatus in (com.fleexspace.outbound.domain.OutboundOrder.WmsStatus.PENDING,"
                            + " com.fleexspace.outbound.domain.OutboundOrder.WmsStatus.PICKING,"
                            + " com.fleexspace.outbound.domain.OutboundOrder.WmsStatus.PENDING_REVIEW,"
                            + " com.fleexspace.outbound.domain.OutboundOrder.WmsStatus.PENDING_OUTBOUND)",
                    new LinkedHashMap<>()));
            case "stock_total_qty" -> num(def, sumLong(ctx, "i.qtyTotal", "Inventory", "i",
                    "i.customerId", "i.warehouseId", null, new LinkedHashMap<>()));
            case "stock_available_qty" -> num(def, sumLong(ctx, "i.qtyAvailable", "Inventory", "i",
                    "i.customerId", "i.warehouseId", null, new LinkedHashMap<>()));
            case "stock_locked_qty" -> num(def, sumLong(ctx, "i.qtyLocked", "Inventory", "i",
                    "i.customerId", "i.warehouseId", null, new LinkedHashMap<>()));
            case "stock_defective_qty" -> num(def, sumLong(ctx, "i.qtyTotal", "Inventory", "i",
                    "i.customerId", "i.warehouseId",
                    "i.quality = com.fleexspace.inventory.domain.Inventory.Quality.DEFECTIVE",
                    new LinkedHashMap<>()));
            case "available_sku_count" -> num(def, availableSkuCount(ctx));
            case "in_transit_qty" -> num(def, inTransitQty(ctx));
            case "aged_stock_qty" -> {
                int agedDays = intParam(params, "agedDays", 90);
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("threshold", LocalDate.now(ctx.zone()).minusDays(agedDays));
                yield num(def, sumLong(ctx, "i.qtyTotal", "Inventory", "i",
                        "i.customerId", "i.warehouseId", "i.batchNo <= :threshold", p));
            }
            case "expiring_stock_qty" -> {
                int withinDays = intParam(params, "expiryWithinDays", 30);
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("threshold", LocalDate.now(ctx.zone()).plusDays(withinDays));
                yield num(def, sumLong(ctx, "i.qtyTotal", "Inventory", "i",
                        "i.customerId", "i.warehouseId",
                        "i.expiryDate is not null and i.expiryDate <= :threshold", p));
            }
            case "fee_incurred_by_currency" -> currencyValue(def,
                    feesByCurrency(ctx, "SETTLED".equals(String.valueOf(params.get("feeCaliber")))));
            case "fee_settled_by_currency" -> currencyValue(def, feesByCurrency(ctx, true));
            case "fee_unbilled_by_currency" -> currencyValue(def, unbilledFeesByCurrency(ctx));
            case "bill_unwritten_off_by_currency" -> currencyValue(def, billUnwrittenOff(ctx));
            case "customer_balance_by_currency" -> currencyValue(def, customerBalances(ctx));
            case "outbound_deducted_qty" -> num(def, deductedQty(windowCtx(ctx, params)));
            case "inventory_turnover_rate", "turnover_days", "stock_to_sales_ratio" ->
                    turnoverValue(windowCtx(ctx, params), def);
            case "exception_parcel_pending_count" -> num(def, count(ctx, "ExceptionParcel", "o",
                    "o.customerId", "o.warehouseId",
                    "o.status in (com.fleexspace.inbound.domain.ExceptionParcel.Status.PENDING,"
                            + " com.fleexspace.inbound.domain.ExceptionParcel.Status.DESTRUCTION_PENDING)",
                    new LinkedHashMap<>()));
            case "claim_pending_count" -> num(def, count(ctx, "ClaimOrder", "o",
                    "o.customerId", "o.warehouseId",
                    "o.status = com.fleexspace.inbound.domain.ClaimOrder.Status.PENDING_CLAIM",
                    new LinkedHashMap<>()));
            case "outbound_exception_open_count" -> num(def, outboundExceptionOpen(ctx));
            case "interception_pending_count" -> num(def, count(ctx, "InterceptionRequest", "o",
                    "o.customerId", "o.warehouseId",
                    "o.status = com.fleexspace.outbound.domain.InterceptionRequest.Status.REQUESTED",
                    new LinkedHashMap<>()));
            case "relabel_pending_count" -> num(def, count(ctx, "RelabelWorkRecord", "o",
                    "o.customerId", "o.warehouseId",
                    "o.status in (com.fleexspace.inbound.domain.RelabelWorkRecord.Status.PENDING,"
                            + " com.fleexspace.inbound.domain.RelabelWorkRecord.Status.TO_PICK,"
                            + " com.fleexspace.inbound.domain.RelabelWorkRecord.Status.PROCESSING)",
                    new LinkedHashMap<>()));
            case "discrepancy_pending_count" -> num(def, count(ctx, "InboundDiscrepancy", "o",
                    "o.customerId", "o.warehouseId",
                    "o.status = com.fleexspace.inbound.domain.InboundDiscrepancy.Status.PENDING_CONFIRM",
                    new LinkedHashMap<>()));
            case "warning_pending_count" -> num(def, count(ctx, "WarningMessage", "o",
                    "o.customerId", "o.warehouseId",
                    "o.status = com.fleexspace.platform.domain.WarningMessage.Status.PENDING",
                    new LinkedHashMap<>()));
            case "avg_outbound_cycle_hours" -> avgCycleHours(ctx, def, "OutboundOrder",
                    "o.wmsStatus = com.fleexspace.outbound.domain.OutboundOrder.WmsStatus.SHIPPED");
            case "avg_inbound_cycle_hours" -> avgCycleHours(ctx, def, "InboundOrder",
                    "o.status = com.fleexspace.inbound.domain.InboundOrder.Status.COMPLETED");
            case "overdue_pending_outbound_count" -> {
                int hours = intParam(params, "overdueHours", 48);
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("threshold", Instant.now().minus(hours, ChronoUnit.HOURS));
                yield num(def, count(ctx, "OutboundOrder", "o", "o.customerId", "o.warehouseId",
                        "o.wmsStatus in (com.fleexspace.outbound.domain.OutboundOrder.WmsStatus.PENDING,"
                                + " com.fleexspace.outbound.domain.OutboundOrder.WmsStatus.PICKING,"
                                + " com.fleexspace.outbound.domain.OutboundOrder.WmsStatus.PENDING_REVIEW,"
                                + " com.fleexspace.outbound.domain.OutboundOrder.WmsStatus.PENDING_OUTBOUND)"
                                + " and o.createdAt < :threshold", p));
            }
            case "overdue_pending_receiving_count" -> {
                int hours = intParam(params, "overdueHours", 48);
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("threshold", Instant.now().minus(hours, ChronoUnit.HOURS));
                yield num(def, count(ctx, "InboundOrder", "o", "o.customerId", "o.warehouseId",
                        "o.status in (com.fleexspace.inbound.domain.InboundOrder.Status.SUBMITTED,"
                                + " com.fleexspace.inbound.domain.InboundOrder.Status.RECEIVING)"
                                + " and o.createdAt < :threshold", p));
            }
            case "customer_total" -> num(def, count(ctx, "Customer", "o", null, null,
                    "o.deleted = false", new LinkedHashMap<>()));
            case "customer_active" -> num(def, count(ctx, "Customer", "o", null, null,
                    "o.deleted = false and o.status = com.fleexspace.masterdata.domain.Customer.Status.ACTIVE",
                    new LinkedHashMap<>()));
            case "customer_pending" -> num(def, count(ctx, "Customer", "o", null, null,
                    "o.deleted = false and o.status = com.fleexspace.masterdata.domain.Customer.Status.PENDING_ACTIVATION",
                    new LinkedHashMap<>()));
            case "warehouse_total" -> num(def, count(ctx, "Warehouse", "o", null, null,
                    null, new LinkedHashMap<>()));
            case "warehouse_enabled" -> num(def, count(ctx, "Warehouse", "o", null, null,
                    "o.enabled = true", new LinkedHashMap<>()));
            case "pending_review_product_count" -> num(def, count(ctx, "Product", "o", null, null,
                    "o.status = com.fleexspace.masterdata.domain.Product.Status.PENDING_REVIEW",
                    new LinkedHashMap<>()));
            case "employee_total" -> num(def, count(ctx, "Employee", "o", null, null,
                    null, new LinkedHashMap<>()));
            case "employee_enabled" -> num(def, count(ctx, "Employee", "o", null, null,
                    "o.status = com.fleexspace.platform.domain.Employee.Status.ENABLED",
                    new LinkedHashMap<>()));
            default -> throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "看板字段无取值实现：" + def.key());
        };
    }

    private FieldValue num(FieldDef def, long value) {
        return new FieldValue(def.key(), def.name(), def.unit(), def.valueType(),
                BigDecimal.valueOf(value), null, "COLLECTED", null, value < 0);
    }

    private FieldValue decimal(FieldDef def, BigDecimal value, String note) {
        return new FieldValue(def.key(), def.name(), def.unit(), def.valueType(),
                value == null ? null : value.setScale(6, RoundingMode.HALF_UP),
                null, "COLLECTED", note, value != null && value.signum() < 0);
    }

    private FieldValue currencyValue(FieldDef def, List<CurrencyAmount> amounts) {
        boolean anomaly = amounts.stream().anyMatch(a -> a.amount().signum() < 0);
        return new FieldValue(def.key(), def.name(), def.unit(), def.valueType(), null,
                amounts, "COLLECTED", anomaly ? "存在负值币种行（响应级 anomaly 标记）" : null, anomaly);
    }

    private long pendingPutaway(Ctx ctx) {
        if (ctx.noVisibleWarehouse()) {
            return 0;
        }
        Map<String, Object> params = new LinkedHashMap<>();
        StringBuilder jpql = new StringBuilder(
                "select count(p) from PutawayOrder p, InboundOrder o"
                        + " where o.id = p.inboundOrderId and p.tenantId = :tenantId"
                        + " and p.status in (com.fleexspace.inbound.domain.PutawayOrder.Status.PENDING,"
                        + " com.fleexspace.inbound.domain.PutawayOrder.Status.IN_PROGRESS)");
        jpql.append(scopeWhere(ctx, "o.customerId", "o.warehouseId", params));
        return ((Number) query(jpql.toString(), ctx, params).getSingleResult()).longValue();
    }

    private long outboundExceptionOpen(Ctx ctx) {
        if (ctx.noVisibleWarehouse()) {
            return 0;
        }
        Map<String, Object> params = new LinkedHashMap<>();
        StringBuilder jpql = new StringBuilder(
                "select count(e) from OutboundException e, OutboundOrder o"
                        + " where o.id = e.outboundOrderId and e.tenantId = :tenantId"
                        + " and e.status = com.fleexspace.outbound.domain.OutboundException.Status.OPEN");
        jpql.append(scopeWhere(ctx, "o.customerId", "o.warehouseId", params));
        return ((Number) query(jpql.toString(), ctx, params).getSingleResult()).longValue();
    }

    private long availableSkuCount(Ctx ctx) {
        if (ctx.noVisibleWarehouse()) {
            return 0;
        }
        Map<String, Object> params = new LinkedHashMap<>();
        String jpql = "select i.productId from Inventory i where i.tenantId = :tenantId"
                + scopeWhere(ctx, "i.customerId", "i.warehouseId", params)
                + " group by i.productId having sum(i.qtyAvailable) > 0";
        return query(jpql, ctx, params).getResultList().size();
    }

    private long inTransitQty(Ctx ctx) {
        InTransitQtyPort port = inTransitQtyPort.getIfAvailable();
        if (port == null || ctx.noVisibleWarehouse()) {
            return 0;
        }
        if (ctx.scope().customerId() != null) {
            return port.inTransitQtyForCustomer(ctx.tenantId(), ctx.scope().customerId(),
                    ctx.scope().warehouseIds());
        }
        List<?> customerIds = query(
                "select c.id from Customer c where c.tenantId = :tenantId and c.deleted = false",
                ctx, new LinkedHashMap<>()).getResultList();
        long total = 0;
        for (Object id : customerIds) {
            total += port.inTransitQtyForCustomer(ctx.tenantId(), ((Number) id).longValue(),
                    ctx.scope().warehouseIds());
        }
        return total;
    }

    /**
     * 深挖十六轮：windowDays 生效——取值面未给 from/to 时，公式字段以
     * windowDays 为统计窗口（目录参数说明口径）；给定区间时以区间为准。
     */
    private Ctx windowCtx(Ctx ctx, Map<String, Object> params) {
        if (ctx.explicitRange() || !params.containsKey("windowDays")) {
            return ctx;
        }
        int windowDays = intParam(params, "windowDays", 30);
        return new Ctx(ctx.tenantId(), ctx.scope(), ctx.to().minusDays(windowDays - 1L),
                ctx.to(), ctx.zone(), false);
    }

    private long deductedQty(Ctx ctx) {
        Map<String, Object> params = rangeParams(ctx);
        return sumLong(ctx, "-t.deltaTotal", "InventoryTransaction", "t",
                "t.customerId", "t.warehouseId",
                "t.type = com.fleexspace.inventory.domain.InventoryTransaction.TxType.DEDUCT_OUT"
                        + " and t.occurredAt >= :fromInstant and t.occurredAt < :toExclusive",
                params);
    }

    private FieldValue turnoverValue(Ctx ctx, FieldDef def) {
        long deducted = deductedQty(ctx);
        long positiveStock = sumLong(ctx, "i.qtyTotal", "Inventory", "i",
                "i.customerId", "i.warehouseId",
                "i.quality = com.fleexspace.inventory.domain.Inventory.Quality.POSITIVE",
                new LinkedHashMap<>());
        long days = ctx.rangeDays();
        return switch (def.key()) {
            case "inventory_turnover_rate" -> positiveStock == 0
                    ? decimal(def, null, "期末正品在库为 0，周转率无分母")
                    : decimal(def, BigDecimal.valueOf(deducted)
                            .divide(BigDecimal.valueOf(positiveStock), 10, RoundingMode.HALF_UP),
                            "目录默认口径：区间出库扣减 " + deducted + " ÷ 期末正品在库 " + positiveStock);
            case "turnover_days" -> (positiveStock == 0 || deducted == 0)
                    ? decimal(def, null, "周转率为 0 或期末正品在库为 0，周转天数无定义")
                    : decimal(def, BigDecimal.valueOf(days * positiveStock)
                            .divide(BigDecimal.valueOf(deducted), 10, RoundingMode.HALF_UP),
                            "目录默认口径：区间天数 " + days + " ÷ 周转率");
            default -> deducted == 0
                    ? decimal(def, null, "区间出库扣减为 0，存销比无分母")
                    : decimal(def, BigDecimal.valueOf(positiveStock * days)
                            .divide(BigDecimal.valueOf(deducted), 10, RoundingMode.HALF_UP),
                            "目录默认口径：期末正品在库 " + positiveStock + " ÷ 日均出库扣减");
        };
    }

    private FieldValue avgCycleHours(Ctx ctx, FieldDef def, String entity, String statusWhere) {
        if (ctx.noVisibleWarehouse()) {
            return decimal(def, null, "无可见仓库");
        }
        Map<String, Object> params = rangeParams(ctx);
        String jpql = "select o.createdAt, o.updatedAt from " + entity + " o"
                + " where o.tenantId = :tenantId"
                + scopeWhere(ctx, "o.customerId", "o.warehouseId", params)
                + " and " + statusWhere
                + " and o.createdAt >= :fromInstant and o.createdAt < :toExclusive";
        List<?> rows = query(jpql, ctx, params).getResultList();
        if (rows.isEmpty()) {
            return decimal(def, null, "区间内无已完成单据");
        }
        long totalSeconds = 0;
        for (Object row : rows) {
            Object[] pair = (Object[]) row;
            Instant created = (Instant) pair[0];
            Instant updated = (Instant) pair[1];
            totalSeconds += Math.max(0, ChronoUnit.SECONDS.between(created, updated));
        }
        return decimal(def, BigDecimal.valueOf(totalSeconds)
                .divide(BigDecimal.valueOf(rows.size() * 3600L), 10, RoundingMode.HALF_UP),
                "样本 " + rows.size() + " 单；终点为状态落终态的更新时刻");
    }

    // ---------- 逐币种金额 ----------

    private List<CurrencyAmount> feesByCurrency(Ctx ctx, boolean settled) {
        Map<String, CurrencyAccumulator> byCurrency = new TreeMap<>();
        if (!ctx.noVisibleWarehouse()) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("from", ctx.from());
            params.put("to", ctx.to());
            String amountExpr = settled
                    ? "f.totalAmount" : "f.totalAmount"; // 深挖十六轮：已结算取账单总额口径 totalAmount（含手动调整），settlementAmount 为计费时点值漏调整额
            String statusWhere = settled
                    ? "f.status = com.fleexspace.inbound.domain.FeeDocument.Status.POSTED"
                    : "f.status in (com.fleexspace.inbound.domain.FeeDocument.Status.BILLED,"
                            + " com.fleexspace.inbound.domain.FeeDocument.Status.POSTED)";
            String jpql = "select f.currency, sum(" + amountExpr + "), count(f) from FeeDocument f"
                    + " where f.tenantId = :tenantId"
                    + scopeWhere(ctx, "f.customerId", "f.warehouseId", params)
                    + " and " + statusWhere
                    + " and f.businessDate >= :from and f.businessDate <= :to group by f.currency";
            accumulate(byCurrency, query(jpql, ctx, params).getResultList());
            if (ctx.scope().includeGenericFees()) {
                Map<String, Object> genericParams = new LinkedHashMap<>();
                genericParams.put("from", ctx.from());
                genericParams.put("to", ctx.to());
                String genericStatus = settled
                        ? "g.status = com.fleexspace.billing.domain.GenericFeeRecord.Status.BILLED"
                        : "g.status in (com.fleexspace.billing.domain.GenericFeeRecord.Status.UNBILLED,"
                                + " com.fleexspace.billing.domain.GenericFeeRecord.Status.BILLED)";
                String genericJpql = "select g.currency, sum(g.amount), count(g)"
                        + " from GenericFeeRecord g where g.tenantId = :tenantId"
                        + scopeWhere(ctx, "g.customerId", null, genericParams)
                        + " and " + genericStatus
                        + " and g.businessDate >= :from and g.businessDate <= :to"
                        + " group by g.currency";
                accumulate(byCurrency, query(genericJpql, ctx, genericParams).getResultList());
            }
        }
        return toCurrencyAmounts(byCurrency);
    }

    private List<CurrencyAmount> unbilledFeesByCurrency(Ctx ctx) {
        Map<String, CurrencyAccumulator> byCurrency = new TreeMap<>();
        if (!ctx.noVisibleWarehouse()) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("from", ctx.from());
            params.put("to", ctx.to());
            String jpql = "select f.currency, sum(f.totalAmount), count(f) from FeeDocument f"
                    + " where f.tenantId = :tenantId"
                    + scopeWhere(ctx, "f.customerId", "f.warehouseId", params)
                    + " and f.status = com.fleexspace.inbound.domain.FeeDocument.Status.UNBILLED"
                    + " and f.businessDate >= :from and f.businessDate <= :to group by f.currency";
            accumulate(byCurrency, query(jpql, ctx, params).getResultList());
        }
        return toCurrencyAmounts(byCurrency);
    }

    private List<CurrencyAmount> billUnwrittenOff(Ctx ctx) {
        Map<String, CurrencyAccumulator> byCurrency = new TreeMap<>();
        if (!ctx.noVisibleWarehouse()) {
            Map<String, Object> params = new LinkedHashMap<>();
            String jpql = "select b.currency, sum(b.totalAmount - b.writtenOffAmount), count(b)"
                    + " from Bill b where b.tenantId = :tenantId"
                    + scopeWhere(ctx, "b.customerId", "b.warehouseId", params)
                    + " and b.status <> com.fleexspace.billing.domain.Bill.Status.DISCARDED"
                    // 深挖十五轮：OMS 看板与 OMS 账单列表同口径，审核前账单不可见
                    + (ctx.scope().end() == End.OMS
                            ? " and b.status <> com.fleexspace.billing.domain.Bill.Status.UNRECONCILED" : "")
                    + " group by b.currency";
            accumulate(byCurrency, query(jpql, ctx, params).getResultList());
        }
        return toCurrencyAmounts(byCurrency);
    }

    private List<CurrencyAmount> customerBalances(Ctx ctx) {
        Map<String, CurrencyAccumulator> byCurrency = new TreeMap<>();
        Map<String, Object> params = new LinkedHashMap<>();
        String jpql = "select c from Customer c where c.tenantId = :tenantId and c.deleted = false"
                + (ctx.scope().customerId() == null ? "" : " and c.id = :customerId");
        if (ctx.scope().customerId() != null) {
            params.put("customerId", ctx.scope().customerId());
        }
        List<?> customers = query(jpql, ctx, params).getResultList();
        for (Object raw : customers) {
            com.fleexspace.masterdata.domain.Customer customer =
                    (com.fleexspace.masterdata.domain.Customer) raw;
            customer.getBalances().forEach((currency, amount) -> {
                String key = com.fleexspace.common.domain.CurrencyCodes.normalizeOrNull(currency);
                if (key == null) {
                    return;
                }
                CurrencyAccumulator acc = byCurrency.computeIfAbsent(
                        key, ignored -> new CurrencyAccumulator());
                acc.amount = acc.amount.add(amount == null ? BigDecimal.ZERO : amount);
                acc.count++;
            });
        }
        return toCurrencyAmounts(byCurrency);
    }

    private void accumulate(Map<String, CurrencyAccumulator> byCurrency, List<?> rows) {
        for (Object raw : rows) {
            Object[] row = (Object[]) raw;
            String currency = (String) row[0];
            // 深挖十五轮：无方案 UNBILLED 费用单币种为 null 是正常态，
            // 逐币种分组跳过无币种行，不得以 null key 喂 TreeMap 整页崩
            if (currency == null || currency.isBlank()) {
                continue;
            }
            // 深挖十六轮：存量大小写混杂读侧以大写为键合并，不拆行
            currency = currency.trim().toUpperCase(java.util.Locale.ROOT);
            BigDecimal amount = row[1] == null ? BigDecimal.ZERO
                    : new BigDecimal(row[1].toString());
            long count = ((Number) row[2]).longValue();
            CurrencyAccumulator acc = byCurrency.computeIfAbsent(
                    currency, ignored -> new CurrencyAccumulator());
            acc.amount = acc.amount.add(amount);
            acc.count += count;
        }
    }

    private List<CurrencyAmount> toCurrencyAmounts(Map<String, CurrencyAccumulator> byCurrency) {
        return byCurrency.entrySet().stream()
                .map(e -> new CurrencyAmount(e.getKey(),
                        e.getValue().amount.setScale(4, RoundingMode.HALF_UP), e.getValue().count))
                .toList();
    }

    private static final class CurrencyAccumulator {
        private BigDecimal amount = BigDecimal.ZERO;
        private long count;
    }

    // ---------- 配置 JSON ----------

    private List<ConfigItem> parseItems(String json) {
        try {
            return MAPPER.readValue(json, new TypeReference<List<ConfigItem>>() {
            });
        } catch (Exception e) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "看板配置数据损坏，无法解析");
        }
    }

    private String writeItems(List<ConfigItem> items) {
        try {
            return MAPPER.writeValueAsString(items);
        } catch (Exception e) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "看板配置无法序列化");
        }
    }
}
