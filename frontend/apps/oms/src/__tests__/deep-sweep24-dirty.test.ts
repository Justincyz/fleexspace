/* eslint-disable vue/one-component-per-file -- 测试内多组件装配 */
import { afterEach, describe, expect, it } from 'vitest'
import { defineComponent, h, nextTick, type Component } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { RouterView, createMemoryHistory, createRouter, type Router } from 'vue-router'
import ElementPlus from 'element-plus'
import { elementPlusOptions } from '../element-plus'
import { session } from '../session'
import TransshipmentView from '../views/TransshipmentView.vue'
import OutboundView from '../views/OutboundView.vue'
import { seedSession } from './helpers'

/**
 * 深挖二十四轮·OMS 脏守卫：转运建单弹窗新接离开守卫 + 切仓确认 +
 * 关闭路（X/取消）；已有守卫弹窗关闭路 opt-in 抽出库一面。
 * 仿 deep-sweep22-dirty 范式。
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
function setInput(testId: string, value: string) {
  const host = byTestId(testId)
  const input = (host.tagName === 'INPUT' ? host : host.querySelector('input')) as HTMLInputElement
  const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!
  setter.call(input, value)
  input.dispatchEvent(new Event('input', { bubbles: true }))
  input.dispatchEvent(new Event('change', { bubbles: true }))
}
function inputValue(testId: string): string {
  const host = byTestId(testId)
  const input = (host.tagName === 'INPUT' ? host : host.querySelector('input')) as HTMLInputElement
  return input.value
}
async function pickSelectOption(selectTestId: string, optionText: string) {
  const select = byTestId(selectTestId)
  select.click()
  await settle()
  const popperId = select.querySelector('input')?.getAttribute('aria-controls')
  const scope = (popperId && document.getElementById(popperId)) || document.body
  const item = [...scope.querySelectorAll<HTMLElement>('.el-select-dropdown__item')].find((o) =>
    o.textContent?.includes(optionText),
  )
  if (!item) throw new Error(`未找到下拉选项：${optionText}`)
  item.click()
  await settle()
}
function dialogOpen(testId: string): boolean {
  const overlay = maybeTestId(testId)?.closest<HTMLElement>('.el-overlay')
  return !!overlay && overlay.style.display !== 'none'
}
function clickDialogX(testId: string) {
  const btn = byTestId(testId)
    .closest('.el-overlay')
    ?.querySelector<HTMLButtonElement>('.el-dialog__headerbtn')
  if (!btn) throw new Error(`未找到弹窗关闭按钮：${testId}`)
  btn.click()
}
async function mountWithRouter(component: Component) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', component: defineComponent({ render: () => h(component) }) },
      { path: '/other', component: defineComponent({ render: () => h('div', 'other') }) },
    ],
  })
  mount(defineComponent({ render: () => h(RouterView) }), {
    global: { plugins: [[ElementPlus, elementPlusOptions], router] },
    attachTo: document.body,
  })
  await router.push('/')
  await router.isReady()
  await settle()
  await new Promise((resolve) => setTimeout(resolve, 350))
  await settle()
  return router
}
async function expectLeaveOkAndBack(router: Router) {
  await router.push('/other')
  expect(router.currentRoute.value.path).toBe('/other')
  await router.push('/')
  await settle()
  await new Promise((resolve) => setTimeout(resolve, 350))
  await settle()
  expect(router.currentRoute.value.path).toBe('/')
}
async function expectLeaveBlocked(router: Router, dialogTestId: string) {
  const nav = router.push('/other').catch(() => undefined)
  await settle()
  expect(byTestId(dialogTestId)).toBeTruthy()
  expect(router.currentRoute.value.path).toBe('/')
  byTestId(`${dialogTestId}-cancel`).click()
  await nav
  await settle()
  expect(router.currentRoute.value.path).toBe('/')
}

afterEach(() => {
  document.body.innerHTML = ''
})

describe('深挖二十四轮·OMS 脏守卫', { timeout: 30000 }, () => {
  it('转运建单：未改不拦、填重量致脏拦、改回干净；已选产品切仓确认取消保留/确认清产品；脏 X 与取消弹关闭确认', async () => {
    seedSession()
    session.result!.warehouses.push({
      id: 22,
      code: 'MUSECANG2',
      name: 'MUSETEST第二仓',
      timeZone: 'America/Los_Angeles',
      currency: 'USD',
    })
    const router = await mountWithRouter(TransshipmentView)
    byTestId('oms-transshipment-create').click()
    await settle()
    expect(dialogOpen('oms-transshipment-create-dialog')).toBe(true)
    await expectLeaveOkAndBack(router)

    byTestId('oms-transshipment-create').click()
    await settle()
    setInput('oms-transshipment-create-line-weights-0', '2.5')
    await settle()
    await expectLeaveBlocked(router, 'oms-transshipment-create-dirty-leave-dialog')
    // 改回原值恢复干净
    setInput('oms-transshipment-create-line-weights-0', '')
    await settle()
    await expectLeaveOkAndBack(router)

    // 已选产品切仓：取消保留仓与产品，确认清产品、重量保留
    byTestId('oms-transshipment-create').click()
    await settle()
    await pickSelectOption('oms-transshipment-create-line-product-0', 'MUSETESTSKU01')
    setInput('oms-transshipment-create-line-weights-0', '2.5')
    await settle()
    await pickSelectOption('oms-transshipment-create-warehouse-select', 'MUSECANG2')
    expect(byTestId('oms-transshipment-create-warehouse-switch-dialog')).toBeTruthy()
    byTestId('oms-transshipment-create-warehouse-switch-dialog-cancel').click()
    await settle()
    expect(byTestId('oms-transshipment-create-warehouse-select').textContent).toContain(
      'MUSEZIYING',
    )
    expect(byTestId('oms-transshipment-create-line-product-0').textContent).toContain(
      'MUSETESTSKU01',
    )

    await pickSelectOption('oms-transshipment-create-warehouse-select', 'MUSECANG2')
    expect(byTestId('oms-transshipment-create-warehouse-switch-dialog')).toBeTruthy()
    byTestId('oms-transshipment-create-warehouse-switch-dialog-confirm').click()
    await settle()
    expect(byTestId('oms-transshipment-create-warehouse-select').textContent).toContain('MUSECANG2')
    expect(byTestId('oms-transshipment-create-line-product-0').textContent).not.toContain(
      'MUSETESTSKU01',
    )
    expect(inputValue('oms-transshipment-create-line-weights-0')).toBe('2.5')

    // 脏点 X 弹关闭确认，取消留窗；取消按钮同路，确认关窗
    clickDialogX('oms-transshipment-create-dialog')
    await settle()
    expect(byTestId('oms-transshipment-create-dirty-close-dialog')).toBeTruthy()
    byTestId('oms-transshipment-create-dirty-close-dialog-cancel').click()
    await settle()
    expect(dialogOpen('oms-transshipment-create-dialog')).toBe(true)
    byTestId('oms-transshipment-create-cancel').click()
    await settle()
    expect(byTestId('oms-transshipment-create-dirty-close-dialog')).toBeTruthy()
    byTestId('oms-transshipment-create-dirty-close-dialog-confirm').click()
    await settle()
    expect(dialogOpen('oms-transshipment-create-dialog')).toBe(false)
  })

  it('出库建单关闭路：脏 X/取消弹关闭确认取消留窗确认关窗；干净 X 直接关', async () => {
    seedSession()
    await mountWithRouter(OutboundView)
    // 脏腿在前：jsdom 关窗过渡不回写 v-model，干净 X 关后同挂载重开被吞
    byTestId('oms-outbound-create').click()
    await settle()
    setInput('oms-outbound-recipient-name-input', '脏收件人')
    await settle()
    clickDialogX('oms-outbound-dialog')
    await settle()
    expect(byTestId('oms-outbound-create-dirty-close-dialog')).toBeTruthy()
    byTestId('oms-outbound-create-dirty-close-dialog-cancel').click()
    await settle()
    expect(dialogOpen('oms-outbound-dialog')).toBe(true)
    byTestId('oms-outbound-dialog-cancel').click()
    await settle()
    expect(byTestId('oms-outbound-create-dirty-close-dialog')).toBeTruthy()
    byTestId('oms-outbound-create-dirty-close-dialog-confirm').click()
    await settle()
    expect(dialogOpen('oms-outbound-dialog')).toBe(false)

    // 干净 X 直接关、无关闭确认（requestClose 关窗已回写 v-model，可重开）
    byTestId('oms-outbound-create').click()
    await settle()
    expect(dialogOpen('oms-outbound-dialog')).toBe(true)
    clickDialogX('oms-outbound-dialog')
    await settle()
    expect(dialogOpen('oms-outbound-create-dirty-close-dialog')).toBe(false)
    expect(dialogOpen('oms-outbound-dialog')).toBe(false)
  })
})
