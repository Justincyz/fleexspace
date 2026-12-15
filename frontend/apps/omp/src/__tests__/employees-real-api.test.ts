import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import EmployeesView from '../views/EmployeesView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * OMP 员工页 real 模式（契约 OMP v1.0.15 列表端点 + v1.0.12 详情面）：
 * 列表服务端分页 / keyword·status 筛选、行选中进详情、数据范围三维设置
 * （仅变更维下发、未改维 null 不改语义）、启停后列表联动重拉。
 * 账号簇包期的 ID 直查过渡面已退役（本文件断言其不存在）。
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

function maybeTestId(id: string): HTMLElement | null {
  return document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
}

async function setInputValue(testId: string, value: string) {
  const host = byTestId(testId)
  const input = (host.tagName === 'INPUT' ? host : host.querySelector('input')) as HTMLInputElement
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  await settle()
}

async function chooseSelectOption(testId: string, label: string) {
  byTestId(testId).click()
  await settle()
  const item = [...document.body.querySelectorAll<HTMLElement>('.el-select-dropdown__item')].find(
    (el) => el.textContent?.trim() === label,
  )
  if (!item) throw new Error(`未找到下拉选项：${label}`)
  item.click()
  await settle()
}

interface EmployeeSeed {
  id: number
  account: string
  name: string
  status: string
  roleId: number | null
  wmsVisibleWarehouseIds: number[]
  ompVisibleWarehouseIds: number[]
  visibleCustomerIds: number[]
  superiorEmployeeId: number | null
  superiorAccount: string | null
  superiorName: string | null
  boundCustomerCount: number
  directSubordinateCount: number
  fallbackAdministrator: boolean
}

function seedDefaults(partial: Partial<EmployeeSeed>): EmployeeSeed {
  return {
    id: 0,
    account: '',
    name: '',
    status: 'ENABLED',
    roleId: null,
    wmsVisibleWarehouseIds: [],
    ompVisibleWarehouseIds: [],
    visibleCustomerIds: [],
    superiorEmployeeId: null,
    superiorAccount: null,
    superiorName: null,
    boundCustomerCount: 0,
    directSubordinateCount: 0,
    fallbackAdministrator: false,
    ...partial,
  }
}

const BASE_EMPLOYEES: EmployeeSeed[] = [
  seedDefaults({
    id: 9,
    account: 'staff01',
    name: '员工一',
    status: 'ENABLED',
    roleId: 3,
    wmsVisibleWarehouseIds: [21],
    ompVisibleWarehouseIds: [21, 22],
    visibleCustomerIds: [11],
  }),
  seedDefaults({
    id: 10,
    account: 'staff02',
    name: '员工二',
    status: 'DISABLED',
    roleId: null,
    wmsVisibleWarehouseIds: [],
    ompVisibleWarehouseIds: [],
    visibleCustomerIds: [],
  }),
  seedDefaults({
    id: 12,
    account: 'ops01',
    name: '运营一',
    status: 'ENABLED',
    roleId: 4,
    wmsVisibleWarehouseIds: [22],
    ompVisibleWarehouseIds: [],
    visibleCustomerIds: [],
  }),
]

interface RecordedCall {
  url: string
  method: string
  body: Record<string, unknown> | null
}

