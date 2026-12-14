import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import BillsView from '../views/BillsView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * OMP 应收账单页 real 模式（D-49-02 修复 2026-12-12，QA 第 49 轮 S2：
 * 此前 mock-only、real 栈呈现 MOCK_BILLS 演示数据且无生成日期面）：
 * 客户目录/可出账/账单列表由服务端供数且不含演示账单、生成日期选择器
 * 允许选今日且文本填入更新内部值（TC-WP09-005 日期腿）、生成 POST
 * 载荷逐字、审核/核销/导出走契约端点、服务端 400 原文落错误区。
 * 以契约形状 stub fetch 在客户端边界断言；真后端验收 = QA 去 fixme 转绿。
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
  input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }))
  input.dispatchEvent(new Event('change', { bubbles: true }))
  input.blur()
  await settle()
  return input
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

const BILLS = [
  {
    id: 7,
    docNo: 'BL202612100001',
    customerId: 11,
    warehouseId: 21,
    currency: 'USD',
    periodStart: '2026-12-01',
    periodEnd: '2026-12-10',
    totalAmount: 12.5,
    status: 'UNRECONCILED',
    writtenOffAmount: 0,
    createdAt: '2026-12-10T01:00:00Z',
  },
  {
    id: 8,
    docNo: 'BL202612090002',
    customerId: 11,
    warehouseId: 21,
    currency: 'USD',
    periodStart: '2026-12-01',
    periodEnd: '2026-12-09',
    totalAmount: 30,
    status: 'RECONCILED',
    writtenOffAmount: 10,
    createdAt: '2026-12-09T01:00:00Z',
  },
]

const BILLABLE = [
  {
    id: 101,
    docNo: 'FD-REAL-001',
    sourceType: 'OUTBOUND',
    sourceId: 5,
    sourceDocNo: 'OBS-REAL-1',
    customerId: 11,
    warehouseId: 21,
    totalAmount: 3.25,
    status: 'BILLED',
    businessDate: '2026-12-10',
    currency: 'USD',
    billId: null,
    settlementAmount: 3.25,
    adjusted: false,
    costStatus: 'NOT_CALCULATED',
    costTotalAmount: null,
    createdAt: '2026-12-10T02:00:00Z',
  },
]

