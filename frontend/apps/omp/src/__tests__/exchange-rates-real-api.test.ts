import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import ExchangeRatesView from '../views/ExchangeRatesView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * OMP 汇率管理页 · real 模式（契约 OMP v1.0.20，后端 §62）：
 * 列表由服务端供数（keyword 参数逐字）；维护 POST 请求体逐字（币种代码
 * 经大写规范化后下发）；400 校验原文以 [code] 透传弹窗；删除走 DELETE
 * 路径并重拉列表；操作日志抽屉请求 operation-logs 参数逐字（targetType
 * 不下发、由后端固定）。以契约形状 stub fetch 在客户端边界断言；真后端
 * 联合实跑见本包交付单抽验。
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

async function settleLong() {
  await settle()
  await new Promise((resolve) => setTimeout(resolve, 350))
  await flushPromises()
}

function byTestId(id: string): HTMLElement {
  const el = document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
  if (!el) throw new Error(`未找到元素：${id}`)
  return el
}

async function setInputValue(testId: string, value: string) {
  const host = byTestId(testId)
  const input = (host.tagName === 'INPUT' ? host : host.querySelector('input')) as HTMLInputElement
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  await settle()
}

function bodyButton(text: string): HTMLButtonElement {
  const box = document.body.querySelector('.el-message-box')
  const scope = box ?? document.body
  const button = [...scope.querySelectorAll<HTMLButtonElement>('button')].find(
    (b) => b.textContent?.trim() === text,
  )
  if (!button) throw new Error(`未找到按钮：${text}`)
  return button
}

interface RateSeed {
  id: number
  fromCurrency: string
  toCurrency: string
  rate: number
  createdAt: string
  updatedAt: string
}

const BASE_RATES: RateSeed[] = [
  {
    id: 11,
    fromCurrency: 'USD',
    toCurrency: 'CNY',
    rate: 7.123456,
    createdAt: '2026-12-05T02:00:00Z',
    updatedAt: '2026-12-08T03:15:00Z',
  },
  {
    id: 12,
    fromCurrency: 'EUR',
    toCurrency: 'USD',
    rate: 1.08425,
    createdAt: '2026-12-05T02:05:00Z',
    updatedAt: '2026-12-05T02:05:00Z',
  },
]

const LOG_PAGE = {
  items: [
    {
      id: 301,
      actorType: 'EMPLOYEE',
      actorAccount: 'omp-operator',
      action: 'EXCHANGE_RATE_UPDATED',
      targetType: 'ExchangeRate',
      targetId: '11',
      detail: 'USD->CNY=7.123456',
      createdAt: '2026-12-08T03:15:00Z',
    },
  ],
  total: 1,
  page: 0,
  size: 20,
}

function stubFetch(handler?: (url: string, init?: RequestInit) => Response | null) {
  const fetchFn = vi.fn(async (input: string, init?: RequestInit) => {
    const url = String(input)
    const custom = handler?.(url, init)
    if (custom) return custom
    if (url.includes('/operation-logs')) return jsonResponse(ok(LOG_PAGE))
    if (url.startsWith('http://api.test/api/omp/exchange-rates')) {
      if (init?.method === 'POST') return jsonResponse(ok(BASE_RATES[0]))
      if (init?.method === 'DELETE') return jsonResponse(ok(null))
      return jsonResponse(ok(BASE_RATES))
    }
    return jsonResponse(ok(null), 404)
  })
  vi.stubGlobal('fetch', fetchFn)
  return fetchFn
}

function calls(fetchFn: ReturnType<typeof stubFetch>): [string, RequestInit | undefined][] {
  return fetchFn.mock.calls.map((c) => [String(c[0]), c[1]] as [string, RequestInit | undefined])
}

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1', context: {} })
  seedSession({
    profile: {
      account: 'museomp',
      displayName: '运营',
      email: '',
      phone: '',
      roleName: '运营管理员',
      accountType: 'employee',
    },
    warehouses: [{ code: 'DEVWH01', name: '开发仓', timeZone: 'Asia/Shanghai', currency: 'USD' }],
  })
})

afterEach(() => {
  vi.unstubAllGlobals()
  resetApiConfig()
  document.body.innerHTML = ''
})

