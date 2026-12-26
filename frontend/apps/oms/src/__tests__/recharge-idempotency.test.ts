import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import OmsRechargeView from '../views/OmsRechargeView.vue'
import { mountPage, seedSession } from './helpers'
import { session } from '../session'

/**
 * 幂等键前端接（backend §122，契约 OMS v1.0.36）：OMS 充值页 real
 * 模式提交带 Idempotency-Key——失败重试同载荷复用同键（服务端只落
 * 一单），成功后同载荷再充换新键（新一笔）；列表 real 回读。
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

const RECHARGE = {
  id: 501,
  docNo: 'RC2612200001',
  customerId: 11,
  currency: 'USD',
  amount: 100.5,
  serialNo: 'BANK-1',
  voucherRef: null,
  status: 'PENDING',
  auditedBy: null,
  auditNote: null,
  createdAt: '2026-12-20T02:00:00Z',
}

interface RecordedCall {
  url: string
  method: string
  headers: Record<string, string>
  body: Record<string, unknown> | null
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
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
  seedSession({ account: 'devcust' })
  session.result!.menus = [
    {
      code: 'oms.account',
      title: '我的账户',
      children: [{ code: 'oms.account.recharge', title: '充值', path: '/account/recharge' }],
    },
  ]
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMS 充值 real 模式幂等键（契约 v1.0.36）', () => {
  it('失败重试复用同键、成功后再充换键，列表 real 回读', async () => {
    const calls: RecordedCall[] = []
    let submitCount = 0
    const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
      const url = String(input)
      const method = init?.method ?? 'GET'
      const headers = (init?.headers ?? {}) as Record<string, string>
      const body = init?.body ? (JSON.parse(String(init.body)) as Record<string, unknown>) : null
      calls.push({ url, method, headers, body })
      if (url.includes('/api/oms/billing/recharges')) {
        if (method === 'GET') return jsonResponse(ok([RECHARGE]))
        submitCount += 1
        if (submitCount === 1) {
          return jsonResponse({ code: 'INTERNAL', message: '服务暂时不可用', data: null }, 500)
        }
        return jsonResponse(ok({ ...RECHARGE, id: 500 + submitCount }))
      }
      throw new Error(`未预期的请求: ${method} ${url}`)
    })
    vi.stubGlobal('fetch', fetchMock)

    const wrapper = await mountPage(OmsRechargeView)
    await settle()
    // 列表 real 回读（非 mock 种子）
    expect(wrapper.text()).toContain('RC2612200001')
    expect(wrapper.text()).not.toContain('RC-261124-001')

    // 选币种 USD + 金额 + 流水号
    byTestId('oms-recharge-currency-select').click()
    await settle()
    const usd = [...document.body.querySelectorAll<HTMLElement>('.el-select-dropdown__item')].find(
      (i) => i.textContent?.trim().startsWith('USD'),
    )
    usd?.click()
    await settle()
    setInput('oms-recharge-amount-input', '100.5')
    setInput('oms-recharge-serial-input', 'BANK-1')

    // 第一次提交失败（500），第二次同载荷重试成功：同键
    byTestId('oms-recharge-submit').click()
    await settle()
    byTestId('oms-recharge-submit').click()
    await settle()
    // 成功后表单已清（深挖十九轮防双击落第二单）：同载荷再充一笔须重填，换新键
    setInput('oms-recharge-amount-input', '100.5')
    setInput('oms-recharge-serial-input', 'BANK-1')
    byTestId('oms-recharge-submit').click()
    await settle()

    const posts = calls.filter((c) => c.method === 'POST')
    expect(posts).toHaveLength(3)
    for (const post of posts) {
      expect(post.url).toContain('/api/oms/billing/recharges?customerId=11&account=devcust')
      expect(post.body).toMatchObject({ currency: 'USD', amount: 100.5, serialNo: 'BANK-1' })
      expect(post.headers['Idempotency-Key']).toBeTruthy()
      expect(post.headers['Idempotency-Key']!.length).toBeLessThanOrEqual(128)
    }
    expect(posts[1]!.headers['Idempotency-Key']).toBe(posts[0]!.headers['Idempotency-Key'])
    expect(posts[2]!.headers['Idempotency-Key']).not.toBe(posts[0]!.headers['Idempotency-Key'])
  })
})
