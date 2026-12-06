import { describe, expect, it } from 'vitest'
import {
  applyTopUp,
  claimEffectiveStatus,
  claimExpiryFrom,
  claimLandingLocation,
  confirmOverageByCustomer,
  confirmShortageByCustomer,
  customerStockRows,
  destroyDecide,
  destroySubmitGate,
  feeDocState,
  matchArrivalScan,
  mixedSkusAtLocation,
  MOCK_CLAIMS,
  MOCK_DESTROY_REQUESTS,
  MOCK_DISCREPANCIES,
  MOCK_INBOUND_ORDERS,
  MOCK_PUTAWAY_ORDERS,
  MOCK_TRANSSHIPMENTS,
  omsInboundSelectableProducts,
  omsSelectableStockProducts,
  orderInTransitQty,
  putawayProgress,
  receivingBlockers,
  submitReceiving,
  transshipmentCloseBlock,
  validateClaimInput,
  type InboundOrderRecord,
} from '../inbound'

const order = (code: string): InboundOrderRecord =>
  JSON.parse(
    JSON.stringify(MOCK_INBOUND_ORDERS.find((o) => o.code === code)!),
  ) as InboundOrderRecord

describe('在途量口径（WP-04）', () => {
  it('TC-WP04：在途 = Σ(预报−实收) + Σ(实收−已上架)', () => {
    // IB-002：SKU01 (10−7)+(7−0)=10，BIG (2−2)+(2−0)=2 → 12
    expect(orderInTransitQty(order('IB2612060002'))).toBe(12)
    // IB-003：(12−12)+(12−5)=7
    expect(orderInTransitQty(order('IB2612060003'))).toBe(7)
    // IB-005 已完成 → 0
    expect(orderInTransitQty(order('IB2612060005'))).toBe(0)
  })
})

describe('费用单生成口径（§5.1 / 前置计费）', () => {
  it('TC-WP04-003：部分上架不生成费用单，提示口径含整单生成规则', () => {
    const fee = feeDocState(order('IB2612060003'))
    expect(fee.generated).toBe(false)
    expect(fee.note).toContain('部分上架不生成费用单')
    expect(fee.note).toContain('全部上架完成时按整单数量生成')
  })

  it('TC-WP04-008：全部上架完成 → 费用单于上架完成时生成', () => {
    const fee = feeDocState(order('IB2612060005'))
    expect(fee.generated).toBe(true)
    expect(fee.trigger).toBe('上架完成')
  })

  it('前置计费名单客户：费用单于收货完成时按实收生成（WP-09 采纳口径）', () => {
    const fee = feeDocState(order('IB2612060004'))
    expect(fee.generated).toBe(true)
    expect(fee.trigger).toBe('收货完成')
  })
})

describe('收货：新品维护门 / 少收差异 / 超收双闸', () => {
  it('★ TC-WP04-007：新品未维护 → 收货拦截且单据状态不变', () => {
    const o = order('IB2612060001')
    expect(receivingBlockers(o)).toEqual(['MUSETESTSKU03-LONG'])
    const res = submitReceiving(
      o,
      { 'MUSETESTSKU03-LONG': 10 },
      { overageAllowed: false, secondConfirmed: false },
    )
    expect(res.ok).toBe(false)
    expect(res.errors[0]).toContain('新品维护')
    expect(res.order.status).toBe('submitted')
  })

  it('★ TC-WP04-001：少收生成差异记录并进入补收队列，按实收落单', () => {
    const o = order('IB2612060002')
    const res = submitReceiving(
      o,
      { MUSETESTSKU01: 7, 'MUSETESTSKU02-BIG': 2 },
      { overageAllowed: false, secondConfirmed: false },
    )
    expect(res.ok).toBe(true)
    expect(res.discrepancies).toHaveLength(1)
    expect(res.discrepancies[0]).toMatchObject({
      kind: 'shortage',
      sku: 'MUSETESTSKU01',
      diffQty: 3,
      status: 'pending_topup',
    })
    expect(res.order.status).toBe('received')
  })

  it('TC-WP04-002：超收双闸——开关关拦截；开但无二次确认拦截；双闸齐备放行', () => {
    const o = order('IB2612060002')
    const input = { MUSETESTSKU01: 11, 'MUSETESTSKU02-BIG': 2 }
    const closed = submitReceiving(o, input, { overageAllowed: false, secondConfirmed: true })
    expect(closed.ok).toBe(false)
    expect(closed.errors[0]).toContain('超收开关未开启')
    const noConfirm = submitReceiving(o, input, { overageAllowed: true, secondConfirmed: false })
    expect(noConfirm.ok).toBe(false)
    expect(noConfirm.errors[0]).toContain('二次确认')
    const open = submitReceiving(o, input, { overageAllowed: true, secondConfirmed: true })
    expect(open.ok).toBe(true)
    // S3-2（QA 第 14 轮）：双闸放行后生成 OVERAGE 差异记录入队，与后端 InboundService 口径对齐
    expect(open.discrepancies).toHaveLength(1)
    expect(open.discrepancies[0]).toMatchObject({
      kind: 'overage',
      sku: 'MUSETESTSKU01',
      forecastQty: 10,
      receivedQty: 11,
      diffQty: 1,
      status: 'overage_pending',
    })
    const closedOverage = confirmOverageByCustomer(open.discrepancies[0])
    expect(closedOverage.status).toBe('closed_customer')
    expect(closedOverage.closeReason).toContain('客户确认超收')
  })

  it('补收达预报量关闭差异（TOPUP_RECEIVED）；客户确认亦可结案', () => {
    const disc = { ...MOCK_DISCREPANCIES[0] }
    const partial = applyTopUp(disc, 2)
    expect(partial.status).toBe('pending_topup')
    expect(partial.diffQty).toBe(1)
    const full = applyTopUp(disc, 3)
    expect(full.status).toBe('closed_topup')
    expect(full.closeReason).toContain('TOPUP_RECEIVED')
    const byCustomer = confirmShortageByCustomer(disc)
    expect(byCustomer.status).toBe('closed_customer')
  })
})

