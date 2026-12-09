import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import WarningRulesView from '../views/WarningRulesView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * OMP 预警设置页 · real 模式（契约 OMP v1.0.16）：
 * 列表由服务端供数；新建/编辑在客户端边界断言请求体口径（SYSTEM_NOTICE
 * 不下发 remindTarget、编辑留空省略该键 = 不改）；测试推送失败结果原文
 * 呈现（success=false 业务结果不吞）；400 校验原文以 [code] 透传弹窗。
 * 以契约形状 stub fetch 在客户端边界断言；真后端联合实跑见本包交付单抽验。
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

interface RuleSeed {
  id: number
  name: string
  remindType: string
  remindTargetPresent: boolean
  remindTargetMasked: string | null
  remindTargetLength: number | null
  conditions: { code: string; thresholdHours: number | null }[]
  enabled: boolean
  lastPushAt: string | null
  createdAt: string
  updatedAt: string
}

const BASE_RULES: RuleSeed[] = [
  {
    id: 1,
    name: '服务端系统提示规则',
    remindType: 'SYSTEM_NOTICE',
    remindTargetPresent: false,
    remindTargetMasked: null,
    remindTargetLength: null,
    conditions: [{ code: 'INBOUND_DISCREPANCY', thresholdHours: null }],
    enabled: true,
    lastPushAt: null,
    createdAt: '2026-12-01T00:00:00Z',
    updatedAt: '2026-12-01T00:00:00Z',
  },
  {
    id: 2,
    name: '服务端群推送规则',
    remindType: 'WECOM_WEBHOOK',
    remindTargetPresent: true,
    remindTargetMasked: '********',
    remindTargetLength: 66,
    conditions: [{ code: 'DROPSHIP_PICKING_TIMEOUT', thresholdHours: 4 }],
    enabled: true,
    lastPushAt: '2026-12-08T02:30:00Z',
    createdAt: '2026-12-01T00:00:00Z',
    updatedAt: '2026-12-08T02:30:00Z',
  },
]

interface RecordedCall {
  url: string
  method: string
  body: Record<string, unknown> | null
}

function stubFetch() {
  const store = new Map(BASE_RULES.map((r) => [r.id, structuredClone(r)]))
  const calls: RecordedCall[] = []
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
    const raw = String(input)
    const url = new URL(raw)
    const method = init?.method ?? 'GET'
    const body = init?.body ? (JSON.parse(String(init.body)) as Record<string, unknown>) : null
    calls.push({ url: raw, method, body })
    if (url.pathname === '/api/omp/warning-rules' && method === 'GET') {
      return jsonResponse(ok([...store.values()].sort((a, b) => a.id - b.id)))
    }
    if (url.pathname === '/api/omp/warning-rules' && method === 'POST') {
      if (body?.name === '触发校验失败') {
        return jsonResponse(
          { code: 'VALIDATION_FAILED', message: '推送条件不能为空', data: null },
          400,
        )
      }
      const created: RuleSeed = {
        id: 9,
        name: String(body?.name ?? ''),
        remindType: String(body?.remindType ?? 'SYSTEM_NOTICE'),
        remindTargetPresent: typeof body?.remindTarget === 'string' && body.remindTarget !== '',
        remindTargetMasked:
          typeof body?.remindTarget === 'string' && body.remindTarget !== '' ? '********' : null,
        remindTargetLength:
          typeof body?.remindTarget === 'string' ? body.remindTarget.length : null,
        conditions: (body?.conditions as RuleSeed['conditions']) ?? [],
        enabled: true,
        lastPushAt: null,
        createdAt: '2026-12-08T00:00:00Z',
        updatedAt: '2026-12-08T00:00:00Z',
      }
      store.set(created.id, created)
      return jsonResponse(ok(created))
    }
    const testMatch = url.pathname.match(/^\/api\/omp\/warning-rules\/(\d+)\/test-push$/)
    if (testMatch) {
      const rule = store.get(Number(testMatch[1]))
      if (rule?.remindType === 'WECOM_WEBHOOK') {
        return jsonResponse(
          ok({
            remindType: 'WECOM_WEBHOOK',
            success: false,
            errcode: 93000,
            message: 'errcode 93000: invalid webhook key',
            warningMessageId: null,
          }),
        )
      }
      return jsonResponse(
        ok({
          remindType: 'SYSTEM_NOTICE',
          success: true,
          errcode: null,
          message: '测试消息已入预警队列',
          warningMessageId: 777,
        }),
      )
    }
    const enabledMatch = url.pathname.match(/^\/api\/omp\/warning-rules\/(\d+)\/enabled$/)
    if (enabledMatch) {
      const rule = store.get(Number(enabledMatch[1]))
      if (rule && typeof body?.enabled === 'boolean') rule.enabled = body.enabled
      return jsonResponse(ok(rule))
    }
    const putMatch = url.pathname.match(/^\/api\/omp\/warning-rules\/(\d+)$/)
    if (putMatch && method === 'PUT') {
      const rule = store.get(Number(putMatch[1]))
      if (rule && body) {
        rule.name = String(body.name ?? rule.name)
        rule.remindType = String(body.remindType ?? rule.remindType)
        rule.conditions = (body.conditions as RuleSeed['conditions']) ?? rule.conditions
      }
      return jsonResponse(ok(rule))
    }
    throw new Error(`未预期的请求: ${method} ${raw}`)
  })
  vi.stubGlobal('fetch', fetchMock)
  return calls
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

