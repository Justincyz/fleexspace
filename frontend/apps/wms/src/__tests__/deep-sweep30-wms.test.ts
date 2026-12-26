import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import DashboardBoard from '../components/DashboardBoard.vue'
import ArrivalScanView from '../views/ArrivalScanView.vue'
import DefectiveDisposalView from '../views/DefectiveDisposalView.vue'
import DestroyView from '../views/DestroyView.vue'
import ExceptionsView from '../views/ExceptionsView.vue'
import InterceptionView from '../views/InterceptionView.vue'
import OutboundPendingView from '../views/OutboundPendingView.vue'
import PutawayView from '../views/PutawayView.vue'
import RelabelView from '../views/RelabelView.vue'
import ReturnsView from '../views/ReturnsView.vue'
import SettingsView from '../views/SettingsView.vue'
import StockView from '../views/StockView.vue'
import TransferView from '../views/TransferView.vue'
import TransshipmentView from '../views/TransshipmentView.vue'
import WavesView from '../views/WavesView.vue'
import { session } from '../session'
import { mountPage, seedSession } from './helpers'

/**
 * 深挖三十轮 · WMS 切片③红测：看板守卫/三字段未接通/渠道筛选派生/截单分段/
 * 设置未知态+切仓序号/增量 busy+清输入/写后刷新失败分账/Promise.all 分面/
 * 分页截断逐页拉全+Stock 分页器。
 */
function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}
const ok = <T>(data: T) => ({ code: '0', message: 'ok', data })
const fail = (message: string) => jsonResponse({ code: 'INTERNAL', message, data: null }, 500)
async function settle(ms = 80) {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, ms))
  await flushPromises()
}
function byTestId(id: string): HTMLElement {
  const el = document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
  if (!el) throw new Error(`未找到元素：${id}`)
  return el
}
function maybeTestId(id: string): HTMLElement | null {
  return document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
}
function isDisabled(el: HTMLElement): boolean {
  return (
    (el as HTMLButtonElement).disabled === true ||
    el.classList.contains('is-disabled') ||
    el.getAttribute('aria-disabled') === 'true'
  )
}
function inputOf(testId: string): HTMLInputElement {
  const host = byTestId(testId)
  const input = host.tagName === 'INPUT' ? host : host.querySelector('input')
  if (!input) throw new Error(`未找到输入框：${testId}`)
  return input as HTMLInputElement
}
function setInput(testId: string, value: string) {
  const input = inputOf(testId)
  const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!
  setter.call(input, value)
  input.dispatchEvent(new Event('input', { bubbles: true }))
  input.dispatchEvent(new Event('change', { bubbles: true }))
}
async function pickOption(selectTestId: string, text: string) {
  byTestId(selectTestId).click()
  await settle(60)
  const option = Array.from(document.body.querySelectorAll('.el-select-dropdown__item')).find(
    (el) => el.textContent?.includes(text),
  ) as HTMLElement | undefined
  if (!option) throw new Error(`下拉未找到选项：${text}`)
  option.click()
  await settle(60)
}
function deferred<T>() {
  let resolve!: (v: T) => void
  const promise = new Promise<T>((r) => {
    resolve = r
  })
  return { promise, resolve }
}
function useReal() {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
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
  {
    id: 32,
    code: 'REAL-D01',
    zoneId: 4,
    zoneCode: 'REAL-DEFECT',
    zoneType: 'DEFECTIVE',
    warehouseId: 21,
    enabled: true,
    systemVirtual: false,
  },
]
const product = {
  id: 61,
  customerId: 11,
  sku: 'REAL-SKU',
  barcode: null,
  name: '真实产品',
  status: 'APPROVED',
  kind: 'NORMAL',
  retired: false,
  newPending: false,
}
function outboundRow(channelCode = 'CH-REAL-1', id = 91, docNo = 'OB-REAL-1') {
  return {
    order: {
      id,
      docNo,
      customerId: 11,
      warehouseId: 21,
      channelCode,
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
      wmsStatus: 'PENDING',
      interceptionStatus: 'NONE',
      reviewed: false,
      actualWeightKg: null,
      labelFileRef: null,
      waveId: null,
      createdAt: '2026-12-22T01:00:00Z',
    },
    customerDisabled: false,
    disabledNotice: null,
  }
}
function stockRow(id: number, overrides: Record<string, unknown> = {}) {
  return {
    id,
    customerId: 11,
    warehouseId: 21,
    productId: 61,
    locationId: 32,
    batchNo: '2026-12-01',
    expiryDate: null,
    quality: 'DEFECTIVE',
    qtyTotal: 5,
    qtyAvailable: 5,
    qtyLocked: 0,
    qtyInTransit: 0,
    ...overrides,
  }
}

