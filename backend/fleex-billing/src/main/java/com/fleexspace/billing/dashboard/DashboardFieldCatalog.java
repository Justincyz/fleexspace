package com.fleexspace.billing.dashboard;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 看板字段目录（决策 D0017 B5 / 补丁 P0017 / 规格 §9.2）。
 *
 * <p>Justin 2026-12-14 原文：「关于看板，你首先准备好所有的字段，这个是
 * 可以根据客户的需求自定义的。到时候客户在UI端选择好，你的前后端字段
 * 都要有映射」。
 *
 * <p>落法：后端字段目录<b>全量备齐、单点维护</b>——每字段带 key（前后端
 * 映射键，前端按 key 一一对应渲染，不各端自维护字段集）、名称、分类、
 * 单位、取值类型、公式/口径说明、数据来源、适用端、可配参数、默认显隐
 * 与默认排序。客户在 UI 勾选字段/顺序/显隐/参数，保存后取值面按配置
 * 同源下发（{@link DashboardService}）。
 *
 * <p>公式字段（周转率/周转天数/存销比）口径在字段定义内明示、可配：
 * 分子 = 区间内出库扣减件数（库存流水 DEDUCT_OUT），分母 = 期末正品
 * 在库件数（目录默认口径，运营考核定案后经参数/口径修订调整，不整卡
 * 缺席、不臆造不可查数字）。分母为 0 时取值 null 并明示原因。
 *
 * <p>人效/出库效率字段按 D0017 入目录，但作业人归属采集面未定
 * （D0016 本期不做），{@code valueStatus=NOT_COLLECTED}，取值恒 null
 * 并明示，不冒充已采集。
 */
public final class DashboardFieldCatalog {

    public enum End { OMP, OMS, WMS }

    /** 可配参数定义：name 为参数键，defaultValue 为目录默认值（字符串形态下发，前端按 type 渲染）。 */
    public record ParamDef(String name, String label, String type, String defaultValue,
                           String description) {
    }

    public record FieldDef(
            String key,
            String name,
            String category,
            String categoryLabel,
            String unit,
            String valueType,
            String formula,
            String dataSource,
            List<String> applicableEnds,
            List<ParamDef> configurableParams,
            boolean defaultVisible,
            int defaultSortOrder,
            String valueStatus) {
    }

    private static final List<String> ALL = List.of("OMP", "OMS", "WMS");
    private static final List<String> OMP_ONLY = List.of("OMP");
    private static final List<String> OMP_OMS = List.of("OMP", "OMS");
    private static final List<String> OMP_WMS = List.of("OMP", "WMS");

    private static final ParamDef WINDOW_DAYS = new ParamDef("windowDays", "统计窗口（天）",
            "INTEGER", "30", "公式字段统计窗口；取值面给定 from/to 时以区间天数为准，本参数为未给区间时的默认窗口");
    private static final ParamDef AGED_DAYS = new ParamDef("agedDays", "库龄阈值（天）",
            "INTEGER", "90", "批次上架日（batchNo）距今达到该天数计入长库龄库存");
    private static final ParamDef EXPIRY_DAYS = new ParamDef("expiryWithinDays", "临期窗口（天）",
            "INTEGER", "30", "失效日期在未来该天数内（含已过期）计入临期库存");
    private static final ParamDef OVERDUE_HOURS = new ParamDef("overdueHours", "超时阈值（小时）",
            "INTEGER", "48", "待处理单据创建至今超过该小时数计入超时队列");
    private static final ParamDef FEE_CALIBER = new ParamDef("feeCaliber", "费用口径",
            "ENUM", "INCURRED", "INCURRED=已产生（默认）；SETTLED=已结算（已出账，保留口径，同首页费用卡 D0016）");

    private static FieldDef f(String key, String name, String category, String categoryLabel,
                              String unit, String valueType, String formula, String dataSource,
                              List<String> ends, List<ParamDef> params,
                              boolean defaultVisible, int sort) {
        return new FieldDef(key, name, category, categoryLabel, unit, valueType, formula,
                dataSource, ends, params, defaultVisible, sort, "COLLECTED");
    }

