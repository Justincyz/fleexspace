import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { elementPlusOptions } from '../element-plus'
import { defineComponent, nextTick } from 'vue'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import {
  clearAuthToken,
  configureApi,
  consumeSessionInvalidNotice,
  getApiClient,
  getAuthToken,
  resetApiConfig,
  setSessionInvalidHandler,
} from '@fleex/shared'
import LoginView from '../views/LoginView.vue'
import { clearSession, session } from '../session'

/**
 * 安全轮 · WMS real 模式登录与令牌接线（客户端边界打桩契约形状响应）：
 * - 登录成功：令牌以 end=wms 落存储、随后调 /auth/me + /auth/menus 双下发以 WMS 维
 *   装配会话（权限集与可见仓按 WMS 维、菜单树以 /menus 下发为准、与 OMP 维不串）、
 *   跳首页；其后业务请求带 Authorization、停发 X-Tenant-Id；
 * - 菜单装配失败降级：/menus 回 500 → 清令牌 + 错误原文落登录页错误区、不回落本地菜单；
 * - 无该端角色权限 FORBIDDEN：错误码 + 后端文案原文落页内错误区，不落令牌。
 */

const Blank = defineComponent({ template: '<div>首页占位</div>' })

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function ok<T>(data: T) {
  return { code: '0', message: 'ok', data }
}

/** /auth/menus 下发节点（契约 MenuNodeView 形状） */
function menuNode(partial: Record<string, unknown> & { code: string; title: string }) {
  return {
    path: null,
    placement: null,
    locked: false,
    catalogCode: null,
    sortOrder: 0,
    children: [],
    ...partial,
  }
}

/** 权限集 ['WMS-1.1','WMS-1.2'] 的后端过滤下发：入库组仅剩收货/上架 */
function menusForReceivingPutaway() {
  return {
    end: 'WMS',
    menus: [
      menuNode({
        code: 'wms.inbound',
        title: '入库',
        catalogCode: 'WMS-1',
        children: [
          menuNode({
            code: 'wms.inbound.receiving',
            title: '预到货通知单',
            path: '/inbound/receiving',
            catalogCode: 'WMS-1.1',
          }),
          menuNode({
            code: 'wms.inbound.putaway',
            title: '上架',
            path: '/inbound/putaway',
            catalogCode: 'WMS-1.2',
          }),
        ],
      }),
    ],
    pageEntries: [],
  }
}

type Handler = (url: string, init?: RequestInit) => Response

function stubFetch(handler: Handler) {
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => handler(input, init))
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

async function mountLogin(): Promise<{ wrapper: VueWrapper; router: Router }> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/login', component: LoginView },
      { path: '/home', component: Blank },
    ],
  })
  const wrapper = mount(LoginView, {
    global: { plugins: [[ElementPlus, elementPlusOptions], router] },
    attachTo: document.body,
  })
  await router.push('/login')
  await router.isReady()
  await settle()
  return { wrapper, router }
}

async function fillAndSubmit(wrapper: VueWrapper, username: string, password: string) {
  await wrapper.find('[data-testid="wms-login-username-input"]').setValue(username)
  await wrapper.find('[data-testid="wms-login-password-input"]').setValue(password)
  await wrapper.find('[data-testid="wms-login-submit"]').trigger('click')
  await settle()
}

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
  clearAuthToken()
  setSessionInvalidHandler(null)
  clearSession()
})