describe('OMP 汇率管理页 · real 模式', () => {
  it('挂载列表由服务端供数：裸路径 GET（无 keyword）回两币对呈现', async () => {
    const fetchFn = stubFetch()
    const wrapper = await mountPage(ExchangeRatesView)
    await settle()
    expect(calls(fetchFn)[0]![0]).toBe('http://api.test/api/omp/exchange-rates')
    expect(wrapper.text()).toContain('USD → CNY')
    expect(wrapper.text()).toContain('EUR → USD')
    expect(wrapper.text()).toContain('7.123456')
  })

  it('搜索：keyword 参数逐字下发', async () => {
    const fetchFn = stubFetch()
    await mountPage(ExchangeRatesView)
    await settle()
    await setInputValue('omp-exchange-rates-keyword-input', 'eur')
    byTestId('omp-exchange-rates-query').click()
    await settle()
    const urls = calls(fetchFn).map((c) => c[0])
    expect(urls).toContain('http://api.test/api/omp/exchange-rates?keyword=eur')
  })

  it('维护保存：POST 请求体逐字（小写输入经大写规范化后下发）', async () => {
    const fetchFn = stubFetch()
    await mountPage(ExchangeRatesView)
    await settle()
    byTestId('omp-exchange-rates-create').click()
    await settle()
    await setInputValue('omp-exchange-rates-from-input', 'usd')
    await setInputValue('omp-exchange-rates-to-input', 'jpy')
    await setInputValue('omp-exchange-rates-rate-input', '154.32')
    byTestId('omp-exchange-rates-dialog-confirm').click()
    await settle()
    const post = calls(fetchFn).find((c) => c[1]?.method === 'POST')
    expect(post).toBeTruthy()
    expect(post![0]).toBe('http://api.test/api/omp/exchange-rates')
    expect(JSON.parse(post![1]?.body as string)).toEqual({
      fromCurrency: 'USD',
      toCurrency: 'JPY',
      rate: 154.32,
    })
  })

  it('保存 400：后端校验原文以 [code] 透传弹窗、弹窗不关', async () => {
    stubFetch((url, init) =>
      url.endsWith('/exchange-rates') && init?.method === 'POST'
        ? jsonResponse({ code: 'VALIDATION_FAILED', message: '汇率必须大于 0', data: null }, 400)
        : null,
    )
    await mountPage(ExchangeRatesView)
    await settle()
    byTestId('omp-exchange-rates-create').click()
    await settle()
    await setInputValue('omp-exchange-rates-from-input', 'USD')
    await setInputValue('omp-exchange-rates-to-input', 'CNY')
    await setInputValue('omp-exchange-rates-rate-input', '0')
    byTestId('omp-exchange-rates-dialog-confirm').click()
    await settle()
    expect(byTestId('omp-exchange-rates-dialog-error').textContent).toContain(
      '[VALIDATION_FAILED] 汇率必须大于 0',
    )
  })

  it('删除：确认后 DELETE 路径逐字且列表重拉', async () => {
    const fetchFn = stubFetch()
    await mountPage(ExchangeRatesView)
    await settle()
    byTestId('omp-exchange-rates-row-delete-11').click()
    await settle()
    bodyButton('OK').click()
    await settleLong()
    const del = calls(fetchFn).find((c) => c[1]?.method === 'DELETE')
    expect(del).toBeTruthy()
    expect(del![0]).toBe('http://api.test/api/omp/exchange-rates/11')
    const gets = calls(fetchFn).filter(
      (c) => c[0] === 'http://api.test/api/omp/exchange-rates' && c[1]?.method !== 'POST',
    )
    expect(gets.length).toBeGreaterThanOrEqual(2)
  })

  it('操作日志抽屉：operation-logs 请求参数逐字（page/size、无 targetType）、留痕呈现', async () => {
    const fetchFn = stubFetch()
    await mountPage(ExchangeRatesView)
    await settle()
    byTestId('omp-exchange-rates-logs-open').click()
    await settle()
    const logCall = calls(fetchFn).find((c) => c[0].includes('/operation-logs'))
    expect(logCall).toBeTruthy()
    expect(logCall![0]).toBe('http://api.test/api/omp/exchange-rates/operation-logs?page=0&size=20')
    expect(logCall![0]).not.toContain('targetType')
    const drawer = byTestId('omp-exchange-rates-logs-drawer')
    expect(drawer.textContent).toContain('USD->CNY=7.123456')
    expect(drawer.textContent).toContain('EXCHANGE_RATE_UPDATED')
  })

  it('列表加载失败：错误原文落页面错误区', async () => {
    stubFetch((url) =>
      url === 'http://api.test/api/omp/exchange-rates'
        ? jsonResponse({ code: 'INTERNAL', message: '服务暂不可用', data: null }, 500)
        : null,
    )
    await mountPage(ExchangeRatesView)
    await settle()
    expect(byTestId('omp-exchange-rates-error').textContent).toContain('[INTERNAL] 服务暂不可用')
  })
})
