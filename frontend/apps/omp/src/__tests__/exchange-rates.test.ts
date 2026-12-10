import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import ExchangeRatesView from '../views/ExchangeRatesView.vue'
import { mountPage } from './helpers'

afterEach(() => {
  document.body.innerHTML = ''
})

/**
 * OMP 汇率管理页 · mock 模式（TC-WP01-014 汇率腿，契约 OMP v1.0.20）：
 * 本地规则与后端 SystemSettingService 同语义——列表种子呈现 + 定位注记、
 * keyword 包含搜索、同币对维护原地更新（恒 1 条）、校验原文、删除确认
 * （物理删除明示）与操作日志抽屉（种子留痕 + 会话内新增留痕同集）。
 * real 模式见 exchange-rates-real-api.test.ts。
 */

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

async function settleLong() {
  await settle()
  await new Promise((resolve) => setTimeout(resolve, 350))
  await flushPromises()
}

function byTestId(id: string): HTMLElement {
  const el = document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
  if (!el) throw new Error(`未找到元素：${id}`)
  return el
}

async function setInputValue(testId: string, value: string) {
  const host = byTestId(testId)
  const input = (host.tagName === 'INPUT' ? host : host.querySelector('input')) as HTMLInputElement
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  await settle()
}

function bodyButton(text: string): HTMLButtonElement {
  const box = document.body.querySelector('.el-message-box')
  const scope = box ?? document.body
  const button = [...scope.querySelectorAll<HTMLButtonElement>('button')].find(
    (b) => b.textContent?.trim() === text,
  )
  if (!button) throw new Error(`未找到按钮：${text}`)
  return button
}

function tableRows(): string[] {
  return [...document.body.querySelectorAll('.el-table__body tbody tr')].map(
    (tr) => tr.textContent ?? '',
  )
}

