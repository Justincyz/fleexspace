import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import CustomerView from '../views/CustomerView.vue'
import EmployeesView from '../views/EmployeesView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * P0011 责任面 real 模式（契约 OMP v1.0.23）：员工上级筛选参数、上级保存
 * 400 原文、停用预览拦截 canDisable 门控、兜底指定、紧急停用最高管理员
 * 门控、真空待办出清、新建员工带上级；客户绑定清单/绑定提交/403 原文。
 * 以契约形状 stub fetch 在客户端边界断言。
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

async function setInputValue(testId: string, value: string) {
  const host = byTestId(testId)
  const input = (host.tagName === 'INPUT' ? host : host.querySelector('input')) as HTMLInputElement
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  await settle()
}

interface Call {
  url: string
  method: string
  body: Record<string, unknown> | null
}

function employee(id: number, account: string, name: string, extra: Record<string, unknown> = {}) {
  return {
    id,
    account,
    name,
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
    ...extra,
  }
}

const EMPLOYEES = [
  employee(1, 'admin', '平台管理员', {
    boundCustomerCount: 1,
    directSubordinateCount: 1,
    fallbackAdministrator: true,
  }),
  employee(2, 'omp.ops', '运营专员', {
    superiorEmployeeId: 1,
    superiorAccount: 'admin',
    superiorName: '平台管理员',
    boundCustomerCount: 1,
  }),
  employee(3, 'wms01', '仓库员工'),
]

