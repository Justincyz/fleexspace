/* eslint-disable vue/one-component-per-file -- 测试内多组件装配 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h, nextTick } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { RouterView, createMemoryHistory, createRouter } from 'vue-router'
import ElementPlus from 'element-plus'
import { configureApi, resetApiConfig } from '@fleex/shared'
import { elementPlusOptions } from '../element-plus'
import EmployeesView from '../views/EmployeesView.vue'
import { seedSession } from './helpers'

/**
 * D-97-01 修复：OMP 员工 real 新建弹窗接脏守卫——改表单离开弹确认框
 * （omp-employees-dirty-leave-dialog）、取消留页、未改离开不拦。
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
      { path: '/', component: EmployeesView },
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
  seedSession({
    profile: {
      account: 'omp-admin',
      displayName: '运营管理员',
      email: '',
      phone: '',
      roleName: '管理员',
      accountType: 'employee',
    },
  })
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: string) => {
      const url = new URL(String(input))
      if (url.pathname === '/api/omp/employees') {
        return jsonResponse(ok({ items: [], total: 0, page: 0, size: 20 }))
      }
      if (url.pathname === '/api/omp/employees/responsibility-fallback') {
        return jsonResponse(ok({ employeeId: null, account: null, name: null }))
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

describe('OMP 员工 real 新建弹窗脏守卫（D-97-01）', () => {
  it('改表单离开弹确认框，取消留页；未改离开不拦', async () => {
    const { router } = await mountWithRouter()
    byTestId('omp-employees-real-create').click()
    await settle()
    expect(byTestId('omp-employees-real-create-dialog')).toBeTruthy()

    // 未改离开不拦
    await router.push('/other')
    expect(router.currentRoute.value.path).toBe('/other')
    await router.push('/')
    await settle()

    // 改姓名致脏后离开应弹确认框
    byTestId('omp-employees-real-create').click()
    await settle()
    const host = byTestId('omp-employees-real-create-name-input')
    const input = (
      host.tagName === 'INPUT' ? host : host.querySelector('input')
    ) as HTMLInputElement
    input.value = '脏员工'
    input.dispatchEvent(new Event('input', { bubbles: true }))
    await settle()

    const nav = router.push('/other').catch(() => undefined)
    await settle()
    expect(byTestId('omp-employees-dirty-leave-dialog')).toBeTruthy()
    expect(router.currentRoute.value.path).toBe('/')

    // 取消留页
    byTestId('omp-employees-dirty-leave-dialog-cancel').click()
    await nav
    await settle()
    expect(router.currentRoute.value.path).toBe('/')
  })
})
