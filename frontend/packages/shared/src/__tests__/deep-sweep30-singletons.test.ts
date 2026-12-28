import { afterEach, describe, expect, it } from 'vitest'
import {
  ackOmsAnnouncementLocal,
  announcementAckedIdsForAccount,
  applyFeeDocumentAdjustment,
  createLocalAnnouncementStore,
  feeDocumentReceivableTotal,
  generateBill,
  listOmsAnnouncementPopupPendingLocal,
  mockAnnouncementAttachmentBytes,
  MOCK_PDA_WAREHOUSES,
  peekMockBillDocNo,
  resetSharedLocalAnnouncementStore,
  resetSharedLocalPdaDeviceStore,
  resetSharedMockBillingState,
  sharedLocalAnnouncementStore,
  sharedLocalPdaDeviceStore,
  sharedMockBillingState,
  dashboardValuesLocal,
  ompHomeRangeLocal,
} from '../index'

/**
 * 深挖三十轮切片①：mock 单例化——公告仓 / PDA 仓 / 费用单账单同账
 * 仿 §119 充值凭证仓懒单例+reset 范式（同端跨页共享，三端独立 SPA
 * 跨端不可见为 mock 限制）。
 */

afterEach(() => {
  resetSharedLocalAnnouncementStore()
  resetSharedLocalPdaDeviceStore()
  resetSharedMockBillingState()
})

describe('深挖三十轮：公告仓单例', () => {
  it('单例跨页同源：两处取仓同一对象，写回行/附件/nextId/巡检时刻互见', () => {
    const ompSide = sharedLocalAnnouncementStore()
    const omsSide = sharedLocalAnnouncementStore()
    expect(omsSide).toBe(ompSide)
    expect(ompSide.nextId).toBe(Math.max(...ompSide.rows.map((r) => r.id)) + 1)
    // OMP 页新建回写后 OMS 页同仓可见
    ompSide.rows = [
      ...ompSide.rows,
      { ...ompSide.rows[0]!, id: ompSide.nextId, title: '跨页新公告' },
    ]
    ompSide.nextId += 1
    ompSide.capacityLastAlertAtIso = '2026-12-25T00:00:00.000Z'
    expect(omsSide.rows.some((r) => r.title === '跨页新公告')).toBe(true)
    expect(omsSide.capacityLastAlertAtIso).toBe('2026-12-25T00:00:00.000Z')
    expect(omsSide.attachments).toBe(ompSide.attachments)
    // reset 回种子态
    resetSharedLocalAnnouncementStore()
    const fresh = sharedLocalAnnouncementStore()
    expect(fresh).not.toBe(ompSide)
    expect(fresh.rows.some((r) => r.title === '跨页新公告')).toBe(false)
    expect(fresh.capacityLastAlertAtIso).toBeNull()
  })

  it('create 独立仓不污染单例与种子', () => {
    const local = createLocalAnnouncementStore()
    local.rows[0]!.title = '改掉'
    expect(sharedLocalAnnouncementStore().rows[0]!.title).not.toBe('改掉')
  })

  it('ack 按账号存：主账号确认不代偿子账号', () => {
    const store = sharedLocalAnnouncementStore()
    const customerId = 1
    const pendingMain = listOmsAnnouncementPopupPendingLocal(
      store.rows,
      customerId,
      announcementAckedIdsForAccount(store, 'main-acct'),
    )
    expect(pendingMain.length).toBeGreaterThan(0)
    const target = pendingMain[0]!
    const result = ackOmsAnnouncementLocal(
      store.rows,
      customerId,
      announcementAckedIdsForAccount(store, 'main-acct'),
      target.id,
    )
    expect(result.ok).toBe(true)
    store.ackedByAccount.set('main-acct', result.value!.ackedIds)
    // 主账号不再弹窗，子账号仍待确认（不互相代偿）
    expect(
      listOmsAnnouncementPopupPendingLocal(
        store.rows,
        customerId,
        announcementAckedIdsForAccount(store, 'main-acct'),
      ).some((r) => r.id === target.id),
    ).toBe(false)
    expect(
      listOmsAnnouncementPopupPendingLocal(
        store.rows,
        customerId,
        announcementAckedIdsForAccount(store, 'sub-acct'),
      ).some((r) => r.id === target.id),
    ).toBe(true)
  })

  it('mockAnnouncementAttachmentBytes 读单例行现算：增删附件即时反映', () => {
    const store = sharedLocalAnnouncementStore()
    const before = mockAnnouncementAttachmentBytes()
    expect(before).toBeGreaterThan(0)
    store.rows = store.rows.map((row) =>
      row.id === 1
        ? {
            ...row,
            attachments: [
              ...row.attachments,
              {
                id: 999,
                fileName: 'extra.pdf',
                extension: 'pdf',
                contentType: 'application/pdf',
                sizeBytes: 12345,
                status: 'READY' as const,
                scanStatus: 'NOT_SCANNED' as const,
                downloadable: true,
              },
            ],
          }
        : row,
    )
    expect(mockAnnouncementAttachmentBytes()).toBe(before + 12345)
  })
})

