import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import AccountsView from '../views/AccountsView.vue'
import { session } from '../session'
import { mountPage, seedSession } from './helpers'

/**
 * 账号簇接线包 · OMS 账号/角色管理页 real 模式组件测试（契约 OMS v1.0.12）：
 * 管理员加载四面（角色/账号/权限树/业务仓）、建子账号 ROLE_REQUIRED 原文透出、
 * 重置/仓库范围/启停请求形状、角色编辑勾选回显与 null 不改语义、
 * 子账号操作员管理面收起。以契约形状 stub fetch 在客户端边界断言；
 * 真后端联合实跑由 QA 下一轮做。
 */

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function ok<T>(data: T) {
  return { code: '0', message: 'ok', data }
}

const ROLE = {
  id: 5,
  customerId: 11,
  name: '仓储操作角色',
  menuPermissions: ['OMS-2.1', 'OMS-2.3'],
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
const SUB = {
  id: 2,
  account: 'sub01',
  type: 'SUB',
  customerId: 11,
  omsRoleId: 5,
  email: 'sub01@example.com',
  phone: '13900000001',
  enabled: true,
  mustChangePassword: false,
  warehouseScopeAll: false,
  warehouseIds: [21],
}
const TREE = {
  tree: 'OMS',
  total: 4,
  level1Count: 2,
  level2Count: 2,
  level3Count: 0,
  nodes: [
    { code: 'OMS-1', level: 1, name: '产品', parentCode: null },
    { code: 'OMS-1.1', level: 2, name: '产品管理', parentCode: 'OMS-1' },
    { code: 'OMS-2', level: 1, name: '仓储服务', parentCode: null },
    { code: 'OMS-2.1', level: 2, name: '入库预报', parentCode: 'OMS-2' },
    { code: 'OMS-2.3', level: 2, name: '一件代发出库', parentCode: 'OMS-2' },
  ],
}

interface RecordedCall {
  url: string
  method: string
  body: Record<string, unknown> | null
}

function stubFetch() {
  const calls: RecordedCall[] = []
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
    const url = String(input)
    const method = init?.method ?? 'GET'
    const body = init?.body ? (JSON.parse(String(init.body)) as Record<string, unknown>) : null
    calls.push({ url, method, body })
    if (url.includes('/api/oms/permissions/tree')) return jsonResponse(ok(TREE))
    if (url.includes('/api/oms/warehouses/business')) {
      return jsonResponse(
        ok([
          { id: 21, code: 'MUSEZIYING', name: '自营仓', enabled: true },
          { id: 22, code: 'MUSEEU01', name: '欧洲仓', enabled: true },
        ]),
      )
    }
    if (url.includes('/api/oms/accounts/sub01/reset-password')) {
      return jsonResponse(ok({ ...SUB, mustChangePassword: true }))
    }
    if (url.includes('/api/oms/accounts/sub01/warehouse-scope')) return jsonResponse(ok(SUB))
    if (url.includes('/api/oms/accounts/sub01/status')) return jsonResponse(ok(SUB))
    if (url.includes('/api/oms/accounts/sub01')) return jsonResponse(ok(SUB))
    if (url.endsWith('/api/oms/accounts') || url.includes('/api/oms/accounts?')) {
      if (method === 'POST') {
        if (body?.omsRoleId === null || body?.omsRoleId === undefined) {
          return jsonResponse({ code: 'ROLE_REQUIRED', message: '角色不能为空', data: null }, 400)
        }
        return jsonResponse(ok({ ...SUB, id: 3, account: body?.account }))
      }
      return jsonResponse(ok([ADMIN, SUB]))
    }
    if (url.includes('/api/oms/roles/5')) return jsonResponse(ok(ROLE))
    if (url.endsWith('/api/oms/roles') || url.includes('/api/oms/roles?')) {
      if (method === 'POST') return jsonResponse(ok({ ...ROLE, id: 6, name: body?.name }))
      return jsonResponse(ok([ROLE]))
    }
    throw new Error(`未预期的请求: ${method} ${url}`)
  })
  vi.stubGlobal('fetch', fetchMock)
  return calls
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

