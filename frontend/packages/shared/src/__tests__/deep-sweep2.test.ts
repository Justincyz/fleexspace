import { describe, expect, it, vi } from 'vitest'
import { ApiError, createApiClient, pageErrorText, type FetchFn } from '../index'

/**
 * 深挖二轮·前端（2026-12-19）：逐视图核表单校验/重复提交/错误呈现/空态/权限门。
 * 实锤两处系统性缺口在此钉住修复口径：
 * ① 错误呈现：101 处手写 `[code] message` 不区分 403；pageErrorText 收口须
 *    同时保留错误码原文与无权限明示，迁移后断言面不丢码。
 * ② 重复提交：84 视图多数提交按钮无在途禁用，real 模式双击即双发变更请求；
 *    api 客户端对在途的相同变更请求（method+url+body+身份头）合并为一次，
 *    落定后同请求可再发、不同 body 不合并、GET 不合并。
 */

function okResponse(data: unknown): Response {
  return new Response(JSON.stringify({ code: '0', message: 'ok', data }), {
    status: 200,
    headers: { 'Content-Type': 'application/json' },
  })
}

describe('深挖二轮：pageErrorText 保留错误码', () => {
  it('403 明示无权限且保留 [FORBIDDEN] 码与原文', () => {
    const text = pageErrorText(new ApiError('FORBIDDEN', '缺少权限节点 OMP-15', 403))
    expect(text).toContain('无权限')
    expect(text).toContain('[FORBIDDEN] 缺少权限节点 OMP-15')
  })
  it('非 403 保留 [code] 前缀与原文，不加无权限', () => {
    const text = pageErrorText(new ApiError('VALIDATION', '件数必须为正', 400))
    expect(text).toBe('[VALIDATION] 件数必须为正')
  })
  it('已带码前缀不重复加码；无码错误原文直出', () => {
    expect(pageErrorText(new ApiError('VALIDATION', '[VALIDATION] 件数必须为正', 400))).toBe(
      '[VALIDATION] 件数必须为正',
    )
    expect(pageErrorText(new Error('boom'))).toBe('boom')
  })
})

describe('深挖二轮：变更请求在途去重防重复提交', () => {
  it('相同 POST 并发只发一次，两调用同结果；落定后可再发', async () => {
    let release: (() => void) | null = null
    const fetchFn = vi.fn<FetchFn>(
      () =>
        new Promise<Response>((resolve) => {
          release = () => resolve(okResponse({ id: 1 }))
        }),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '7', fetchFn })
    const first = client.post('/api/oms/inbound-orders', { trackingNo: 'T1' })
    const second = client.post('/api/oms/inbound-orders', { trackingNo: 'T1' })
    expect(fetchFn).toHaveBeenCalledTimes(1)
    release!()
    await expect(first).resolves.toEqual({ id: 1 })
    await expect(second).resolves.toEqual({ id: 1 })
    const third = client.post('/api/oms/inbound-orders', { trackingNo: 'T1' })
    expect(fetchFn).toHaveBeenCalledTimes(2)
    release!()
    await expect(third).resolves.toEqual({ id: 1 })
  })

  it('不同 body 不合并；GET 不合并', async () => {
    let releaseAll: Array<() => void> = []
    const fetchFn = vi.fn<FetchFn>(
      () =>
        new Promise<Response>((resolve) => {
          releaseAll.push(() => resolve(okResponse({ ok: true })))
        }),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '7', fetchFn })
    const pending = [
      client.post('/api/oms/inbound-orders', { trackingNo: 'A' }),
      client.post('/api/oms/inbound-orders', { trackingNo: 'B' }),
      client.get('/api/oms/inbound-orders'),
      client.get('/api/oms/inbound-orders'),
    ]
    expect(fetchFn).toHaveBeenCalledTimes(4)
    releaseAll.forEach((release) => release())
    releaseAll = []
    await Promise.all(pending)
  })

  it('失败同样合并且落定后清在途（重试可再发）', async () => {
    const fetchFn = vi.fn<FetchFn>(async () =>
      new Response(JSON.stringify({ code: 'VALIDATION', message: '件数必须为正', data: null }), {
        status: 400,
        headers: { 'Content-Type': 'application/json' },
      }),
    )
    const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '7', fetchFn })
    const results = await Promise.allSettled([
      client.post('/api/oms/outbound-orders/9/submit', {}),
      client.post('/api/oms/outbound-orders/9/submit', {}),
    ])
    expect(fetchFn).toHaveBeenCalledTimes(1)
    expect(results.every((r) => r.status === 'rejected')).toBe(true)
    await expect(client.post('/api/oms/outbound-orders/9/submit', {})).rejects.toMatchObject({
      code: 'VALIDATION',
    })
    expect(fetchFn).toHaveBeenCalledTimes(2)
  })
})
