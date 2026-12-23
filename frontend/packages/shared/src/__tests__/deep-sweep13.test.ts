import { describe, expect, it } from 'vitest'
import { surchargeFormFromDto, surchargePayloadFromForm, type OmpFreightSurchargeDto } from '../api'

/**
 * 深挖十三轮·前端：附加费编辑全字段——DTO ↔ 表单 ↔ 保存载荷
 * 双向转换（空值口径：空串/undefined → null，不臆造 0）。
 */
const view: OmpFreightSurchargeDto = {
  surcharge: {
    id: 42,
    freightId: 5,
    name: '住宅附加费',
    category: 'GENERAL',
    calcType: 'FIXED',
    amount: '5.50',
    ratePct: null,
    pctBase: null,
    conditionType: 'ADDRESS_TYPE',
    residentialAmount: 5.5,
    commercialAmount: 0,
    calcFuel: true,
    mutexGroup: 'ADDR',
    mutexSeq: 1,
    mutexMode: 'MAX_AMOUNT',
    rateSource: 'FIXED',
    rateTableId: null,
    discountFactor: null,
    minBillingWeight: 10,
    sortOrder: 3,
    enabled: true,
  },
  windows: [{ fromDate: '2026-11-01', toDate: '2026-12-31' }],
  provinceRates: [{ province: 'CA', ratePct: '2.5' }],
}

describe('附加费编辑表单转换', () => {
  it('DTO → 表单：数字字符串转 number、子行深拷贝', () => {
    const form = surchargeFormFromDto(view)
    expect(form.name).toBe('住宅附加费')
    expect(form.amount).toBe(5.5)
    expect(form.ratePct).toBeUndefined()
    expect(form.windows).toEqual([{ fromDate: '2026-11-01', toDate: '2026-12-31' }])
    expect(form.provinceRates).toEqual([{ province: 'CA', ratePct: 2.5 }])
    form.windows[0].fromDate = '2027-01-01'
    expect(view.windows[0].fromDate).toBe('2026-11-01')
  })

  it('表单 → 载荷：全字段下发，空互斥组/空窗行收口为 null/剔除', () => {
    const form = surchargeFormFromDto(view)
    form.name = '住宅附加费（改）'
    form.amount = 6.25
    form.mutexGroup = '  '
    form.mutexMode = undefined
    form.windows.push({ fromDate: '', toDate: '' })
    form.provinceRates.push({ province: ' ', ratePct: undefined })
    const payload = surchargePayloadFromForm(5, form)
    expect(payload.freightId).toBe(5)
    expect(payload.name).toBe('住宅附加费（改）')
    expect(payload.amount).toBe(6.25)
    expect(payload.mutexGroup).toBeNull()
    expect(payload.mutexMode).toBeNull()
    expect(payload.ratePct).toBeNull()
    expect(payload.windows).toEqual([{ fromDate: '2026-11-01', toDate: '2026-12-31' }])
    expect(payload.provinceRates).toEqual([{ province: 'CA', ratePct: 2.5 }])
    expect(payload.enabled).toBe(true)
    expect(payload.sortOrder).toBe(3)
  })
})
