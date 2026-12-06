package com.fleexspace.inbound.service;

/**
 * 入库前置计费策略接缝（规格 §7.7 设置项「入库前置计费开关」，TC-WP07-025 执行侧，WP-09）：
 * 开关与客户名单属计费域全局设置（fleex-billing 的 BillingSettingsService），入库域只定义
 * 本接缝、经 ObjectProvider 可选装配。装配且对客户生效时，入库费用单的生成/计费时点由
 * 「上架全部完成」提前到「收货完成」（按实收件数计费，与上架口径同一生成方法、幂等不重单）；
 * 未装配时恒为关（WP-04 既有口径不变）。
 */
public interface InboundPreChargePolicy {

    boolean preChargeApplies(Long tenantId, Long customerId);
}