beforeEach(() => {
  seedSession()
})
afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('深挖三十 · WMS 看板守卫与分面', { timeout: 60000 }, () => {
  const field = {
    key: 'stock_total_qty',
    name: '库存总量',
    category: 'stock',
    categoryLabel: '库存',
    unit: '件',
    formula: '求和',
    defaultSortOrder: 1,
    configurableParams: [],
  }
  it('配置加载失败禁用自定义；values 失败不拖死目录/配置', async () => {
    await mountPage(DashboardBoard, {
      prefix: 'wms',
      scopeLabel: '当前仓库',
      ownerKey: 'a',
      fetchFields: async () => ({ fields: [field] }),
      fetchConfig: async () => {
        throw new Error('配置不可用')
      },
      saveConfig: async () => ({ customized: false, items: [] }),
      fetchValues: async () => ({ values: [] }),
    })
    await settle()
    expect(isDisabled(byTestId('wms-dashboard-customize-open'))).toBe(true)
    document.body.innerHTML = ''
    await mountPage(DashboardBoard, {
      prefix: 'wms',
      scopeLabel: '当前仓库',
      ownerKey: 'a',
      fetchFields: async () => ({ fields: [field] }),
      fetchConfig: async () => ({
        customized: true,
        items: [{ key: 'stock_total_qty', visible: true, sortOrder: 0, params: {} }],
      }),
      saveConfig: async () => ({ customized: true, items: [] }),
      fetchValues: async () => {
        throw new Error('取值不可用')
      },
    })
    await settle()
    expect(byTestId('wms-dashboard-error').textContent).toContain('取值不可用')
    expect(isDisabled(byTestId('wms-dashboard-customize-open'))).toBe(false)
  })
})

describe('深挖三十 · WMS 三字段 real 未接通 + 渠道筛选派生', { timeout: 60000 }, () => {
  it('ArrivalScan 认领图片数量 real 禁用+明示', async () => {
    useReal()
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string, init?: RequestInit) => {
        const url = String(input)
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('/api/wms/arrival-scans'))
          return jsonResponse(
            ok({ found: false, matchType: null, inboundOrderId: null, returnOrderId: null, canCreateClaim: true }),
          )
        if (url.includes('/api/wms/claims')) return jsonResponse(ok({ items: [], total: 0 }))
        throw new Error(`未预期的请求: ${init?.method} ${url}`)
      }),
    )
    await mountPage(ArrivalScanView)
    await settle()
    setInput('wms-arrival-scan-scan-input', 'TRK-UNKNOWN-1')
    byTestId('wms-arrival-scan-scan-submit').click()
    await settle()
    byTestId('wms-arrival-scan-create-claim').click()
    await settle()
    expect(inputOf('wms-arrival-scan-claim-image-count-input').disabled).toBe(true)
    expect(byTestId('wms-arrival-scan-claim-image-real-note').textContent).toContain('未接通')
  })

  it('Waves 分配拣货员 real 禁用+明示，拣货员列呈「—」；客户目录失败波次照常', async () => {
    useReal()
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/api/wms/customers')) return fail('客户目录不可用')
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/api/wms/waves'))
          return jsonResponse(
            ok([
              {
                wave: { id: 62, docNo: 'WV-1', warehouseId: 21, ruleName: '规则', status: 'PICKING' },
                orderCount: 1,
              },
            ]),
          )
        if (url.includes('/api/wms/outbound-orders')) return jsonResponse(ok([outboundRow()]))
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    const wrapper = await mountPage(WavesView)
    await settle()
    expect(wrapper.text()).toContain('WV-1')
    expect(byTestId('wms-waves-error').textContent).toContain('客户目录')
    byTestId('wms-wave-create').click()
    await settle()
    expect(byTestId('wms-wave-create-picker-real-note').textContent).toContain('未接通')
    expect(inputOf('wms-wave-create-picker-select').disabled).toBe(true)
  })

  it('OutboundPending real 渠道选项由行集 distinct 派生，不呈 mock 码', async () => {
    useReal()
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('processing-queue'))
          return jsonResponse(
            ok([outboundRow('CH-REAL-1', 91, 'OB-1'), outboundRow('CH-REAL-2', 92, 'OB-2')]),
          )
        if (url.includes('/api/wms/outbound-orders')) return jsonResponse(ok([]))
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    await mountPage(OutboundPendingView)
    await settle()
    byTestId('wms-outbound-pending-channel-select').click()
    await settle()
    const dropdown = document.body.querySelector('.el-select-dropdown')?.textContent ?? ''
    expect(dropdown).toContain('CH-REAL-1')
    expect(dropdown).toContain('CH-REAL-2')
    expect(dropdown).not.toContain('辰狮')
    await pickOption('wms-outbound-pending-channel-select', 'CH-REAL-2')
    expect(byTestId('wms-outbound-pending-table').textContent).toContain('OB-2')
    expect(byTestId('wms-outbound-pending-table').textContent).not.toContain('OB-1')
  })
})

