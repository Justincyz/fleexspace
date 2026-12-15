import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import OutboundView from '../views/OutboundView.vue'
import { session } from '../session'
import { mountPage, seedSession } from './helpers'

/**
 * 联调轮 · OMS 出库单列表 real 模式组件测试（契约 OMS v1.0.2，缺口②前端侧销项）：
 * GET /api/oms/outbound-orders（account 来自会话账号）拉取本客户全部出库单——
 * 不再只含本页经 API 建出的单；页签即状态筛选：切换页签按 OMS 状态枚举名作为
 * status 参数重新拉取，页签计数另取不带 status 的全量；账号不存在
 * （404 ACCOUNT_NOT_FOUND）落页内错误区明示。真后端联合实跑由 QA 下一轮做。
 * v1.0.20 起列表响应行改视图行 {order, waveCode}：本文件桩数据按新形状供数，
 * 并钉波次列呈现（已入波次呈波次单号、未入波次呈「—」不回落 waveId 数值）。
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
      // v1.0.20 列表行形状：视图行 {order, waveCode}（SHIPPED 已入波次、PENDING 未入）
      if (url.includes('status=SHIPPED'))
        return jsonResponse(ok([{ order: SHIPPED, waveCode: 'WAV00000002' }]))
      if (url.includes('status=PENDING_SUBMIT'))
        return jsonResponse(ok([{ order: PENDING, waveCode: null }]))
      return jsonResponse(
        ok([
          { order: PENDING, waveCode: null },
          { order: SHIPPED, waveCode: 'WAV00000002' },
        ]),
      )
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
  // 管理员会话菜单装配全量直通（D-48-01 页面门 real 读装配集，夹具须含本页节点）
  session.result!.menus = [
    { code: 'oms.warehouse-service.outbound', title: '小包出库单', path: '/service/outbound' },
  ]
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
    // 安全轮口径：业务请求停发 X-Tenant-Id（身份以令牌为准）
    expect((listCalls[0]?.[1]?.headers as Record<string, string>)['X-Tenant-Id']).toBeUndefined()
    const text = wrapper.text()
    // 两张服务端既有单据都在（不是本页新建的单）
    expect(text).toContain('OBS2612070001')
    expect(text).toContain('OBS2612070002')
    expect(text).toContain('待提交')
    expect(text).toContain('已出库')
    // 波次列：已入波次单呈波次单号（行级回填 waveCode），未入波次呈「—」
    expect(text).toContain('WAV00000002')
    expect(text).toContain('—')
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

  it('行级详情：选中单据拉详情端点（带 account），明细行与包裹行回填详情区', async () => {
    const fetchMock = vi.fn(async (input: string, _init?: RequestInit) => {
      void _init
      const url = input
      if (url.includes('/api/oms/outbound-orders/selectable-products')) {
        return jsonResponse(ok([]))
      }
      if (url.includes('/api/oms/outbound-orders/9')) {
        return jsonResponse(
          ok({
            order: PENDING,
            waveCode: 'WAV00000003',
            lines: [
              {
                id: 81,
                outboundOrderId: 9,
                productId: 61,
                sku: 'MUSETESTSKU01',
                requestedQty: 5,
                confirmedQty: 4,
                reviewedQty: 0,
              },
            ],
            parcels: [
              {
                id: 91,
                outboundOrderId: 9,
                parcelNo: 1,
                weightKg: 0.5,
                lengthCm: 10,
                widthCm: 8,
                heightCm: 5,
                trackingNo: 'TRK-001',
                status: 'PACKED',
              },
            ],
            exceptions: [],
          }),
        )
      }
      if (url.includes('/api/oms/outbound-orders')) {
        return jsonResponse(
          ok([
            { order: PENDING, waveCode: null },
            { order: SHIPPED, waveCode: 'WAV00000002' },
          ]),
        )
      }
      throw new Error(`未预期的请求: ${url}`)
    })
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = await mountPage(OutboundView)
    await settle()
    const rows = wrapper.findAll('.el-table__row')
    await rows[0]!.trigger('click')
    await settle()
    const detailCall = fetchMock.mock.calls.find(([url]) =>
      url.includes('/api/oms/outbound-orders/9'),
    )
    expect(detailCall?.[0]).toBe('http://api.test/api/oms/outbound-orders/9?account=musetest')
    const detailTable = wrapper.find('[data-testid="oms-outbound-detail-table"]')
    expect(detailTable.exists()).toBe(true)
    expect(detailTable.text()).toContain('MUSETESTSKU01')
    expect(detailTable.text()).toContain('5')
    expect(detailTable.text()).toContain('4')
    const parcelsTable = wrapper.find('[data-testid="oms-outbound-parcels-table"]')
    expect(parcelsTable.exists()).toBe(true)
    expect(parcelsTable.text()).toContain('0.5')
    expect(parcelsTable.text()).toContain('待出库')
    // waveCode 销项：详情波次以视图行级回填（波次单号）呈现
    expect(wrapper.text()).toContain('WAV00000003')
    expect(wrapper.find('[data-testid="oms-outbound-detail-error"]').exists()).toBe(false)
  })

  it('详情异常记录：exceptions[] 映射进页面状态并在详情区呈现（盘点 A18，含已出清）', async () => {
    const fetchMock = vi.fn(async (input: string, _init?: RequestInit) => {
      void _init
      const url = input
      if (url.includes('/api/oms/outbound-orders/selectable-products')) {
        return jsonResponse(ok([]))
      }
      if (url.includes('/api/oms/outbound-orders/9')) {
        return jsonResponse(
          ok({
            order: { ...PENDING, omsStatus: 'ABNORMAL' },
            waveCode: null,
            lines: [],
            parcels: [],
            exceptions: [
              {
                id: 71,
                docNo: 'EXC2612070001',
                outboundOrderId: 9,
                type: 'BALANCE_NEGATIVE',
                reason: '余额不足，校验失败落异常',
                status: 'OPEN',
                omsVisible: true,
                disposition: null,
                dispositionNote: null,
                createdAt: '2026-12-07T01:00:00Z',
              },
              {
                id: 72,
                docNo: null,
                outboundOrderId: 9,
                type: 'ORDER_LIMIT_EXCEEDED',
                reason: '超下单限额（已出清）',
                status: 'RESOLVED',
                omsVisible: true,
                disposition: '已出清',
                dispositionNote: null,
              },
            ],
          }),
        )
      }
      if (url.includes('/api/oms/outbound-orders')) {
        return jsonResponse(ok([{ order: PENDING, waveCode: null }]))
      }
      throw new Error(`未预期的请求: ${url}`)
    })
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = await mountPage(OutboundView)
    await settle()
    await wrapper.findAll('.el-table__row')[0]!.trigger('click')
    await settle()
    const table = wrapper.find('[data-testid="oms-outbound-exceptions-table"]')
    expect(table.exists()).toBe(true)
    expect(table.text()).toContain('BALANCE_NEGATIVE')
    expect(table.text()).toContain('余额不足，校验失败落异常')
    expect(table.text()).toContain('待处理')
    expect(table.text()).toContain('ORDER_LIMIT_EXCEEDED')
    expect(table.text()).toContain('已出清')
  })

  it('详情波次未入波次：waveCode 为 null 时呈现「未入波次」，不回落 waveId 数值', async () => {
    const fetchMock = vi.fn(async (input: string, _init?: RequestInit) => {
      void _init
      const url = input
      if (url.includes('/api/oms/outbound-orders/selectable-products')) {
        return jsonResponse(ok([]))
      }
      if (url.includes('/api/oms/outbound-orders/9')) {
        return jsonResponse(
          ok({
            order: { ...PENDING, waveId: 3 },
            waveCode: null,
            lines: [],
            parcels: [],
            exceptions: [],
          }),
        )
      }
      if (url.includes('/api/oms/outbound-orders')) {
        return jsonResponse(
          ok([
            { order: PENDING, waveCode: null },
            { order: SHIPPED, waveCode: 'WAV00000002' },
          ]),
        )
      }
      throw new Error(`未预期的请求: ${url}`)
    })
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = await mountPage(OutboundView)
    await settle()
    const rows = wrapper.findAll('.el-table__row')
    await rows[0]!.trigger('click')
    await settle()
    expect(wrapper.text()).toContain('未入波次')
  })

  it('详情越权：403 FORBIDDEN 落详情错误区明示（错误码 + 后端文案原文）', async () => {
    const fetchMock = vi.fn(async (input: string, _init?: RequestInit) => {
      void _init
      const url = input
      if (url.includes('/api/oms/outbound-orders/selectable-products')) {
        return jsonResponse(ok([]))
      }
      if (url.includes('/api/oms/outbound-orders/9')) {
        return jsonResponse(
          { code: 'FORBIDDEN', message: '账号与单据客户不一致，不可查看他人单据', data: null },
          403,
        )
      }
      if (url.includes('/api/oms/outbound-orders')) {
        return jsonResponse(
          ok([
            { order: PENDING, waveCode: null },
            { order: SHIPPED, waveCode: 'WAV00000002' },
          ]),
        )
      }
      throw new Error(`未预期的请求: ${url}`)
    })
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = await mountPage(OutboundView)
    await settle()
    const rows = wrapper.findAll('.el-table__row')
    await rows[0]!.trigger('click')
    await settle()
    const alert = wrapper.find('[data-testid="oms-outbound-detail-error"]')
    expect(alert.exists()).toBe(true)
    expect(alert.text()).toContain('FORBIDDEN')
    expect(alert.text()).toContain('账号与单据客户不一致，不可查看他人单据')
  })

  it('列表波次列：已入波次呈波次单号、未入波次呈「—」且不回落 waveId 数值', async () => {
    const fetchMock = vi.fn(async (input: string, _init?: RequestInit) => {
      void _init
      const url = input
      if (url.includes('/api/oms/outbound-orders/selectable-products')) {
        return jsonResponse(ok([]))
      }
      if (url.includes('/api/oms/outbound-orders')) {
        return jsonResponse(
          ok([
            // 未入波次：实体带 waveId 数值、视图行 waveCode 为 null → 列呈「—」不冒充
            { order: { ...PENDING, waveId: 3 }, waveCode: null },
            { order: SHIPPED, waveCode: 'WAV00000002' },
          ]),
        )
      }
      throw new Error(`未预期的请求: ${url}`)
    })
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = await mountPage(OutboundView)
    await settle()
    const rows = wrapper.findAll('.el-table__row')
    const pendingRow = rows.find((r) => r.text().includes('OBS2612070001'))
    const shippedRow = rows.find((r) => r.text().includes('OBS2612070002'))
    expect(pendingRow?.text()).toContain('—')
    expect(pendingRow?.text()).not.toContain('WAV')
    expect(shippedRow?.text()).toContain('WAV00000002')
  })

  it('账号不存在：404 ACCOUNT_NOT_FOUND 落页内错误区明示（错误码 + 后端文案）', async () => {
    seedSession({ account: 'ghost' })
    session.result!.menus = [
      { code: 'oms.warehouse-service.outbound', title: '小包出库单', path: '/service/outbound' },
    ]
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
