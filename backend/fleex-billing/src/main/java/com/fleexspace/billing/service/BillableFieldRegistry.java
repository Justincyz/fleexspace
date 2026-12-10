package com.fleexspace.billing.service;

import com.fleexspace.billing.domain.FeeItemCondition;

import java.util.EnumMap;
import java.util.Map;

/**
 * 条件变量可达性注册表（TC-WP07-011 ★）：费用项条件变量必须与单据可录入字段一一对应。
 * 领星整柜卸货费的教训——「装柜方式」在三端单据均无录入字段，8 条规则 AND 永假、整柜费全 0（批次 K 定论）。
 * 复刻口径：每个条件字段在此登记其单据落点与可录入性；不可录入的字段在费用项保存时被拦截（死规则不得静默保存）。
 * 装柜方式已在 WP-07 给 InboundOrder 补了录入字段（loadingType），故 LOADING_TYPE 可达、整柜规则可真正触发。
 */
public final class BillableFieldRegistry {

    public record FieldMeta(boolean enterable, String documentLanding, String note) {
    }

    private static final Map<FeeItemCondition.Field, FieldMeta> META = new EnumMap<>(FeeItemCondition.Field.class);

    static {
        META.put(FeeItemCondition.Field.ARRIVAL_TYPE,
                new FieldMeta(true, "InboundOrder.arrivalType", "到仓方式，OMS 建单录入"));
        META.put(FeeItemCondition.Field.LOADING_TYPE,
                new FieldMeta(true, "InboundOrder.loadingType", "装柜方式，WP-07 补录入字段（领星无此入口为缺陷）"));
        META.put(FeeItemCondition.Field.CHANNEL_CODE,
                new FieldMeta(true, "OutboundOrder.channelCode", "物流渠道代码，OMS 建单选择"));
        META.put(FeeItemCondition.Field.CHANNEL_TYPE,
                new FieldMeta(true, "OutboundOrder.channelType", "渠道类型，OMS 建单选择"));
        META.put(FeeItemCondition.Field.MAX_SKU_WEIGHT_KG,
                new FieldMeta(true, "Product.weightKg / measuredWeightKg", "产品重量主数据，单据行引用"));
        META.put(FeeItemCondition.Field.MAX_SKU_WEIGHT_LB,
                new FieldMeta(true, "Product.weightKg / measuredWeightKg", "产品重量主数据（lb 换算）"));
        META.put(FeeItemCondition.Field.HAS_RELABEL_WORK,
                new FieldMeta(true, "RelabelWorkRecord（换标作业记录，WMS 换标服务落点）",
                        "条件费用须有触发凭证才计：已完成作业的实际换标件数合计 > 0 才为真（TC-WP07-013）"));
        META.put(FeeItemCondition.Field.CONTAINER_NO,
                new FieldMeta(false, "（无）", "单据无柜号录入字段，引用此字段的条件永假"));
    }

    private BillableFieldRegistry() {
    }

    public static FieldMeta meta(FeeItemCondition.Field field) {
        return META.get(field);
    }

    public static boolean isEnterable(FeeItemCondition.Field field) {
        FieldMeta meta = META.get(field);
        return meta != null && meta.enterable();
    }
}
