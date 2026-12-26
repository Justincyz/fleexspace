import { describe, expect, it } from 'vitest'

/**
 * 深挖三十六轮·WMS 审计钉（§127 接续 + backend §156）：WMS 本仓
 * 工单面 + 次品逐行批量处置接线（候选 part=DEFECTIVE、整批原子）。
 */
const views = import.meta.glob('../views/*.vue', {
  query: '?raw',
  import: 'default',
  eager: true,
}) as Record<string, string>
const pick = (name: string) => {
  const hit = Object.entries(views).find(([p]) => p.endsWith(`/${name}`))
  if (!hit) throw new Error(`missing ${name}`)
  return hit[1]
}

describe('deep-sweep36 WMS', () => {
  it('WMS 本仓工单面：列表/详情/回复/状态走端点，错误落区', () => {
    const s = pick('TicketsView.vue')
    for (const fn of ['listWmsTickets', 'getWmsTicket', 'replyWmsTicket', 'transitionWmsTicket'])
      expect(s).toContain(fn)
    for (const tid of [
      'wms-tickets-error',
      'wms-tickets-table',
      'wms-tickets-detail-dialog',
      'wms-tickets-reply-input',
      'wms-tickets-status-select',
    ])
      expect(s).toContain(tid)
  })

  it('次品逐行批量处置：逐行状态/次品区候选/去向 + 整批提交端点', () => {
    const s = pick('ReturnsView.vue')
    expect(s).toContain('processWmsReturnDefectiveLines')
    expect(s).toContain("'DEFECTIVE'")
    for (const tid of [
      'wms-returns-defective-batch-order-select',
      'wms-returns-defective-batch-submit',
      'wms-returns-defective-batch-result',
    ])
      expect(s).toContain(tid)
    expect(s).toContain('wms-returns-defective-line-state-')
    expect(s).toContain('wms-returns-defective-line-location-')
  })
})
