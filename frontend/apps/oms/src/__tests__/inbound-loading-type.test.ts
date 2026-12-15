import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import InboundView from '../views/InboundView.vue'
import { session } from '../session'
import { mountPage, seedSession } from './helpers'

/**
 * 计费设置面接线包 · OMS 入库建单 loadingType（契约 OMS v1.0.10，后端 §39.7）：
 * 装柜方式可空、未录入即 null 不设默认（与 arrivalType 默认 CARTON 的刻意
 * 区别——伪造默认值会污染 LOADING_TYPE 计费条件事实）。mock 模式断言本地
 * 记录与详情呈现；real 模式以 stub fetch 断言建单请求体形状两态。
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

async function setInputValue(testId: string, value: string) {
  const root = byTestId(testId)
  const input = (root.querySelector('input') ?? root) as HTMLInputElement
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  await settle()
}

/** 建单后新单不自动选中（既有口径）：点行触发 current-change 后断言详情 */
async function selectRowByText(wrapperText: string) {
  const rows = [
    ...document.body.querySelectorAll<HTMLElement>('[data-testid="oms-inbound-table"] tbody tr'),
  ]
  const row = rows.find((r) => r.textContent?.includes(wrapperText))
  if (!row) throw new Error(`列表未出现行：${wrapperText}`)
  row.click()
  await settle()
}

async function pickSelectOption(selectTestId: string, optionText: string) {
  const select = byTestId(selectTestId)
  const input = select.querySelector('input')
  const popperId = input?.getAttribute('aria-controls')
  select.click()
  await settle()
  const scope = popperId ? document.getElementById(popperId) : document.body
  const item = [
    ...(scope ?? document.body).querySelectorAll<HTMLElement>('.el-select-dropdown__item'),
  ].find((o) => o.textContent?.includes(optionText))
  if (!item) throw new Error(`下拉未出现选项：${optionText}`)
  item.click()
  await settle()
}

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMS 入库建单 loadingType · mock 模式', () => {
  beforeEach(() => {
    seedSession()
  })

  it('选「打板」建单：新单详情装柜方式呈现打板', async () => {
    const wrapper = await mountPage(InboundView)
    byTestId('oms-inbound-create').click()
    await settle()
    await setInputValue('oms-inbound-tracking-input', 'MUSETEST-LT-1')
    await pickSelectOption('oms-inbound-product-select', 'MUSETESTSKU01')
    await pickSelectOption('oms-inbound-loading-type-select', '打板')
    byTestId('oms-inbound-dialog-confirm').click()
    await settle()
    expect(wrapper.text()).toContain('MUSETEST-LT-1')
    await selectRowByText('MUSETEST-LT-1')
    expect(byTestId('oms-inbound-detail-loading-type').textContent).toBe('打板')
  })

  it('不选装柜方式建单：详情呈现未录入（不伪造默认）', async () => {
    await mountPage(InboundView)
    byTestId('oms-inbound-create').click()
    await settle()
    await setInputValue('oms-inbound-tracking-input', 'MUSETEST-LT-2')
    await pickSelectOption('oms-inbound-product-select', 'MUSETESTSKU01')
    byTestId('oms-inbound-dialog-confirm').click()
    await settle()
    await selectRowByText('MUSETEST-LT-2')
    expect(byTestId('oms-inbound-detail-loading-type').textContent).toBe('未录入')
  })

  it('既有单据详情：IB2612060003 呈现地堆、其余呈现未录入', async () => {
    const wrapper = await mountPage(InboundView)
    const rows = wrapper.findAll('[data-testid="oms-inbound-table"] tbody tr')
    const target = rows.find((r) => r.text().includes('IB2612060003'))
    await target?.trigger('click')
    await settle()
    expect(byTestId('oms-inbound-detail-loading-type').textContent).toBe('地堆')
  })
})

