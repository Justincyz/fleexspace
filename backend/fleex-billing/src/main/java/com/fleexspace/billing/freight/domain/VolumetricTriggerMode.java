package com.fleexspace.billing.freight.domain;

/**
 * 体积重触发模式（规格 §7.4，补丁 P0005）：物流费级四选一，决定体积重何时参与取大。
 * ALWAYS 为现行口径（与实重取大）；其余三档为市场驱动增强（领星只有「全部 / 大于 1 立方英尺」两档）。
 */
public enum VolumetricTriggerMode {

    /** 总是：体积重与实重取大（现行口径，由物流费既有口径表达）。 */
    ALWAYS,

    /** 体积阈值：包裹体积（物流费体积单位）> 阈值才计算体积重并取大，未超时按实重。 */
    VOLUME_THRESHOLD,

    /** 倍数阈值：体积重 ≥ 实重 × 倍数才按体积重计费，未达时按实重（云途新西兰式）。 */
    MULTIPLE_THRESHOLD,

    /** 实重阈值：实重 > 阈值才与体积重取大，未超时按实重（澳华式）。 */
    ACTUAL_WEIGHT_THRESHOLD
}
