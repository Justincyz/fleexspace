import { describe, expect, it } from 'vitest'

/**
 * 深挖三十六轮·OMP 审计钉（§127 接续 + backend §156）：全局订单工单
 * 页签 real 接线销空态 + OMP 工单监管/代建/分派/回复/状态面。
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

describe('deep-sweep36 OMP', () => {
  it('全局订单工单页签 real 接线：TICKET 类别走统一监管面，空态注退役', () => {
    const s = pick('GlobalOrdersView.vue')
    expect(s).toContain("workorders: 'TICKET'")
    expect(s).not.toContain('工单暂无实体面')
    expect(s).toContain('omp-global-orders-workorders-note')
    expect(s).toContain('omp-global-orders-tickets-manage')
  })

  it('OMP 工单监管面：筛选/代建/分派/回复/状态走端点，错误落区', () => {
    const s = pick('TicketsView.vue')
    for (const fn of [
      'listOmpTickets',
      'createOmpTicket',
      'getOmpTicket',
      'assignOmpTicket',
      'replyOmpTicket',
      'transitionOmpTicket',
    ])
      expect(s).toContain(fn)
    for (const tid of [
      'omp-tickets-error',
      'omp-tickets-table',
      'omp-tickets-create',
      'omp-tickets-detail-dialog',
      'omp-tickets-reply-input',
      'omp-tickets-assign-input',
      'omp-tickets-status-select',
    ])
      expect(s).toContain(tid)
  })
})
