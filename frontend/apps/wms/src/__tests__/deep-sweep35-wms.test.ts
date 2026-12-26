import { describe, expect, it } from 'vitest'

/**
 * 深挖三十五轮·WMS 审计钉（§126 登记 + backend §155）：退件正品逐行
 * 选位（候选面 + 批量原子上架）接线，首个正品区库位回落退役。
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

describe('deep-sweep35 WMS', () => {
  it('退件逐行选位 real 接线：候选/批量上架走端点，不再取目录首个库位', () => {
    const s = pick('ReturnsView.vue')
    for (const fn of ['listWmsReturnLocationCandidates', 'processWmsReturnGoodLines'])
      expect(s).toContain(fn)
    expect(s).not.toContain('取库位目录首个启用正品区库位')
    expect(s).toContain('wms-returns-putaway-line-location-')
  })
})
