/* eslint-disable vue/one-component-per-file -- 测试内多组件装配 */
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { defineComponent, h, nextTick, type Component } from 'vue'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { RouterView, createMemoryHistory, createRouter, type Router } from 'vue-router'
import ElementPlus from 'element-plus'
import { elementPlusOptions } from '../element-plus'
import ExceptionsView from '../views/ExceptionsView.vue'
import InterceptionView from '../views/InterceptionView.vue'
import WavesView from '../views/WavesView.vue'
import { seedSession } from './helpers'

/**
 * 深挖二十六轮·WMS 编辑弹窗脏守卫（useDirtyFormDialog）：
 * 抽异常登记 / 截单拒绝 / 生成波次三面——干净取消直关不弹确认；
 * 改值后取消/X 弹关闭确认，取消留窗值保留，确认关窗；异常登记
 * 另验脏时路由离开弹 leave 确认、取消留页。其余弹窗（认领创建、
 * 处置状态新增/编辑、异常处置、销毁申请、完成换标）同机制接入，
 * 未逐个加腿。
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
/** el-dialog / ElMessageBox 关闭后 DOM 保留（display:none），按 shown 判开闭 */
function isOpen(id: string): boolean {
  return [...document.body.querySelectorAll<HTMLElement>(`[data-testid="${id}"]`)].some(isShown)
}
async function waitUntil(cond: () => boolean, label: string) {
  for (let i = 0; i < 50; i++) {
    if (cond()) return
    await new Promise((resolve) => setTimeout(resolve, 50))
    await flushPromises()
  }
  throw new Error(`等待超时：${label}`)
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
function clickDialogX(dialogTestId: string) {
  const btn = byTestId(dialogTestId).querySelector<HTMLElement>('.el-dialog__headerbtn')
  if (!btn) throw new Error(`弹窗无 X 按钮：${dialogTestId}`)
  btn.click()
}
async function mountWithRouter(
  component: Component,
): Promise<{ router: Router; wrapper: VueWrapper }> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', component: defineComponent({ render: () => h(component) }) },
      { path: '/other', component: defineComponent({ render: () => h('div', 'other') }) },
    ],
  })
  const wrapper = mount(defineComponent({ render: () => h(RouterView) }), {
    global: { plugins: [[ElementPlus, elementPlusOptions], router] },
    attachTo: document.body,
  })
  await router.push('/')
  await router.isReady()
  await settle()
  await new Promise((resolve) => setTimeout(resolve, 350))
  await settle()
  return { router, wrapper }
}

/**
 * 一面三腿：干净点取消直关无确认；重挂改值致脏点 X 弹关闭确认、
 * 取消留窗值保留；再点取消按钮同样弹确认、确认关窗。
 * jsdom 过渡不触发 afterLeave，干净/脏腿分两次新鲜挂载。
 */
