/* eslint-disable vue/one-component-per-file -- 测试内多组件装配 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h, nextTick, type Component } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { RouterView, createMemoryHistory, createRouter, type Router } from 'vue-router'
import ElementPlus from 'element-plus'
import { configureApi, resetApiConfig } from '@fleex/shared'
import { elementPlusOptions } from '../element-plus'
import EmployeesView from '../views/EmployeesView.vue'
import PricingView from '../views/PricingView.vue'
import { seedSession } from './helpers'

/**
 * 深挖二十四轮子包 A：OMP 仓租表内联编辑器脏守卫（快照归一/归属硬拦截/
 * 查询切换确认）、员工 real 详情面板（数据范围+上级）脏守卫与交叉保存
 * 保留、同文件四弹窗关闭路（X/取消经 useDirtyDialogClose）。
 * 仿 deep-sweep22-dirty 的 mountWithRouter/expectLeaveBlocked 范式；
 * 仓租 mock 夹具同 billing-settings，员工范围夹具同 employees-real-api。
 */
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
function byTestId(id: string): HTMLElement {
  const all = [...document.body.querySelectorAll<HTMLElement>(`[data-testid="${id}"]`)]
  const el = all.find(isShown) ?? all[0]
  if (!el) throw new Error(`未找到元素：${id}`)
  return el
}
function maybeShownTestId(id: string): HTMLElement | null {
  return (
    [...document.body.querySelectorAll<HTMLElement>(`[data-testid="${id}"]`)].find(isShown) ?? null
  )
}
function setInput(testId: string, value: string) {
  const host = byTestId(testId)
  const input = (host.tagName === 'INPUT' ? host : host.querySelector('input')) as HTMLInputElement
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
}
function inputValue(testId: string): string {
  const host = byTestId(testId)
  const input = (host.tagName === 'INPUT' ? host : host.querySelector('input')) as HTMLInputElement
  return input.value
}
let lastSelectTestId = ''
async function chooseSelectOption(testId: string, label: string) {
  const findItem = () =>
    [...document.body.querySelectorAll<HTMLElement>('.el-select-dropdown__item')]
      .filter(isShown)
      .find((el) => el.textContent?.trim() === label || el.textContent?.includes(label))
  // 多选下拉选后不收起：同一 select 下拉已展开时不再点（点了反而收起）；
  // 展开须点内部 wrapper，点根元素不触发（jsdom 实测）
  if (!(lastSelectTestId === testId && findItem())) {
    const host = byTestId(testId)
    ;(host.querySelector<HTMLElement>('.el-select__wrapper') ?? host).click()
    await settle()
  }
  lastSelectTestId = testId
  const item = findItem()
  if (!item) throw new Error(`未找到下拉选项：${label}`)
  item.click()
  await settle()
}
async function mountWithRouter(component: Component, props: Record<string, unknown> = {}) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', component: defineComponent({ render: () => h(component, props) }) },
      { path: '/other', component: defineComponent({ render: () => h('div', 'other') }) },
    ],
  })
  mount(defineComponent({ render: () => h(RouterView) }), {
    global: { plugins: [[ElementPlus, elementPlusOptions], router] },
    attachTo: document.body,
  })
  await router.push('/')
  await router.isReady()
  await settle()
  await new Promise((resolve) => setTimeout(resolve, 350))
  await settle()
  return router
}
async function expectLeaveOkAndBack(router: Router) {
  await router.push('/other')
  expect(router.currentRoute.value.path).toBe('/other')
  await router.push('/')
  await settle()
  await new Promise((resolve) => setTimeout(resolve, 350))
  await settle()
  expect(router.currentRoute.value.path).toBe('/')
}
async function expectLeaveBlocked(router: Router, dialogTestId: string) {
  const nav = router.push('/other').catch(() => undefined)
  await settle()
  expect(maybeShownTestId(dialogTestId)).toBeTruthy()
  expect(router.currentRoute.value.path).toBe('/')
  byTestId(`${dialogTestId}-cancel`).click()
  await nav
  await settle()
  expect(router.currentRoute.value.path).toBe('/')
}
function dialogCloseButton(dialogTestId: string): HTMLElement {
  const btn = byTestId(dialogTestId).querySelector<HTMLElement>('.el-dialog__headerbtn')
  if (!btn) throw new Error(`弹窗无关闭按钮：${dialogTestId}`)
  return btn
}

