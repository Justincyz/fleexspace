import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import AuditLogsView from '../views/AuditLogsView.vue'
import CustomerView from '../views/CustomerView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 客户编辑 real 接线 + 审计 keyword 语义收窄呈现（backend §145 / 契约
 * OMP v1.0.56）：编辑保存走 POST /api/omp/customers/{id}（资料维 +
 * 联系方式，空串清除）；授信/预警/限制下单不在更新面，real 编辑禁用
 * 不假保存。审计 keyword 只搜动作/对象/操作者（不含详情），占位明示。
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
function setInput(testId: string, value: string) {
  const el = byTestId(testId)
  const input = (el.tagName === 'INPUT' ? el : el.querySelector('input')) as HTMLInputElement
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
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

describe('客户编辑 real 接线（backend §145）', { timeout: 30000 }, () => {
  it('编辑启用，保存走更新端点（含联系方式）；财务字段禁用', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
    const calls: Array<{ url: string; method: string; body: string }> = []
    let name = '客户一'
    const dto = () => ({
      id: 11,
      code: '5PAE001',
      name,
      company: '公司一',
      country: 'CN',
      adminAccount: 'admin01',
      usableWarehouseIds: [21],
      productReviewExempt: false,
      status: 'ACTIVE',
      balances: { USD: 100 },
      creditLimit: 0,
      creditExpiry: null,
      warningBalance: null,
      orderLimitAmount: 0,
      frozenAmount: 0,
      contactEmail: 'old@example.com',
      contactPhone: '13800001111',
    })
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string, init?: RequestInit) => {
        const url = String(input)
        const method = init?.method ?? 'GET'
        calls.push({ url, method, body: String(init?.body ?? '') })
        if (url.includes('/api/omp/warehouses')) {
          return jsonResponse(ok([{ id: 21, code: 'DEVWH01', name: '开发仓', enabled: true }]))
        }
        if (url.includes('/api/omp/customers/11') && method === 'POST') {
          name = '客户一改'
          return jsonResponse(ok(dto()))
        }
        if (url.includes('/api/omp/customers')) {
          return jsonResponse(ok({ items: [dto()], total: 1, page: 0, size: 20 }))
        }
        return jsonResponse(ok([]))
      }),
    )
    await mountPage(CustomerView)
    await settle()
    const editBtn = byTestId('omp-customer-row-edit-5PAE001') as HTMLButtonElement
    expect(editBtn.disabled).toBe(false)
    editBtn.click()
    await settle()
    setInput('omp-customer-name-input', '客户一改')
    setInput('omp-customer-contact-email-input', 'new@example.com')
    // 授信/预警/限制下单不在更新面：real 编辑禁用，不假保存
    const creditEl = byTestId('omp-customer-credit-limit-input')
    const creditInput = (
      creditEl.tagName === 'INPUT' ? creditEl : creditEl.querySelector('input')
    ) as HTMLInputElement
    expect(creditInput.disabled).toBe(true)
    byTestId('omp-customer-dialog-confirm').click()
    await settle()
    const call = calls.find((c) => c.method === 'POST' && c.url.includes('/api/omp/customers/11'))
    expect(call).toBeTruthy()
    const body = JSON.parse(call!.body)
    expect(body.name).toBe('客户一改')
    expect(body.contactEmail).toBe('new@example.com')
    expect(body.contactPhone).toBe('13800001111')
    expect(body.usableWarehouseIds).toEqual([21])
  })

  it('审计 keyword 占位明示不含详情', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => jsonResponse(ok({ items: [], total: 0, page: 0, size: 20 }))),
    )
    await mountPage(AuditLogsView)
    await settle()
    const kwEl = byTestId('omp-audit-logs-keyword-input')
    const input = (
      kwEl.tagName === 'INPUT' ? kwEl : kwEl.querySelector('input')
    ) as HTMLInputElement
    expect(input.placeholder).toContain('动作/对象/操作者')
    expect(input.placeholder).toContain('不含详情')
  })
})
