import { describe, expect, it } from 'vitest'
import {
  BALANCE_FLOW_TYPE_LABELS,
  canCreateGenericFeeActor,
  canViewGenericFeeActor,
  canVoidGenericFeeActor,
  createGenericFeeRecordLocal,
  discardBill,
  generateBill,
  listGenericFeeRecordsLocal,
  billableGenericFeeRecordsLocal,
  resetMockGenericFeeState,
  roundGenericFeeAmount,
  voidGenericFeeRecordLocal,
  type ResponsibilityActor,
} from '../index'

/**
 * D0003 通用费用记录 mock 引擎（与后端 GenericFeeRecord 服务同语义，
 * backend/README §73）：记账不扣款、校验全腿、作废终态、账单混合/纯
 * 通用费用汇集与废弃回滚、权限挂点 OMP-10.1.1/10.1.7/10.1.5。
 */

const admin: ResponsibilityActor = { account: 'admin', employeeId: 1, permissions: ['OMP-10'] }
const viewer: ResponsibilityActor = {
  account: 'viewer',
  employeeId: 2,
  permissions: ['OMP-10.1.1'],
}
const adjuster: ResponsibilityActor = {
  account: 'adjuster',
  employeeId: 3,
  permissions: ['OMP-10.1.5'],
}
const nobody: ResponsibilityActor = { account: 'nobody', employeeId: 4, permissions: [] }

function createInput(overrides: Record<string, unknown> = {}) {
  return {
    customerCode: '5PAE001',
    amount: '50.123456',
    currency: 'usd',
    remark: '头程海运费',
    today: '2026-12-12',
    nowIso: '2026-12-12T02:00:00.000Z',
    ...overrides,
  }
}

describe('通用费用记录记账与校验（D0003）', () => {
  it('创建只记账：GF 单号、金额 4 位舍入定格、币种归一化大写、业务日期缺省当日', () => {
    const state = resetMockGenericFeeState()
    const record = createGenericFeeRecordLocal(state, createInput(), admin)
    expect(record.docNo).toMatch(/^GF20261212\d{4}$/)
    expect(record.amount).toBe('50.123500')
    expect(record.currency).toBe('USD')
    expect(record.businessDate).toBe('2026-12-12')
    expect(record.status).toBe('UNBILLED')
    expect(record.billDocNo).toBeNull()
    expect(state.records[0]?.docNo).toBe(record.docNo)
  })

  it('负金额冲减放行；零与舍入后为零拒绝；币种非法拒绝', () => {
    const state = resetMockGenericFeeState()
    const negative = createGenericFeeRecordLocal(state, createInput({ amount: '-20' }), admin)
    expect(negative.amount).toBe('-20.000000')
    expect(() => createGenericFeeRecordLocal(state, createInput({ amount: '0' }), admin)).toThrow(
      '金额不能为零',
    )
    expect(() =>
      createGenericFeeRecordLocal(state, createInput({ amount: '0.00001' }), admin),
    ).toThrow('金额不能为零')
    expect(() =>
      createGenericFeeRecordLocal(state, createInput({ currency: 'US' }), admin),
    ).toThrow('币种须为三位字母代码')
    expect(roundGenericFeeAmount('1.23455')).toBe('1.234600')
    expect(roundGenericFeeAmount('-1.23454')).toBe('-1.234500')
  })

  it('关联单据类型与单号同有同无；同填落记录', () => {
    const state = resetMockGenericFeeState()
    expect(() =>
      createGenericFeeRecordLocal(state, createInput({ relatedDocType: 'OUTBOUND_ORDER' }), admin),
    ).toThrow('同时填写或同时留空')
    expect(() =>
      createGenericFeeRecordLocal(state, createInput({ relatedDocNo: 'OBS-1' }), admin),
    ).toThrow('同时填写或同时留空')
    const linked = createGenericFeeRecordLocal(
      state,
      createInput({ relatedDocType: 'OUTBOUND_ORDER', relatedDocNo: 'OBS-1' }),
      admin,
    )
    expect(linked.relatedDocType).toBe('OUTBOUND_ORDER')
    expect(linked.relatedDocNo).toBe('OBS-1')
  })

  it('权限挂点：查看 10.1.1、创建 10.1.7、作废 10.1.7 或 10.1.5，祖先覆盖', () => {
    expect(canViewGenericFeeActor(viewer)).toBe(true)
    expect(canCreateGenericFeeActor(viewer)).toBe(false)
    expect(canVoidGenericFeeActor(viewer)).toBe(false)
    expect(canVoidGenericFeeActor(adjuster)).toBe(true)
    expect(canCreateGenericFeeActor(adjuster)).toBe(false)
    expect(canCreateGenericFeeActor(admin)).toBe(true)
    expect(canViewGenericFeeActor(nobody)).toBe(false)
    const state = resetMockGenericFeeState()
    expect(() => createGenericFeeRecordLocal(state, createInput(), viewer)).toThrow(
      '无创建补入费用权限',
    )
  })
})