describe('深挖三十 · WMS 截单分段 + 设置未知态', { timeout: 60000 }, () => {
  it('Interception 确认成功但回库单回读失败：明示已确认请刷新，不报确认失败；目录失败队列照常', async () => {
    useReal()
    let confirmed = false
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string, init?: RequestInit) => {
        const url = String(input)
        if (url.includes('/api/wms/customers')) return fail('客户目录不可用')
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/return-to-stock')) return fail('回库单不可用')
        if (url.includes('/interceptions/7/confirm')) {
          confirmed = true
          return jsonResponse(
            ok({
              id: 7,
              outboundOrderId: 91,
              customerId: 11,
              warehouseId: 21,
              stage: 'PRE_WAVE',
              status: 'COMPLETED',
              completionMode: 'RETURN_TO_STOCK',
              rejectReason: null,
              returnToStockDocNo: 'RTS-1',
              createdAt: '2026-12-22T01:00:00Z',
            }),
          )
        }
        if (url.includes('/interceptions/queue'))
          return jsonResponse(
            ok(
              confirmed
                ? []
                : [
                    {
                      id: 7,
                      outboundOrderId: 91,
                      customerId: 11,
                      warehouseId: 21,
                      stage: 'PRE_WAVE',
                      status: 'REQUESTED',
                      completionMode: null,
                      rejectReason: null,
                      returnToStockDocNo: null,
                      createdAt: '2026-12-22T01:00:00Z',
                    },
                  ],
            ),
          )
        if (url.includes('/api/wms/outbound-orders')) return jsonResponse(ok([outboundRow()]))
        throw new Error(`未预期的请求: ${init?.method} ${url}`)
      }),
    )
    const wrapper = await mountPage(InterceptionView)
    await settle()
    expect(wrapper.text()).toContain('OB-REAL-1')
    expect(byTestId('wms-interception-error').textContent).toContain('客户目录')
    byTestId('wms-interception-row-confirm-7').click()
    await settle()
    const err = byTestId('wms-interception-error').textContent ?? ''
    expect(err).toContain('已确认')
    expect(err).toContain('回库单回读失败')
    expect(err).not.toContain('截单确认失败')
    // 终态已记（已处置表可见）
    expect(byTestId('wms-interception-disposed-table').textContent).toContain('7')
  })

  it('Settings 加载失败开关禁用+状态未知；切仓旧响应不写新仓', async () => {
    useReal()
    session.result!.warehouses.push({
      id: 22,
      code: 'OTHERWH',
      name: '其他仓',
      timeZone: 'UTC',
      currency: 'USD',
    } as never)
    const gate = deferred<Response>()
    let calls = 0
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/api/wms/inbound-settings')) {
          calls += 1
          if (calls === 1) return gate.promise
          return jsonResponse(ok({ warehouseId: 22, allowOverReceipt: true }))
        }
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    await mountPage(SettingsView)
    await settle()
    // 首载未回：禁用+未知
    expect(isDisabled(byTestId('wms-settings-over-receipt-switch'))).toBe(true)
    expect(byTestId('wms-settings-over-receipt-state').textContent).toContain('未知')
    // 切仓：新仓回读开启
    session.currentWarehouseCode = 'OTHERWH'
    await settle()
    expect(byTestId('wms-settings-over-receipt-state').textContent).toContain('已开启')
    // 旧仓迟到响应（关闭）不得覆盖新仓
    gate.resolve(jsonResponse(ok({ warehouseId: 21, allowOverReceipt: false })))
    await settle()
    expect(byTestId('wms-settings-over-receipt-state').textContent).toContain('已开启')
  })

  it('Settings 加载失败后开关仍禁用+未知', async () => {
    useReal()
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        if (String(input).includes('/api/wms/inbound-settings')) return fail('设置不可用')
        throw new Error(`未预期的请求: ${input}`)
      }),
    )
    await mountPage(SettingsView)
    await settle()
    expect(byTestId('wms-settings-error').textContent).toContain('设置不可用')
    expect(isDisabled(byTestId('wms-settings-over-receipt-switch'))).toBe(true)
    expect(byTestId('wms-settings-over-receipt-state').textContent).toContain('未知')
  })
})

