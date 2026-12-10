import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import InventoryAnalysisView from '../views/InventoryAnalysisView.vue'
import AgeAnalysisView from '../views/AgeAnalysisView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * OMS 统计分析两页 · real 模式（统计分析两页接线包 2026-12-10，契约
 * OMS v1.0.18，后端 §63）：列表参数逐字（account 定范围、不带
 * customerId、窗口按日下发双闭）；目录回读（业务仓库/产品）供筛选与
 * 代码回填；合计以后端 totals 回读呈现；子账号无统计菜单 403 后端
 * 原文落错误区（逐页服务端权限校验的页面落点）。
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

function maybeTestId(id: string): HTMLElement | null {
  return document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
}

function bodyRows(tableTestId: string): HTMLElement[] {
  return [
    ...document.body.querySelectorAll<HTMLElement>(
      `[data-testid="${tableTestId}"] .el-table__body tbody tr`,
    ),
  ]
}

function footerText(tableTestId: string): string {
  const footer = document.body.querySelector(
    `[data-testid="${tableTestId}"] .el-table__footer-wrapper`,
  )
  return footer?.textContent ?? ''
}

const PERIOD_FIXTURE = {
  rows: [
    {
      customerId: 11,
      warehouseId: 21,
      productId: 41,
      quality: 'POSITIVE',
      openingQty: 2,
      inboundQty: 10,
      returnQty: 3,
      transferQty: -4,
      outboundQty: -6,
      adjustQty: -1,
      stocktakeQty: -2,
      disposalQty: 0,
      closingQty: 2,
      anomaly: false,
      anomalyReasons: [],
    },
    {
      customerId: 11,
      warehouseId: 21,
      productId: 41,
      quality: 'DEFECTIVE',
      openingQty: 0,
      inboundQty: 0,
      returnQty: 5,
      transferQty: 4,
      outboundQty: 0,
      adjustQty: 0,
      stocktakeQty: 0,
      disposalQty: -2,
      closingQty: 7,
      anomaly: false,
      anomalyReasons: [],
    },
  ],
  totals: {
    openingQty: 2,
    inboundQty: 10,
    returnQty: 8,
    transferQty: 0,
    outboundQty: -6,
    adjustQty: -1,
    stocktakeQty: -2,
    disposalQty: -2,
    closingQty: 9,
  },
  anomalies: [],
  from: '2026-11-11T00:00:00.000Z',
  to: '2026-12-10T23:59:59.999Z',
}

const AGE_FIXTURE = {
  rows: [
    {
      customerId: 11,
      warehouseId: 21,
      productId: 41,
      quality: 'DEFECTIVE',
      bucket0To30: 3,
      bucket31To60: 4,
      bucket61To90: 0,
      bucket91To180: 0,
      bucketOver180: 0,
      totalQty: 7,
      totalWeightKg: 3.5,
      totalVolumeCbm: 0.0028,
      totalDeclaredAmount: 70,
      averageAgeDays: 28.14,
      anomaly: false,
      anomalyReasons: [],
    },
  ],
  totals: {
    bucket0To30: 3,
    bucket31To60: 4,
    bucket61To90: 0,
    bucket91To180: 0,
    bucketOver180: 0,
    totalQty: 7,
    totalWeightKg: 3.5,
    totalVolumeCbm: 0.0028,
    totalDeclaredAmount: 70,
    averageAgeDays: 28.14,
  },
  asOf: '2026-12-10',
}

interface StubOptions {
  ageError?: { status: number; body: unknown }
}