function setInput(testId: string, value: string) {
  const el = byTestId(testId)
  const input = (el.tagName === 'INPUT' ? el : el.querySelector('input')) as HTMLInputElement
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
}

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1', context: {} })
  seedSession({ account: 'admin01' })
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMS 账号管理 real 模式（契约 v1.0.12）', () => {
  it('管理员加载：账号表含管理员与子账号，角色名/仓库范围经目录回填', async () => {
    stubFetch()
    const wrapper = await mountPage(AccountsView, { tab: 'accounts' })
    await settle()
    const text = wrapper.text()
    expect(text).toContain('admin01')
    expect(text).toContain('sub01')
    expect(text).toContain('仓储操作角色')
    expect(text).toContain('MUSEZIYING')
    // 管理员行无停用入口（客户启停走 OMP 客户状态流转）
    expect(
      document.body.querySelector('[data-testid="oms-accounts-real-row-status-admin01"]'),
    ).toBeNull()
    expect(
      document.body.querySelector('[data-testid="oms-accounts-real-row-status-sub01"]'),
    ).not.toBeNull()
  })

  it('新建子账号未选角色：提交后 ROLE_REQUIRED 原文落弹窗错误区、弹窗保持', async () => {
    const calls = stubFetch()
    await mountPage(AccountsView, { tab: 'accounts' })
    await settle()
    byTestId('oms-accounts-real-create').click()
    await settle()
    setInput('oms-accounts-create-account-input', 'sub02')
    setInput('oms-accounts-create-password-input', 'secret123')
    byTestId('oms-accounts-create-confirm').click()
    await settle()
    const post = calls.find((c) => c.method === 'POST' && c.url.includes('/api/oms/accounts'))
    expect(post?.body?.account).toBe('sub02')
    expect(post?.body?.omsRoleId ?? null).toBeNull()
    expect(byTestId('oms-accounts-create-error').textContent).toContain('ROLE_REQUIRED')
    expect(byTestId('oms-accounts-create-error').textContent).toContain('角色不能为空')
    expect(document.body.querySelector('[data-testid="oms-accounts-create-dialog"]')).not.toBeNull()
  })

  it('重置密码走 reset-password 端点，仓库范围与启停请求形状对齐契约', async () => {
    const calls = stubFetch()
    await mountPage(AccountsView, { tab: 'accounts' })
    await settle()
    // 重置密码
    byTestId('oms-accounts-real-row-reset-sub01').click()
    await settle()
    setInput('oms-accounts-reset-password-input', 'newpass123')
    byTestId('oms-accounts-reset-confirm').click()
    await settle()
    const reset = calls.find((c) => c.url.includes('/reset-password'))
    expect(reset?.body).toEqual({ newPassword: 'newpass123' })
    // 仓库范围（回显既有 scopeAll=false + 清单原样提交）
    byTestId('oms-accounts-real-row-scope-sub01').click()
    await settle()
    byTestId('oms-accounts-scope-confirm').click()
    await settle()
    const scope = calls.find((c) => c.url.includes('/warehouse-scope'))
    expect(scope?.body).toEqual({ scopeAll: false, warehouseIds: [21] })
    // 停用（二次确认后提交）
    byTestId('oms-accounts-real-row-status-sub01').click()
    await settle()
    const box = document.body.querySelector<HTMLElement>('.el-message-box')
    const confirmBtn = Array.from(box?.querySelectorAll('button') ?? []).find(
      (b) => b.textContent?.trim() === 'OK',
    ) as HTMLButtonElement
    confirmBtn.click()
    await settle()
    const status = calls.find((c) => c.url.includes('/status'))
    expect(status?.body).toEqual({ enabled: false })
  })

  it('角色编辑：权限树按目录节点回显勾选，仅改名时 menuPermissions 以 null 下发', async () => {
    const calls = stubFetch()
    await mountPage(AccountsView, { tab: 'roles' })
    await settle()
    byTestId('oms-roles-real-row-edit-5').click()
    await settle()
    const dialog = byTestId('oms-roles-real-dialog')
    // el-tree 子节点懒渲染：展开「仓储服务」根节点后子节点码与勾选态才落 DOM
    const warehouseNode = Array.from(dialog.querySelectorAll('.el-tree-node')).find((n) =>
      n.textContent?.includes('仓储服务'),
    )
    warehouseNode
      ?.querySelector<HTMLElement>('.el-tree-node__expand-icon')
      ?.dispatchEvent(new Event('click', { bubbles: true }))
    await settle()
    expect(dialog.textContent).toContain('OMS-2.1')
    expect(dialog.querySelectorAll('.el-checkbox.is-checked').length).toBeGreaterThan(0)
    setInput('oms-roles-real-name-input', '仓储操作角色改')
    byTestId('oms-roles-real-dialog-confirm').click()
    await settle()
    const post = calls.find((c) => c.method === 'POST' && c.url.includes('/api/oms/roles/5'))
    expect(post?.body).toEqual({ name: '仓储操作角色改', menuPermissions: null })
  })

  it('子账号操作员：管理面收起、呈现管理员专属说明、无新建入口', async () => {
    stubFetch()
    if (session.result) session.result.profile.accountType = 'customer_sub'
    const wrapper = await mountPage(AccountsView, { tab: 'accounts' })
    await settle()
    expect(wrapper.find('[data-testid="oms-accounts-forbidden"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('客户管理员专属')
    expect(document.body.querySelector('[data-testid="oms-accounts-real-create"]')).toBeNull()
    expect(document.body.querySelector('[data-testid="oms-accounts-real-table"]')).toBeNull()
  })
})