describe('OMP 汇率管理页 · mock 模式', () => {
  it('列表呈现种子四币对与定位注记（不参与计费换算）', async () => {
    const wrapper = await mountPage(ExchangeRatesView)
    expect(wrapper.text()).toContain('不参与计费换算')
    const rows = tableRows()
    expect(rows).toHaveLength(4)
    expect(rows[0]).toContain('USD → CNY')
    expect(rows[0]).toContain('7.123456')
    expect(rows[1]).toContain('EUR → USD')
  })

  it('搜索：keyword 按币种代码包含匹配（不分大小写）', async () => {
    await mountPage(ExchangeRatesView)
    await setInputValue('omp-exchange-rates-keyword-input', 'eur')
    byTestId('omp-exchange-rates-query').click()
    await settle()
    const rows = tableRows()
    expect(rows).toHaveLength(2)
    expect(rows.every((r) => r.includes('EUR'))).toBe(true)
    await setInputValue('omp-exchange-rates-keyword-input', '')
    byTestId('omp-exchange-rates-query').click()
    await settle()
    expect(tableRows()).toHaveLength(4)
  })

  it('新建币对：保存后列表追加一行', async () => {
    await mountPage(ExchangeRatesView)
    byTestId('omp-exchange-rates-create').click()
    await settle()
    await setInputValue('omp-exchange-rates-from-input', 'USD')
    await setInputValue('omp-exchange-rates-to-input', 'JPY')
    await setInputValue('omp-exchange-rates-rate-input', '154.32')
    byTestId('omp-exchange-rates-dialog-confirm').click()
    await settle()
    const rows = tableRows()
    expect(rows).toHaveLength(5)
    expect(rows[4]).toContain('USD → JPY')
    expect(rows[4]).toContain('154.32')
  })

  it('同币对再维护：原地更新（列表恒 4 条、汇率刷新）', async () => {
    await mountPage(ExchangeRatesView)
    byTestId('omp-exchange-rates-row-edit-1').click()
    await settle()
    await setInputValue('omp-exchange-rates-rate-input', '7.2')
    byTestId('omp-exchange-rates-dialog-confirm').click()
    await settle()
    const rows = tableRows()
    expect(rows).toHaveLength(4)
    expect(rows[0]).toContain('USD → CNY')
    expect(rows[0]).toContain('7.2')
    expect(rows[0]).not.toContain('7.123456')
  })

  it('校验原文：同币对回「源币种与目标币种不能相同」、弹窗不关', async () => {
    await mountPage(ExchangeRatesView)
    byTestId('omp-exchange-rates-create').click()
    await settle()
    await setInputValue('omp-exchange-rates-from-input', 'USD')
    await setInputValue('omp-exchange-rates-to-input', 'USD')
    await setInputValue('omp-exchange-rates-rate-input', '1')
    byTestId('omp-exchange-rates-dialog-confirm').click()
    await settle()
    expect(byTestId('omp-exchange-rates-dialog-error').textContent).toContain(
      '[VALIDATION_FAILED] 源币种与目标币种不能相同',
    )
    expect(byTestId('omp-exchange-rates-dialog')).toBeTruthy()
  })

  it('校验原文：源币种为空回「源币种不能为空」', async () => {
    await mountPage(ExchangeRatesView)
    byTestId('omp-exchange-rates-create').click()
    await settle()
    await setInputValue('omp-exchange-rates-to-input', 'CNY')
    await setInputValue('omp-exchange-rates-rate-input', '7')
    byTestId('omp-exchange-rates-dialog-confirm').click()
    await settle()
    expect(byTestId('omp-exchange-rates-dialog-error').textContent).toContain('源币种不能为空')
  })

  it('删除取消路：确认框明示物理删除，点取消行保留', async () => {
    await mountPage(ExchangeRatesView)
    byTestId('omp-exchange-rates-row-delete-2').click()
    await settle()
    const box = document.body.querySelector('.el-message-box')
    expect(box?.textContent).toContain('物理删除')
    expect(box?.textContent).toContain('审计留痕')
    bodyButton('Cancel').click()
    await settleLong()
    expect(tableRows()).toHaveLength(4)
  })

  it('删除确认路：行消失且操作日志落 EXCHANGE_RATE_DELETED', async () => {
    await mountPage(ExchangeRatesView)
    byTestId('omp-exchange-rates-row-delete-2').click()
    await settle()
    bodyButton('OK').click()
    await settleLong()
    const rows = tableRows()
    expect(rows).toHaveLength(3)
    expect(rows.some((r) => r.includes('EUR → USD'))).toBe(false)
    // 打开日志抽屉：删除留痕在集（与种子留痕同集、id 降序在前）
    byTestId('omp-exchange-rates-logs-open').click()
    await settle()
    const drawer = byTestId('omp-exchange-rates-logs-drawer')
    expect(drawer.textContent).toContain('EXCHANGE_RATE_DELETED')
    expect(drawer.textContent).toContain('EUR->USD=1.08425')
  })

  it('操作日志抽屉：种子留痕呈现 + 动作筛选等值过滤', async () => {
    await mountPage(ExchangeRatesView)
    byTestId('omp-exchange-rates-logs-open').click()
    await settle()
    const drawer = byTestId('omp-exchange-rates-logs-drawer')
    expect(drawer.textContent).toContain('USD->CNY=7.123456')
    expect(drawer.textContent).toContain('omp-operator')
    await setInputValue('omp-exchange-rates-logs-action-input', 'EXCHANGE_RATE_DELETED')
    byTestId('omp-exchange-rates-logs-query').click()
    await settle()
    const logRows = [...drawer.querySelectorAll('.el-table__body tbody tr')].map(
      (tr) => tr.textContent ?? '',
    )
    expect(logRows).toHaveLength(1)
    expect(logRows[0]).toContain('AUD->USD=0.6591')
  })

  it('维护后日志新增：新建币对的操作日志落 EXCHANGE_RATE_UPDATED', async () => {
    await mountPage(ExchangeRatesView)
    byTestId('omp-exchange-rates-create').click()
    await settle()
    await setInputValue('omp-exchange-rates-from-input', 'USD')
    await setInputValue('omp-exchange-rates-to-input', 'JPY')
    await setInputValue('omp-exchange-rates-rate-input', '154.32')
    byTestId('omp-exchange-rates-dialog-confirm').click()
    await settle()
    byTestId('omp-exchange-rates-logs-open').click()
    await settle()
    const drawer = byTestId('omp-exchange-rates-logs-drawer')
    expect(drawer.textContent).toContain('USD->JPY=154.32')
  })
})
