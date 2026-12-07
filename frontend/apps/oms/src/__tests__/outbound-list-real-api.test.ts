import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import OutboundView from '../views/OutboundView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 联调轮 · OMS 出库单列表 real 模式组件测试（契约 OMS v1.0.2，缺口②前端侧销项）：
 * GET /api/oms/outbound-orders（account 来自会话账号）拉取本客户全部出库单——
 * 不再只含本页经 API 建出的单；页签即状态筛选：切换页签按 OMS 状态枚举名作为
 * status 参数重新拉取，页签计数另取不带 status 的全量；账号不存在
 * （404 ACCOUNT_NOT_FOUND）落页内错误区明示。真后端联合实跑由 QA 下一轮做。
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

function orderDto(overrides: Record<string, unknown>) {
  return {
    id: 9,
    tenantId: 7,
    docNo: 'OBS2612070001',
    customerId: 11,
    warehouseId: 21,
    channelCode: 'ch-chenshi-usps',
    channelType: 'WAREHOUSE_LABEL',
    recipientName: 'John Smith',
    recipientCountry: 'US',
    recipientState: 'CA',
    recipientCity: 'Los Angeles',
    recipientAddress: '1234 Main Street',
    recipientZip: '90210',
    addressType: 'RESIDENTIAL',
    currency: 'USD',
    omsStatus: 'PENDING_SUBMIT',
    wmsStatus: 'NOT_SYNCED',
    interceptionStatus: 'NONE',
    reviewed: false,
    actualWeightKg: null,
    labelFileRef: null,
    waveId: null,
    createdAt: '2026-12-07T01:00:00',
    ...overrides,
  }
}

const PENDING = orderDto({})
const SHIPPED = orderDto({
  id: 10,
  docNo: 'OBS2612070002',
  omsStatus: 'SHIPPED',
  wmsStatus: 'SHIPPED',
  recipientCity: 'Chicago',
  recipientZip: '60601',
})

function stubListFetch() {
  const fetchMock = vi.fn(async (input: string, _init?: RequestInit) => {
    void _init
    const url = input
    if (url.includes('/api/oms/outbound-orders/selectable-products')) {
      return jsonResponse(ok([]))
    }
    if (url.includes('/api/oms/outbound-orders')) {
      if (url.includes('status=SHIPPED')) return jsonResponse(ok([SHIPPED]))
      if (url.includes('status=PENDING_SUBMIT')) return jsonResponse(ok([PENDING]))
      return jsonResponse(ok([PENDING, SHIPPED]))
    }
    throw new Error(`未预期的请求: ${url}`)
  })
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

async function clickTab(wrapper: Awaited<ReturnType<typeof mountPage>>, label: string) {
  const item = wrapper.findAll('.el-tabs__item').find((t) => t.text().includes(label))
  if (!item) throw new Error(`未找到页签：${label}`)
  await item.trigger('click')
  await settle()
}

beforeEach(() => {
  configureApi({
    mode: 'real',
    baseUrl: 'http://api.test',
    tenantId: '7',
    context: { customerId: 11, warehouseId: 21 },
  })
  seedSession({ account: 'musetest' })
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMS 出库单列表联调 real 模式', { timeout: 30000 }, () => {
  it('列表拉取：请求路径/account 与契约 v1.0.2 对齐，服务端既有单据渲染 + 页签计数取全量', async () => {
    const fetchMock = stubListFetch()
    const wrapper = await mountPage(OutboundView)
    await settle()
    const listCalls = fetchMock.mock.calls.filter(
      ([url]) => url.includes('/api/oms/outbound-orders?') && !url.includes('selectable'),
    )
    expect(
      listCalls.some(([url]) => url === 'http://api.test/api/oms/outbound-orders?account=musetest'),
    ).toBe(true)
    expect((listCalls[0]?.[1]?.headers as Record<string, string>)['X-Tenant-Id']).toBe('7')
    const text = wrapper.text()
    // 两张服务端既有单据都在（不是本页新建的单）
    expect(text).toContain('OBS2612070001')
    expect(text).toContain('OBS2612070002')
    expect(text).toContain('待提交')
    expect(text).toContain('已出库')
    // 页签计数来自不带 status 的全量
    expect(text).toContain('全部（2）')
    expect(text).toContain('待提交（1）')
    expect(text).toContain('已出库（1）')
    expect(wrapper.find('[data-testid="oms-outbound-list-error"]').exists()).toBe(false)
  })

  it('状态筛选：切到已出库页签按 status=SHIPPED 重新拉取，只渲染已出库单', async () => {
    const fetchMock = stubListFetch()
    const wrapper = await mountPage(OutboundView)
    await settle()
    await clickTab(wrapper, '已出库')
    const statusCall = fetchMock.mock.calls.find(([url]) => url.includes('status=SHIPPED'))
    expect(statusCall?.[0]).toBe(
      'http://api.test/api/oms/outbound-orders?account=musetest&status=SHIPPED',
    )
    const text = wrapper.text()
    expect(text).toContain('OBS2612070002')
    expect(text).not.toContain('OBS2612070001')
    // 计数仍取全量，不随筛选缩水
    expect(text).toContain('全部（2）')
    expect(text).toContain('待提交（1）')
  })

  it('账号不存在：404 ACCOUNT_NOT_FOUND 落页内错误区明示（错误码 + 后端文案）', async () => {
    seedSession({ account: 'ghost' })
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        if (input.includes('/api/oms/outbound-orders/selectable-products')) {
          return jsonResponse(ok([]))
        }
        if (input.includes('/api/oms/outbound-orders')) {
          return jsonResponse(
            { code: 'ACCOUNT_NOT_FOUND', message: '账号不存在：ghost', data: null },
            404,
          )
        }
        throw new Error(`未预期的请求: ${input}`)
      }),
    )
    const wrapper = await mountPage(OutboundView)
    await settle()
    const alert = wrapper.find('[data-testid="oms-outbound-list-error"]')
    expect(alert.exists()).toBe(true)
    expect(alert.text()).toContain('ACCOUNT_NOT_FOUND')
    expect(alert.text()).toContain('账号不存在：ghost')
  })
})