function stubFetch(options: { previewBlocked?: boolean; bindingForbidden?: boolean } = {}) {
  const calls: Call[] = []
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
    const raw = String(input)
    const url = new URL(raw)
    const method = init?.method ?? 'GET'
    const body = init?.body ? (JSON.parse(String(init.body)) as Record<string, unknown>) : null
    calls.push({ url: raw, method, body })
    const path = url.pathname
    if (path === '/api/omp/warehouses')
      return jsonResponse(ok([{ id: 21, code: 'WH01', name: '一仓' }]))
    if (path === '/api/omp/customers' && method === 'GET' && url.searchParams.has('page')) {
      return jsonResponse(
        ok({
          items: [
            {
              id: 11,
              code: '5PAE001',
              name: '客户一',
              company: '客户一',
              country: 'CN',
              adminAccount: 'cust01',
              status: 'ACTIVE',
              usableWarehouseIds: [21],
              productReviewExempt: false,
              balances: {},
              creditLimit: 0,
              creditExpiry: null,
              warningBalance: null,
              orderLimitAmount: 0,
              frozenAmount: 0,
            },
            {
              id: 12,
              code: '5PAE002',
              name: '客户二',
              company: '客户二',
              country: 'DE',
              adminAccount: 'cust02',
              status: 'ACTIVE',
              usableWarehouseIds: [21],
              productReviewExempt: false,
              balances: {},
              creditLimit: 0,
              creditExpiry: null,
              warningBalance: null,
              orderLimitAmount: 0,
              frozenAmount: 0,
            },
          ],
          total: 2,
          page: 0,
          size: 20,
        }),
      )
    }
    if (path === '/api/omp/customers')
      return jsonResponse(ok([{ id: 11, code: '5PAE001', name: '客户一' }]))
    if (path === '/api/omp/employees' && method === 'GET') {
      let items = EMPLOYEES
      if (url.searchParams.get('withoutSuperior') === 'true') {
        items = items.filter((e) => e.superiorEmployeeId === null)
      }
      const superiorId = url.searchParams.get('superiorEmployeeId')
      if (superiorId) items = items.filter((e) => e.superiorEmployeeId === Number(superiorId))
      const size = Number(url.searchParams.get('size') ?? 20)
      return jsonResponse(ok({ items: items.slice(0, size), total: items.length, page: 0, size }))
    }
    if (path === '/api/omp/employees' && method === 'POST') {
      return jsonResponse(ok(employee(9, String(body?.account), String(body?.name))))
    }
    if (path === '/api/omp/employees/responsibility-fallback') {
      return jsonResponse(
        ok(
          method === 'POST'
            ? { employeeId: body?.employeeId, account: 'wms01', name: '仓库员工' }
            : { employeeId: 1, account: 'admin', name: '平台管理员' },
        ),
      )
    }
    if (path === '/api/omp/responsibility-vacuum-todos') {
      return jsonResponse(
        ok([
          {
            id: 7,
            employeeId: 1,
            employeeAccount: 'admin',
            customerId: null,
            warehouseId: 21,
            dimension: 'OMP_WAREHOUSE',
            reason: '紧急停用后数据范围真空',
            status: 'PENDING',
            resolvedBy: null,
            resolvedAt: null,
            createdAt: '2026-12-11T00:00:00Z',
          },
        ]),
      )
    }
    if (path === '/api/omp/responsibility-vacuum-todos/7/resolve') {
      return jsonResponse(
        ok({
          id: 7,
          employeeId: 1,
          employeeAccount: 'admin',
          customerId: null,
          warehouseId: 21,
          dimension: 'OMP_WAREHOUSE',
          reason: '紧急停用后数据范围真空',
          status: 'RESOLVED',
          resolvedBy: 'admin',
          resolvedAt: '2026-12-11T01:00:00Z',
          createdAt: '2026-12-11T00:00:00Z',
        }),
      )
    }
    if (path === '/api/omp/employees/candidates') {
      return jsonResponse(ok(EMPLOYEES))
    }
    if (path === '/api/omp/employee-customer-bindings') {
      // A7 分页形状：首屏 200 行填充不覆盖当前客户页，次页才含 11/12，
      // 页面须逐页拉取直至覆盖当前页客户 id（total 402 不全量拉完）
      const page = Number(url.searchParams.get('page') ?? 0)
      const size = Number(url.searchParams.get('size') ?? 50)
      const filler = Array.from({ length: 200 }, (_, i) => ({
        customerId: 1000 + i,
        customerCode: `FILL${i}`,
        customerName: '填充客户',
        customerStatus: 'ACTIVE',
        employeeId: null,
        employeeAccount: null,
        employeeName: null,
        warnings: [],
      }))
      const realRows = [
        {
          customerId: 11,
          customerCode: '5PAE001',
          customerName: '客户一',
          customerStatus: 'ACTIVE',
          employeeId: 2,
          employeeAccount: 'omp.ops',
          employeeName: '运营专员',
          warnings: [],
        },
        {
          customerId: 12,
          customerCode: '5PAE002',
          customerName: '客户二',
          customerStatus: 'ACTIVE',
          employeeId: null,
          employeeAccount: null,
          employeeName: null,
          warnings: [],
        },
      ]
      return jsonResponse(ok({ items: page === 0 ? filler : realRows, total: 402, page, size }))
    }
    const bindingMatch = path.match(/^\/api\/omp\/customers\/(\d+)\/responsible-employee$/)
    if (bindingMatch) {
      if (options.bindingForbidden) {
        return jsonResponse(
          { code: 'FORBIDDEN', message: '无客户负责员工维护权限', data: null },
          403,
        )
      }
      return jsonResponse(
        ok({
          customerId: Number(bindingMatch[1]),
          customerCode: '5PAE002',
          customerName: '客户二',
          customerStatus: 'ACTIVE',
          employeeId: body?.employeeId ?? null,
          employeeAccount: 'wms01',
          employeeName: '仓库员工',
          warnings: [],
        }),
      )
    }
    const superiorMatch = path.match(/^\/api\/omp\/employees\/(\d+)\/superior$/)
    if (superiorMatch) {
      return jsonResponse(
        {
          code: 'VALIDATION_FAILED',
          message: '不可将下属设为上级（上级关系成环）: omp.ops',
          data: null,
        },
        400,
      )
    }
    const previewMatch = path.match(/^\/api\/omp\/employees\/(\d+)\/disable-preview$/)
    if (previewMatch) {
      const blocked = options.previewBlocked === true
      return jsonResponse(
        ok({
          employeeId: 2,
          account: 'omp.ops',
          name: '运营专员',
          status: 'ENABLED',
          alreadyDisabled: false,
          boundCustomerCount: 1,
          inFlightDocumentCount: 3,
          directSubordinateCount: 0,
          fallbackAdministrator: false,
          fallbackAdministratorId: 1,
          transferTarget: {
            employeeId: 1,
            account: 'admin',
            name: '平台管理员',
            resolution: 'DIRECT_SUPERIOR',
            explanation: '直接上级 admin',
          },
          transferCustomers: [
            {
              customerId: 11,
              customerCode: '5PAE001',
              customerName: '客户一',
              customerStatus: 'ACTIVE',
              inFlightDocumentCount: 3,
              reachable: !blocked,
              unreachableReasons: blocked ? ['转交目标 admin 可见客户范围看不见该客户'] : [],
            },
          ],
          interceptions: blocked
            ? [
                {
                  dimension: 'OMP_WAREHOUSE',
                  objectId: 21,
                  objectCode: 'WH01',
                  objectName: '一仓',
                  message: '仓库 WH01（一仓）OMP 维仅 omp.ops 可见，请先扩 OMP 数据范围给接替人',
                },
              ]
            : [],
          blockers: blocked
            ? [
                {
                  code: 'SOLE_VISIBLE_OMP_WAREHOUSE',
                  message: '仓库 WH01 OMP 维仅 omp.ops 可见',
                  dimension: 'OMP_WAREHOUSE',
                  objectId: 21,
                },
              ]
            : [],
          warnings: ['名下有 0 名直属下属'],
          canDisable: !blocked,
        }),
      )
    }
    const emergencyMatch = path.match(/^\/api\/omp\/employees\/(\d+)\/emergency-disable$/)
    if (emergencyMatch) {
      return jsonResponse(
        ok({
          employeeId: 2,
          status: 'DISABLED',
          alreadyDisabled: false,
          emergency: true,
          transferBatchNo: 'EMP-DISABLE-2-X',
          transferredCustomerCount: 1,
          inFlightDocumentCount: 3,
          transferTargetEmployeeId: 1,
          fallbackAdministratorId: 1,
          vacuumTodoCount: 1,
        }),
      )
    }
    const detailMatch = path.match(/^\/api\/omp\/employees\/(\d+)$/)
    if (detailMatch && method === 'GET') {
      return jsonResponse(ok(EMPLOYEES.find((e) => e.id === Number(detailMatch[1]))))
    }
    throw new Error(`未预期的请求: ${method} ${raw}`)
  })
  vi.stubGlobal('fetch', fetchMock)
  return calls
}

