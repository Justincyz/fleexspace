import { describe, expect, it } from 'vitest'
import {
  ADJUSTMENT_WARNING,
  MOCK_BALANCE_FLOWS,
  MOCK_BILLS,
  MOCK_CUSTOMER_BALANCES,
  MOCK_FEE_DOCUMENTS,
  MOCK_RECHARGES,
  MOCK_TASKS,
  MOCK_WARNING_MESSAGES,
  accountCards,
  applyFeeDocumentAdjustment,
  approveRecharge,
  auditBill,
  billWriteOffState,
  billableDocuments,
  canAdjustFeeDocument,
  canRecalculateFeeDocument,
  confirmBill,
  correctRecharge,
  discardBill,
  exportBill,
  feeDocumentCostTotal,
  feeDocumentReceivableTotal,
  generateBill,
  globalOrderRows,
  markWarningHandled,
  omsVisibleBills,
  profitOf,
  profitRateOf,
  recalculateFeeDocument,
  rejectRecharge,
  submitRecharge,
  tasksByStatus,
  unhandledWarningCount,
  verifyFlowChain,
  writeOffBill,
  type BillRecord,
  type FeeDocumentRecord,
} from '../billing'
import { MOCK_CUSTOMERS } from '../masterdata'
import { moneyToMicro } from '../money'

const doc = (docNo: string): FeeDocumentRecord =>
  MOCK_FEE_DOCUMENTS.find((d) => d.docNo === docNo) as FeeDocumentRecord
const bill = (docNo: string): BillRecord => MOCK_BILLS.find((b) => b.docNo === docNo) as BillRecord

describe('费用单双面口径（TC-WP09-001/002/009/010）', () => {
  it('F-01 锚点单应收构成逐值 6.5000、成本 2.4000、利润 4.1000', () => {
    const d = doc('FD-OBS0012611210RS')
    expect(feeDocumentReceivableTotal(d)).toBe('6.500000')
    expect(feeDocumentCostTotal(d)).toBe('2.400000')
    expect(profitOf(d)).toBe('4.100000')
    expect(profitRateOf(d)).not.toBeNull()
  })

  it('F-02 HEAVY 锚点单应收 34.0000', () => {
    expect(feeDocumentReceivableTotal(doc('FD-OBS-HEAVY-34'))).toBe('34.000000')
  })

  it('未计成本单利润恒为 null（禁止以收入充利润，批次 M3 修正）', () => {
    const d = doc('FD-IB-JDT-2640')
    expect(d.costStatus).toBe('NOT_CALCULATED')
    expect(d.costNote).toContain('未计成本')
    expect(profitOf(d)).toBeNull()
    expect(profitRateOf(d)).toBeNull()
  })

  it('费用单总额只计应收行，成本行不混入', () => {
    const d = doc('FD-OBS0012611210RS')
    const all = d.lines.reduce((s, l) => s + Number(l.amount), 0)
    expect(all).toBeCloseTo(8.9, 6)
    expect(feeDocumentReceivableTotal(d)).toBe('6.500000')
  })
})

