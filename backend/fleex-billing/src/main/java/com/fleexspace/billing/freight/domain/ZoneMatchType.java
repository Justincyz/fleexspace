package com.fleexspace.billing.freight.domain;

/**
 * 分区行匹配方式（规格 §7.4，补丁 P0005）：行级三选一，同一分区方案内可混用。
 * 命中优先级：清单精确命中 > 前缀命中（前缀长者优先）> 区间命中（范围窄者优先）> 无邮编范围行（不参与匹配）。
 */
public enum ZoneMatchType {

    /** 区间：起止邮编段 [zipFrom, zipTo]（现行方式）。 */
    RANGE,

    /** 前缀：邮编前缀匹配（数字前缀截取 = 领星通配符「*」语义；字母前缀如英邮编 IV/HS/PA），前缀存 zipFrom。 */
    PREFIX,

    /** 清单：邮编枚举清单精确命中（值集存 matchValues，换行分隔，须承载千行级清单）。 */
    LIST
}
