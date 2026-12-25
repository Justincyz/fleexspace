/* eslint-disable vue/one-component-per-file -- 测试内多组件装配 */
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { defineComponent, h, nextTick, type Component } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { RouterView, createMemoryHistory, createRouter, type Router } from 'vue-router'
import ElementPlus from 'element-plus'
import type { DashboardConfig, DashboardConfigItem } from '@fleex/shared'
import { elementPlusOptions } from '../element-plus'
import DashboardBoard from '../components/DashboardBoard.vue'
import IntegrationView from '../views/IntegrationView.vue'
import PricingView from '../views/PricingView.vue'
import { seedSession } from './helpers'

/**
 * 深挖二十二轮·OMP 脏离开守卫补接：定价费用项编辑（渠道两 ref 入快照、
 * 派生 tiers 排除）、集成登记两弹窗（warehouseIds 排序快照、两条独立
 * 守卫）、看板自定义（基线 = openCustomize 归一后 draft）。
 * 仿 employees-dirty-guard：改表单路由离开弹确认、取消留页、未改不拦。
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
/** 未改离开不拦，离开后返回原页（组件重挂） */
async function expectLeaveOkAndBack(router: Router) {
  await router.push('/other')
  expect(router.currentRoute.value.path).toBe('/other')
  await router.push('/')
  await settle()
  await new Promise((resolve) => setTimeout(resolve, 350))
  await settle()
  expect(router.currentRoute.value.path).toBe('/')
}
/** 脏离开弹确认框，取消留页 */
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
async function clickTab(label: string) {
  const tab = [...document.body.querySelectorAll<HTMLElement>('.el-tabs__item')].find(
    (el) => el.textContent?.trim() === label,
  )
  if (!tab) throw new Error(`未找到页签：${label}`)
  tab.click()
  await settle()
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

describe('深挖二十二轮·OMP 脏守卫', { timeout: 30000 }, () => {
  it('定价费用项编辑：未改不拦，改名/切渠道致脏弹确认取消留页', async () => {
    const router = await mountWithRouter(PricingView, { tab: 'fees' })
    byTestId('omp-pricing-fee-create').click()
    await settle()
    expect(byTestId('omp-pricing-fee-dialog')).toBeTruthy()
    await expectLeaveOkAndBack(router)

    byTestId('omp-pricing-fee-create').click()
    await settle()
    setInput('omp-pricing-fee-name-input', '脏费用项')
    await settle()
    await expectLeaveBlocked(router, 'omp-pricing-fee-dirty-leave-dialog')

    // 名称改回原值后仅切「全部渠道」开关（渠道 ref 入快照）仍致脏
    setInput('omp-pricing-fee-name-input', '')
    await settle()
    byTestId('omp-pricing-fee-all-channels-checkbox').click()
    await settle()
    await expectLeaveBlocked(router, 'omp-pricing-fee-dirty-leave-dialog')
  })

  it('集成登记连接：未改不拦，改来源系统致脏弹确认取消留页', async () => {
    const router = await mountWithRouter(IntegrationView)
    byTestId('omp-integration-connection-create').click()
    await settle()
    expect(byTestId('omp-integration-create-dialog')).toBeTruthy()
    await expectLeaveOkAndBack(router)

    byTestId('omp-integration-connection-create').click()
    await settle()
    setInput('omp-integration-create-source-input', 'DIRTY-ERP')
    await settle()
    await expectLeaveBlocked(router, 'omp-integration-create-dirty-leave-dialog')
  })

  it('登记平台连接：未改不拦，改店铺编码致脏弹确认取消留页', async () => {
    const router = await mountWithRouter(IntegrationView)
    await clickTab('平台连接')
    byTestId('omp-platform-create').click()
    await settle()
    expect(byTestId('omp-platform-create-dialog')).toBeTruthy()
    await expectLeaveOkAndBack(router)

    await clickTab('平台连接')
    byTestId('omp-platform-create').click()
    await settle()
    setInput('omp-platform-create-shop-input', 'dirty-shop')
    await settle()
    await expectLeaveBlocked(router, 'omp-platform-create-dirty-leave-dialog')
  })

  it('看板自定义：归一草稿为基线未改不拦，勾选致脏弹确认，保存后离开不拦', async () => {
    // 配置仅含 field_a（sortOrder 99、params 缺省），目录另有 field_b：
    // openCustomize 补行/重编 sortOrder/合并 params 默认后才是基线
    const config: DashboardConfig = {
      end: 'OMP',
      ownerKey: 'TENANT',
      customized: true,
      items: [{ key: 'field_a', visible: true, sortOrder: 99, params: {} }],
    }
    const router = await mountWithRouter(DashboardBoard, {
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
            applicableEnds: ['OMP'],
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
    byTestId('omp-dashboard-customize-open').click()
    await settle()
    expect(byTestId('omp-dashboard-customize-dialog')).toBeTruthy()
    await expectLeaveOkAndBack(router)

    byTestId('omp-dashboard-customize-open').click()
    await settle()
    byTestId('omp-dashboard-draft-visible-field_b').click()
    await settle()
    await expectLeaveBlocked(router, 'omp-dashboard-customize-dirty-leave-dialog')

    byTestId('omp-dashboard-customize-save').click()
    await settle()
    await router.push('/other')
    expect(router.currentRoute.value.path).toBe('/other')
  })
})