function stubFetch(handler?: (url: string, init?: RequestInit) => Response | null) {
  const fetchFn = vi.fn(async (input: string, init?: RequestInit) => {
    const url = String(input)
    const custom = handler?.(url, init)
    if (custom) return custom
    if (url.includes('/api/omp/customers')) return jsonResponse(ok(CUSTOMERS))
    if (url.includes('/api/omp/bills/billable-generic-fee-records')) return jsonResponse(ok([]))
    if (url.includes('/api/omp/bills/billable-documents')) return jsonResponse(ok(BILLABLE))
    if (url.endsWith('/api/omp/bills/7/audit')) {
      return jsonResponse(ok({ ...BILLS[0], status: 'RECONCILING' }))
    }
    if (url.endsWith('/api/omp/bills/8/write-off')) {
      return jsonResponse(ok({ ...BILLS[1], writtenOffAmount: 30, status: 'WRITTEN_OFF' }))
    }
    if (url.endsWith('/api/omp/bills/7/export')) {
      return jsonResponse(
        ok({
          id: 3,
          type: 'BILL_EXPORT',
          status: 'SUCCESS',
          failureReason: null,
          fileName: 'Bill_5PAE001.xlsx',
        }),
      )
    }
    if (url.endsWith('/api/omp/bills/7/generic-fee-records')) return jsonResponse(ok([]))
    if (url.endsWith('/api/omp/bills/7/documents')) return jsonResponse(ok(BILLABLE))
    if (url.includes('/api/omp/bills') && init?.method === 'POST') {
      return jsonResponse(ok({ ...BILLS[0], id: 9, docNo: 'BL202612120009' }))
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

function todayString(): string {
  const now = new Date()
  const mm = String(now.getMonth() + 1).padStart(2, '0')
  const dd = String(now.getDate()).padStart(2, '0')
  return `${now.getFullYear()}-${mm}-${dd}`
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

describe('OMP 应收账单 real 模式', { timeout: 30000 }, () => {
  it('服务端供数：账单/可出账回读真实单号，不呈现 MOCK 演示账单', async () => {
    const fetchFn = stubFetch()
    const wrapper = await mountPage(BillsView)
    await settle()
    const urls = calls(fetchFn).map(([u]) => u)
    expect(urls).toContain('http://api.test/api/omp/customers')
    expect(urls).toContain('http://api.test/api/omp/bills?customerId=11')
    expect(urls).toContain('http://api.test/api/omp/bills/billable-documents?customerId=11')
    const text = wrapper.text()
    expect(text).toContain('BL202612100001')
    expect(text).toContain('FD-REAL-001')
    expect(text).not.toContain('BL#26112500')
    expect(text).not.toContain('BL-JDT-UNRECONCILED')
  })

  it('生成日期选择器允许选择今日，文本填入真实更新内部值（TC-WP09-005）', async () => {
    stubFetch()
    await mountPage(BillsView)
    await settle()
    const picker = byTestId('omp-bill-generate-date-picker')
    expect(picker).toBeTruthy()
    const input = await setInputValue('omp-bill-generate-date-picker', todayString())
    expect(input.value).toBe(todayString())
  })

  it('生成：勾选可出账费用单后 POST 载荷逐字', async () => {
    const fetchFn = stubFetch()
    await mountPage(BillsView)
    await settle()
    const checkbox =
      byTestId('omp-bill-billable-table').querySelector<HTMLElement>('tbody .el-checkbox')
    if (!checkbox) throw new Error('未找到可出账勾选框')
    checkbox.click()
    await settle()
    byTestId('omp-bill-generate').click()
    await settle()
    const post = calls(fetchFn).find(
      ([u, init]) => u === 'http://api.test/api/omp/bills' && init?.method === 'POST',
    )
    expect(post).toBeTruthy()
    expect(JSON.parse(String(post![1]?.body))).toEqual({
      customerId: 11,
      feeDocIds: [101],
      genericFeeRecordIds: [],
      generateDate: todayString(),
    })
  })

  it('审核/核销/导出走契约端点，状态回读', async () => {
    const fetchFn = stubFetch()
    const wrapper = await mountPage(BillsView)
    await settle()
    byTestId('omp-bill-row-audit-BL202612100001').click()
    await settle()
    expect(wrapper.text()).toContain('对账中')
    byTestId('omp-bill-row-writeoff-BL202612090002').click()
    await settle()
    await setInputValue('omp-bill-writeoff-amount-input', '20')
    byTestId('omp-bill-writeoff-dialog-confirm').click()
    await settle()
    byTestId('omp-bill-row-export-BL202612100001').click()
    await settle()
    const posts = calls(fetchFn)
      .filter(([, init]) => init?.method === 'POST')
      .map(([u]) => u)
    expect(posts).toContain('http://api.test/api/omp/bills/7/audit')
    expect(posts).toContain('http://api.test/api/omp/bills/8/write-off')
    expect(posts).toContain('http://api.test/api/omp/bills/7/export')
    const writeOff = calls(fetchFn).find(([u]) => u.endsWith('/write-off'))
    expect(JSON.parse(String(writeOff![1]?.body))).toEqual({ amount: 20 })
  })

  it('详情回读账单内费用单；服务端 400 原文落错误区', async () => {
    stubFetch((url, init) => {
      if (url.endsWith('/api/omp/bills/7/audit') && init?.method === 'POST') {
        return jsonResponse(
          { code: 'ILLEGAL_STATE_TRANSITION', message: '仅未对账账单可审核', data: null },
          400,
        )
      }
      return null
    })
    const wrapper = await mountPage(BillsView)
    await settle()
    byTestId('omp-bill-row-view-BL202612100001').click()
    await settle()
    expect(byTestId('omp-bill-dialog').textContent).toContain('FD-REAL-001')
    byTestId('omp-bill-row-audit-BL202612100001').click()
    await settle()
    expect(byTestId('omp-bill-error').textContent).toContain('[ILLEGAL_STATE_TRANSITION]')
    expect(byTestId('omp-bill-error').textContent).toContain('仅未对账账单可审核')
    expect(wrapper.text()).toContain('BL202612100001')
  })
})
