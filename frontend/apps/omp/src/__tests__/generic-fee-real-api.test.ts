import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import BillsView from '../views/BillsView.vue'
import FeeDocumentsView from '../views/FeeDocumentsView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * D0003 通用费用记录 real 模式（契约 OMP v1.0.24 新增 6 操作）：列表/
 * 创建/作废走契约端点且载荷逐字、账单汇集 genericFeeRecordIds 混合
 * 提交、详情内含记录回读、服务端错误原文落错误区、权限门控
 * （查看 OMP-10.1.1 / 创建 OMP-10.1.7）。以契约形状 stub fetch 断言。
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
  const input = (
    host.tagName === 'INPUT' || host.tagName === 'TEXTAREA'
      ? host
      : host.querySelector('input, textarea')
  ) as HTMLInputElement
  input.focus()
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  input.dispatchEvent(new Event('change', { bubbles: true }))
  input.blur()
  await settle()
}

const CUSTOMERS = [
  {
    id: 11,
    code: '5PAE001',
    name: '客户一',
    company: '客户一',
    country: 'CN',
    adminAccount: 'cust1',
    usableWarehouseIds: [21],
    productReviewExempt: false,
    status: 'ACTIVE',
    balances: {},
    creditLimit: 0,
    creditExpiry: null,
    warningBalance: 0,
    orderLimitAmount: 0,
    frozenAmount: 0,
  },
]

const RECORDS = [
  {
    id: 31,
    docNo: 'GF202612120001',
    customerId: 11,
    amount: 128.5,
    currency: 'USD',
    remark: '头程海运费',
    relatedDocType: null,
    relatedDocNo: null,
    businessDate: '2026-12-12',
    status: 'UNBILLED',
    billId: null,
    createdBy: 'museomp',
    createdAt: '2026-12-12T02:00:00Z',
    updatedAt: '2026-12-12T02:00:00Z',
    voidedBy: null,
    voidedAt: null,
    voidReason: null,
  },
]

const BILLS = [
  {
    id: 7,
    docNo: 'BL202612120007',
    customerId: 11,
    warehouseId: null,
    currency: 'USD',
    periodStart: '2026-12-12',
    periodEnd: '2026-12-12',
    totalAmount: 128.5,
    status: 'UNRECONCILED',
    writtenOffAmount: 0,
    createdAt: '2026-12-12T03:00:00Z',
  },
]

function stubFetch(handler?: (url: string, init?: RequestInit) => Response | null) {
  const fetchFn = vi.fn(async (input: string, init?: RequestInit) => {
    const url = String(input)
    const custom = handler?.(url, init)
    if (custom) return custom
    if (url.includes('/api/omp/customers')) return jsonResponse(ok(CUSTOMERS))
    if (url.includes('/api/omp/bills/billable-generic-fee-records'))
      return jsonResponse(ok(RECORDS))
    if (url.includes('/api/omp/bills/billable-documents')) return jsonResponse(ok([]))
    if (url.endsWith('/api/omp/bills/7/generic-fee-records')) return jsonResponse(ok(RECORDS))
    if (url.endsWith('/api/omp/bills/7/documents')) return jsonResponse(ok([]))
    if (url.includes('/api/omp/generic-fee-records/31/void')) {
      return jsonResponse(ok({ ...RECORDS[0], status: 'VOIDED', voidReason: '重复记账' }))
    }
    if (url.includes('/api/omp/generic-fee-records') && init?.method === 'POST') {
      return jsonResponse(ok({ ...RECORDS[0], id: 32, docNo: 'GF202612120002' }))
    }
    if (url.includes('/api/omp/generic-fee-records')) return jsonResponse(ok(RECORDS))
    if (url.includes('/api/omp/bills') && init?.method === 'POST') {
      return jsonResponse(ok(BILLS[0]))
    }
    if (url.includes('/api/omp/bills')) return jsonResponse(ok(BILLS))
    return jsonResponse(ok(null), 404)
  })
  vi.stubGlobal('fetch', fetchFn)
  return fetchFn
}

function calls(fetchFn: ReturnType<typeof stubFetch>): [string, RequestInit | undefined][] {
  return fetchFn.mock.calls.map((c) => [String(c[0]), c[1]] as [string, RequestInit | undefined])
}

function seed(permissions: string[]) {
  seedSession({
    profile: {
      account: 'museomp',
      displayName: '运营',
      email: '',
      phone: '',
      roleName: '运营管理员',
      accountType: 'employee',
    },
    permissions,
    warehouses: [{ code: 'DEVWH01', name: '开发仓', timeZone: 'Asia/Shanghai', currency: 'USD' }],
  })
}

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1', context: {} })
  seed(['OMP-10'])
})

afterEach(() => {
  vi.unstubAllGlobals()
  resetApiConfig()
  document.body.innerHTML = ''
})

