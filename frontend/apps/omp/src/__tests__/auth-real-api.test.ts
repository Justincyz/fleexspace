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
  getAuthToken,
  resetApiConfig,
  setAuthToken,
  setSessionInvalidHandler,
} from '@fleex/shared'
import LoginView from '../views/LoginView.vue'
import WarningMessagesView from '../views/WarningMessagesView.vue'
import { clearSession, session } from '../session'
import { mountPage, seedSession } from './helpers'

/**
 * 安全轮 · OMP real 模式登录与令牌接线（客户端边界打桩契约形状响应）：
 * - 登录成功：令牌落存储、随后调 /auth/me + /auth/menus 双下发装配会话（菜单树与
 *   页内入口键以 /menus 下发为准、profile/仓库/客户清单用 /me 字段）、跳首页；
 *   登录请求仍带 X-Tenant-Id 定位；
 * - 刷新恢复会话：restore 后双回读重装配，菜单与清单以最新下发为准；
 * - 菜单装配失败降级：登录时 /menus 失败 → 清令牌 + 错误原文落登录页错误区、
 *   不回落本地菜单；刷新时 /menus 失败 → 保留恢复会话 + 失败原文落
 *   session.menuError（壳层错误提示）、不静默；
 * - 登录失败：AUTH_FAILED / ACCOUNT_DISABLED 的错误码 + 后端文案原文落页内错误区，不落令牌；
 * - 业务请求 401 SESSION_INVALID：API 层清令牌 + 回调处置钩子 + 置提示标记，
 *   登录页据标记呈现「会话已失效，请重新登录」。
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

/** /auth/menus 下发节点（契约 MenuNodeView 形状，缺省字段与后端序列化口径一致） */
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

