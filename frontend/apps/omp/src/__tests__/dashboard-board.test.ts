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

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}
const byTestId = (id: string) => document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)

/** B5 自定义看板 OMP（D0017，backend/README §91）：默认勾选按 key 映射渲染、勾选保存后呈现 */
describe('OMP 自定义看板（B5）', () => {
  it('mock 默认勾选渲染字段卡 + 公式口径明示', async () => {
    await mountPage(HomeView)
    await settle()
    expect(byTestId('omp-dashboard-board')?.textContent).toContain('自定义看板（全租户）')
    expect(byTestId('omp-dashboard-field-inbound_order_count')?.textContent).toContain('入库单量')
    expect(byTestId('omp-dashboard-field-inventory_turnover_rate')?.textContent).toContain(
      'DEDUCT_OUT',
    )
    expect(byTestId('omp-dashboard-field-fee_incurred_by_currency')?.textContent).toContain(
      '逐币种单列',
    )
  })

  it('勾选人效字段保存后明示未采集', async () => {
    await mountPage(HomeView)
    await settle()
    byTestId('omp-dashboard-customize-open')?.click()
    await settle()
    const row = byTestId('omp-dashboard-draft-outbound_orders_per_operator')
    expect(row?.textContent).toContain('人均出库单量')
    row?.querySelector<HTMLElement>('.el-checkbox')?.click()
    await settle()
    byTestId('omp-dashboard-customize-save')?.click()
    await settle()
    expect(byTestId('omp-dashboard-field-outbound_orders_per_operator')?.textContent).toContain(
      '未采集',
    )
    expect(byTestId('omp-dashboard-customized-note')?.textContent).toContain('已按自定义勾选')
  })

  it('real 走 dashboard 三面端点', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1', context: {} })
    const fetchFn = vi.fn(async (input: string) => {
      const url = String(input)
      const ok = (data: unknown) =>
        new Response(JSON.stringify({ code: '0', message: 'ok', data }), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      if (url.includes('/api/omp/dashboard/fields'))
        return ok({
          end: 'OMP',
          fields: [
            {
              key: 'stock_total_qty',
              name: '在库总数',
              category: 'STOCK',
              categoryLabel: '库存',
              unit: '件',
              valueType: 'QTY',
              formula: '在库总量（可用+锁定，含次品），不含在途',
              dataSource: '库存账本',
              applicableEnds: ['OMP', 'OMS', 'WMS'],
              configurableParams: [],
              defaultVisible: true,
              defaultSortOrder: 110,
              valueStatus: 'COLLECTED',
            },
          ],
        })
      if (url.includes('/api/omp/dashboard/config'))
        return ok({
          end: 'OMP',
          ownerKey: 'TENANT',
          customized: false,
          items: [{ key: 'stock_total_qty', visible: true, sortOrder: 110, params: {} }],
        })
      if (url.includes('/api/omp/dashboard/values'))
        return ok({
          end: 'OMP',
          scope: 'ALL_TENANT',
          warehouseId: null,
          customerId: null,
          from: '2026-12-08',
          to: '2026-12-14',
          serverTimezone: 'Asia/Shanghai',
          dayAttribution: 'SERVER_DATE',
          values: [
            {
              key: 'stock_total_qty',
              name: '在库总数',
              unit: '件',
              valueType: 'QTY',
              value: 155,
              valuesByCurrency: null,
              valueStatus: 'COLLECTED',
              note: null,
              anomaly: false,
            },
          ],
        })
      return new Response(JSON.stringify({ code: 'NOT_FOUND', message: 'nf', data: null }), {
        status: 404,
        headers: { 'Content-Type': 'application/json' },
      })
    })
    vi.stubGlobal('fetch', fetchFn)
    await mountPage(HomeView)
    await settle()
    expect(byTestId('omp-dashboard-field-stock_total_qty')?.textContent).toContain('155 件')
    const urls = fetchFn.mock.calls.map((c) => String(c[0]))
    expect(urls).toContain('http://api.test/api/omp/dashboard/fields')
    expect(urls).toContain('http://api.test/api/omp/dashboard/config')
    expect(urls).toContain('http://api.test/api/omp/dashboard/values')
  })
})
