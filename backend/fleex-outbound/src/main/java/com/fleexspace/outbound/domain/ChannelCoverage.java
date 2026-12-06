package com.fleexspace.outbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.math.BigDecimal;

/**
 * 渠道校验覆盖（WP-05 的分区/称重校验数据模型）：渠道 × 邮编段 × 计费重上限。
 * 提交校验语义（规格 §10.1）：收件邮编不落任何段 → 未分区；计费重超过命中段上限 → 超段；
 * 两者任一失败订单直入 OMS 异常、不锁定库存。
 *
 * <p>本表是 WP-08 物流费引擎落地前的校验模型：WP-08 将以真实分区方案 + 重量段表
 * 驱动同一校验语义，届时本表退役或迁移，校验服务接口不变。
 */
@Entity
@Table(name = "out_channel_coverage")
public class ChannelCoverage extends BaseEntity {

    @Column(nullable = false, length = 64)
    private String channelCode;

    /** 邮编段下界（含，字符串序与数值序一致的定长邮编）。 */
    @Column(nullable = false, length = 32)
    private String zipFrom;

    /** 邮编段上界（含）。 */
    @Column(nullable = false, length = 32)
    private String zipTo;

    /** 该段计费重上限（kg）：计费重超过即超段校验失败。 */
    @Column(nullable = false, precision = 12, scale = 3)
    private BigDecimal maxBillingWeightKg;

    /** 体积重除数（cm³/kg）：默认 5000（QS26112100 模板口径），渠道可独立配置（如 FedEx 250 英制换算等效值）。 */
    @Column(nullable = false)
    private int volumetricDivisor = 5000;

    public String getChannelCode() { return channelCode; }
    public void setChannelCode(String v) { this.channelCode = v; }
    public String getZipFrom() { return zipFrom; }
    public void setZipFrom(String v) { this.zipFrom = v; }
    public String getZipTo() { return zipTo; }
    public void setZipTo(String v) { this.zipTo = v; }
    public BigDecimal getMaxBillingWeightKg() { return maxBillingWeightKg; }
    public void setMaxBillingWeightKg(BigDecimal v) { this.maxBillingWeightKg = v; }
    public int getVolumetricDivisor() { return volumetricDivisor; }
    public void setVolumetricDivisor(int v) { this.volumetricDivisor = v; }
}
