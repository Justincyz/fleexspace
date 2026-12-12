import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import TransferView from '../views/TransferView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * WMS 移库页 mock 模式（D-49-01 修复 2026-12-12，QA 第 49 轮 S2：
 * 菜单 wms.internal.transfer 在册而页面缺失）：目标库位选择器只列启用
 * 库位且排除系统虚拟位（TC-WP03-006 选择器腿）；执行走 shared 本地
 * 规则（跨质量区属性转换、源行扣减回读）。real 接线见
 * transfer-real-api.test.ts。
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

async function openSelectOptions(selectTestId: string): Promise<string[]> {
  const select = byTestId(selectTestId)
  select.click()
  await settle()
  const popperId = select.querySelector('input')?.getAttribute('aria-controls')
  const scope = (popperId && document.getElementById(popperId)) || document.body
  return Array.from(scope.querySelectorAll('.el-select-dropdown__item')).map(
    (o) => o.textContent ?? '',
  )
}

async function pickSelectOption(selectTestId: string, optionText: string) {
  const select = byTestId(selectTestId)
  select.click()
  await settle()
  const popperId = select.querySelector('input')?.getAttribute('aria-controls')
  const scope = (popperId && document.getElementById(popperId)) || document.body
  const item = Array.from(scope.querySelectorAll('.el-select-dropdown__item')).find((o) =>
    o.textContent?.includes(optionText),
  )
  if (!item) throw new Error(`未找到下拉选项：${optionText}`)
  ;(item as HTMLElement).click()
  await settle()
}

beforeEach(() => {
  seedSession()
})

afterEach(() => {
  document.body.innerHTML = ''
})

describe('WMS 移库 mock 模式', { timeout: 30000 }, () => {
  it('目标库位选择器只列启用库位、排除系统虚拟位', async () => {
    await mountPage(TransferView)
    await settle()
    const options = await openSelectOptions('wms-transfer-target-location-select')
    expect(options.some((t) => t.includes('MUSEKW01'))).toBe(true)
    expect(options.some((t) => t.includes('MUSEKW02'))).toBe(true)
    expect(options.some((t) => t.includes('Virtual_Location'))).toBe(false)
  })

  it('执行移库：正品行移入次品库位即属性转换，源行可用扣减回读', async () => {
    const wrapper = await mountPage(TransferView)
    await settle()
    await pickSelectOption('wms-transfer-source-select', 'MUSETESTSKU01 · MUSEKW01')
    await pickSelectOption('wms-transfer-target-location-select', 'MUSEKW02')
    byTestId('wms-transfer-submit').click()
    await settle()
    const result = byTestId('wms-transfer-result')
    expect(result.textContent).toContain('移库完成')
    expect(result.textContent).toContain('正品 → 次品')
    // 源行（MUSEKW01 正品）可用 7 → 6，目标次品行并入
    const rows = Array.from(byTestId('wms-transfer-stock-table').querySelectorAll('tbody tr')).map(
      (tr) => tr.textContent ?? '',
    )
    expect(rows.some((t) => t.includes('MUSEKW01') && t.includes('6'))).toBe(true)
    expect(wrapper.text()).not.toContain('Virtual_Location')
  })

  it('未选源行/目标库位拦截并明示，不静默执行', async () => {
    await mountPage(TransferView)
    await settle()
    byTestId('wms-transfer-submit').click()
    await settle()
    expect(byTestId('wms-transfer-error').textContent).toContain('请选择源库存行')
    await pickSelectOption('wms-transfer-source-select', 'MUSETESTSKU01 · MUSEKW01')
    byTestId('wms-transfer-submit').click()
    await settle()
    expect(byTestId('wms-transfer-error').textContent).toContain('请选择目标库位')
  })
})
