import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { resetSharedLocalAnnouncementStore } from '@fleex/shared'
import AnnouncementsView from '../views/AnnouncementsView.vue'
import { mountPage } from './helpers'

// 公告仓单例（深挖三十轮）跨用例隔离：每例回种子态
beforeEach(() => resetSharedLocalAnnouncementStore())

afterEach(() => {
  document.body.innerHTML = ''
  vi.restoreAllMocks()
})

/**
 * OMP 公告设置页 · 附件容量水位（backend §114，契约 OMP v1.0.47）：
 * mock 水位呈现（等级/已用/阈值/占比）+ 手动巡检入口出结果摘要。
 */

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

function byTestId(id: string): HTMLElement {
  const el = document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
  if (!el) throw new Error(`未找到元素：${id}`)
  return el
}

describe('OMP 公告附件容量水位（mock）', () => {
  it('水位呈现等级/已用/阈值，手动巡检出摘要', async () => {
    mountPage(AnnouncementsView)
    await settle()
    const panel = byTestId('omp-announcements-capacity')
    expect(panel.textContent).toContain('附件卷容量（公告附件 + 充值凭证 + 工单附件共池）')
    expect(byTestId('omp-announcements-capacity-breakdown').textContent).toContain('充值凭证')
    expect(byTestId('omp-announcements-capacity-level').textContent).toContain('正常')
    expect(byTestId('omp-announcements-capacity-usage').textContent).toContain('2.0 GB')
    byTestId('omp-announcements-capacity-patrol').click()
    await settle()
    expect(byTestId('omp-announcements-capacity-patrol-result').textContent).toContain('巡检完成')
  })
})