describe('上架进度与混放判定', () => {
  it('TC-WP04-003：上架进度按行累计，部分不算完成（未上架量有落点呈现）', () => {
    expect(putawayProgress(MOCK_PUTAWAY_ORDERS[0])).toEqual({ total: 12, done: 5, complete: false })
    expect(putawayProgress(MOCK_PUTAWAY_ORDERS[1]).complete).toBe(true)
  })

  it('混放：目标库位已有其他 SKU → 需确认；同 SKU 不触发', () => {
    expect(mixedSkusAtLocation('MUSEKW01', 'MUSETESTSKU03-LONG')).toEqual(
      expect.arrayContaining(['MUSETESTSKU01', 'MUSETESTSKU02-BIG']),
    )
    expect(mixedSkusAtLocation('MUSEKW02', 'MUSETESTSKU01')).toEqual([])
  })
})

describe('到仓扫描匹配（双通道同规则）', () => {
  it('TC-WP04-006：匹配顺序 跟踪号→入库单号→箱唛→退件跟踪号', () => {
    expect(matchArrivalScan('MUSETEST-TRK-001')).toMatchObject({
      kind: 'inbound',
      refCode: 'IB2612060001',
    })
    expect(matchArrivalScan('IB2612060002')).toMatchObject({
      kind: 'inbound',
      refCode: 'IB2612060002',
    })
    expect(matchArrivalScan('MUSEBOX-003')).toMatchObject({
      kind: 'inbound',
      refCode: 'IB2612060003',
    })
    expect(matchArrivalScan('MUSETEST-RTN-001')).toMatchObject({
      kind: 'return',
      refCode: 'RT2612060001',
    })
    expect(matchArrivalScan('MUSETEST-TS-002')).toMatchObject({
      kind: 'transshipment',
      refCode: 'TS2612060002',
    })
  })

  it('全部未命中 → canCreateClaim；空输入不给认领入口', () => {
    expect(matchArrivalScan('UNKNOWN-999')).toMatchObject({ kind: 'none', canCreateClaim: true })
    expect(matchArrivalScan('  ')).toMatchObject({ kind: 'none', canCreateClaim: false })
  })
})