describe('作废终态与列表筛选（D0003）', () => {
  it('仅未出账可作废：终态重复作废拦截、已出账拦截、作废后可查', () => {
    const state = resetMockGenericFeeState()
    const record = createGenericFeeRecordLocal(state, createInput(), admin)
    const voided = voidGenericFeeRecordLocal(
      state,
      record.id,
      '录入错误',
      adjuster,
      '2026-12-12T03:00:00.000Z',
    )
    expect(voided.status).toBe('VOIDED')
    expect(voided.voidReason).toBe('录入错误')
    expect(() =>
      voidGenericFeeRecordLocal(state, record.id, null, admin, '2026-12-12T04:00:00.000Z'),
    ).toThrow('终态不可恢复')
    const billed = state.records.find((r) => r.docNo === 'GF202612100001')!
    billed.status = 'BILLED'
    billed.billDocNo = 'BL-TEST'
    expect(() =>
      voidGenericFeeRecordLocal(state, billed.id, null, admin, '2026-12-12T04:00:00.000Z'),
    ).toThrow('已出账记录不可作废')
    expect(() =>
      voidGenericFeeRecordLocal(state, record.id, null, viewer, '2026-12-12T04:00:00.000Z'),
    ).toThrow('无作废通用费用记录权限')
    const voidedList = listGenericFeeRecordsLocal(state, {
      customerCode: '5PAE001',
      status: 'VOIDED',
    })
    expect(voidedList.map((r) => r.docNo)).toContain(record.docNo)
  })

  it('列表客户/状态/币种筛选；可出账候选仅未出账', () => {
    const state = resetMockGenericFeeState()
    expect(listGenericFeeRecordsLocal(state, { customerCode: '5PAE001' })).toHaveLength(2)
    expect(
      listGenericFeeRecordsLocal(state, { customerCode: '5PAE001', currency: 'EUR' }),
    ).toHaveLength(0)
    expect(
      listGenericFeeRecordsLocal(state, { customerCode: '5PAE002', status: 'VOIDED' }),
    ).toHaveLength(1)
    expect(billableGenericFeeRecordsLocal(state, '5PAE001').map((r) => r.docNo)).toEqual([
      'GF202612100001',
      'GF202612100002',
    ])
  })
})

describe('账单汇集与废弃回滚（D0003）', () => {
  it('只含通用费用独立出账：总额/账期汇集、记录转已出账回填账单号', () => {
    const state = resetMockGenericFeeState()
    const records = billableGenericFeeRecordsLocal(state, '5PAE001')
    const { bill, documents, genericFeeRecords } = generateBill({
      docNo: 'BL-GF-ONLY',
      customerCode: '5PAE001',
      documents: [],
      genericFeeRecords: records,
      createdAtIso: '2026-12-12T00:00:00.000Z',
    })
    expect(documents).toHaveLength(0)
    expect(bill.totalAmount).toBe('113.500000')
    expect(bill.periodStart).toBe('2026-12-10')
    expect(bill.genericFeeDocNos).toEqual(['GF202612100001', 'GF202612100002'])
    expect(
      genericFeeRecords.every((r) => r.status === 'BILLED' && r.billDocNo === 'BL-GF-ONLY'),
    ).toBe(true)
    const discarded = discardBill(bill, [], genericFeeRecords)
    expect(discarded.bill.status).toBe('DISCARDED')
    expect(
      discarded.genericFeeRecords.every((r) => r.status === 'UNBILLED' && r.billDocNo === null),
    ).toBe(true)
  })

  it('两者皆空拒绝；跨币种/已作废记录混入拦截', () => {
    const state = resetMockGenericFeeState()
    expect(() =>
      generateBill({
        docNo: 'BL-EMPTY',
        customerCode: '5PAE001',
        documents: [],
        genericFeeRecords: [],
        createdAtIso: '2026-12-12T00:00:00.000Z',
      }),
    ).toThrow('请先勾选')
    const eur = createGenericFeeRecordLocal(
      state,
      createInput({ amount: '10', currency: 'EUR' }),
      admin,
    )
    const usd = billableGenericFeeRecordsLocal(state, '5PAE001').filter((r) => r.currency === 'USD')
    expect(() =>
      generateBill({
        docNo: 'BL-MIX-CUR',
        customerCode: '5PAE001',
        documents: [],
        genericFeeRecords: [...usd, eur],
        createdAtIso: '2026-12-12T00:00:00.000Z',
      }),
    ).toThrow('同一客户同一币种')
    const voided = state.records.find((r) => r.status === 'VOIDED')!
    expect(() =>
      generateBill({
        docNo: 'BL-VOIDED',
        customerCode: '5PAE002',
        documents: [],
        genericFeeRecords: [voided],
        createdAtIso: '2026-12-12T00:00:00.000Z',
      }),
    ).toThrow('同一客户同一币种')
  })

  it('流水新类型文案映射齐全', () => {
    expect(BALANCE_FLOW_TYPE_LABELS.GENERIC_FEE_CHARGE).toBe('通用费用扣费')
    expect(BALANCE_FLOW_TYPE_LABELS.GENERIC_FEE_REVERSAL).toBe('通用费用冲回')
  })
})
