import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import InventoryAnalysisView from '../views/InventoryAnalysisView.vue'
import AgeAnalysisView from '../views/AgeAnalysisView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * OMP 统计分析两页 · real 模式（统计分析两页接线包 2026-12-10，契约
 * OMP v1.0.21，后端 §63）：目录回读供筛选与代码回填；库存分析参数
 * 逐字（窗口按日下发双闭、筛选缺省不下发）；合计以后端 totals 回读
 * 呈现（夹具 totals 与明细故意不一致于前端自算路径——合计列断言以
 * totals 为准）；窗口倒置 400 后端原文落错误区；库龄分析 asOf 参数
 * 逐字与合计加权回读呈现。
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
      productId: 31,
      quality: 'POSITIVE',
      openingQty: 4,
      inboundQty: 10,
      returnQty: 0,
      transferQty: 0,
      outboundQty: -6,
      adjustQty: 0,
      stocktakeQty: 0,
      disposalQty: 0,
      closingQty: 8,
      anomaly: false,
      anomalyReasons: [],
    },
    {
      customerId: 11,
      warehouseId: 21,
      productId: 31,
      quality: 'DEFECTIVE',
      openingQty: 0,
      inboundQty: 0,
      returnQty: 5,
      transferQty: 0,
      outboundQty: 0,
      adjustQty: 0,
      stocktakeQty: 0,
      disposalQty: -8,
      closingQty: -3,
      anomaly: true,
      anomalyReasons: ['期末库存为负（-3）'],
    },
  ],
  totals: {
    openingQty: 4,
    inboundQty: 10,
    returnQty: 5,
    transferQty: 0,
    outboundQty: -6,
    adjustQty: 0,
    stocktakeQty: 0,
    disposalQty: -8,
    closingQty: 5,
  },
  anomalies: [
    {
      customerId: 11,
      warehouseId: 21,
      productId: 31,
      quality: 'DEFECTIVE',
      openingQty: 0,
      inboundQty: 0,
      returnQty: 5,
      transferQty: 0,
      outboundQty: 0,
      adjustQty: 0,
      stocktakeQty: 0,
      disposalQty: -8,
      closingQty: -3,
      anomaly: true,
      anomalyReasons: ['期末库存为负（-3）'],
    },
  ],
  from: '2026-11-11T00:00:00.000Z',
  to: '2026-12-10T23:59:59.999Z',
}

const AGE_FIXTURE = {
  rows: [
    {
      customerId: 11,
      warehouseId: 21,
      productId: 31,
      quality: 'POSITIVE',
      bucket0To30: 12,
      bucket31To60: 8,
      bucket61To90: 0,
      bucket91To180: 0,
      bucketOver180: 0,
      totalQty: 20,
      totalWeightKg: 10,
      totalVolumeCbm: 0.008,
      totalDeclaredAmount: 200,
      averageAgeDays: 23,
      anomaly: false,
      anomalyReasons: [],
    },
  ],
  totals: {
    bucket0To30: 12,
    bucket31To60: 8,
    bucket61To90: 0,
    bucket91To180: 0,
    bucketOver180: 0,
    totalQty: 20,
    totalWeightKg: 10,
    totalVolumeCbm: 0.008,
    totalDeclaredAmount: 200,
    averageAgeDays: 23,
  },
  asOf: '2026-12-10',
}

interface StubOptions {
  periodError?: { status: number; body: unknown }
}

