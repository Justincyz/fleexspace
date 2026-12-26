import { describe, expect, it } from 'vitest'

/** 深挖三十四轮·WMS 审计钉：退件三页签读面+动作 real 接线（backend §154）。 */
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

describe('deep-sweep34 WMS', () => {
  it('退件三页签 real 接线：列表/详情/登记/清点/上架走端点，演示锁藏退役', () => {
    const s = pick('ReturnsView.vue')
    for (const fn of [
      'listWmsReturnOrders',
      'getWmsReturnOrder',
      'registerWmsReturnArrival',
      'countWmsReturn',
      'closeWmsReturnCounting',
      'processWmsReturnGoodLines',
    ])
      expect(s).toContain(fn)
    expect(s).not.toContain('尚未接通后端')
    expect(s).toContain('wms-returns-error')
  })
})
