import { afterEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import HomeView from '../views/HomeView.vue'
import { mountPage } from './helpers'

afterEach(() => {
  document.body.innerHTML = ''
  vi.unstubAllGlobals()
  resetApiConfig()
})

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

function byTestId(id: string): HTMLElement | null {
  return document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
}

async function setHomeRange(start: string, end: string) {
  const picker = byTestId('omp-home-range-picker')?.querySelector<HTMLElement>(
    '.el-date-editor--daterange',
  )
  if (!picker) throw new Error('未找到首页区间选择器')
  picker.click()
  await settle()
  const inputs = picker.querySelectorAll('input')
  for (const [input, value] of [
    [inputs[0], start],
    [inputs[1], end],
  ] as const) {
    ;(input as HTMLInputElement).value = value
    input.dispatchEvent(new Event('input', { bubbles: true }))
  }
  ;(inputs[1] as HTMLInputElement).dispatchEvent(
    new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }),
  )
  await settle()
}

async function pickFeeCaliber(optionText: string) {
  const select = byTestId('omp-home-range-fee-caliber-select')
  if (!select) throw new Error('未找到费用口径选择器')
  const popperId = select.querySelector('input')?.getAttribute('aria-controls')
  select.click()
  await settle()
  const scope = popperId ? document.getElementById(popperId) : document.body
  const item = [
    ...(scope ?? document.body).querySelectorAll<HTMLElement>('.el-select-dropdown__item'),
  ].find((o) => o.textContent?.includes(optionText))
  if (!item) throw new Error(`费用口径未出现选项：${optionText}`)
  item.click()
  await settle()
}