    private static final List<FieldDef> FIELDS = List.of(
            // —— 单量 ——
            f("inbound_order_count", "入库单量", "ORDER", "单量", "单", "COUNT",
                    "区间内按创建时间计的入库单数（全部状态）", "入库单", ALL, List.of(), true, 10),
            f("outbound_order_count", "出库单量", "ORDER", "单量", "单", "COUNT",
                    "区间内按创建时间计的出库单数（全部状态）", "出库单", ALL, List.of(), true, 20),
            f("inbound_completed_count", "入库完成单量", "ORDER", "单量", "单", "COUNT",
                    "区间内创建且已完成（COMPLETED）的入库单数", "入库单", ALL, List.of(), false, 30),
            f("outbound_shipped_count", "出库已发货单量", "ORDER", "单量", "单", "COUNT",
                    "区间内创建且 WMS 状态已发货（SHIPPED）的出库单数", "出库单", ALL, List.of(), true, 40),
            f("outbound_cancelled_count", "出库取消单量", "ORDER", "单量", "单", "COUNT",
                    "区间内创建且 OMS 状态已取消（CANCELLED）的出库单数", "出库单", ALL, List.of(), false, 50),
            f("return_order_count", "退件单量", "ORDER", "单量", "单", "COUNT",
                    "区间内按创建时间计的退件单数（全部状态）", "退件单", ALL, List.of(), false, 60),
            f("pending_receiving_count", "待收货", "ORDER", "单量", "单", "COUNT",
                    "当前待收货队列：入库单 SUBMITTED+RECEIVING（同 WMS 首页队列口径）", "入库单", ALL, List.of(), true, 70),
            f("pending_putaway_count", "待上架", "ORDER", "单量", "单", "COUNT",
                    "当前待上架队列：上架单 PENDING+IN_PROGRESS（同 WMS 首页队列口径）", "上架单", ALL, List.of(), true, 80),
            f("pending_outbound_count", "待出库", "ORDER", "单量", "单", "COUNT",
                    "当前待出库队列：出库单 WMS 状态 PENDING/PICKING/PENDING_REVIEW/PENDING_OUTBOUND（同 WMS 首页队列口径）",
                    "出库单", ALL, List.of(), true, 90),
            // —— 库存 ——
            f("stock_total_qty", "在库总数", "STOCK", "库存", "件", "QTY",
                    "在库总量（可用+锁定，含次品），不含在途", "库存账本", ALL, List.of(), true, 110),
            f("stock_available_qty", "可用库存", "STOCK", "库存", "件", "QTY",
                    "可用量合计（正品+次品账本可用列）", "库存账本", ALL, List.of(), true, 120),
            f("stock_locked_qty", "锁定库存", "STOCK", "库存", "件", "QTY",
                    "锁定量合计（已锁单未扣减）", "库存账本", ALL, List.of(), false, 130),
            f("stock_defective_qty", "次品库存", "STOCK", "库存", "件", "QTY",
                    "次品账本在库总量（不可出库）", "库存账本", ALL, List.of(), false, 140),
            f("available_sku_count", "有库存 SKU 数", "STOCK", "库存", "个", "COUNT",
                    "按产品汇总可用量 > 0 的产品数", "库存账本", ALL, List.of(), true, 150),
            f("in_transit_qty", "在途数量", "STOCK", "库存", "件", "QTY",
                    "单据派生在途：已预报未收货 + 已收货未上架（规格 §6.1，D-53-01；账本 qty_in_transit 列不作真源）",
                    "入库单据", OMP_OMS, List.of(), false, 160),
            f("aged_stock_qty", "长库龄库存", "STOCK", "库存", "件", "QTY",
                    "批次上架日距今达到 agedDays 阈值的在库件数（默认 90 天）", "库存账本",
                    ALL, List.of(AGED_DAYS), false, 170),
            f("expiring_stock_qty", "临期库存", "STOCK", "库存", "件", "QTY",
                    "失效日期在未来 expiryWithinDays 天内（含已过期）的在库件数（默认 30 天）", "库存账本",
                    ALL, List.of(EXPIRY_DAYS), false, 180),
            // —— 费用 ——
            f("fee_incurred_by_currency", "已产生费用", "FEE", "费用", "币种金额", "AMOUNT_BY_CURRENCY",
                    "区间内按 businessDate 计：已计价/已出账费用单（BILLED/POSTED）+ 未作废通用费用，逐币种单列不折算；通用费用无仓库归属，WMS 当前仓口径不计",
                    "费用单+通用费用", ALL, List.of(FEE_CALIBER), true, 210),
            f("fee_settled_by_currency", "已结算费用", "FEE", "费用", "币种金额", "AMOUNT_BY_CURRENCY",
                    "区间内按 businessDate 计：已出账费用单（POSTED，totalAmount 账单总额口径含手动调整）+ 已出账通用费用，逐币种单列不折算",
                    "费用单+通用费用", ALL, List.of(), false, 220),
            f("fee_unbilled_by_currency", "未计费费用", "FEE", "费用", "币种金额", "AMOUNT_BY_CURRENCY",
                    "区间内未计费费用单（UNBILLED）逐币种合计", "费用单", OMP_OMS, List.of(), false, 230),
            f("bill_unwritten_off_by_currency", "账单未核销金额", "FEE", "费用", "币种金额", "AMOUNT_BY_CURRENCY",
                    "未废弃账单 totalAmount - writtenOffAmount 逐币种合计（当前时点，不限区间）", "账单",
                    OMP_OMS, List.of(), false, 240),
            f("customer_balance_by_currency", "客户余额", "FEE", "费用", "币种金额", "AMOUNT_BY_CURRENCY",
                    "客户多币种余额逐币种单列（OMS 本客户；OMP 全租户客户余额合计）", "客户余额",
                    OMP_OMS, List.of(), true, 250),
            // —— 周转（公式字段，口径明示可配） ——
            f("inventory_turnover_rate", "库存周转率", "TURNOVER", "周转", "倍", "RATIO",
                    "区间出库扣减件数（库存流水 DEDUCT_OUT）÷ 期末正品在库件数；目录默认口径，运营考核定案后可经窗口参数与口径修订调整；分母为 0 时为 null",
                    "库存流水+库存账本", ALL, List.of(WINDOW_DAYS), true, 310),
            f("turnover_days", "周转天数", "TURNOVER", "周转", "天", "DAYS",
                    "区间天数 ÷ 库存周转率（同周转率口径）；周转率为 0 或分母为 0 时为 null",
                    "库存流水+库存账本", ALL, List.of(WINDOW_DAYS), true, 320),
            f("stock_to_sales_ratio", "存销比", "TURNOVER", "周转", "倍", "RATIO",
                    "期末正品在库件数 ÷ 区间日均出库扣减件数（区间扣减 ÷ 区间天数）；区间扣减为 0 时为 null",
                    "库存流水+库存账本", ALL, List.of(WINDOW_DAYS), false, 330),
            f("outbound_deducted_qty", "出库扣减件数", "TURNOVER", "周转", "件", "QTY",
                    "区间内库存流水 DEDUCT_OUT 扣减件数合计（周转公式分子）", "库存流水",
                    ALL, List.of(WINDOW_DAYS), false, 340),
            // —— 异常 ——
            f("exception_parcel_pending_count", "异常件待处理", "EXCEPTION", "异常", "单", "COUNT",
                    "当前异常件 PENDING+DESTRUCTION_PENDING 数（异常必有落点队列）", "异常件", ALL, List.of(), true, 410),
            f("claim_pending_count", "认领单待认领", "EXCEPTION", "异常", "单", "COUNT",
                    "当前认领单 PENDING_CLAIM 数", "认领单", ALL, List.of(), false, 420),
            f("outbound_exception_open_count", "出库异常待处理", "EXCEPTION", "异常", "单", "COUNT",
                    "当前出库异常 OPEN 数", "出库异常", ALL, List.of(), false, 430),
            f("interception_pending_count", "截单待处理", "EXCEPTION", "异常", "单", "COUNT",
                    "当前截单申请 REQUESTED 数（同 WMS 首页队列口径）", "截单申请", ALL, List.of(), false, 440),
            f("relabel_pending_count", "换标待处理", "EXCEPTION", "异常", "单", "COUNT",
                    "当前换标作业 PENDING+TO_PICK+PROCESSING 数（同 WMS 首页队列口径）", "换标作业", ALL, List.of(), false, 450),
            f("discrepancy_pending_count", "收货差异待确认", "EXCEPTION", "异常", "单", "COUNT",
                    "当前收货差异 PENDING_CONFIRM 数（少收/多收待确认队列）", "收货差异", ALL, List.of(), false, 460),
            f("warning_pending_count", "预警待处理", "EXCEPTION", "异常", "条", "COUNT",
                    "当前预警消息 PENDING 数（系统提示队列，D0011）", "预警消息", OMP_WMS, List.of(), false, 470),
            // —— 时效 ——
            f("avg_outbound_cycle_hours", "出库平均周期", "TIMELINESS", "时效", "小时", "HOURS",
                    "区间内已发货出库单（创建时间 → 最后更新时间）平均小时数；无发货时刻字段，以状态落 SHIPPED 的更新时刻为终点口径明示",
                    "出库单", ALL, List.of(), false, 510),
            f("avg_inbound_cycle_hours", "入库平均周期", "TIMELINESS", "时效", "小时", "HOURS",
                    "区间内已完成入库单（创建时间 → 最后更新时间）平均小时数；终点口径同出库周期明示",
                    "入库单", ALL, List.of(), false, 520),
            f("overdue_pending_outbound_count", "待出库超时", "TIMELINESS", "时效", "单", "COUNT",
                    "待出库队列中创建至今超过 overdueHours（默认 48 小时）的单数", "出库单",
                    ALL, List.of(OVERDUE_HOURS), false, 530),
            f("overdue_pending_receiving_count", "待收货超时", "TIMELINESS", "时效", "单", "COUNT",
                    "待收货队列中创建至今超过 overdueHours（默认 48 小时）的单数", "入库单",
                    ALL, List.of(OVERDUE_HOURS), false, 540),
            // —— 主数据（OMP） ——
            f("customer_total", "客户总数", "MASTER", "主数据", "个", "COUNT",
                    "客户总数（不含软删）", "客户", OMP_ONLY, List.of(), true, 610),
            f("customer_active", "可用客户", "MASTER", "主数据", "个", "COUNT",
                    "状态 ACTIVE 客户数（不含软删）", "客户", OMP_ONLY, List.of(), false, 620),
            f("customer_pending", "待激活客户", "MASTER", "主数据", "个", "COUNT",
                    "状态 PENDING_ACTIVATION 客户数（不含软删）", "客户", OMP_ONLY, List.of(), false, 630),
            f("warehouse_total", "仓库总数", "MASTER", "主数据", "个", "COUNT",
                    "仓库总数", "仓库", OMP_ONLY, List.of(), false, 640),
            f("warehouse_enabled", "启用仓库", "MASTER", "主数据", "个", "COUNT",
                    "启用仓库数", "仓库", OMP_ONLY, List.of(), false, 650),
            f("pending_review_product_count", "待审核产品", "MASTER", "主数据", "个", "COUNT",
                    "产品状态 PENDING_REVIEW 数", "产品", OMP_ONLY, List.of(), false, 660),
            f("employee_total", "员工总数", "MASTER", "主数据", "个", "COUNT",
                    "员工总数", "员工", OMP_ONLY, List.of(), false, 670),
            f("employee_enabled", "启用员工", "MASTER", "主数据", "个", "COUNT",
                    "状态 ENABLED 员工数", "员工", OMP_ONLY, List.of(), false, 680),
            // —— 人效（入目录，采集面未定） ——
            new FieldDef("outbound_orders_per_operator", "人均出库单量", "EFFICIENCY", "人效",
                    "单/人", "RATIO",
                    "区间出库单量 ÷ 作业人数；作业人归属采集面未定（D0016 本期不做），采集面落地前取值 null 明示",
                    "出库单+作业人归属（未采集）", OMP_WMS, List.of(WINDOW_DAYS), false, 710, "NOT_COLLECTED"),
            new FieldDef("picked_qty_per_operator", "人均拣货件数", "EFFICIENCY", "人效",
                    "件/人", "RATIO",
                    "区间拣货件数 ÷ 作业人数；作业人归属采集面未定（D0016 本期不做），采集面落地前取值 null 明示",
                    "拣货记录+作业人归属（未采集）", OMP_WMS, List.of(WINDOW_DAYS), false, 720, "NOT_COLLECTED")
    );

    private static final Map<String, FieldDef> BY_KEY = FIELDS.stream()
            .collect(Collectors.toUnmodifiableMap(FieldDef::key, d -> d));

    private DashboardFieldCatalog() {
    }

    public static List<FieldDef> all() {
        return FIELDS;
    }

    public static List<FieldDef> forEnd(End end) {
        return FIELDS.stream()
                .filter(d -> d.applicableEnds().contains(end.name()))
                .toList();
    }

    public static FieldDef byKey(String key) {
        return key == null ? null : BY_KEY.get(key);
    }

    public static Set<String> keysForEnd(End end) {
        return forEnd(end).stream().map(FieldDef::key).collect(Collectors.toUnmodifiableSet());
    }
}
