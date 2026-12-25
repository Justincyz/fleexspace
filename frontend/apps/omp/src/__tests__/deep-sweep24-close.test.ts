/* eslint-disable vue/one-component-per-file -- 测试内多组件装配 */
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { defineComponent, h, nextTick, type Component } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { RouterView, createMemoryHistory, createRouter } from 'vue-router'
import ElementPlus from 'element-plus'
import type { DashboardConfig, DashboardConfigItem } from '@fleex/shared'
import { elementPlusOptions } from '../element-plus'
import DashboardBoard from '../components/DashboardBoard.vue'
import AnnouncementsView from '../views/AnnouncementsView.vue'
import CustomerView from '../views/CustomerView.vue'
import { seedSession } from './helpers'

/**
 * 深挖二十四轮·OMP 已有脏守卫弹窗关闭路 opt-in：离开守卫管不到的
 * X / 取消按钮关闭路补确认——脏时弹关闭确认（取消留窗、表单值保留，
 * 确认才关），干净直接关无确认。抽看板自定义 / 客户编辑 / 公告编辑
 * 三面逐腿；附加费编辑 / 登记连接 / 登记平台连接 / 仓库编辑同机制
 * 接入，未逐个加腿（类型检查 + 同谓词复用兜底）。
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
/** EP 关窗过渡完成才回写 v-model，轮询等开闭落定再下一步（防点到隐藏旧窗） */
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
async function mountWithRouter(component: Component, props: Record<string, unknown> = {}) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', component: defineComponent({ render: () => h(component, props) }) },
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
 * 一面三腿：干净点 X 直接关无确认；重开致脏点 X 弹关闭确认、
 * 取消留窗且值保留；再点取消按钮同样弹确认、确认关窗。
 */
async function expectCloseGuardLegs(options: {
  /** jsdom 里 EP 关窗过渡 afterLeave 不触发、v-model 不回写，同挂载重开被吞；
   * 干净腿与脏腿分两次新鲜挂载（真实浏览器无此问题） */
  remount: () => Promise<void>
  open: () => Promise<void>
  makeDirty: () => Promise<void>
  dialogTestId: string
  closeConfirmTestId: string
  cancelButtonTestId: string
  retainedValue?: () => string
  expectedValue?: string
}) {
  const { dialogTestId, closeConfirmTestId } = options
  // 干净点 X：直接关、无关闭确认
  await options.open()
  await waitUntil(() => isOpen(dialogTestId), '干净腿弹窗打开')
  clickDialogX(dialogTestId)
  await waitUntil(() => !isOpen(dialogTestId), '干净点 X 关窗')
  expect(isOpen(closeConfirmTestId)).toBe(false)
  await options.remount()

  // 脏点 X：弹关闭确认，取消留窗、表单值保留
  await options.open()
  await waitUntil(() => isOpen(dialogTestId), '脏腿弹窗打开')
  await options.makeDirty()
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
}

beforeEach(() => {
  seedSession({
    profile: {
      account: 'admin',
      displayName: '管理员',
      email: '',
      phone: '',
      roleName: '管理员',
      accountType: 'employee',
    },
  })
})
afterEach(() => {
  document.body.innerHTML = ''
})

describe('深挖二十四轮·OMP 脏弹窗关闭路', { timeout: 30000 }, () => {
  it('看板自定义：干净 X 直关，脏 X/取消弹关闭确认', async () => {
    const config: DashboardConfig = {
      end: 'OMP',
      ownerKey: 'TENANT',
      customized: true,
      items: [{ key: 'field_a', visible: true, sortOrder: 0, params: {} }],
    }
    const mountBoard = () => mountWithRouter(DashboardBoard, {
      prefix: 'omp',
      scopeLabel: '全租户',
      ownerKey: 'TENANT',
      fetchFields: async () => ({
        end: 'OMP',
        fields: [
          {
            key: 'field_a',
            name: '字段甲',
            category: 'CAT',
            categoryLabel: '分类',
            unit: '单',
            valueType: 'COUNT',
            formula: '甲公式',
            dataSource: '测试',
            applicableEnds: ['OMP'],
            configurableParams: [],
            defaultVisible: true,
            defaultSortOrder: 10,
            valueStatus: 'COLLECTED',
          },
          {
            key: 'field_b',
            name: '字段乙',
            category: 'CAT',
            categoryLabel: '分类',
            unit: '单',
            valueType: 'COUNT',
            formula: '乙公式',
            dataSource: '测试',
            applicableEnds: ['OMP'],
            configurableParams: [],
            defaultVisible: false,
            defaultSortOrder: 20,
            valueStatus: 'COLLECTED',
          },
        ],
      }),
      fetchConfig: async () => config,
      saveConfig: async (items: DashboardConfigItem[]) => ({ ...config, items }),
      fetchValues: async () => ({
        end: 'OMP',
        scope: 'ALL_TENANT',
        warehouseId: null,
        customerId: null,
        from: '2026-12-08',
        to: '2026-12-14',
        serverTimezone: 'Asia/Shanghai',
        dayAttribution: 'SERVER_DATE',
        values: [],
      }),
    })
    let current = await mountBoard()
    await expectCloseGuardLegs({
      remount: async () => {
        current.wrapper.unmount()
        document.body.innerHTML = ''
        current = await mountBoard()
      },
      open: async () => {
        byTestId('omp-dashboard-customize-open').click()
        await settle()
      },
      makeDirty: async () => {
        byTestId('omp-dashboard-draft-visible-field_b').click()
        await settle()
      },
      dialogTestId: 'omp-dashboard-customize-dialog',
      closeConfirmTestId: 'omp-dashboard-customize-dirty-close-dialog',
      cancelButtonTestId: 'omp-dashboard-customize-cancel',
    })
  })

  it('客户编辑：干净 X 直关，脏 X/取消弹关闭确认且值保留', async () => {
    let current = await mountWithRouter(CustomerView)
    await expectCloseGuardLegs({
      remount: async () => {
        current.wrapper.unmount()
        document.body.innerHTML = ''
        current = await mountWithRouter(CustomerView)
      },
      open: async () => {
        byTestId('omp-customer-create').click()
        await settle()
      },
      makeDirty: async () => {
        setInput('omp-customer-name-input', '脏客户名')
        await settle()
      },
      dialogTestId: 'omp-customer-dialog',
      closeConfirmTestId: 'omp-customer-dirty-close-dialog',
      cancelButtonTestId: 'omp-customer-dialog-cancel',
      retainedValue: () => inputValue('omp-customer-name-input'),
      expectedValue: '脏客户名',
    })
  })

  it('公告编辑：干净 X 直关，脏 X/取消弹关闭确认且值保留', async () => {
    let current = await mountWithRouter(AnnouncementsView)
    await expectCloseGuardLegs({
      remount: async () => {
        current.wrapper.unmount()
        document.body.innerHTML = ''
        current = await mountWithRouter(AnnouncementsView)
      },
      open: async () => {
        byTestId('omp-announcements-create').click()
        await settle()
      },
      makeDirty: async () => {
        setInput('omp-announcements-title-input', '脏公告标题')
        await settle()
      },
      dialogTestId: 'omp-announcements-dialog',
      closeConfirmTestId: 'omp-announcements-dirty-close-dialog',
      cancelButtonTestId: 'omp-announcements-dialog-cancel',
      retainedValue: () => inputValue('omp-announcements-title-input'),
      expectedValue: '脏公告标题',
    })
  })
})
