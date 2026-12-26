import { describe, expect, it } from 'vitest'

/**
 * 深挖三十五轮·OMP 审计钉（§126 接续 + backend §155）：全局订单四页签
 * （到货/一件代发/备货中转/退件）real 接线销锁藏，工单当时维持如实空态（三十六轮已接通）。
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

describe('deep-sweep35 OMP', () => {
  it('全局订单四页签 real 接线：列表/详情/筛选分页走端点，演示锁藏退役', () => {
    const s = pick('GlobalOrdersView.vue')
    for (const fn of ['listOmpGlobalOrders', 'getOmpGlobalOrder', 'globalOrderRowFromDto'])
      expect(s).toContain(fn)
    expect(s).not.toContain('本页签未接通服务端')
    expect(s).toContain('omp-global-orders-error')
    expect(s).toContain('omp-global-orders-pagination')
    expect(s).toContain('omp-global-orders-filter-status')
    // 工单页签在（三十六轮接 TICKET 真实行，见 deep-sweep36-omp）
    expect(s).toContain('工单')
  })
})
