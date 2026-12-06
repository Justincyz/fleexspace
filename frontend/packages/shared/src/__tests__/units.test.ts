import { describe, expect, it } from 'vitest'
import {
  billableWeightLb,
  cmToIn,
  inToCm,
  kgToLb,
  lbToKg,
  maxWeight,
  volumetricWeightKg,
  volumetricWeightLb,
  VOL_DIVISOR_FEDEX,
} from '../units'

describe('单位换算', () => {
  it('lb↔kg 标准值与往返一致性', () => {
    expect(lbToKg(1)).toBeCloseTo(0.45359237, 10)
    expect(kgToLb(1)).toBeCloseTo(2.2046226, 6)
    expect(kgToLb(lbToKg(7.25))).toBeCloseTo(7.25, 10)
  })

  it('corner：0.454kg 边界——略大于 1lb，1lb 则略小于 0.454kg', () => {
    // 批次 R 实测：0.454kg = 1.0009lb，落入 1–2lb 段而非 1lb 段
    expect(kgToLb(0.454)).toBeGreaterThan(1)
    expect(kgToLb(0.454)).toBeCloseTo(1.0009, 3)
    expect(lbToKg(1)).toBeLessThan(0.454)
  })

  it('cm↔in 换算', () => {
    expect(inToCm(1)).toBe(2.54)
    expect(cmToIn(2.54)).toBeCloseTo(1, 10)
    expect(cmToIn(100)).toBeCloseTo(39.3701, 3)
  })

  it('体积重：BIG 样品 100×100×100cm / 5000 = 200kg（规格实测口径）', () => {
    expect(volumetricWeightKg(100, 100, 100)).toBe(200)
    expect(volumetricWeightKg(50, 50, 50)).toBe(25)
  })

  it('体积重英制除数：166 默认 / FedEx 250', () => {
    expect(volumetricWeightLb(10, 10, 10, VOL_DIVISOR_FEDEX)).toBe(4)
    expect(volumetricWeightLb(10, 10, 10)).toBeCloseTo(1000 / 166, 6)
  })

  it('计费重进位：开 = 整磅向上取整，关 = 真实重量（§7.4 二值开关）', () => {
    expect(billableWeightLb(1.0009, true)).toBe(2)
    expect(billableWeightLb(1.0009, false)).toBe(1.0009)
    expect(billableWeightLb(1, true)).toBe(1)
  })

  it('计费重取大', () => {
    expect(maxWeight(1, 200)).toBe(200)
    expect(maxWeight(35, 25)).toBe(35)
  })
})