function seedAdmin(permissions: string[]) {
  seedSession({
    profile: {
      account: 'admin',
      displayName: '平台管理员',
      email: '',
      phone: '',
      roleName: '超级管理员',
      accountType: 'employee',
    },
    permissions,
  })
}

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1', context: {} })
  seedAdmin(['OMP-4.1.2', 'OMP-4.2.2', 'OMP-1.1.22'])
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('P0011 员工面 real', () => {
  it('上级列/兜底呈现，未设上级筛选参数下发', async () => {
    const calls = stubFetch()
    const wrapper = await mountPage(EmployeesView)
    await settle()
    expect(wrapper.text()).toContain('兜底责任管理员')
    expect(byTestId('omp-employees-real-table').textContent).toContain('平台管理员（admin）')
    byTestId('omp-employees-real-without-superior').click()
    byTestId('omp-employees-real-search').click()
    await settle()
    const listCall = calls.filter((c) => c.url.includes('/api/omp/employees?')).at(-1)
    expect(listCall?.url).toContain('withoutSuperior=true')
    expect(byTestId('omp-employees-real-table').textContent).not.toContain('omp.ops')
  })

  it('上级保存环路 400 原文呈现', async () => {
    stubFetch()
    await mountPage(EmployeesView)
    await settle()
    byTestId('omp-employees-real-row-detail-1').click()
    await settle()
    await chooseSelectOption('omp-employees-real-superior-select', '运营专员（omp.ops）')
    byTestId('omp-employees-real-superior-save').click()
    await settle()
    expect(byTestId('omp-employees-real-superior-error').textContent).toContain(
      '不可将下属设为上级',
    )
  })

  it('停用预览拦截：blockers/warnings 区分、确认禁用、去扩范围在位', async () => {
    stubFetch({ previewBlocked: true })
    await mountPage(EmployeesView)
    await settle()
    byTestId('omp-employees-real-row-disable-2').click()
    await settle()
    const dialog = byTestId('omp-employees-disable-preview-dialog')
    expect(dialog.textContent).toContain('唯一可见人拦截')
    expect(dialog.textContent).toContain('SOLE_VISIBLE_OMP_WAREHOUSE')
    expect(dialog.textContent).toContain('警告（warnings，不拦截）')
    expect(dialog.textContent).toContain('不可达')
    const confirm = byTestId('omp-employees-disable-preview-confirm') as HTMLButtonElement
    expect(confirm.disabled).toBe(true)
    expect(byTestId('omp-employees-disable-preview-expand-scope')).toBeTruthy()
  })

  it('兜底指定提交、真空待办出清、新建员工带上级', async () => {
    const calls = stubFetch()
    await mountPage(EmployeesView)
    await settle()
    await chooseSelectOption('omp-employees-fallback-select', '仓库员工（wms01）')
    byTestId('omp-employees-fallback-save').click()
    await settle()
    const fallbackPost = calls.find(
      (c) => c.method === 'POST' && c.url.includes('responsibility-fallback'),
    )
    expect(fallbackPost?.body).toEqual({ employeeId: 3 })
    expect(byTestId('omp-employees-vacuum-todos-table').textContent).toContain('待出清')
    byTestId('omp-employees-vacuum-todo-resolve-7').click()
    await settle()
    expect(calls.some((c) => c.url.includes('/responsibility-vacuum-todos/7/resolve'))).toBe(true)
    byTestId('omp-employees-real-create').click()
    await settle()
    await setInputValue('omp-employees-real-create-account-input', 'new01')
    await setInputValue('omp-employees-real-create-name-input', '新人')
    await setInputValue('omp-employees-real-create-password-input', 'secret-1')
    await chooseSelectOption('omp-employees-real-create-superior-select', '平台管理员（admin）')
    byTestId('omp-employees-real-create-dialog-confirm').click()
    await settle()
    const createPost = calls.find(
      (c) => c.method === 'POST' && new URL(c.url).pathname === '/api/omp/employees',
    )
    expect(createPost?.body).toMatchObject({ account: 'new01', superiorEmployeeId: 1 })
  })

  it('紧急停用入口仅最高管理员可见并可提交', async () => {
    const calls = stubFetch()
    await mountPage(EmployeesView)
    await settle()
    expect(maybeTestId('omp-employees-real-row-emergency-2')).not.toBeNull()
    byTestId('omp-employees-real-row-emergency-2').click()
    await settle()
    const host = byTestId('omp-employees-emergency-reason-input')
    const textarea = (
      host.tagName === 'TEXTAREA' ? host : host.querySelector('textarea')
    ) as HTMLTextAreaElement
    textarea.value = '账号疑似被盗'
    textarea.dispatchEvent(new Event('input', { bubbles: true }))
    await settle()
    byTestId('omp-employees-emergency-second-confirm').click()
    await settle()
    byTestId('omp-employees-emergency-confirm').click()
    await settle()
    const post = calls.find((c) => c.url.includes('/emergency-disable'))
    expect(post?.body).toMatchObject({ reason: '账号疑似被盗' })
    expect(byTestId('omp-employees-disable-result').textContent).toContain('真空待办数')
  })

  it('非最高管理员无紧急停用入口', async () => {
    seedAdmin(['OMP-4.1.2'])
    stubFetch()
    await mountPage(EmployeesView)
    await settle()
    expect(maybeTestId('omp-employees-real-row-emergency-2')).toBeNull()
  })
})

