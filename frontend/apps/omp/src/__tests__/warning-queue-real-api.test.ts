import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import WarningQueueView from '../views/WarningQueueView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * OMP 预警消息队列页 · real 模式（契约 OMP v1.0.16）：
 * 挂载拉目录（规则/仓库/客户/员工）+ 默认 status=PENDING 列表；筛选参数
 * 按契约拼装；标记已处理 POST 后重拉列表、处理痕由服务端回显；详情走
 * GET /{id}；推送失败原文呈现。以契约形状 stub fetch 在客户端边界断言；
 * 真后端联合实跑见本包交付单抽验。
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

async function clickTab(label: string) {
  const tab = [...document.body.querySelectorAll<HTMLElement>('.el-tabs__item')].find(
    (el) => el.textContent?.trim() === label,
  )
  if (!tab) throw new Error(`未找到页签：${label}`)
  tab.click()
  await settle()
}

interface MessageSeed {
  id: number
  ruleId: number
  warningType: string
  docNo: string
  docType: string
  warehouseId: number | null
  customerId: number | null
  summary: string
  warnedAt: string
  status: string
  handlerId: number | null
  handlerName: string | null
  handledAt: string | null
  waveAt: string | null
  pickedAt: string | null
  outboundAt: string | null
  onlineAt: string | null
  deliveredAt: string | null
  receivedAt: string | null
  countedAt: string | null
  pushStatus: string
  pushError: string | null
  pushedAt: string | null
}

function messageSeed(partial: Partial<MessageSeed> & Pick<MessageSeed, 'id'>): MessageSeed {
  return {
    ruleId: 2,
    warningType: 'DROPSHIP_PICKING_TIMEOUT',
    docNo: 'OUT-X',
    docType: 'OUTBOUND_ORDER',
    warehouseId: 21,
    customerId: 11,
    summary: '摘要',
    warnedAt: '2026-12-08T03:05:00Z',
    status: 'PENDING',
    handlerId: null,
    handlerName: null,
    handledAt: null,
    waveAt: null,
    pickedAt: null,
    outboundAt: null,
    onlineAt: null,
    deliveredAt: null,
    receivedAt: null,
    countedAt: null,
    pushStatus: 'SENT',
    pushError: null,
    pushedAt: '2026-12-08T03:05:06Z',
    ...partial,
  }
}

const BASE_MESSAGES: MessageSeed[] = [
  messageSeed({ id: 101, docNo: 'OUT20261208001', waveAt: '2026-12-07T22:40:00Z' }),
  // 波次单消息（契约 v1.0.17）：customerId 为空属正常口径、仓库落点仍绑定
  messageSeed({
    id: 107,
    docNo: 'WAV20261208009',
    warningType: 'WAVE_PICKING_TIMEOUT',
    docType: 'WAVE_ORDER',
    customerId: null,
    waveAt: '2026-12-08T01:10:00Z',
    pushStatus: 'NOT_REQUIRED',
    pushedAt: null,
    warnedAt: '2026-12-08T03:20:00Z',
  }),
  messageSeed({
    id: 103,
    docNo: 'OUT20261207019',
    warningType: 'ORDER_EXCEPTION_DROPSHIP',
    customerId: 12,
    status: 'HANDLED',
    handlerId: 31,
    handlerName: '平台管理员',
    handledAt: '2026-12-07T16:02:00Z',
    pushStatus: 'FAILED',
    pushError: 'errcode=93000 errmsg=invalid webhook key',
    pushedAt: null,
    warnedAt: '2026-12-07T15:44:00Z',
  }),
]

interface RecordedCall {
  url: string
  method: string
  body: Record<string, unknown> | null
}

