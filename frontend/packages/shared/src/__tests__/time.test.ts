import { describe, expect, it } from 'vitest'
import {
  dateInTimeZone,
  formatDateTimeInTimeZone,
  isExpiredOnWarehouseDate,
  isValidTimeZone,
  resolveDisplayTimeZone,
} from '../time'

const LA = 'America/Los_Angeles'
const SHANGHAI = 'Asia/Shanghai'

describe('时区渲染（规格 §2.3）', () => {
  it('同一 UTC 时刻在不同时区渲染不同日期时间', () => {
    expect(formatDateTimeInTimeZone('2026-01-01T00:00:00Z', SHANGHAI)).toBe('2026-01-01 08:00:00')
    expect(formatDateTimeInTimeZone('2026-01-01T00:00:00Z', LA)).toBe('2025-12-31 16:00:00')
    expect(formatDateTimeInTimeZone('2026-01-01T00:00:00Z', 'UTC')).toBe('2026-01-01 00:00:00')
  })

  it('corner：跨时区日期漂移——同一时刻洛杉矶 12-30、上海 12-31', () => {
    // 领星实测：认领失效日 WMS 显示 2026-12-30、OMS 显示 2026-12-31
    const instant = '2026-12-31T07:30:00Z'
    expect(dateInTimeZone(instant, LA)).toBe('2026-12-30')
    expect(dateInTimeZone(instant, SHANGHAI)).toBe('2026-12-31')
  })

  it('到期判定以仓库时区为准：洛杉矶仍是 12-30 时未到期（与查看端无关）', () => {
    const instant = '2026-12-31T07:30:00Z' // 上海已 12-31，洛杉矶仍 12-30
    expect(isExpiredOnWarehouseDate('2026-12-30', instant, LA)).toBe(false)
  })

  it('到期日当天仍有效，仓库时区进入次日才到期', () => {
    // 洛杉矶 12-30 当天（UTC 12-30 20:00 = LA 12-30 12:00）
    expect(isExpiredOnWarehouseDate('2026-12-30', '2026-12-30T20:00:00Z', LA)).toBe(false)
    // 洛杉矶进入 12-31（UTC 12-31 08:00 = LA 12-31 00:00）
    expect(isExpiredOnWarehouseDate('2026-12-30', '2026-12-31T08:00:00Z', LA)).toBe(true)
  })

  it('D-53-02：空/非法时区不抛错，安全兜底 UTC 且明示未配置', () => {
    for (const bad of ['', 'Not/AZone', null, undefined]) {
      expect(isValidTimeZone(bad)).toBe(false)
      expect(resolveDisplayTimeZone(bad)).toEqual({ timeZone: 'UTC', configured: false })
    }
    expect(formatDateTimeInTimeZone('2026-01-01T00:00:00Z', '')).toBe('2026-01-01 00:00:00')
    expect(formatDateTimeInTimeZone('2026-01-01T00:00:00Z', 'Not/AZone')).toBe(
      '2026-01-01 00:00:00',
    )
    expect(dateInTimeZone('2026-01-01T00:00:00Z', '')).toBe('2026-01-01')
  })

  it('D-53-02：正常时区原样解析 configured=true', () => {
    expect(isValidTimeZone(LA)).toBe(true)
    expect(resolveDisplayTimeZone(LA)).toEqual({ timeZone: LA, configured: true })
  })

  it('非法输入抛错', () => {
    expect(() => dateInTimeZone('not-a-date', LA)).toThrow()
    expect(() => isExpiredOnWarehouseDate('2026/12/30', '2026-12-31T00:00:00Z', LA)).toThrow()
  })
})
