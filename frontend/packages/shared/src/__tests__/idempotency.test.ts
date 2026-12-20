import { describe, expect, it, vi } from 'vitest'
import {
  createApiClient,
  createIdempotencyKey,
  createSubmitIntent,
  getOmsInboundOrderStatus,
  listOmsRecharges,
  submitOmsRecharge,
  type FetchFn,
} from '../index'

/**
 * 幂等键前端接（backend §122，契约 OMS v1.0.36）：入库状态面新增必填
 * account；充值提交生成 Idempotency-Key 并在重试/双击时复用、新充值
 * 重新生成；上传 FormData 在途去重（§92 登记销项）。
 */

function okResponse(data: unknown): Response {
  return new Response(JSON.stringify({ code: '0', message: 'ok', data }), {
    status: 200,
    headers: { 'Content-Type': 'application/json' },
  })
}

const RECHARGE_DTO = {
  id: 501,
  docNo: 'RC2612200001',
  customerId: 11,
  currency: 'USD',
  amount: 100.5,
  serialNo: 'BANK-1',
  voucherRef: null,
  status: 'PENDING',
  auditedBy: null,
  auditNote: null,
  createdAt: '2026-12-20T02:00:00Z',
}

describe('幂等键前端接：入库状态补 account', () => {
  it('状态回读带 account 查询参数（契约 v1.0.36 必填）', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => okResponse('SUBMITTED'))
    const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '7', fetchFn })
    const status = await getOmsInboundOrderStatus(client, 'devcust', 41)
    expect(status).toBe('SUBMITTED')
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/oms/inbound-orders/41/status?account=devcust',
    )
  })
})

describe('幂等键前端接：充值提交/列表端点', () => {
  it('提交带 Idempotency-Key 头与 customerId/account，DTO 映射金额规范化', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => okResponse(RECHARGE_DTO))
    const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '7', fetchFn })
    const record = await submitOmsRecharge(
      client,
      11,
      'devcust',
      { currency: 'USD', amount: '100.5000', serialNo: 'BANK-1', voucherRef: null },
      'key-abc-123',
    )
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/oms/billing/recharges?customerId=11&account=devcust',
    )
    const init = fetchFn.mock.calls[0]![1]!
    expect(init.method).toBe('POST')
    expect((init.headers as Record<string, string>)['Idempotency-Key']).toBe('key-abc-123')
    expect(JSON.parse(init.body as string)).toEqual({
      currency: 'USD',
      amount: 100.5,
      serialNo: 'BANK-1',
      voucherRef: null,
    })
    expect(record).toMatchObject({
      id: 501,
      docNo: 'RC2612200001',
      currency: 'USD',
      amount: '100.500000',
      serialNo: 'BANK-1',
      status: 'PENDING',
      createdAtIso: '2026-12-20T02:00:00Z',
    })
  })

  it('列表端点带 customerId，缺字段防御不臆造', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      okResponse([{ ...RECHARGE_DTO, serialNo: undefined, auditNote: undefined }]),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '7', fetchFn })
    const rows = await listOmsRecharges(client, 11)
    expect(fetchFn.mock.calls[0]![0]).toBe(
      'http://api.test/api/oms/billing/recharges?customerId=11',
    )
    expect(rows[0]).toMatchObject({ docNo: 'RC2612200001', serialNo: null, auditNote: null })
  })
})

describe('幂等键前端接：键生成与提交意图复用', () => {
  it('键唯一且不超过后端 128 上限', () => {
    const keys = new Set(Array.from({ length: 200 }, () => createIdempotencyKey()))
    expect(keys.size).toBe(200)
    for (const key of keys) expect(key.length).toBeLessThanOrEqual(128)
  })

  it('同载荷重试复用、改载荷换键、成功后同载荷新充值换键', () => {
    let seq = 0
    const intent = createSubmitIntent(() => `key-${++seq}`)
    const payload = { currency: 'USD', amount: '100.5000', serialNo: 'BANK-1' }
    expect(intent.keyFor(payload)).toBe('key-1')
    // 失败重试 / 双击：未 succeed 前同载荷复用同一键
    expect(intent.keyFor({ ...payload })).toBe('key-1')
    // 改了载荷即新意图：换键（避免同键异载荷 409）
    expect(intent.keyFor({ ...payload, amount: '200.0000' })).toBe('key-2')
    expect(intent.keyFor({ ...payload, amount: '200.0000' })).toBe('key-2')
    // 成功落单后清意图：同载荷再充是新一笔，必须换键
    intent.succeed()
    expect(intent.keyFor({ ...payload, amount: '200.0000' })).toBe('key-3')
  })
})

describe('幂等键前端接：上传 FormData 在途去重', () => {
  function uploadForm(name: string, content: string, note = 'n1'): FormData {
    const form = new FormData()
    form.append('file', new File([content], name, { type: 'application/pdf' }), name)
    form.append('note', note)
    return form
  }

  it('相同上传并发只发一次，两调用同结果；落定后可再传', async () => {
    let release: (() => void) | null = null
    const fetchFn = vi.fn<FetchFn>(
      () =>
        new Promise<Response>((resolve) => {
          release = () => resolve(okResponse({ id: 7 }))
        }),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '7', fetchFn })
    const first = client.upload('/api/omp/announcements/42/attachments', uploadForm('a.pdf', 'x'))
    const second = client.upload('/api/omp/announcements/42/attachments', uploadForm('a.pdf', 'x'))
    expect(fetchFn).toHaveBeenCalledTimes(1)
    release!()
    await expect(first).resolves.toEqual({ id: 7 })
    await expect(second).resolves.toEqual({ id: 7 })
    const third = client.upload('/api/omp/announcements/42/attachments', uploadForm('a.pdf', 'x'))
    expect(fetchFn).toHaveBeenCalledTimes(2)
    release!()
    await expect(third).resolves.toEqual({ id: 7 })
  })

  it('不同文件/不同字段不合并', async () => {
    const releases: Array<() => void> = []
    const fetchFn = vi.fn<FetchFn>(
      () =>
        new Promise<Response>((resolve) => {
          releases.push(() => resolve(okResponse({ ok: true })))
        }),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '7', fetchFn })
    const pending = [
      client.upload('/api/omp/announcements/42/attachments', uploadForm('a.pdf', 'x')),
      client.upload('/api/omp/announcements/42/attachments', uploadForm('b.pdf', 'x')),
      client.upload('/api/omp/announcements/42/attachments', uploadForm('a.pdf', 'xyz')),
      client.upload('/api/omp/announcements/42/attachments', uploadForm('a.pdf', 'x', 'n2')),
      client.upload('/api/omp/announcements/43/attachments', uploadForm('a.pdf', 'x')),
    ]
    expect(fetchFn).toHaveBeenCalledTimes(5)
    releases.forEach((release) => release())
    await Promise.all(pending)
  })
})
