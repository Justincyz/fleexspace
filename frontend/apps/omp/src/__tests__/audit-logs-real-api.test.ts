import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import AuditLogsView from '../views/AuditLogsView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 账号簇接线包 · OMP 审计日志页 real 模式（契约 OMP v1.0.12 新增面
 * GET /api/omp/audit-logs；TC-WP01-015 / TC-WP09-008）：筛选参数形状、
 * 时间窗本地时刻 → ISO 转换、服务端分页 total 接入、后端 400 原文透出。
 * 审计查询面（backend §112，契约 OMP v1.0.45）另覆盖 category /
 * actorType / keyword 下发与分类呈现。以契约形状 stub fetch 在客户端
 * 边界断言；真后端联合实跑由 QA 下一轮做。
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

async function chooseSelectOption(testId: string, label: string) {
  const host = byTestId(testId)
  const input = host.querySelector('input') as HTMLElement | null
  ;(input ?? host).click()
  await settle()
  await new Promise((resolve) => setTimeout(resolve, 150))
  await settle()
  const controls = input?.getAttribute('aria-controls')
  const scope = controls ? (document.getElementById(controls) ?? document.body) : document.body
  const item = [...scope.querySelectorAll<HTMLElement>('.el-select-dropdown__item')].find(
    (el) => el.textContent?.trim() === label,
  )
  if (!item) throw new Error(`未找到下拉选项：${label}`)
  item.click()
  await settle()
}

const LOG_ROW = {
  id: 501,
  actorType: 'EMPLOYEE',
  actorAccount: 'omp-admin',
  category: 'OPERATION',
  action: 'EMPLOYEE_DATA_SCOPE_UPDATED',
  targetType: 'EMPLOYEE',
  targetId: '9',
  detail: '员工数据范围变更',
  createdAt: '2026-12-08T02:30:00Z',
}

function stubFetch(mode: 'ok' | 'bad-size' = 'ok') {
  const calls: string[] = []
  const fetchMock = vi.fn(async (input: string) => {
    const url = String(input)
    calls.push(url)
    if (url.includes('/api/omp/audit-logs')) {
      if (mode === 'bad-size') {
        return jsonResponse(
          { code: 'VALIDATION_FAILED', message: 'size 须在 1~200 之间', data: null },
          400,
        )
      }
      return jsonResponse(ok({ items: [LOG_ROW], total: 37, page: 0, size: 20 }))
    }
    throw new Error(`未预期的请求: ${url}`)
  })
  vi.stubGlobal('fetch', fetchMock)
  return calls
}

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
  seedSession({
    profile: {
      account: 'omp-admin',
      displayName: '运营管理员',
      email: '',
      phone: '',
      roleName: '管理员',
      accountType: 'employee',
    },
    warehouses: [
      { code: 'MUSEZIYING', name: '自营仓', timeZone: 'Asia/Shanghai', currency: 'CNY' },
    ],
  })
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMP 审计日志 real 模式', () => {
  it('进页拉取并呈现行与服务端 total，筛选参数按契约下发', async () => {
    const calls = stubFetch()
    const wrapper = await mountPage(AuditLogsView)
    await settle()
    expect(wrapper.text()).toContain('EMPLOYEE_DATA_SCOPE_UPDATED')
    expect(wrapper.text()).toContain('员工数据范围变更')
    expect(wrapper.text()).toContain('37')
    await setInputValue('omp-audit-logs-target-type-input', 'EMPLOYEE')
    await setInputValue('omp-audit-logs-actor-input', 'omp-admin')
    byTestId('omp-audit-logs-query').click()
    await settle()
    const last = calls[calls.length - 1] ?? ''
    expect(last).toContain('targetType=EMPLOYEE')
    expect(last).toContain('actorAccount=omp-admin')
    expect(last).toContain('page=0')
    expect(last).toContain('size=20')
  })

  it('分类/操作者类型/关键词按契约下发，分类列呈现中文标签', async () => {
    const calls = stubFetch()
    const wrapper = await mountPage(AuditLogsView)
    await settle()
    expect(wrapper.text()).toContain('一般操作')
    await chooseSelectOption('omp-audit-logs-category-select', '一般操作（OPERATION）')
    await chooseSelectOption('omp-audit-logs-actor-type-select', '员工（EMPLOYEE）')
    await setInputValue('omp-audit-logs-keyword-input', '员工数据')
    byTestId('omp-audit-logs-query').click()
    await settle()
    const last = calls[calls.length - 1] ?? ''
    expect(last).toContain('category=OPERATION')
    expect(last).toContain('actorType=EMPLOYEE')
    expect(last).toContain(`keyword=${encodeURIComponent('员工数据')}`)
  })

  it('后端 400（size 非法）原文落页内错误区，不静默钳制', async () => {
    stubFetch('bad-size')
    const wrapper = await mountPage(AuditLogsView)
    await settle()
    expect(wrapper.find('[data-testid="omp-audit-logs-error"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('VALIDATION_FAILED')
    expect(wrapper.text()).toContain('size 须在 1~200 之间')
  })
})