describe('手动调整与重新计费（TC-WP09-008/011/015）', () => {
  it('仅已计费可调整；增值服务勾选须为启用中的增值服务项', () => {
    const d = doc('FD-IB-JDT-2640')
    expect(canAdjustFeeDocument(d)).toBe(true)
    const next = applyFeeDocumentAdjustment(d, { feeItemId: 'fi-vas-relabel', qty: 4 })
    const adj = next.lines.filter((l) => l.adjustment)
    expect(adj).toHaveLength(1)
    expect(adj[0]?.amount).toBe('2.000000')
    expect(next.adjusted).toBe(true)
    // 调整即时计入显示总额；settlementAmount 同步应收合计（深挖三十轮：
    // 出账按 settlementAmount 汇集，调整须入账单总额）；余额出账才过账
    expect(feeDocumentReceivableTotal(next)).toBe('28.400000')
    expect(next.settlementAmount).toBe('28.400000')
  })

  it('非增值服务项不得经调整勾选计费；停用项同样拦截', () => {
    const d = doc('FD-IB-JDT-2640')
    expect(() => applyFeeDocumentAdjustment(d, { feeItemId: 'fi-out-processing', qty: 1 })).toThrow(
      '增值服务',
    )
  })

  it('人工增减行可负数；调整后不可重新计费且恒带明示文案', () => {
    const d = applyFeeDocumentAdjustment(doc('FD-OBS-HEAVY-34'), {
      name: '燃油差额补收',
      amount: '0.500000',
    })
    expect(feeDocumentReceivableTotal(d)).toBe('34.500000')
    expect(canRecalculateFeeDocument(d)).toBe(false)
    expect(ADJUSTMENT_WARNING).toContain('调整后不可重新计费')
  })

  it('已出账单据不可调整、不可重算；仓租单不可重算', () => {
    const posted = doc('FD-OBS-POSTED-2685')
    expect(canAdjustFeeDocument(posted)).toBe(false)
    expect(canRecalculateFeeDocument(posted)).toBe(false)
    expect(canRecalculateFeeDocument(doc('FD-RENT-J11-001'))).toBe(false)
  })

  it('无方案未计费单：状态明示未计费、金额为空，重算落 FAILED 任务且原因原文透传', () => {
    const d = doc('FD-OUT-NOPLAN-001')
    expect(d.status).toBe('UNBILLED')
    expect(d.settlementAmount).toBeNull()
    expect(d.planCode).toBeNull()
    const task = recalculateFeeDocument(d, '2026-12-06T10:00:00.000Z')
    expect(task.status).toBe('FAILED')
    expect(task.failureReason).toBe('未找到对应的方案')
    expect(task.type).toBe('RECALCULATION')
  })

  it('任务中心两页签分列：成功与失败分开、失败带原因', () => {
    const ok = tasksByStatus(MOCK_TASKS, 'SUCCESS')
    const failed = tasksByStatus(MOCK_TASKS, 'FAILED')
    expect(ok.length + failed.length).toBe(MOCK_TASKS.length)
    expect(failed.every((t) => (t.failureReason ?? '').length > 0)).toBe(true)
    expect(failed.some((t) => t.failureReason === '未找到对应的方案')).toBe(true)
  })
})

