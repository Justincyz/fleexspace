import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import ReceivingView from '../views/ReceivingView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 联调轮 · WMS 收货页入库单列表 real 模式组件测试（契约 WMS v1.0.2，缺口①前端侧销项）：
 * GET /api/wms/inbound-orders（warehouseId 来自 API 配置上下文）拉取列表，
 * 客户代码经 GET /api/wms/customers 目录回填；状态筛选映射为后端枚举名作为 status
 * 参数重新拉取；加载失败落页内错误区。收货登记等作业动作本轮不接、仍走本地口径。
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

function inboundDto(overrides: Record<string, unknown>) {
  return {
    id: 41,
    tenantId: 7,
    docNo: 'IB2612070021',
    customerId: 11,
    warehouseId: 21,
    arrivalType: 'EXPRESS_PARCEL',
    loadingType: null,
    trackingNo: 'MUSETEST-TRK-101',
    stagingLocationId: null,
    status: 'SUBMITTED',
    hasAbnormal: false,
    blockedReason: null,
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

function byTestId(id: string): HTMLElement {
  const el = document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
  if (!el) throw new Error(`未找到元素：${id}`)
  return el
}

/** 打开 el-select 并点选指定文案的选项（Element Plus 下拉传送到 body） */
async function pickSelectOption(selectTestId: string, optionText: string) {
  byTestId(selectTestId).click()
  await settle()
  const item = Array.from(document.body.querySelectorAll('.el-select-dropdown__item')).find((o) =>
    o.textContent?.includes(optionText),
  )
  if (!item) throw new Error(`未找到下拉选项：${optionText}`)
  ;(item as HTMLElement).click()
  await settle()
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

describe('WMS 入库单列表联调 real 模式', { timeout: 30000 }, () => {
  it('列表拉取：请求路径/参数与契约 v1.0.2 对齐，目录回填客户代码、状态标签映射', async () => {
    const fetchMock = vi.fn(async (input: string, _init?: RequestInit) => {
      void _init
      if (input.includes('/api/wms/inbound-orders')) {
        return jsonResponse(
          ok([
            inboundDto({}),
            inboundDto({
              id: 42,
              docNo: 'IB2612070022',
              customerId: 12,
              trackingNo: 'MUSETEST-TRK-102',
              status: 'RECEIVING',
            }),
          ]),
        )
      }
      if (input.includes('/api/wms/customers')) {
        return jsonResponse(ok([customerDto(11, '5PAE001'), customerDto(12, '5PAE003')]))
      }
      throw new Error(`未预期的请求: ${input}`)
    })
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = await mountPage(ReceivingView)
    await settle()
    const listCall = fetchMock.mock.calls.find(([url]) => url.includes('/api/wms/inbound-orders'))
    expect(listCall?.[0]).toBe('http://api.test/api/wms/inbound-orders?warehouseId=21')
    expect((listCall?.[1]?.headers as Record<string, string>)['X-Tenant-Id']).toBe('7')
    const text = wrapper.text()
    expect(text).toContain('IB2612070021')
    expect(text).toContain('IB2612070022')
    expect(text).toContain('5PAE001')
    expect(text).toContain('5PAE003')
    expect(text).toContain('MUSETEST-TRK-101')
    expect(text).toContain('已提交（待入库）')
    expect(text).toContain('收货中')
    expect(wrapper.find('[data-testid="wms-receiving-error"]').exists()).toBe(false)
  })

  it('状态筛选：前端状态码映射为后端枚举名作为 status 参数重新拉取并重渲染', async () => {
    const fetchMock = vi.fn(async (input: string) => {
      if (input.includes('status=RECEIVING')) {
        return jsonResponse(
          ok([
            inboundDto({
              id: 42,
              docNo: 'IB2612070022',
              trackingNo: 'MUSETEST-TRK-102',
              status: 'RECEIVING',
            }),
          ]),
        )
      }
      if (input.includes('/api/wms/inbound-orders')) {
        return jsonResponse(
          ok([
            inboundDto({}),
            inboundDto({
              id: 42,
              docNo: 'IB2612070022',
              trackingNo: 'MUSETEST-TRK-102',
              status: 'RECEIVING',
            }),
          ]),
        )
      }
      if (input.includes('/api/wms/customers')) {
        return jsonResponse(ok([customerDto(11, '5PAE001')]))
      }
      throw new Error(`未预期的请求: ${input}`)
    })
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = await mountPage(ReceivingView)
    await settle()
    expect(wrapper.text()).toContain('IB2612070021')
    await pickSelectOption('wms-receiving-status-filter', '收货中')
    const filterCall = fetchMock.mock.calls.find(([url]) => url.includes('status=RECEIVING'))
    expect(filterCall?.[0]).toBe(
      'http://api.test/api/wms/inbound-orders?warehouseId=21&status=RECEIVING',
    )
    const text = wrapper.text()
    expect(text).toContain('IB2612070022')
    expect(text).not.toContain('IB2612070021')
  })

  it('加载失败：后端错误码与文案落页内错误区明示', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        if (input.includes('/api/wms/inbound-orders')) {
          return jsonResponse(
            { code: 'WAREHOUSE_NOT_FOUND', message: '仓库不存在或无权访问', data: null },
            400,
          )
        }
        if (input.includes('/api/wms/customers')) return jsonResponse(ok([]))
        throw new Error(`未预期的请求: ${input}`)
      }),
    )
    const wrapper = await mountPage(ReceivingView)
    await settle()
    const errorArea = wrapper.find('[data-testid="wms-receiving-error"]')
    expect(errorArea.exists()).toBe(true)
    expect(errorArea.text()).toContain('WAREHOUSE_NOT_FOUND')
    expect(errorArea.text()).toContain('仓库不存在或无权访问')
  })
})
