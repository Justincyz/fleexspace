/* eslint-disable vue/one-component-per-file -- 测试内多组件装配 */
import { afterEach, describe, expect, it } from 'vitest'
import { defineComponent, h, nextTick, type Component } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { RouterView, createMemoryHistory, createRouter, type Router } from 'vue-router'
import ElementPlus from 'element-plus'
import { elementPlusOptions } from '../element-plus'
import StockView from '../views/StockView.vue'
import { seedSession } from './helpers'

/**
 * 深挖二十四轮·WMS 盘点脏守卫：发起表单 + 实盘录入双 tracker；
 * 页内切换（查询/列表查看/发起）实盘脏确认、取消盘点实盘脏确认；
 * 查询失败保留旧详情与录入。样例 #2 进行中（行 inventoryId=1）、
 * #1 已完成。仿 deep-sweep22-dirty 范式。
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
async function openStocktakeTab() {
  const header = [...document.body.querySelectorAll<HTMLElement>('.el-tabs__item')].find((el) =>
    el.textContent?.includes('盘点单'),
  )
  if (!header) throw new Error('未找到盘点单页签')
  header.click()
  await settle()
}
async function queryStocktake(id: string) {
  setInput('wms-stocktake-id-input', id)
  await settle()
  byTestId('wms-stocktake-query').click()
  await settle()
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
async function expectLeaveOk(router: Router) {
  await router.push('/other')
  expect(router.currentRoute.value.path).toBe('/other')
}
async function expectLeaveOkAndBack(router: Router) {
  await expectLeaveOk(router)
  await router.push('/')
  await settle()
  await new Promise((resolve) => setTimeout(resolve, 350))
  await settle()
  expect(router.currentRoute.value.path).toBe('/')
}
async function expectLeaveBlocked(router: Router) {
  const nav = router.push('/other').catch(() => undefined)
  await settle()
  expect(byTestId('wms-stocktake-dirty-leave-dialog')).toBeTruthy()
  expect(router.currentRoute.value.path).toBe('/')
  byTestId('wms-stocktake-dirty-leave-dialog-cancel').click()
  await nav
  await settle()
  expect(router.currentRoute.value.path).toBe('/')
}

afterEach(() => {
  document.body.innerHTML = ''
})

describe('深挖二十四轮·WMS 盘点脏守卫', { timeout: 30000 }, () => {
  it('查进行中单未录不拦；录入致脏拦；清空恢复干净', async () => {
    seedSession()
    const router = await mountWithRouter(StockView)
    await openStocktakeTab()
    await queryStocktake('2')
    expect(byTestId('wms-stocktake-detail').textContent).toContain('进行中')
    await expectLeaveOkAndBack(router)

    await openStocktakeTab()
    await queryStocktake('2')
    setInput('wms-stocktake-counted-input-1', '6')
    await settle()
    await expectLeaveBlocked(router)
    // 清空（null 归一）恢复干净
    setInput('wms-stocktake-counted-input-1', '')
    await settle()
    await expectLeaveOk(router)
  })

  it('录入后切单弹 switch 取消保留；查询失败保留旧详情与录入；确认切已完成单后不拦', async () => {
    seedSession()
    const router = await mountWithRouter(StockView)
    await openStocktakeTab()
    await queryStocktake('2')
    setInput('wms-stocktake-counted-input-1', '6')
    await settle()

    // 列表行查看切单：弹 switch，取消保留详情与录入
    byTestId('wms-stocktake-list-row-detail-1').click()
    await settle()
    expect(byTestId('wms-stocktake-switch-dirty-dialog')).toBeTruthy()
    byTestId('wms-stocktake-switch-dirty-dialog-cancel').click()
    await settle()
    expect(byTestId('wms-stocktake-detail').textContent).toContain('进行中')
    expect(inputValue('wms-stocktake-counted-input-1')).toBe('6')

    // 查询不存在单：确认丢弃后查询失败，旧详情与录入保留（仍脏）
    await queryStocktake('999')
    expect(byTestId('wms-stocktake-switch-dirty-dialog')).toBeTruthy()
    byTestId('wms-stocktake-switch-dirty-dialog-confirm').click()
    await settle()
    expect(byTestId('wms-stocktake-error').textContent).toContain('盘点单不存在')
    expect(byTestId('wms-stocktake-detail').textContent).toContain('进行中')
    expect(inputValue('wms-stocktake-counted-input-1')).toBe('6')
    await expectLeaveBlocked(router)

    // 确认切换到已完成单：实盘快照 null，离开不拦
    await queryStocktake('1')
    expect(byTestId('wms-stocktake-switch-dirty-dialog')).toBeTruthy()
    byTestId('wms-stocktake-switch-dirty-dialog-confirm').click()
    await settle()
    expect(byTestId('wms-stocktake-detail').textContent).toContain('已完成')
    await expectLeaveOk(router)
  })

  it('取消盘点实盘脏弹确认取消保留；确认取消后不拦', async () => {
    seedSession()
    const router = await mountWithRouter(StockView)
    await openStocktakeTab()
    await queryStocktake('2')
    // 干净取消无确认的对照在既有 stocktake 测试；此处录入致脏
    setInput('wms-stocktake-counted-input-1', '6')
    await settle()
    byTestId('wms-stocktake-cancel').click()
    await settle()
    expect(byTestId('wms-stocktake-cancel-dirty-dialog')).toBeTruthy()
    byTestId('wms-stocktake-cancel-dirty-dialog-cancel').click()
    await settle()
    expect(byTestId('wms-stocktake-detail').textContent).toContain('进行中')
    expect(inputValue('wms-stocktake-counted-input-1')).toBe('6')

    byTestId('wms-stocktake-cancel').click()
    await settle()
    byTestId('wms-stocktake-cancel-dirty-dialog-confirm').click()
    await settle()
    expect(byTestId('wms-stocktake-detail').textContent).toContain('已取消')
    await expectLeaveOk(router)
  })

  it('提交后不拦；只改发起表单查单不弹 switch 但离开拦', async () => {
    seedSession()
    const router = await mountWithRouter(StockView)
    await openStocktakeTab()
    await queryStocktake('2')
    setInput('wms-stocktake-counted-input-1', '7')
    await settle()
    byTestId('wms-stocktake-submit').click()
    await settle()
    expect(byTestId('wms-stocktake-detail').textContent).toContain('已完成')
    await expectLeaveOkAndBack(router)

    await openStocktakeTab()
    await pickSelectOption('wms-stocktake-start-customer-select', '5PAE001')
    await queryStocktake('2')
    expect(maybeTestId('wms-stocktake-switch-dirty-dialog')).toBeNull()
    expect(byTestId('wms-stocktake-detail').textContent).toContain('进行中')
    await expectLeaveBlocked(router)
  })

  it('实盘脏时发起新盘点先弹 switch：取消不发起，确认发起成功且发起表单转干净', async () => {
    seedSession()
    const router = await mountWithRouter(StockView)
    await openStocktakeTab()
    await queryStocktake('2')
    setInput('wms-stocktake-counted-input-1', '6')
    await settle()
    await pickSelectOption('wms-stocktake-start-customer-select', '5PAE001')
    await pickSelectOption('wms-stocktake-start-product-select', 'MUSETESTSKU02-BIG')
    byTestId('wms-stocktake-start-submit').click()
    await settle()
    expect(byTestId('wms-stocktake-switch-dirty-dialog')).toBeTruthy()
    byTestId('wms-stocktake-switch-dirty-dialog-cancel').click()
    await settle()
    expect(maybeTestId('wms-stocktake-start-result')).toBeNull()
    expect(byTestId('wms-stocktake-detail').textContent).toContain('进行中')
    expect(inputValue('wms-stocktake-counted-input-1')).toBe('6')

    byTestId('wms-stocktake-start-submit').click()
    await settle()
    byTestId('wms-stocktake-switch-dirty-dialog-confirm').click()
    await settle()
    expect(byTestId('wms-stocktake-start-result').textContent).toContain('盘点单 #3 已发起')
    // 发起成功 markClean + 新单实盘未录：离开不拦
    await expectLeaveOk(router)
  })
})
