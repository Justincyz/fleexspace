import { describe, expect, it } from 'vitest'

/** 深挖三十四轮·OMS 审计钉：异常改渠道走真实渠道目录（backend §154）。 */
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

describe('deep-sweep34 OMS', () => {
  it('改渠道目录 real 接线：目录下发+改渠道端点，演示渠道锁藏退役', () => {
    const s = pick('OutboundExceptionsView.vue')
    expect(s).toContain('listOmsLogisticsChannels')
    expect(s).toContain('changeOmsOutboundChannel')
    expect(s).not.toContain('改渠道重提未接通真实渠道目录')
    expect(s).not.toContain('不下发演示渠道码')
  })
})
