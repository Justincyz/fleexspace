import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import ArrivalScanView from '../views/ArrivalScanView.vue'
import InterceptionView from '../views/InterceptionView.vue'
import MasterDataView from '../views/MasterDataView.vue'
import NewProductView from '../views/NewProductView.vue'
import PutawayView from '../views/PutawayView.vue'
import QuickOutboundView from '../views/QuickOutboundView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * WMS 工作站页接线一：到仓/上架/新品/基础数据/截单/快捷出库 real 数据与动作。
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
const customer = {
  id: 11,
  code: '5PAE001',
  name: '真实客户',
  company: '真实客户',
  country: 'CN',
  adminAccount: 'x',
  usableWarehouseIds: [21],
  productReviewExempt: false,
  status: 'ACTIVE',
  balances: {},
  creditLimit: 0,
  creditExpiry: null,
  warningBalance: 0,
  orderLimitAmount: 0,
  frozenAmount: 0,
}
const locations = [
  {
    id: 31,
    code: 'REAL-A01',
    zoneId: 3,
    zoneCode: 'REAL-ZONE',
    zoneType: 'POSITIVE',
    warehouseId: 21,
    enabled: true,
    systemVirtual: false,
  },
]
const products = [
  {
    id: 71,
    customerId: 11,
    sku: 'REAL-SKU',
    barcode: 'BAR1',
    name: '真实产品',
    status: 'APPROVED',
    kind: 'NORMAL',
    retired: false,
    newPending: true,
    lengthCm: 10,
    widthCm: 8,
    heightCm: 5,
    weightKg: 0.5,
  },
]
const outbound = {
  id: 91,
  docNo: 'OB-REAL-1',
  customerId: 11,
  warehouseId: 21,
  channelCode: 'CH1',
  channelType: 'EXPRESS',
  recipientName: '收件人',
  recipientCountry: 'US',
  recipientState: 'CA',
  recipientCity: 'LA',
  recipientAddress: 'x',
  recipientZip: '90001',
  addressType: null,
  currency: 'USD',
  omsStatus: 'WAREHOUSE_PROCESSING',
  wmsStatus: 'PENDING_OUTBOUND',
  interceptionStatus: 'NONE',
  reviewed: true,
  actualWeightKg: 1,
  labelFileRef: null,
  waveId: null,
  createdAt: '2026-12-22T01:00:00Z',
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

describe('WMS 工作站页接线一 real 模式', { timeout: 30000 }, () => {
  it('到仓：服务端扫码未命中后创建认领单并呈现回读', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    let createdClaim: unknown = null
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push({ url, method: init?.method ?? 'GET', body: init?.body as string })
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('/api/wms/claims?'))
          return jsonResponse(
            ok({ items: createdClaim ? [createdClaim] : [], total: createdClaim ? 1 : 0, page: 0, size: 50 }),
          )
        if (url.includes('/api/wms/arrival-scans'))
          return jsonResponse(
            ok({
              found: false,
              matchType: 'NONE',
              inboundOrderId: null,
              returnOrderId: null,
              canCreateClaim: true,
            }),
          )
        if (url.endsWith('/api/wms/claims')) {
          createdClaim = {
              id: 41,
              docNo: 'IC-REAL-1',
              warehouseId: 21,
              trackingNo: 'TRK-REAL',
              operationType: 'DIRECT_CREATE',
              customerId: null,
              stagingLocationId: 31,
              remark: null,
              imageUrls: [],
              expiryDate: '2027-01-21',
              status: 'PENDING_CLAIM',
              abnormalLocationId: null,
              expiredAt: null,
              convertedDocNo: null,
              createdAt: '2026-12-22T01:00:00Z',
          }
          return jsonResponse(ok(createdClaim))
        }
        throw new Error(url)
      }),
    )
    const wrapper = await mountPage(ArrivalScanView)
    await settle()
    expect(wrapper.find('[data-testid="wms-arrival-scan-real-note"]').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('IC2612010RS')
    const host = byTestId('wms-arrival-scan-scan-input')
    const input = (
      host.tagName === 'INPUT' ? host : host.querySelector('input')
    ) as HTMLInputElement
    input.value = 'TRK-REAL'
    input.dispatchEvent(new Event('input', { bubbles: true }))
    byTestId('wms-arrival-scan-scan-submit').click()
    await settle()
    byTestId('wms-arrival-scan-create-claim').click()
    await settle()
    byTestId('wms-arrival-scan-dialog-confirm').click()
    await settle()
    expect(wrapper.text()).toContain('IC-REAL-1')
    expect(
      calls.some((c) => c.url.includes('/arrival-scans?warehouseId=21&barcode=TRK-REAL')),
    ).toBe(true)
    expect(JSON.parse(calls.find((c) => c.method === 'POST' && c.url.endsWith('/claims'))!.body!)).toMatchObject({
      warehouseId: 21,
      trackingNo: 'TRK-REAL',
      stagingLocationId: 31,
    })
  })

  it('上架：按仓真列表呈现上架单，选行拉明细并提交 complete-line', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push(`${init?.method ?? 'GET'} ${url}`)
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/api/wms/products')) return jsonResponse(ok(products))
        if (url.includes('/putaway-orders/51/lines'))
          return jsonResponse(
            ok([
              {
                id: 61,
                putawayOrderId: 51,
                productId: 71,
                plannedQty: 2,
                doneQty: 0,
                locationId: 31,
                asBox: false,
                qtyPerBox: null,
                boxBarcode: null,
              },
            ]),
          )
        if (url.includes('/api/wms/putaway-orders?'))
          return jsonResponse(
            ok([
              {
                putawayOrder: {
                  id: 51,
                  docNo: 'PA-REAL-1',
                  inboundOrderId: 41,
                  inboundBoxId: null,
                  topup: false,
                  status: 'PENDING',
                },
                inboundDocNo: 'IB-REAL-1',
                customerId: 11,
              },
            ]),
          )
        if (url.includes('/complete-line'))
          return jsonResponse(ok({ id: 61, doneQty: 2, plannedQty: 2 }))
        throw new Error(url)
      }),
    )
    const wrapper = await mountPage(PutawayView)
    await settle()
    expect(wrapper.text()).toContain('PA-REAL-1')
    expect(wrapper.find('[data-testid="wms-putaway-real-note"]').exists()).toBe(false)
    ;(wrapper.findAll('.el-table__row')[0].element as HTMLElement).click()
    await settle()
    expect(wrapper.text()).toContain('REAL-SKU')
    byTestId('wms-putaway-row-submit-REAL-SKU').click()
    await settle()
    expect(
      calls.some((c) => c.includes('POST http://api.test/api/wms/putaway-orders/51/complete-line')),
    ).toBe(true)
  })

  it('新品：待维护列表与 maintain 落服务端', async () => {
    const calls: string[] = []
    let maintained = false
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push(`${init?.method ?? 'GET'} ${url}`)
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('/new-products/pending'))
          return jsonResponse(
            ok(
              maintained
                ? []
                : [
                    {
                      ...products[0],
                      lengthCm: 10,
                      widthCm: 8,
                      heightCm: 5,
                      weightKg: 0.5,
                      declaredPrice: 1,
                      origin: 'CN',
                      type: 'NORMAL',
                      reviewReason: null,
                    },
                  ],
            ),
          )
        if (url.includes('/new-products/71/maintain')) {
          maintained = true
          return jsonResponse(ok({ ...products[0], newPending: false }))
        }
        throw new Error(url)
      }),
    )
    const wrapper = await mountPage(NewProductView)
    await settle()
    expect(wrapper.text()).toContain('REAL-SKU')
    ;(wrapper.findAll('.el-table__row')[0].element as HTMLElement).click()
    await settle()
    byTestId('wms-new-product-submit').click()
    await settle()
    expect(
      calls.some((c) => c.includes('POST http://api.test/api/wms/new-products/71/maintain')),
    ).toBe(true)
    expect(wrapper.text()).toContain('当前无待维护新品')
  })

  it('基础数据：库区/库位/产品均来自目录端点，尺寸重量回读', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/api/wms/products')) return jsonResponse(ok(products))
        throw new Error(url)
      }),
    )
    const wrapper = await mountPage(MasterDataView)
    await settle()
    expect(wrapper.text()).toContain('REAL-ZONE')
    expect(wrapper.find('[data-testid="wms-master-data-real-note"]').exists()).toBe(false)
    byTestId('wms-master-data-tab-products').click()
    await settle()
    expect(wrapper.text()).toContain('REAL-SKU')
    expect(wrapper.text()).toContain('10×8×5')
    expect(wrapper.text()).not.toContain('目录未返回')
  })

  it('截单：队列确认后拉回库单呈现', async () => {
    let confirmed = false
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/api/wms/outbound-orders?'))
          return jsonResponse(
            ok([
              { order: outbound, customerDisabled: false, disabledNotice: null, waveCode: null },
            ]),
          )
        if (url.includes('/interceptions/queue'))
          return jsonResponse(
            ok(
              confirmed
                ? []
                : [
                    {
                      id: 81,
                      docNo: 'ICPT-REAL',
                      outboundOrderId: 91,
                      customerId: 11,
                      warehouseId: 21,
                      stage: 'PICKED',
                      status: 'REQUESTED',
                      completionMode: null,
                      returnToStockDocNo: null,
                      reason: '截单',
                      rejectReason: null,
                      createdAt: '2026-12-22T01:00:00Z',
                    },
                  ],
            ),
          )
        if (url.includes('/interceptions/81/confirm')) {
          confirmed = true
          return jsonResponse(
            ok({
              id: 81,
              docNo: 'ICPT-REAL',
              outboundOrderId: 91,
              customerId: 11,
              warehouseId: 21,
              stage: 'PICKED',
              status: 'COMPLETED',
              completionMode: 'RETURN_TO_STOCK',
              returnToStockDocNo: 'RTS-REAL',
              reason: '截单',
              rejectReason: null,
            }),
          )
        }
        if (url.includes('/interceptions/81/return-to-stock'))
          return jsonResponse(
            ok({
              order: {
                id: 101,
                docNo: 'RTS-REAL',
                interceptionRequestId: 81,
                interceptionDocNo: 'ICPT-REAL',
                outboundOrderId: 91,
                warehouseId: 21,
                status: 'COMPLETED',
              },
              lines: [
                {
                  id: 111,
                  returnOrderId: 101,
                  productId: 71,
                  sku: 'REAL-SKU',
                  qty: 2,
                  locationId: 31,
                  inventoryId: 121,
                },
              ],
            }),
          )
        throw new Error(`${init?.method} ${url}`)
      }),
    )
    const wrapper = await mountPage(InterceptionView)
    await settle()
    expect(wrapper.text()).toContain('OB-REAL-1')
    byTestId('wms-interception-row-confirm-81').click()
    await settle()
    expect(wrapper.text()).toContain('RTS-REAL')
    expect(wrapper.text()).toContain('REAL-A01')
  })

  it('快捷出库：真实候选单确认后调用 quick-complete 并重载', async () => {
    const calls: string[] = []
    let shipped = false
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push(`${init?.method ?? 'GET'} ${url}`)
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('/quick-complete')) {
          shipped = true
          return jsonResponse(ok({ ...outbound, wmsStatus: 'SHIPPED' }))
        }
        if (url.includes('/api/wms/outbound-orders?'))
          return jsonResponse(
            ok(
              shipped
                ? []
                : [
                    {
                      order: outbound,
                      customerDisabled: false,
                      disabledNotice: null,
                      waveCode: null,
                    },
                  ],
            ),
          )
        throw new Error(url)
      }),
    )
    const wrapper = await mountPage(QuickOutboundView)
    await settle()
    expect(wrapper.text()).toContain('OB-REAL-1')
    byTestId('wms-quick-outbound-row-submit-OB-REAL-1').click()
    await settle()
    const confirm = Array.from(document.body.querySelectorAll('button')).find((b) =>
      b.textContent?.includes('确认出库'),
    )
    confirm?.click()
    await settle()
    expect(
      calls.some((c) =>
        c.includes('POST http://api.test/api/wms/outbound-orders/91/quick-complete'),
      ),
    ).toBe(true)
    expect(wrapper.text()).not.toContain('OB-REAL-1')
  })
})
