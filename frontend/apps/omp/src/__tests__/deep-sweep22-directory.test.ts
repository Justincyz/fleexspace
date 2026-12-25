import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import EmployeesView from '../views/EmployeesView.vue'
import AgeAnalysisView from '../views/AgeAnalysisView.vue'
import OpsView from '../views/OpsView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 深挖二十二轮 · 辅助目录吞错收口（OMP）：
 * 员工候选名单 reject 必须明示且保存入口拦截不发请求、刷新失败保留旧名单；
 * 成对目录一处失败另一份保留并落既有错误区；标签目录失败落区不吞。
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
function fail(message: string) {
  return jsonResponse({ code: 'INTERNAL_ERROR', message, data: null }, 500)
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
async function pickSelectOption(selectTestId: string, optionText: string) {
  const select = byTestId(selectTestId)
  select.click()
  await settle()
  const popperId = select.querySelector('input')?.getAttribute('aria-controls')
  const scope = (popperId && document.getElementById(popperId)) || document.body
  const item = [...scope.querySelectorAll<HTMLElement>('.el-select-dropdown__item')].find((o) =>
    o.textContent?.includes(optionText),
  )
  if (!item) throw new Error(`未找到下拉选项：${optionText}`)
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

function employee(id: number, account: string, name: string) {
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
  }
}
const EMPLOYEES = [employee(9, 'staff01', '员工一'), employee(12, 'ops01', '运营一')]

interface StubOpts {
  candidatesFail?: boolean
  candidatesFailAfterFirst?: boolean
  customersFail?: boolean
}

function stubBackend(opts: StubOpts = {}) {
  const calls: { url: string; method: string }[] = []
  let candidateCalls = 0
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
    const url = new URL(String(input))
    const method = init?.method ?? 'GET'
    calls.push({ url: String(input), method })
    if (url.pathname === '/api/omp/warehouses') {
      return jsonResponse(ok([{ id: 21, code: 'MUSEZIYING', name: '自营仓' }]))
    }
    if (url.pathname === '/api/omp/customers') {
      if (opts.customersFail) return fail('客户目录服务不可用')
      return jsonResponse(ok([{ id: 11, code: '5PAE001', name: '客户一' }]))
    }
    if (url.pathname === '/api/omp/employees/candidates') {
      candidateCalls += 1
      if (opts.candidatesFail || (opts.candidatesFailAfterFirst && candidateCalls > 1)) {
        return fail('候选名单服务不可用')
      }
      return jsonResponse(ok(EMPLOYEES))
    }
    if (url.pathname === '/api/omp/employees' && method === 'GET') {
      return jsonResponse(ok({ items: EMPLOYEES, total: EMPLOYEES.length, page: 0, size: 20 }))
    }
    if (url.pathname === '/api/omp/employees' && method === 'POST') {
      return jsonResponse(ok(employee(99, 'new01', '新人')))
    }
    if (url.pathname === '/api/omp/employees/responsibility-fallback' && method === 'GET') {
      return jsonResponse(ok({ employeeId: null, account: null, name: null }))
    }
    if (url.pathname === '/api/omp/employees/responsibility-fallback' && method === 'POST') {
      return jsonResponse(ok({ employeeId: 9, account: 'staff01', name: '员工一' }))
    }
    if (url.pathname === '/api/omp/responsibility-vacuum-todos') return jsonResponse(ok([]))
    if (url.pathname === '/api/omp/roles') return jsonResponse(ok([]))
    if (url.pathname === '/api/omp/products') return jsonResponse(ok([]))
    if (url.pathname === '/api/omp/report/age-analysis') {
      return jsonResponse(
        ok({
          rows: [],
          totals: {
            bucket0To30: 0,
            bucket31To60: 0,
            bucket61To90: 0,
            bucket91To180: 0,
            bucketOver180: 0,
            totalQty: 0,
            totalWeightKg: 0,
            totalVolumeCbm: 0,
            totalDeclaredAmount: 0,
            averageAgeDays: 0,
          },
          asOf: '2026-12-24',
        }),
      )
    }
    if (url.pathname === '/api/omp/inbound-orders' && method === 'GET') {
      return jsonResponse(
        ok({
          items: [
            {
              id: 42,
              docNo: 'PO2612070011',
              customerId: 11,
              warehouseId: 21,
              arrivalType: 'CARTON',
              loadingType: null,
              trackingNo: 'MUSETEST-OPS-1',
              stagingLocationId: null,
              status: 'CANCELLING',
              hasAbnormal: false,
              blockedReason: null,
            },
          ],
          total: 1,
          page: 0,
          size: 50,
        }),
      )
    }
    throw new Error(`未预期的请求: ${method} ${String(input)}`)
  })
  vi.stubGlobal('fetch', fetchMock)
  return { calls }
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
    permissions: ['OMP-4.1.2'],
  })
})
afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('深挖二十二轮 · OMP 辅助目录吞错收口', { timeout: 30000 }, () => {
  it('S1 候选名单 reject：兜底栏下明示、保存兜底拦截报根因且不发请求', async () => {
    const { calls } = stubBackend({ candidatesFail: true })
    await mountPage(EmployeesView)
    await settle()
    const alert = byTestId('omp-employees-candidates-error')
    expect(alert.textContent).toContain('员工候选名单加载失败')
    expect(alert.textContent).toContain('候选名单服务不可用')
    byTestId('omp-employees-fallback-save').click()
    await settle()
    expect(byTestId('omp-employees-fallback-error').textContent).toContain('员工候选名单加载失败')
    expect(
      calls.some(
        (c) =>
          c.method === 'POST' &&
          new URL(c.url).pathname === '/api/omp/employees/responsibility-fallback',
      ),
    ).toBe(false)
  })

  it('S1 候选名单失败时新建员工上级为空拦截、不发创建请求', async () => {
    const { calls } = stubBackend({ candidatesFail: true })
    await mountPage(EmployeesView)
    await settle()
    byTestId('omp-employees-real-create').click()
    await settle()
    await setInputValue('omp-employees-real-create-account-input', 'new01')
    await setInputValue('omp-employees-real-create-name-input', '新人')
    await setInputValue('omp-employees-real-create-password-input', 'secret123')
    byTestId('omp-employees-real-create-dialog-confirm').click()
    await settle()
    expect(byTestId('omp-employees-real-create-error').textContent).toContain(
      '员工候选名单加载失败',
    )
    expect(
      calls.some((c) => c.method === 'POST' && new URL(c.url).pathname === '/api/omp/employees'),
    ).toBe(false)
  })

  it('S1 候选名单刷新失败保留旧名单（不置空）', async () => {
    stubBackend({ candidatesFailAfterFirst: true })
    await mountPage(EmployeesView)
    await settle()
    await pickSelectOption('omp-employees-fallback-select', '员工一')
    byTestId('omp-employees-fallback-save').click()
    await settle()
    // 保存后联动重拉候选名单失败：错误明示且旧选项仍可选
    expect(byTestId('omp-employees-candidates-error').textContent).toContain('候选名单服务不可用')
    byTestId('omp-employees-fallback-select').click()
    await settle()
    const options = [...document.body.querySelectorAll('.el-select-dropdown__item')].map(
      (o) => o.textContent ?? '',
    )
    expect(options.some((t) => t.includes('运营一'))).toBe(true)
  })

  it('S2 成对目录一处失败另一份保留：库龄页客户目录失败、仓库选项仍在且错误落区', async () => {
    stubBackend({ customersFail: true })
    await mountPage(AgeAnalysisView)
    await settle()
    const error = byTestId('omp-statistics-aging-error')
    expect(error.textContent).toContain('客户目录加载失败')
    expect(error.textContent).toContain('客户目录服务不可用')
    byTestId('omp-statistics-aging-filter-warehouse').click()
    await settle()
    const options = [...document.body.querySelectorAll('.el-select-dropdown__item')].map(
      (o) => o.textContent ?? '',
    )
    expect(options.some((t) => t.includes('MUSEZIYING'))).toBe(true)
  })

  it('S3 标签目录失败落区：运维页客户目录失败明示、仓库标签仍回填', async () => {
    stubBackend({ customersFail: true })
    const wrapper = await mountPage(OpsView)
    await settle()
    const error = byTestId('omp-ops-cancel-error')
    expect(error.textContent).toContain('客户目录加载失败')
    expect(error.textContent).toContain('客户目录服务不可用')
    expect(wrapper.text()).toContain('MUSEZIYING')
    expect(maybeTestId('omp-ops-cancel-error')).not.toBeNull()
  })
})
