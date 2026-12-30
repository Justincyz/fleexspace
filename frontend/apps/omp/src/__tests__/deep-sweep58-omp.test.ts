import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import WarningQueueView from '../views/WarningQueueView.vue'
import { mountPage } from './helpers'

/**
 * 深挖五十八轮前端：预警 pushStatus SENDING 呈现（backend §178）——
 * 列表发送中标签明示、推送状态筛选收窄、详情发送中注记。
 */
afterEach(() => {
  document.body.innerHTML = ''
})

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

function tableRows(): HTMLElement[] {
  return [
    ...document.body.querySelectorAll<HTMLElement>(
      '[data-testid="omp-warning-queue-table"] tbody tr',
    ),
  ]
}

describe('深挖五十八轮 预警 SENDING 呈现', () => {
  it('列表发送中明示，推送状态筛选发送中仅剩 SENDING 行，重置恢复', async () => {
    const wrapper = await mountPage(WarningQueueView)
    expect(wrapper.text()).toContain('OUT20261208002')
    expect(wrapper.text()).toContain('发送中')
    byTestId('omp-warning-queue-push-status-select').click()
    await settle()
    const item = [...document.body.querySelectorAll<HTMLElement>('.el-select-dropdown__item')].find(
      (el) => el.textContent?.trim() === '发送中',
    )
    if (!item) throw new Error('未找到下拉选项：发送中')
    item.click()
    await settle()
    byTestId('omp-warning-queue-query').click()
    await settle()
    expect(tableRows().length).toBe(1)
    expect(wrapper.text()).toContain('OUT20261208002')
    expect(wrapper.text()).not.toContain('OUT20261208001')
    byTestId('omp-warning-queue-reset').click()
    await settle()
    expect(tableRows().length).toBe(5)
  })

  it('详情发送中标签与在途注记明示', async () => {
    await mountPage(WarningQueueView)
    byTestId('omp-warning-queue-row-detail-107').click()
    await settle()
    const detail = byTestId('omp-warning-queue-detail')
    expect(detail.textContent).toContain('发送中')
    expect(detail.textContent).toContain('已认领发送中')
  })
})
