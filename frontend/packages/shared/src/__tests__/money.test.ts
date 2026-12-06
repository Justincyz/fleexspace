import { describe, expect, it } from 'vitest'
import { addMoney, formatMoney, microToString, moneyToMicro, sumMoney } from '../money'

describe('金额工具（规格 §2.3：存 6 位、显 4 位）', () => {
  it('解析为微单位整数，无浮点误差', () => {
    expect(moneyToMicro('0.000001')).toBe(1n)
    expect(moneyToMicro('6.5000')).toBe(6_500_000n)
    expect(moneyToMicro(0.1) + moneyToMicro(0.2)).toBe(moneyToMicro('0.3'))
    expect(moneyToMicro('1e2')).toBe(100_000_000n)
  })

  it('求和精确：0.1 + 0.2 = 0.300000', () => {
    expect(sumMoney(['0.1', '0.2'])).toBe('0.300000')
    expect(microToString(addMoney('47.6138', '0.0002'))).toBe('47.614000')
  })

  it('展示 4 位：常规值与千分位', () => {
    expect(formatMoney('6.5')).toBe('6.5000')
    expect(formatMoney('1234567.891')).toBe('1,234,567.8910')
    expect(formatMoney('1234567.891', { thousands: false })).toBe('1234567.8910')
  })

  it('corner：0.00005 在 4 位展示时 half-up 进位为 0.0001', () => {
    expect(formatMoney('0.00005')).toBe('0.0001')
    expect(formatMoney('0.000049')).toBe('0.0000')
    expect(formatMoney('0.000051')).toBe('0.0001')
    expect(formatMoney('2.00005')).toBe('2.0001')
  })

  it('corner：微负数舍入到 0 时不显示负号', () => {
    expect(formatMoney('-0.00001')).toBe('0.0000')
    expect(formatMoney('-0.00005')).toBe('-0.0001')
    expect(formatMoney('-12.34567')).toBe('-12.3457')
  })

  it('内部 6 位口径保留未舍入值（账户按未舍入扣款）', () => {
    // 显示合计与余额变动可差 0.0002 的实测场景：内部值不被展示舍入污染
    expect(microToString(moneyToMicro('47.613802'))).toBe('47.613802')
    expect(formatMoney('47.613802')).toBe('47.6138')
  })

  it('非法输入抛错', () => {
    expect(() => moneyToMicro('abc')).toThrow()
    expect(() => moneyToMicro(Number.NaN)).toThrow()
    expect(() => formatMoney('1', { decimals: 7 })).toThrow()
  })
})
