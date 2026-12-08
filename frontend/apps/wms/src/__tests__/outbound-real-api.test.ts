import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import OutboundPendingView from '../views/OutboundPendingView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 联调轮 · WMS 出库待处理 real 模式组件测试：
 * GET /api/wms/outbound-orders/processing-queue（warehouseId 来自 API 配置上下文）拉取，
 * 客户代码经 GET /api/wms/customers 目录回填，停用标记/提示原文由服务端透传呈现；
 * 作业动作（批量建波）本轮不接、按钮禁用。行级接线（§16.8）：展开行拉
 * GET /api/wms/outbound-orders/{id}（WMS v1.0.4）呈现明细行/包裹行。
 * 真后端联合实跑由 QA 下一轮做。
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
    id: 31,
    tenantId: 7,
    docNo: 'OBS2612070011',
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
    omsStatus: 'WAREHOUSE_PROCESSING',
    wmsStatus: 'PICKING',
    interceptionStatus: 'NONE',
    reviewed: false,
    actualWeightKg: null,
    labelFileRef: null,
    waveId: 3,
    createdAt: '2026-12-07T01:00:00',
    ...overrides,
  }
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

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

beforeEach(() => {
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

describe('WMS 出库队列联调 real 模式', { timeout: 30000 }, () => {
  it('处理队列：真实端点拉取 + 目录回填客户代码 + 停用标记透传', async () => {
    const fetchMock = vi.fn(async (input: string, _init?: RequestInit) => {
      void _init
      if (input.includes('/api/wms/outbound-orders/processing-queue')) {
        return jsonResponse(
          ok([
            {
              order: orderDto({}),
              customerDisabled: true,
              disabledNotice: '客户已停用：在途作业不冻结、照常处理，本标记全程可见（规格 §8.3）',
              waveCode: 'WAV00000003',
            },
            {
              order: orderDto({
                id: 32,
                docNo: 'OBS2612070012',
                customerId: 12,
                wmsStatus: 'PENDING',
              }),
              customerDisabled: false,
              disabledNotice: null,
              waveCode: null,
            },
          ]),
        )
      }
      if (input.includes('/api/wms/customers')) {
        return jsonResponse(ok([customerDto(11, '5PAE001'), customerDto(12, '5PAE003')]))
      }
      throw new Error(`未预期的请求: ${input}`)
    })
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = await mountPage(OutboundPendingView)
    await settle()
    const queueCall = fetchMock.mock.calls.find(([url]) => url.includes('processing-queue'))
    expect(queueCall?.[0]).toBe(
      'http://api.test/api/wms/outbound-orders/processing-queue?warehouseId=21',
    )
    // 安全轮口径：业务请求停发 X-Tenant-Id（身份以令牌为准）
    expect((queueCall?.[1]?.headers as Record<string, string>)['X-Tenant-Id']).toBeUndefined()
    const text = wrapper.text()
    expect(text).toContain('OBS2612070011')
    expect(text).toContain('OBS2612070012')
    expect(text).toContain('5PAE001')
    expect(text).toContain('5PAE003')
    expect(text).toContain('拣货中')
    expect(text).toContain('客户已停用')
    expect(text).toContain('全部处理中（2）')
    // waveCode 销项：波次代码以视图行级回填（波次单号）为准，未入波次呈现「未入波次」，
    // 不再以 String(waveId) 数值冒充（首行 waveId=3、次行 waveId 同为 3 但 waveCode=null）
    expect(text).toContain('WAV00000003')
    expect(text).toContain('未入波次')
    // 作业动作本轮不接：批量建波按钮禁用
    const waveButton = wrapper.find('[data-testid="wms-outbound-pending-batch-wave"]')
    expect(waveButton.attributes('disabled')).toBeDefined()
  })

  it('已出库页签：GET /api/wms/outbound-orders?status=SHIPPED 拉取，停用标记透传与队列页一致', async () => {
    const fetchMock = vi.fn(async (input: string) => {
      if (input.includes('status=SHIPPED')) {
        return jsonResponse(
          ok([
            {
              order: orderDto({
                id: 33,
                docNo: 'OBS2612070013',
                customerId: 12,
                omsStatus: 'SHIPPED',
                wmsStatus: 'SHIPPED',
                waveId: 5,
              }),
              customerDisabled: true,
              disabledNotice: '客户已停用：在途作业不冻结、照常处理，本标记全程可见（规格 §8.3）',
              waveCode: 'WAV00000005',
            },
          ]),
        )
      }
      if (input.includes('/api/wms/outbound-orders/processing-queue')) {
        return jsonResponse(ok([]))
      }
      if (input.includes('/api/wms/customers')) {
        return jsonResponse(ok([customerDto(11, '5PAE001'), customerDto(12, '5PAE003')]))
      }
      throw new Error(`未预期的请求: ${input}`)
    })
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = await mountPage(OutboundPendingView, { initialTab: 'shipped' })
    await settle()
    const shippedCall = fetchMock.mock.calls.find(([url]) => url.includes('status=SHIPPED'))
    expect(shippedCall?.[0]).toBe(
      'http://api.test/api/wms/outbound-orders?warehouseId=21&status=SHIPPED',
    )
    const text = wrapper.text()
    expect(text).toContain('已出库列表')
    expect(text).toContain('OBS2612070013')
    expect(text).toContain('5PAE003')
    expect(text).toContain('已出库（1）')
    // 波次代码以行级 waveCode 回填呈现（waveId=5 的数值不单独成行）
    expect(text).toContain('WAV00000005')
    // 停用标记与提示原文透传，口径与处理队列行一致
    expect(text).toContain('客户已停用')
    expect(wrapper.find('[data-testid="wms-outbound-pending-error"]').exists()).toBe(false)
  })

  it('已出库列表加载失败：错误码与后端文案落页内错误区明示', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        if (input.includes('status=SHIPPED')) {
          return jsonResponse(
            { code: 'WAREHOUSE_NOT_FOUND', message: '仓库不存在或无权访问', data: null },
            400,
          )
        }
        if (input.includes('/api/wms/outbound-orders/processing-queue')) {
          return jsonResponse(ok([]))
        }
        if (input.includes('/api/wms/customers')) return jsonResponse(ok([]))
        throw new Error(`未预期的请求: ${input}`)
      }),
    )
    const wrapper = await mountPage(OutboundPendingView, { initialTab: 'shipped' })
    await settle()
    const errorArea = wrapper.find('[data-testid="wms-outbound-pending-error"]')
    expect(errorArea.exists()).toBe(true)
    expect(errorArea.text()).toContain('WAREHOUSE_NOT_FOUND')
    expect(errorArea.text()).toContain('仓库不存在或无权访问')
  })

  it('行级详情：展开行拉详情端点（带 warehouseId），明细行与包裹行在展开区呈现', async () => {
    const fetchMock = vi.fn(async (input: string) => {
      if (input.includes('/api/wms/outbound-orders/31')) {
        return jsonResponse(
          ok({
            order: orderDto({}),
            customerDisabled: false,
            disabledNotice: null,
            lines: [
              {
                id: 81,
                outboundOrderId: 31,
                productId: 61,
                sku: 'MUSETESTSKU01',
                requestedQty: 3,
                confirmedQty: 3,
                reviewedQty: 1,
              },
            ],
            parcels: [
              {
                id: 91,
                outboundOrderId: 31,
                parcelNo: 1,
                weightKg: 0.5,
                lengthCm: 10,
                widthCm: 8,
                heightCm: 5,
                trackingNo: 'TRK-101',
                status: 'PACKED',
              },
            ],
          }),
        )
      }
      if (input.includes('/api/wms/outbound-orders/processing-queue')) {
        return jsonResponse(
          ok([{ order: orderDto({}), customerDisabled: false, disabledNotice: null }]),
        )
      }
      if (input.includes('status=SHIPPED')) return jsonResponse(ok([]))
      if (input.includes('/api/wms/customers')) {
        return jsonResponse(ok([customerDto(11, '5PAE001')]))
      }
      throw new Error(`未预期的请求: ${input}`)
    })
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = await mountPage(OutboundPendingView)
    await settle()
    const expandIcon = wrapper.find('.el-table__expand-icon')
    expect(expandIcon.exists()).toBe(true)
    await expandIcon.trigger('click')
    await settle()
    const detailCall = fetchMock.mock.calls.find(([url]) =>
      url.includes('/api/wms/outbound-orders/31'),
    )
    expect(detailCall?.[0]).toBe('http://api.test/api/wms/outbound-orders/31?warehouseId=21')
    const expandArea = wrapper.find('[data-testid="wms-outbound-pending-expand-OBS2612070011"]')
    expect(expandArea.exists()).toBe(true)
    const linesTable = wrapper.find(
      '[data-testid="wms-outbound-pending-detail-lines-OBS2612070011"]',
    )
    expect(linesTable.exists()).toBe(true)
    expect(linesTable.text()).toContain('MUSETESTSKU01')
    const parcelsTable = wrapper.find(
      '[data-testid="wms-outbound-pending-detail-parcels-OBS2612070011"]',
    )
    expect(parcelsTable.exists()).toBe(true)
    expect(parcelsTable.text()).toContain('TRK-101')
    expect(parcelsTable.text()).toContain('待出库')
    expect(wrapper.find('[data-testid="wms-outbound-pending-error"]').exists()).toBe(false)
  })

  it('异常挂起行：ABNORMAL_HOLD 落「异常挂起」标记（状态机无对应值不硬套）', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        if (input.includes('processing-queue')) {
          return jsonResponse(
            ok([
              {
                order: orderDto({ wmsStatus: 'ABNORMAL_HOLD' }),
                customerDisabled: false,
                disabledNotice: null,
              },
            ]),
          )
        }
        if (input.includes('/api/wms/customers'))
          return jsonResponse(ok([customerDto(11, '5PAE001')]))
        throw new Error(`未预期的请求: ${input}`)
      }),
    )
    const wrapper = await mountPage(OutboundPendingView)
    await settle()
    expect(wrapper.text()).toContain('异常挂起')
    expect(wrapper.text()).toContain('全部处理中（1）')
  })
})
