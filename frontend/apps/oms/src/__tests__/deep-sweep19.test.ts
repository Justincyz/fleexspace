import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import OmsRechargeView from '../views/OmsRechargeView.vue'
import OutboundView from '../views/OutboundView.vue'
import { mountPage, seedSession } from './helpers'
import { session } from '../session'

/**
 * 深挖十九轮·OMS：充值成功清表单防双击落第二单；出库取消 real 接端点、
 * 发起截单 real 启用（§145 端点接线包）；页签计数
 * 加载失败明示（此前静默 0/旧值）。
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
function inputValue(testId: string): string {
  const el = byTestId(testId)
  const input = (el.tagName === 'INPUT' ? el : el.querySelector('input')) as HTMLInputElement
  return input.value
}

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
  seedSession({ account: 'devcust' })
  session.result!.menus = [
    { code: 'oms.warehouse-service.outbound', title: '小包出库单', path: '/service/outbound' },
    { code: 'oms.account.recharge', title: '充值', path: '/account/recharge' },
  ]
})
afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('深挖十九轮·OMS 充值', () => {
  it('提交成功后清金额/流水号，双击第二击不落第二单', async () => {
    let posts = 0
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string, init?: RequestInit) => {
        const url = String(input)
        if (url.includes('/api/oms/billing/recharges')) {
          if ((init?.method ?? 'GET') === 'GET') return jsonResponse(ok([]))
          posts += 1
          return jsonResponse(
            ok({
              id: 500 + posts,
              docNo: `RC${posts}`,
              customerId: 11,
              currency: 'USD',
              amount: 100.5,
              serialNo: 'BANK-1',
              voucherRef: null,
              status: 'PENDING',
              auditedBy: null,
              auditNote: null,
              createdAt: '2026-12-24T00:00:00Z',
            }),
          )
        }
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    await mountPage(OmsRechargeView)
    await settle()
    byTestId('oms-recharge-currency-select').click()
    await settle()
    ;[...document.body.querySelectorAll<HTMLElement>('.el-select-dropdown__item')]
      .find((i) => i.textContent?.trim().startsWith('USD'))
      ?.click()
    await settle()
    setInput('oms-recharge-amount-input', '100.5')
    setInput('oms-recharge-serial-input', 'BANK-1')
    byTestId('oms-recharge-submit').click()
    await settle()
    expect(posts).toBe(1)
    expect(inputValue('oms-recharge-amount-input')).toBe('')
    expect(inputValue('oms-recharge-serial-input')).toBe('')
    // 双击第二击：表单已清，校验拦截不落第二单
    byTestId('oms-recharge-submit').click()
    await settle()
    expect(posts).toBe(1)
  })
})

function orderDto(overrides: Record<string, unknown>) {
  return {
    id: 9,
    tenantId: 7,
    docNo: 'OBS2612070001',
    customerId: 11,
    warehouseId: 21,
    channelCode: 'ch-chenshi-usps',
    channelType: 'WAREHOUSE_LABEL',
    recipientName: 'John Smith',
    recipientCountry: 'US',
    recipientState: 'CA',
    recipientCity: 'Los Angeles',
    recipientAddress: '1234 Main Street',
    recipientZip: '90210',
    addressType: 'RESIDENTIAL',
    currency: 'USD',
    omsStatus: 'PENDING_SUBMIT',
    wmsStatus: 'NOT_SYNCED',
    interceptionStatus: 'NONE',
    reviewed: false,
    actualWeightKg: null,
    labelFileRef: null,
    waveId: null,
    createdAt: '2026-12-07T01:00:00',
    ...overrides,
  }
}

describe('深挖十九轮·OMS 出库', () => {
  it('取消走 real 端点；仓库处理中单发起截单已启用（§145）', async () => {
    const pending = orderDto({})
    const processing = orderDto({
      id: 10,
      docNo: 'OBS2612070002',
      omsStatus: 'WAREHOUSE_PROCESSING',
      wmsStatus: 'PENDING',
    })
    const calls: Array<{ url: string; method: string }> = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string, init?: RequestInit) => {
        const url = String(input)
        const method = init?.method ?? 'GET'
        calls.push({ url, method })
        if (url.includes('/selectable-products')) return jsonResponse(ok([]))
        if (url.includes('/cancel')) return jsonResponse(ok({ ...pending, omsStatus: 'CANCELLED' }))
        if (url.includes('/api/oms/outbound-orders')) {
          return jsonResponse(
            ok([
              { order: pending, waveCode: null },
              { order: processing, waveCode: null },
            ]),
          )
        }
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    await mountPage(OutboundView)
    await settle()
    const interceptionBtn = byTestId('oms-outbound-row-interception-OBS2612070002')
    expect((interceptionBtn as HTMLButtonElement).disabled).toBe(false)
    byTestId('oms-outbound-row-cancel-OBS2612070001').click()
    await settle()
    expect(
      calls.some((c) => c.method === 'POST' && c.url.includes('/api/oms/outbound-orders/9/cancel')),
    ).toBe(true)
  })

  it('页签计数加载失败明示，不静默呈 0', async () => {
    const pending = orderDto({})
    let listCalls = 0
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/selectable-products')) return jsonResponse(ok([]))
        if (url.includes('/api/oms/outbound-orders')) {
          listCalls += 1
          // 首个全量请求（列表）成功；第二个全量请求（计数）失败
          if (listCalls === 1) {
            return jsonResponse(ok([{ order: pending, waveCode: null }]))
          }
          return jsonResponse({ code: 'INTERNAL', message: '计数服务不可用', data: null }, 500)
        }
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    await mountPage(OutboundView)
    await settle()
    expect(listCalls).toBeGreaterThan(0)
    expect(byTestId('oms-outbound-counts-error').textContent).toContain('计数')
  })
})
