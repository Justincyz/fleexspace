import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import OmsBillsView from '../views/OmsBillsView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * A 类包七 · OMS real 模式（盘点 A21，契约 OMS v1.0.30）：
 * 通用费用明细按账号拉取并呈现已出账/未出账，错误原文落错误区。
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

const calls: string[] = []

beforeEach(() => {
  calls.length = 0
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7', context: {} })
  seedSession({ account: 'cust-admin', customerCode: '5PAE001' })
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMS 通用费用明细 real（盘点 A21）', () => {
  it('按账号拉取并呈现已出账记录与所属账单', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        calls.push(url)
        if (url.includes('/api/oms/billing/generic-fee-records')) {
          return jsonResponse(
            ok([
              {
                id: 1,
                docNo: 'GF-REAL-001',
                customerId: 11,
                amount: 12.5,
                currency: 'USD',
                remark: '头程费',
                relatedDocType: null,
                relatedDocNo: null,
                businessDate: '2026-12-10',
                status: 'BILLED',
                billId: 42,
                createdBy: 'admin',
                createdAt: '2026-12-10T02:00:00Z',
                updatedAt: '2026-12-10T02:00:00Z',
                voidedBy: null,
                voidedAt: null,
                voidReason: null,
              },
            ]),
          )
        }
        return jsonResponse(ok([]))
      }),
    )
    const wrapper = await mountPage(OmsBillsView)
    await settle()
    expect(calls.some((u) => u.includes('account=cust-admin'))).toBe(true)
    const table = wrapper.find('[data-testid="oms-generic-fee-table"]').text()
    expect(table).toContain('GF-REAL-001')
    expect(table).toContain('已出账')
    expect(table).toContain('42')
  })
})