function stubFetch() {
  const store = new Map(BASE_MESSAGES.map((m) => [m.id, structuredClone(m)]))
  const calls: RecordedCall[] = []
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
    const raw = String(input)
    const url = new URL(raw)
    const method = init?.method ?? 'GET'
    const body = init?.body ? (JSON.parse(String(init.body)) as Record<string, unknown>) : null
    calls.push({ url: raw, method, body })
    if (url.pathname === '/api/omp/warning-rules') {
      return jsonResponse(
        ok([
          { id: 1, name: '系统提示规则' },
          { id: 2, name: '群推送规则' },
        ]),
      )
    }
    if (url.pathname === '/api/omp/warehouses') {
      return jsonResponse(
        ok([
          { id: 21, code: 'MUSEZIYING', name: '自营仓' },
          { id: 22, code: 'MUSEEU01', name: '欧洲仓' },
        ]),
      )
    }
    if (url.pathname === '/api/omp/customers') {
      return jsonResponse(
        ok([
          { id: 11, code: '5PAE001', name: '客户一' },
          { id: 12, code: '5PAE002', name: '客户二' },
        ]),
      )
    }
    if (url.pathname === '/api/omp/employees') {
      return jsonResponse(
        ok({ items: [{ id: 31, name: '平台管理员' }], total: 1, page: 0, size: 200 }),
      )
    }
    if (url.pathname === '/api/omp/warning-messages' && method === 'GET') {
      const status = url.searchParams.get('status')
      const docNo = url.searchParams.get('docNo')
      const matched = [...store.values()]
        .filter((m) => !status || m.status === status)
        .filter((m) => !docNo || m.docNo === docNo)
        .sort((a, b) => b.warnedAt.localeCompare(a.warnedAt) || b.id - a.id)
      return jsonResponse(ok(matched))
    }
    const handleMatch = url.pathname.match(
      /^\/api\/omp\/warning-messages\/(\d+)\/(handle|unhandle)$/,
    )
    if (handleMatch) {
      const record = store.get(Number(handleMatch[1]))
      if (record) {
        if (handleMatch[2] === 'handle' && record.status !== 'HANDLED') {
          record.status = 'HANDLED'
          record.handlerId = 31
          record.handlerName = '平台管理员'
          record.handledAt = '2026-12-08T12:00:00Z'
        }
        if (handleMatch[2] === 'unhandle') {
          record.status = 'PENDING'
          record.handlerId = null
          record.handlerName = null
          record.handledAt = null
        }
      }
      return jsonResponse(ok(record))
    }
    const detailMatch = url.pathname.match(/^\/api\/omp\/warning-messages\/(\d+)$/)
    if (detailMatch && method === 'GET') {
      return jsonResponse(ok(store.get(Number(detailMatch[1]))))
    }
    throw new Error(`未预期的请求: ${method} ${raw}`)
  })
  vi.stubGlobal('fetch', fetchMock)
  return calls
}

function listCalls(calls: RecordedCall[]): RecordedCall[] {
  return calls.filter(
    (c) => c.method === 'GET' && new URL(c.url).pathname === '/api/omp/warning-messages',
  )
}

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1', context: {} })
  seedSession({
    profile: {
      account: 'omp-admin',
      displayName: '运营管理员',
      email: '',
      phone: '',
      roleName: '管理员',
      accountType: 'employee',
    },
    warehouses: [{ code: 'MUSEZIYING', name: '自营仓', timeZone: 'UTC', currency: 'USD' }],
  })
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMP 预警消息队列页 · real 模式', () => {
  it('挂载：目录先行、默认 status=PENDING 拉列表，目录回填编号/规则名', async () => {
    const calls = stubFetch()
    const wrapper = await mountPage(WarningQueueView)
    await settle()
    const first = listCalls(calls)[0]
    expect(first?.url).toContain('status=PENDING')
    expect(wrapper.text()).toContain('OUT20261208001')
    expect(wrapper.text()).toContain('MUSEZIYING')
    expect(wrapper.text()).toContain('5PAE001')
    expect(wrapper.text()).toContain('群推送规则')
    expect(wrapper.text()).not.toContain('OUT20261207019')
    // 波次单消息：WAV 单号呈现、客户列占位「波次跨客户」（非缺失态）
    expect(wrapper.text()).toContain('WAV20261208009')
    expect(wrapper.text()).toContain('波次单')
    expect(wrapper.text()).toContain('波次跨客户')
    // 目录端点各拉一次
    expect(calls.some((c) => c.url.includes('/api/omp/employees'))).toBe(true)
    expect(calls.some((c) => c.url.includes('/api/omp/warning-rules'))).toBe(true)
  })

  it('页签与单据号筛选：参数按契约拼装（status 省略 = 全部）', async () => {
    const calls = stubFetch()
    const wrapper = await mountPage(WarningQueueView)
    await settle()
    await clickTab('全部')
    const allCall = listCalls(calls).at(-1)
    expect(allCall?.url).not.toContain('status=')
    expect(wrapper.text()).toContain('OUT20261207019')
    await setInputValue('omp-warning-queue-docno-input', 'OUT20261207019')
    byTestId('omp-warning-queue-query').click()
    await settle()
    const filtered = listCalls(calls).at(-1)
    expect(filtered?.url).toContain('docNo=OUT20261207019')
    expect(wrapper.text()).not.toContain('OUT20261208001')
  })

  it('标记已处理：POST /handle 后重拉、行移出待处理；详情失败原文呈现', async () => {
    const calls = stubFetch()
    const wrapper = await mountPage(WarningQueueView)
    await settle()
    byTestId('omp-warning-queue-row-handle-101').click()
    await settle()
    const handleCall = calls.find((c) => c.url.includes('/warning-messages/101/handle'))
    expect(handleCall?.method).toBe('POST')
    expect(wrapper.text()).not.toContain('OUT20261208001')

    await clickTab('已处理')
    expect(wrapper.text()).toContain('OUT20261208001')
    expect(wrapper.text()).toContain('平台管理员')
    byTestId('omp-warning-queue-row-detail-103').click()
    await settle()
    const detail = byTestId('omp-warning-queue-detail')
    expect(detail.textContent).toContain('errcode=93000 errmsg=invalid webhook key')
    expect(calls.some((c) => c.method === 'GET' && c.url.includes('/warning-messages/103'))).toBe(
      true,
    )
  })
})