describe('认领单：+30 天单字段 / 到期落点', () => {
  it('TC-WP04-014：失效日期 = 建单日 +30 天（纯日期运算）', () => {
    expect(claimExpiryFrom('2026-11-30')).toBe('2026-12-30')
    expect(claimExpiryFrom('2026-12-05')).toBe('2027-01-04')
  })

  it('TC-WP04-015：到期判定只看仓库时区日期，同一时刻三端一致', () => {
    const claim = MOCK_CLAIMS[0] // IC2612010RS，失效 2026-12-30，仓 America/Los_Angeles
    // UTC 2026-12-31 06:00 → LA 日期 2026-12-30（到期日当天仍有效）
    expect(claimEffectiveStatus(claim, '2026-12-31T06:00:00Z', 'America/Los_Angeles')).toBe(
      'pending',
    )
    // UTC 2027-01-01 12:00 → LA 日期 2027-01-01 > 2026-12-30 → 已到期
    expect(claimEffectiveStatus(claim, '2027-01-01T12:00:00Z', 'America/Los_Angeles')).toBe(
      'expired',
    )
  })

  it('已认领永不到期；到期落点为异常区虚拟库位（永不为空）', () => {
    const claimed = MOCK_CLAIMS[1]
    expect(claimEffectiveStatus(claimed, '2028-01-01T00:00:00Z', 'America/Los_Angeles')).toBe(
      'claimed',
    )
    const claim = MOCK_CLAIMS[0]
    expect(claimLandingLocation(claim, 'expired')).toContain('Virtual_Location')
    expect(claimLandingLocation(claim, 'pending')).toBe('MUSEKW01')
  })

  it('TC-WP04-014：认领表单校验——跟踪号必填、图片 ≤10 张', () => {
    expect(validateClaimInput({ trackingNo: '', imageCount: 0 })).toContain('跟踪号必填')
    expect(validateClaimInput({ trackingNo: 'X', imageCount: 11 })).toContain('图片最多 10 张')
    expect(validateClaimInput({ trackingNo: 'X', imageCount: 10 })).toEqual([])
  })
})

describe('转运关单闸（批次 D 缺陷修正）', () => {
  it('转运关单闸（批次 D 缺陷修正 / WP-04 后端口径）：多箱少收不得关单；收齐后放行', () => {
    expect(transshipmentCloseBlock(MOCK_TRANSSHIPMENTS[0])).toContain('未收齐不得关单')
    expect(transshipmentCloseBlock(MOCK_TRANSSHIPMENTS[1])).toBeNull()
  })
})

describe('客户产品库存与选择器口径', () => {
  it('库存口径：总库存 = 可用+锁定（不含在途），在途单列', () => {
    const rows = customerStockRows('5PAE001')
    const sku01 = rows.find((r) => r.sku === 'MUSETESTSKU01')!
    expect(sku01.totalQty).toBe(7)
    // SKU01 在途：IB-002 10 + IB-003 7 + IB-005 0 = 17
    expect(sku01.inTransitQty).toBe(17)
  })

  it('#23 选择器口径：只列可用库存 > 0（0 可用产品不入选）', () => {
    const skus = omsSelectableStockProducts('5PAE001').map((r) => r.sku)
    expect(skus).toEqual(expect.arrayContaining(['MUSETESTSKU01', 'MUSETESTSKU02-BIG']))
    expect(skus).not.toContain('MUSETESTSKU04-HEAVY')
  })

  it('TC-WP02-004：OMS 入库单只可引用已审核产品（待审核产品不入选）', () => {
    expect(omsInboundSelectableProducts('5PAE003')).toEqual([])
    expect(omsInboundSelectableProducts('5PAE001').map((p) => p.sku)).toContain('MUSETESTSKU01')
  })
})

describe('销毁：二次确认 + 审批留痕（§10.2 #10）', () => {
  it('★ TC-WP04-011：缺二次确认 → DESTRUCTION_APPROVAL_REQUIRED', () => {
    expect(destroySubmitGate({ secondConfirmed: false })).toContain('DESTRUCTION_APPROVAL_REQUIRED')
    expect(destroySubmitGate({ secondConfirmed: true })).toBeNull()
  })

  it('审批通过 → 已执行且留痕完整（审批人/时间）；驳回 → 已驳回；非待审批不变更', () => {
    const pending = MOCK_DESTROY_REQUESTS[0]
    const executed = destroyDecide(pending, 'approve', '仓库主管B', '2026-12-06T05:00:00Z')
    expect(executed.status).toBe('executed')
    expect(executed.approver).toBe('仓库主管B')
    expect(executed.decidedAtIso).toBe('2026-12-06T05:00:00Z')
    expect(executed.locationCode).toBe('MUSEKW02')
    const rejected = destroyDecide(pending, 'reject', '仓库主管B', '2026-12-06T05:00:00Z')
    expect(rejected.status).toBe('rejected')
    const done = MOCK_DESTROY_REQUESTS[1]
    expect(destroyDecide(done, 'reject', 'X', '2026-12-06T05:00:00Z')).toBe(done)
  })
})