beforeEach(() => {
  resetApiConfig()
  seedSession({
    profile: {
      account: 'admin',
      displayName: '管理员',
      email: '',
      phone: '',
      roleName: '管理员',
      accountType: 'employee',
    },
    permissions: ['OMP-4.1.2', 'OMP-4.2.2'],
  })
})
afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('深挖二十四轮·仓租表脏守卫（mock）', { timeout: 30000 }, () => {
  it('未改离开不拦；编辑致脏拦；改回原值干净', async () => {
    const router = await mountWithRouter(PricingView, { tab: 'rent' })
    await expectLeaveOkAndBack(router)

    setInput('omp-pricing-rent-min-volume-input', '0.5')
    await settle()
    await expectLeaveBlocked(router, 'omp-pricing-rent-dirty-leave-dialog')

    setInput('omp-pricing-rent-min-volume-input', '')
    await settle()
    await expectLeaveOkAndBack(router)
  })

  it('查询回填后干净；1.500000≡1.5 与空串≡缺月不假脏；保存后不拦', async () => {
    const router = await mountWithRouter(PricingView, { tab: 'rent' })
    byTestId('omp-pricing-rent-query').click()
    await settle()
    expect(inputValue('omp-pricing-rent-tier-month-0-1')).toBe('1.500000')
    // 十进制等值改写不致脏：离开不拦（回页后重查）
    setInput('omp-pricing-rent-tier-month-0-1', '1.5')
    await settle()
    await expectLeaveOkAndBack(router)

    // 箱表缺 11/12 月：空串填缺月、0.800000 改写 0.8 均不致脏
    await chooseSelectOption('omp-pricing-rent-type-select', '箱库存')
    byTestId('omp-pricing-rent-query').click()
    await settle()
    expect(inputValue('omp-pricing-rent-tier-month-0-11')).toBe('')
    setInput('omp-pricing-rent-tier-month-0-11', '')
    setInput('omp-pricing-rent-tier-month-0-1', '0.8')
    await settle()
    await expectLeaveOkAndBack(router)

    // 编辑后保存：保存成功即干净，离开不拦
    byTestId('omp-pricing-rent-query').click()
    await settle()
    setInput('omp-pricing-rent-tier-month-0-1', '1.6')
    await settle()
    byTestId('omp-pricing-rent-save').click()
    await settle()
    expect(document.body.textContent).toContain('仓租表已保存')
    await router.push('/other')
    expect(router.currentRoute.value.path).toBe('/other')
  })

  it('脏时查询弹 switch 确认：取消保留编辑，确认丢弃回填', async () => {
    await mountWithRouter(PricingView, { tab: 'rent' })
    byTestId('omp-pricing-rent-query').click()
    await settle()
    setInput('omp-pricing-rent-tier-month-0-1', '9.9')
    await settle()

    byTestId('omp-pricing-rent-query').click()
    await settle()
    expect(maybeShownTestId('omp-pricing-rent-switch-dirty-dialog')).toBeTruthy()
    byTestId('omp-pricing-rent-switch-dirty-dialog-cancel').click()
    await settle()
    expect(inputValue('omp-pricing-rent-tier-month-0-1')).toBe('9.9')

    byTestId('omp-pricing-rent-query').click()
    await settle()
    byTestId('omp-pricing-rent-switch-dirty-dialog-confirm').click()
    await settle()
    expect(inputValue('omp-pricing-rent-tier-month-0-1')).toBe('1.500000')
  })

  it('改类型/方案后保存硬拦截：明示归属且不整表误写', async () => {
    await mountWithRouter(PricingView, { tab: 'rent' })
    byTestId('omp-pricing-rent-query').click()
    await settle()

    // 产品表内容改选箱库存直接保存 → 硬拦截，箱表原值未被覆盖
    await chooseSelectOption('omp-pricing-rent-type-select', '箱库存')
    byTestId('omp-pricing-rent-save').click()
    await settle()
    expect(byTestId('omp-pricing-rent-error').textContent).toContain('编辑内容属于')
    expect(byTestId('omp-pricing-rent-error').textContent).toContain('产品库存')
    byTestId('omp-pricing-rent-query').click()
    await settle()
    expect(inputValue('omp-pricing-rent-min-volume-input')).toBe('0.500000')
    expect(maybeShownTestId('omp-pricing-rent-tier-month-1-1')).toBeNull()

    // 箱表内容改选其他方案直接保存 → 同样硬拦截
    await chooseSelectOption('omp-pricing-rent-plan-select', 'QS26112400')
    byTestId('omp-pricing-rent-save').click()
    await settle()
    expect(byTestId('omp-pricing-rent-error').textContent).toContain('编辑内容属于')
    expect(byTestId('omp-pricing-rent-error').textContent).toContain('plan-qs26112100')
  })
})