describe('深挖三十轮：PDA 仓单例', () => {
  it('停用离页再进不回种子：单例同仓、reset 回种子', () => {
    const first = sharedLocalPdaDeviceStore()
    first.setEnabled(7001, false)
    const reentered = sharedLocalPdaDeviceStore()
    expect(reentered).toBe(first)
    expect(reentered.devices.find((d) => d.id === 7001)?.enabled).toBe(false)
    resetSharedLocalPdaDeviceStore()
    expect(sharedLocalPdaDeviceStore().devices.find((d) => d.id === 7001)?.enabled).toBe(true)
  })

  it('仓库 id 显式带在种子仓记录上，不靠顺序硬编码', () => {
    expect(MOCK_PDA_WAREHOUSES.map((w) => w.id)).toEqual([1, 2, 3])
    expect(MOCK_PDA_WAREHOUSES.map((w) => w.code)).toEqual(['MUSEZIYING', 'MUSEDAILI', 'MUSEEU01'])
    // 设备 warehouseId 均能在目录里找到
    for (const d of sharedLocalPdaDeviceStore().devices) {
      expect(MOCK_PDA_WAREHOUSES.some((w) => w.id === d.warehouseId)).toBe(true)
    }
  })

  it('签发令牌登记表：只存哈希+仓库+过期+已用，一次性消费', () => {
    const store = sharedLocalPdaDeviceStore()
    const issued = store.issueBindToken(1)
    // 深挖三十八轮：种子令牌 2 条（一有效一已撤销）+ 本次签发 1 条
    expect(store.bindTokens).toHaveLength(3)
    const record = store.bindTokens[store.bindTokens.length - 1]!
    expect(record.warehouseId).toBe(1)
    expect(record.expiresAt).toBe(issued.expiresAt)
    expect(record.usedAt).toBeNull()
    expect(record.tokenHash).not.toContain(issued.bindToken)
    expect(JSON.stringify(store.bindTokens)).not.toContain(issued.bindToken)
    // 消费一次成功并落已用时刻，二次消费拦截
    expect(store.consumeBindToken(issued.bindToken).warehouseId).toBe(1)
    expect(record.usedAt).not.toBeNull()
    expect(() => store.consumeBindToken(issued.bindToken)).toThrow('已使用')
    expect(() => store.consumeBindToken('no-such-token')).toThrow('不存在')
  })
})

