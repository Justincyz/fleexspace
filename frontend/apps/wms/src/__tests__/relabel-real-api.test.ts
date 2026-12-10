import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import RelabelView from '../views/RelabelView.vue'
import { session } from '../session'
import { mountPage, seedSession } from './helpers'

/**
 * WMS 换标服务页 real 模式组件测试（仓库切换面补齐包）：
 * 队列按壳层当前仓向服务端回读——当前仓数字 ID 以会话装配下发的
 * WarehouseOption.id 为真源（联调静态上下文故意设为第三值 999，
 * 断言其不被使用）；壳层切仓后以新仓 ID 重新回读，列表与四状态
 * 页签计数随仓刷新、两仓作业互不可见。以 stub fetch 在客户端
 * 边界断言；真后端联合实跑见本包抽验记录（frontend/README §48）。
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

function record(id: number, warehouseId: number, status: string, docNo: string) {
  return {
    id,
    docNo,
    returnOrderId: 501,
    returnLineId: 5011,
    customerId: 7,
    warehouseId,
    productId: 31,
    newFnsku: 'X002NEW',
    newFnskuBarcode: 'X002NEW',
    plannedQty: 2,
    completedQty: status === 'COMPLETED' ? 2 : 0,
    status,
    createdBy: 'wms-operator',
    updatedBy: 'wms-operator',
    createdAt: '2026-12-10T01:00:00Z',
    updatedAt: '2026-12-10T01:00:00Z',
  }
}

const QUEUE_BY_WAREHOUSE: Record<number, ReturnType<typeof record>[]> = {
  11: [record(101, 11, 'PENDING', 'FRST00000101')],
  22: [record(201, 22, 'PROCESSING', 'FRST00000201'), record(202, 22, 'COMPLETED', 'FRST00000202')],
}

const calls: { url: string; method: string }[] = []

function stubFetch() {
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
    const url = String(input)
    calls.push({ url, method: init?.method ?? 'GET' })
    const parsed = new URL(url)
    if (parsed.pathname.endsWith('/api/wms/relabel-work-records')) {
      const wid = Number(parsed.searchParams.get('warehouseId'))
      return jsonResponse(ok(QUEUE_BY_WAREHOUSE[wid] ?? []))
    }
    return jsonResponse({ code: 'NOT_FOUND', message: `未预期的请求：${url}`, data: null }, 404)
  })
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

function queueCalls(): URL[] {
  return calls
    .filter((c) => c.method === 'GET' && c.url.includes('/api/wms/relabel-work-records'))
    .map((c) => new URL(c.url))
}

beforeEach(() => {
  calls.length = 0
  stubFetch()
  configureApi({
    mode: 'real',
    baseUrl: 'http://api.test',
    tenantId: '7',
    context: { warehouseId: 999 },
  })
  seedSession()
  // 会话装配两仓（real /me 下发形状：WarehouseOption 带数字 ID）
  if (session.result) {
    session.result.warehouses = [
      { id: 11, code: 'WH-A', name: '甲仓', timeZone: 'UTC', currency: 'USD' },
      { id: 22, code: 'WH-B', name: '乙仓', timeZone: 'UTC', currency: 'USD' },
    ]
  }
  session.currentWarehouseCode = 'WH-A'
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('WMS 换标服务页 · real 模式仓库切换', () => {
  it('首载按会话当前仓 ID 回读（非静态上下文）；切仓以新仓 ID 重载、计数随仓刷新', async () => {
    const wrapper = await mountPage(RelabelView)
    await settle()

    // 首载：warehouseId = 会话当前仓 WH-A 的装配 ID 11（静态上下文 999 不被使用）
    const first = queueCalls()
    expect(first.length).toBeGreaterThan(0)
    expect(first[first.length - 1]?.searchParams.get('warehouseId')).toBe('11')
    const tableA = wrapper.find('[data-testid="wms-relabel-table"]').text()
    expect(tableA).toContain('FRST00000101')
    expect(tableA).not.toContain('FRST00000201')
    const tabsA = byTestId('wms-relabel-tabs').textContent ?? ''
    expect(tabsA).toContain('全部（1）')
    expect(tabsA).toContain('待处理（1）')
    expect(tabsA).toContain('处理中（0）')

    // 壳层切仓 → 以 WH-B 的装配 ID 22 重新回读
    session.currentWarehouseCode = 'WH-B'
    await settle()
    const after = queueCalls()
    expect(after[after.length - 1]?.searchParams.get('warehouseId')).toBe('22')
    const tableB = wrapper.find('[data-testid="wms-relabel-table"]').text()
    expect(tableB).toContain('FRST00000201')
    expect(tableB).toContain('FRST00000202')
    expect(tableB).not.toContain('FRST00000101')
    const tabsB = byTestId('wms-relabel-tabs').textContent ?? ''
    expect(tabsB).toContain('全部（2）')
    expect(tabsB).toContain('待处理（0）')
    expect(tabsB).toContain('处理中（1）')
    expect(tabsB).toContain('已处理（1）')
    expect(wrapper.find('.page-head').text()).toContain('WH-B')
  })
})
