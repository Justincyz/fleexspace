import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { elementPlusOptions } from '../element-plus'
import { defineComponent, nextTick } from 'vue'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import {
  clearAuthToken,
  clearDeviceId,
  configureApi,
  consumeSessionInvalidNotice,
  getApiClient,
  getAuthToken,
  listOmsOutboundOrders,
  resetApiConfig,
  setSessionInvalidHandler,
} from '@fleex/shared'
import LoginView from '../views/LoginView.vue'
import { clearSession, session } from '../session'

/**
 * 安全轮 · OMS real 模式多阶段登录与会话装配（客户端边界打桩契约形状响应）：
 * - /login 已收敛为 StageView 同形：SUCCESS 带令牌 → 调 /auth/me + /auth/menus 双下发
 *   装配（客户/权限/仓库用 /me、菜单树以 /menus 下发为准，管理员全量亦由后端直通）
 *   进首页；菜单装配失败 → 清令牌 + 错误原文回凭据阶段呈现、不回落本地菜单；
 *   登录请求带 deviceId（前端生成、会话级保持）；
 * - MUST_CHANGE_PASSWORD → 改密阶段（弱密 PASSWORD_POLICY_VIOLATION 原文呈现、留在
 *   本阶段）→ 改密成功按设备信任回 VERIFICATION_REQUIRED → 验证阶段呈现掩码目标，
 *   错码 VERIFICATION_FAILED 原文呈现、可重输、阶段间不落令牌 → 对码 SUCCESS 落令牌；
 * - VERIFICATION_REQUIRED 可由 /login 直接进入；停用 ACCOUNT_DISABLED 文案原文呈现；
 * - 登录后业务请求：Authorization 携带令牌，account 参数按令牌账号归一。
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

function stage(partial: Record<string, unknown>) {
  return ok({
    stage: 'SUCCESS',
    account: 'devcust',
    token: null,
    challengeId: null,
    channel: null,
    targetMasked: null,
    ...partial,
  })
}

const ADMIN_ME = {
  account: 'devcust',
  type: 'ADMIN',
  email: 'dev@example.com',
  phone: '13800000000',
  roleId: null,
  roleName: null,
  permissions: [],
  customer: { id: 11, code: '5PAE001', name: 'MUSETEST客户', status: 'ENABLED' },
  warehouses: [{ id: 1, code: 'MUSEZIYING', name: '自营仓', timezone: 'America/Los_Angeles' }],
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

/** 管理员全量菜单的后端直通下发（节选形状） */
const ADMIN_MENUS = {
  end: 'OMS',
  menus: [
    menuNode({ code: 'oms.home', title: '首页', path: '/home' }),
    menuNode({
      code: 'oms.inventory',
      title: '库存',
      children: [
        menuNode({
          code: 'oms.inventory.products',
          title: '产品库存',
          path: '/inventory/products',
          catalogCode: 'OMS-2.4',
        }),
      ],
    }),
  ],
  pageEntries: [],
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
  await wrapper.find('[data-testid="oms-login-username-input"]').setValue(username)
  await wrapper.find('[data-testid="oms-login-password-input"]').setValue(password)
  await wrapper.find('[data-testid="oms-login-submit"]').trigger('click')
  await settle()
}

async function fillNewPasswordAndSubmit(wrapper: VueWrapper, newPassword: string) {
  await wrapper.find('[data-testid="oms-login-new-password-input"]').setValue(newPassword)
  await wrapper.find('[data-testid="oms-login-change-password-submit"]').trigger('click')
  await settle()
}

async function fillCodeAndSubmit(wrapper: VueWrapper, code: string) {
  await wrapper.find('[data-testid="oms-login-verify-code-input"]').setValue(code)
  await wrapper.find('[data-testid="oms-login-verify-submit"]').trigger('click')
  await settle()
}

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
  clearAuthToken()
  clearDeviceId()
  setSessionInvalidHandler(null)
  clearSession()
})

