package com.fleexspace.platform.service;

/**
 * 附件卷容量贡献者 SPI（深挖二十五轮，容量含凭证体积销 §147 登记）：
 * 公告附件与充值凭证共用同一存储卷，容量水位须合并计量；凭证表在
 * billing、容量服务在 platform，依赖方向 billing→platform 不能反向
 * 注入，故 platform 定义贡献者接口、billing 实现（与孤儿对账放
 * billing 同一问题的两种解法）。无实现装配时贡献为 0，退化为公告口径。
 */
public interface AttachmentCapacityContributor {

    /** 分项名（巡检审计 detail 分项呈现用，如 voucherBytes）。 */
    String name();

    /** 该来源在租户下占用卷的字节数（文件体仍在卷上的行合计）。 */
    long usedBytes(Long tenantId);
}
