import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import StockView from '../views/StockView.vue'
import SettingsView from '../views/SettingsView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 库存分质量对齐 + WP-04 新端点接线包 · WMS 侧 real 模式组件测试
 * （契约 WMS v1.0.11，后端 backend/README §33.2 / §34）；目录端点接线包
 * （2026-12-08，契约 WMS v1.0.12，后端 §35）增：产品改经产品目录选择、
 * 箱行 / 引导经目录回填、库位库存与库存流水两 tab 接列表端点。
 * 以 stub fetch 在客户端边界断言；真后端联合实跑由 QA 下一轮做。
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

function setInputValue(container: HTMLElement, value: string) {
  const input = (
    container.tagName === 'INPUT' ? container : container.querySelector('input')
  ) as HTMLInputElement
  const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!
  setter.call(input, value)
  input.dispatchEvent(new Event('input', { bubbles: true }))
  input.dispatchEvent(new Event('change', { bubbles: true }))
}

/**
 * 打开 el-select 并点选指定文案的选项。页面多 select 时各下拉 popper 同存
 * 于 body，须按该 select 输入框的 aria-controls 定位其 popper 再找选项，
 * 否则会误点其他 select 的同名选项。
 */
async function pickSelectOption(selectTestId: string, optionText: string) {
  const select = byTestId(selectTestId)
  select.click()
  await settle()
  const popperId = select.querySelector('input')?.getAttribute('aria-controls')
  const scope = (popperId && document.getElementById(popperId)) || document.body
  const item = [...scope.querySelectorAll<HTMLElement>('.el-select-dropdown__item')].find((o) =>
    o.textContent?.includes(optionText),
  )
  if (!item) throw new Error(`未找到下拉选项：${optionText}`)
  item.click()
  await settle()
}

async function openTab(label: string) {
  const header = [...document.body.querySelectorAll<HTMLElement>('.el-tabs__item')].find((el) =>
    el.textContent?.includes(label),
  )
  if (!header) throw new Error(`未找到页签：${label}`)
  header.click()
  await settle()
}