describe('OMP 预警设置页 · real 模式', () => {
  it('挂载拉规则列表：掩码回显、明文不出现', async () => {
    stubFetch()
    const wrapper = await mountPage(WarningRulesView)
    await settle()
    expect(wrapper.text()).toContain('服务端系统提示规则')
    expect(wrapper.text()).toContain('服务端群推送规则')
    expect(wrapper.text()).toContain('********（长度 66）')
    expect(document.body.textContent).not.toContain('key=')
  })

  it('测试推送：失败结果原文呈现（errcode 不吞）、成功带入队消息号', async () => {
    stubFetch()
    await mountPage(WarningRulesView)
    await settle()
    byTestId('omp-warning-rules-row-test-2').click()
    await settle()
    const failed = byTestId('omp-warning-rules-test-result')
    expect(failed.textContent).toContain('errcode 93000: invalid webhook key')
    expect(failed.textContent).toContain('errcode=93000')
    byTestId('omp-warning-rules-row-test-1').click()
    await settle()
    const passed = byTestId('omp-warning-rules-test-result')
    expect(passed.textContent).toContain('测试消息已入预警队列')
    expect(passed.textContent).toContain('消息 #777')
  })

  it('新建系统提示规则：请求体不带 remindTarget、条件形状对齐契约', async () => {
    const calls = stubFetch()
    const wrapper = await mountPage(WarningRulesView)
    await settle()
    byTestId('omp-warning-rules-create').click()
    await settle()
    await setInputValue('omp-warning-rules-name-input', 'real新建规则')
    byTestId('omp-warning-rules-cond-INBOUND_DAMAGE').click()
    await settle()
    byTestId('omp-warning-rules-dialog-confirm').click()
    await settle()
    const post = calls.find((c) => c.method === 'POST' && c.url.endsWith('/warning-rules'))
    expect(post?.body).toMatchObject({ name: 'real新建规则', remindType: 'SYSTEM_NOTICE' })
    expect(Object.prototype.hasOwnProperty.call(post?.body ?? {}, 'remindTarget')).toBe(false)
    expect(post?.body?.conditions).toEqual([{ code: 'INBOUND_DAMAGE', thresholdHours: null }])
    expect(wrapper.text()).toContain('real新建规则')
  })

  it('新建 400：弹窗错误区 [VALIDATION_FAILED] 原文、弹窗不关', async () => {
    stubFetch()
    await mountPage(WarningRulesView)
    await settle()
    byTestId('omp-warning-rules-create').click()
    await settle()
    await setInputValue('omp-warning-rules-name-input', '触发校验失败')
    byTestId('omp-warning-rules-cond-INBOUND_DAMAGE').click()
    await settle()
    byTestId('omp-warning-rules-dialog-confirm').click()
    await settle()
    expect(byTestId('omp-warning-rules-dialog-error').textContent).toContain(
      '[VALIDATION_FAILED] 推送条件不能为空',
    )
    expect(byTestId('omp-warning-rules-dialog')).toBeTruthy()
  })

  it('编辑留空 = 不改：PUT 请求体省略 remindTarget 键', async () => {
    const calls = stubFetch()
    await mountPage(WarningRulesView)
    await settle()
    byTestId('omp-warning-rules-row-edit-2').click()
    await settle()
    expect(byTestId('omp-warning-rules-target-state').textContent).toContain(
      '留空 = 不修改现有地址',
    )
    await setInputValue('omp-warning-rules-name-input', '服务端群推送规则·改')
    byTestId('omp-warning-rules-dialog-confirm').click()
    await settle()
    const put = calls.find((c) => c.method === 'PUT')
    expect(put?.url).toContain('/warning-rules/2')
    expect(Object.prototype.hasOwnProperty.call(put?.body ?? {}, 'remindTarget')).toBe(false)
    expect(put?.body?.name).toBe('服务端群推送规则·改')
  })

  it('启停：POST /enabled 带 {enabled:false} 且列表联动', async () => {
    const calls = stubFetch()
    await mountPage(WarningRulesView)
    await settle()
    byTestId('omp-warning-rules-row-enabled-1').click()
    await settle()
    const call = calls.find((c) => c.url.includes('/enabled'))
    expect(call?.method).toBe('POST')
    expect(call?.body).toEqual({ enabled: false })
    expect(byTestId('omp-warning-rules-row-enabled-1').classList.contains('is-checked')).toBe(false)
  })
})