describe('深挖三十轮：费用单/账单同账单例', () => {
  it('单例跨页同源：费用页调整回写后账单页同仓可见，reset 回种子', () => {
    const feeSide = sharedMockBillingState()
    const billSide = sharedMockBillingState()
    expect(billSide).toBe(feeSide)
    const doc = feeSide.feeDocuments.find((d) => d.status === 'BILLED')!
    const adjusted = applyFeeDocumentAdjustment(doc, { name: '补收', amount: '1.500000' })
    feeSide.feeDocuments = feeSide.feeDocuments.map((d) =>
      d.docNo === adjusted.docNo ? adjusted : d,
    )
    expect(billSide.feeDocuments.find((d) => d.docNo === doc.docNo)?.settlementAmount).toBe(
      adjusted.settlementAmount,
    )
    resetSharedMockBillingState()
    expect(
      sharedMockBillingState().feeDocuments.find((d) => d.docNo === doc.docNo)?.settlementAmount,
    ).toBe(doc.settlementAmount)
  })

  it('调整同步 settlementAmount=应收行合计，出账总额含调整', () => {
    const state = sharedMockBillingState()
    const doc = state.feeDocuments.find((d) => d.docNo === 'FD-OBS0012611210RS')!
    const adjusted = applyFeeDocumentAdjustment(doc, { name: '燃油补收', amount: '2.000000' })
    expect(adjusted.settlementAmount).toBe(feeDocumentReceivableTotal(adjusted))
    expect(adjusted.settlementAmount).toBe('8.500000')
    const { bill } = generateBill({
      state,
      customerCode: doc.customerCode,
      documents: [adjusted],
      createdAtIso: '2026-12-25T00:00:00.000Z',
    })
    expect(bill.totalAmount).toBe('8.500000')
  })

  it('新账单 id/单号由单例递增，第二张不重号；手工重号拦截', () => {
    const state = sharedMockBillingState()
    const docs = state.feeDocuments.filter(
      (d) => d.customerCode === '5PAE001' && d.status === 'BILLED',
    )
    expect(docs.length).toBeGreaterThanOrEqual(2)
    const first = generateBill({
      state,
      customerCode: '5PAE001',
      documents: [docs[0]!],
      createdAtIso: '2026-12-25T00:00:00.000Z',
    })
    state.bills = [first.bill, ...state.bills]
    const second = generateBill({
      state,
      customerCode: '5PAE001',
      documents: [docs[1]!],
      createdAtIso: '2026-12-25T00:00:00.000Z',
    })
    expect(second.bill.id).toBe(first.bill.id + 1)
    expect(second.bill.docNo).not.toBe(first.bill.docNo)
    expect(peekMockBillDocNo(state)).not.toBe(second.bill.docNo)
    // 手工指定已存在单号拦截
    state.bills = [second.bill, ...state.bills]
    const thirdDoc = { ...docs[0]!, status: 'BILLED' as const }
    expect(() =>
      generateBill({
        state,
        docNo: first.bill.docNo,
        customerCode: '5PAE001',
        documents: [thirdDoc],
        createdAtIso: '2026-12-25T00:00:00.000Z',
      }),
    ).toThrow('账单号已存在')
  })
})

describe('深挖三十轮：首页/看板账目同账', () => {
  it('费用页调整写回单例后，首页区间费用与看板已产生费用同账', () => {
    const range = { from: '2026-11-21', to: '2026-11-25', serverTimezone: 'Asia/Shanghai' }
    const before = ompHomeRangeLocal(range).feesByCurrency
    expect(before).toEqual([{ currency: 'USD', amount: '93.760000', documentCount: 5 }])
    const state = sharedMockBillingState()
    const doc = state.feeDocuments.find(
      (d) => d.businessDate >= range.from && d.businessDate <= range.to && d.status === 'BILLED',
    )!
    const adjusted = applyFeeDocumentAdjustment(doc, { name: '同账补收', amount: '10.000000' })
    state.feeDocuments = state.feeDocuments.map((d) => (d.docNo === adjusted.docNo ? adjusted : d))
    expect(ompHomeRangeLocal(range).feesByCurrency).toEqual([
      { currency: 'USD', amount: '103.760000', documentCount: 5 },
    ])
    const fee = dashboardValuesLocal('OMP', 'TENANT', {
      keys: ['fee_incurred_by_currency'],
      from: range.from,
      to: range.to,
    })
    const usd = fee.values[0].valuesByCurrency?.find((r) => r.currency === 'USD')
    expect(usd?.amount).toBe('103.760000')
  })
})
