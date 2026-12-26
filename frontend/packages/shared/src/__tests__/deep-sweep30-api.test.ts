import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { clearAuthToken, configureAuthEnd, createApiClient, setAuthToken } from '../index'

/**
 * 深挖三十轮切片①·api 横切：超时覆盖 body 读取（fetch 返回后
 * text/blob/json 挂死同截止）、在途合并键令牌指纹/会话代际
 * （同账号登出重登旧在途不被新会话合并）、XHR onerror/onabort
 * 变更类「结果未知」文案、上传合并 onProgress 双路监听。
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
  configureAuthEnd('omp')
})

afterEach(() => {
  clearAuthToken()
  vi.unstubAllGlobals()
})

function hangingBodyResponse(overrides: Partial<Response> = {}): Response {
  return {
    ok: true,
    status: 200,
    headers: new Headers(),
    text: () => new Promise<string>(() => {}),
    blob: () => new Promise<Blob>(() => {}),
    json: () => new Promise<unknown>(() => {}),
    ...overrides,
  } as unknown as Response
}

describe('深挖三十轮：api body 超时', () => {
  it('变更请求 fetch 已返回但 body text 挂死：同截止超时且明示结果未知', async () => {
    const fetchFn = vi.fn(async () => hangingBodyResponse())
    const client = createApiClient({ fetchFn, requestTimeoutMs: 20 })
    await expect(client.post('/api/omp/customers', { name: 'x' })).rejects.toMatchObject({
      code: 'NETWORK_ERROR',
      message: expect.stringContaining('结果未知'),
    })
    // 在途合并表不残留：同请求再发仍发出新 fetch
    await expect(client.post('/api/omp/customers', { name: 'x' })).rejects.toMatchObject({
      code: 'NETWORK_ERROR',
    })
    expect(fetchFn).toHaveBeenCalledTimes(2)
  })

  it('下载 blob 挂死同截止超时', async () => {
    const fetchFn = vi.fn(async () => hangingBodyResponse())
    const client = createApiClient({ fetchFn, requestTimeoutMs: 20 })
    await expect(client.download('/api/omp/attachments/1')).rejects.toMatchObject({
      code: 'NETWORK_ERROR',
      message: expect.stringContaining('超时'),
    })
  })

  it('下载错误信封 json 挂死同截止超时（不无限等错误体）', async () => {
    const fetchFn = vi.fn(async () => hangingBodyResponse({ ok: false, status: 500 }))
    const client = createApiClient({ fetchFn, requestTimeoutMs: 20 })
    await expect(client.download('/api/omp/attachments/1')).rejects.toMatchObject({
      code: 'NETWORK_ERROR',
    })
  })

  it('上传 fetch 路径 body text 挂死同截止超时且明示结果未知', async () => {
    const fetchFn = vi.fn(async () => hangingBodyResponse())
    const client = createApiClient({ fetchFn, uploadTimeoutMs: 20 })
    const form = new FormData()
    form.append('file', new Blob(['x']), 'a.pdf')
    await expect(client.upload('/api/omp/attachments', form)).rejects.toMatchObject({
      code: 'NETWORK_ERROR',
      message: expect.stringContaining('结果未知'),
    })
  })
})

describe('深挖三十轮：合并键会话代际', () => {
  it('同账号登出重登（同令牌值）旧在途不被新会话合并', async () => {
    setAuthToken({ token: 'tok-1', expiresAt: null, account: 'admin', end: 'omp' })
    let release: ((r: Response) => void) | null = null
    const fetchFn = vi.fn(
      () =>
        new Promise<Response>((resolve) => {
          release = resolve
        }),
    )
    const client = createApiClient({ fetchFn, requestTimeoutMs: 300 })
    const first = client.post('/api/omp/customers', { name: 'x' })
    // 登出后同账号同令牌值重登：会话代际已变
    clearAuthToken()
    setAuthToken({ token: 'tok-1', expiresAt: null, account: 'admin', end: 'omp' })
    const second = client.post('/api/omp/customers', { name: 'x' })
    expect(fetchFn).toHaveBeenCalledTimes(2)
    const ok = () =>
      new Response(JSON.stringify({ code: '0', message: 'ok', data: { id: 1 } }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      })
    release!(ok())
    await expect(second).resolves.toEqual({ id: 1 })
    // first 仍挂在自己的 fetch 上（release 已被第二次覆盖指向）——
    // 用超时收尾不适用；断言两路为不同 promise 即可，first 不 await。
    expect(first).not.toBe(second)
    await expect(first).rejects.toMatchObject({ code: 'NETWORK_ERROR' })
  })

  it('同会话同请求仍合并为一次发送（代际不误伤双击防护）', async () => {
    setAuthToken({ token: 'tok-1', expiresAt: null, account: 'admin', end: 'omp' })
    const fetchFn = vi.fn(
      async () =>
        new Response(JSON.stringify({ code: '0', message: 'ok', data: 1 }), { status: 200 }),
    )
    const client = createApiClient({ fetchFn })
    const [a, b] = await Promise.all([
      client.post('/api/omp/customers', { name: 'x' }),
      client.post('/api/omp/customers', { name: 'x' }),
    ])
    expect(a).toBe(1)
    expect(b).toBe(1)
    expect(fetchFn).toHaveBeenCalledTimes(1)
  })
})

describe('深挖三十轮：XHR 上传错误文案与合并进度', () => {
  class FakeXhr {
    static instances: FakeXhr[] = []
    upload: { onprogress: ((e: unknown) => void) | null } = { onprogress: null }
    onload: (() => void) | null = null
    onerror: (() => void) | null = null
    onabort: (() => void) | null = null
    ontimeout: (() => void) | null = null
    timeout = 0
    status = 200
    responseText = JSON.stringify({ code: '0', message: 'ok', data: { id: 9 } })
    open() {}
    setRequestHeader() {}
    send() {
      FakeXhr.instances.push(this)
    }
  }

  it('XHR onerror/onabort 变更类文案含「结果未知」', async () => {
    vi.stubGlobal('XMLHttpRequest', FakeXhr)
    const client = createApiClient({})
    const form1 = new FormData()
    form1.append('file', new Blob(['x']), 'a.pdf')
    const p1 = client.upload('/api/omp/attachments', form1)
    FakeXhr.instances[0]!.onerror?.()
    await expect(p1).rejects.toMatchObject({
      code: 'NETWORK_ERROR',
      message: expect.stringContaining('结果未知'),
    })
    const form2 = new FormData()
    form2.append('file', new Blob(['y']), 'b.pdf')
    const p2 = client.upload('/api/omp/attachments', form2)
    FakeXhr.instances[1]!.onabort?.()
    await expect(p2).rejects.toMatchObject({
      code: 'NETWORK_ERROR',
      message: expect.stringContaining('结果未知'),
    })
  })

  it('上传在途合并：后到调用的 onProgress 同样收到进度与完成', async () => {
    FakeXhr.instances = []
    vi.stubGlobal('XMLHttpRequest', FakeXhr)
    const client = createApiClient({})
    const progressA: number[] = []
    const progressB: number[] = []
    const makeForm = () => {
      const form = new FormData()
      form.append('file', new Blob(['hello']), 'a.pdf')
      return form
    }
    const pA = client.upload('/api/omp/attachments', makeForm(), {
      onProgress: (p) => progressA.push(p.percent),
    })
    const pB = client.upload('/api/omp/attachments', makeForm(), {
      onProgress: (p) => progressB.push(p.percent),
    })
    expect(FakeXhr.instances).toHaveLength(1)
    FakeXhr.instances[0]!.upload.onprogress?.({
      lengthComputable: true,
      loaded: 3,
      total: 5,
    })
    FakeXhr.instances[0]!.onload?.()
    await expect(pA).resolves.toEqual({ id: 9 })
    await expect(pB).resolves.toEqual({ id: 9 })
    expect(progressA).toContain(60)
    expect(progressB).toContain(60)
    expect(progressA[progressA.length - 1]).toBe(100)
    expect(progressB[progressB.length - 1]).toBe(100)
  })
})
