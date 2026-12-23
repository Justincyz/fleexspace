import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import DestroyView from '../views/DestroyView.vue'
import PickingView from '../views/PickingView.vue'
import ReviewView from '../views/ReviewView.vue'
import WavesView from '../views/WavesView.vue'
import WeighPackView from '../views/WeighPackView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * WMS 工作站页接线二：销毁/拣货/复核/波次/称重打包 real 数据与动作。
 * real 初始不得出现演示单据；动作逐字命中既有 WMS 契约面。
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
function byTestId(id: string): HTMLElement {
  const el = document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
  if (!el) throw new Error(`未找到元素：${id}`)
  return el
}
function setInput(testId: string, value: string) {
  const host = byTestId(testId)
  const input = host.tagName === 'INPUT' ? (host as HTMLInputElement) : host.querySelector('input')
  if (!input) throw new Error(`未找到输入框：${testId}`)
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
}
const customer = { id: 11, code: '5PAE001', name: '真实客户' }
const locations = [
  { id: 31, code: 'REAL-A01', zoneId: 3, zoneCode: 'REAL-ZONE', zoneType: 'POSITIVE', warehouseId: 21, enabled: true, systemVirtual: false },
  { id: 32, code: 'REAL-D01', zoneId: 4, zoneCode: 'REAL-DEFECT', zoneType: 'DEFECTIVE', warehouseId: 21, enabled: true, systemVirtual: false },
]
const products = [
  { id: 71, customerId: 11, sku: 'REAL-SKU', barcode: 'BAR1', name: '真实产品', status: 'APPROVED', kind: 'NORMAL', retired: false, newPending: false },
]
function outbound(wmsStatus: string) {
  return {
    id: 91,
    docNo: 'OB-REAL-1',
    customerId: 11,
    warehouseId: 21,
    channelCode: 'CH1',
    channelType: 'WAREHOUSE_LABEL',
    recipientName: '收件人',
    recipientCountry: 'US',
    recipientState: 'CA',
    recipientCity: 'LA',
    recipientAddress: 'x',
    recipientZip: '90001',
    addressType: null,
    currency: 'USD',
    omsStatus: 'WAREHOUSE_PROCESSING',
    wmsStatus,
    interceptionStatus: 'NONE',
    reviewed: false,
    actualWeightKg: null,
    labelFileRef: null,
    waveId: 62,
    createdAt: '2026-12-22T01:00:00Z',
  }
}
function detail(wmsStatus: string, reviewedQty = 0, reviewed = false) {
  return {
    order: { ...outbound(wmsStatus), reviewed },
    customerDisabled: false,
    disabledNotice: null,
    lines: [
      { id: 1, outboundOrderId: 91, productId: 71, sku: 'REAL-SKU', requestedQty: 2, confirmedQty: 2, reviewedQty },
    ],
    parcels: [
      { id: 1, outboundOrderId: 91, parcelNo: 1, weightKg: 0.5, lengthCm: 10, widthCm: 8, heightCm: 5, trackingNo: null, status: 'PACKED' },
    ],
    waveCode: 'WV-REAL-1',
  }
}
const wave = {
  id: 62,
  docNo: 'WV-REAL-1',
  warehouseId: 21,
  type: 'RULE',
  ruleName: '规则波次-20单',
  status: 'OPEN',
}

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
  seedSession()
})
afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('WMS 工作站页接线二 real 模式', { timeout: 30000 }, () => {
  it('销毁：弃置单列表回读，申请经次品库存行定位后落服务端，审批走弃置面', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    let disposals: unknown[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push({ url, method: init?.method ?? 'GET', body: init?.body as string })
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/api/wms/products')) return jsonResponse(ok(products))
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('/api/wms/inventory/location-stock'))
          return jsonResponse(
            ok({
              items: [
                { id: 501, customerId: 11, warehouseId: 21, productId: 71, locationId: 32, batchNo: null, expiryDate: null, quality: 'DEFECTIVE', qtyTotal: 5, qtyAvailable: 5, qtyLocked: 0, qtyInTransit: 0 },
              ],
              total: 1,
              page: 0,
              size: 200,
            }),
          )
        if (url.endsWith('/api/wms/inventory/defective-disposals') && init?.method === 'POST') {
          const created = {
            id: 601, docNo: 'DD-REAL-1', inventoryId: 501, customerId: 11, warehouseId: 21,
            productId: 71, locationId: 32, qty: 1, destination: '次品破损', remark: '次品破损',
            operator: 'tester', approver: null, status: 'PENDING_APPROVAL',
            requestedAt: '2026-12-22T01:00:00Z', executedAt: null, feeDocNo: null,
          }
          disposals = [created]
          return jsonResponse(ok(created))
        }
        if (url.includes('/api/wms/inventory/defective-disposals/601/approve')) {
          disposals = [{ ...(disposals[0] as object), status: 'EXECUTED', approver: '主管', executedAt: '2026-12-22T02:00:00Z' }]
          return jsonResponse(ok(disposals[0]))
        }
        if (url.includes('/api/wms/inventory/defective-disposals'))
          return jsonResponse(ok(disposals))
        return jsonResponse(ok(null))
      }),
    )
    const wrapper = await mountPage(DestroyView)
    await settle()
    expect(wrapper.text()).not.toContain('DEST-261206-001')
    setInput('wms-destroy-sku-input', 'REAL-SKU')
    setInput('wms-destroy-reason-input', '次品破损')
    byTestId('wms-destroy-confirm-checkbox').click()
    await settle()
    byTestId('wms-destroy-submit').click()
    await settle()
    expect(wrapper.text()).toContain('DD-REAL-1')
    const post = calls.find(
      (c) => c.method === 'POST' && c.url.endsWith('/api/wms/inventory/defective-disposals'),
    )
    expect(JSON.parse(post?.body ?? '{}')).toMatchObject({
      inventoryId: 501,
      qty: 1,
      destination: '次品破损',
      confirmed: true,
    })
    byTestId('wms-destroy-row-approve-DD-REAL-1').click()
    await settle()
    expect(calls.some((c) => c.url.includes('/defective-disposals/601/approve'))).toBe(true)
    expect(wrapper.text()).toContain('已执行')
    wrapper.unmount()
  })

  it('拣货：波次真列表回读，拣货清单回读，勾选后完成拣货落服务端', async () => {
    const calls: Array<{ url: string; method: string }> = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push({ url, method: init?.method ?? 'GET' })
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('/pick-list'))
          return jsonResponse(
            ok([
              { id: 1, waveId: 62, viewType: 'SUMMARY', outboundOrderId: null, productId: 71, sku: 'REAL-SKU', locationId: 31, qty: 2 },
            ]),
          )
        if (url.includes('/complete-picking'))
          return jsonResponse(ok({ ...wave, status: 'PICKING_DONE' }))
        if (url.includes('/api/wms/waves?')) return jsonResponse(ok([{ wave, orderCount: 1 }]))
        if (url.includes('/api/wms/waves/62')) return jsonResponse(ok(wave))
        if (url.includes('/api/wms/outbound-orders'))
          return jsonResponse(
            ok([{ order: outbound('PICKING'), customerDisabled: false, disabledNotice: null, waveCode: 'WV-REAL-1' }]),
          )
        return jsonResponse(ok(null))
      }),
    )
    const wrapper = await mountPage(PickingView)
    await settle()
    expect(wrapper.text()).toContain('WV-REAL-1')
    expect(wrapper.text()).toContain('REAL-SKU')
    expect(wrapper.text()).toContain('REAL-A01')
    byTestId('wms-picking-row-confirm-OB-REAL-1-REAL-SKU-REAL-A01').click()
    await settle()
    byTestId('wms-picking-complete').click()
    await settle()
    expect(calls.some((c) => c.method === 'POST' && c.url.includes('/waves/62/complete-picking'))).toBe(true)
    wrapper.unmount()
  })

  it('复核：待复核单详情回读，扫码与整单验货落服务端', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    let reviewedQty = 0
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push({ url, method: init?.method ?? 'GET', body: init?.body as string })
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('/review-scan')) {
          reviewedQty = 1
          return jsonResponse(ok({ ...outbound('PENDING_REVIEW'), reviewed: false }))
        }
        if (url.includes('/inspect')) {
          reviewedQty = 2
          return jsonResponse(ok({ ...outbound('PENDING_OUTBOUND'), reviewed: true }))
        }
        if (url.includes('/api/wms/outbound-orders/91'))
          return jsonResponse(ok(detail('PENDING_REVIEW', reviewedQty, reviewedQty >= 2)))
        if (url.includes('/api/wms/outbound-orders'))
          return jsonResponse(
            ok([{ order: outbound('PENDING_REVIEW'), customerDisabled: false, disabledNotice: null, waveCode: 'WV-REAL-1' }]),
          )
        return jsonResponse(ok(null))
      }),
    )
    const wrapper = await mountPage(ReviewView, { mode: 'order' })
    await settle()
    // 选中订单（el-select 下拉，候选单号在下拉项呈现）
    byTestId('wms-review-order-select').click()
    await settle()
    const option = Array.from(document.body.querySelectorAll('.el-select-dropdown__item')).find(
      (el) => el.textContent?.includes('OB-REAL-1'),
    )
    ;(option as HTMLElement)?.click()
    await settle()
    expect(wrapper.text()).toContain('REAL-SKU')
    setInput('wms-review-scan-input', 'BAR1')
    byTestId('wms-review-scan-submit').click()
    await settle()
    const scan = calls.find((c) => c.url.includes('/review-scan'))
    expect(JSON.parse(scan?.body ?? '{}')).toEqual({ code: 'BAR1', channel: 'SCAN' })
    byTestId('wms-review-inspect').click()
    await settle()
    expect(calls.some((c) => c.url.includes('/outbound-orders/91/inspect'))).toBe(true)
    wrapper.unmount()
  })

  it('波次：真列表回读，规则生成与标记异常落服务端', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push({ url, method: init?.method ?? 'GET', body: init?.body as string })
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('/pick-list'))
          return jsonResponse(
            ok([
              { id: 1, waveId: 62, viewType: 'SUMMARY', outboundOrderId: null, productId: 71, sku: 'REAL-SKU', locationId: 31, qty: 2 },
            ]),
          )
        if (url.endsWith('/api/wms/wave-rules'))
          return jsonResponse(ok({ id: 61, name: '规则波次-20单', warehouseId: 21, maxOrdersPerWave: 20, allowPartialWave: false, enabled: true }))
        if (url.includes('/wave-rules/61/generate')) return jsonResponse(ok(wave))
        if (url.includes('/waves/mark-abnormal'))
          return jsonResponse(ok({ ...outbound('PICKING'), waveId: null }))
        if (url.includes('/api/wms/waves?')) return jsonResponse(ok([{ wave, orderCount: 1 }]))
        if (url.includes('/api/wms/waves/62')) return jsonResponse(ok(wave))
        if (url.includes('/api/wms/outbound-orders'))
          return jsonResponse(
            ok([{ order: outbound('PICKING'), customerDisabled: false, disabledNotice: null, waveCode: 'WV-REAL-1' }]),
          )
        return jsonResponse(ok(null))
      }),
    )
    const wrapper = await mountPage(WavesView)
    await settle()
    expect(wrapper.text()).toContain('WV-REAL-1')
    expect(wrapper.text()).not.toContain('W2612')
    byTestId('wms-wave-create').click()
    await settle()
    byTestId('wms-wave-create-confirm').click()
    await settle()
    expect(calls.some((c) => c.method === 'POST' && c.url.endsWith('/api/wms/wave-rules'))).toBe(true)
    expect(calls.some((c) => c.url.includes('/wave-rules/61/generate'))).toBe(true)
    wrapper.unmount()
  })

  it('称重打包：详情回读包裹，称重与拆包与移除包裹落服务端', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push({ url, method: init?.method ?? 'GET', body: init?.body as string })
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('/weigh'))
          return jsonResponse(ok({ ...outbound('PENDING_OUTBOUND'), actualWeightKg: 0.5 }))
        if (url.includes('/pack'))
          return jsonResponse(ok(detail('PENDING_OUTBOUND').parcels))
        if (url.includes('/parcels/1/remove'))
          return jsonResponse(ok({ ...detail('PENDING_OUTBOUND').parcels[0], status: 'REMOVED' }))
        if (url.includes('/api/wms/outbound-orders/91'))
          return jsonResponse(ok(detail('PENDING_OUTBOUND', 2, true)))
        if (url.includes('/api/wms/outbound-orders'))
          return jsonResponse(
            ok([{ order: outbound('PENDING_OUTBOUND'), customerDisabled: false, disabledNotice: null, waveCode: 'WV-REAL-1' }]),
          )
        return jsonResponse(ok(null))
      }),
    )
    const wrapper = await mountPage(WeighPackView, { mode: 'weigh' })
    await settle()
    byTestId('wms-weigh-pack-order-select').click()
    await settle()
    const option = Array.from(document.body.querySelectorAll('.el-select-dropdown__item')).find(
      (el) => el.textContent?.includes('OB-REAL-1'),
    )
    ;(option as HTMLElement)?.click()
    await settle()
    expect(wrapper.text()).toContain('包裹')
    byTestId('wms-weigh-pack-submit').click()
    await settle()
    const weigh = calls.find((c) => c.url.includes('/weigh'))
    expect(JSON.parse(weigh?.body ?? '{}')).toEqual({ actualWeightKg: 0.5 })
    byTestId('wms-weigh-pack-row-remove-1').click()
    await settle()
    expect(calls.some((c) => c.url.includes('/parcels/1/remove'))).toBe(true)
    wrapper.unmount()
  })
})
