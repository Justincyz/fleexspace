/* eslint-disable vue/one-component-per-file -- 测试内多组件装配 */
import { afterEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h, nextTick, type Component } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { RouterView, createMemoryHistory, createRouter, type Router } from 'vue-router'
import ElementPlus from 'element-plus'
import {
  configureApi,
  resetApiConfig,
  type DashboardConfig,
  type DashboardConfigItem,
} from '@fleex/shared'
import { elementPlusOptions } from '../element-plus'
import DashboardBoard from '../components/DashboardBoard.vue'
import AccountsView from '../views/AccountsView.vue'
import OutboundView from '../views/OutboundView.vue'
import { seedSession } from './helpers'

/**
 * 深挖二十二轮·OMS 脏离开守卫补接：角色弹窗 mock/real 两模式一条守卫
 * OR 合一（勾选集排序快照，mock 编辑 '*' 展开全码后为基线）、新建出库
 * （{form, lines} 快照，派生试算/行错误排除）、看板自定义（基线 =
 * openCustomize 归一后 draft）。仿 accounts-dirty-guard 写法。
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
function setInput(testId: string, value: string) {
  const host = byTestId(testId)
  const input = (host.tagName === 'INPUT' ? host : host.querySelector('input')) as HTMLInputElement
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
}
async function mountWithRouter(component: Component, props: Record<string, unknown> = {}) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', component: defineComponent({ render: () => h(component, props) }) },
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
  resetApiConfig()
  vi.unstubAllGlobals()
})

describe('深挖二十二轮·OMS 脏守卫', { timeout: 30000 }, () => {
  it('mock 角色弹窗：新建未改不拦改名致脏；编辑管理员（* 展开）未改不拦改名致脏', async () => {
    seedSession()
    const router = await mountWithRouter(AccountsView, { tab: 'roles' })
    byTestId('oms-accounts-roles-create').click()
    await settle()
    expect(byTestId('oms-roles-dialog')).toBeTruthy()
    await expectLeaveOkAndBack(router)

    byTestId('oms-accounts-roles-create').click()
    await settle()
    setInput('oms-roles-name-input', '脏角色')
    await settle()
    await expectLeaveBlocked(router, 'oms-roles-dirty-leave-dialog')
    byTestId('oms-roles-dialog-cancel').click()
    await settle()

    // 编辑 '*' 角色：展开全码后的勾选集为基线，未改离开不拦
    byTestId('oms-accounts-roles-row-edit-or-admin').click()
    await settle()
    expect(byTestId('oms-roles-dialog')).toBeTruthy()
    await expectLeaveOkAndBack(router)

    byTestId('oms-accounts-roles-row-edit-or-admin').click()
    await settle()
    setInput('oms-roles-name-input', '客户管理员改')
    await settle()
    await expectLeaveBlocked(router, 'oms-roles-dirty-leave-dialog')
  })

  it('real 角色弹窗：未改不拦，改名致脏弹确认取消留页（同一守卫）', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
    seedSession({ account: 'admin01' })
    const ok = (data: unknown) =>
      new Response(JSON.stringify({ code: '0', message: 'ok', data }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      })
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/api/oms/permissions/tree'))
          return ok({
            tree: 'OMS',
            total: 0,
            level1Count: 0,
            level2Count: 0,
            level3Count: 0,
            nodes: [],
          })
        if (url.includes('/api/oms/warehouses/business')) return ok([])
        if (url.includes('/api/oms/roles')) return ok([])
        return ok([])
      }),
    )
    const router = await mountWithRouter(AccountsView, { tab: 'roles' })
    byTestId('oms-roles-real-create').click()
    await settle()
    expect(byTestId('oms-roles-real-dialog')).toBeTruthy()
    await expectLeaveOkAndBack(router)

    byTestId('oms-roles-real-create').click()
    await settle()
    setInput('oms-roles-real-name-input', '脏角色')
    await settle()
    await expectLeaveBlocked(router, 'oms-roles-dirty-leave-dialog')
  })

  it('新建出库：未改不拦，改收件人/加明细行致脏弹确认取消留页', async () => {
    seedSession()
    const router = await mountWithRouter(OutboundView)
    byTestId('oms-outbound-create').click()
    await settle()
    expect(byTestId('oms-outbound-dialog')).toBeTruthy()
    await expectLeaveOkAndBack(router)

    byTestId('oms-outbound-create').click()
    await settle()
    setInput('oms-outbound-recipient-name-input', '脏收件人')
    await settle()
    await expectLeaveBlocked(router, 'oms-outbound-create-dirty-leave-dialog')

    // 收件人改回原值后仅加一行明细（lines 入快照）仍致脏
    setInput('oms-outbound-recipient-name-input', '')
    await settle()
    byTestId('oms-outbound-line-add').click()
    await settle()
    await expectLeaveBlocked(router, 'oms-outbound-create-dirty-leave-dialog')
  })

  it('看板自定义：归一草稿为基线未改不拦，勾选致脏弹确认，保存后离开不拦', async () => {
    const config: DashboardConfig = {
      end: 'OMS',
      ownerKey: 'CUSTOMER',
      customized: true,
      items: [{ key: 'field_a', visible: true, sortOrder: 99, params: {} }],
    }
    const router = await mountWithRouter(DashboardBoard, {
      prefix: 'oms',
      scopeLabel: '本客户',
      ownerKey: 'CUSTOMER',
      fetchFields: async () => ({
        end: 'OMS',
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
            applicableEnds: ['OMS'],
            configurableParams: [
              {
                name: 'windowDays',
                label: '统计窗口',
                type: 'INTEGER',
                defaultValue: '7',
                description: '',
              },
            ],
            defaultVisible: true,
            defaultSortOrder: 20,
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
            applicableEnds: ['OMS'],
            configurableParams: [],
            defaultVisible: false,
            defaultSortOrder: 10,
            valueStatus: 'COLLECTED',
          },
        ],
      }),
      fetchConfig: async () => config,
      saveConfig: async (items: DashboardConfigItem[]) => ({ ...config, items }),
      fetchValues: async () => ({
        end: 'OMS',
        scope: 'CUSTOMER',
        warehouseId: null,
        customerId: 11,
        from: '2026-12-08',
        to: '2026-12-14',
        serverTimezone: 'Asia/Shanghai',
        dayAttribution: 'SERVER_DATE',
        values: [],
      }),
    })
    byTestId('oms-dashboard-customize-open').click()
    await settle()
    expect(byTestId('oms-dashboard-customize-dialog')).toBeTruthy()
    await expectLeaveOkAndBack(router)

    byTestId('oms-dashboard-customize-open').click()
    await settle()
    byTestId('oms-dashboard-draft-visible-field_b').click()
    await settle()
    await expectLeaveBlocked(router, 'oms-dashboard-customize-dirty-leave-dialog')

    byTestId('oms-dashboard-customize-save').click()
    await settle()
    await router.push('/other')
    expect(router.currentRoute.value.path).toBe('/other')
  })
})
