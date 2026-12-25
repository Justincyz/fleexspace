/* eslint-disable vue/one-component-per-file -- 测试内多组件装配 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h, nextTick, type Component } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { RouterView, createMemoryHistory, createRouter, type Router } from 'vue-router'
import ElementPlus from 'element-plus'
import { resetApiConfig } from '@fleex/shared'
import { elementPlusOptions } from '../element-plus'
import ExchangeRatesView from '../views/ExchangeRatesView.vue'
import LogisticsView from '../views/LogisticsView.vue'
import SourcePlatformsView from '../views/SourcePlatformsView.vue'
import { seedSession } from './helpers'

/**
 * 深挖二十六轮：OMP P1 编辑弹窗 useDirtyFormDialog 接线抽验三页
 * （汇率维护 / 来源平台新建 / 物流商新建）——干净取消直接关不弹确认；
 * 改值后取消弹关闭确认，取消确认留窗且值保留，确认关闭；汇率页另验
 * 脏时路由离开守卫。范式同 deep-sweep24-dirty（jsdom 过渡桩不回写
 * modelValue，干净/脏分开挂载测）。
 */
async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}
function isShown(el: HTMLElement): boolean {
  let node: HTMLElement | null = el
  while (node) {
    if (node.style?.display === 'none') return false
    node = node.parentElement
  }
  return true
}
function byTestId(id: string): HTMLElement {
  const all = [...document.body.querySelectorAll<HTMLElement>(`[data-testid="${id}"]`)]
  const el = all.find(isShown) ?? all[0]
  if (!el) throw new Error(`未找到元素：${id}`)
  return el
}
function maybeShownTestId(id: string): HTMLElement | null {
  return (
    [...document.body.querySelectorAll<HTMLElement>(`[data-testid="${id}"]`)].find(isShown) ?? null
  )
}
function setInput(testId: string, value: string) {
  const host = byTestId(testId)
  const input = (host.tagName === 'INPUT' ? host : host.querySelector('input')) as HTMLInputElement
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
}
function inputValue(testId: string): string {
  const host = byTestId(testId)
  const input = (host.tagName === 'INPUT' ? host : host.querySelector('input')) as HTMLInputElement
  return input.value
}
async function mountWithRouter(component: Component): Promise<Router> {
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

interface DialogCase {
  name: string
  component: Component
  openTestId: string
  dialogTestId: string
  inputTestId: string
  cancelTestId: string
  closeConfirmTestId: string
}

const CASES: DialogCase[] = [
  {
    name: '汇率维护弹窗',
    component: ExchangeRatesView,
    openTestId: 'omp-exchange-rates-create',
    dialogTestId: 'omp-exchange-rates-dialog',
    inputTestId: 'omp-exchange-rates-from-input',
    cancelTestId: 'omp-exchange-rates-dialog-cancel',
    closeConfirmTestId: 'omp-exchange-rates-dirty-close-dialog',
  },
  {
    name: '来源平台新建弹窗',
    component: SourcePlatformsView,
    openTestId: 'omp-source-platforms-create',
    dialogTestId: 'omp-source-platforms-dialog',
    inputTestId: 'omp-source-platforms-code-input',
    cancelTestId: 'omp-source-platforms-dialog-cancel',
    closeConfirmTestId: 'omp-source-platforms-dirty-close-dialog',
  },
  {
    name: '物流商新建弹窗',
    component: LogisticsView,
    openTestId: 'omp-logistics-carrier-create',
    dialogTestId: 'omp-logistics-carrier-dialog',
    inputTestId: 'omp-logistics-carrier-code-input',
    cancelTestId: 'omp-logistics-carrier-dialog-cancel',
    closeConfirmTestId: 'omp-logistics-carrier-dirty-close-dialog',
  },
]

beforeEach(() => {
  resetApiConfig()
  seedSession({
    profile: {
      account: 'admin',
      displayName: '管理员',
      email: '',
      phone: '',
      roleName: '管理员',
      accountType: 'employee',
    },
    permissions: ['OMP-4.1.2', 'OMP-4.2.2'],
  })
})
afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('深挖二十六轮·P1 编辑弹窗脏守卫抽验', { timeout: 30000 }, () => {
  for (const c of CASES) {
    it(`${c.name}：干净取消直接关，不弹关闭确认`, async () => {
      await mountWithRouter(c.component)
      byTestId(c.openTestId).click()
      await settle()
      expect(isShown(byTestId(c.dialogTestId))).toBe(true)
      byTestId(c.cancelTestId).click()
      await settle()
      expect(isShown(byTestId(c.dialogTestId))).toBe(false)
      expect(maybeShownTestId(c.closeConfirmTestId)).toBeNull()
    })

    it(`${c.name}：改值后取消弹关闭确认，取消确认留窗值保留，确认关闭`, async () => {
      await mountWithRouter(c.component)
      byTestId(c.openTestId).click()
      await settle()
      setInput(c.inputTestId, 'DIRTY26')
      await settle()
      byTestId(c.cancelTestId).click()
      await settle()
      expect(maybeShownTestId(c.closeConfirmTestId)).toBeTruthy()
      expect(isShown(byTestId(c.dialogTestId))).toBe(true)
      byTestId(`${c.closeConfirmTestId}-cancel`).click()
      await settle()
      expect(isShown(byTestId(c.dialogTestId))).toBe(true)
      expect(inputValue(c.inputTestId)).toBe('DIRTY26')

      byTestId(c.cancelTestId).click()
      await settle()
      expect(maybeShownTestId(c.closeConfirmTestId)).toBeTruthy()
      byTestId(`${c.closeConfirmTestId}-confirm`).click()
      await settle()
      expect(isShown(byTestId(c.dialogTestId))).toBe(false)
    })
  }

  it('汇率维护弹窗：脏时路由离开弹离开确认，取消留页', async () => {
    const router = await mountWithRouter(ExchangeRatesView)
    byTestId('omp-exchange-rates-create').click()
    await settle()
    setInput('omp-exchange-rates-from-input', 'USD')
    await settle()
    const nav = router.push('/other').catch(() => undefined)
    await settle()
    expect(maybeShownTestId('omp-exchange-rates-dirty-leave-dialog')).toBeTruthy()
    expect(router.currentRoute.value.path).toBe('/')
    byTestId('omp-exchange-rates-dirty-leave-dialog-cancel').click()
    await nav
    await settle()
    expect(router.currentRoute.value.path).toBe('/')
    expect(isShown(byTestId('omp-exchange-rates-dialog'))).toBe(true)
  })
})