afterEach(() => {
  resetApiConfig()
  clearAuthToken()
  clearDeviceId()
  setSessionInvalidHandler(null)
  clearSession()
  consumeSessionInvalidNotice()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMS 安全轮 · real 模式多阶段登录', { timeout: 30000 }, () => {
  it('SUCCESS 直达：令牌落存储、/me + /menus 双下发装配（客户代码取 customer.code、菜单以下发为准）、跳首页；登录请求带 deviceId', async () => {
    const fetchMock = stubFetch((url) => {
      if (url === 'http://api.test/api/oms/auth/login')
        return jsonResponse(stage({ stage: 'SUCCESS', token: 'tok-oms-login' }))
      if (url === 'http://api.test/api/oms/auth/me') return jsonResponse(ok(ADMIN_ME))
      if (url === 'http://api.test/api/oms/auth/menus') return jsonResponse(ok(ADMIN_MENUS))
      throw new Error(`未预期的请求: ${url}`)
    })
    const { wrapper, router } = await mountLogin()
    await fillAndSubmit(wrapper, 'devcust', 'secret')
    expect(getAuthToken()).toMatchObject({ token: 'tok-oms-login', account: 'devcust', end: 'oms' })
    expect(session.result?.profile.account).toBe('devcust')
    expect(session.result?.profile.accountType).toBe('customer_admin')
    expect(session.result?.profile.customerCode).toBe('5PAE001')
    expect(session.result?.profile.email).toBe('dev@example.com')
    expect(session.result?.warehouses.map((w) => w.code)).toEqual(['MUSEZIYING'])
    // 菜单以 /menus 下发为准（管理员全量由后端直通下发，前端不再本地直通）
    expect(session.result?.menus.map((m) => m.code)).toEqual(['oms.home', 'oms.inventory'])
    expect(router.currentRoute.value.path).toBe('/home')
    const loginBody = JSON.parse(fetchMock.mock.calls[0]![1]?.body as string) as {
      deviceId?: string
    }
    expect(loginBody.deviceId).toMatch(/^web-/)
  })

  it('登录后业务请求：带 Authorization，account 参数按令牌账号归一（页面自报值被覆写）', async () => {
    const fetchMock = stubFetch((url) => {
      if (url === 'http://api.test/api/oms/auth/login')
        return jsonResponse(stage({ stage: 'SUCCESS', token: 'tok-oms-login' }))
      if (url === 'http://api.test/api/oms/auth/me') return jsonResponse(ok(ADMIN_ME))
      if (url === 'http://api.test/api/oms/auth/menus') return jsonResponse(ok(ADMIN_MENUS))
      if (url.startsWith('http://api.test/api/oms/outbound-orders')) return jsonResponse(ok([]))
      throw new Error(`未预期的请求: ${url}`)
    })
    const { wrapper } = await mountLogin()
    await fillAndSubmit(wrapper, 'devcust', 'secret')
    // 页面层即使传了别的账号，客户端边界也按令牌账号发出（服务端另有不一致 403 兜底）
    await listOmsOutboundOrders(getApiClient(), 'stale-account')
    const listCall = fetchMock.mock.calls.find(([url]) => url.includes('/outbound-orders'))!
    expect(listCall[0]).toBe('http://api.test/api/oms/outbound-orders?account=devcust')
    const headers = listCall[1]?.headers as Record<string, string>
    expect(headers['Authorization']).toBe('Bearer tok-oms-login')
    expect(headers['X-Tenant-Id']).toBeUndefined()
  })

  it('多阶段全链：须改密 → 改密 → 验证（掩码目标呈现）→ 错码重输 → 对码 SUCCESS 进首页', async () => {
    stubFetch((url, init) => {
      if (url === 'http://api.test/api/oms/auth/login')
        return jsonResponse(
          stage({ stage: 'MUST_CHANGE_PASSWORD', account: 'devcust2', token: null }),
        )
      if (url === 'http://api.test/api/oms/auth/login/change-password')
        return jsonResponse(
          stage({
            stage: 'VERIFICATION_REQUIRED',
            account: 'devcust2',
            challengeId: 9,
            channel: 'SMS',
            targetMasked: '189****0001',
          }),
        )
      if (url === 'http://api.test/api/oms/auth/login/verify') {
        const body = JSON.parse(init?.body as string) as { challengeId: number; code: string }
        expect(body.challengeId).toBe(9)
        if (body.code !== '123456')
          return jsonResponse(
            { code: 'VERIFICATION_FAILED', message: '验证码错误', data: null },
            400,
          )
        return jsonResponse(
          stage({ stage: 'SUCCESS', account: 'devcust2', token: 'tok-oms-chain' }),
        )
      }
      if (url === 'http://api.test/api/oms/auth/me')
        return jsonResponse(ok({ ...ADMIN_ME, account: 'devcust2' }))
      if (url === 'http://api.test/api/oms/auth/menus') return jsonResponse(ok(ADMIN_MENUS))
      throw new Error(`未预期的请求: ${url}`)
    })
    const { wrapper, router } = await mountLogin()
    await fillAndSubmit(wrapper, 'devcust2', 'old-secret')
    // 改密阶段：新密码输入出现，未落令牌、未跳页
    expect(wrapper.find('[data-testid="oms-login-new-password-input"]').exists()).toBe(true)
    expect(getAuthToken()).toBeNull()
    expect(router.currentRoute.value.path).toBe('/login')

    await fillNewPasswordAndSubmit(wrapper, 'New-Secret-99')
    // 验证阶段：掩码目标呈现，仍未落令牌
    const target = wrapper.find('[data-testid="oms-login-verify-target"]')
    expect(target.exists()).toBe(true)
    expect(target.text()).toContain('189****0001')
    expect(getAuthToken()).toBeNull()

    await fillCodeAndSubmit(wrapper, '000000')
    // 错码：VERIFICATION_FAILED 原文呈现，留在验证阶段重输
    const errorBox = wrapper.find('[data-testid="oms-login-error"]')
    expect(errorBox.exists()).toBe(true)
    expect(errorBox.text()).toContain('验证码错误')
    expect(errorBox.text()).toContain('VERIFICATION_FAILED')
    expect(wrapper.find('[data-testid="oms-login-verify-code-input"]').exists()).toBe(true)
    expect(getAuthToken()).toBeNull()
    expect(router.currentRoute.value.path).toBe('/login')

    await fillCodeAndSubmit(wrapper, '123456')
    expect(getAuthToken()).toMatchObject({
      token: 'tok-oms-chain',
      account: 'devcust2',
      end: 'oms',
    })
    expect(session.result?.profile.account).toBe('devcust2')
    expect(router.currentRoute.value.path).toBe('/home')
  })

  it('改密阶段弱密：PASSWORD_POLICY_VIOLATION 原文呈现、留在改密阶段、不落令牌', async () => {
    stubFetch((url) => {
      if (url === 'http://api.test/api/oms/auth/login')
        return jsonResponse(
          stage({ stage: 'MUST_CHANGE_PASSWORD', account: 'devcust2', token: null }),
        )
      if (url === 'http://api.test/api/oms/auth/login/change-password')
        return jsonResponse(
          {
            code: 'PASSWORD_POLICY_VIOLATION',
            message: '密码须为 12–20 位且含大小写字母、数字与特殊字符',
            data: null,
          },
          400,
        )
      throw new Error(`未预期的请求: ${url}`)
    })
    const { wrapper, router } = await mountLogin()
    await fillAndSubmit(wrapper, 'devcust2', 'old-secret')
    await fillNewPasswordAndSubmit(wrapper, 'weak')
    const errorBox = wrapper.find('[data-testid="oms-login-error"]')
    expect(errorBox.exists()).toBe(true)
    expect(errorBox.text()).toContain('PASSWORD_POLICY_VIOLATION')
    expect(errorBox.text()).toContain('12–20 位')
    expect(wrapper.find('[data-testid="oms-login-new-password-input"]').exists()).toBe(true)
    expect(getAuthToken()).toBeNull()
    expect(router.currentRoute.value.path).toBe('/login')
  })

  it('VERIFICATION_REQUIRED 由 /login 直接进入：验证阶段呈现邮箱掩码目标，对码后进首页', async () => {
    stubFetch((url) => {
      if (url === 'http://api.test/api/oms/auth/login')
        return jsonResponse(
          stage({
            stage: 'VERIFICATION_REQUIRED',
            challengeId: 3,
            channel: 'EMAIL',
            targetMasked: 'd***@example.com',
          }),
        )
      if (url === 'http://api.test/api/oms/auth/login/verify')
        return jsonResponse(stage({ stage: 'SUCCESS', token: 'tok-oms-verify' }))
      if (url === 'http://api.test/api/oms/auth/me') return jsonResponse(ok(ADMIN_ME))
      if (url === 'http://api.test/api/oms/auth/menus') return jsonResponse(ok(ADMIN_MENUS))
      throw new Error(`未预期的请求: ${url}`)
    })
    const { wrapper, router } = await mountLogin()
    await fillAndSubmit(wrapper, 'devcust', 'secret')
    const target = wrapper.find('[data-testid="oms-login-verify-target"]')
    expect(target.exists()).toBe(true)
    expect(target.text()).toContain('d***@example.com')
    expect(getAuthToken()).toBeNull()
    await fillCodeAndSubmit(wrapper, '654321')
    expect(getAuthToken()).toMatchObject({ token: 'tok-oms-verify', end: 'oms' })
    expect(router.currentRoute.value.path).toBe('/home')
  })

  it('ACCOUNT_DISABLED：停用拦截文案原文呈现（密码之后、二步之前），不落令牌、不进阶段', async () => {
    stubFetch(() =>
      jsonResponse(
        { code: 'ACCOUNT_DISABLED', message: '账号已经被停用，请联系WMS管理员', data: null },
        403,
      ),
    )
    const { wrapper, router } = await mountLogin()
    await fillAndSubmit(wrapper, 'disabled01', 'secret')
    const errorBox = wrapper.find('[data-testid="oms-login-error"]')
    expect(errorBox.exists()).toBe(true)
    expect(errorBox.text()).toContain('账号已经被停用，请联系WMS管理员')
    expect(errorBox.text()).toContain('ACCOUNT_DISABLED')
    expect(wrapper.find('[data-testid="oms-login-verify-code-input"]').exists()).toBe(false)
    expect(getAuthToken()).toBeNull()
    expect(router.currentRoute.value.path).toBe('/login')
  })

  it('登录装配失败：/menus 回 500 → 清令牌、错误原文回凭据阶段呈现、不装配会话、不回落本地菜单', async () => {
    stubFetch((url) => {
      if (url === 'http://api.test/api/oms/auth/login')
        return jsonResponse(stage({ stage: 'SUCCESS', token: 'tok-oms-login' }))
      if (url === 'http://api.test/api/oms/auth/me') return jsonResponse(ok(ADMIN_ME))
      if (url === 'http://api.test/api/oms/auth/menus')
        return jsonResponse({ code: 'INTERNAL', message: '菜单服务不可用', data: null }, 500)
      throw new Error(`未预期的请求: ${url}`)
    })
    const { wrapper, router } = await mountLogin()
    await fillAndSubmit(wrapper, 'devcust', 'secret')
    const errorBox = wrapper.find('[data-testid="oms-login-error"]')
    expect(errorBox.exists()).toBe(true)
    expect(errorBox.text()).toContain('菜单服务不可用')
    expect(errorBox.text()).toContain('INTERNAL')
    expect(getAuthToken()).toBeNull()
    expect(session.result).toBeNull()
    expect(router.currentRoute.value.path).toBe('/login')
  })

  it('刷新恢复会话：restore 后双回读重装配，子账号菜单以最新下发为准', async () => {
    const { refreshSessionFromServer, restoreSession, saveSession } = await import('../session')
    saveSession({
      token: 'tok-oms-sub',
      profile: {
        account: 'sub01',
        displayName: 'sub01',
        email: '',
        phone: '',
        roleName: '',
        accountType: 'customer_sub',
        customerCode: '5PAE001',
      },
      permissions: [],
      menus: [],
      pageEntries: [],
      warehouses: [{ code: 'WH-OLD', name: '旧仓', timeZone: '', currency: '' }],
      customers: [],
    })
    const { setAuthToken } = await import('@fleex/shared')
    setAuthToken({ token: 'tok-oms-sub', expiresAt: null, account: 'sub01', end: 'oms' })
    stubFetch((url) => {
      if (url === 'http://api.test/api/oms/auth/me')
        return jsonResponse(
          ok({
            ...ADMIN_ME,
            account: 'sub01',
            type: 'SUB',
            roleId: 9,
            roleName: '子账号角色',
            permissions: ['OMS-2.4'],
          }),
        )
      if (url === 'http://api.test/api/oms/auth/menus') return jsonResponse(ok(ADMIN_MENUS))
      throw new Error(`未预期的请求: ${url}`)
    })
    restoreSession()
    await refreshSessionFromServer()
    expect(session.result?.profile.roleName).toBe('子账号角色')
    const menuCodes = session.result?.menus.map((m) => m.code) ?? []
    expect(menuCodes).toContain('oms.home')
    expect(menuCodes).toContain('oms.inventory')
    expect(menuCodes).not.toContain('oms.system')
    // 旧仓不在下发清单内 → 当前仓回落下发首项；重装配成功清错误提示
    expect(session.currentWarehouseCode).toBe('MUSEZIYING')
    expect(session.menuError).toBe('')
  })
})
