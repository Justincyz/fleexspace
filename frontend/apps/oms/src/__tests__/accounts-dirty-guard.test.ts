/* eslint-disable vue/one-component-per-file -- 测试内多组件装配 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h, nextTick } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { RouterView, createMemoryHistory, createRouter } from 'vue-router'
import ElementPlus from 'element-plus'
import { configureApi, resetApiConfig } from '@fleex/shared'
import { elementPlusOptions } from '../element-plus'
import AccountsView from '../views/AccountsView.vue'
import { seedSession } from './helpers'

/**
 * D-97-01 修复：OMS 子账号 real 新建弹窗接脏守卫——改表单离开弹确认框
 * （oms-accounts-dirty-leave-dialog）、取消留页、未改离开不拦。
 * 此前守卫只接 mock 分支弹窗，real 新建脏离开直接离页（QA97 隔离腿）。
 */

function jsonResponse(body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status: 200,
    headers: { 'Content-Type': 'application/json' },
  })
}

function ok<T>(data: T) {
  return { code: '0', message: 'ok', data }
}

const ADMIN = {
  id: 1,
  account: 'admin01',
  type: 'ADMIN',
  customerId: 11,
  omsRoleId: null,
  email: 'admin@example.com',
  phone: '13800000000',
  enabled: true,
  mustChangePassword: false,
  warehouseScopeAll: true,
  warehouseIds: [],
}

const TREE = {
  tree: 'OMS',
  total: 0,
  level1Count: 0,
  level2Count: 0,
  level3Count: 0,
  nodes: [],
}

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

async function mountWithRouter() {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', component: AccountsView },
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

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
  seedSession({ account: 'admin01' })
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: string) => {
      const url = String(input)
      if (url.includes('/api/oms/permissions/tree')) return jsonResponse(ok(TREE))
      if (url.endsWith('/api/oms/accounts') || url.includes('/api/oms/accounts?')) {
        return jsonResponse(ok([ADMIN]))
      }
      return jsonResponse(ok([]))
    }),
  )
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMS 子账号 real 新建弹窗脏守卫（D-97-01）', () => {
  it('改表单离开弹确认框，取消留页；未改离开不拦', async () => {
    const { router } = await mountWithRouter()
    byTestId('oms-accounts-real-create').click()
    await settle()
    expect(byTestId('oms-accounts-create-dialog')).toBeTruthy()

    // 未改离开不拦
    await router.push('/other')
    expect(router.currentRoute.value.path).toBe('/other')
    await router.push('/')
    await settle()

    // 改邮箱致脏后离开应弹确认框
    byTestId('oms-accounts-real-create').click()
    await settle()
    const host = byTestId('oms-accounts-create-email-input')
    const input = (
      host.tagName === 'INPUT' ? host : host.querySelector('input')
    ) as HTMLInputElement
    input.value = 'dirty@example.com'
    input.dispatchEvent(new Event('input', { bubbles: true }))
    await settle()

    const nav = router.push('/other').catch(() => undefined)
    await settle()
    expect(byTestId('oms-accounts-dirty-leave-dialog')).toBeTruthy()
    expect(router.currentRoute.value.path).toBe('/')

    // 取消留页
    byTestId('oms-accounts-dirty-leave-dialog-cancel').click()
    await nav
    await settle()
    expect(router.currentRoute.value.path).toBe('/')
  })
})