function stubBackend(opts: StubOptions = {}) {
  const calls: { url: string; method: string }[] = []
  const fetchMock = vi.fn(async (input: string | URL | Request, init?: RequestInit) => {
    const url = String(input)
    calls.push({ url, method: init?.method ?? 'GET' })
    const u = new URL(url)
    const path = u.pathname
    if (path === '/api/oms/warehouses/business') {
      return jsonResponse(ok([{ id: 21, code: 'DEVWH01', name: '开发仓', enabled: true }]))
    }
    if (path === '/api/oms/products') {
      return jsonResponse(ok([{ id: 41, sku: 'DEV-SKU-001' }]))
    }
    if (path === '/api/oms/report/inventory-analysis') {
      return jsonResponse(ok(PERIOD_FIXTURE))
    }
    if (path === '/api/oms/report/age-analysis') {
      if (opts.ageError) return jsonResponse(opts.ageError.body, opts.ageError.status)
      return jsonResponse(ok(AGE_FIXTURE))
    }
    return jsonResponse({ code: 'NOT_FOUND', message: `未预期的请求：${url}`, data: null }, 404)
  })
  vi.stubGlobal('fetch', fetchMock)
  return { calls }
}

function reportCalls(calls: { url: string }[], path: string): URL[] {
  return calls.filter((c) => new URL(c.url).pathname === path).map((c) => new URL(c.url))
}

beforeEach(() => {
  configureApi({
    mode: 'real',
    baseUrl: 'http://api.test',
    tenantId: '1',
    context: { customerId: 11, warehouseId: 21 },
  })
  seedSession({ account: 'devcust', customerCode: '5PAE001' })
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMS 库存分析 · real 模式（客户维度服务端统计）', { timeout: 30000 }, () => {
  it('挂载回读：参数逐字（account 定范围、不带 customerId、窗口双闭）+ 目录回填 + 合计回读', async () => {
    const { calls } = stubBackend()
    await mountPage(InventoryAnalysisView)
    await settle()
    const first = reportCalls(calls, '/api/oms/report/inventory-analysis')[0]!
    expect(first.searchParams.get('account')).toBe('devcust')
    expect(first.searchParams.get('customerId')).toBeNull()
    expect(first.searchParams.get('from')).toMatch(/T00:00:00\.000Z$/)
    expect(first.searchParams.get('to')).toMatch(/T23:59:59\.999Z$/)
    expect(first.searchParams.get('warehouseId')).toBeNull()
    const rows = bodyRows('oms-statistics-inventory-table')
    expect(rows.length).toBe(2)
    expect(rows[0]!.textContent).toContain('DEVWH01')
    expect(rows[0]!.textContent).toContain('DEV-SKU-001')
    expect(rows[1]!.textContent).toContain('次品')
    // 合计行以后端 totals 回读（期末 9、退件 8）
    const footer = footerText('oms-statistics-inventory-table')
    expect(footer).toContain('合计')
    expect(footer).toContain('9')
  })
})

describe('OMS 库龄分析 · real 模式（客户维度服务端统计）', { timeout: 30000 }, () => {
  it('挂载回读：asOf/account 参数逐字、次品行分段与加权回读呈现', async () => {
    const { calls } = stubBackend()
    await mountPage(AgeAnalysisView)
    await settle()
    const first = reportCalls(calls, '/api/oms/report/age-analysis')[0]!
    expect(first.searchParams.get('account')).toBe('devcust')
    expect(first.searchParams.get('customerId')).toBeNull()
    expect(first.searchParams.get('asOf')).toBe(new Date().toISOString().slice(0, 10))
    const rows = bodyRows('oms-statistics-aging-table')
    expect(rows.length).toBe(1)
    expect(rows[0]!.textContent).toContain('次品')
    expect(rows[0]!.textContent).toContain('28.14')
    expect(footerText('oms-statistics-aging-table')).toContain('7')
  })

  it('子账号无库龄分析菜单 403：后端原文落错误区', async () => {
    stubBackend({
      ageError: {
        status: 403,
        body: { code: 'FORBIDDEN', message: '无统计分析/库龄分析菜单权限', data: null },
      },
    })
    await mountPage(AgeAnalysisView)
    await settle()
    const error = maybeTestId('oms-statistics-aging-error')
    expect(error).toBeTruthy()
    expect(error!.textContent).toContain('[FORBIDDEN] 无统计分析/库龄分析菜单权限')
    expect(bodyRows('oms-statistics-aging-table').length).toBe(0)
  })
})
