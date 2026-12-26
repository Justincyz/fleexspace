import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import ArrivalScanView from '../views/ArrivalScanView.vue'
import DestroyView from '../views/DestroyView.vue'
import HomeView from '../views/HomeView.vue'
import LoginView from '../views/LoginView.vue'
import PickingView from '../views/PickingView.vue'
import PutawayView from '../views/PutawayView.vue'
import ReturnsView from '../views/ReturnsView.vue'
import ReviewView from '../views/ReviewView.vue'
import WavesView from '../views/WavesView.vue'
import WeighPackView from '../views/WeighPackView.vue'
import { session } from '../session'
import { mountPage, seedSession } from './helpers'

/**
 * 深挖二十八轮 · WMS 切片红测：
 * 退件前三页签 real 明示未接通+禁用动作 / 拣货切波次清行+seq+失败禁用完成 /
 * 波次完成拣货主管确认二次确认 / 复核·称重打包 busy 守卫+扫码即清+截单禁用 /
 * 上架 pick 竞态回写校验+submitLine 防双击 / 到仓 match 失效+快照+busy+空码 /
 * 登录重入 / 首页 forbidden 切仓与成功清除 / 销毁成功清表单。
 */
function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}
const ok = <T>(data: T) => ({ code: '0', message: 'ok', data })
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
function inputOf(testId: string): HTMLInputElement {
  const host = byTestId(testId)
  const input = host.tagName === 'INPUT' ? (host as HTMLInputElement) : host.querySelector('input')
  if (!input) throw new Error(`未找到输入框：${testId}`)
  return input as HTMLInputElement
}
function setInput(testId: string, value: string) {
  const input = inputOf(testId)
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
}
function isDisabled(testId: string): boolean {
  const el = byTestId(testId)
  return (
    (el as HTMLButtonElement).disabled === true ||
    el.classList.contains('is-disabled') ||
    el.getAttribute('aria-disabled') === 'true'
  )
}
async function pickOption(selectTestId: string, text: string) {
  byTestId(selectTestId).click()
  await settle(60)
  const option = Array.from(document.body.querySelectorAll('.el-select-dropdown__item')).find(
    (el) => el.textContent?.includes(text) && (el as HTMLElement).offsetParent !== null,
  )
  const fallback = Array.from(document.body.querySelectorAll('.el-select-dropdown__item')).find(
    (el) => el.textContent?.includes(text),
  )
  const target = (option ?? fallback) as HTMLElement | undefined
  if (!target) throw new Error(`下拉未找到选项：${text}`)
  target.click()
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
function outbound(overrides: Record<string, unknown> = {}) {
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
    wmsStatus: 'PICKING',
    interceptionStatus: 'NONE',
    reviewed: false,
    actualWeightKg: null,
    labelFileRef: null,
    waveId: 62,
    createdAt: '2026-12-22T01:00:00Z',
    ...overrides,
  }
}
function detail(wmsStatus: string, overrides: Record<string, unknown> = {}) {
  return {
    order: outbound({ wmsStatus, ...overrides }),
    customerDisabled: false,
    disabledNotice: null,
    lines: [
      {
        id: 1,
        outboundOrderId: 91,
        productId: 71,
        sku: 'REAL-SKU',
        requestedQty: 2,
        confirmedQty: 2,
        reviewedQty: 0,
      },
    ],
    parcels: [
      {
        id: 1,
        outboundOrderId: 91,
        parcelNo: 1,
        weightKg: 0.5,
        lengthCm: 10,
        widthCm: 8,
        heightCm: 5,
        trackingNo: null,
        status: 'PACKED',
      },
    ],
    waveCode: 'WV-REAL-1',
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

describe('深挖二十八轮 WMS 切片', { timeout: 60000 }, () => {
  it('退件 real：前三页签已接通服务端列表，登记/清点/上架动作可用；次品处置页签无此提示（深挖三十四轮同步）', async () => {
    useReal()
    const order = (id: number, docNo: string, status: string) => ({
      id,
      docNo,
      trackingNo: `TN${id}`,
      customerId: 1,
      warehouseId: 1,
      status,
      arrivalStatus: 'ARRIVED',
    })
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/api/wms/return-orders/'))
          return jsonResponse(
            ok({
              order: order(
                url.endsWith('/1') ? 1 : 2,
                url.endsWith('/1') ? 'RT-REAL-1' : 'RT-REAL-2',
                url.endsWith('/1') ? 'RECEIVED' : 'COUNTED',
              ),
              lines: [
                {
                  id: 11,
                  productId: 41,
                  forecastQty: 3,
                  countedGoodQty: 2,
                  countedDefectiveQty: 1,
                  goodProcessed: false,
                  defectiveProcessed: false,
                },
              ],
            }),
          )
        if (url.includes('/api/wms/return-orders'))
          return jsonResponse(
            ok({
              items: [order(1, 'RT-REAL-1', 'RECEIVED'), order(2, 'RT-REAL-2', 'COUNTED')],
              total: 2,
              page: 0,
              size: 50,
            }),
          )
        return jsonResponse(ok([]))
      }),
    )
    const wrapper = await mountPage(ReturnsView)
    await settle()
    const note = byTestId('wms-returns-real-note')
    expect(note.textContent).toContain('已接通真实服务')
    expect(note.textContent).not.toContain('演示数据')
    expect(isDisabled('wms-returns-row-count-RT-REAL-1')).toBe(false)
    expect(isDisabled('wms-returns-row-putaway-RT-REAL-2')).toBe(false)
    expect(inputOf('wms-returns-row-good-qty-input-RT-REAL-1').disabled).toBe(false)
    wrapper.unmount()
    document.body.innerHTML = ''
    // 次品处置页签已接真：不呈现未接通提示
    const defective = await mountPage(ReturnsView, { tab: 'defective' })
    await settle()
    expect(maybeTestId('wms-returns-real-note')).toBeNull()
    defective.unmount()
  })

  it('退件 mock：无 real-note，清点/上架动作可用', async () => {
    const wrapper = await mountPage(ReturnsView)
    await settle()
    expect(maybeTestId('wms-returns-real-note')).toBeNull()
    expect(isDisabled('wms-returns-row-count-RT2612060001')).toBe(false)
    expect(isDisabled('wms-returns-row-putaway-RT2612060002')).toBe(false)
    wrapper.unmount()
  })

  it('拣货 real：切波次即清旧行与勾选，seq 校验丢弃迟到响应', async () => {
    useReal()
    const waveA = {
      id: 62,
      docNo: 'WV-REAL-1',
      warehouseId: 21,
      type: 'RULE',
      ruleName: null,
      status: 'OPEN',
    }
    const waveB = {
      id: 63,
      docNo: 'WV-REAL-2',
      warehouseId: 21,
      type: 'RULE',
      ruleName: null,
      status: 'OPEN',
    }
    const lineA = [
      {
        id: 1,
        waveId: 62,
        viewType: 'SUMMARY',
        outboundOrderId: null,
        productId: 71,
        sku: 'SKU-AAA',
        locationId: 31,
        qty: 2,
      },
    ]
    const lineB = [
      {
        id: 2,
        waveId: 63,
        viewType: 'SUMMARY',
        outboundOrderId: null,
        productId: 72,
        sku: 'SKU-BBB',
        locationId: 31,
        qty: 3,
      },
    ]
    let manual = false
    const pending: Array<{ waveId: number; resolve: (r: Response) => void }> = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('/pick-list')) {
          const waveId = url.includes('/waves/63/') ? 63 : 62
          if (manual) {
            const d = deferred<Response>()
            pending.push({ waveId, resolve: d.resolve })
            return d.promise
          }
          return jsonResponse(ok(waveId === 63 ? lineB : lineA))
        }
        if (url.includes('/api/wms/waves?'))
          return jsonResponse(
            ok([
              { wave: waveA, orderCount: 1 },
              { wave: waveB, orderCount: 1 },
            ]),
          )
        if (url.includes('/api/wms/outbound-orders'))
          return jsonResponse(
            ok([
              {
                order: outbound({}),
                customerDisabled: false,
                disabledNotice: null,
                waveCode: 'WV-REAL-1',
              },
              {
                order: outbound({ id: 92, docNo: 'OB-REAL-2', waveId: 63 }),
                customerDisabled: false,
                disabledNotice: null,
                waveCode: 'WV-REAL-2',
              },
            ]),
          )
        return jsonResponse(ok(null))
      }),
    )
    const wrapper = await mountPage(PickingView)
    await settle()
    expect(wrapper.text()).toContain('SKU-AAA')
    byTestId('wms-picking-row-confirm-OB-REAL-1-SKU-AAA-REAL-A01').click()
    await settle()
    expect(inputOf('wms-picking-row-confirm-OB-REAL-1-SKU-AAA-REAL-A01').checked).toBe(true)
    // 切波次：加载未回前旧行即清、完成禁用
    manual = true
    await pickOption('wms-picking-wave-select', 'WV-REAL-2')
    expect(wrapper.text()).not.toContain('SKU-AAA')
    expect(isDisabled('wms-picking-complete')).toBe(true)
    pending.find((p) => p.waveId === 63)?.resolve(jsonResponse(ok(lineB)))
    await settle()
    expect(wrapper.text()).toContain('SKU-BBB')
    expect(inputOf('wms-picking-row-confirm-OB-REAL-2-SKU-BBB-REAL-A01').checked).toBe(false)
    expect(isDisabled('wms-picking-complete')).toBe(false)
    // seq：切回 A（挂起）再切 B（挂起），B 先回、A 迟到不得覆盖
    pending.length = 0
    await pickOption('wms-picking-wave-select', 'WV-REAL-1')
    await pickOption('wms-picking-wave-select', 'WV-REAL-2')
    pending.find((p) => p.waveId === 63)?.resolve(jsonResponse(ok(lineB)))
    await settle()
    expect(wrapper.text()).toContain('SKU-BBB')
    pending.find((p) => p.waveId === 62)?.resolve(jsonResponse(ok(lineA)))
    await settle()
    expect(wrapper.text()).toContain('SKU-BBB')
    expect(wrapper.text()).not.toContain('SKU-AAA')
    wrapper.unmount()
  })

  it('拣货 real：清单加载失败禁用完成拣货', async () => {
    useReal()
    const waveA = {
      id: 62,
      docNo: 'WV-REAL-1',
      warehouseId: 21,
      type: 'RULE',
      ruleName: null,
      status: 'OPEN',
    }
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('/pick-list'))
          return jsonResponse({ code: 'INTERNAL', message: '清单服务不可用', data: null }, 500)
        if (url.includes('/api/wms/waves?'))
          return jsonResponse(ok([{ wave: waveA, orderCount: 1 }]))
        if (url.includes('/api/wms/outbound-orders'))
          return jsonResponse(
            ok([
              {
                order: outbound({}),
                customerDisabled: false,
                disabledNotice: null,
                waveCode: 'WV-REAL-1',
              },
            ]),
          )
        return jsonResponse(ok(null))
      }),
    )
    const wrapper = await mountPage(PickingView)
    await settle()
    expect(byTestId('wms-picking-error').textContent).toContain('拣货清单加载失败')
    expect(isDisabled('wms-picking-complete')).toBe(true)
    wrapper.unmount()
  })

  it('波次 mock：完成拣货二次确认明示未逐行勾选主管确认口径，取消不完成、确认才完成', async () => {
    const wrapper = await mountPage(WavesView)
    await settle()
    const row = wrapper.findAll('.el-table__row').find((r) => r.text().includes('W2612060001'))
    ;(row!.element as HTMLElement).click()
    await settle()
    byTestId('wms-wave-complete-picking').click()
    await settle()
    const dialog = byTestId('wms-wave-complete-picking-confirm-dialog')
    expect(dialog.textContent).toContain('未逐行勾选')
    expect(dialog.textContent).toContain('主管确认')
    const cancel = [...dialog.querySelectorAll('button')].find((b) => b.textContent === '取消')
    cancel!.click()
    await settle()
    expect(wrapper.text()).toContain('拣货中')
    expect(wrapper.text()).not.toContain('已拣货')
    byTestId('wms-wave-complete-picking').click()
    await settle()
    const dialog2 = byTestId('wms-wave-complete-picking-confirm-dialog')
    const confirm = [...dialog2.querySelectorAll('button')].find((b) =>
      b.textContent?.includes('确认完成'),
    )
    confirm!.click()
    await settle()
    expect(wrapper.text()).toContain('已拣货')
    wrapper.unmount()
  })

  it('复核 real：扫码提交即清输入，busy 期间按钮禁用且重复提交只发一次', async () => {
    useReal()
    const calls: string[] = []
    const scanGate = deferred<Response>()
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push(`${init?.method ?? 'GET'} ${url}`)
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('/review-scan')) return scanGate.promise
        if (url.includes('/api/wms/outbound-orders/91'))
          return jsonResponse(ok(detail('PENDING_REVIEW')))
        if (url.includes('/api/wms/outbound-orders'))
          return jsonResponse(
            ok([
              {
                order: outbound({ wmsStatus: 'PENDING_REVIEW' }),
                customerDisabled: false,
                disabledNotice: null,
                waveCode: 'WV-REAL-1',
              },
            ]),
          )
        return jsonResponse(ok(null))
      }),
    )
    const wrapper = await mountPage(ReviewView, { mode: 'order' })
    await settle()
    await pickOption('wms-review-order-select', 'OB-REAL-1')
    setInput('wms-review-scan-input', 'BAR1')
    byTestId('wms-review-scan-submit').click()
    await settle(30)
    // 提交即清，不等响应
    expect(inputOf('wms-review-scan-input').value).toBe('')
    expect(isDisabled('wms-review-scan-submit')).toBe(true)
    expect(isDisabled('wms-review-manual-submit')).toBe(true)
    expect(isDisabled('wms-review-inspect')).toBe(true)
    // busy 期间重复触发（人工通道点击 + 回车）不重复发请求
    byTestId('wms-review-manual-submit').click()
    inputOf('wms-review-scan-input').dispatchEvent(
      new KeyboardEvent('keyup', { key: 'Enter', bubbles: true }),
    )
    await settle(30)
    expect(calls.filter((c) => c.includes('/review-scan'))).toHaveLength(1)
    scanGate.resolve(jsonResponse(ok(outbound({ wmsStatus: 'PENDING_REVIEW' }))))
    await settle()
    expect(isDisabled('wms-review-scan-submit')).toBe(false)
    wrapper.unmount()
  })

  it('复核 real：截单态禁用扫码/人工/验货作业按钮', async () => {
    useReal()
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('/api/wms/outbound-orders/91'))
          return jsonResponse(ok(detail('PENDING_REVIEW', { interceptionStatus: 'REQUESTED' })))
        if (url.includes('/api/wms/outbound-orders'))
          return jsonResponse(
            ok([
              {
                order: outbound({ wmsStatus: 'PENDING_REVIEW', interceptionStatus: 'REQUESTED' }),
                customerDisabled: false,
                disabledNotice: null,
                waveCode: 'WV-REAL-1',
              },
            ]),
          )
        return jsonResponse(ok(null))
      }),
    )
    const wrapper = await mountPage(ReviewView, { mode: 'order' })
    await settle()
    await pickOption('wms-review-order-select', 'OB-REAL-1')
    expect(wrapper.text()).toContain('截单处理中')
    expect(isDisabled('wms-review-scan-submit')).toBe(true)
    expect(isDisabled('wms-review-manual-submit')).toBe(true)
    expect(isDisabled('wms-review-inspect')).toBe(true)
    wrapper.unmount()
  })

  it('称重 real：busy 守卫防双击，按钮禁用', async () => {
    useReal()
    const calls: string[] = []
    const weighGate = deferred<Response>()
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push(`${init?.method ?? 'GET'} ${url}`)
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('/weigh')) return weighGate.promise
        if (url.includes('/api/wms/outbound-orders/91'))
          return jsonResponse(ok(detail('PENDING_OUTBOUND')))
        if (url.includes('/api/wms/outbound-orders'))
          return jsonResponse(
            ok([
              {
                order: outbound({ wmsStatus: 'PENDING_OUTBOUND' }),
                customerDisabled: false,
                disabledNotice: null,
                waveCode: 'WV-REAL-1',
              },
            ]),
          )
        return jsonResponse(ok(null))
      }),
    )
    const wrapper = await mountPage(WeighPackView, { mode: 'weigh' })
    await settle()
    await pickOption('wms-weigh-pack-order-select', 'OB-REAL-1')
    byTestId('wms-weigh-pack-submit').click()
    await settle(30)
    expect(isDisabled('wms-weigh-pack-submit')).toBe(true)
    byTestId('wms-weigh-pack-submit').click()
    await settle(30)
    expect(calls.filter((c) => c.includes('/weigh'))).toHaveLength(1)
    weighGate.resolve(
      jsonResponse(ok(outbound({ wmsStatus: 'PENDING_OUTBOUND', actualWeightKg: 0.5 }))),
    )
    await settle()
    expect(isDisabled('wms-weigh-pack-submit')).toBe(false)
    wrapper.unmount()
  })

  it('打包 real：busy 守卫防双击，移除包裹同步禁用', async () => {
    useReal()
    const calls: string[] = []
    const packGate = deferred<Response>()
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push(`${init?.method ?? 'GET'} ${url}`)
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('/pack')) return packGate.promise
        if (url.includes('/parcels/1/remove')) return jsonResponse(ok({}))
        if (url.includes('/api/wms/outbound-orders/91'))
          return jsonResponse(ok(detail('PENDING_OUTBOUND')))
        if (url.includes('/api/wms/outbound-orders'))
          return jsonResponse(
            ok([
              {
                order: outbound({ wmsStatus: 'PENDING_OUTBOUND' }),
                customerDisabled: false,
                disabledNotice: null,
                waveCode: 'WV-REAL-1',
              },
            ]),
          )
        return jsonResponse(ok(null))
      }),
    )
    const wrapper = await mountPage(WeighPackView, { mode: 'split' })
    await settle()
    await pickOption('wms-weigh-pack-order-select', 'OB-REAL-1')
    byTestId('wms-weigh-pack-pack-submit').click()
    await settle(30)
    expect(isDisabled('wms-weigh-pack-pack-submit')).toBe(true)
    expect(isDisabled('wms-weigh-pack-row-remove-1')).toBe(true)
    byTestId('wms-weigh-pack-pack-submit').click()
    byTestId('wms-weigh-pack-row-remove-1').click()
    await settle(30)
    expect(calls.filter((c) => c.includes('/pack'))).toHaveLength(1)
    expect(calls.filter((c) => c.includes('/remove'))).toHaveLength(0)
    packGate.resolve(jsonResponse(ok(detail('PENDING_OUTBOUND').parcels)))
    await settle()
    expect(isDisabled('wms-weigh-pack-pack-submit')).toBe(false)
    wrapper.unmount()
  })

  it('上架 real：pick 迟到响应回写前校验仍选中，不串单', async () => {
    useReal()
    const products = [
      {
        id: 71,
        customerId: 11,
        sku: 'SKU-AAA',
        barcode: 'B1',
        name: '甲',
        status: 'APPROVED',
        kind: 'NORMAL',
        retired: false,
        newPending: false,
      },
      {
        id: 72,
        customerId: 11,
        sku: 'SKU-BBB',
        barcode: 'B2',
        name: '乙',
        status: 'APPROVED',
        kind: 'NORMAL',
        retired: false,
        newPending: false,
      },
    ]
    const lineOf = (orderId: number, productId: number) => [
      {
        id: orderId * 10,
        putawayOrderId: orderId,
        productId,
        plannedQty: 2,
        doneQty: 0,
        locationId: 31,
        asBox: false,
        qtyPerBox: null,
        boxBarcode: null,
      },
    ]
    const pending = new Map<number, (r: Response) => void>()
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/api/wms/products')) return jsonResponse(ok(products))
        if (url.includes('/putaway-orders/51/lines') || url.includes('/putaway-orders/52/lines')) {
          const id = url.includes('/51/') ? 51 : 52
          const d = deferred<Response>()
          pending.set(id, d.resolve)
          return d.promise
        }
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
              {
                putawayOrder: {
                  id: 52,
                  docNo: 'PA-REAL-2',
                  inboundOrderId: 42,
                  inboundBoxId: null,
                  topup: false,
                  status: 'PENDING',
                },
                inboundDocNo: 'IB-REAL-2',
                customerId: 11,
              },
            ]),
          )
        return jsonResponse(ok(null))
      }),
    )
    const wrapper = await mountPage(PutawayView)
    await settle()
    const rowOf = (code: string) =>
      wrapper.findAll('.el-table__row').find((r) => r.text().includes(code))!.element as HTMLElement
    rowOf('PA-REAL-1').click()
    await settle(30)
    rowOf('PA-REAL-2').click()
    await settle(30)
    pending.get(52)?.(jsonResponse(ok(lineOf(52, 72))))
    await settle()
    expect(wrapper.text()).toContain('上架明细 · PA-REAL-2')
    expect(wrapper.text()).toContain('SKU-BBB')
    // PA-REAL-1 明细迟到：不得把 SKU-AAA 写进当前选中单
    pending.get(51)?.(jsonResponse(ok(lineOf(51, 71))))
    await settle()
    expect(wrapper.text()).toContain('SKU-BBB')
    expect(wrapper.text()).not.toContain('SKU-AAA')
    wrapper.unmount()
  })

  it('上架 real：submitLine busy 守卫防双击双倍提交', async () => {
    useReal()
    const products = [
      {
        id: 71,
        customerId: 11,
        sku: 'SKU-AAA',
        barcode: 'B1',
        name: '甲',
        status: 'APPROVED',
        kind: 'NORMAL',
        retired: false,
        newPending: false,
      },
    ]
    const calls: string[] = []
    const submitGate = deferred<Response>()
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push(`${init?.method ?? 'GET'} ${url}`)
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/api/wms/products')) return jsonResponse(ok(products))
        if (url.includes('/complete-line')) return submitGate.promise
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
        return jsonResponse(ok(null))
      }),
    )
    const wrapper = await mountPage(PutawayView)
    await settle()
    ;(wrapper.findAll('.el-table__row')[0].element as HTMLElement).click()
    await settle()
    byTestId('wms-putaway-row-submit-SKU-AAA').click()
    await settle(30)
    expect(isDisabled('wms-putaway-row-submit-SKU-AAA')).toBe(true)
    byTestId('wms-putaway-row-submit-SKU-AAA').click()
    await settle(30)
    expect(calls.filter((c) => c.includes('/complete-line'))).toHaveLength(1)
    submitGate.resolve(jsonResponse(ok({ id: 61, doneQty: 2, plannedQty: 2 })))
    await settle()
    wrapper.unmount()
  })

  it('到仓 mock：输入变更与切仓均失效 match（认领入口消失）', async () => {
    const wrapper = await mountPage(ArrivalScanView)
    await settle()
    setInput('wms-arrival-scan-scan-input', 'UNKNOWN-XYZ-1')
    byTestId('wms-arrival-scan-scan-submit').click()
    await settle()
    expect(maybeTestId('wms-arrival-scan-create-claim')).not.toBeNull()
    setInput('wms-arrival-scan-scan-input', 'UNKNOWN-XYZ-2')
    await settle()
    expect(maybeTestId('wms-arrival-scan-create-claim')).toBeNull()
    byTestId('wms-arrival-scan-scan-submit').click()
    await settle()
    expect(maybeTestId('wms-arrival-scan-create-claim')).not.toBeNull()
    session.currentWarehouseCode = 'MUSEZIYING2'
    await settle()
    expect(maybeTestId('wms-arrival-scan-create-claim')).toBeNull()
    wrapper.unmount()
  })

  it('到仓 real：空码拦截不发请求；认领用已扫描码快照且 submitClaim busy 防双击', async () => {
    useReal()
    const calls: Array<{ url: string; method: string; body?: string }> = []
    const claimGate = deferred<Response>()
    let createdClaim: unknown = null
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push({ url, method: init?.method ?? 'GET', body: init?.body as string })
        if (url.includes('/api/wms/locations')) return jsonResponse(ok(locations))
        if (url.includes('/api/wms/customers')) return jsonResponse(ok([customer]))
        if (url.includes('/api/wms/claims?'))
          return jsonResponse(
            ok({
              items: createdClaim ? [createdClaim] : [],
              total: createdClaim ? 1 : 0,
              page: 0,
              size: 50,
            }),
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
        if (url.endsWith('/api/wms/claims')) return claimGate.promise
        return jsonResponse(ok(null))
      }),
    )
    const wrapper = await mountPage(ArrivalScanView)
    await settle()
    // 空码拦截
    byTestId('wms-arrival-scan-scan-submit').click()
    await settle()
    expect(calls.filter((c) => c.url.includes('/arrival-scans'))).toHaveLength(0)
    expect(document.body.textContent).toContain('不能为空')
    expect(maybeTestId('wms-arrival-scan-create-claim')).toBeNull()
    // 扫描未命中 → 认领快照 = 已扫描码
    setInput('wms-arrival-scan-scan-input', 'TRK-REAL-9')
    byTestId('wms-arrival-scan-scan-submit').click()
    await settle()
    byTestId('wms-arrival-scan-create-claim').click()
    await settle()
    expect(inputOf('wms-arrival-scan-claim-tracking-input').value).toBe('TRK-REAL-9')
    byTestId('wms-arrival-scan-dialog-confirm').click()
    await settle(30)
    expect(isDisabled('wms-arrival-scan-dialog-confirm')).toBe(true)
    byTestId('wms-arrival-scan-dialog-confirm').click()
    await settle(30)
    expect(calls.filter((c) => c.method === 'POST' && c.url.endsWith('/claims'))).toHaveLength(1)
    createdClaim = {
      id: 41,
      docNo: 'IC-REAL-9',
      warehouseId: 21,
      trackingNo: 'TRK-REAL-9',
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
    claimGate.resolve(jsonResponse(ok(createdClaim)))
    await settle()
    expect(wrapper.text()).toContain('IC-REAL-9')
    wrapper.unmount()
  })

  it('登录 real：submit loading 期间重入拦截（双击+回车只发一次）', async () => {
    useReal()
    const calls: string[] = []
    const loginGate = deferred<Response>()
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        calls.push(url)
        if (url.includes('/auth/login')) return loginGate.promise
        return jsonResponse(ok(null))
      }),
    )
    const wrapper = await mountPage(LoginView)
    await settle()
    setInput('wms-login-username-input', 'musetestwms')
    setInput('wms-login-password-input', 'secret')
    byTestId('wms-login-submit').click()
    await settle(30)
    expect(isDisabled('wms-login-submit')).toBe(true)
    byTestId('wms-login-submit').click()
    inputOf('wms-login-password-input').dispatchEvent(
      new KeyboardEvent('keyup', { key: 'Enter', bubbles: true }),
    )
    await settle(30)
    expect(calls.filter((u) => u.includes('/auth/login'))).toHaveLength(1)
    loginGate.resolve(
      jsonResponse({ code: 'AUTH_FAILED', message: '账号或密码错误', data: null }, 401),
    )
    await settle()
    expect(byTestId('wms-login-error').textContent).toContain('账号或密码错误')
    expect(isDisabled('wms-login-submit')).toBe(false)
    wrapper.unmount()
  })

  it('首页 real：forbidden 切仓清除（新仓成功后无权限提示消失）', async () => {
    useReal()
    session.result?.warehouses.push({
      id: 22,
      code: 'MUSEZIYING2',
      name: 'MUSETEST二仓',
      timeZone: 'America/Los_Angeles',
      currency: 'USD',
    })
    const summary = {
      scope: 'WAREHOUSE',
      warehouseId: 22,
      availableSkuCount: 5,
      availableSkuCaliber: '有可用库存的SKU数（当前仓库）',
      stockInWarehouseTotal: 66,
      stockInWarehouseCaliber: '在库总数（不含在途，当前仓库）',
      pendingReceivingCount: 3,
      pendingPutawayCount: 2,
      pendingOutboundCount: 9,
      pendingInterceptionCount: 1,
      pendingRelabelCount: 4,
    }
    const range = {
      scope: 'WAREHOUSE',
      warehouseId: 22,
      customerId: null,
      from: '2026-12-18',
      to: '2026-12-24',
      serverTimezone: 'America/Los_Angeles',
      dayAttribution: 'SERVER_DATE',
      inboundOrderCount: 2,
      outboundOrderCount: 6,
      feeCaliber: 'INCURRED',
      feeCaliberLabel: '已产生费用',
      feesByCurrency: [],
      warehouseBreakdowns: [],
    }
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        if (url.includes('/api/wms/home/summary'))
          return url.includes('warehouseId=22')
            ? jsonResponse(ok(summary))
            : jsonResponse({ code: 'FORBIDDEN', message: '无首页权限', data: null }, 403)
        if (url.includes('/api/wms/home/range'))
          return url.includes('warehouseId=22')
            ? jsonResponse(ok(range))
            : jsonResponse({ code: 'FORBIDDEN', message: '无首页权限', data: null }, 403)
        return jsonResponse({ code: 'NOT_FOUND', message: 'not found', data: null }, 404)
      }),
    )
    const wrapper = await mountPage(HomeView)
    await settle()
    expect(maybeTestId('wms-home-forbidden')).not.toBeNull()
    session.currentWarehouseCode = 'MUSEZIYING2'
    await settle()
    expect(maybeTestId('wms-home-forbidden')).toBeNull()
    expect(byTestId('wms-home-queue-pending-receiving').textContent).toContain('待收货：3 单')
    wrapper.unmount()
  })

  it('首页 real：forbidden 成功清除（区间重查成功后无权限提示消失）', async () => {
    useReal()
    let rangeForbidden = true
    const summary = {
      scope: 'WAREHOUSE',
      warehouseId: 21,
      availableSkuCount: 5,
      availableSkuCaliber: '有可用库存的SKU数（当前仓库）',
      stockInWarehouseTotal: 66,
      stockInWarehouseCaliber: '在库总数（不含在途，当前仓库）',
      pendingReceivingCount: 3,
      pendingPutawayCount: 2,
      pendingOutboundCount: 9,
      pendingInterceptionCount: 1,
      pendingRelabelCount: 4,
    }
    const range = {
      scope: 'WAREHOUSE',
      warehouseId: 21,
      customerId: null,
      from: '2026-12-18',
      to: '2026-12-24',
      serverTimezone: 'America/Los_Angeles',
      dayAttribution: 'SERVER_DATE',
      inboundOrderCount: 2,
      outboundOrderCount: 6,
      feeCaliber: 'INCURRED',
      feeCaliberLabel: '已产生费用',
      feesByCurrency: [],
      warehouseBreakdowns: [],
    }
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        if (url.includes('/api/wms/home/summary')) return jsonResponse(ok(summary))
        if (url.includes('/api/wms/home/range'))
          return rangeForbidden
            ? jsonResponse({ code: 'FORBIDDEN', message: '无首页权限', data: null }, 403)
            : jsonResponse(ok(range))
        return jsonResponse({ code: 'NOT_FOUND', message: 'not found', data: null }, 404)
      }),
    )
    const wrapper = await mountPage(HomeView)
    await settle()
    expect(maybeTestId('wms-home-forbidden')).not.toBeNull()
    rangeForbidden = false
    byTestId('wms-home-range-query').click()
    await settle()
    expect(maybeTestId('wms-home-forbidden')).toBeNull()
    wrapper.unmount()
  })

  it('销毁 mock：成功后清 SKU/数量/原因表单', async () => {
    const wrapper = await mountPage(DestroyView)
    await settle()
    setInput('wms-destroy-sku-input', 'MUSETESTSKU01')
    setInput('wms-destroy-qty-input', '3')
    inputOf('wms-destroy-qty-input').dispatchEvent(new Event('change', { bubbles: true }))
    setInput('wms-destroy-reason-input', '次品破损')
    byTestId('wms-destroy-confirm-checkbox').click()
    await settle()
    byTestId('wms-destroy-submit').click()
    await settle()
    expect(wrapper.text()).toContain('待审批')
    expect(inputOf('wms-destroy-sku-input').value).toBe('')
    expect(inputOf('wms-destroy-qty-input').value).toBe('1')
    expect(inputOf('wms-destroy-reason-input').value).toBe('')
    wrapper.unmount()
  })
})
