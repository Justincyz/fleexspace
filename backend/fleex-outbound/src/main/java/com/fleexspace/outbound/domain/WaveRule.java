package com.fleexspace.outbound.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * 规则波次参数（TC-WP05-003）：每波最多单量 + 是否允许不足量单独成波。
 * 未勾「不足量单独成波」且候选单量不足时，生成必须失败且提示与真实原因一致，
 * 不得报「无符合规则的出库单」这类不符实情的错误（领星缺陷口径）。
 */
@Entity
@Table(name = "out_wave_rule")
public class WaveRule extends BaseEntity {

    @Column(nullable = false, length = 64)
    private String name;

    @Column(nullable = false)
    private Long warehouseId;

    @Column(nullable = false)
    private int maxOrdersPerWave;

    @Column(nullable = false)
    private boolean allowPartialWave;

    @Column(nullable = false)
    private boolean enabled = true;

    public String getName() { return name; }
    public void setName(String v) { this.name = v; }
    public Long getWarehouseId() { return warehouseId; }
    public void setWarehouseId(Long v) { this.warehouseId = v; }
    public int getMaxOrdersPerWave() { return maxOrdersPerWave; }
    public void setMaxOrdersPerWave(int v) { this.maxOrdersPerWave = v; }
    public boolean isAllowPartialWave() { return allowPartialWave; }
    public void setAllowPartialWave(boolean v) { this.allowPartialWave = v; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean v) { this.enabled = v; }
}
