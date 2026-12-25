import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import ExceptionsView from '../views/ExceptionsView.vue'
import StockView from '../views/StockView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 深挖二十二轮 · 辅助目录吞错收口（WMS）：
 * 处置状态集 / 登记目录 / 库存目录加载失败必须落错误区明示原文，
 * 不得吞成空集冒充「未启用 / 请选落点」；刷新失败保留旧目录；
 * 目录失败时提交入口拦截、不发请求。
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
function fail(message: string) {
  return jsonResponse({ code: 'INTERNAL_ERROR', message, data: null }, 500)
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
function maybeTestId(id: string): HTMLElement | null {
  return document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
}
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

const QUEUE_ITEM = {
  source: 'SITE_PARCEL',
  sourceId: 31,
  docNo: 'EX2612070001',
  type: 'DAMAGED',
  status: 'PENDING',
  queue: 'WMS_EXCEPTION',
  warehouseId: 21,
  customerId: 11,
  trackingNo: 'MUSETEST-TRK-201',
  productId: 61,
  qty: 2,
  locationId: 301,
  locationCode: 'MUSEKW01',
  refDocNo: null,
  registeredAt: '2026-12-07T03:20:00Z',
  dispositionCode: null,
}
const DISPOSITION_STATES = [
  {
    id: 11,
    code: 'EXC_TO_DEFECTIVE',
    name: '转次品',
    actionType: 'PUTAWAY_DEFECTIVE',
    targetPart: 'DEFECTIVE',
    scope: 'EXCEPTION_PARCEL',
    billingAction: null,
    destinationRequired: false,
    builtIn: true,
    enabled: true,
    sortOrder: 11,
  },
]
const LOCATIONS = [
  {
    id: 301,
    code: 'MUSEKW01',
    zoneId: 1,
    zoneCode: 'MUSEAQ01',
    zoneType: 'POSITIVE',
    warehouseId: 21,
    enabled: true,
    systemVirtual: false,
  },
]

interface StubOpts {
  dispositionFails?: boolean
  dispositionFailsAfterFirst?: boolean
  locationsFail?: boolean
  customersFail?: boolean
}

function stubExceptions(opts: StubOpts = {}) {
  const calls: { url: string; method: string }[] = []
  let dispositionCalls = 0
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
    const url = new URL(String(input))
    const method = init?.method ?? 'GET'
    calls.push({ url: String(input), method })
    if (url.pathname === '/api/wms/disposition-states') {
      dispositionCalls += 1
      if (opts.dispositionFails || (opts.dispositionFailsAfterFirst && dispositionCalls > 1)) {
        return fail('处置状态配置集读取超时')
      }
      return jsonResponse(ok(DISPOSITION_STATES))
    }
    if (url.pathname === '/api/wms/customers') {
      if (opts.customersFail) return fail('客户目录服务不可用')
      return jsonResponse(ok([{ id: 11, code: '5PAE001', name: '客户一' }]))
    }
    if (url.pathname === '/api/wms/products') {
      return jsonResponse(ok([{ id: 61, customerId: 11, sku: 'MUSETESTSKU61', name: '产品61' }]))
    }
    if (url.pathname === '/api/wms/locations') {
      if (opts.locationsFail) return fail('库位目录服务不可用')
      return jsonResponse(ok(LOCATIONS))
    }
    if (url.pathname === '/api/wms/exception-parcels' && method === 'GET') {
      return jsonResponse(ok([QUEUE_ITEM]))
    }
    if (url.pathname === '/api/wms/exception-parcels' && method === 'POST') {
      return jsonResponse(ok({ id: 99, docNo: 'EX2612070099' }))
    }
    if (url.pathname.endsWith('/confirm-disposition')) {
      return jsonResponse(ok({ id: 31, status: 'CLOSED' }))
    }
    throw new Error(`未预期的请求: ${method} ${String(input)}`)
  })
  vi.stubGlobal('fetch', fetchMock)
  return { calls }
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

describe('深挖二十二轮 · WMS 辅助目录吞错收口', { timeout: 30000 }, () => {
  it('S1 处置状态集 reject：弹窗错误区明示原文、空态分路、确认禁用且不发处置请求', async () => {
    const { calls } = stubExceptions({ dispositionFails: true })
    await mountPage(ExceptionsView)
    await settle()
    byTestId('wms-exceptions-row-disposition-SITE_PARCEL:31').click()
    await settle()
    const alert = byTestId('wms-exceptions-disposition-states-error')
    expect(alert.textContent).toContain('处置状态集目录加载失败')
    expect(alert.textContent).toContain('处置状态配置集读取超时')
    expect(alert.textContent).toContain('处置暂不可用')
    // 失败空态不得冒充「未启用请去启用」
    expect(document.body.textContent).not.toContain('请先在「次品处理」页处置状态配置中启用')
    const confirm = byTestId('wms-exceptions-disposition-confirm') as HTMLButtonElement
    expect(confirm.disabled).toBe(true)
    confirm.click()
    await settle()
    expect(calls.some((c) => c.url.includes('/confirm-disposition'))).toBe(false)
  })

  it('S1 处置状态集刷新失败保留旧选项（不置空）且错误明示', async () => {
    stubExceptions({ dispositionFailsAfterFirst: true })
    await mountPage(ExceptionsView)
    await settle()
    // 类型筛选变更触发队列重载，第二次处置状态集加载失败
    await pickSelectOption('wms-exceptions-type-filter', '破损')
    byTestId('wms-exceptions-row-disposition-SITE_PARCEL:31').click()
    await settle()
    expect(byTestId('wms-exceptions-disposition-states-error').textContent).toContain(
      '处置状态配置集读取超时',
    )
    // 旧选项仍在（刷新失败不置空）
    expect(maybeTestId('wms-exceptions-disposition-option-EXC_TO_DEFECTIVE')).not.toBeNull()
  })

  it('S1 登记库位目录 reject：登记弹窗错误区报根因、提交拦截不发登记请求', async () => {
    const { calls } = stubExceptions({ locationsFail: true })
    await mountPage(ExceptionsView)
    await settle()
    byTestId('wms-exceptions-register').click()
    await settle()
    const error = byTestId('wms-exceptions-register-error')
    expect(error.textContent).toContain('库位目录加载失败')
    expect(error.textContent).toContain('库位目录服务不可用')
    byTestId('wms-exceptions-register-confirm').click()
    await settle()
    expect(byTestId('wms-exceptions-register-error').textContent).toContain('库位目录加载失败')
    expect(
      calls.some(
        (c) => c.method === 'POST' && new URL(c.url).pathname === '/api/wms/exception-parcels',
      ),
    ).toBe(false)
  })

  it('S2 库存页客户目录 reject：页级目录错误区明示原文', async () => {
    stubExceptions({ customersFail: true })
    await mountPage(StockView)
    await settle()
    const alert = byTestId('wms-stock-directory-error')
    expect(alert.textContent).toContain('客户目录加载失败')
    expect(alert.textContent).toContain('客户目录服务不可用')
  })
})
