import { describe, expect, it } from 'vitest'

/** 深挖三十二轮·WMS 审计钉：Shell 上下文统一刷新 key */
const views = import.meta.glob('../views/ShellView.vue', {
  query: '?raw',
  import: 'default',
  eager: true,
}) as Record<string, string>

describe('deep-sweep32 WMS', () => {
  it('Shell 以 contextVersion 为 router-view key', () => {
    const shell = Object.values(views)[0]
    expect(shell).toContain('contextVersion')
    expect(shell).toMatch(/<router-view[^>]*:key=/)
  })
})
