/**
 * 单位换算 —— 规格 §2.3：存储层统一公制 + 原始录入值双存；
 * 计费场景的体积重除数：公制 5000（cm→kg）、英制 166（in→lb）、FedEx 250（in→lb）。
 */

/** 1 lb = 0.45359237 kg（国际标准磅，精确值） */
export const LB_TO_KG = 0.45359237
/** 1 in = 2.54 cm（精确值） */
export const IN_TO_CM = 2.54

/** 体积重除数：公制（长宽高 cm → kg） */
export const VOL_DIVISOR_METRIC = 5000
/** 体积重除数：英制（长宽高 in → lb），USPS/GOFO 等 */
export const VOL_DIVISOR_IMPERIAL = 166
/** 体积重除数：FedEx（长宽高 in → lb） */
export const VOL_DIVISOR_FEDEX = 250

export function kgToLb(kg: number): number {
  return kg / LB_TO_KG
}

export function lbToKg(lb: number): number {
  return lb * LB_TO_KG
}

export function cmToIn(cm: number): number {
  return cm / IN_TO_CM
}

export function inToCm(inch: number): number {
  return inch * IN_TO_CM
}

/** 体积重（kg）：长宽高单位 cm，除数默认 5000 */
export function volumetricWeightKg(
  lengthCm: number,
  widthCm: number,
  heightCm: number,
  divisor: number = VOL_DIVISOR_METRIC,
): number {
  return (lengthCm * widthCm * heightCm) / divisor
}

/** 体积重（lb）：长宽高单位 in，除数默认 166（FedEx 传 250） */
export function volumetricWeightLb(
  lengthIn: number,
  widthIn: number,
  heightIn: number,
  divisor: number = VOL_DIVISOR_IMPERIAL,
): number {
  return (lengthIn * widthIn * heightIn) / divisor
}

/**
 * 计费重（lb）：渠道「重量进位」开时向上取整到整磅，关时用真实重量
 * （规格 §7.4 实测：进位只有开/关二值，无 0.1/0.5 粒度）。
 */
export function billableWeightLb(actualLb: number, carry: boolean): number {
  return carry ? Math.ceil(actualLb) : actualLb
}

/** 计费重（kg）：进位开时向上取整到整 kg */
export function billableWeightKg(actualKg: number, carry: boolean): number {
  return carry ? Math.ceil(actualKg) : actualKg
}

/** 实重与体积重取大（计费重通用口径） */
export function maxWeight(actual: number, volumetric: number): number {
  return Math.max(actual, volumetric)
}