// --- 员工 real 夹具（同 employees-real-api 形状，补 superior/预览拦截） -------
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
function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}
const ok = <T>(data: T) => ({ code: '0', message: 'ok', data })

function stubEmployeesFetch() {
  const store = new Map<number, EmployeeSeed>(
    [
      seedDefaults({
        id: 9,
        account: 'staff01',
        name: '员工一',
        roleId: 3,
        wmsVisibleWarehouseIds: [21],
        ompVisibleWarehouseIds: [21, 22],
        visibleCustomerIds: [11],
      }),
      seedDefaults({
        id: 12,
        account: 'ops01',
        name: '运营一',
        roleId: 4,
        wmsVisibleWarehouseIds: [22],
      }),
      seedDefaults({ id: 13, account: 'boss01', name: '主管一', roleId: 4 }),
    ].map((e) => [e.id, e]),
  )
  const calls: { url: string; method: string; body: Record<string, unknown> | null }[] = []
  const failDetailIds = new Set<number>()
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
      const items = [...store.values()].sort((a, b) => a.id - b.id)
      return jsonResponse(ok({ items, total: items.length, page: 0, size: 20 }))
    }
    if (url.pathname === '/api/omp/employees/candidates') {
      return jsonResponse(ok([...store.values()].sort((a, b) => a.id - b.id)))
    }
    if (url.pathname === '/api/omp/employees/responsibility-fallback') {
      return jsonResponse(ok({ employeeId: null, account: null, name: null }))
    }
    if (url.pathname === '/api/omp/responsibility-vacuum-todos') return jsonResponse(ok([]))
    const scopeMatch = url.pathname.match(/^\/api\/omp\/employees\/(\d+)\/data-scope$/)
    if (scopeMatch) {
      const record = store.get(Number(scopeMatch[1])) as EmployeeSeed
      for (const key of [
        'wmsVisibleWarehouseIds',
        'ompVisibleWarehouseIds',
        'visibleCustomerIds',
      ] as const) {
        if (Array.isArray(body?.[key])) record[key] = body[key] as number[]
      }
      return jsonResponse(ok({ ...record }))
    }
    const superiorMatch = url.pathname.match(/^\/api\/omp\/employees\/(\d+)\/superior$/)
    if (superiorMatch) {
      const record = store.get(Number(superiorMatch[1])) as EmployeeSeed
      const superiorId = (body?.superiorEmployeeId as number | null) ?? null
      const superior = superiorId === null ? undefined : store.get(superiorId)
      record.superiorEmployeeId = superiorId
      record.superiorAccount = superior?.account ?? null
      record.superiorName = superior?.name ?? null
      return jsonResponse(ok({ ...record }))
    }
    const previewMatch = url.pathname.match(/^\/api\/omp\/employees\/(\d+)\/disable-preview$/)
    if (previewMatch) {
      const record = store.get(Number(previewMatch[1])) as EmployeeSeed
      const successor = store.get(12) as EmployeeSeed
      return jsonResponse(
        ok({
          employeeId: record.id,
          account: record.account,
          name: record.name,
          status: record.status,
          alreadyDisabled: false,
          boundCustomerCount: 1,
          inFlightDocumentCount: 0,
          directSubordinateCount: 0,
          fallbackAdministrator: false,
          fallbackAdministratorId: null,
          transferTarget: {
            employeeId: successor.id,
            account: successor.account,
            name: successor.name,
            explanation: '兜底管理员',
          },
          transferCustomers: [],
          interceptions: [
            { dimension: 'WMS_WAREHOUSE', objectId: 21, message: '自营仓唯一可见人' },
          ],
          blockers: [],
          warnings: [],
          canDisable: false,
        }),
      )
    }
    const detailMatch = url.pathname.match(/^\/api\/omp\/employees\/(\d+)$/)
    if (detailMatch && method === 'GET') {
      const id = Number(detailMatch[1])
      if (failDetailIds.has(id)) {
        return jsonResponse({ code: 'INTERNAL', message: '详情加载爆炸', data: null }, 500)
      }
      return jsonResponse(ok({ ...store.get(id) }))
    }
    throw new Error(`未预期的请求: ${method} ${raw}`)
  })
  vi.stubGlobal('fetch', fetchMock)
  return { calls, failDetailIds }
}

