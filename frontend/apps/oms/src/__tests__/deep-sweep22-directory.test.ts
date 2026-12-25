import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import InboundView from '../views/InboundView.vue'
import ExceptionParcelsView from '../views/ExceptionParcelsView.vue'
import { session } from '../session'
import { mountPage, seedSession } from './helpers'

/**
 * 深挖二十二轮 · 辅助目录吞错收口（OMS）：
 * 业务仓目录失败落列表错误区；选中仓代码无法解析为 ID 时拦截查询、
 * 不下发无筛选请求；处置状态集只读面失败并入 list-error。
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
async function pickSelectOption(selectTestId: string, optionText: string) {
  const select = byTestId(selectTestId)
  const popperId = select.querySelector('input')?.getAttribute('aria-controls')
  select.click()
  await settle()
  const scope = (popperId && document.getElementById(popperId)) || document.body
  const item = [...scope.querySelectorAll<HTMLElement>('.el-select-dropdown__item')].find((o) =>
    o.textContent?.includes(optionText),
  )
  if (!item) throw new Error(`未找到下拉选项：${optionText}`)
  item.click()
  await settle()
}

interface StubOpts {
  warehousesFail?: boolean
  dispositionFail?: boolean
}

function stubBackend(opts: StubOpts = {}) {
  const calls: { url: string; method: string }[] = []
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
    const url = new URL(String(input))
    const method = init?.method ?? 'GET'
    calls.push({ url: String(input), method })
    if (url.pathname === '/api/oms/warehouses/business') {
      if (opts.warehousesFail) return fail('业务仓库目录服务不可用')
      return jsonResponse(ok([{ id: 21, code: 'MUSEZIYING', name: '自营仓', enabled: true }]))
    }
    if (url.pathname === '/api/oms/inbound-orders' && method === 'GET') {
      return jsonResponse(ok({ items: [], total: 0, page: 0, size: 10 }))
    }
    if (url.pathname === '/api/oms/exception-parcels' && method === 'GET') {
      return jsonResponse(ok({ items: [], total: 0, page: 0, size: 20 }))
    }
    if (url.pathname === '/api/oms/disposition-states') {
      if (opts.dispositionFail) return fail('处置状态集读取超时')
      return jsonResponse(ok([]))
    }
    if (url.pathname === '/api/oms/products') return jsonResponse(ok([]))
    throw new Error(`未预期的请求: ${method} ${String(input)}`)
  })
  vi.stubGlobal('fetch', fetchMock)
  return { calls }
}

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
  seedSession({ account: 'musetest' })
  session.result!.menus = [
    { code: 'oms.warehouse-service.inbound', title: '入库预报', path: '/service/inbound' },
  ]
})
afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('深挖二十二轮 · OMS 辅助目录吞错收口', { timeout: 30000 }, () => {
  it('S2 业务仓目录 reject 落列表错误区；选中仓无法解析拦截查询不下发无筛选请求', async () => {
    const { calls } = stubBackend({ warehousesFail: true })
    await mountPage(InboundView)
    await settle()
    const error = byTestId('oms-inbound-list-error')
    expect(error.textContent).toContain('业务仓库目录加载失败')
    expect(error.textContent).toContain('业务仓库目录服务不可用')
    const listCallsBefore = calls.filter(
      (c) => new URL(c.url).pathname === '/api/oms/inbound-orders',
    ).length
    // 目录失败时筛选选项回落会话仓代码；选中后代码→ID 解析失败必须拦截
    await pickSelectOption('oms-inbound-filter-warehouse', 'MUSEZIYING')
    const listCallsAfter = calls.filter(
      (c) => new URL(c.url).pathname === '/api/oms/inbound-orders',
    ).length
    expect(listCallsAfter).toBe(listCallsBefore)
    expect(byTestId('oms-inbound-list-error').textContent).toContain('业务仓库目录加载失败')
  })

  it('S3 处置状态集只读面 reject 并入 list-error 明示原文', async () => {
    stubBackend({ dispositionFail: true })
    await mountPage(ExceptionParcelsView)
    await settle()
    const error = byTestId('oms-exception-parcels-list-error')
    expect(error.textContent).toContain('处置状态集目录加载失败')
    expect(error.textContent).toContain('处置状态集读取超时')
  })
})