function customerDto(id: number, code: string) {
  return {
    id,
    code,
    name: code,
    company: code,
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
}

let boxQty: number
let overReceipt: boolean
const calls: { url: string; method: string; body?: unknown }[] = []

function stubFetch() {
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
    const url = String(input)
    const method = init?.method ?? 'GET'
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined })
    if (url.includes('/api/wms/customers')) {
      return jsonResponse(ok([customerDto(11, '5PAE001')]))
    }
    if (url.includes('/api/wms/products')) {
      return jsonResponse(
        ok([
          {
            id: 31,
            customerId: 11,
            sku: 'MUSETESTSKU31',
            barcode: null,
            name: '测试产品31',
            status: 'APPROVED',
            kind: 'NORMAL',
            retired: false,
            newPending: false,
          },
        ]),
      )
    }
    if (url.includes('/api/wms/locations')) {
      return jsonResponse(
        ok([
          {
            id: 101,
            code: 'MUSEKW01',
            zoneId: 1,
            zoneCode: 'MUSEAQ01',
            zoneType: 'POSITIVE',
            warehouseId: 21,
            enabled: true,
            systemVirtual: false,
          },
          {
            id: 999,
            code: 'Virtual_Location',
            zoneId: 3,
            zoneCode: 'VIRTUAL',
            zoneType: 'POSITIVE',
            warehouseId: 21,
            enabled: true,
            systemVirtual: true,
          },
        ]),
      )
    }
    if (url.includes('/api/wms/inventory/location-stock')) {
      return jsonResponse(
        ok({
          items: [
            {
              id: 5,
              customerId: 11,
              warehouseId: 21,
              productId: 31,
              locationId: 101,
              batchNo: '2026-12-04',
              expiryDate: null,
              quality: 'POSITIVE',
              qtyTotal: 10,
              qtyAvailable: 6,
              qtyLocked: 4,
              qtyInTransit: 0,
            },
            {
              id: 6,
              customerId: 11,
              warehouseId: 21,
              productId: 31,
              locationId: 999,
              batchNo: null,
              expiryDate: null,
              quality: 'POSITIVE',
              qtyTotal: 2,
              qtyAvailable: 2,
              qtyLocked: 0,
              qtyInTransit: 0,
            },
          ],
          total: 2,
          page: 0,
          size: 50,
        }),
      )
    }
    if (url.includes('/api/wms/inventory/transactions')) {
      return jsonResponse(
        ok({
          items: [
            {
              id: 9,
              inventoryId: 5,
              customerId: 11,
              warehouseId: 21,
              productId: 31,
              type: 'LOCK',
              docType: 'OUTBOUND_ORDER',
              docNo: 'OB2612070001',
              deltaTotal: 0,
              deltaAvailable: -4,
              deltaLocked: 4,
              beforeTotal: 10,
              beforeAvailable: 10,
              beforeLocked: 0,
              afterTotal: 10,
              afterAvailable: 6,
              afterLocked: 4,
              operator: 'wms-operator',
              remark: null,
              occurredAt: '2026-12-07T03:00:00Z',
              warehouseLocalTime: '2026-12-06T19:00:00',
            },
          ],
          total: 1,
          page: 0,
          size: 50,
        }),
      )
    }
    if (url.includes('/api/wms/inventory/stock')) {
      return jsonResponse(
        ok({
          total: 13,
          available: 10,
          locked: 3,
          inTransit: 2,
          positiveTotal: 10,
          positiveAvailable: 7,
          positiveLocked: 3,
          defectiveTotal: 3,
          defectiveAvailable: 3,
          defectiveLocked: 0,
        }),
      )
    }
    if (url.includes('/api/wms/inventory/boxes') && method === 'GET') {
      return jsonResponse(
        ok(
          boxQty > 0
            ? [
                {
                  id: 1,
                  customerId: 11,
                  warehouseId: 21,
                  productId: 31,
                  locationId: 101,
                  batchNo: '2026-12-04',
                  boxBarcode: 'MUSEBOX-261204-01',
                  qtyBoxes: boxQty,
                  qtyPerBox: 6,
                  status: 'IN_STOCK',
                },
              ]
            : [],
        ),
      )
    }
    if (url.includes('/api/wms/transshipment/box-frame')) {
      return jsonResponse(
        ok(
          boxQty > 0
            ? { kind: 'BOX_FRAME', boxInventoryIds: [1], productLocationIds: [] }
            : { kind: 'LOOSE_PRODUCT_GUIDANCE', boxInventoryIds: [], productLocationIds: [101] },
        ),
      )
    }
    if (url.includes('/api/wms/inventory/boxes/1/convert')) {
      const boxes = (JSON.parse(String(init?.body)) as { boxes: number }).boxes
      if (boxes <= 0 || boxes > boxQty) {
        return jsonResponse(
          {
            code: 'VALIDATION_FAILED',
            message: `拆箱数量必须在 1..${boxQty} 之间: ${boxes}`,
            data: null,
          },
          400,
        )
      }
      boxQty -= boxes
      return jsonResponse(
        ok({
          id: 1,
          customerId: 11,
          warehouseId: 21,
          productId: 31,
          locationId: 101,
          batchNo: '2026-12-04',
          boxBarcode: 'MUSEBOX-261204-01',
          qtyBoxes: boxQty,
          qtyPerBox: 6,
          status: boxQty === 0 ? 'DEPLETED' : 'IN_STOCK',
        }),
      )
    }
    if (url.includes('/api/wms/inbound-settings') && method === 'GET') {
      return jsonResponse(ok({ warehouseId: 21, allowOverReceipt: overReceipt }))
    }
    if (url.includes('/api/wms/inbound-settings/over-receipt')) {
      overReceipt = (JSON.parse(String(init?.body)) as { allowOverReceipt: boolean })
        .allowOverReceipt
      return jsonResponse(ok({ id: 5, warehouseId: 21, allowOverReceipt: overReceipt }))
    }
    return jsonResponse({ code: 'NOT_FOUND', message: `未预期的请求：${url}`, data: null }, 404)
  })
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