describe('深挖二十四轮·员工详情面板脏守卫（real）', { timeout: 30000 }, () => {
  beforeEach(() => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
  })

  it('范围改后切员工弹 switch：取消保留、确认切换；干净切换不弹', async () => {
    stubEmployeesFetch()
    await mountWithRouter(EmployeesView)
    byTestId('omp-employees-real-row-detail-9').click()
    await settle()
    expect(byTestId('omp-employees-real-detail').textContent).toContain('staff01')

    // WMS 可见仓加欧洲仓致脏
    await chooseSelectOption('omp-employees-real-wms-warehouses-select', '欧洲仓（MUSEEU01）')
    byTestId('omp-employees-real-row-detail-12').click()
    await settle()
    expect(maybeShownTestId('omp-employees-scope-switch-dirty-dialog')).toBeTruthy()
    byTestId('omp-employees-scope-switch-dirty-dialog-cancel').click()
    await settle()
    expect(byTestId('omp-employees-real-detail').textContent).toContain('staff01')
    expect(byTestId('omp-employees-real-wms-warehouses-select').textContent).toContain('欧洲仓')

    byTestId('omp-employees-real-row-detail-12').click()
    await settle()
    byTestId('omp-employees-scope-switch-dirty-dialog-confirm').click()
    await settle()
    expect(byTestId('omp-employees-real-detail').textContent).toContain('ops01')

    // 干净切换不弹确认
    byTestId('omp-employees-real-row-detail-9').click()
    await settle()
    expect(maybeShownTestId('omp-employees-scope-switch-dirty-dialog')).toBeNull()
    expect(byTestId('omp-employees-real-detail').textContent).toContain('staff01')
  })

  it('同集重排不脏；上级改动致脏路由离开拦', async () => {
    const router = await (async () => {
      stubEmployeesFetch()
      return mountWithRouter(EmployeesView)
    })()
    byTestId('omp-employees-real-row-detail-9').click()
    await settle()
    // OMP 可见仓 [21,22] 摘自营仓再加回 → [22,21] 同集不脏，切换不弹
    await chooseSelectOption('omp-employees-real-omp-warehouses-select', '自营仓（MUSEZIYING）')
    await chooseSelectOption('omp-employees-real-omp-warehouses-select', '自营仓（MUSEZIYING）')
    byTestId('omp-employees-real-row-detail-12').click()
    await settle()
    expect(maybeShownTestId('omp-employees-scope-switch-dirty-dialog')).toBeNull()
    expect(byTestId('omp-employees-real-detail').textContent).toContain('ops01')

    byTestId('omp-employees-real-row-detail-9').click()
    await settle()
    await chooseSelectOption('omp-employees-real-superior-select', '运营一（ops01）')
    await expectLeaveBlocked(router, 'omp-employees-dirty-leave-dialog')
  })

  it('保存上级保留范围修改；保存范围保留上级修改', async () => {
    const { calls } = stubEmployeesFetch()
    await mountWithRouter(EmployeesView)
    byTestId('omp-employees-real-row-detail-9').click()
    await settle()
    await chooseSelectOption('omp-employees-real-wms-warehouses-select', '欧洲仓（MUSEEU01）')
    await chooseSelectOption('omp-employees-real-superior-select', '运营一（ops01）')
    byTestId('omp-employees-real-superior-save').click()
    await settle()
    // 上级已保存，范围编辑态保留（未被回读覆盖）
    expect(byTestId('omp-employees-real-wms-warehouses-select').textContent).toContain('欧洲仓')
    byTestId('omp-employees-real-scope-save').click()
    await settle()
    const scopePost = calls.filter((c) => c.url.includes('/data-scope')).at(-1)
    expect(scopePost?.body?.wmsVisibleWarehouseIds).toEqual([21, 22])

    // 反向：改上级未保存（ops01→boss01）时保存范围，上级选择保留不被回读冲掉
    await chooseSelectOption('omp-employees-real-superior-select', '主管一（boss01）')
    byTestId('omp-employees-real-scope-save').click()
    await settle()
    expect(byTestId('omp-employees-real-superior-select').textContent).toContain('主管一')
  })

  it('切换加载失败保留旧详情与编辑态，只报错', async () => {
    const { failDetailIds } = stubEmployeesFetch()
    await mountWithRouter(EmployeesView)
    byTestId('omp-employees-real-row-detail-9').click()
    await settle()
    failDetailIds.add(12)
    byTestId('omp-employees-real-row-detail-12').click()
    await settle()
    expect(byTestId('omp-employees-real-error').textContent).toContain('详情加载爆炸')
    expect(byTestId('omp-employees-real-detail').textContent).toContain('staff01')
  })

  it('去扩数据范围：脏时先确认切换，取消预览保持开，确认才关预览切换', async () => {
    stubEmployeesFetch()
    await mountWithRouter(EmployeesView)
    byTestId('omp-employees-real-row-detail-9').click()
    await settle()
    await chooseSelectOption('omp-employees-real-wms-warehouses-select', '欧洲仓（MUSEEU01）')
    byTestId('omp-employees-real-status-toggle').click()
    await settle()
    expect(isShown(byTestId('omp-employees-disable-preview-dialog'))).toBe(true)

    byTestId('omp-employees-disable-preview-expand-scope').click()
    await settle()
    expect(maybeShownTestId('omp-employees-scope-switch-dirty-dialog')).toBeTruthy()
    byTestId('omp-employees-scope-switch-dirty-dialog-cancel').click()
    await settle()
    expect(isShown(byTestId('omp-employees-disable-preview-dialog'))).toBe(true)
    expect(byTestId('omp-employees-real-detail').textContent).toContain('staff01')

    byTestId('omp-employees-disable-preview-expand-scope').click()
    await settle()
    byTestId('omp-employees-scope-switch-dirty-dialog-confirm').click()
    await settle()
    expect(isShown(byTestId('omp-employees-disable-preview-dialog'))).toBe(false)
    expect(byTestId('omp-employees-real-detail').textContent).toContain('ops01')
  })
})

