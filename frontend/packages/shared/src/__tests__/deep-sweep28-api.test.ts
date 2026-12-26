import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import {
  clearAuthToken,
  configureAuthEnd,
  createApiClient,
  getAuthToken,
  setAuthToken,
} from '../index'

/**
 * 深挖二十八轮·api-client 横切：无超时挂死（在途合并表永不清）、
 * 令牌键三端共用同源串端、成功信封 data 缺失回 undefined 远处崩。
 */

beforeEach(() => {
  const store = new Map<string, string>()
  vi.stubGlobal('sessionStorage', {
    getItem: (k: string) => store.get(k) ?? null,
    setItem: (k: string, v: string) => void store.set(k, String(v)),
    removeItem: (k: string) => void store.delete(k),
    clear: () => store.clear(),
    key: () => null,
    length: 0,
  })
})

afterEach(() => {
  clearAuthToken()
  vi.unstubAllGlobals()
})

describe('深挖二十八轮：api 超时与令牌分端', () => {
  it('请求超时落 NETWORK_ERROR 明示结果未知，在途合并表不残留', async () => {
    const fetchFn = vi.fn(
      (_input: string, init?: RequestInit) =>
        new Promise<Response>((_resolve, reject) => {
          init?.signal?.addEventListener('abort', () =>
            reject(new DOMException('aborted', 'AbortError')),
          )
        }),
    )
    const client = createApiClient({ fetchFn, requestTimeoutMs: 20 } as never)
    await expect(client.post('/api/omp/customers', { name: 'x' })).rejects.toMatchObject({
      code: 'NETWORK_ERROR',
    })
    // 同请求再发不合并到死 promise：第二次同样超时而非永久挂起
    await expect(client.post('/api/omp/customers', { name: 'x' })).rejects.toMatchObject({
      code: 'NETWORK_ERROR',
    })
    expect(fetchFn).toHaveBeenCalledTimes(2)
  })

  it('令牌按端分键：OMS 登录不覆盖 OMP 令牌，OMP 端读回自己的', () => {
    configureAuthEnd('omp')
    setAuthToken({ token: 'tok-omp', expiresAt: null, account: 'admin', end: 'omp' })
    configureAuthEnd('oms')
    setAuthToken({ token: 'tok-oms', expiresAt: null, account: 'devcust', end: 'oms' })
    expect(getAuthToken()?.token).toBe('tok-oms')
    configureAuthEnd('omp')
    // 切回 OMP 端（同源同标签页）：内存须按端重读，不呈 OMS 令牌
    expect(getAuthToken()?.token).toBe('tok-omp')
    clearAuthToken()
    configureAuthEnd('oms')
    expect(getAuthToken()?.token).toBe('tok-oms')
  })

  it('成功信封缺 data 字段按不可解析响应抛错，不回 undefined', async () => {
    const fetchFn = vi.fn(
      async () =>
        new Response(JSON.stringify({ code: '0', message: 'ok' }), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        }),
    )
    const client = createApiClient({ fetchFn })
    await expect(client.get('/api/omp/customers')).rejects.toMatchObject({
      code: expect.stringContaining('HTTP_'),
    })
  })
})
