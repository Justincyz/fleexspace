import { describe, expect, it, vi } from 'vitest'
import { createApiClient, listOmpAuditLogs, type FetchFn } from '../api'
import {
  AUDIT_LOG_CATEGORY_OPTIONS,
  auditLogCategoryLabel,
  classifyAuditLogLocal,
  filterAuditLogsLocal,
  MOCK_AUDIT_LOGS,
  MOCK_EXCHANGE_RATE_LOGS,
  upsertExchangeRateLocal,
  MOCK_EXCHANGE_RATES,
} from '../masterdata'

/**
 * 操作审计日志查询面（backend §112，契约 OMP v1.0.45；TC-WP01-015）：
 * real 新增 category / actorType / keyword 筛选且响应带 category；
 * mock 与 AuditService.pageLogs 同语义（分类/操作者类型等值、关键词对
 * 动作/对象/操作者/detail 不分大小写包含、空白不过滤、id 降序分页）。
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

describe('OMP 审计日志分类/关键词查询面', () => {
  it('real：category/actorType/keyword 入 query，响应 category 原样回传', async () => {
    const page = {
      items: [
        {
          id: 901,
          tenantId: 1,
          actorType: 'EMPLOYEE',
          actorAccount: 'omp-admin',
          category: 'CONNECTION',
          action: 'PLATFORM_CONNECTION_CUSTOM_TOKEN_CONNECTED',
          targetType: 'PLATFORM_CONNECTION',
          targetId: '42',
          detail: 'token=[REDACTED]',
          createdAt: '2026-12-17T01:00:00Z',
          updatedAt: '2026-12-17T01:00:00Z',
          createdBy: 'omp-admin',
          updatedBy: null,
        },
      ],
      total: 1,
      page: 0,
      size: 20,
    }
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok(page)))
    const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })

    const result = await listOmpAuditLogs(client, {
      category: 'CONNECTION',
      actorType: 'EMPLOYEE',
      keyword: 'redacted',
      page: 0,
      size: 20,
    })

    expect(result.items[0]?.category).toBe('CONNECTION')
    const url = fetchFn.mock.calls[0]![0]
    expect(url).toContain('/api/omp/audit-logs?')
    expect(url).toContain('category=CONNECTION')
    expect(url).toContain('actorType=EMPLOYEE')
    expect(url).toContain('keyword=redacted')
    expect(url).toContain('page=0')
    expect(url).toContain('size=20')
  })

  it('mock：分类/操作者类型等值与关键词四字段包含匹配同后端语义（§145 不含 detail）', () => {
    expect(
      filterAuditLogsLocal(MOCK_AUDIT_LOGS, { category: 'BATCH' }, 0, 50).items.map(
        (row) => row.id,
      ),
    ).toEqual([107])
    expect(
      filterAuditLogsLocal(MOCK_AUDIT_LOGS, { actorType: 'SYSTEM' }, 0, 50).items.map(
        (row) => row.id,
      ),
    ).toEqual([101])
    // keyword 分别命中 action / targetType / targetId / actorAccount，且不分大小写；detail-only 子串零命中（§145）
    expect(
      filterAuditLogsLocal(MOCK_AUDIT_LOGS, { keyword: ' total=3 ' }, 0, 50).items.map(
        (row) => row.id,
      ),
    ).toEqual([])
    expect(
      filterAuditLogsLocal(MOCK_AUDIT_LOGS, { keyword: 'custom_token' }, 0, 50).items.map(
        (row) => row.id,
      ),
    ).toEqual([106])
    expect(
      filterAuditLogsLocal(MOCK_AUDIT_LOGS, { keyword: 'routing_config' }, 0, 50).items.map(
        (row) => row.id,
      ),
    ).toEqual([105])
    expect(
      filterAuditLogsLocal(MOCK_AUDIT_LOGS, { keyword: 'ic2612010rs' }, 0, 50).items.map(
        (row) => row.id,
      ),
    ).toEqual([101])
    expect(
      filterAuditLogsLocal(MOCK_AUDIT_LOGS, { keyword: 'MUSETEST' }, 0, 50).items.map(
        (row) => row.id,
      ),
    ).toEqual([104, 103])
    expect(filterAuditLogsLocal(MOCK_AUDIT_LOGS, { keyword: '   ' }, 0, 50).total).toBe(
      MOCK_AUDIT_LOGS.length,
    )
    expect(
      filterAuditLogsLocal(
        MOCK_AUDIT_LOGS,
        { category: 'CONFIGURATION', actorType: 'EMPLOYEE', keyword: 'routing' },
        0,
        50,
      ).items.map((row) => row.id),
    ).toEqual([105])
  })

  it('分类口径：四类选项/标签、批量优先于连接与配置、种子与汇率留痕带分类', () => {
    expect(AUDIT_LOG_CATEGORY_OPTIONS.map((option) => option.value)).toEqual([
      'BATCH',
      'CONFIGURATION',
      'CONNECTION',
      'OPERATION',
    ])
    expect(auditLogCategoryLabel('BATCH')).toBe('批量操作')
    expect(auditLogCategoryLabel('CONFIGURATION')).toBe('配置变更')
    expect(auditLogCategoryLabel('CONNECTION')).toBe('连接管理')
    expect(auditLogCategoryLabel('OPERATION')).toBe('一般操作')
    expect(classifyAuditLogLocal('PLATFORM_CONNECTION_BATCH_SYNC_SETTINGS', 'CONNECTION')).toBe(
      'BATCH',
    )
    expect(classifyAuditLogLocal('PLATFORM_SYNC_SETTINGS_UPDATED', 'PLATFORM_CONNECTION')).toBe(
      'CONNECTION',
    )
    expect(classifyAuditLogLocal('EXCHANGE_RATE_UPDATED', 'ExchangeRate')).toBe('CONFIGURATION')
    expect(classifyAuditLogLocal('CLAIM_EXPIRED', 'CLAIM_ORDER')).toBe('OPERATION')
    expect(new Set(MOCK_AUDIT_LOGS.map((row) => row.category))).toEqual(
      new Set(['BATCH', 'CONFIGURATION', 'CONNECTION', 'OPERATION']),
    )
    expect(MOCK_EXCHANGE_RATE_LOGS.every((row) => row.category === 'CONFIGURATION')).toBe(true)
    const created = upsertExchangeRateLocal(
      MOCK_EXCHANGE_RATES,
      { fromCurrency: 'USD', toCurrency: 'JPY', rate: 154.32 },
      { nextId: 5, nextLogId: 205, nowIso: '2026-12-17T00:00:00Z' },
    )
    expect(created.value?.outcome.log.category).toBe('CONFIGURATION')
  })
})