describe('深挖二十四轮·弹窗关闭路', { timeout: 30000 }, () => {
  // 注：jsdom 过渡桩不触发 afterLeave，弹窗关闭后 modelValue 不回写，
  // 同挂载内关后重开不成立（真浏览器过渡完成即回写）；干净/脏分开挂载测
  it('费用项弹窗：干净 X 直接关不弹确认', async () => {
    await mountWithRouter(PricingView, { tab: 'fees' })
    byTestId('omp-pricing-fee-create').click()
    await settle()
    expect(isShown(byTestId('omp-pricing-fee-dialog'))).toBe(true)
    dialogCloseButton('omp-pricing-fee-dialog').click()
    await settle()
    expect(isShown(byTestId('omp-pricing-fee-dialog'))).toBe(false)
    expect(maybeShownTestId('omp-pricing-fee-dirty-close-dialog')).toBeNull()
  })

  it('费用项弹窗：脏 X/取消弹关闭确认，取消仍开值保留，确认关闭', async () => {
    await mountWithRouter(PricingView, { tab: 'fees' })
    byTestId('omp-pricing-fee-create').click()
    await settle()
    setInput('omp-pricing-fee-name-input', '脏费用项')
    await settle()
    dialogCloseButton('omp-pricing-fee-dialog').click()
    await settle()
    expect(maybeShownTestId('omp-pricing-fee-dirty-close-dialog')).toBeTruthy()
    byTestId('omp-pricing-fee-dirty-close-dialog-cancel').click()
    await settle()
    expect(isShown(byTestId('omp-pricing-fee-dialog'))).toBe(true)
    expect(inputValue('omp-pricing-fee-name-input')).toBe('脏费用项')

    // 取消按钮同路
    byTestId('omp-pricing-fee-dialog-cancel').click()
    await settle()
    expect(maybeShownTestId('omp-pricing-fee-dirty-close-dialog')).toBeTruthy()
    byTestId('omp-pricing-fee-dirty-close-dialog-confirm').click()
    await settle()
    expect(isShown(byTestId('omp-pricing-fee-dialog'))).toBe(false)
  })

  it('员工 mock 编辑弹窗：干净 X 直接关不弹确认', async () => {
    await mountWithRouter(EmployeesView)
    byTestId('omp-employees-create').click()
    await settle()
    expect(isShown(byTestId('omp-employees-dialog'))).toBe(true)
    dialogCloseButton('omp-employees-dialog').click()
    await settle()
    expect(isShown(byTestId('omp-employees-dialog'))).toBe(false)
    expect(maybeShownTestId('omp-employees-dirty-close-dialog')).toBeNull()
  })

  it('员工 mock 编辑弹窗：脏 X/取消弹关闭确认，取消仍开值保留，确认关闭', async () => {
    await mountWithRouter(EmployeesView)
    byTestId('omp-employees-create').click()
    await settle()
    setInput('omp-employees-name-input', '脏员工')
    await settle()
    dialogCloseButton('omp-employees-dialog').click()
    await settle()
    expect(maybeShownTestId('omp-employees-dirty-close-dialog')).toBeTruthy()
    byTestId('omp-employees-dirty-close-dialog-cancel').click()
    await settle()
    expect(isShown(byTestId('omp-employees-dialog'))).toBe(true)
    expect(inputValue('omp-employees-name-input')).toBe('脏员工')

    byTestId('omp-employees-dialog-cancel').click()
    await settle()
    expect(maybeShownTestId('omp-employees-dirty-close-dialog')).toBeTruthy()
    byTestId('omp-employees-dirty-close-dialog-confirm').click()
    await settle()
    expect(isShown(byTestId('omp-employees-dialog'))).toBe(false)
  })
})
