import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import InventoryProductsView from '../views/InventoryProductsView.vue'
import OpsView from '../views/OpsView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 库存分质量对齐 + WP-04 新端点接线包 · OMP 侧 real 模式组件测试
 * （契约 OMP v1.0.8，后端 backend/README §33.2 / §34）；目录端点接线包
 * （2026-12-08，契约 OMP v1.0.9，后端 §35）增：产品改经产品目录选择、
 * 完成取消改拉 CANCELLING 清单行级处置（ID 直达过渡形态退役）。
 * 以 stub fetch 在客户端边界断言；真后端联合实跑由 QA 下一轮做。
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

/**
 * 打开 el-select 并点选指定文案的选项。页面多 select 时各下拉 popper 同存
 * 于 body，须按该 select 输入框的 aria-controls 定位其 popper 再找选项，
 * 否则会误点其他 select 的同名选项。
 */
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

function inboundOrderDto(id: number, docNo: string, customerId = 11) {
  return {
    id,
    docNo,
    customerId,
    warehouseId: 21,
    arrivalType: 'CARTON',
    loadingType: null,
    trackingNo: `MUSETEST-OPS-${docNo}`,
    stagingLocationId: null,
    status: 'CANCELLING',
    hasAbnormal: false,
    blockedReason: null,
  }
}

function customerDto(id: number, code: string) {
  return {
    id,
    code,
    name: code,
    company: code,
    country: 'CN',
    adminAccount: 'x',
    usableWarehouseIds: [21],
    productReviewExempt: false,
    status: 'ACTIVE',
    balances: {},
    creditLimit: 0,
    creditExpiry: null,
    warningBalance: 0,
    orderLimitAmount: 0,
    frozenAmount: 0,
  }
}

const calls: { url: string; method: string }[] = []

function stubFetch() {
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
    const url = String(input)
    const method = init?.method ?? 'GET'
    calls.push({ url, method })
    if (url.includes('/api/omp/customers')) {
      return jsonResponse(ok([customerDto(11, '5PAE001')]))
    }
    if (url.includes('/api/omp/products')) {
      return jsonResponse(
        ok([
          {
            id: 3,
            customerId: 11,
            sku: 'DEV-SKU-DEFECT',
            barcode: null,
            name: '次品演示产品',
            status: 'APPROVED',
            kind: 'NORMAL',
            retired: false,
            newPending: false,
          },
        ]),
      )
    }
    if (url.includes('/api/omp/warehouses')) {
      return jsonResponse(
        ok([
          {
            id: 21,
            code: 'MUSEZIYING',
            name: 'MUSETEST自营仓',
            type: 'SELF_OPERATED',
            currency: 'USD',
            timezone: 'America/Los_Angeles',
            address: null,
            enabled: true,
          },
        ]),
      )
    }
    if (method === 'GET' && url.includes('/api/omp/inbound-orders')) {
      return jsonResponse(
        ok({
          items: [inboundOrderDto(42, 'PO2612070011'), inboundOrderDto(43, 'PO2612070012')],
          total: 2,
          page: 0,
          size: 50,
        }),
      )
    }
    if (url.includes('/api/omp/inventory/stock')) {
      return jsonResponse(
        ok({
          total: 5,
          available: 5,
          locked: 0,
          inTransit: 0,
          positiveTotal: 0,
          positiveAvailable: 0,
          positiveLocked: 0,
          defectiveTotal: 5,
          defectiveAvailable: 5,
          defectiveLocked: 0,
        }),
      )
    }
    if (url.includes('/api/omp/ops/claim-expiry/run')) {
      return jsonResponse(ok({ expiredCount: 1 }))
    }
    if (url.includes('/api/omp/inbound-orders/42/complete-cancel')) {
      return jsonResponse(
        ok({
          id: 42,
          docNo: 'PO2612070011',
          customerId: 12,
          warehouseId: 21,
          arrivalType: 'CARTON',
          loadingType: null,
          trackingNo: 'MUSETEST-OPS-CXL-1',
          stagingLocationId: null,
          status: 'CANCELLED',
          hasAbnormal: false,
          blockedReason: null,
        }),
      )
    }
    if (url.includes('/api/omp/inbound-orders/43/complete-cancel')) {
      return jsonResponse(
        {
          code: 'ILLEGAL_STATE_TRANSITION',
          message: '入库单处于「已完成」状态，不可完成取消',
          data: null,
        },
        409,
      )
    }
    return jsonResponse({ code: 'NOT_FOUND', message: `未预期的请求：${url}`, data: null }, 404)
  })
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