function stubBackend(opts: StubOptions = {}) {
  const calls: { url: string; method: string }[] = []
  const fetchMock = vi.fn(async (input: string | URL | Request, init?: RequestInit) => {
    const url = String(input)
    calls.push({ url, method: init?.method ?? 'GET' })
    const u = new URL(url)
    const path = u.pathname
    if (path === '/api/omp/customers') {
      return jsonResponse(
        ok([
          { id: 11, code: '5PAE001' },
          { id: 12, code: '5PAE002' },
        ]),
      )
    }
    if (path === '/api/omp/warehouses') {
      return jsonResponse(
        ok([
          { id: 21, code: 'DEVWH01' },
          { id: 22, code: 'DEVWH02' },
        ]),
      )
    }
    if (path === '/api/omp/products') {
      return jsonResponse(ok([{ id: 31, customerId: 11, sku: 'DEV-SKU-001' }]))
    }
    if (path === '/api/omp/report/inventory-analysis') {
      if (opts.periodError) return jsonResponse(opts.periodError.body, opts.periodError.status)
      return jsonResponse(ok(PERIOD_FIXTURE))
    }
    if (path === '/api/omp/report/age-analysis') {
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
  seedSession({
    profile: {
      account: 'tester',
      displayName: '测试用户',
      email: 'tester@example.com',
      phone: '13000000000',
      roleName: '超级管理员',
      accountType: 'employee',
    },
  })
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMP 库存分析 · real 模式（服务端统计回读）', { timeout: 30000 }, () => {
  it('挂载回读：参数逐字（窗口双闭、筛选缺省不下发）+ 目录回填 + 合计以 totals 为准 + anomaly 呈现', async () => {
    const { calls } = stubBackend()
    await mountPage(InventoryAnalysisView)
    await settle()
    const first = reportCalls(calls, '/api/omp/report/inventory-analysis')[0]!
    expect(first.searchParams.get('from')).toMatch(/T00:00:00\.000Z$/)
    expect(first.searchParams.get('to')).toMatch(/T23:59:59\.999Z$/)
    expect(first.searchParams.get('customerId')).toBeNull()
    expect(first.searchParams.get('warehouseId')).toBeNull()
    expect(first.searchParams.get('productId')).toBeNull()
    const rows = bodyRows('omp-statistics-inventory-table')
    expect(rows.length).toBe(2)
    expect(rows[0]!.textContent).toContain('5PAE001')
    expect(rows[0]!.textContent).toContain('DEVWH01')
    expect(rows[0]!.textContent).toContain('DEV-SKU-001')
    expect(rows[1]!.className).toContain('anomaly-row')
    expect(rows[1]!.textContent).toContain('期末库存为负（-3）')
    // 合计行以后端 totals 回读呈现（处置合计 -8 为 totals 特征值）
    expect(footerText('omp-statistics-inventory-table')).toContain('-8')
    expect(footerText('omp-statistics-inventory-table')).toContain('合计')
    const alert = maybeTestId('omp-statistics-inventory-anomalies')
    expect(alert).toBeTruthy()
    expect(alert!.textContent).toContain('数据异常 1 行')
  })

  it('窗口倒置 400：后端原文落错误区（[VALIDATION_FAILED] + 文案逐字）', async () => {
    stubBackend({
      periodError: {
        status: 400,
        body: {
          code: 'VALIDATION_FAILED',
          message: '统计窗口非法：from / to 必填且 to 不得早于 from',
          data: null,
        },
      },
    })
    await mountPage(InventoryAnalysisView)
    await settle()
    const error = maybeTestId('omp-statistics-inventory-error')
    expect(error).toBeTruthy()
    expect(error!.textContent).toContain(
      '[VALIDATION_FAILED] 统计窗口非法：from / to 必填且 to 不得早于 from',
    )
    expect(bodyRows('omp-statistics-inventory-table').length).toBe(0)
  })
})

describe('OMP 库龄分析 · real 模式（服务端统计回读）', { timeout: 30000 }, () => {
  it('挂载回读：asOf = 今天（YYYY-MM-DD）逐字、行与合计加权回读呈现', async () => {
    const { calls } = stubBackend()
    await mountPage(AgeAnalysisView)
    await settle()
    const first = reportCalls(calls, '/api/omp/report/age-analysis')[0]!
    const today = new Date().toISOString().slice(0, 10)
    expect(first.searchParams.get('asOf')).toBe(today)
    expect(first.searchParams.get('customerId')).toBeNull()
    const rows = bodyRows('omp-statistics-aging-table')
    expect(rows.length).toBe(1)
    expect(rows[0]!.textContent).toContain('DEV-SKU-001')
    expect(rows[0]!.textContent).toContain('23')
    const footer = footerText('omp-statistics-aging-table')
    expect(footer).toContain('20')
    expect(footer).toContain('23')
  })
})
