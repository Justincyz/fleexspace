import { describe, expect, it } from 'vitest'

/** 深挖三十二轮·OMS 审计钉：凭证 REMOVED 明示、币种全量选项、Shell 统一刷新 key */
const views = import.meta.glob('../views/*.vue', {
  query: '?raw',
  import: 'default',
  eager: true,
}) as Record<string, string>

function pick(name: string): string {
  const hit = Object.entries(views).find(([path]) => path.endsWith(`/${name}`))
  if (!hit) throw new Error(`missing ${name}`)
  return hit[1]
}

describe('deep-sweep32 OMS', () => {
  it('凭证 REMOVED 明示且币种下拉走 shared 全量选项', () => {
    expect(pick('OmsRechargeView.vue')).toContain('已清理')
    expect(pick('OmsRechargeView.vue')).toContain('CURRENCY_OPTIONS')
    expect(pick('AccountAssetsView.vue')).toContain('CURRENCY_OPTIONS')
  })

  it('Shell 以 contextVersion 为 router-view key', () => {
    const shell = pick('ShellView.vue')
    expect(shell).toContain('contextVersion')
    expect(shell).toMatch(/<router-view[^>]*:key=/)
  })
})
