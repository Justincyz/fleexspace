import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import InventoryAnalysisView from '../views/InventoryAnalysisView.vue'
import AgeAnalysisView from '../views/AgeAnalysisView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * OMP 统计分析两页 · mock 模式（统计分析两页接线包 2026-12-10，契约
 * OMP v1.0.21，后端 §63）：本地规则与后端 InventoryReportService 同
 * 语义，演示数据为报表页专属种子（锚点 = 今天、近 30 天默认窗）——
 * 库存分析四行分行（正品/次品/欧洲仓/他客户负值脏账行）、合计行同表
 * 呈现且 = 明细之和、anomaly 行高亮 + 原因原文 + 异常提示；客户筛选
 * 定界；库龄分析三行分段/计量/加权与合计勾稽。real 模式见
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

beforeEach(() => {
  seedSession({
    profile: {
      account: 'tester',
      displayName: '测试用户',
      email: 'tester@example.com',
      phone: '13000000000',
      roleName: '超级管理员',
      accountType: 'employee',
    },
  })
})

afterEach(() => {
  document.body.innerHTML = ''
})

describe('OMP 库存分析 · mock 模式（期间统计，F4 口径呈现）', { timeout: 30000 }, () => {
  it('默认窗回读：四行分行（次品单独列行）、合计行同表且期末 = 明细之和', async () => {
    await mountPage(InventoryAnalysisView)
    await settle()
    const rows = bodyRows('omp-statistics-inventory-table')
    expect(rows.length).toBe(4)
    const texts = rows.map((r) => r.textContent ?? '')
    // 正品行：期初 20、七类流水齐备、期末 20
    expect(texts[0]).toContain('5PAE001')
    expect(texts[0]).toContain('MUSETESTSKU01')
    expect(texts[0]).toContain('正品')
    // 次品行单独列行：退件 5 / 移库 4 / 处置 -2 / 期末 7
    const defective = texts.find((t) => t.includes('次品'))
    expect(defective).toBeTruthy()
    expect(defective).toContain('MUSETESTSKU01')
    // 合计行（同表页脚）：期初 20 / 入库 18 / 退件 8 / 期末 27
    const footer = footerText('omp-statistics-inventory-table')
    expect(footer).toContain('合计')
    expect(footer).toContain('27')
    expect(footer).toContain('18')
  })

  it('负值 anomaly 行：高亮 + 原因原文 + 异常提示，数值照实呈现', async () => {
    await mountPage(InventoryAnalysisView)
    await settle()
    const rows = bodyRows('omp-statistics-inventory-table')
    const anomalyRow = rows.find((r) => (r.textContent ?? '').includes('MUSE-J10-001'))
    expect(anomalyRow).toBeTruthy()
    expect(anomalyRow!.className).toContain('anomaly-row')
    expect(anomalyRow!.textContent).toContain('期末库存为负（-5）')
    expect(anomalyRow!.textContent).toContain('-5')
    const alert = maybeTestId('omp-statistics-inventory-anomalies')
    expect(alert).toBeTruthy()
    expect(alert!.textContent).toContain('数据异常 1 行')
  })

  it('客户筛选：选 5PAE002 只剩脏账行、合计期末 -5（异常行照常计入合计）', async () => {
    await mountPage(InventoryAnalysisView)
    await settle()
    await pickSelectOption('omp-statistics-inventory-filter-customer', '5PAE002')
    byTestId('omp-statistics-inventory-query').click()
    await settle()
    const rows = bodyRows('omp-statistics-inventory-table')
    expect(rows.length).toBe(1)
    expect(rows[0]!.textContent).toContain('MUSE-J10-001')
    expect(footerText('omp-statistics-inventory-table')).toContain('-5')
  })

  it('仓库筛选：选 MUSEEU01 只剩欧洲仓行', async () => {
    await mountPage(InventoryAnalysisView)
    await settle()
    await pickSelectOption('omp-statistics-inventory-filter-warehouse', 'MUSEEU01')
    byTestId('omp-statistics-inventory-query').click()
    await settle()
    const rows = bodyRows('omp-statistics-inventory-table')
    expect(rows.length).toBe(1)
    expect(rows[0]!.textContent).toContain('MUSETESTSKU02-BIG')
    expect(rows[0]!.textContent).toContain('MUSEEU01')
  })
})

describe('OMP 库龄分析 · mock 模式（五段分行 + 计量加权）', { timeout: 30000 }, () => {
  it('默认统计日回读：三行分段（次品单独列行）、合计件数与期间统计期末勾稽', async () => {
    await mountPage(AgeAnalysisView)
    await settle()
    const rows = bodyRows('omp-statistics-aging-table')
    expect(rows.length).toBe(3)
    const texts = rows.map((r) => r.textContent ?? '')
    const positive = texts.find((t) => t.includes('正品'))
    expect(positive).toContain('MUSETESTSKU01')
    const defective = texts.find((t) => t.includes('次品'))
    expect(defective).toBeTruthy()
    // 欧洲仓大件行：91~180 段 5 件、平均库龄 101
    const big = texts.find((t) => t.includes('MUSETESTSKU02-BIG'))
    expect(big).toContain('101')
    // 合计：件数 32（= 期间统计客户 5PAE001 期末 20+7 与欧洲仓 5 之和）
    const footer = footerText('omp-statistics-aging-table')
    expect(footer).toContain('合计')
    expect(footer).toContain('32')
    expect(footer).toContain('36.31')
    expect(maybeTestId('omp-statistics-aging-anomalies')).toBeNull()
  })

  it('客户筛选：选 5PAE002 无在库批次 → 空集呈现', async () => {
    await mountPage(AgeAnalysisView)
    await settle()
    await pickSelectOption('omp-statistics-aging-filter-customer', '5PAE002')
    byTestId('omp-statistics-aging-query').click()
    await settle()
    expect(bodyRows('omp-statistics-aging-table').length).toBe(0)
    expect(document.body.textContent).toContain('统计日无在库批次')
  })
})