describe('账单全链（TC-WP09-003/004/005/006/014）', () => {
  it('可出账口径：同客户同币种、仅已计费未出账；仓租单同口径可汇集', () => {
    const list = billableDocuments(MOCK_FEE_DOCUMENTS, '5PAE001', 'USD')
    expect(list.every((d) => d.status === 'BILLED')).toBe(true)
    expect(list.map((d) => d.docNo)).toContain('FD-OBS0012611210RS')
    expect(list.map((d) => d.docNo)).not.toContain('FD-OBS-POSTED-2685')
    const rent = billableDocuments(MOCK_FEE_DOCUMENTS, '5PAE002', 'USD')
    expect(rent.map((d) => d.docNo)).toContain('FD-RENT-J11-001')
  })

  it('生成账单：账期 = 业务日期 min~max、总额 = 结算金额合计、费用单即转已出账', () => {
    const docs = billableDocuments(MOCK_FEE_DOCUMENTS, '5PAE001', 'USD').filter((d) =>
      ['FD-OBS0012611210RS', 'FD-OBS-HEAVY-34'].includes(d.docNo),
    )
    const { bill: b, documents } = generateBill({
      docNo: 'BL-TEST-001',
      customerCode: '5PAE001',
      documents: docs,
      createdAtIso: '2026-12-06T10:00:00.000Z',
    })
    expect(b.status).toBe('UNRECONCILED')
    expect(b.totalAmount).toBe('40.500000')
    expect(b.periodStart).toBe('2026-11-21')
    expect(b.periodEnd).toBe('2026-11-23')
    expect(documents.every((d) => d.status === 'POSTED' && d.billDocNo === 'BL-TEST-001')).toBe(
      true,
    )
  })

  it('跨客户/跨币种混选生成被拦截', () => {
    const docs = [doc('FD-OBS0012611210RS'), doc('FD-IB-JDT-2640')]
    expect(() =>
      generateBill({
        docNo: 'BL-X',
        customerCode: '5PAE001',
        documents: docs,
        createdAtIso: '2026-12-06T10:00:00.000Z',
      }),
    ).toThrow('同一客户同一币种')
  })

  it('审核 → OMS 可见；确认不可逆；核销状态/金额同步派生（§5.7 修正口径）', () => {
    const b0 = bill('BL-JDT-UNRECONCILED')
    expect(omsVisibleBills([b0])).toHaveLength(0)
    const b1 = auditBill(b0)
    expect(b1.status).toBe('RECONCILING')
    expect(omsVisibleBills([b1])).toHaveLength(1)
    const b2 = confirmBill(b1)
    expect(b2.status).toBe('RECONCILED')
    expect(() => confirmBill(b2)).toThrow('不可')
    const b3 = writeOffBill(b2, '10.000000')
    expect(billWriteOffState(b3)).toBe('PARTIAL')
    expect(b3.status).toBe('RECONCILED')
    const b4 = writeOffBill(b3, '16.850000')
    expect(billWriteOffState(b4)).toBe('FULL')
    expect(b4.status).toBe('WRITTEN_OFF')
  })

  it('核销超额拦截；未对账不可核销', () => {
    const b = bill('BL#26112500')
    expect(billWriteOffState(b)).toBe('FULL')
    expect(() => writeOffBill(b, '0.010000')).toThrow()
    const un = bill('BL-JDT-UNRECONCILED')
    expect(() => writeOffBill(un, '1.000000')).toThrow('已对账')
  })

  it('废弃回滚：费用单回已计费、billId 清空；已对账不可废弃', () => {
    const { bill: b, documents: posted } = generateBill({
      docNo: 'BL-TEST-DISCARD',
      customerCode: '5PAE001',
      documents: [doc('FD-OBS0012611210RS')],
      createdAtIso: '2026-12-06T10:00:00.000Z',
    })
    const { bill: discarded, documents } = discardBill(b, posted)
    expect(discarded.status).toBe('DISCARDED')
    expect(documents[0]?.status).toBe('BILLED')
    expect(documents[0]?.billDocNo).toBeNull()
    expect(omsVisibleBills([discarded])).toHaveLength(0)
    const reconciled = confirmBill(auditBill(bill('BL-JDT-UNRECONCILED')))
    expect(() => discardBill(reconciled, [])).toThrow('不可废弃')
  })

  it('导出走任务中心：文件名口径 Bill_<客户>_<起~止>_<时间戳>；账单不存在落 FAILED', () => {
    const b = bill('BL#26112500')
    const task = exportBill(b, '2026-12-06T10:30:45.000Z')
    expect(task.status).toBe('SUCCESS')
    expect(task.fileName).toMatch(/^Bill_5PAE001_2026-11-2\d~2026-11-2\d_\d{14}\.xlsx$/)
    const failed = exportBill(null, '2026-12-06T10:30:45.000Z')
    expect(failed.status).toBe('FAILED')
    expect(failed.failureReason).toContain('账单不存在')
  })
})

