import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig, resetMockResponsibilityState } from '@fleex/shared'
import BillsView from '../views/BillsView.vue'
import CustomerView from '../views/CustomerView.vue'
import EmployeesView from '../views/EmployeesView.vue'
import FreightSetupView from '../views/FreightSetupView.vue'
import LogisticsView from '../views/LogisticsView.vue'
import PricingView from '../views/PricingView.vue'
import ProductReviewView from '../views/ProductReviewView.vue'
import { mountPage, seedSession } from './helpers'

/** 深挖三十轮切片②：OMP 假成功锁藏不彻底 + P2 漏网 + 跨客户竞态 */

function ok<T>(data: T) {
  return { code: '0', message: 'ok', data }
}
function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}
const err500 = (message = '服务异常') => json({ code: 'INTERNAL', message, data: null }, 500)

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}
function isShown(el: HTMLElement): boolean {
  let node: HTMLElement | null = el
  while (node) {
    if (node.style?.display === 'none') return false
    node = node.parentElement
  }
  return true
}
const byId = (id: string) =>
  [...document.body.querySelectorAll<HTMLElement>(`[data-testid="${id}"]`)].find(isShown) ?? null
const mustId = (id: string) => {
  const el = byId(id)
  if (!el) throw new Error(`未找到 ${id}`)
  return el
}
async function waitShown(id: string): Promise<HTMLElement> {
  for (let i = 0; i < 50; i++) {
    const el = byId(id)
    if (el) return el
    await new Promise((r) => setTimeout(r, 100))
    await flushPromises()
  }
  return mustId(id)
}
const isDisabled = (el: HTMLElement) =>
  el.classList.contains('is-disabled') ||
  el.querySelector('.is-disabled') !== null ||
  (el as HTMLButtonElement).disabled === true ||
  el.querySelector('button')?.disabled === true ||
  el.querySelector('input')?.disabled === true

async function pickSelect(id: string, labelPart: string) {
  const host = mustId(id)
  const input = host.querySelector('input') as HTMLElement | null
  ;(input ?? host).click()
  await settle()
  const controls = input?.getAttribute('aria-controls')
  const scope = controls ? (document.getElementById(controls) ?? document.body) : document.body
  const item = [...scope.querySelectorAll<HTMLElement>('.el-select-dropdown__item')].find((el) =>
    el.textContent?.includes(labelPart),
  )
  if (!item) throw new Error(`下拉无 ${labelPart}`)
  item.click()
  await settle()
}
function deferred<T>() {
  let resolve!: (v: T) => void
  const promise = new Promise<T>((r) => (resolve = r))
  return { promise, resolve }
}

beforeEach(() => {
  resetMockResponsibilityState()
  seedSession({
    profile: {
      account: 'admin',
      displayName: '平台管理员',
      email: '',
      phone: '',
      roleName: '超级管理员',
      accountType: 'employee',
    } as never,
    permissions: ['OMP-4.1.7', 'OMP-4.1.2', 'OMP-4.2.2'],
  })
})
afterEach(() => {
  document.body.innerHTML = ''
  vi.unstubAllGlobals()
  resetApiConfig()
})

