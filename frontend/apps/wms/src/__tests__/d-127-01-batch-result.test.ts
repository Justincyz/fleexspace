import { afterEach, describe, expect, it } from 'vitest'
import { flushPromises, type VueWrapper } from '@vue/test-utils'
import { nextTick } from 'vue'
import { resetApiConfig } from '@fleex/shared'
import ReturnsView from '../views/ReturnsView.vue'
import { mountPage } from './helpers'

/**
 * D-127-01（QA127）：次品批量处置提交成功后结果面板不可见——
 * 设 batchResult 后清 batchOrderCode，watch 把结果一并清掉。
 * 修复后：成功清选中，结果面板仍呈现；改选新单才清旧结果。
 */
let wrappers: VueWrapper[] = []
afterEach(() => {
  wrappers.forEach((w) => w.unmount())
  wrappers = []
  document.body.innerHTML = ''
  resetApiConfig()
})

async function settle(ms = 60) {
  await flushPromises()
  await nextTick()
  await new Promise((r) => setTimeout(r, ms))
  await flushPromises()
  await nextTick()
}
function byTestId(id: string): HTMLElement {
  const el = document.body.querySelector(`[data-testid="${id}"]`)
  if (!el) throw new Error(`未找到 testid=${id}`)
  return el as HTMLElement
}
async function pickFirstOption(selectTestId: string, contains?: string) {
  const select = byTestId(selectTestId)
  select.dispatchEvent(new MouseEvent('mousedown', { bubbles: true }))
  select.dispatchEvent(new MouseEvent('click', { bubbles: true }))
  await settle(120)
  const dropdownId =
    select.querySelector('input')?.getAttribute('aria-controls') ??
    select.getAttribute('aria-controls')
  const scope: ParentNode = dropdownId
    ? (document.getElementById(dropdownId) ?? document.body)
    : document.body
  const items = [...scope.querySelectorAll('.el-select-dropdown__item')]
  const item = contains ? items.find((el) => el.textContent?.includes(contains)) : items[0]
  if (!item)
    throw new Error(
      `下拉 ${selectTestId} 无选项，候选：${items.map((el) => el.textContent).join(' | ')}`,
    )
  ;(item as HTMLElement).dispatchEvent(new MouseEvent('click', { bubbles: true }))
  await settle()
}

describe('D-127-01 次品批量处置结果面板', () => {
  it('提交成功清选中后结果面板仍可见', async () => {
    const wrapper = await mountPage(ReturnsView as never, { tab: 'defective' })
    wrappers.push(wrapper)
    await settle()
    await pickFirstOption('wms-returns-defective-batch-order-select')
    // 逐行选处置状态（首个可用态）；出现库位/去向输入时一并填齐
    const stateSelects = [
      ...document.body.querySelectorAll('[data-testid^="wms-returns-defective-line-state-"]'),
    ] as HTMLElement[]
    expect(stateSelects.length).toBeGreaterThan(0)
    for (const sel of stateSelects) {
      await pickFirstOption(sel.getAttribute('data-testid') as string)
    }
    for (const sel of [
      ...document.body.querySelectorAll(
        '[data-testid^="wms-returns-defective-line-location-code-"]',
      ),
    ] as HTMLElement[]) {
      await pickFirstOption(sel.getAttribute('data-testid') as string)
    }
    for (const input of [
      ...document.body.querySelectorAll('[data-testid^="wms-returns-defective-line-destination-"]'),
    ] as HTMLElement[]) {
      const el = (input.matches('input') ? input : input.querySelector('input')) as HTMLInputElement
      el.value = '返修商家'
      el.dispatchEvent(new Event('input', { bubbles: true }))
      await settle()
    }
    byTestId('wms-returns-defective-batch-submit').click()
    await settle(150)
    const panel = byTestId('wms-returns-defective-batch-result')
    expect(panel.textContent).toContain('批量处置完成')
  })
})