beforeEach(() => {
  boxQty = 2
  overReceipt = false
  calls.length = 0
  configureApi({
    mode: 'real',
    baseUrl: 'http://api.test',
    tenantId: '7',
    context: { warehouseId: 21 },
  })
  seedSession()
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('WMS 库存查询 · real 模式（契约 v1.0.12）', () => {
  it('库存汇总查询：产品经目录选择、三参下发、十字段分质量呈现（SKU 回填）', async () => {
    stubFetch()
    const wrapper = await mountPage(StockView)
    await pickSelectOption('wms-stock-product-select', 'MUSETESTSKU31')
    byTestId('wms-stock-query').click()
    await settle()
    const stockCall = calls.find((c) => c.url.includes('/api/wms/inventory/stock'))
    expect(stockCall?.url).toContain('customerId=11')
    expect(stockCall?.url).toContain('warehouseId=21')
    expect(stockCall?.url).toContain('productId=31')
    const row = wrapper.findAll('tr').find((r) => r.text().includes('MUSETESTSKU31'))
    // 正品可用 7 / 正品锁定 3 / 次品可用 3 / 全量总量 13
    expect(row?.text()).toContain('7')
    expect(row?.text()).toContain('13')
    expect(wrapper.text()).toContain('产品经产品目录')
  })

  it('箱库存：查询回行 + 引导 BOX_FRAME；拆箱成功回读、越界 400 原文落错误区', async () => {
    stubFetch()
    const wrapper = await mountPage(StockView)
    await openTab('箱库存')
    await pickSelectOption('wms-stock-boxes-product-select', 'MUSETESTSKU31')
    byTestId('wms-stock-boxes-query').click()
    await settle()
    expect(wrapper.find('[data-testid="wms-stock-boxes-table"]').text()).toContain(
      'MUSEBOX-261204-01',
    )
    expect(byTestId('wms-stock-box-frame-panel').textContent).toContain('整箱出库引导')
    // 越界拆箱：2 箱时拆 5 箱 → 400 原文
    setInputValue(byTestId('wms-stock-boxes-row-convert-count-1'), '5')
    await settle()
    byTestId('wms-stock-boxes-row-convert-1').click()
    await settle()
    expect(byTestId('wms-stock-boxes-error').textContent).toContain('拆箱数量必须在 1..2 之间: 5')
    // 正常拆 1 箱 → 回读在箱数 1
    setInputValue(byTestId('wms-stock-boxes-row-convert-count-1'), '1')
    await settle()
    byTestId('wms-stock-boxes-row-convert-1').click()
    await settle()
    const row = wrapper.findAll('tr').find((r) => r.text().includes('MUSEBOX-261204-01'))
    expect(row?.text()).toContain('1')
  })

  it('选箱引导 LOOSE 态：无箱时散件库位经库位目录回填代码呈现', async () => {
    boxQty = 0
    stubFetch()
    await mountPage(StockView)
    await openTab('箱库存')
    await pickSelectOption('wms-stock-boxes-product-select', 'MUSETESTSKU31')
    byTestId('wms-stock-boxes-query').click()
    await settle()
    const guide = byTestId('wms-stock-box-frame-panel').textContent ?? ''
    expect(guide).toContain('散件拣选引导')
    // productLocationIds [101] 经库位目录回填为代码，不再呈现 #101
    expect(guide).toContain('MUSEKW01')
    expect(guide).not.toContain('#101')
    expect(guide).toContain('下一步')
  })

  it('库位库存 tab：列表端点拉取、目录回填（含 Virtual_Location）与筛选参数', async () => {
    stubFetch()
    const wrapper = await mountPage(StockView)
    await openTab('库位库存')
    byTestId('wms-stock-locations-query').click()
    await settle()
    const call = calls.find((c) => c.url.includes('/api/wms/inventory/location-stock'))
    expect(call?.url).toContain('warehouseId=21')
    expect(call?.url).toContain('page=0')
    expect(call?.url).toContain('size=50')
    const table = byTestId('wms-stock-locations-table').textContent ?? ''
    expect(table).toContain('MUSEKW01')
    expect(table).toContain('MUSEAQ01（正品区）')
    expect(table).toContain('MUSETESTSKU31')
    // 系统虚拟库位行：目录回显代码
    expect(table).toContain('Virtual_Location')
    expect(byTestId('wms-stock-locations-total').textContent).toContain('共 2 行')
    // 缺口提示已退役
    expect(wrapper.find('[data-testid="wms-stock-locations-real-notice"]').exists()).toBe(false)
    // 产品筛选经目录选择后以 productId 参数重拉
    await pickSelectOption('wms-stock-locations-product-select', 'MUSETESTSKU31')
    byTestId('wms-stock-locations-query').click()
    await settle()
    const filtered = calls.filter((c) => c.url.includes('/api/wms/inventory/location-stock'))
    expect(filtered.at(-1)?.url).toContain('productId=31')
  })

  it('库存流水 tab：列表端点拉取、类型中文标签与变动后三量呈现', async () => {
    stubFetch()
    const wrapper = await mountPage(StockView)
    await openTab('库存流水')
    byTestId('wms-stock-flows-query').click()
    await settle()
    const call = calls.find((c) => c.url.includes('/api/wms/inventory/transactions'))
    expect(call?.url).toContain('warehouseId=21')
    const table = byTestId('wms-stock-flows-table').textContent ?? ''
    expect(table).toContain('MUSETESTSKU31')
    expect(table).toContain('锁定')
    expect(table).toContain('OB2612070001')
    expect(table).toContain('10 / 6 / 4')
    expect(table).toContain('2026-12-06 19:00:00')
    expect(byTestId('wms-stock-flows-total').textContent).toContain('共 1 条')
    expect(wrapper.find('[data-testid="wms-stock-flows-real-notice"]').exists()).toBe(false)
  })
})

describe('WMS 设置 · 入库设置 real 模式（契约 v1.0.11）', () => {
  it('超收开关读默认关 → 开启写回并呈现已开启', async () => {
    stubFetch()
    await mountPage(SettingsView)
    expect(byTestId('wms-settings-over-receipt-state').textContent).toContain('已关闭（默认）')
    byTestId('wms-settings-over-receipt-switch').click()
    await settle()
    const post = calls.find((c) => c.url.includes('/over-receipt'))
    expect(post?.method).toBe('POST')
    expect(post?.body).toEqual({ warehouseId: 21, allowOverReceipt: true })
    expect(byTestId('wms-settings-over-receipt-state').textContent).toContain('已开启')
  })
})
