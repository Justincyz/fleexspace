import { describe, expect, it } from 'vitest'
import {
  CURRENCY_OPTIONS,
  INTEGRATION_MESSAGE_STATUS_LABELS,
  RECHARGE_VOUCHER_STATUS_LABELS,
  TIME_ZONE_OPTIONS,
  currencyOptionsWith,
  integrationMessageFromDto,
  rechargeVoucherFromDto,
  timeZoneOptionsWith,
} from '../index'

/** 深挖三十二轮：§152 SENDING/REMOVED 呈现 + 币种/时区选项全量（§121 登记） */
describe('deep-sweep32 shared', () => {
  it('SENDING 状态有中文标签，认领字段 DTO 透传（缺省 null）', () => {
    expect(INTEGRATION_MESSAGE_STATUS_LABELS.SENDING).toBe('发送中')
    const row = integrationMessageFromDto({
      id: 1,
      direction: 'OUTBOUND',
      connectionId: 2,
      messageType: 'CALLBACK',
      poolEntryId: null,
      forecastPoolEntryId: null,
      externalRef: null,
      status: 'SENDING',
      outcome: null,
      attempts: 1,
      nextRetryAt: '2026-12-25T12:05:00Z',
      lastError: null,
      ownerAccount: 'ops',
      sentAt: null,
      createdAt: '2026-12-25T12:00:00Z',
      claimedBy: 'dispatcher-1',
      claimedAt: '2026-12-25T12:00:01Z',
      leaseUntil: '2026-12-25T12:05:00Z',
    })
    expect(row.claimedBy).toBe('dispatcher-1')
    expect(row.claimedAtIso).toBe('2026-12-25T12:00:01Z')
    expect(row.leaseUntilIso).toBe('2026-12-25T12:05:00Z')
  })

  it('REMOVED 凭证有标签且 downloadable 恒 false（DTO 误报 true 也不放行）', () => {
    expect(RECHARGE_VOUCHER_STATUS_LABELS.REMOVED).toContain('已清理')
    const row = rechargeVoucherFromDto({
      id: 3,
      rechargeOrderId: 4,
      fileName: 'v.pdf',
      extension: 'pdf',
      contentType: 'application/pdf',
      sizeBytes: 10,
      status: 'REMOVED',
      scanStatus: 'PASSED',
      downloadable: true,
    })
    expect(row.status).toBe('REMOVED')
    expect(row.downloadable).toBe(false)
  })

  it('币种/时区选项覆盖运营国家且无重复，现值不在表内时补入不静默改值', () => {
    const codes = CURRENCY_OPTIONS.map((o) => o.value)
    for (const c of ['USD', 'EUR', 'GBP', 'PLN', 'CAD', 'AUD', 'CNY']) expect(codes).toContain(c)
    expect(new Set(codes).size).toBe(codes.length)
    const zones = TIME_ZONE_OPTIONS.map((o) => o.value)
    for (const z of [
      'UTC',
      'America/Los_Angeles',
      'America/Chicago',
      'America/New_York',
      'America/Toronto',
      'Europe/Berlin',
      'Europe/London',
      'Europe/Warsaw',
      'Australia/Sydney',
      'Asia/Shanghai',
    ])
      expect(zones).toContain(z)
    expect(new Set(zones).size).toBe(zones.length)
    expect(currencyOptionsWith('XXX')[0]).toEqual({ value: 'XXX', label: 'XXX' })
    expect(timeZoneOptionsWith('Custom/Zone')[0].value).toBe('Custom/Zone')
    expect(currencyOptionsWith('USD')).toEqual(CURRENCY_OPTIONS)
    expect(timeZoneOptionsWith('')).toEqual(TIME_ZONE_OPTIONS)
  })
})
