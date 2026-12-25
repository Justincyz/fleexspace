import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import CustomerView from '../views/CustomerView.vue'
import IntegrationView from '../views/IntegrationView.vue'
import WarningRulesView from '../views/WarningRulesView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 深挖十九轮·OMP：对接页手动刷新失败落页内错误区（此前裸 load 拒绝
 * 未捕获、pageError 不更新）；客户启停走 real 状态端点 + 编辑 real
 * 启用（§145 更新端点接线包）；预警规则保存/刷新窗口按钮禁用
 * （此前落定后刷新期间可重击重复新建）。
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
  resetApiConfig()
  vi.unstubAllGlobals()
})

describe('深挖十九轮·OMP', { timeout: 30000 }, () => {
  it('对接页手动刷新失败：错误落页内错误区', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
    let failConnections = false
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/api/omp/integration/connections')) {
          if (failConnections) {
            return jsonResponse({ code: 'INTERNAL', message: '连接服务不可用' }, 500)
          }
          return jsonResponse(ok([]))
        }
        return jsonResponse(ok([]))
      }),
    )
    await mountPage(IntegrationView)
    await settle()
    failConnections = true
    byTestId('omp-integration-connection-refresh').click()
    await settle()
    expect(byTestId('omp-integration-error').textContent).toContain('连接服务不可用')
  })

  it('客户停用走 real 状态端点；编辑 real 已启用（§145）', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
    const calls: Array<{ url: string; method: string; body: string }> = []
    let status = 'ACTIVE'
    const dto = () => ({
      id: 11,
      code: '5PAE001',
      name: '客户一',
      company: null,
      country: 'CN',
      adminAccount: 'admin01',
      usableWarehouseIds: [21],
      productReviewExempt: false,
      status,
      balances: { USD: 100 },
      creditLimit: 0,
      creditExpiry: null,
      warningBalance: null,
      orderLimitAmount: 0,
      frozenAmount: 0,
    })
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string, init?: RequestInit) => {
        const url = String(input)
        const method = init?.method ?? 'GET'
        calls.push({ url, method, body: String(init?.body ?? '') })
        if (url.includes('/api/omp/customers/11/status')) {
          status = 'DISABLED'
          return jsonResponse(ok(dto()))
        }
        if (url.includes('/api/omp/customers')) {
          return jsonResponse(ok({ items: [dto()], total: 1, page: 0, size: 20 }))
        }
        return jsonResponse(ok([]))
      }),
    )
    const wrapper = await mountPage(CustomerView)
    await settle()
    expect((byTestId('omp-customer-row-edit-5PAE001') as HTMLButtonElement).disabled).toBe(false)
    byTestId('omp-customer-row-disable-5PAE001').click()
    await settle()
    const call = calls.find((c) => c.url.includes('/status'))
    expect(call?.method).toBe('POST')
    expect(call?.body).toContain('"target":"DISABLED"')
    expect(wrapper.text()).toContain('停用')
  })

  it('预警规则保存刷新窗口：确认按钮禁用，重击不重复新建', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
    let creates = 0
    let releaseList: (() => void) | undefined
    let listCalls = 0
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string, init?: RequestInit) => {
        const url = String(input)
        const method = init?.method ?? 'GET'
        if (url.includes('/api/omp/warning-rules') && method === 'POST') {
          creates += 1
          return jsonResponse(
            ok({
              id: 5,
              name: '规则一',
              remindType: 'SYSTEM_NOTICE',
              conditions: [],
              enabled: true,
            }),
          )
        }
        if (url.includes('/api/omp/warning-rules')) {
          listCalls += 1
          if (listCalls > 1) {
            await new Promise<void>((resolve) => {
              releaseList = resolve
            })
          }
          return jsonResponse(ok([]))
        }
        return jsonResponse(ok([]))
      }),
    )
    await mountPage(WarningRulesView)
    await settle()
    byTestId('omp-warning-rules-create').click()
    await settle()
    const nameInput = document.body.querySelector<HTMLInputElement>(
      '[data-testid="omp-warning-rules-name-input"] input, input[data-testid="omp-warning-rules-name-input"]',
    )
    if (!nameInput) throw new Error('未找到规则名输入')
    nameInput.value = '规则一'
    nameInput.dispatchEvent(new Event('input', { bubbles: true }))
    await settle()
    byTestId('omp-warning-rules-dialog-confirm').click()
    await settle()
    expect((byTestId('omp-warning-rules-dialog-confirm') as HTMLButtonElement).disabled).toBe(true)
    byTestId('omp-warning-rules-dialog-confirm').click()
    await settle()
    releaseList?.()
    await settle()
    expect(creates).toBe(1)
  })
})
