package com.fleexspace.masterdata.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * 组合产品子件（TC-WP02-005）：组合 SKU → 子件 SKU × 单件用量。
 * 组合本体不产生独立库存行（口径标注，见 Product.Kind）；入库按组合登记、拣货按子件展开。
 */
@Entity
@Table(name = "md_product_component",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "combo_product_id", "component_product_id"}))
public class ProductComponent extends BaseEntity {

    @Column(name = "combo_product_id", nullable = false)
    private Long comboProductId;

    @Column(name = "component_product_id", nullable = false)
    private Long componentProductId;

    /** 每 1 件组合产品含该子件的数量 */
    @Column(nullable = false)
    private int qtyPerCombo;

    public Long getComboProductId() { return comboProductId; }
    public void setComboProductId(Long comboProductId) { this.comboProductId = comboProductId; }
    public Long getComponentProductId() { return componentProductId; }
    public void setComponentProductId(Long componentProductId) { this.componentProductId = componentProductId; }
    public int getQtyPerCombo() { return qtyPerCombo; }
    public void setQtyPerCombo(int qtyPerCombo) { this.qtyPerCombo = qtyPerCombo; }
}