/** 权限集 ['OMP-1.1'] 的后端过滤下发（后端 §58/AuthMenusTest 钉口径）：客户列表 + 无目录对应节点的序列号管理 */
function menusForCustomerList() {
  return {
    end: 'OMP',
    menus: [
      menuNode({
        code: 'omp.customer',
        title: '客户管理',
        catalogCode: 'OMP-1',
        children: [
          menuNode({
            code: 'omp.customer.list',
            title: '客户列表',
            path: '/customer/list',
            catalogCode: 'OMP-1.1',
          }),
        ],
      }),
      menuNode({
        code: 'omp.product',
        title: '产品管理',
        catalogCode: 'OMP-2',
        children: [
          menuNode({
            code: 'omp.product.serial-numbers',
            title: '序列号管理',
            path: '/product/serial-numbers',
            locked: true,
          }),
        ],
      }),
    ],
    pageEntries: [
      { code: 'omp.tools.audit-logs', catalogCode: 'OMP-11.1', visible: false },
      { code: 'omp.system.warning-messages', catalogCode: 'OMP-7.8', visible: false },
      { code: 'omp.tools.source-platforms', catalogCode: 'OMP-7.6', visible: false },
    ],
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
  await wrapper.find('[data-testid="omp-login-username-input"]').setValue(username)
  await wrapper.find('[data-testid="omp-login-password-input"]').setValue(password)
  await wrapper.find('[data-testid="omp-login-submit"]').trigger('click')
  await settle()
}

function seed() {
  seedSession({
    profile: {
      account: 'tester',
      displayName: '测试用户',
      email: 'tester@example.com',
      phone: '13000000000',
      roleName: '超级管理员',
      accountType: 'employee',
    },
  })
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

describe('OMP 安全轮 · real 模式登录', { timeout: 30000 }, () => {
  it('登录成功：令牌落存储、/me + /menus 双下发装配（菜单与入口键以下发为准）、跳首页', async () => {
    const fetchMock = stubFetch((url) => {
      if (url === 'http://api.test/api/omp/auth/login')
        return jsonResponse(
          ok({
            token: 'tok-omp-login',
            expiresAt: '2026-12-08T00:00:00Z',
            account: 'admin',
            end: 'OMP',
          }),
        )
      if (url === 'http://api.test/api/omp/auth/me')
        return jsonResponse(
          ok({
            end: 'OMP',
            account: 'admin',
            name: '平台管理员',
            roleId: 1,
            roleName: '运营角色',
            permissions: ['OMP-1.1'],
            warehouses: [{ id: 1, code: 'WH01', name: '一仓', timezone: 'America/Los_Angeles' }],
            customers: [{ id: 11, code: '5PAE001', name: '客户一' }],
          }),
        )
      if (url === 'http://api.test/api/omp/auth/menus')
        return jsonResponse(ok(menusForCustomerList()))
      throw new Error(`未预期的请求: ${url}`)
    })
    const { wrapper, router } = await mountLogin()
    await fillAndSubmit(wrapper, 'admin', 'secret')
    expect(getAuthToken()).toMatchObject({ token: 'tok-omp-login', account: 'admin', end: 'omp' })
    expect(session.result?.profile.account).toBe('admin')
    expect(session.result?.profile.displayName).toBe('平台管理员')
    expect(session.result?.profile.roleName).toBe('运营角色')
    expect(session.result?.token).toBe('tok-omp-login')
    expect(session.result?.warehouses.map((w) => w.code)).toEqual(['WH01'])
    expect(session.result?.customers.map((c) => c.code)).toEqual(['5PAE001'])
    // 菜单以 /menus 下发为准：只授予客户列表（OMP-1.1）的过滤结果，财务/首页等不出现
    const menuCodes = session.result?.menus.map((m) => m.code) ?? []
    expect(menuCodes).toContain('omp.customer')
    expect(menuCodes).not.toContain('omp.dashboard')
    expect(menuCodes).not.toContain('omp.finance')
    expect(
      session.result?.menus.find((m) => m.code === 'omp.customer')?.children?.map((c) => c.code),
    ).toEqual(['omp.customer.list'])
    // 页内入口键可见性随下发携带（OMP-1.1 口径下 3 键均不可见，与后端 AuthMenusTest 钉口径一致）
    expect(session.result?.pageEntries).toEqual([
      { code: 'omp.tools.audit-logs', catalogCode: 'OMP-11.1', visible: false },
      { code: 'omp.system.warning-messages', catalogCode: 'OMP-7.8', visible: false },
      { code: 'omp.tools.source-platforms', catalogCode: 'OMP-7.6', visible: false },
    ])
    expect(router.currentRoute.value.path).toBe('/home')
    const loginCall = fetchMock.mock.calls[0]!
    const headers = loginCall[1]?.headers as Record<string, string>
    expect(headers['X-Tenant-Id']).toBe('7')
    expect(headers['Authorization']).toBeUndefined()
    expect(JSON.parse(loginCall[1]?.body as string)).toEqual({
      account: 'admin',
      password: 'secret',
    })
    // /me 请求以令牌为身份（带 Authorization、停发 X-Tenant-Id）
    const meCall = fetchMock.mock.calls.find(([url]) => url.endsWith('/auth/me'))!
    const meHeaders = meCall[1]?.headers as Record<string, string>
    expect(meHeaders['Authorization']).toBe('Bearer tok-omp-login')
    expect(meHeaders['X-Tenant-Id']).toBeUndefined()
    // /menus 请求同样以令牌为身份
    const menusCall = fetchMock.mock.calls.find(([url]) => url.endsWith('/auth/menus'))!
    expect((menusCall[1]?.headers as Record<string, string>)['Authorization']).toBe(
      'Bearer tok-omp-login',
    )
  })

  it('登录装配失败：/menus 回 500 → 清令牌、错误原文落登录页错误区、不装配会话、不回落本地菜单', async () => {
    stubFetch((url) => {
      if (url === 'http://api.test/api/omp/auth/login')
        return jsonResponse(
          ok({
            token: 'tok-omp-login',
            expiresAt: '2026-12-08T00:00:00Z',
            account: 'admin',
            end: 'OMP',
          }),
        )
      if (url === 'http://api.test/api/omp/auth/me')
        return jsonResponse(
          ok({
            end: 'OMP',
            account: 'admin',
            name: '平台管理员',
            roleId: 1,
            roleName: '运营角色',
            permissions: ['OMP-1.1'],
            warehouses: [{ id: 1, code: 'WH01', name: '一仓', timezone: 'America/Los_Angeles' }],
            customers: [{ id: 11, code: '5PAE001', name: '客户一' }],
          }),
        )
      if (url === 'http://api.test/api/omp/auth/menus')
        return jsonResponse({ code: 'INTERNAL', message: '菜单服务不可用', data: null }, 500)
      throw new Error(`未预期的请求: ${url}`)
    })
    const { wrapper, router } = await mountLogin()
    await fillAndSubmit(wrapper, 'admin', 'secret')
    const errorBox = wrapper.find('[data-testid="omp-login-error"]')
    expect(errorBox.exists()).toBe(true)
    expect(errorBox.text()).toContain('菜单服务不可用')
    expect(errorBox.text()).toContain('INTERNAL')
    expect(getAuthToken()).toBeNull()
    expect(session.result).toBeNull()
    expect(router.currentRoute.value.path).toBe('/login')
  })

  it('刷新恢复会话：restore 后双回读重装配，菜单与清单以最新下发为准、当前仓保留', async () => {
    const { refreshSessionFromServer, restoreSession, saveSession } = await import('../session')
    // 模拟刷新前已落盘的会话（菜单为旧装配全量、当前仓 WH01）
    saveSession({
      token: 'tok-omp-login',
      profile: {
        account: 'admin',
        displayName: '旧装配',
        email: '',
        phone: '',
        roleName: '',
        accountType: 'employee',
      },
      permissions: [],
      menus: [],
      pageEntries: [],
      warehouses: [
        { code: 'WH01', name: '一仓', timeZone: '', currency: '' },
        { code: 'WH02', name: '二仓', timeZone: '', currency: '' },
      ],
      customers: [],
    })
    setAuthToken({ token: 'tok-omp-login', expiresAt: null, account: 'admin', end: 'omp' })
    stubFetch((url) => {
      if (url === 'http://api.test/api/omp/auth/me')
        return jsonResponse(
          ok({
            end: 'OMP',
            account: 'admin',
            name: '平台管理员',
            roleId: 1,
            roleName: '运营角色',
            permissions: ['OMP-15'],
            warehouses: [
              { id: 2, code: 'WH02', name: '二仓' },
              { id: 1, code: 'WH01', name: '一仓' },
            ],
            customers: [{ id: 11, code: '5PAE001', name: '客户一' }],
          }),
        )
      if (url === 'http://api.test/api/omp/auth/menus')
        return jsonResponse(
          ok({
            end: 'OMP',
            menus: [
              menuNode({
                code: 'omp.dashboard',
                title: '首页',
                path: '/home',
                catalogCode: 'OMP-15',
              }),
            ],
            pageEntries: [
              { code: 'omp.tools.audit-logs', catalogCode: 'OMP-11.1', visible: false },
              { code: 'omp.system.warning-messages', catalogCode: 'OMP-7.8', visible: false },
              { code: 'omp.tools.source-platforms', catalogCode: 'OMP-7.6', visible: false },
            ],
          }),
        )
      throw new Error(`未预期的请求: ${url}`)
    })
    restoreSession()
    await refreshSessionFromServer()
    expect(session.result?.profile.displayName).toBe('平台管理员')
    // 最新下发只授予首页（OMP-15）：菜单重装配后客户管理消失
    const menuCodes = session.result?.menus.map((m) => m.code) ?? []
    expect(menuCodes).toContain('omp.dashboard')
    expect(menuCodes).not.toContain('omp.customer')
    // 当前仓 WH01 仍在下发清单内 → 保留；客户清单以下发为准；重装配成功清错误提示
    expect(session.currentWarehouseCode).toBe('WH01')
    expect(session.result?.customers.map((c) => c.code)).toEqual(['5PAE001'])
    expect(session.menuError).toBe('')
  })

  it('刷新装配失败：/menus 回 500 → 保留恢复会话（菜单不变、不回落本地全量）、失败原文落 menuError', async () => {
    const { refreshSessionFromServer, restoreSession, saveSession } = await import('../session')
    saveSession({
      token: 'tok-omp-login',
      profile: {
        account: 'admin',
        displayName: '旧装配',
        email: '',
        phone: '',
        roleName: '',
        accountType: 'employee',
      },
      permissions: ['OMP-1.1'],
      menus: [{ code: 'omp.customer', title: '客户管理' }],
      pageEntries: [],
      warehouses: [{ code: 'WH01', name: '一仓', timeZone: '', currency: '' }],
      customers: [],
    })
    setAuthToken({ token: 'tok-omp-login', expiresAt: null, account: 'admin', end: 'omp' })
    stubFetch((url) => {
      if (url === 'http://api.test/api/omp/auth/me')
        return jsonResponse(
          ok({
            end: 'OMP',
            account: 'admin',
            name: '平台管理员',
            roleId: 1,
            roleName: '运营角色',
            permissions: ['OMP-15'],
            warehouses: [{ id: 1, code: 'WH01', name: '一仓', timezone: 'America/Los_Angeles' }],
            customers: [],
          }),
        )
      if (url === 'http://api.test/api/omp/auth/menus')
        return jsonResponse({ code: 'INTERNAL', message: '菜单服务不可用', data: null }, 500)
      throw new Error(`未预期的请求: ${url}`)
    })
    restoreSession()
    await refreshSessionFromServer()
    // 恢复会话原样保留：profile 仍为旧装配、菜单仍为旧装配的一棵（非本地全量树）
    expect(session.result?.profile.displayName).toBe('旧装配')
    expect(session.result?.menus.map((m) => m.code)).toEqual(['omp.customer'])
    // 失败原文（含错误码）落壳层错误状态，不静默
    expect(session.menuError).toContain('菜单服务不可用')
    expect(session.menuError).toContain('INTERNAL')
  })

  it('AUTH_FAILED：错误码与后端文案落页内错误区，不落令牌、不跳页', async () => {
    stubFetch(() =>
      jsonResponse({ code: 'AUTH_FAILED', message: '账号或密码错误', data: null }, 401),
    )
    const { wrapper, router } = await mountLogin()
    await fillAndSubmit(wrapper, 'admin', 'wrong')
    const errorBox = wrapper.find('[data-testid="omp-login-error"]')
    expect(errorBox.exists()).toBe(true)
    expect(errorBox.text()).toContain('账号或密码错误')
    expect(errorBox.text()).toContain('AUTH_FAILED')
    expect(getAuthToken()).toBeNull()
    expect(session.result).toBeNull()
    expect(router.currentRoute.value.path).toBe('/login')
  })

  it('ACCOUNT_DISABLED：停用文案原文呈现（不跳登录页口径外），不落令牌', async () => {
    stubFetch(() =>
      jsonResponse(
        { code: 'ACCOUNT_DISABLED', message: '账号已经被停用，请联系WMS管理员', data: null },
        403,
      ),
    )
    const { wrapper, router } = await mountLogin()
    await fillAndSubmit(wrapper, 'disabled-emp', 'secret')
    const errorBox = wrapper.find('[data-testid="omp-login-error"]')
    expect(errorBox.exists()).toBe(true)
    expect(errorBox.text()).toContain('账号已经被停用，请联系WMS管理员')
    expect(errorBox.text()).toContain('ACCOUNT_DISABLED')
    expect(getAuthToken()).toBeNull()
    expect(router.currentRoute.value.path).toBe('/login')
  })

  it('业务请求 401 SESSION_INVALID：清令牌 + 回调处置钩子 + 登录页呈现会话失效提示', async () => {
    seed()
    setAuthToken({ token: 'tok-expired', expiresAt: null, account: 'tester', end: 'omp' })
    const handler = vi.fn()
    setSessionInvalidHandler(handler)
    stubFetch((url) => {
      if (url.startsWith('http://api.test/api/omp/warnings'))
        return jsonResponse(
          { code: 'SESSION_INVALID', message: '会话已失效，请重新登录', data: null },
          401,
        )
      if (url.startsWith('http://api.test/api/omp/customers')) return jsonResponse(ok([]))
      throw new Error(`未预期的请求: ${url}`)
    })
    await mountPage(WarningMessagesView)
    await settle()
    expect(handler).toHaveBeenCalledTimes(1)
    expect(getAuthToken()).toBeNull()
    // 提示标记已被 API 层置位：登录页挂载即呈现（消费一次）
    const { wrapper } = await mountLogin()
    const notice = wrapper.find('[data-testid="omp-login-session-invalid"]')
    expect(notice.exists()).toBe(true)
    expect(notice.text()).toContain('会话已失效，请重新登录')
    expect(consumeSessionInvalidNotice()).toBe(false)
  })

  it('real 模式未持令牌时路由口径不算登录（isLoggedIn 严格口径经会话函数验证）', async () => {
    seed()
    const { isLoggedIn } = await import('../session')
    expect(isLoggedIn()).toBe(false)
    setAuthToken({ token: 'tok-x', expiresAt: null, account: 'tester', end: 'omp' })
    expect(isLoggedIn()).toBe(true)
  })
})