afterEach(() => {
  resetApiConfig()
  clearAuthToken()
  setSessionInvalidHandler(null)
  clearSession()
  consumeSessionInvalidNotice()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('WMS 安全轮 · real 模式登录', { timeout: 30000 }, () => {
  it('登录成功：令牌落存储、/me + /menus 按 WMS 维双下发装配、跳首页；其后业务请求带 Authorization 且停发 X-Tenant-Id', async () => {
    const fetchMock = stubFetch((url) => {
      if (url === 'http://api.test/api/wms/auth/login')
        return jsonResponse(
          ok({
            token: 'tok-wms-login',
            expiresAt: '2026-12-08T00:00:00Z',
            account: 'musetestwms',
            end: 'WMS',
          }),
        )
      if (url === 'http://api.test/api/wms/auth/me')
        return jsonResponse(
          ok({
            end: 'WMS',
            account: 'musetestwms',
            name: '仓库员工',
            roleId: 2,
            roleName: '仓库角色',
            permissions: ['WMS-1.1', 'WMS-1.2'],
            warehouses: [
              { id: 1, code: 'MUSEZIYING', name: '自营仓', timezone: 'America/Los_Angeles' },
            ],
            customers: [{ id: 11, code: '5PAE001', name: '客户一' }],
          }),
        )
      if (url === 'http://api.test/api/wms/auth/menus')
        return jsonResponse(ok(menusForReceivingPutaway()))
      if (url.startsWith('http://api.test/api/wms/inbound-orders')) return jsonResponse(ok([]))
      throw new Error(`未预期的请求: ${url}`)
    })
    const { wrapper, router } = await mountLogin()
    await fillAndSubmit(wrapper, 'musetestwms', 'secret')
    expect(getAuthToken()).toMatchObject({
      token: 'tok-wms-login',
      account: 'musetestwms',
      end: 'wms',
    })
    expect(session.result?.profile.account).toBe('musetestwms')
    expect(session.result?.profile.displayName).toBe('仓库员工')
    expect(session.result?.warehouses.map((w) => w.code)).toEqual(['MUSEZIYING'])
    // 菜单以 /menus 的 WMS 维下发为准：只授予预到货通知单/上架时入库组仅剩收货/上架
    const menuCodes = session.result?.menus.map((m) => m.code) ?? []
    expect(menuCodes).toEqual(['wms.inbound'])
    expect(session.result?.menus[0]?.children?.map((c) => c.code)).toEqual([
      'wms.inbound.receiving',
      'wms.inbound.putaway',
    ])
    expect(router.currentRoute.value.path).toBe('/home')
    await getApiClient().get('/api/wms/inbound-orders', { warehouseId: 1 })
    const listCall = fetchMock.mock.calls.find(([url]) => url.includes('/inbound-orders'))!
    const headers = listCall[1]?.headers as Record<string, string>
    expect(headers['Authorization']).toBe('Bearer tok-wms-login')
    expect(headers['X-Tenant-Id']).toBeUndefined()
  })

  it('登录装配失败：/menus 回 500 → 清令牌、错误原文落登录页错误区、不装配会话、不回落本地菜单', async () => {
    stubFetch((url) => {
      if (url === 'http://api.test/api/wms/auth/login')
        return jsonResponse(
          ok({
            token: 'tok-wms-login',
            expiresAt: '2026-12-08T00:00:00Z',
            account: 'musetestwms',
            end: 'WMS',
          }),
        )
      if (url === 'http://api.test/api/wms/auth/me')
        return jsonResponse(
          ok({
            end: 'WMS',
            account: 'musetestwms',
            name: '仓库员工',
            roleId: 2,
            roleName: '仓库角色',
            permissions: ['WMS-1.1'],
            warehouses: [
              { id: 1, code: 'MUSEZIYING', name: '自营仓', timezone: 'America/Los_Angeles' },
            ],
            customers: [],
          }),
        )
      if (url === 'http://api.test/api/wms/auth/menus')
        return jsonResponse({ code: 'INTERNAL', message: '菜单服务不可用', data: null }, 500)
      throw new Error(`未预期的请求: ${url}`)
    })
    const { wrapper, router } = await mountLogin()
    await fillAndSubmit(wrapper, 'musetestwms', 'secret')
    const errorBox = wrapper.find('[data-testid="wms-login-error"]')
    expect(errorBox.exists()).toBe(true)
    expect(errorBox.text()).toContain('菜单服务不可用')
    expect(errorBox.text()).toContain('INTERNAL')
    expect(getAuthToken()).toBeNull()
    expect(session.result).toBeNull()
    expect(router.currentRoute.value.path).toBe('/login')
  })

  it('FORBIDDEN（无 WMS 端角色权限）：错误码与后端文案落页内错误区，不落令牌', async () => {
    stubFetch(() =>
      jsonResponse({ code: 'FORBIDDEN', message: '当前账号无 WMS 端权限', data: null }, 403),
    )
    const { wrapper, router } = await mountLogin()
    await fillAndSubmit(wrapper, 'omp-only', 'secret')
    const errorBox = wrapper.find('[data-testid="wms-login-error"]')
    expect(errorBox.exists()).toBe(true)
    expect(errorBox.text()).toContain('当前账号无 WMS 端权限')
    expect(errorBox.text()).toContain('FORBIDDEN')
    expect(getAuthToken()).toBeNull()
    expect(session.result).toBeNull()
    expect(router.currentRoute.value.path).toBe('/login')
  })
})