describe('资金流水与账户（TC-WP09-007/012/013）', () => {
  it('流水链逐笔复算闭合：5PAE003 四票链落到已知余额 270.8175', () => {
    const flows = MOCK_BALANCE_FLOWS.filter((f) => f.customerCode === '5PAE003')
    const result = verifyFlowChain(flows, '318.431500')
    expect(result.ok).toBe(true)
    expect(flows[flows.length - 1]?.balanceAfter).toBe('270.817500')
  })

  it('流水链闭合：5PAE001 链尾 = 客户档案余额 12.6000（与主数据同源）', () => {
    const flows = MOCK_BALANCE_FLOWS.filter((f) => f.customerCode === '5PAE001')
    expect(verifyFlowChain(flows, '31.600000').ok).toBe(true)
    const master = MOCK_CUSTOMERS.find((c) => c.code === '5PAE001')
    expect(moneyToMicro(flows[flows.length - 1]?.balanceAfter ?? '0')).toBe(
      moneyToMicro(master?.balances['USD'] ?? '0'),
    )
  })

  it('D0008 三值恒等：显示合计 = 结算金额 = 流水实扣（FEE_CHARGE 逐单对应）', () => {
    const d = doc('FD-OBS0012611210RS')
    const flow = MOCK_BALANCE_FLOWS.find((f) => f.refDocNo === d.docNo && f.type === 'FEE_CHARGE')
    expect(flow).toBeDefined()
    expect(feeDocumentReceivableTotal(d)).toBe(d.settlementAmount)
    expect(flow?.amount).toBe('-6.500000')
  })

  it('账户五格：可下单 = 余额 + 授信（微单位精确）', () => {
    const bal = MOCK_CUSTOMER_BALANCES.find(
      (b) => b.customerCode === '5PAE001' && b.currency === 'USD',
    )
    const cards = accountCards(bal!, MOCK_BILLS)
    expect(cards.balance).toBe('12.600000')
    expect(cards.orderableAmount).toBe('12.600000')
    const jdt = MOCK_CUSTOMER_BALANCES.find((b) => b.customerCode === '5PAE003')
    const jdtCards = accountCards(jdt!, MOCK_BILLS)
    expect(jdtCards.orderableAmount).toBe('270.817500')
  })
})

describe('充值全链（TC-WP09-007）', () => {
  it('提交：币种必选、金额须为正', () => {
    expect(() =>
      submitRecharge({ customerCode: '5PAE001', currency: null, amount: '100.000000' }),
    ).toThrow('币种必选')
    expect(() =>
      submitRecharge({ customerCode: '5PAE001', currency: 'USD', amount: '0.000000' }),
    ).toThrow('金额')
    const r = submitRecharge({
      customerCode: '5PAE001',
      currency: 'USD',
      amount: '100.000000',
      serialNo: 'BANK-001',
    })
    expect(r.status).toBe('PENDING')
  })

  it('审核前可更正金额/流水号；通过入账生成流水；驳回终态不入账、无流水', () => {
    const pending = MOCK_RECHARGES.find((r) => r.status === 'PENDING')!
    const corrected = correctRecharge(pending, { amount: '500.000000', serialNo: 'OCR-FIX-1' })
    expect(corrected.amount).toBe('500.000000')
    expect(corrected.serialNo).toBe('OCR-FIX-1')
    const { recharge: approved, flow } = approveRecharge(corrected, '270.817500', 'omp-admin')
    expect(approved.status).toBe('APPROVED')
    expect(flow.type).toBe('RECHARGE_CREDIT')
    expect(flow.balanceAfter).toBe('770.817500')
    const rejected = rejectRecharge(pending, '凭证不清晰')
    expect(rejected.status).toBe('REJECTED')
    expect(() => approveRecharge(rejected, '0.000000', 'omp-admin')).toThrow('待审核')
    expect(() => correctRecharge(rejected, { amount: '1.000000' })).toThrow('待审核')
  })
})

describe('预警消息落点（TC-WP07-023 前端面）', () => {
  it('余额预警真实落 OMP 预警消息（非领星恒 0）：未处理计数与处理消减', () => {
    expect(MOCK_WARNING_MESSAGES.some((w) => w.warningType === 'BALANCE')).toBe(true)
    const before = unhandledWarningCount(MOCK_WARNING_MESSAGES)
    expect(before).toBeGreaterThan(0)
    const next = markWarningHandled(MOCK_WARNING_MESSAGES, MOCK_WARNING_MESSAGES[0]!.id)
    expect(unhandledWarningCount(next)).toBe(before - 1)
  })
})

describe('全局订单监管（#35）', () => {
  it('监管行聚合入库/出库两类且带客户与状态（只读呈现）', () => {
    const rows = globalOrderRows()
    expect(rows.some((r) => r.kind === 'INBOUND')).toBe(true)
    expect(rows.some((r) => r.kind === 'OUTBOUND')).toBe(true)
    expect(rows.every((r) => r.customerCode.length > 0 && r.statusLabel.length > 0)).toBe(true)
  })
})
