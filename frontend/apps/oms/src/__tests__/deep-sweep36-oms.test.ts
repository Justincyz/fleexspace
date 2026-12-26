import { describe, expect, it } from 'vitest'

/**
 * 深挖三十六轮·OMS 审计钉（backend §156）：OMS 工单建单/列表/详情
 * 回复线程/回复/确认关闭面（account 定归属，不自报 customerId）。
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

describe('deep-sweep36 OMS', () => {
  it('OMS 工单面：建单/列表/详情/回复/关闭走端点，错误落区', () => {
    const s = pick('TicketsView.vue')
    for (const fn of [
      'createOmsTicket',
      'listOmsTickets',
      'getOmsTicket',
      'replyOmsTicket',
      'closeOmsTicket',
    ])
      expect(s).toContain(fn)
    for (const tid of [
      'oms-tickets-error',
      'oms-tickets-table',
      'oms-tickets-create',
      'oms-tickets-create-title',
      'oms-tickets-detail-dialog',
      'oms-tickets-reply-input',
      'oms-tickets-close',
    ])
      expect(s).toContain(tid)
  })
})