/** 契约形状 stub：列表端点在 stub 内按服务端同语义（筛选 + 分页）供数 */
function stubFetch(seeds: EmployeeSeed[] = BASE_EMPLOYEES) {
  const store = new Map(seeds.map((e) => [e.id, { ...e }]))
  const calls: RecordedCall[] = []
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
    const raw = String(input)
    const url = new URL(raw)
    const method = init?.method ?? 'GET'
    const body = init?.body ? (JSON.parse(String(init.body)) as Record<string, unknown>) : null
    calls.push({ url: raw, method, body })
    if (url.pathname === '/api/omp/warehouses') {
      return jsonResponse(
        ok([
          { id: 21, code: 'MUSEZIYING', name: '自营仓' },
          { id: 22, code: 'MUSEEU01', name: '欧洲仓' },
        ]),
      )
    }
    if (url.pathname === '/api/omp/customers') {
      return jsonResponse(ok([{ id: 11, code: '5PAE001', name: '客户一' }]))
    }
    if (url.pathname === '/api/omp/employees' && method === 'GET') {
      const keyword = url.searchParams.get('keyword')?.toLowerCase()
      const status = url.searchParams.get('status')
      const page = Number(url.searchParams.get('page') ?? 0)
      const size = Number(url.searchParams.get('size') ?? 20)
      const matched = [...store.values()]
        .filter(
          (e) =>
            !keyword ||
            e.account.toLowerCase().includes(keyword) ||
            e.name.toLowerCase().includes(keyword),
        )
        .filter((e) => !status || e.status === status)
        .sort((a, b) => a.id - b.id)
      return jsonResponse(
        ok({
          items: matched.slice(page * size, page * size + size),
          total: matched.length,
          page,
          size,
        }),
      )
    }
    if (url.pathname === '/api/omp/employees/candidates' && method === 'GET') {
      return jsonResponse(ok([...store.values()].sort((a, b) => a.id - b.id)))
    }
    const scopeMatch = url.pathname.match(/^\/api\/omp\/employees\/(\d+)\/data-scope$/)
    if (scopeMatch) return jsonResponse(ok(store.get(Number(scopeMatch[1]))))
    const statusMatch = url.pathname.match(/^\/api\/omp\/employees\/(\d+)\/status$/)
    if (statusMatch) {
      const record = store.get(Number(statusMatch[1]))
      if (record && typeof body?.status === 'string') record.status = body.status
      return jsonResponse(ok(record))
    }
    if (url.pathname === '/api/omp/employees/responsibility-fallback') {
      return jsonResponse(ok({ employeeId: null, account: null, name: null }))
    }
    if (url.pathname === '/api/omp/responsibility-vacuum-todos') {
      return jsonResponse(ok([]))
    }
    const previewMatch = url.pathname.match(/^\/api\/omp\/employees\/(\d+)\/disable-preview$/)
    if (previewMatch) {
      const record = store.get(Number(previewMatch[1]))
      return jsonResponse(
        ok({
          employeeId: record?.id,
          account: record?.account,
          name: record?.name,
          status: record?.status,
          alreadyDisabled: false,
          boundCustomerCount: 0,
          inFlightDocumentCount: 0,
          directSubordinateCount: 0,
          fallbackAdministrator: false,
          fallbackAdministratorId: null,
          transferTarget: null,
          transferCustomers: [],
          interceptions: [],
          blockers: [],
          warnings: [],
          canDisable: true,
        }),
      )
    }
    const disableMatch = url.pathname.match(/^\/api\/omp\/employees\/(\d+)\/disable$/)
    if (disableMatch) {
      const record = store.get(Number(disableMatch[1]))
      if (record) record.status = 'DISABLED'
      return jsonResponse(
        ok({
          employeeId: record?.id,
          status: 'DISABLED',
          alreadyDisabled: false,
          emergency: false,
          transferBatchNo: null,
          transferredCustomerCount: 0,
          inFlightDocumentCount: 0,
          transferTargetEmployeeId: null,
          fallbackAdministratorId: null,
          vacuumTodoCount: 0,
        }),
      )
    }
    const detailMatch = url.pathname.match(/^\/api\/omp\/employees\/(\d+)$/)
    if (detailMatch && method === 'GET') return jsonResponse(ok(store.get(Number(detailMatch[1]))))
    throw new Error(`未预期的请求: ${method} ${raw}`)
  })
  vi.stubGlobal('fetch', fetchMock)
  return calls
}