describe('OMP 首页看板（第 1 波 #4）', () => {
  it('渲染四张统计卡片，数值与 dashboardSummary 口径一致', async () => {
    const wrapper = await mountPage(HomeView)
    const text = wrapper.text()
    expect(text).toContain('客户总数')
    expect(text).toContain('仓库 / 库区 / 库位')
    expect(text).toContain('待审核产品')
    expect(text).toContain('员工账号')
    const values = wrapper.findAll('.stat-value').map((n) => n.text())
    // 客户 5（可用 3 / 待激活 1 / 停用 1）；仓库 3；待审核 2（免审客户不入队）；员工 4
    expect(values[0]).toBe('5')
    expect(values[1]).toBe('3')
    expect(values[2]).toBe('2')
    expect(values[3]).toBe('4')
    expect(text).toContain('库区 4（启用 4）· 库位 4（启用 4）')
    // 库存两值（盘点 #2/#3）：有可用库存 SKU 3、在库总数 20（不含在途），全租户标注
    expect(values[4]).toBe('3')
    expect(values[5]).toBe('20')
    expect(text).toContain('有可用库存的SKU数（全租户）')
    expect(text).toContain('在库总数（不含在途，全租户）')
    expect(text).toContain('统计范围：全租户')
  })

  it('四张统计卡可按 data-testid 定位（B10 收尾补标）', async () => {
    await mountPage(HomeView)
    const byTestId = (id: string) =>
      document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
    expect(byTestId('omp-home-customer-card')?.textContent).toContain('客户总数')
    expect(byTestId('omp-home-customer-card')?.textContent).toContain('可用 3')
    expect(byTestId('omp-home-warehouse-card')?.textContent).toContain('仓库 / 库区 / 库位')
    expect(byTestId('omp-home-warehouse-card')?.textContent).toContain('启用仓库')
    expect(byTestId('omp-home-pending-review-card')?.textContent).toContain('待审核产品')
    expect(byTestId('omp-home-employee-card')?.textContent).toContain('员工账号')
    expect(byTestId('omp-home-available-sku-card')?.textContent).toContain('有可用库存的SKU数')
    expect(byTestId('omp-home-stock-total-card')?.textContent).toContain('在库总数（不含在途')
    expect(byTestId('omp-home-scope-note')?.textContent).toContain('全租户')
  })

  it('real 模式四卡+两值接 /api/omp/home/summary，口径名随响应', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
    const fetchFn = vi.fn(async (input: string) => {
      const url = String(input)
      if (url.includes('/api/omp/home/summary')) {
        return jsonResponse({
          code: '0',
          message: 'ok',
          data: {
            scope: 'ALL_TENANT',
            customerTotal: 9,
            customerActive: 7,
            customerPending: 1,
            customerDisabled: 1,
            warehouseTotal: 4,
            warehouseEnabled: 3,
            zoneTotal: 6,
            zoneEnabled: 5,
            locationTotal: 40,
            locationEnabled: 38,
            pendingReviewProductCount: 3,
            employeeTotal: 12,
            employeeEnabled: 11,
            availableSkuCount: 21,
            availableSkuCaliber: '有可用库存的SKU数（全租户）',
            stockInWarehouseTotal: 345,
            stockInWarehouseCaliber: '在库总数（不含在途，全租户）',
          },
        })
      }
      if (url.includes('/api/omp/home/range')) {
        const settled = url.includes('feeCaliber=SETTLED')
        return jsonResponse({
          code: '0',
          message: 'ok',
          data: {
            scope: 'ALL_TENANT',
            warehouseId: null,
            customerId: null,
            from: '2026-12-08',
            to: '2026-12-14',
            serverTimezone: 'Asia/Shanghai',
            dayAttribution: 'SERVER_DATE',
            inboundOrderCount: 3,
            outboundOrderCount: 8,
            feeCaliber: settled ? 'SETTLED' : 'INCURRED',
            feeCaliberLabel: settled ? '已结算费用（已出账）' : '已产生费用',
            feesByCurrency: [
              { currency: 'EUR', amount: settled ? 2.5 : 12.5, documentCount: settled ? 1 : 2 },
              { currency: 'USD', amount: settled ? 20 : 30, documentCount: settled ? 1 : 3 },
            ],
            warehouseBreakdowns: [],
          },
        })
      }
      return jsonResponse({ code: 'NOT_FOUND', message: 'not found', data: null }, 404)
    })
    vi.stubGlobal('fetch', fetchFn)
    const wrapper = await mountPage(HomeView)
    await settle()
    const values = wrapper.findAll('.stat-value').map((n) => n.text())
    expect(values).toEqual(['9', '4', '3', '12', '21', '345'])
    expect(wrapper.text()).toContain('可用 7')
    expect(wrapper.text()).toContain('启用 11')
    expect(fetchFn.mock.calls.map((c) => String(c[0]))).toContain(
      'http://api.test/api/omp/home/summary',
    )
    expect(byTestId('omp-home-range-inbound-count')?.textContent).toContain('入库单量：3')
    expect(byTestId('omp-home-range-outbound-count')?.textContent).toContain('出库单量：8')
    expect(byTestId('omp-home-range-fee-EUR')?.textContent).toContain('12.5000 EUR')
    expect(byTestId('omp-home-range-fee-USD')?.textContent).toContain('30.0000 USD')
    expect(fetchFn.mock.calls.map((c) => String(c[0]))).toContain(
      'http://api.test/api/omp/home/range?feeCaliber=INCURRED',
    )
    await pickFeeCaliber('已结算')
    byTestId('omp-home-range-query')?.click()
    await settle()
    expect(byTestId('omp-home-range-fee-EUR')?.textContent).toContain('2.5000 EUR')
    expect(fetchFn.mock.calls.map((c) => String(c[0]))).toContain(
      'http://api.test/api/omp/home/range?from=2026-12-08&to=2026-12-14&feeCaliber=SETTLED',
    )
  })

  it('区间卡默认近 7 日，自定义区间与已结算切换同卡呈现', async () => {
    await mountPage(HomeView)
    await settle()
    const inputs = byTestId('omp-home-range-picker')?.querySelectorAll('input')
    expect(inputs?.[0].value).toMatch(/^\d{4}-\d{2}-\d{2}$/)
    expect(inputs?.[1].value).toMatch(/^\d{4}-\d{2}-\d{2}$/)
    expect(
      (Date.parse(inputs?.[1].value ?? '') - Date.parse(inputs?.[0].value ?? '')) / 86_400_000,
    ).toBe(6)
    await setHomeRange('2026-11-21', '2026-11-25')
    byTestId('omp-home-range-query')?.click()
    await settle()
    expect(byTestId('omp-home-range-inbound-count')?.textContent).toContain('入库单量：0')
    expect(byTestId('omp-home-range-outbound-count')?.textContent).toContain('出库单量：0')
    expect(byTestId('omp-home-range-fee-USD')?.textContent).toContain('93.7600 USD')
    expect(byTestId('omp-home-range-card')?.textContent).toContain('已产生费用')
    await pickFeeCaliber('已结算')
    byTestId('omp-home-range-query')?.click()
    await settle()
    expect(byTestId('omp-home-range-fee-USD')?.textContent).toContain('26.8500 USD')
    expect(byTestId('omp-home-range-card')?.textContent).toContain('已结算费用（已出账）')
  })

  it('首页数据面 403 明示无权限，不以供数错误呈现（B16② 收口）', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        jsonResponse({ code: 'FORBIDDEN', message: '无首页看板权限', data: null }, 403),
      ),
    )
    await mountPage(HomeView)
    await settle()
    expect(byTestId('omp-home-forbidden')?.textContent).toContain('无首页看板权限')
    expect(byTestId('omp-home-summary-error')).toBeNull()
  })

  it('待办清单含待审核与待激活事项，并标注停用不冻结在途口径', async () => {
    const wrapper = await mountPage(HomeView)
    const text = wrapper.text()
    expect(text).toContain('待审核产品')
    expect(text).toContain('待激活客户')
    expect(text).toContain('在途作业不受停用冻结')
  })
})
