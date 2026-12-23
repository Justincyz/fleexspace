import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import ProductReviewView from '../views/ProductReviewView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 深挖十四轮·前端：OMP 产品审核尺寸重量列消费目录新字段
 * （§109 登记销项；backend §139 目录尺寸重量，未维护 null 明示）。
 */
function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}
const ok = <T>(data: T) => ({ code: '0', message: 'ok', data })
async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 80))
  await flushPromises()
}
const entry = (over: Record<string, unknown>) => ({
  id: 61,
  customerId: 11,
  sku: 'SKU-DIM-1',
  barcode: null,
  name: '尺寸产品',
  status: 'PENDING_REVIEW',
  kind: 'NORMAL',
  retired: false,
  newPending: false,
  lengthCm: '30.00',
  widthCm: 20,
  heightCm: 10,
  weightKg: '1.50',
  ...over,
})

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
  seedSession({ profile: { account: 'omp-admin' } as never })
})
afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('深挖十四轮 OMP 产品审核尺寸列', { timeout: 30000 }, () => {
  it('real 队列尺寸/重量/体积重由目录字段呈现，未维护明示 —', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        if (url.includes('/api/omp/products'))
          return jsonResponse(
            ok([
              entry({}),
              entry({
                id: 62,
                sku: 'SKU-DIM-2',
                lengthCm: null,
                widthCm: null,
                heightCm: null,
                weightKg: null,
              }),
            ]),
          )
        if (url.includes('/api/omp/customers'))
          return jsonResponse(ok([{ id: 11, code: '5PAE001', name: '真实客户' }]))
        throw new Error(url)
      }),
    )
    const wrapper = await mountPage(ProductReviewView)
    await settle()
    const text = wrapper.text()
    expect(text).toContain('SKU-DIM-1')
    expect(text).toContain('30×20×10')
    expect(text).toContain('1.5')
    // 体积重 30*20*10/5000 = 1.20（共享口径 VOL_DIVISOR_METRIC）
    expect(text).toContain('1.20')
    expect(text).toContain('SKU-DIM-2')
    expect(text).toContain('—')
    expect(text).not.toContain('尺寸/重量/申报价不在目录面内')
    wrapper.unmount()
  })
})
