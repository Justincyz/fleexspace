import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import InboundView from '../views/InboundView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * OMS 入库列表筛选/分页（列表/详情接真包 2026-12-09）：筛选口径双模式同语义
 * （状态/仓库/单号或跟踪号/创建时间窗 + 分页），mock 模式本地集合执行；
 * real 模式集合为本页建单回执单据（见 inbound-list-real-api.test.ts）。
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

function tableTexts(): string[] {
  return [
    ...document.body.querySelectorAll<HTMLElement>('[data-testid="oms-inbound-table"] tbody tr'),
  ].map((r) => r.textContent ?? '')
}

async function setInputValue(testId: string, value: string) {
  const root = byTestId(testId)
  const input = (root.querySelector('input') ?? root) as HTMLInputElement
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  await settle()
}

async function pickSelectOption(selectTestId: string, optionText: string) {
  const select = byTestId(selectTestId)
  const input = select.querySelector('input')
  const popperId = input?.getAttribute('aria-controls')
  select.click()
  await settle()
  const scope = popperId ? document.getElementById(popperId) : document.body
  const item = [
    ...(scope ?? document.body).querySelectorAll<HTMLElement>('.el-select-dropdown__item'),
  ].find((o) => o.textContent?.includes(optionText))
  if (!item) throw new Error(`下拉未出现选项：${optionText}`)
  item.click()
  await settle()
}

afterEach(() => {
  document.body.innerHTML = ''
})

describe('OMS 入库列表筛选/分页 · mock 模式', { timeout: 30000 }, () => {
  it('初始全量：本客户 4 单 + 分页组件呈现', async () => {
    seedSession()
    await mountPage(InboundView)
    await settle()
    const rows = tableTexts()
    expect(rows.length).toBe(4)
    expect(rows.some((t) => t.includes('IB2612060001'))).toBe(true)
    expect(rows.some((t) => t.includes('IB2612060005'))).toBe(true)
    expect(document.body.querySelector('[data-testid="oms-inbound-pagination"]')).not.toBeNull()
  })

  it('关键字筛选（跟踪号）+ 重置恢复全量', async () => {
    seedSession()
    await mountPage(InboundView)
    await settle()
    await setInputValue('oms-inbound-filter-keyword', 'MUSETEST-TRK-003')
    let rows = tableTexts()
    expect(rows.length).toBe(1)
    expect(rows[0]).toContain('IB2612060003')
    byTestId('oms-inbound-filter-reset').click()
    await settle()
    rows = tableTexts()
    expect(rows.length).toBe(4)
  })

  it('状态筛选：收货中只剩 IB2612060002，已完成只剩 IB2612060005', async () => {
    seedSession()
    await mountPage(InboundView)
    await settle()
    await pickSelectOption('oms-inbound-filter-status', '收货中')
    let rows = tableTexts()
    expect(rows.length).toBe(1)
    expect(rows[0]).toContain('IB2612060002')
    byTestId('oms-inbound-filter-reset').click()
    await settle()
    await pickSelectOption('oms-inbound-filter-status', '已完成')
    rows = tableTexts()
    expect(rows.length).toBe(1)
    expect(rows[0]).toContain('IB2612060005')
  })
})
