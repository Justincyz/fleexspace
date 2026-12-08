import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import CustomerView from '../views/CustomerView.vue'
import { mountPage } from './helpers'

/**
 * 账号簇接线包 · OMP 客户行入口 mock 模式：软删（二次确认 → 列表不可见 +
 * 不复用口径文案）、SSO 发起结果区（stage 如实呈现）、停用客户 SSO 拦截。
 * 注：未配置中文语言包，ElMessageBox 默认按钮文案为 OK / Cancel。
 * real 模式见 customer-account-actions-real-api.test.ts。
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

async function clickMessageBoxButton(text: string) {
  const box = document.body.querySelector<HTMLElement>('.el-message-box')
  const btn = Array.from(box?.querySelectorAll('button') ?? []).find(
    (b) => b.textContent?.trim() === text,
  ) as HTMLButtonElement
  btn.click()
  await settle()
}

describe('OMP 客户软删与 SSO 入口（mock）', () => {
  it('软删：确认框明示不可见/不复用口径，确认后行从列表消失', async () => {
    const wrapper = await mountPage(CustomerView)
    expect(wrapper.text()).toContain('5PAE001')
    byTestId('omp-customer-row-delete-5PAE001').click()
    await settle()
    const box = document.body.querySelector<HTMLElement>('.el-message-box')
    expect(box?.textContent).toContain('业务列表不可见')
    expect(box?.textContent).toContain('永久保留、不再复用')
    await clickMessageBoxButton('OK')
    const rows = wrapper.findAll('[data-testid="omp-customer-table"] tbody tr')
    expect(rows.some((r) => r.text().includes('5PAE001'))).toBe(false)
  })

  it('软删：点取消不删除、行保留', async () => {
    const wrapper = await mountPage(CustomerView)
    byTestId('omp-customer-row-delete-5PAE001').click()
    await settle()
    await clickMessageBoxButton('Cancel')
    const rows = wrapper.findAll('[data-testid="omp-customer-table"] tbody tr')
    expect(rows.some((r) => r.text().includes('5PAE001'))).toBe(true)
  })

  it('SSO 发起：结果区呈现 stage=SUCCESS 与会话互斥口径', async () => {
    const wrapper = await mountPage(CustomerView)
    byTestId('omp-customer-row-jump-oms-5PAE001').click()
    await settle()
    const result = byTestId('omp-customer-sso-result')
    expect(result.textContent).toContain('stage=SUCCESS')
    expect(result.textContent).toContain('5PAE001')
    expect(wrapper.text()).toContain('将被挤下线')
  })
})
