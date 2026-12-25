/* eslint-disable vue/one-component-per-file -- 测试内多组件装配 */
import { afterEach, describe, expect, it } from 'vitest'
import { defineComponent, h, nextTick, type Component } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { RouterView, createMemoryHistory, createRouter, type Router } from 'vue-router'
import ElementPlus from 'element-plus'
import { elementPlusOptions } from '../element-plus'
import BoxTypesView from '../views/BoxTypesView.vue'
import ProductsView from '../views/ProductsView.vue'
import { seedSession } from './helpers'

/**
 * 深挖二十六轮·OMS 编辑弹窗脏守卫（useDirtyFormDialog）：
 * 抽箱型新建/编辑与组合产品新建两代表面，验干净取消不弹、
 * 改值取消弹关闭确认、确认框取消留窗、确认关闭；箱型另验离开守卫。
 * 仿 deep-sweep24-dirty 范式。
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
function dialogOpen(testId: string): boolean {
  const overlay = maybeTestId(testId)?.closest<HTMLElement>('.el-overlay')
  return !!overlay && overlay.style.display !== 'none'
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
/** 脏取消弹确认 → 确认框取消留窗 → 再取消确认关闭 */
async function expectDirtyCancelFlow(
  dialogTestId: string,
  cancelTestId: string,
  dirtyCloseId: string,
) {
  byTestId(cancelTestId).click()
  await settle()
  expect(dialogOpen(dirtyCloseId)).toBe(true)
  byTestId(`${dirtyCloseId}-cancel`).click()
  await settle()
  expect(dialogOpen(dialogTestId)).toBe(true)
  byTestId(cancelTestId).click()
  await settle()
  expect(dialogOpen(dirtyCloseId)).toBe(true)
  byTestId(`${dirtyCloseId}-confirm`).click()
  await settle()
  expect(dialogOpen(dialogTestId)).toBe(false)
}

afterEach(() => {
  document.body.innerHTML = ''
})

describe('深挖二十六轮·OMS 编辑弹窗脏守卫', { timeout: 30000 }, () => {
  it('箱型弹窗：干净取消不弹直接关；改条码致脏拦离开、取消弹确认取消留窗确认关闭', async () => {
    seedSession()
    const router = await mountWithRouter(BoxTypesView)
    byTestId('oms-box-types-create').click()
    await settle()
    expect(dialogOpen('oms-box-types-dialog')).toBe(true)
    byTestId('oms-box-types-dialog-cancel').click()
    await settle()
    expect(dialogOpen('oms-box-types-dirty-close-dialog')).toBe(false)
    expect(dialogOpen('oms-box-types-dialog')).toBe(false)

    byTestId('oms-box-types-create').click()
    await settle()
    setInput('oms-box-types-barcode-input', 'BX-DIRTY-26')
    await settle()
    await expectLeaveBlocked(router, 'oms-box-types-dirty-leave-dialog')
    await expectDirtyCancelFlow(
      'oms-box-types-dialog',
      'oms-box-types-dialog-cancel',
      'oms-box-types-dirty-close-dialog',
    )
  })

  it('组合产品弹窗：干净取消不弹直接关；改 SKU 致脏取消弹确认取消留窗确认关闭', async () => {
    seedSession()
    await mountWithRouter(ProductsView)
    byTestId('oms-products-combo-create').click()
    await settle()
    expect(dialogOpen('oms-products-combo-dialog')).toBe(true)
    byTestId('oms-products-combo-dialog-cancel').click()
    await settle()
    expect(dialogOpen('oms-products-combo-dirty-close-dialog')).toBe(false)
    expect(dialogOpen('oms-products-combo-dialog')).toBe(false)

    byTestId('oms-products-combo-create').click()
    await settle()
    setInput('oms-products-combo-sku-input', 'COMBO-DIRTY-26')
    await settle()
    await expectDirtyCancelFlow(
      'oms-products-combo-dialog',
      'oms-products-combo-dialog-cancel',
      'oms-products-combo-dirty-close-dialog',
    )
  })
})