describe('深挖三十切片② OMP', () => {
  it('1 Pricing real：总报价方案/物流费已接通+写入口可用；费用项适用渠道走目录（深挖三十四轮同步）', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        if (url.includes('/api/omp/fee-items')) return json(ok([]))
        return json(ok([]))
      }),
    )
    const w = await mountPage(PricingView, { tab: 'plans' })
    await settle()
    expect(mustId('omp-pricing-plans-real-note').textContent).toContain('已接通服务端')
    expect(mustId('omp-pricing-plans-real-note').textContent).not.toContain('演示数据')
    expect(isDisabled(mustId('omp-pricing-plan-create'))).toBe(false)
    // real 列表为空（服务端下发），演示方案行不呈现
    expect(byId('omp-pricing-plan-row-edit-QS26112100')).toBeNull()
    mustId('omp-pricing-plan-create').click()
    await settle()
    expect(byId('omp-pricing-plan-dialog')).not.toBeNull()
    w.unmount()
    document.body.innerHTML = ''

    const f = await mountPage(PricingView, { tab: 'freight' })
    await settle()
    expect(mustId('omp-pricing-freight-real-note').textContent).toContain('已接通服务端')
    expect(byId('omp-pricing-freight-row-edit-fr-musetest-main')).toBeNull()
    f.unmount()
    document.body.innerHTML = ''

    const fees = await mountPage(PricingView, { tab: 'fees' })
    await settle()
    mustId('omp-pricing-fee-create').click()
    await settle()
    expect(mustId('omp-pricing-fee-channels-real-note').textContent).toContain('服务端渠道目录')
    expect(isDisabled(mustId('omp-pricing-fee-all-channels-checkbox'))).toBe(false)
    fees.unmount()
  })

  it('2 FreightSetup real：分区/模板编辑可用+note改正；燃油面失败不拖死分区/模板面（深挖三十四轮同步）', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        if (url.includes('/freight/fuel-rate-tables')) return err500('燃油面挂了')
        if (url.endsWith('/freight/zone-schemes'))
          return json(ok([{ id: 31, name: '真实分区方案', country: 'US' }]))
        if (url.endsWith('/freight/zone-schemes/31/rows'))
          return json(
            ok([
              {
                id: 1,
                zone: 'Z2',
                country: 'US',
                zipFrom: '90000',
                zipTo: '99999',
                matchType: 'RANGE',
                listValues: null,
              },
            ]),
          )
        if (url.endsWith('/freight/templates'))
          return json(ok([{ id: 41, name: '真实模板', unitSystem: 'KG', divisor: 5000 }]))
        if (url.endsWith('/freight/templates/41/bands'))
          return json(ok([{ id: 1, zone: 'Z2', endWeight: 1, price: 5 }]))
        if (url.endsWith('/freight/freights')) return json(ok([]))
        return json(ok([]))
      }),
    )
    const w = await mountPage(FreightSetupView, { tab: 'zones' })
    await settle()
    const note = mustId('omp-freight-setup-real-note').textContent ?? ''
    expect(note).toContain('保存均走服务端')
    expect(note).not.toContain('真实数据：')
    // 分面落数据：燃油失败明示，分区真实行仍在
    expect(mustId('omp-freight-setup-error').textContent).toContain('燃油')
    expect(document.body.textContent).toContain('真实分区方案')
    expect(isDisabled(mustId('omp-freight-setup-zone-row-add'))).toBe(false)
    expect(isDisabled(mustId('omp-freight-setup-zone-row-zone-0'))).toBe(false)
    expect(isDisabled(mustId('omp-freight-setup-zone-save'))).toBe(false)
    const del = byId('omp-freight-setup-zone-row-delete-0')
    if (del) expect(isDisabled(del)).toBe(false)
    w.unmount()
    document.body.innerHTML = ''

    const t = await mountPage(FreightSetupView, { tab: 'templates' })
    await settle()
    expect(document.body.textContent).toContain('真实模板')
    expect(isDisabled(mustId('omp-freight-setup-import'))).toBe(false)
    expect(isDisabled(mustId('omp-freight-setup-template-pipeline-trigger-mode-select'))).toBe(
      false,
    )
    t.unmount()
  })

  it('2 FreightSetup 附加费保存失败落弹窗内错误区（不被 modal 遮）', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
    const surcharge = {
      surcharge: {
        id: 7,
        freightId: 5,
        name: '偏远附加费',
        category: 'GENERAL',
        calcType: 'FIXED',
        amount: 3.5,
        ratePct: null,
        pctBase: null,
        conditionType: 'ALL',
        residentialAmount: null,
        commercialAmount: null,
        calcFuel: false,
        mutexGroup: null,
        mutexSeq: null,
        mutexMode: null,
        rateSource: null,
        rateTableId: null,
        discountFactor: null,
        minBillingWeight: null,
        sortOrder: 0,
        enabled: true,
      },
      windows: [],
      provinceRates: [],
    }
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        if (url.endsWith('/freight/freights'))
          return json(
            ok([
              {
                id: 5,
                name: 'USPS线',
                channelCode: 'USPS',
                method: 'BAND_TOTAL',
                unitSystem: 'KG',
                sourceTemplateId: null,
                sourceZoneSchemeId: null,
              },
            ]),
          )
        if (url.endsWith('/freights/5/surcharges')) return json(ok([surcharge]))
        if (url.endsWith('/freight/surcharges/7') && (init?.method ?? 'GET') === 'GET')
          return json(ok(surcharge))
        if (url.endsWith('/freight/surcharges/7')) return err500('保存被拒')
        return json(ok([]))
      }),
    )
    const w = await mountPage(FreightSetupView, { tab: 'surcharges' })
    await settle()
    mustId('omp-freight-setup-surcharge-row-edit-7').click()
    await settle()
    mustId('omp-freight-setup-surcharge-dialog-confirm').click()
    await settle()
    expect(mustId('omp-freight-setup-surcharge-dialog-error').textContent).toContain('保存被拒')
    expect(byId('omp-freight-setup-surcharge-dialog')).toBeTruthy()
    w.unmount()
  })

  it('3 Employees 停用预览改选转交目标后取消弹脏确认，取消确认留窗', async () => {
    const w = await mountPage(EmployeesView)
    await settle()
    mustId('omp-employees-row-disable-omp.ops').click()
    await settle()
    await pickSelect('omp-employees-disable-preview-target-select', '平台管理员（admin）')
    mustId('omp-employees-disable-preview-cancel').click()
    await settle()
    expect(byId('omp-employees-disable-preview-dirty-close-dialog')).toBeTruthy()
    expect(byId('omp-employees-disable-preview-dialog')).toBeTruthy()
    mustId('omp-employees-disable-preview-dirty-close-dialog-cancel').click()
    await settle()
    expect(byId('omp-employees-disable-preview-dialog')).toBeTruthy()
    mustId('omp-employees-disable-preview-cancel').click()
    await settle()
    mustId('omp-employees-disable-preview-dirty-close-dialog-confirm').click()
    await settle()
    expect(byId('omp-employees-disable-preview-dialog')).toBeNull()
    w.unmount()
  })

  it('3 Employees 预览竞态：关开另一员工后旧预览迟到不落入', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
    const employees = [
      {
        id: 9,
        account: 'staff01',
        name: '员工一',
        status: 'ENABLED',
        roleId: 3,
        wmsVisibleWarehouseIds: [],
        ompVisibleWarehouseIds: [],
        visibleCustomerIds: [],
        superiorEmployeeId: null,
        superiorAccount: null,
        superiorName: null,
        boundCustomerCount: 0,
        directSubordinateCount: 0,
        fallbackAdministrator: false,
      },
      {
        id: 12,
        account: 'ops01',
        name: '运营一',
        status: 'ENABLED',
        roleId: 4,
        wmsVisibleWarehouseIds: [],
        ompVisibleWarehouseIds: [],
        visibleCustomerIds: [],
        superiorEmployeeId: null,
        superiorAccount: null,
        superiorName: null,
        boundCustomerCount: 0,
        directSubordinateCount: 0,
        fallbackAdministrator: false,
      },
    ]
    const previewOf = (id: number, bound: number) => ({
      employeeId: id,
      account: id === 9 ? 'staff01' : 'ops01',
      name: id === 9 ? '员工一' : '运营一',
      status: 'ENABLED',
      alreadyDisabled: false,
      boundCustomerCount: bound,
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
    })
    const slow = deferred<Response>()
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        const u = new URL(url)
        if (u.pathname === '/api/omp/employees')
          return json(ok({ items: employees, total: 2, page: 0, size: 20 }))
        if (u.pathname === '/api/omp/employees/candidates') return json(ok(employees))
        if (u.pathname === '/api/omp/employees/responsibility-fallback')
          return json(ok({ employeeId: null, account: null, name: null }))
        if (u.pathname === '/api/omp/employees/9/disable-preview') return slow.promise
        if (u.pathname === '/api/omp/employees/12/disable-preview')
          return json(ok(previewOf(12, 7)))
        const detailMatch = u.pathname.match(/^\/api\/omp\/employees\/(\d+)$/)
        if (detailMatch) return json(ok(employees.find((e) => e.id === Number(detailMatch[1]))))
        return json(ok([]))
      }),
    )
    const w = await mountPage(EmployeesView)
    await settle()
    mustId('omp-employees-real-row-disable-9').click()
    await settle()
    document.body
      .querySelector<HTMLElement>('[data-testid="omp-employees-disable-preview-cancel"]')
      ?.click()
    await settle()
    await new Promise((r) => setTimeout(r, 400))
    await settle()
    mustId('omp-employees-real-row-disable-12').click()
    await settle()
    await new Promise((r) => setTimeout(r, 400))
    await settle()
    expect((await waitShown('omp-employees-disable-preview-dialog')).textContent).toContain(
      '绑定客户 7 个',
    )
    slow.resolve(json(ok(previewOf(9, 3))))
    await settle()
    expect(mustId('omp-employees-disable-preview-dialog').textContent).toContain('运营一')
    expect(mustId('omp-employees-disable-preview-dialog').textContent).toContain('绑定客户 7 个')
    expect(mustId('omp-employees-disable-preview-dialog').textContent).not.toContain(
      '绑定客户 3 个',
    )
    w.unmount()
  })

  it('4 Bills 切客户竞态：旧客户响应迟到不回写当前客户账单', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
    const customers = [
      { id: 11, code: 'C1', name: '客户一' },
      { id: 12, code: 'C2', name: '客户二' },
    ]
    const bill = (id: number, docNo: string, customerId: number) => ({
      id,
      docNo,
      customerId,
      warehouseId: 21,
      currency: 'USD',
      periodStart: '2026-12-01',
      periodEnd: '2026-12-10',
      totalAmount: 10,
      status: 'UNRECONCILED',
      writtenOffAmount: 0,
      createdAt: '2026-12-10T01:00:00Z',
    })
    const slow = deferred<Response>()
    let deferC1 = false
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        const u = new URL(url)
        if (u.pathname === '/api/omp/customers') return json(ok(customers))
        if (u.pathname === '/api/omp/bills') {
          const cid = u.searchParams.get('customerId')
          if (cid === '11' && deferC1) return slow.promise
          return json(
            ok([bill(cid === '11' ? 7 : 8, cid === '11' ? 'BL-C1' : 'BL-C2', Number(cid))]),
          )
        }
        return json(ok([]))
      }),
    )
    const w = await mountPage(BillsView)
    await settle()
    expect(document.body.textContent).toContain('BL-C1')
    // 切到 C2（快），再切回 C1（慢），再切 C2（快）：C1 迟到不得覆盖
    await pickSelect('omp-bill-customer-select', 'C2')
    expect(document.body.textContent).toContain('BL-C2')
    deferC1 = true
    await pickSelect('omp-bill-customer-select', 'C1')
    await pickSelect('omp-bill-customer-select', 'C2')
    expect(document.body.textContent).toContain('BL-C2')
    slow.resolve(json(ok([bill(7, 'BL-C1', 11)])))
    await settle()
    expect(mustId('omp-bill-table').textContent).toContain('BL-C2')
    expect(mustId('omp-bill-table').textContent).not.toContain('BL-C1')
    w.unmount()
  })

  it('4 Bills 生成 busy 防重复 + 成功后刷新失败明示已生成不诱发再生成', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
    let generateCalls = 0
    let failRefresh = false
    const gen = deferred<Response>()
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        const u = new URL(url)
        if (u.pathname === '/api/omp/customers')
          return json(ok([{ id: 11, code: 'C1', name: '客户一' }]))
        if (u.pathname === '/api/omp/bills/billable-documents')
          return json(
            ok([
              {
                id: 101,
                docNo: 'FD-1',
                customerId: 11,
                warehouseId: 21,
                totalAmount: 3,
                status: 'BILLED',
                businessDate: '2026-12-10',
                currency: 'USD',
                settlementAmount: 3,
              },
            ]),
          )
        if (u.pathname === '/api/omp/bills' && init?.method === 'POST') {
          generateCalls += 1
          return gen.promise
        }
        if (u.pathname === '/api/omp/bills') {
          if (failRefresh) return err500('刷新挂了')
          return json(ok([]))
        }
        void init
        return json(ok([]))
      }),
    )
    const w = await mountPage(BillsView)
    await settle()
    const checkbox = mustId('omp-bill-billable-table').querySelector<HTMLElement>(
      '.el-table__body .el-checkbox',
    )
    checkbox?.click()
    await settle()
    mustId('omp-bill-generate').click()
    await settle()
    expect(isDisabled(mustId('omp-bill-generate'))).toBe(true)
    mustId('omp-bill-generate').click()
    await settle()
    expect(generateCalls).toBe(1)
    failRefresh = true
    gen.resolve(
      json(
        ok({
          id: 9,
          docNo: 'BL-NEW',
          customerId: 11,
          warehouseId: 21,
          currency: 'USD',
          periodStart: '2026-12-01',
          periodEnd: '2026-12-10',
          totalAmount: 3,
          status: 'UNRECONCILED',
          writtenOffAmount: 0,
          createdAt: '2026-12-10T01:00:00Z',
        }),
      ),
    )
    await settle()
    expect(mustId('omp-bill-error').textContent).toContain('BL-NEW')
    expect(mustId('omp-bill-error').textContent).toContain('已生成')
    expect(mustId('omp-bill-error').textContent).toContain('刷新失败')
    expect(mustId('omp-bill-error').textContent).not.toContain('账单生成失败')
    w.unmount()
  })

  it('4 Bills 核销/详情失败落弹窗内错误区，详情打开清旧通用费用', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
    let detailFail = false
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        const u = new URL(url)
        if (u.pathname === '/api/omp/customers')
          return json(ok([{ id: 11, code: 'C1', name: '客户一' }]))
        if (u.pathname === '/api/omp/bills')
          return json(
            ok([
              {
                id: 8,
                docNo: 'BL-WO',
                customerId: 11,
                warehouseId: 21,
                currency: 'USD',
                periodStart: '2026-12-01',
                periodEnd: '2026-12-10',
                totalAmount: 30,
                status: 'RECONCILED',
                writtenOffAmount: 10,
                createdAt: '2026-12-10T01:00:00Z',
              },
            ]),
          )
        if (u.pathname === '/api/omp/bills/8/write-off') return err500('核销被拒')
        if (u.pathname === '/api/omp/bills/8/documents') {
          if (detailFail) return err500('详情挂了')
          return json(ok([{ docNo: 'FD-IN-1' }]))
        }
        if (u.pathname === '/api/omp/bills/8/generic-fee-records')
          return json(
            ok([
              {
                id: 51,
                docNo: 'GF-OLD',
                customerId: 11,
                amount: 1,
                currency: 'USD',
                businessDate: '2026-12-09',
                remark: '旧',
                status: 'BILLED',
              },
            ]),
          )
        void init
        return json(ok([]))
      }),
    )
    const w = await mountPage(BillsView)
    await settle()
    mustId('omp-bill-row-view-BL-WO').click()
    await settle()
    expect(mustId('omp-bill-dialog').textContent).toContain('GF-OLD')
    // 关详情再开且失败：旧 GF 不得残留，错误在弹窗内
    document.body
      .querySelector<HTMLElement>('[data-testid="omp-bill-dialog"] .el-dialog__headerbtn')
      ?.click()
    await settle()
    for (let i = 0; i < 30 && byId('omp-bill-dialog'); i++)
      await new Promise((r) => setTimeout(r, 100))
    await new Promise((r) => setTimeout(r, 600))
    await settle()
    detailFail = true
    mustId('omp-bill-row-view-BL-WO').click()
    await settle()
    await new Promise((r) => setTimeout(r, 400))
    await settle()
    // jsdom 下 el-dialog 关后重开 wrapper display 偶 stuck，断言 DOM 内文本（错误确在弹窗内）
    const detailErr = document.body.querySelector('[data-testid="omp-bill-detail-error"]')
    expect(detailErr?.textContent).toContain('详情挂了')
    expect(
      document.body.querySelector('[data-testid="omp-bill-dialog"]')?.textContent,
    ).not.toContain('GF-OLD')
    document.body
      .querySelector<HTMLElement>('[data-testid="omp-bill-dialog"] .el-dialog__headerbtn')
      ?.click()
    await settle()
    mustId('omp-bill-row-writeoff-BL-WO').click()
    await settle()
    const woHost = mustId('omp-bill-writeoff-amount-input')
    const input = (
      woHost.tagName === 'INPUT' ? woHost : woHost.querySelector('input')
    ) as HTMLInputElement
    input.value = '5'
    input.dispatchEvent(new Event('input', { bubbles: true }))
    await settle()
    mustId('omp-bill-writeoff-dialog-confirm').click()
    await settle()
    expect(mustId('omp-bill-writeoff-error').textContent).toContain('核销被拒')
    expect(byId('omp-bill-writeoff-dialog')).toBeTruthy()
    w.unmount()
  })

  it('5 Logistics 切客户/切仓竞态旧响应不回写；zone 保存/导入 busy 防重复', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
    const slowConfig = deferred<Response>()
    const slowZones = deferred<Response>()
    let defer = false
    let zoneSaveCalls = 0
    let zoneImportCalls = 0
    const zoneSave = deferred<Response>()
    const zoneImport = deferred<Response>()
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        const u = new URL(url)
        const method = init?.method ?? 'GET'
        if (u.pathname === '/api/omp/customers')
          return json(
            ok([
              { id: 11, code: 'C1', name: '客户一' },
              { id: 12, code: 'C2', name: '客户二' },
            ]),
          )
        if (u.pathname === '/api/omp/warehouses')
          return json(
            ok([
              { id: 21, code: 'W1', name: '仓一' },
              { id: 22, code: 'W2', name: '仓二' },
            ]),
          )
        if (u.pathname === '/api/omp/warehouse-routing/config') {
          const cid = u.searchParams.get('customerId')
          if (defer && cid === '11') return slowConfig.promise
          return json(
            ok({
              customerId: Number(cid),
              enabled: cid === '12',
              carrierCode: cid === '12' ? 'FEDEX' : 'UPS',
              priorityWarehouseIds: [],
            }),
          )
        }
        if (u.pathname === '/api/omp/warehouse-routing/zones' && method === 'GET') {
          const wid = u.searchParams.get('warehouseId')
          if (defer && wid === '21') return slowZones.promise
          return json(ok([{ zipFrom: wid === '22' ? '20000' : '10000', zipTo: '29999', zone: 3 }]))
        }
        if (u.pathname === '/api/omp/warehouse-routing/zones' && method === 'POST') {
          zoneSaveCalls += 1
          return zoneSave.promise
        }
        if (u.pathname === '/api/omp/warehouse-routing/zones/import') {
          zoneImportCalls += 1
          return zoneImport.promise
        }
        return json(ok([]))
      }),
    )
    const w = await mountPage(LogisticsView, { tab: 'routing' })
    await settle()
    await pickSelect('omp-routing-customer-select', '客户一')
    await pickSelect('omp-routing-zone-warehouse-select', '仓一')
    expect(mustId('omp-routing-zone-table').textContent).toContain('10000')
    defer = true
    await pickSelect('omp-routing-customer-select', '客户二')
    await pickSelect('omp-routing-zone-warehouse-select', '仓二')
    expect(mustId('omp-routing-zone-table').textContent).toContain('20000')
    // 切回一（慢）再切二（快），旧响应迟到
    await pickSelect('omp-routing-customer-select', '客户一')
    await pickSelect('omp-routing-zone-warehouse-select', '仓一')
    await pickSelect('omp-routing-customer-select', '客户二')
    await pickSelect('omp-routing-zone-warehouse-select', '仓二')
    slowConfig.resolve(
      json(ok({ customerId: 11, enabled: false, carrierCode: 'UPS', priorityWarehouseIds: [] })),
    )
    slowZones.resolve(json(ok([{ zipFrom: '10000', zipTo: '19999', zone: 2 }])))
    await settle()
    expect(mustId('omp-routing-carrier-select').textContent).toContain('FEDEX')
    expect(mustId('omp-routing-zone-table').textContent).toContain('20000')
    expect(mustId('omp-routing-zone-table').textContent).not.toContain('10000')
    // zone 行保存 busy
    const inputOf = (id: string) => {
      const host = mustId(id)
      return (host.tagName === 'INPUT' ? host : host.querySelector('input')) as HTMLInputElement
    }
    const zipFrom = inputOf('omp-routing-zone-zip-from-input')
    zipFrom.value = '30000'
    zipFrom.dispatchEvent(new Event('input', { bubbles: true }))
    const zipTo = inputOf('omp-routing-zone-zip-to-input')
    zipTo.value = '39999'
    zipTo.dispatchEvent(new Event('input', { bubbles: true }))
    await settle()
    mustId('omp-routing-zone-save').click()
    await settle()
    expect(isDisabled(mustId('omp-routing-zone-save'))).toBe(true)
    mustId('omp-routing-zone-save').click()
    await settle()
    expect(zoneSaveCalls).toBe(1)
    zoneSave.resolve(json(ok({ zipFrom: '30000', zipTo: '39999', zone: 2 })))
    await settle()
    // 整表导入 busy
    const importHost = mustId('omp-routing-zone-import-input')
    const importInput = (
      importHost.tagName === 'TEXTAREA' ? importHost : importHost.querySelector('textarea')
    ) as HTMLTextAreaElement
    importInput.value = '40000,49999,4'
    importInput.dispatchEvent(new Event('input', { bubbles: true }))
    await settle()
    mustId('omp-routing-zone-import').click()
    await settle()
    expect(isDisabled(mustId('omp-routing-zone-import'))).toBe(true)
    mustId('omp-routing-zone-import').click()
    await settle()
    expect(zoneImportCalls).toBe(1)
    zoneImport.resolve(json(ok({ imported: 1 })))
    await settle()
    w.unmount()
  })

  it('6 Customer real 可用仓库走服务端目录；目录失败禁用保存+明示', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
    let warehouseFail = false
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        const u = new URL(url)
        if (u.pathname === '/api/omp/customers')
          return json(ok({ items: [], total: 0, page: 0, size: 20 }))
        if (u.pathname === '/api/omp/warehouses') {
          if (warehouseFail) return err500('目录挂了')
          return json(ok([{ id: 99, code: 'REALWH', name: '真实服务端仓' }]))
        }
        return json(ok([]))
      }),
    )
    const w = await mountPage(CustomerView)
    await settle()
    mustId('omp-customer-create').click()
    await settle()
    mustId('omp-customer-warehouses-select').click()
    await settle()
    expect(document.body.textContent).toContain('真实服务端仓（REALWH）')
    expect(document.body.textContent).not.toContain('MUSETEST自营仓（MUSEZIYING）')
    w.unmount()
    document.body.innerHTML = ''

    warehouseFail = true
    const c = await mountPage(CustomerView)
    await settle()
    mustId('omp-customer-create').click()
    await settle()
    expect(mustId('omp-customer-warehouse-directory-error').textContent).toContain('目录挂了')
    expect(isDisabled(mustId('omp-customer-dialog-confirm'))).toBe(true)
    expect(isDisabled(mustId('omp-customer-warehouses-select'))).toBe(true)
    c.unmount()
  })

  it('7 ProductReview real 客户名走目录映射；目录失败回落 code+明示不显演示名', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
    let customerFail = false
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        const u = new URL(url)
        if (u.pathname === '/api/omp/products')
          return json(
            ok([
              {
                id: 5,
                sku: 'SKU-REAL-1',
                name: '真实产品',
                customerId: 11,
                status: 'PENDING_REVIEW',
                lengthCm: 10,
                widthCm: 10,
                heightCm: 10,
                weightKg: 1,
              },
            ]),
          )
        if (u.pathname === '/api/omp/customers') {
          if (customerFail) return err500('客户目录挂了')
          return json(ok([{ id: 11, code: '5PAE001', name: '服务端客户名' }]))
        }
        return json(ok([]))
      }),
    )
    const w = await mountPage(ProductReviewView)
    await settle()
    expect(mustId('omp-product-review-table').textContent).toContain('服务端客户名')
    expect(mustId('omp-product-review-table').textContent).not.toContain('MUSETEST客户')
    w.unmount()
    document.body.innerHTML = ''

    customerFail = true
    const c = await mountPage(ProductReviewView)
    await settle()
    expect(mustId('omp-product-review-table').textContent).toContain('SKU-REAL-1')
    expect(mustId('omp-product-review-table').textContent).toContain('11')
    expect(mustId('omp-product-review-table').textContent).not.toContain('MUSETEST客户')
    expect(mustId('omp-product-review-load-error').textContent).toContain('客户目录')
    c.unmount()
  })
})
