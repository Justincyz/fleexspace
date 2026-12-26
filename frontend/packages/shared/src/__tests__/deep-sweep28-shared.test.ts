import { describe, expect, it } from 'vitest'
import {
  MOCK_BILLS,
  MOCK_RECHARGES,
  accountCards,
  correctRecharge,
  createDirtyTracker,
  moneyToMicro,
  parseBandImport,
  validateBandRows,
  writeOffBill,
} from '../index'

/**
 * 深挖二十八轮·shared 横切审计实锤：mock 引擎金额校验与 real 口径对齐
 * （核销负数反核销、充值更正负额、账户卡待核销混币种、段表负价/
 * Infinity 导入、金额指数无上限、脏判定 Invalid Date 抛错）。
 */

describe('深挖二十八轮：mock 金额校验对齐 real', () => {
  it('核销金额须大于 0：负数/零拒绝，已核销额不动', () => {
    const bill = { ...MOCK_BILLS[0], status: 'RECONCILED' as const, writtenOffAmount: '50.000000' }
    expect(() => writeOffBill(bill, '-20')).toThrow(/大于 0/)
    expect(() => writeOffBill(bill, '0')).toThrow(/大于 0/)
  })

  it('充值更正金额须大于 0（同提交口径）', () => {
    const pending = MOCK_RECHARGES.find((r) => r.status === 'PENDING')!
    expect(() => correctRecharge(pending, { amount: '-999' })).toThrow(/大于 0/)
    expect(() => correctRecharge(pending, { amount: '0' })).toThrow(/大于 0/)
    expect(correctRecharge(pending, { amount: '123.45' }).amount).toBe('123.45')
  })

  it('账户卡待核销只计本币种账单', () => {
    const cards = accountCards(
      {
        customerCode: 'C1',
        currency: 'USD',
        balance: '100.000000',
        creditLimit: '0.000000',
        warningBalance: '0.000000',
        frozenAmount: '0.000000',
      } as never,
      [
        {
          customerCode: 'C1',
          currency: 'EUR',
          status: 'RECONCILED',
          totalAmount: '70.000000',
          writtenOffAmount: '0.000000',
        },
        {
          customerCode: 'C1',
          currency: 'USD',
          status: 'RECONCILED',
          totalAmount: '30.000000',
          writtenOffAmount: '10.000000',
        },
      ] as never,
    )
    expect(cards.pendingWriteOffAmount).toBe('20.000000')
  })

  it('段表导入拒绝负重量/负价/Infinity（整文件原子失败）', () => {
    expect(parseBandImport('Z1,-1,5').errors.length).toBeGreaterThan(0)
    expect(parseBandImport('Z1,1,-5').errors.length).toBeGreaterThan(0)
    expect(parseBandImport('Z1,1,Infinity').errors.length).toBeGreaterThan(0)
    expect(parseBandImport('Z1,0,5').errors.length).toBeGreaterThan(0)
    expect(validateBandRows([{ zone: 'Z1', endWeight: 1, price: Number.NaN }]).length).toBeGreaterThan(0)
    expect(parseBandImport('Z1,1,0').errors).toEqual([])
  })

  it('金额指数/位数设界：超限抛无法解析，不生成天文 bigint', () => {
    expect(() => moneyToMicro('1e100000')).toThrow(/无法解析金额/)
    expect(() => moneyToMicro('1e-100000')).toThrow(/无法解析金额/)
    expect(moneyToMicro('1.5e3')).toBe(1500_000000n)
  })

  it('脏判定 Invalid Date 不抛错且与有效日期不等', () => {
    const tracker = createDirtyTracker({ at: new Date('2026-12-25T00:00:00Z') })
    expect(tracker.isDirty({ at: new Date(Number.NaN) })).toBe(true)
    expect(tracker.isDirty({ at: new Date('2026-12-25T00:00:00Z') })).toBe(false)
  })
})