function seedOmpSession() {
  seedSession({
    profile: {
      account: 'tester',
      displayName: '测试用户',
      email: 'tester@example.com',
      phone: '13000000000',
      roleName: '超级管理员',
      accountType: 'employee',
    },
    warehouses: [
      {
        code: 'MUSEZIYING',
        name: 'MUSETEST自营仓',
        timeZone: 'America/Los_Angeles',
        currency: 'USD',
      },
    ],
    customers: [{ code: '5PAE001', name: 'MUSETEST客户' }],
  })
}

beforeEach(() => {
  calls.length = 0
  configureApi({
    mode: 'real',
    baseUrl: 'http://api.test',
    tenantId: '7',
    context: { warehouseId: 21 },
  })
  seedOmpSession()
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMP 全局库存 · 产品库存 real 模式（契约 v1.0.9）', () => {
  it('汇总查询三参下发；产品经目录选择、结果以 SKU 呈现（分质量口径）', async () => {
    stubFetch()
    const wrapper = await mountPage(InventoryProductsView)
    await pickSelectOption('omp-inventory-product-select', 'DEV-SKU-DEFECT')
    byTestId('omp-inventory-query').click()
    await settle()
    const stockCall = calls.find((c) => c.url.includes('/api/omp/inventory/stock'))
    expect(stockCall?.url).toContain('customerId=11')
    expect(stockCall?.url).toContain('warehouseId=21')
    expect(stockCall?.url).toContain('productId=3')
    const row = wrapper.findAll('tr').find((r) => r.text().includes('DEV-SKU-DEFECT'))
    // 仅次品产品：正品 0 / 次品可用 5
    expect(row?.text()).toContain('5')
    expect(wrapper.text()).toContain('产品经产品目录')
  })
})

describe('OMP 运维处置 real 模式（契约 v1.0.9）', () => {
  it('认领到期触发回 expiredCount 并呈现', async () => {
    stubFetch()
    await mountPage(OpsView)
    byTestId('omp-ops-claim-expiry-run').click()
    await settle()
    expect(byTestId('omp-ops-claim-expiry-result').textContent).toContain('到期 1 单')
    expect(calls.some((c) => c.url.includes('/api/omp/ops/claim-expiry/run'))).toBe(true)
  })

  it('完成取消改拉 CANCELLING 清单行级处置：清单呈现 + 成功回终态、409 原文落错误区', async () => {
    stubFetch()
    const wrapper = await mountPage(OpsView)
    await settle()
    // 清单来自 GET /api/omp/inbound-orders?status=CANCELLING，客户 / 仓库经目录回填
    const listCall = calls.find(
      (c) => c.method === 'GET' && c.url.includes('/api/omp/inbound-orders'),
    )
    expect(listCall?.url).toContain('status=CANCELLING')
    const table = byTestId('omp-ops-cancel-table').textContent ?? ''
    expect(table).toContain('PO2612070011')
    expect(table).toContain('PO2612070012')
    expect(table).toContain('5PAE001')
    expect(table).toContain('MUSEZIYING')
    expect(wrapper.find('[data-testid="omp-ops-cancel-id-input"]').exists()).toBe(false)
    // 行级处置成功：呈现单号与终态
    byTestId('omp-ops-cancel-row-complete-PO2612070011').click()
    await settle()
    expect(byTestId('omp-ops-cancel-result').textContent).toContain('PO2612070011')
    expect(byTestId('omp-ops-cancel-result').textContent).toContain('CANCELLED')
    expect(calls.some((c) => c.url.includes('/api/omp/inbound-orders/42/complete-cancel'))).toBe(
      true,
    )
    // 另一行处置回 409：原文落错误区
    byTestId('omp-ops-cancel-row-complete-PO2612070012').click()
    await settle()
    expect(byTestId('omp-ops-cancel-error').textContent).toContain(
      '入库单处于「已完成」状态，不可完成取消',
    )
  })
})
