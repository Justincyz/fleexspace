import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import CustomerView from '../views/CustomerView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 账号簇接线包 · OMP 客户行入口 real 模式（契约 OMP v1.0.12 新增面）：
 * 软删走 DELETE /api/omp/customers/{id} 后重拉列表、SSO 发起 stage 如实
 * 呈现、停用客户 SSO 由后端 403 ACCOUNT_DISABLED 原文落结果区。
 * 以契约形状 stub fetch 在客户端边界断言；真后端联合实跑由 QA 下一轮做。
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

async function clickMessageBoxButton(text: string) {
  const box = document.body.querySelector<HTMLElement>('.el-message-box')
  const btn = Array.from(box?.querySelectorAll('button') ?? []).find(
    (b) => b.textContent?.trim() === text,
  ) as HTMLButtonElement
  btn.click()
  await settle()
}

function customerDto(overrides: Record<string, unknown>) {
  return {
    id: 11,
    code: '5PAE001',
    name: '客户一',
    company: null,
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
    ...overrides,
  }
}

interface RecordedCall {
  url: string
  method: string
}

function stubFetch(options: { ssoStage?: string; ssoDisabled?: boolean } = {}) {
  const calls: RecordedCall[] = []
  let deleted = false
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
    const url = String(input)
    const method = init?.method ?? 'GET'
    calls.push({ url, method })
    if (url.includes('/api/omp/customers/12/sso-login')) {
      if (options.ssoDisabled) {
        return jsonResponse(
          { code: 'ACCOUNT_DISABLED', message: '账号已经被停用，请联系WMS管理员', data: null },
          403,
        )
      }
      return jsonResponse(
        ok({
          account: 'admin02',
          sessionToken: 'sess',
          bearerToken: 'tok',
          stage: options.ssoStage ?? 'SUCCESS',
        }),
      )
    }
    if (url.includes('/api/omp/customers/11/sso-login')) {
      return jsonResponse(
        ok({
          account: 'admin01',
          sessionToken: 'sess',
          bearerToken: 'tok',
          stage: options.ssoStage ?? 'SUCCESS',
        }),
      )
    }
    if (url.includes('/api/omp/customers/11') && method === 'DELETE') {
      deleted = true
      return jsonResponse(ok(customerDto({ deleted: true })))
    }
    if (url.includes('/api/omp/customers')) {
      const items = deleted
        ? [customerDto({ id: 12, code: '5PAE002', adminAccount: 'admin02' })]
        : [customerDto({}), customerDto({ id: 12, code: '5PAE002', adminAccount: 'admin02' })]
      return jsonResponse(ok({ items, total: items.length, page: 0, size: 20 }))
    }
    throw new Error(`未预期的请求: ${method} ${url}`)
  })
  vi.stubGlobal('fetch', fetchMock)
  return calls
}

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1', context: {} })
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
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMP 客户软删与 SSO 入口 real 模式', () => {
  it('软删走 DELETE 并重拉列表，已删客户不再呈现', async () => {
    const calls = stubFetch()
    const wrapper = await mountPage(CustomerView)
    await settle()
    expect(wrapper.text()).toContain('5PAE001')
    byTestId('omp-customer-row-delete-5PAE001').click()
    await settle()
    await clickMessageBoxButton('OK')
    const del = calls.find((c) => c.method === 'DELETE')
    expect(del?.url).toContain('/api/omp/customers/11')
    const rows = wrapper.findAll('[data-testid="omp-customer-table"] tbody tr')
    expect(rows.some((r) => r.text().includes('5PAE001'))).toBe(false)
    expect(rows.some((r) => r.text().includes('5PAE002'))).toBe(true)
  })

  it('SSO 发起成功：结果区呈现管理员账号与 stage=SUCCESS', async () => {
    stubFetch()
    await mountPage(CustomerView)
    await settle()
    byTestId('omp-customer-row-jump-oms-5PAE001').click()
    await settle()
    const result = byTestId('omp-customer-sso-result')
    expect(result.textContent).toContain('stage=SUCCESS')
    expect(result.textContent).toContain('admin01')
  })

  it('SSO 返回非 SUCCESS 阶段：stage 原文落结果区（不臆断语义）', async () => {
    stubFetch({ ssoStage: 'MUST_CHANGE_PASSWORD' })
    await mountPage(CustomerView)
    await settle()
    byTestId('omp-customer-row-jump-oms-5PAE001').click()
    await settle()
    const result = byTestId('omp-customer-sso-result')
    expect(result.textContent).toContain('stage=MUST_CHANGE_PASSWORD')
  })

  it('停用客户 SSO：后端 403 ACCOUNT_DISABLED 原文落结果区', async () => {
    stubFetch({ ssoDisabled: true })
    await mountPage(CustomerView)
    await settle()
    byTestId('omp-customer-row-jump-oms-5PAE002').click()
    await settle()
    const result = byTestId('omp-customer-sso-result')
    expect(result.textContent).toContain('ACCOUNT_DISABLED')
    expect(result.textContent).toContain('账号已经被停用，请联系WMS管理员')
  })
})