describe('OMP 通用费用记录 real 模式（D0003）', { timeout: 30000 }, () => {
  it('列表服务端供数：客户目录定客户、记录回读真实单号不含演示种子', async () => {
    const fetchFn = stubFetch()
    const wrapper = await mountPage(FeeDocumentsView)
    await settle()
    const urls = calls(fetchFn).map(([u]) => u)
    expect(urls).toContain('http://api.test/api/omp/generic-fee-records?customerId=11')
    const table = byTestId('omp-generic-fee-table')
    expect(table.textContent).toContain('GF202612120001')
    expect(table.textContent).not.toContain('GF202612100001')
    expect(wrapper.text()).toContain('未出账')
  })

  it('创建补入费用 POST 载荷逐字；作废 POST 带原因', async () => {
    const fetchFn = stubFetch()
    await mountPage(FeeDocumentsView)
    await settle()
    byTestId('omp-generic-fee-create').click()
    await settle()
    await setInputValue('omp-generic-fee-create-amount-input', '-42.5')
    await setInputValue('omp-generic-fee-create-remark-input', '头程冲减')
    byTestId('omp-generic-fee-create-dialog-confirm').click()
    await settle()
    const createCall = calls(fetchFn).find(
      ([u, init]) => u.endsWith('/api/omp/generic-fee-records') && init?.method === 'POST',
    )
    expect(createCall).toBeTruthy()
    const payload = JSON.parse(String(createCall![1]?.body))
    expect(payload.customerId).toBe(11)
    expect(payload.amount).toBe(-42.5)
    expect(payload.currency).toBe('USD')
    expect(payload.remark).toBe('头程冲减')
    expect(payload.relatedDocType).toBeNull()
    expect(payload.relatedDocNo).toBeNull()
    // 作废
    byTestId('omp-generic-fee-row-void-GF202612120001').click()
    await settle()
    await setInputValue('omp-generic-fee-void-reason-input', '重复记账')
    byTestId('omp-generic-fee-void-dialog-confirm').click()
    await settle()
    const voidCall = calls(fetchFn).find(([u]) =>
      u.endsWith('/api/omp/generic-fee-records/31/void'),
    )
    expect(voidCall).toBeTruthy()
    expect(JSON.parse(String(voidCall![1]?.body))).toEqual({ reason: '重复记账' })
  })

  it('服务端 400 原文落错误区（关联单据不存在）', async () => {
    stubFetch((url, init) => {
      if (url.endsWith('/api/omp/generic-fee-records') && init?.method === 'POST') {
        return jsonResponse(
          { code: 'NOT_FOUND', message: '关联单据不存在: OBS-NONE', data: null },
          404,
        )
      }
      return null
    })
    await mountPage(FeeDocumentsView)
    await settle()
    byTestId('omp-generic-fee-create').click()
    await settle()
    await setInputValue('omp-generic-fee-create-amount-input', '10')
    await setInputValue('omp-generic-fee-create-related-no-input', 'OBS-NONE')
    byTestId('omp-generic-fee-create-related-type-select').click()
    await settle()
    const option = [
      ...document.body.querySelectorAll<HTMLElement>('.el-select-dropdown__item'),
    ].find((el) => el.textContent?.trim() === '出库单')
    option?.click()
    await settle()
    byTestId('omp-generic-fee-create-dialog-confirm').click()
    await settle()
    expect(byTestId('omp-generic-fee-error').textContent).toContain('关联单据不存在: OBS-NONE')
  })

  it('权限门控：仅查看权创建禁用；无查看权整面无权限提示且不拉记录', async () => {
    seed(['OMP-10.1.1'])
    stubFetch()
    await mountPage(FeeDocumentsView)
    await settle()
    const createButton = byTestId('omp-generic-fee-create') as HTMLButtonElement
    expect(createButton.disabled || createButton.classList.contains('is-disabled')).toBe(true)
    document.body.innerHTML = ''
    seed([])
    const fetchFn = stubFetch()
    await mountPage(FeeDocumentsView)
    await settle()
    expect(byTestId('omp-generic-fee-forbidden').textContent).toContain('OMP-10.1.1')
    const urls = calls(fetchFn).map(([u]) => u)
    expect(urls.some((u) => u.includes('/api/omp/generic-fee-records'))).toBe(false)
  })

  it('账单汇集：可出账通用费用勾选提交 genericFeeRecordIds、详情内含回读', async () => {
    const fetchFn = stubFetch()
    await mountPage(BillsView)
    await settle()
    const gfTable = byTestId('omp-bill-generic-fee-table')
    expect(gfTable.textContent).toContain('GF202612120001')
    const checkbox = gfTable.querySelector<HTMLElement>('tbody .el-checkbox')
    if (!checkbox) throw new Error('未找到通用费用勾选框')
    checkbox.click()
    await settle()
    byTestId('omp-bill-generate').click()
    await settle()
    const generateCall = calls(fetchFn).find(
      ([u, init]) => u.endsWith('/api/omp/bills') && init?.method === 'POST',
    )
    expect(generateCall).toBeTruthy()
    const payload = JSON.parse(String(generateCall![1]?.body))
    // generateDate 为页面生成日期面默认值（今日，契约 OMP v1.0.29 持久化）
    const now = new Date()
    const today = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`
    expect(payload).toEqual({
      customerId: 11,
      feeDocIds: [],
      genericFeeRecordIds: [31],
      generateDate: today,
    })
    byTestId('omp-bill-row-view-BL202612120007').click()
    await settle()
    expect(byTestId('omp-bill-detail-generic-fees').textContent).toContain('GF202612120001')
  })
})