describe('深挖三十 · WMS 增量 busy+成功清输入', { timeout: 60000 }, () => {
  it('Transshipment 收货 busy 防双发，成功清收货数回默认', async () => {
    useReal()
    const gate = deferred<Response>()
    let receiveCalls = 0
    let received = 0
    const orderDto = {
      id: 101,
      tenantId: 7,
      docNo: 'TO-1',
      customerId: 11,
      warehouseId: 21,
      destinationType: 'FBA',
      attachmentCount: 0,
      status: 'PARTIALLY_RECEIVED',
      createdAt: '2026-12-07T02:00:00Z',
    }
    const view = () => ({
      order: orderDto,
      lines: [
        {
          line: {
            id: 1001,
            transshipmentOrderId: 101,
            productId: 61,
            sku: 'REAL-SKU',
            boxCount: 5,
            receivedBoxCount: received,
            relabelQty: 0,
            status: 'RECEIVING',
            feeTraceNote: null,
          },
          boxes: [],
        },
      ],
      traces: [],
    })
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string, init?: RequestInit) => {
        const url = String(input)
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('/receive-boxes')) {
          receiveCalls += 1
          const body = JSON.parse(String(init?.body)) as { boxCount: number }
          received += body.boxCount
          return gate.promise
        }
        if (/\/transshipment-orders\/101(\?|$)/.test(url)) return jsonResponse(ok(view()))
        if (url.includes('/api/wms/transshipment-orders')) return jsonResponse(ok([orderDto]))
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    await mountPage(TransshipmentView)
    await settle()
    byTestId('wms-transshipment-row-detail-TO-1').click()
    await settle()
    setInput('wms-transshipment-line-receive-count-1001', '3')
    await settle()
    byTestId('wms-transshipment-line-receive-1001').click()
    byTestId('wms-transshipment-line-receive-1001').click()
    await settle()
    expect(receiveCalls).toBe(1)
    gate.resolve(jsonResponse(ok(orderDto)))
    await settle()
    expect(inputOf('wms-transshipment-line-receive-count-1001').value).toBe('1')
  })

  it('Stock 拆箱 mock 成功清拆箱数', async () => {
    await mountPage(StockView)
    await settle()
    byTestId('wms-stock-tab-boxes').click()
    await settle()
    byTestId('wms-stock-boxes-query').click()
    await settle()
    const countInput = document.body.querySelector<HTMLElement>(
      '[data-testid^="wms-stock-boxes-row-convert-count-"]',
    )
    if (!countInput) throw new Error('未找到拆箱数输入')
    const rowId = countInput.dataset.testid!.replace('wms-stock-boxes-row-convert-count-', '')
    setInput(`wms-stock-boxes-row-convert-count-${rowId}`, '1')
    await settle()
    byTestId(`wms-stock-boxes-row-convert-${rowId}`).click()
    await settle()
    expect(inputOf(`wms-stock-boxes-row-convert-count-${rowId}`).value).toBe('')
  })

  it('Relabel 新建 mock 成功清表单', async () => {
    await mountPage(RelabelView)
    await settle()
    byTestId('wms-relabel-complete-btn-9001').click()
    await settle()
    setInput('wms-relabel-complete-qty-input', '2')
    byTestId('wms-relabel-complete-confirm-btn').click()
    await settle()
    setInput('wms-relabel-create-order-input', '501')
    setInput('wms-relabel-create-line-input', '5011')
    setInput('wms-relabel-create-qty-input', '1')
    setInput('wms-relabel-create-fnsku-input', 'X00TEST')
    await settle()
    byTestId('wms-relabel-create-btn').click()
    await settle()
    expect(maybeTestId('wms-relabel-create-error')?.textContent ?? '').not.toContain('未完成')
    expect(inputOf('wms-relabel-create-order-input').value).toBe('')
    expect(inputOf('wms-relabel-create-fnsku-input').value).toBe('')
  })

  it('Returns 次品处置 mock 成功清表单（处置状态清空）', async () => {
    await mountPage(ReturnsView, { tab: 'defective' })
    await settle()
    await pickOption('wms-returns-defective-order-select', 'RT2612060002')
    await pickOption('wms-returns-defective-state-select', '返修商家')
    setInput('wms-returns-defective-destination-input', '商家售后仓')
    await settle()
    byTestId('wms-returns-defective-submit').click()
    await settle()
    expect(byTestId('wms-returns-defective-result').textContent).toContain('处置完成')
    expect(maybeTestId('wms-returns-defective-destination-input')).toBeNull()
    expect(byTestId('wms-returns-defective-state-select').textContent).not.toContain('返修商家')
  })

  it('Transfer pending 存在时禁用执行移库新建入口，只留重试', async () => {
    useReal()
    const transferDto = {
      id: 77,
      docNo: 'TR-77',
      customerId: 11,
      warehouseId: 21,
      productId: 61,
      fromInventoryId: 500,
      fromLocationId: 31,
      toLocationId: 32,
      fromQuality: 'POSITIVE',
      toQuality: 'DEFECTIVE',
      qty: 1,
      status: 'IN_TRANSIT',
      createdAt: '2026-12-22T01:00:00Z',
    }
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string, init?: RequestInit) => {
        const url = String(input)
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('/api/wms/products')) return jsonResponse(ok([product]))
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/inventory/location-stock'))
          return jsonResponse(
            ok({ items: [stockRow(500, { locationId: 31, quality: 'POSITIVE' })], total: 1 }),
          )
        if (url.includes('/inventory/transfers') && init?.method === 'POST' && url.endsWith('/complete'))
          return fail('完成段不可用')
        if (url.includes('/inventory/transfers') && init?.method === 'POST')
          return jsonResponse(ok(transferDto))
        if (url.includes('/inventory/transfers')) return jsonResponse(ok([]))
        throw new Error(`未预期的请求: ${init?.method} ${url}`)
      }),
    )
    await mountPage(TransferView)
    await settle()
    await pickOption('wms-transfer-source-select', 'REAL-SKU')
    await pickOption('wms-transfer-target-location-select', 'REAL-D01')
    byTestId('wms-transfer-submit').click()
    await settle()
    expect(maybeTestId('wms-transfer-retry-complete')).not.toBeNull()
    expect(isDisabled(byTestId('wms-transfer-submit'))).toBe(true)
    expect(byTestId('wms-transfer-pending-note').textContent).toContain('在途')
  })
})

