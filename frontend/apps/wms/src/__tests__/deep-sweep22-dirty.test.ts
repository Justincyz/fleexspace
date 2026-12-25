/* eslint-disable vue/one-component-per-file -- 测试内多组件装配 */
import { afterEach, describe, expect, it } from 'vitest'
import { defineComponent, h, nextTick, type Component } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { RouterView, createMemoryHistory, createRouter, type Router } from 'vue-router'
import ElementPlus from 'element-plus'
import type { DashboardConfig, DashboardConfigItem } from '@fleex/shared'
import { elementPlusOptions } from '../element-plus'
import DashboardBoard from '../components/DashboardBoard.vue'

/**
 * 深挖二十二轮·WMS 脏离开守卫补接：看板自定义（基线 =
 * openCustomize 归一后 draft：全字段补行/sortOrder 重编/params
 * 默认合并），勾选致脏路由离开弹确认、取消留页、保存后不拦。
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
})

describe('深挖二十二轮·WMS 脏守卫', { timeout: 30000 }, () => {
  it('看板自定义：归一草稿为基线未改不拦，勾选致脏弹确认，保存后离开不拦', async () => {
    const config: DashboardConfig = {
      end: 'WMS',
      ownerKey: 'WAREHOUSE',
      customized: true,
      items: [{ key: 'field_a', visible: true, sortOrder: 99, params: {} }],
    }
    const router = await mountWithRouter(DashboardBoard, {
      prefix: 'wms',
      scopeLabel: '当前仓库',
      ownerKey: 'WAREHOUSE',
      fetchFields: async () => ({
        end: 'WMS',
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
            applicableEnds: ['WMS'],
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
            applicableEnds: ['WMS'],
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
        end: 'WMS',
        scope: 'WAREHOUSE',
        warehouseId: 21,
        customerId: null,
        from: '2026-12-08',
        to: '2026-12-14',
        serverTimezone: 'Asia/Shanghai',
        dayAttribution: 'SERVER_DATE',
        values: [],
      }),
    })
    byTestId('wms-dashboard-customize-open').click()
    await settle()
    expect(byTestId('wms-dashboard-customize-dialog')).toBeTruthy()
    await expectLeaveOkAndBack(router)

    byTestId('wms-dashboard-customize-open').click()
    await settle()
    byTestId('wms-dashboard-draft-visible-field_b').click()
    await settle()
    await expectLeaveBlocked(router, 'wms-dashboard-customize-dirty-leave-dialog')

    byTestId('wms-dashboard-customize-save').click()
    await settle()
    await router.push('/other')
    expect(router.currentRoute.value.path).toBe('/other')
  })
})
