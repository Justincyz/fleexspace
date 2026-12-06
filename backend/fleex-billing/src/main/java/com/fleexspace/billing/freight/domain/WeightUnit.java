package com.fleexspace.billing.freight.domain;

/**
 * 物流费重量单位制（规格 §7.4）：模板原生支持公制（kg/cm/CBM、除数 5000）与英制（lb/in/CBF、除数 166，FedEx 类 250）。
 * 除数始终以「本单位制下的体积单位 ÷ 重量单位」表达：KG → cm³/kg；LB → in³/lb。
 */
public enum WeightUnit {
    KG,
    LB
}