describe('深挖三十 · WMS 写成功后刷新失败分账', { timeout: 60000 }, () => {
  it('ArrivalScan 认领成功后列表刷新失败：明示已落服务端请手动刷新', async () => {
    useReal()
    let claimsCalls = 0
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string, init?: RequestInit) => {
        const url = String(input)
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('/api/wms/arrival-scans'))
          return jsonResponse(
            ok({ found: false, matchType: null, inboundOrderId: null, returnOrderId: null, canCreateClaim: true }),
          )
        if (url.includes('/api/wms/claims') && init?.method === 'POST')
          return jsonResponse(
            ok({
              id: 9,
              docNo: 'IC-9',
              warehouseId: 21,
              trackingNo: 'TRK-1',
              operationType: 'DIRECT_CREATE',
              customerId: null,
              stagingLocationId: 31,
              remark: null,
              imageUrls: [],
              expiryDate: '2027-01-20',
              status: 'PENDING',
              convertedDocNo: null,
              abnormalLocationId: null,
              createdAt: '2026-12-22T01:00:00Z',
            }),
          )
        if (url.includes('/api/wms/claims')) {
          claimsCalls += 1
          if (claimsCalls > 1) return fail('认领台账不可用')
          return jsonResponse(ok({ items: [], total: 0 }))
        }
        throw new Error(`未预期的请求: ${init?.method} ${url}`)
      }),
    )
    await mountPage(ArrivalScanView)
    await settle()
    setInput('wms-arrival-scan-scan-input', 'TRK-1')
    byTestId('wms-arrival-scan-scan-submit').click()
    await settle()
    byTestId('wms-arrival-scan-create-claim').click()
    await settle()
    byTestId('wms-arrival-scan-dialog-confirm').click()
    await settle()
    const err = byTestId('wms-arrival-scan-error').textContent ?? ''
    expect(err).toContain('已落服务端')
    expect(err).toContain('列表刷新失败')
    expect(err).not.toContain('认领单创建失败')
  })

  it('Putaway 上架成功后刷新失败：明示已落服务端请手动刷新；目录失败台账照常', async () => {
    useReal()
    let listCalls = 0
    const putaway = {
      putawayOrder: { id: 51, docNo: 'PA-1', inboundOrderId: 41, warehouseId: 21, status: 'PENDING' },
      inboundDocNo: 'IB-1',
      customerId: 11,
    }
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string, init?: RequestInit) => {
        const url = String(input)
        if (url.includes('/api/wms/products')) return fail('产品目录不可用')
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/putaway-orders/51/lines') && init?.method === 'POST')
          return jsonResponse(ok({}))
        if (url.includes('/putaway-orders/51/lines'))
          return jsonResponse(
            ok([
              {
                id: 511,
                putawayOrderId: 51,
                productId: 61,
                locationId: 31,
                plannedQty: 2,
                doneQty: 0,
              },
            ]),
          )
        if (url.includes('/complete')) return jsonResponse(ok({}))
        if (url.includes('/api/wms/putaway-orders')) {
          listCalls += 1
          if (listCalls > 1) return fail('上架台账不可用')
          return jsonResponse(ok([putaway]))
        }
        throw new Error(`未预期的请求: ${init?.method} ${url}`)
      }),
    )
    const wrapper = await mountPage(PutawayView)
    await settle()
    expect(wrapper.text()).toContain('PA-1')
    expect(byTestId('wms-putaway-error').textContent).toContain('产品目录')
    const row = wrapper.findAll('.el-table__row')[0]
    await row!.trigger('click')
    await settle()
    const submit = document.body.querySelector<HTMLElement>(
      '[data-testid^="wms-putaway-row-submit-"]',
    )
    if (!submit) throw new Error('未找到上架提交按钮')
    submit.click()
    await settle()
    const err = byTestId('wms-putaway-error').textContent ?? ''
    expect(err).toContain('已落服务端')
    expect(err).toContain('刷新失败')
    expect(err).not.toContain('上架提交失败')
  })

  it('Exceptions 移入异常区成功但队列刷新失败：成功不被吞、明示已落服务端', async () => {
    useReal()
    let queueCalls = 0
    const item = {
      source: 'SITE',
      sourceId: 31,
      docNo: 'EX-1',
      type: 'DAMAGED',
      status: 'PENDING',
      queue: 'OPEN',
      customerId: 11,
      trackingNo: 'TRK-EX',
      productId: 61,
      qty: 1,
      locationCode: 'REAL-A01',
      refDocNo: null,
      registeredAt: '2026-12-22T01:00:00Z',
      dispositionCode: null,
    }
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string, init?: RequestInit) => {
        const url = String(input)
        if (url.includes('/disposition-states')) return jsonResponse(ok([]))
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('/api/wms/products')) return jsonResponse(ok([product]))
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/move-to-abnormal') || url.includes('/move')) return jsonResponse(ok({}))
        if (url.includes('/api/wms/exception-parcels')) {
          if (init?.method === 'POST') return jsonResponse(ok({}))
          queueCalls += 1
          if (queueCalls > 1) return fail('异常队列不可用')
          return jsonResponse(ok([item]))
        }
        throw new Error(`未预期的请求: ${init?.method} ${url}`)
      }),
    )
    await mountPage(ExceptionsView)
    await settle()
    const moveBtn = document.body.querySelector<HTMLElement>(
      '[data-testid^="wms-exceptions-row-move-"]',
    )
    if (!moveBtn) throw new Error('未找到移入异常区按钮')
    moveBtn.click()
    await settle()
    const err = byTestId('wms-exceptions-error').textContent ?? ''
    expect(err).toContain('已落服务端')
    expect(err).toContain('刷新失败')
    expect(document.body.textContent).toContain('已移入异常区')
  })
})