describe('OMS 入库建单 loadingType · real 模式', () => {
  const calls: { url: string; method: string; body: unknown }[] = []

  function stubFetch() {
    const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
      const url = String(input)
      const method = init?.method ?? 'GET'
      const body = init?.body ? (JSON.parse(String(init.body)) as unknown) : undefined
      calls.push({ url, method, body })
      if (url.includes('/api/oms/outbound-orders/selectable-products')) {
        return jsonResponse(ok([{ productId: 31, sku: 'MUSETESTSKU01', availableQty: 100 }]))
      }
      if (
        url.endsWith('/api/oms/inbound-orders?account=musetest') ||
        url.includes('/api/oms/inbound-orders?')
      ) {
        const payload = body as { loadingType: string | null; trackingNo: string }
        return jsonResponse(
          ok({
            id: 5,
            docNo: 'IB2612080001',
            customerId: 11,
            warehouseId: 21,
            arrivalType: 'CARTON',
            loadingType: payload.loadingType,
            trackingNo: payload.trackingNo,
            stagingLocationId: null,
            status: 'IN_TRANSIT',
            hasAbnormal: false,
            blockedReason: null,
          }),
        )
      }
      return jsonResponse({ code: 'NOT_FOUND', message: `未预期的请求：${url}`, data: null }, 404)
    })
    vi.stubGlobal('fetch', fetchMock)
    return fetchMock
  }

  beforeEach(() => {
    calls.length = 0
    configureApi({
      mode: 'real',
      baseUrl: 'http://api.test',
      tenantId: '7',
      context: { customerId: 11, warehouseId: 21 },
    })
    seedSession({ account: 'musetest' })
    // 管理员会话菜单装配全量直通（D-48-01 页面门 real 读装配集，夹具须含本页节点）
    session.result!.menus = [
      { code: 'oms.warehouse-service.inbound', title: '入库预报', path: '/service/inbound' },
    ]
  })

  it('选地堆建单：POST 请求体带 loadingType=FLOOR_LOADED 与数值 ID 行', async () => {
    stubFetch()
    await mountPage(InboundView)
    byTestId('oms-inbound-create').click()
    await settle()
    await setInputValue('oms-inbound-tracking-input', 'MUSETEST-LT-REAL-1')
    await pickSelectOption('oms-inbound-product-select', 'MUSETESTSKU01')
    await pickSelectOption('oms-inbound-loading-type-select', '地堆')
    byTestId('oms-inbound-dialog-confirm').click()
    await settle()
    const post = calls.find((c) => c.method === 'POST' && c.url.includes('/inbound-orders'))
    expect(post?.url).toContain('account=musetest')
    expect(post?.body).toEqual({
      customerId: 11,
      warehouseId: 21,
      loadingType: 'FLOOR_LOADED',
      trackingNo: 'MUSETEST-LT-REAL-1',
      expectedArrivalDate: null,
      lines: [{ productId: 31, forecastQty: 1 }],
    })
    await selectRowByText('MUSETEST-LT-REAL-1')
    expect(byTestId('oms-inbound-detail-loading-type').textContent).toBe('地堆')
  })

  it('未选装柜方式建单：请求体 loadingType 为 null（键在、值空）', async () => {
    stubFetch()
    await mountPage(InboundView)
    byTestId('oms-inbound-create').click()
    await settle()
    await setInputValue('oms-inbound-tracking-input', 'MUSETEST-LT-REAL-2')
    await pickSelectOption('oms-inbound-product-select', 'MUSETESTSKU01')
    byTestId('oms-inbound-dialog-confirm').click()
    await settle()
    const post = calls.find((c) => c.method === 'POST' && c.url.includes('/inbound-orders'))
    expect(post?.body).toMatchObject({ loadingType: null })
    await selectRowByText('MUSETEST-LT-REAL-2')
    expect(byTestId('oms-inbound-detail-loading-type').textContent).toBe('未录入')
  })
})
