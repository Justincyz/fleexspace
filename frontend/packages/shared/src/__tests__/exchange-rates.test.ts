import { describe, expect, it, vi } from 'vitest'
import {
  createApiClient,
  deleteOmpExchangeRate,
  listOmpExchangeRateOperationLogs,
  listOmpExchangeRates,
  saveOmpExchangeRate,
  type ExchangeRateDto,
  type FetchFn,
} from '../api'
import {
  deleteExchangeRateLocal,
  filterAuditLogsLocal,
  MOCK_EXCHANGE_RATE_LOGS,
  MOCK_EXCHANGE_RATES,
  searchExchangeRatesLocal,
  upsertExchangeRateLocal,
} from '../masterdata'

/**
 * OMP 汇率管理（系统设置 · TC-WP01-014 汇率腿，OMP 汇率管理页接线包
 * 2026-12-10，契约 OMP v1.0.20，后端 §62）：real 四端点路径/参数/请求体
 * 逐字；mock 本地规则与后端 SystemSettingService 逐项同语义——搜索包含
 * 匹配（不分大小写）、upsert 同币对原地更新 + 校验顺序与中文文案、
 * 删除物理移除 + 审计留痕、不存在 404 原文。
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

const RATE_DTO: ExchangeRateDto = {
  id: 1,
  fromCurrency: 'USD',
  toCurrency: 'CNY',
  rate: 7.123456,
  createdAt: '2026-12-05T02:00:00Z',
  updatedAt: '2026-12-08T03:15:00Z',
}

describe('OMP 汇率管理 · real 端点（契约 v1.0.20）', () => {
  it('列表：路径逐字；keyword 入 query、缺省不下发', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok([RATE_DTO])))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    const result = await listOmpExchangeRates(client, 'usd')
    expect(result).toEqual([RATE_DTO])
    expect(fetchFn.mock.calls[0]![0]).toBe('http://api.test/api/omp/exchange-rates?keyword=usd')
    expect(fetchFn.mock.calls[0]![1]?.method).toBe('GET')
    await listOmpExchangeRates(client)
    expect(fetchFn.mock.calls[1]![0]).toBe('http://api.test/api/omp/exchange-rates')
  })

  it('维护：POST 路径与请求体逐字（upsert 同口径，回保存后视图）', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(RATE_DTO)))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    const saved = await saveOmpExchangeRate(client, {
      fromCurrency: 'USD',
      toCurrency: 'CNY',
      rate: 7.123456,
    })
    expect(saved).toEqual(RATE_DTO)
    expect(fetchFn.mock.calls[0]![0]).toBe('http://api.test/api/omp/exchange-rates')
    expect(fetchFn.mock.calls[0]![1]?.method).toBe('POST')
    expect(JSON.parse(fetchFn.mock.calls[0]![1]?.body as string)).toEqual({
      fromCurrency: 'USD',
      toCurrency: 'CNY',
      rate: 7.123456,
    })
  })

  it('删除：DELETE 路径逐字（物理删除面）', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(null)))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    await deleteOmpExchangeRate(client, 7)
    expect(fetchFn.mock.calls[0]![0]).toBe('http://api.test/api/omp/exchange-rates/7')
    expect(fetchFn.mock.calls[0]![1]?.method).toBe('DELETE')
  })

  it('操作日志：路径逐字、筛选/分页参数入 query 且不下发 targetType（后端固定）', async () => {
    const pageDto = { items: [], total: 0, page: 0, size: 50 }
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(pageDto)))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
    const result = await listOmpExchangeRateOperationLogs(client, {
      action: 'EXCHANGE_RATE_UPDATED',
      actorAccount: 'omp-operator',
      page: 0,
      size: 50,
    })
    expect(result).toEqual(pageDto)
    const url = fetchFn.mock.calls[0]![0]
    expect(url).toBe(
      'http://api.test/api/omp/exchange-rates/operation-logs?action=EXCHANGE_RATE_UPDATED' +
        '&actorAccount=omp-operator&page=0&size=50',
    )
    expect(url).not.toContain('targetType')
  })
})

describe('OMP 汇率管理 · mock 本地规则（与 SystemSettingService 同语义）', () => {
  it('搜索：空白全量原序；关键字对源/目标币种包含匹配（不分大小写、trim）', () => {
    expect(searchExchangeRatesLocal(MOCK_EXCHANGE_RATES)).toHaveLength(4)
    expect(searchExchangeRatesLocal(MOCK_EXCHANGE_RATES, '   ')).toHaveLength(4)
    expect(searchExchangeRatesLocal(MOCK_EXCHANGE_RATES, 'usd').map((r) => r.id)).toEqual([
      1, 2, 3, 4,
    ])
    expect(searchExchangeRatesLocal(MOCK_EXCHANGE_RATES, ' eur ').map((r) => r.id)).toEqual([2, 3])
    expect(searchExchangeRatesLocal(MOCK_EXCHANGE_RATES, 'JPY')).toEqual([])
  })

  it('维护新建：追加新行、createdAt=updatedAt=now、审计 EXCHANGE_RATE_UPDATED 留痕', () => {
    const result = upsertExchangeRateLocal(
      MOCK_EXCHANGE_RATES,
      { fromCurrency: 'USD', toCurrency: 'JPY', rate: 154.32 },
      { nextId: 5, nextLogId: 205, nowIso: '2026-12-10T00:00:00Z' },
    )
    expect(result.ok).toBe(true)
    const { rows, outcome } = result.value!
    expect(rows).toHaveLength(5)
    expect(outcome.created).toBe(true)
    expect(outcome.rate).toEqual({
      id: 5,
      fromCurrency: 'USD',
      toCurrency: 'JPY',
      rate: 154.32,
      createdAtIso: '2026-12-10T00:00:00Z',
      updatedAtIso: '2026-12-10T00:00:00Z',
    })
    expect(outcome.log).toEqual({
      id: 205,
      actorType: 'EMPLOYEE',
      actorAccount: 'omp-operator',
      category: 'CONFIGURATION',
      action: 'EXCHANGE_RATE_UPDATED',
      targetType: 'ExchangeRate',
      targetId: '5',
      detail: 'USD->JPY=154.32',
      createdAtIso: '2026-12-10T00:00:00Z',
    })
    // 入参种子不被原地修改
    expect(MOCK_EXCHANGE_RATES).toHaveLength(4)
  })

  it('维护同币对：原地更新（id/createdAt 不变、rate 与 updatedAt 刷新、列表恒 1 条）', () => {
    const result = upsertExchangeRateLocal(
      MOCK_EXCHANGE_RATES,
      { fromCurrency: 'USD', toCurrency: 'CNY', rate: 7.2 },
      { nextId: 99, nextLogId: 206, nowIso: '2026-12-10T01:00:00Z' },
    )
    expect(result.ok).toBe(true)
    const { rows, outcome } = result.value!
    expect(rows).toHaveLength(4)
    expect(outcome.created).toBe(false)
    expect(outcome.rate.id).toBe(1)
    expect(outcome.rate.rate).toBe(7.2)
    expect(outcome.rate.createdAtIso).toBe('2026-12-05T02:00:00Z')
    expect(outcome.rate.updatedAtIso).toBe('2026-12-10T01:00:00Z')
    expect(outcome.log.detail).toBe('USD->CNY=7.2')
  })

  it('维护校验：顺序与后端一致、文案原文（币种空 → 汇率空 → ≤0 → 同币对）', () => {
    const ctx = { nextId: 5, nextLogId: 205, nowIso: '2026-12-10T00:00:00Z' }
    const blank = upsertExchangeRateLocal(
      MOCK_EXCHANGE_RATES,
      { fromCurrency: ' ', toCurrency: '', rate: null },
      ctx,
    )
    expect(blank).toEqual({
      ok: false,
      code: 'VALIDATION_FAILED',
      message: '源币种不能为空',
    })
    const blankTo = upsertExchangeRateLocal(
      MOCK_EXCHANGE_RATES,
      { fromCurrency: 'USD', toCurrency: '', rate: null },
      ctx,
    )
    expect(blankTo.message).toBe('目标币种不能为空')
    const nullRate = upsertExchangeRateLocal(
      MOCK_EXCHANGE_RATES,
      { fromCurrency: 'USD', toCurrency: 'CNY', rate: null },
      ctx,
    )
    expect(nullRate.message).toBe('汇率不能为空')
    const zeroRate = upsertExchangeRateLocal(
      MOCK_EXCHANGE_RATES,
      { fromCurrency: 'USD', toCurrency: 'CNY', rate: 0 },
      ctx,
    )
    expect(zeroRate.message).toBe('汇率必须大于 0')
    const samePair = upsertExchangeRateLocal(
      MOCK_EXCHANGE_RATES,
      { fromCurrency: 'USD', toCurrency: 'USD', rate: 1 },
      ctx,
    )
    expect(samePair).toEqual({
      ok: false,
      code: 'VALIDATION_FAILED',
      message: '源币种与目标币种不能相同',
    })
  })

  it('删除：物理移除 + 审计 EXCHANGE_RATE_DELETED；不存在回 NOT_FOUND 原文', () => {
    const result = deleteExchangeRateLocal(MOCK_EXCHANGE_RATES, 2, {
      nextLogId: 207,
      nowIso: '2026-12-10T02:00:00Z',
    })
    expect(result.ok).toBe(true)
    expect(result.value!.rows.map((r) => r.id)).toEqual([1, 3, 4])
    expect(result.value!.outcome.log.action).toBe('EXCHANGE_RATE_DELETED')
    expect(result.value!.outcome.log.detail).toBe('EUR->USD=1.08425')
    const missing = deleteExchangeRateLocal(MOCK_EXCHANGE_RATES, 42, {
      nextLogId: 208,
      nowIso: '2026-12-10T02:00:00Z',
    })
    expect(missing).toEqual({ ok: false, code: 'NOT_FOUND', message: '汇率不存在: 42' })
  })

  it('操作日志本地回读：固定 ExchangeRate 集经通用审计筛选（动作等值 + id 降序分页）', () => {
    const updated = filterAuditLogsLocal(
      MOCK_EXCHANGE_RATE_LOGS,
      { targetType: 'ExchangeRate', action: 'EXCHANGE_RATE_UPDATED' },
      0,
      50,
    )
    expect(updated.total).toBe(3)
    expect(updated.items.map((l) => l.id)).toEqual([204, 203, 202])
    const all = filterAuditLogsLocal(MOCK_EXCHANGE_RATE_LOGS, { targetType: 'ExchangeRate' }, 0, 2)
    expect(all.total).toBe(4)
    expect(all.items.map((l) => l.id)).toEqual([204, 203])
  })
})
