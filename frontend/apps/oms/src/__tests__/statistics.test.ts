import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import InventoryAnalysisView from '../views/InventoryAnalysisView.vue'
import AgeAnalysisView from '../views/AgeAnalysisView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * OMS 统计分析两页 · mock 模式（统计分析两页接线包 2026-12-10，契约
 * OMS v1.0.18，后端 §63）：本地规则按当前演示客户（5PAE001）定界——
 * 他客户（5PAE002）的负值脏账行不出现；库存分析三行（正品/次品/欧洲
 * 仓）、合计期末 32；仓库筛选（会话仓 MUSEZIYING）只剩本仓两行；
 * 库龄分析三行分段与合计 32 件勾稽。real 模式见
 * statistics-real-api.test.ts。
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

function maybeTestId(id: string): HTMLElement | null {
  return document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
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

function bodyRows(tableTestId: string): HTMLElement[] {
  return [
    ...document.body.querySelectorAll<HTMLElement>(
      `[data-testid="${tableTestId}"] .el-table__body tbody tr`,
    ),
  ]
}

function footerText(tableTestId: string): string {
  const footer = document.body.querySelector(
    `[data-testid="${tableTestId}"] .el-table__footer-wrapper`,
  )
  return footer?.textContent ?? ''
}

afterEach(() => {
  document.body.innerHTML = ''
})

describe('OMS 库存分析 · mock 模式（客户定界期间统计）', { timeout: 30000 }, () => {
  it('定界回读：本客户三行（正品/次品/欧洲仓）、他客户脏账行不出现、合计期末 32', async () => {
    seedSession({ account: 'devcust', customerCode: '5PAE001' })
    await mountPage(InventoryAnalysisView)
    await settle()
    const rows = bodyRows('oms-statistics-inventory-table')
    expect(rows.length).toBe(3)
    const texts = rows.map((r) => r.textContent ?? '')
    expect(texts.some((t) => t.includes('次品'))).toBe(true)
    expect(texts.some((t) => t.includes('MUSETESTSKU02-BIG'))).toBe(true)
    // 他客户 5PAE002 的负值脏账行（MUSE-J10-001）定界不可见、无异常提示
    expect(texts.some((t) => t.includes('MUSE-J10-001'))).toBe(false)
    expect(maybeTestId('oms-statistics-inventory-anomalies')).toBeNull()
    const footer = footerText('oms-statistics-inventory-table')
    expect(footer).toContain('合计')
    expect(footer).toContain('32')
  })

  it('仓库筛选：会话仓 MUSEZIYING 只剩本仓正品/次品两行', async () => {
    seedSession({ account: 'devcust', customerCode: '5PAE001' })
    await mountPage(InventoryAnalysisView)
    await settle()
    await pickSelectOption('oms-statistics-inventory-filter-warehouse', 'MUSEZIYING')
    byTestId('oms-statistics-inventory-query').click()
    await settle()
    const rows = bodyRows('oms-statistics-inventory-table')
    expect(rows.length).toBe(2)
    const texts = rows.map((r) => r.textContent ?? '')
    expect(texts.some((t) => t.includes('MUSETESTSKU02-BIG'))).toBe(false)
    expect(footerText('oms-statistics-inventory-table')).toContain('27')
  })

  it('产品筛选：选 MUSETESTSKU01 只剩该产品两质量行', async () => {
    seedSession({ account: 'devcust', customerCode: '5PAE001' })
    await mountPage(InventoryAnalysisView)
    await settle()
    await pickSelectOption('oms-statistics-inventory-filter-product', 'MUSETESTSKU01')
    byTestId('oms-statistics-inventory-query').click()
    await settle()
    const rows = bodyRows('oms-statistics-inventory-table')
    expect(rows.length).toBe(2)
    expect(rows.every((r) => (r.textContent ?? '').includes('MUSETESTSKU01'))).toBe(true)
  })
})

describe('OMS 库龄分析 · mock 模式（客户定界库龄）', { timeout: 30000 }, () => {
  it('定界回读：三行分段、合计 32 件与期间统计期末勾稽、无异常提示', async () => {
    seedSession({ account: 'devcust', customerCode: '5PAE001' })
    await mountPage(AgeAnalysisView)
    await settle()
    const rows = bodyRows('oms-statistics-aging-table')
    expect(rows.length).toBe(3)
    const texts = rows.map((r) => r.textContent ?? '')
    expect(texts.some((t) => t.includes('次品'))).toBe(true)
    const footer = footerText('oms-statistics-aging-table')
    expect(footer).toContain('32')
    expect(footer).toContain('36.31')
    expect(maybeTestId('oms-statistics-aging-anomalies')).toBeNull()
  })
})