async function expectDirtyDialogLegs(options: {
  component: Component
  openTestId: string
  makeDirty: () => Promise<void>
  dialogTestId: string
  closeConfirmTestId: string
  cancelButtonTestId: string
  retainedValue?: () => string
  expectedValue?: string
  /** 脏腿额外断言（如离开守卫），在 makeDirty 后、点 X 前执行 */
  dirtyExtra?: (router: Router) => Promise<void>
}) {
  const { dialogTestId, closeConfirmTestId } = options
  // 干净取消：直接关、无关闭确认
  let current = await mountWithRouter(options.component)
  byTestId(options.openTestId).click()
  await waitUntil(() => isOpen(dialogTestId), '干净腿弹窗打开')
  byTestId(options.cancelButtonTestId).click()
  await waitUntil(() => !isOpen(dialogTestId), '干净取消关窗')
  expect(isOpen(closeConfirmTestId)).toBe(false)
  current.wrapper.unmount()
  document.body.innerHTML = ''

  // 脏点 X：弹关闭确认，取消留窗、表单值保留
  current = await mountWithRouter(options.component)
  byTestId(options.openTestId).click()
  await waitUntil(() => isOpen(dialogTestId), '脏腿弹窗打开')
  await options.makeDirty()
  if (options.dirtyExtra) await options.dirtyExtra(current.router)
  clickDialogX(dialogTestId)
  await settle()
  expect(isOpen(closeConfirmTestId)).toBe(true)
  expect(isOpen(dialogTestId)).toBe(true)
  byTestId(`${closeConfirmTestId}-cancel`).click()
  await waitUntil(() => !isOpen(closeConfirmTestId), '关闭确认取消后收起')
  expect(isOpen(dialogTestId)).toBe(true)
  if (options.retainedValue) expect(options.retainedValue()).toBe(options.expectedValue)

  // 脏点取消按钮：同样弹确认，确认关窗
  byTestId(options.cancelButtonTestId).click()
  await settle()
  expect(isOpen(closeConfirmTestId)).toBe(true)
  expect(isOpen(dialogTestId)).toBe(true)
  byTestId(`${closeConfirmTestId}-confirm`).click()
  await waitUntil(() => !isOpen(closeConfirmTestId), '关闭确认确认后收起')
  await waitUntil(() => !isOpen(dialogTestId), '确认后弹窗关')
  current.wrapper.unmount()
}

beforeEach(() => {
  seedSession()
})
afterEach(() => {
  document.body.innerHTML = ''
})

describe('深挖二十六轮·WMS 编辑弹窗脏守卫', { timeout: 30000 }, () => {
  it('登记异常件：干净不弹，改备注取消/X 弹确认，脏离开弹 leave 确认', async () => {
    await expectDirtyDialogLegs({
      component: ExceptionsView,
      openTestId: 'wms-exceptions-register',
      makeDirty: async () => {
        setInput('wms-exceptions-register-remark-input', '脏备注')
        await settle()
      },
      dialogTestId: 'wms-exceptions-register-dialog',
      closeConfirmTestId: 'wms-exceptions-register-dirty-close-dialog',
      cancelButtonTestId: 'wms-exceptions-register-cancel',
      retainedValue: () => inputValue('wms-exceptions-register-remark-input'),
      expectedValue: '脏备注',
      dirtyExtra: async (router) => {
        const nav = router.push('/other').catch(() => undefined)
        await settle()
        expect(isOpen('wms-exceptions-register-dirty-leave-dialog')).toBe(true)
        expect(router.currentRoute.value.path).toBe('/')
        byTestId('wms-exceptions-register-dirty-leave-dialog-cancel').click()
        await nav
        await settle()
        expect(router.currentRoute.value.path).toBe('/')
        expect(isOpen('wms-exceptions-register-dialog')).toBe(true)
      },
    })
  })

  it('拒绝截单：干净不弹，填原因取消/X 弹确认，取消留窗确认关', async () => {
    await expectDirtyDialogLegs({
      component: InterceptionView,
      openTestId: 'wms-interception-row-reject-INT-261206-001',
      makeDirty: async () => {
        setInput('wms-interception-reject-reason-input', '脏拒绝原因')
        await settle()
      },
      dialogTestId: 'wms-interception-reject-dialog',
      closeConfirmTestId: 'wms-interception-reject-dirty-close-dialog',
      cancelButtonTestId: 'wms-interception-dialog-cancel',
      retainedValue: () => inputValue('wms-interception-reject-reason-input'),
      expectedValue: '脏拒绝原因',
    })
  })

  it('生成波次：干净不弹，拨允许部分锁定取消/X 弹确认', async () => {
    await expectDirtyDialogLegs({
      component: WavesView,
      openTestId: 'wms-wave-create',
      makeDirty: async () => {
        byTestId('wms-wave-create-allow-partial-switch').click()
        await settle()
      },
      dialogTestId: 'wms-wave-create-dialog',
      closeConfirmTestId: 'wms-wave-create-dirty-close-dialog',
      cancelButtonTestId: 'wms-wave-create-cancel',
    })
  })
})