function listCalls(calls: RecordedCall[]): RecordedCall[] {
  return calls.filter((c) => c.method === 'GET' && new URL(c.url).pathname === '/api/omp/employees')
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
  })
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMP 员工页 real 模式（列表升级）', () => {
  it('挂载即拉列表：page=0&size=20 无筛选参数、三行渲染，ID 直查面已退役', async () => {
    const calls = stubFetch()
    const wrapper = await mountPage(EmployeesView)
    await settle()
    const first = listCalls(calls)[0]
    expect(first?.url).toContain('page=0')
    expect(first?.url).toContain('size=20')
    expect(first?.url).not.toContain('keyword=')
    expect(first?.url).not.toContain('status=')
    const text = wrapper.text()
    expect(text).toContain('staff01')
    expect(text).toContain('员工二')
    expect(text).toContain('ops01')
    expect(wrapper.find('[data-testid="omp-employees-real-pagination"]').text()).toContain('3')
    expect(maybeTestId('omp-employees-real-id-input')).toBeNull()
    expect(maybeTestId('omp-employees-real-query')).toBeNull()
    expect(text).toContain('ID 直查过渡面已随列表端点落地退役')
  })

  it('keyword 筛选：大写 OPS 大小写不敏感命中账号、回第一页', async () => {
    const calls = stubFetch()
    const wrapper = await mountPage(EmployeesView)
    await settle()
    await setInputValue('omp-employees-real-keyword-input', 'OPS')
    byTestId('omp-employees-real-search').click()
    await settle()
    const last = listCalls(calls).at(-1)
    expect(last?.url).toContain('keyword=OPS')
    expect(last?.url).toContain('page=0')
    const text = wrapper.text()
    expect(text).toContain('ops01')
    expect(text).not.toContain('staff01')
  })

  it('status 筛选：DISABLED 仅剩停用员工', async () => {
    const calls = stubFetch()
    const wrapper = await mountPage(EmployeesView)
    await settle()
    await chooseSelectOption('omp-employees-real-status-filter', '停用')
    byTestId('omp-employees-real-search').click()
    await settle()
    const last = listCalls(calls).at(-1)
    expect(last?.url).toContain('status=DISABLED')
    const text = wrapper.text()
    expect(text).toContain('staff02')
    expect(text).not.toContain('staff01')
  })

  it('分页：25 人第二页走 page=1、首行换页', async () => {
    const many: EmployeeSeed[] = Array.from({ length: 25 }, (_, i) =>
      seedDefaults({
        id: i + 1,
        account: `staff${String(i + 1).padStart(2, '0')}`,
        name: `员工${i + 1}`,
      }),
    )
    const calls = stubFetch(many)
    const wrapper = await mountPage(EmployeesView)
    await settle()
    expect(wrapper.text()).toContain('staff01')
    const pagination = wrapper.find('[data-testid="omp-employees-real-pagination"]')
    expect(pagination.find('.el-pagination__total').text()).toContain('共 25 条')
    await pagination.find('.btn-next').trigger('click')
    await settle()
    const last = listCalls(calls).at(-1)
    expect(last?.url).toContain('page=1')
    const text = wrapper.text()
    expect(text).toContain('staff25')
    expect(text).not.toContain('staff01')
  })

  it('行详情联动：点详情拉全量详情、身份/状态/三维范围回显', async () => {
    stubFetch()
    const wrapper = await mountPage(EmployeesView)
    await settle()
    byTestId('omp-employees-real-row-detail-9').click()
    await settle()
    const detail = byTestId('omp-employees-real-detail')
    expect(detail.textContent).toContain('staff01')
    expect(detail.textContent).toContain('员工一')
    const text = wrapper.text()
    expect(text).toContain('MUSEZIYING')
    expect(text).toContain('5PAE001')
  })

  it('数据范围未改动保存：三维全 null 下发（不改语义）', async () => {
    const calls = stubFetch()
    await mountPage(EmployeesView)
    await settle()
    byTestId('omp-employees-real-row-detail-9').click()
    await settle()
    byTestId('omp-employees-real-scope-save').click()
    await settle()
    const post = calls.find((c) => c.url.includes('/data-scope'))
    expect(post?.body).toEqual({
      wmsVisibleWarehouseIds: null,
      ompVisibleWarehouseIds: null,
      visibleCustomerIds: null,
    })
  })

  it('停用走预览两步（P0011）：先 disable-preview 后 disable，不走 status 停用腿', async () => {
    const calls = stubFetch()
    const wrapper = await mountPage(EmployeesView)
    await settle()
    byTestId('omp-employees-real-row-detail-9').click()
    await settle()
    byTestId('omp-employees-real-status-toggle').click()
    await settle()
    const previewIndex = calls.findIndex((c) => c.url.includes('/disable-preview'))
    expect(previewIndex).toBeGreaterThanOrEqual(0)
    expect(byTestId('omp-employees-disable-preview-dialog').textContent).toContain('停用预览')
    byTestId('omp-employees-disable-preview-confirm').click()
    await settle()
    const disableIndex = calls.findIndex((c) =>
      /\/employees\/9\/disable$/.test(new URL(c.url).pathname),
    )
    expect(disableIndex).toBeGreaterThan(previewIndex)
    expect(calls.some((c) => c.url.includes('/status'))).toBe(false)
    expect(byTestId('omp-employees-disable-result').textContent).toContain('停用已执行')
    const after = calls.slice(disableIndex + 1)
    expect(
      after.some((c) => c.method === 'GET' && new URL(c.url).pathname === '/api/omp/employees'),
    ).toBe(true)
    expect(wrapper.text()).toContain('停用')
    expect(wrapper.text()).not.toContain('禁用')
  })
})