describe('P0011 客户面 real', () => {
  it('负责员工列/未绑定筛选/绑定提交', async () => {
    const calls = stubFetch()
    await mountPage(CustomerView)
    await settle()
    const table = byTestId('omp-customer-table').textContent ?? ''
    expect(table).toContain('运营专员（omp.ops）')
    expect(table).toContain('未绑定')
    byTestId('omp-customer-unbound-only').click()
    await settle()
    expect(byTestId('omp-customer-table').textContent).not.toContain('5PAE001')
    byTestId('omp-customer-unbound-only').click()
    await settle()
    byTestId('omp-customer-row-responsible-5PAE002').click()
    await settle()
    await chooseSelectOption('omp-customer-binding-target-select', '仓库员工（wms01）')
    byTestId('omp-customer-binding-dialog-confirm').click()
    await settle()
    const post = calls.find((c) => c.url.includes('/customers/12/responsible-employee'))
    expect(post?.body).toEqual({ employeeId: 3 })
    // A7/A8：绑定清单逐页拉取覆盖当前页（page=0→1 后停，不拉满 total）、
    // 绑定目标候选走候选端点，员工列表 size=200 候选拉取退役
    const bindingCalls = calls.filter((c) => c.url.includes('/employee-customer-bindings'))
    expect(bindingCalls.some((c) => c.url.includes('page=0'))).toBe(true)
    expect(bindingCalls.some((c) => c.url.includes('page=1'))).toBe(true)
    expect(bindingCalls.some((c) => c.url.includes('page=2'))).toBe(false)
    expect(calls.some((c) => c.url.includes('/api/omp/employees/candidates'))).toBe(true)
    expect(calls.some((c) => c.url.includes('/api/omp/employees?'))).toBe(false)
  })

  it('绑定 403 原文呈现于弹窗', async () => {
    stubFetch({ bindingForbidden: true })
    await mountPage(CustomerView)
    await settle()
    byTestId('omp-customer-row-responsible-5PAE002').click()
    await settle()
    await chooseSelectOption('omp-customer-binding-target-select', '仓库员工（wms01）')
    byTestId('omp-customer-binding-dialog-confirm').click()
    await settle()
    expect(byTestId('omp-customer-binding-dialog-error').textContent).toContain(
      '无客户负责员工维护权限',
    )
  })
})
