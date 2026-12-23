import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import ArrivalScanView from '../views/ArrivalScanView.vue'
import MasterDataView from '../views/MasterDataView.vue'
import PickingView from '../views/PickingView.vue'
import PutawayView from '../views/PutawayView.vue'
import WavesView from '../views/WavesView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * WMS 四页真列表接线（backend §139）：波次/认领/上架改走真列表面去派生，
 * 基础数据产品目录回读尺寸重量（未维护 null 明示不造数）。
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
const customer = { id: 11, code: '5PAE001', name: '真实客户' }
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
const claim = {
  id: 41,
  docNo: 'IC-EXISTING',
  warehouseId: 21,
  trackingNo: 'TRK-OLD',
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

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
  seedSession()
})
afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('WMS 四页真列表 real 模式', { timeout: 30000 }, () => {
  it('到仓：既有认领台账由认领单列表面呈现（非本次会话）', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        calls.push(url)
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('/api/wms/claims?'))
          return jsonResponse(ok({ items: [claim], total: 1, page: 0, size: 50 }))
        throw new Error(url)
      }),
    )
    const wrapper = await mountPage(ArrivalScanView)
    await settle()
    expect(wrapper.text()).toContain('IC-EXISTING')
    expect(wrapper.text()).not.toContain('暂无认领单列表面')
    expect(calls.some((u) => u.includes('/api/wms/claims?warehouseId=21'))).toBe(true)
    wrapper.unmount()
  })

  it('上架：按仓上架单列表面呈现（不逐入库单派生）', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        calls.push(url)
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/api/wms/products')) return jsonResponse(ok([]))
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
        throw new Error(url)
      }),
    )
    const wrapper = await mountPage(PutawayView)
    await settle()
    expect(wrapper.text()).toContain('PA-REAL-1')
    expect(wrapper.text()).toContain('IB-REAL-1')
    expect(calls.some((u) => u.includes('/api/wms/putaway-orders?warehouseId=21'))).toBe(true)
    expect(calls.some((u) => u.includes('/inbound-orders'))).toBe(false)
    wrapper.unmount()
  })

  it('波次/拣货：空波次由波次列表面可见，订单数如实 0', async () => {
    const waveRows = [
      {
        wave: {
          id: 63,
          docNo: 'WV-EMPTY',
          warehouseId: 21,
          type: 'MANUAL',
          ruleName: null,
          status: 'OPEN',
        },
        orderCount: 0,
      },
      {
        wave: {
          id: 62,
          docNo: 'WV-REAL-1',
          warehouseId: 21,
          type: 'RULE',
          ruleName: '规则波次-20单',
          status: 'OPEN',
        },
        orderCount: 1,
      },
    ]
    const outboundRow = {
      order: {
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
        wmsStatus: 'PICKING',
        interceptionStatus: 'NONE',
        reviewed: false,
        actualWeightKg: null,
        labelFileRef: null,
        waveId: 62,
        createdAt: '2026-12-22T01:00:00Z',
      },
      customerDisabled: false,
      disabledNotice: null,
      waveCode: 'WV-REAL-1',
    }
    const stub = () =>
      vi.stubGlobal(
        'fetch',
        vi.fn(async (url: string) => {
          if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
          if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
          if (url.includes('/pick-list')) return jsonResponse(ok([]))
          if (url.includes('/api/wms/waves?')) return jsonResponse(ok(waveRows))
          if (url.includes('/api/wms/outbound-orders')) return jsonResponse(ok([outboundRow]))
          throw new Error(url)
        }),
      )
    stub()
    const waves = await mountPage(WavesView)
    await settle()
    expect(waves.text()).toContain('WV-EMPTY')
    expect(waves.text()).toContain('WV-REAL-1')
    waves.unmount()
    document.body.innerHTML = ''
    stub()
    const picking = await mountPage(PickingView)
    await settle()
    byTestId('wms-picking-wave-select').click()
    await settle()
    const options = Array.from(document.body.querySelectorAll('.el-select-dropdown__item')).map(
      (el) => el.textContent,
    )
    expect(options.join(' ')).toContain('WV-EMPTY')
    picking.unmount()
  })

  it('基础数据：目录尺寸重量回读，未维护 null 明示「未维护」不造数', async () => {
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
        newPending: false,
        lengthCm: 10,
        widthCm: 8,
        heightCm: 5,
        weightKg: 0.5,
      },
      {
        id: 72,
        customerId: 11,
        sku: 'NEW-SKU',
        barcode: null,
        name: '新品',
        status: 'APPROVED',
        kind: 'NORMAL',
        retired: false,
        newPending: true,
        lengthCm: null,
        widthCm: null,
        heightCm: null,
        weightKg: null,
      },
    ]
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
    byTestId('wms-master-data-tab-products').click()
    await settle()
    expect(wrapper.text()).toContain('10×8×5')
    expect(wrapper.text()).toContain('0.5')
    expect(wrapper.text()).toContain('未维护')
    expect(wrapper.text()).not.toContain('目录未返回')
    wrapper.unmount()
  })
})