describe('深挖三十 · WMS Promise.all 分面与分页截断', { timeout: 60000 }, () => {
  it('Destroy 目录失败不灭销毁台账', async () => {
    useReal()
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/api/wms/products')) return fail('产品目录不可用')
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/defective-disposals'))
          return jsonResponse(
            ok([
              {
                id: 3,
                docNo: 'DSP-1',
                inventoryId: 500,
                productId: 61,
                locationId: 32,
                qty: 1,
                destination: '销毁',
                remark: null,
                status: 'PENDING_APPROVAL',
                operator: 'op',
                approver: null,
                requestedAt: '2026-12-22T01:00:00Z',
                executedAt: null,
              },
            ]),
          )
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    const wrapper = await mountPage(DestroyView)
    await settle()
    expect(wrapper.text()).toContain('DSP-1')
    expect(byTestId('wms-destroy-error').textContent).toContain('产品目录')
  })

  it('DefectiveDisposal 库存行选择器逐页拉全（total 250 > 200）', async () => {
    useReal()
    const pages: number[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = new URL(String(input))
        if (url.pathname === '/api/wms/customers') return jsonResponse(ok([customer]))
        if (url.pathname === '/api/wms/products') return jsonResponse(ok([product]))
        if (url.pathname === '/api/wms/locations') return jsonResponse(ok(locations))
        if (url.pathname === '/api/wms/inventory/location-stock') {
          const page = Number(url.searchParams.get('page') ?? 0)
          const size = Number(url.searchParams.get('size') ?? 200)
          pages.push(page)
          const items = Array.from({ length: Math.min(size, 250 - page * size) }, (_, i) =>
            stockRow(page * size + i + 1, { batchNo: `B-${page * size + i + 1}` }),
          )
          return jsonResponse(ok({ items, total: 250 }))
        }
        if (url.pathname.includes('defective-disposals')) return jsonResponse(ok([]))
        if (url.pathname.includes('disposition-states')) return jsonResponse(ok([]))
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    await mountPage(DefectiveDisposalView)
    await settle()
    expect(pages).toContain(1)
    const select = document.body.querySelector<HTMLElement>(
      '[data-testid="wms-disposition-apply-row-select"]',
    )
    if (select) {
      select.click()
      await settle()
      expect(document.body.textContent).toContain('B-250')
    }
  })

  it('Transfer 库存行选择器逐页拉全', async () => {
    useReal()
    const pages: number[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = new URL(String(input))
        if (url.pathname === '/api/wms/customers') return jsonResponse(ok([customer]))
        if (url.pathname === '/api/wms/products') return jsonResponse(ok([product]))
        if (url.pathname === '/api/wms/locations') return jsonResponse(ok(locations))
        if (url.pathname === '/api/wms/inventory/location-stock') {
          const page = Number(url.searchParams.get('page') ?? 0)
          const size = Number(url.searchParams.get('size') ?? 200)
          pages.push(page)
          const items = Array.from({ length: Math.min(size, 210 - page * size) }, (_, i) =>
            stockRow(page * size + i + 1, { quality: 'POSITIVE', batchNo: `B-${page * size + i + 1}` }),
          )
          return jsonResponse(ok({ items, total: 210 }))
        }
        if (url.pathname === '/api/wms/inventory/transfers') return jsonResponse(ok([]))
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    await mountPage(TransferView)
    await settle()
    expect(pages).toContain(1)
    byTestId('wms-transfer-source-select').click()
    await settle()
    expect(document.body.textContent).toContain('B-210')
  })

  it('Stock 可调整行逐页拉全 + 库位库存分页器翻页下发 page=1', async () => {
    useReal()
    const stockPages: number[] = []
    const locPages: number[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = new URL(String(input))
        if (url.pathname === '/api/wms/customers') return jsonResponse(ok([customer]))
        if (url.pathname === '/api/wms/products') return jsonResponse(ok([product]))
        if (url.pathname === '/api/wms/locations') return jsonResponse(ok(locations))
        if (url.pathname === '/api/wms/inventory/location-stock') {
          const page = Number(url.searchParams.get('page') ?? 0)
          const size = Number(url.searchParams.get('size') ?? 50)
          if (size === 200) {
            stockPages.push(page)
            const items = Array.from({ length: Math.min(size, 205 - page * size) }, (_, i) =>
              stockRow(page * size + i + 1, { quality: 'POSITIVE', batchNo: `B-${page * size + i + 1}` }),
            )
            return jsonResponse(ok({ items, total: 205 }))
          }
          locPages.push(page)
          const items = Array.from({ length: Math.min(size, 60 - page * size) }, (_, i) =>
            stockRow(page * size + i + 1, { quality: 'POSITIVE', batchNo: `L-${page * size + i + 1}` }),
          )
          return jsonResponse(ok({ items, total: 60 }))
        }
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    await mountPage(StockView)
    await settle()
    const openTab = async (label: string) => {
      const header = [...document.body.querySelectorAll<HTMLElement>('.el-tabs__item')].find(
        (el) => el.textContent?.trim() === label,
      )
      if (!header) throw new Error(`未找到页签：${label}`)
      header.click()
      await settle()
    }
    // 调整页签触发可调整行加载
    await openTab('库存调整')
    expect(stockPages).toContain(1)
    // 库位库存分页器
    await openTab('库位库存')
    byTestId('wms-stock-locations-query').click()
    await settle()
    expect(byTestId('wms-stock-locations-total').textContent).toContain('60')
    const pager = byTestId('wms-stock-locations-pagination')
    const next = pager.querySelector<HTMLElement>('.btn-next')
    if (!next) throw new Error('未找到分页下一页')
    next.click()
    await settle()
    expect(locPages).toContain(1)
    expect(byTestId('wms-stock-locations-table').textContent).toContain('L-51')
  })

  it('Destroy 按产品+库位逐页查找次品行（第 2 页才有）', async () => {
    useReal()
    let disposalPosted = false
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string, init?: RequestInit) => {
        const url = new URL(String(input))
        if (url.pathname === '/api/wms/locations') return jsonResponse(ok(locations))
        if (url.pathname === '/api/wms/products') return jsonResponse(ok([product]))
        if (url.pathname === '/api/wms/inventory/location-stock') {
          const page = Number(url.searchParams.get('page') ?? 0)
          const size = Number(url.searchParams.get('size') ?? 200)
          const items =
            page === 0
              ? Array.from({ length: size }, (_, i) =>
                  stockRow(i + 1, { quality: 'POSITIVE', qtyAvailable: 0 }),
                )
              : [stockRow(999, { quality: 'DEFECTIVE', qtyAvailable: 3 })]
          return jsonResponse(ok({ items, total: size + 1 }))
        }
        if (url.pathname.includes('defective-disposals')) {
          if (init?.method === 'POST') {
            disposalPosted = true
            return jsonResponse(ok({ id: 1, docNo: 'DSP-NEW', status: 'PENDING_APPROVAL' }))
          }
          return jsonResponse(ok([]))
        }
        throw new Error(`未预期的请求: ${init?.method} ${url}`)
      }),
    )
    await mountPage(DestroyView)
    await settle()
    setInput('wms-destroy-sku-input', 'REAL-SKU')
    await pickOption('wms-destroy-location-select', 'REAL-D01')
    byTestId('wms-destroy-confirm-checkbox').click()
    await settle()
    byTestId('wms-destroy-submit').click()
    await settle()
    expect(disposalPosted).toBe(true)
  })
})
