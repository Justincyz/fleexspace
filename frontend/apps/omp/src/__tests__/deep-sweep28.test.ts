import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import DashboardBoard from '../components/DashboardBoard.vue'
import AnnouncementsView from '../views/AnnouncementsView.vue'
import BalanceFlowsView from '../views/BalanceFlowsView.vue'
import CustomerView from '../views/CustomerView.vue'
import FeeDocumentsView from '../views/FeeDocumentsView.vue'
import FreightSetupView from '../views/FreightSetupView.vue'
import GlobalOrdersView from '../views/GlobalOrdersView.vue'
import HomeView from '../views/HomeView.vue'
import LogisticsView from '../views/LogisticsView.vue'
import PdaDevicesView from '../views/PdaDevicesView.vue'
import PricingView from '../views/PricingView.vue'
import RechargeAuditView from '../views/RechargeAuditView.vue'
import RolesView from '../views/RolesView.vue'
import WarehouseView from '../views/WarehouseView.vue'
import { mountPage, seedSession } from './helpers'

/** 深挖二十八轮 OMP 切片：回读失败禁保存 / real 未接通明示禁用 / 页签同步 / 目录错误独立区 */

function ok<T>(data: T) {
  return { code: '0', message: 'ok', data }
}
function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}
const err500 = () => json({ code: 'INTERNAL', message: '服务异常', data: null }, 500)

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}
const byId = (id: string) => document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
const mustId = (id: string) => {
  const el = byId(id)
  if (!el) throw new Error(`未找到 ${id}`)
  return el
}
const isDisabled = (el: HTMLElement) =>
  el.classList.contains('is-disabled') ||
  el.querySelector('.is-disabled') !== null ||
  (el as HTMLButtonElement).disabled === true ||
  el.querySelector('button')?.disabled === true ||
  el.querySelector('input')?.disabled === true

async function setInput(id: string, value: string) {
  const host = mustId(id)
  const input = (host.tagName === 'INPUT' ? host : host.querySelector('input')) as HTMLInputElement
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  await settle()
}
async function pickSelect(id: string, labelPart: string) {
  mustId(id).click()
  await settle()
  const item = [...document.body.querySelectorAll<HTMLElement>('.el-select-dropdown__item')].find(
    (el) => el.textContent?.includes(labelPart),
  )
  if (!item) throw new Error(`下拉无 ${labelPart}`)
  item.click()
  await settle()
}

beforeEach(() => {
  seedSession({ profile: { account: 'omp-admin' } as never })
})
afterEach(() => {
  document.body.innerHTML = ''
  vi.unstubAllGlobals()
  vi.useRealTimers()
  resetApiConfig()
})

describe('深挖二十八 OMP', () => {
  it('1 角色详情回读失败：保存禁用+明示，未回读计数显 — 不显 0', async () => {
    const calls: string[] = []
    configureApi({ mode: 'real' })
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push(`${init?.method ?? 'GET'} ${url}`)
        if (url.endsWith('/api/omp/roles')) return json(ok([{ id: 3, name: '角色甲' }]))
        return err500()
      }),
    )
    const wrapper = await mountPage(RolesView)
    await settle()
    expect(mustId('omp-roles-error').textContent).toContain('回读失败')
    expect(mustId('omp-roles-detail-unloaded').textContent).toContain('保存已禁用')
    expect(wrapper.text()).toContain('—')
    expect(wrapper.text()).not.toContain('OMP 0 · WMS 0')
    expect(isDisabled(mustId('omp-roles-save'))).toBe(true)
    mustId('omp-roles-save').click()
    await settle()
    expect(calls.some((c) => c.startsWith('POST'))).toBe(false)
    wrapper.unmount()
  })

  it('1 角色详情回读竞态：迟到响应不覆盖当前选中角色', async () => {
    configureApi({ mode: 'real' })
    const pending = new Map<string, (r: Response) => void>()
    let defer = false
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        if (url.endsWith('/api/omp/roles'))
          return json(
            ok([
              { id: 3, name: '角色甲' },
              { id: 4, name: '角色乙' },
            ]),
          )
        const id = url.split('/').pop() ?? ''
        const data =
          id === '3'
            ? { id: 3, name: '角色甲', ompPermissions: ['OMP-1'], wmsPermissions: [] }
            : { id: 4, name: '角色乙', ompPermissions: ['OMP-1', 'OMP-2'], wmsPermissions: [] }
        if (defer)
          return new Promise<Response>((resolve) => pending.set(id, () => resolve(json(ok(data)))))
        return json(ok(data))
      }),
    )
    const wrapper = await mountPage(RolesView)
    await settle()
    expect(wrapper.text()).toContain('OMP 1 · WMS 0')
    defer = true
    const rows = [...document.body.querySelectorAll<HTMLElement>('.el-table__row')]
    rows.find((r) => r.textContent?.includes('角色乙'))?.click()
    await settle()
    rows.find((r) => r.textContent?.includes('角色甲'))?.click()
    await settle()
    pending.get('4')?.(json(ok({})))
    await settle()
    // 乙的迟到响应不得把甲的计数/勾选覆盖成乙的
    expect(wrapper.text()).toContain('角色甲 · 权限勾选')
    expect(wrapper.text()).not.toContain('OMP 2 · WMS 0')
    pending.get('3')?.(json(ok({})))
    await settle()
    expect(wrapper.text()).toContain('OMP 1 · WMS 0')
    wrapper.unmount()
  })

  it('2 看板加载失败：自定义入口禁用', async () => {
    const wrapper = await mountPage(DashboardBoard, {
      prefix: 'omp',
      scopeLabel: '全租户',
      ownerKey: 'TENANT',
      fetchFields: () => Promise.reject(new Error('目录失败')),
      fetchConfig: () => Promise.reject(new Error('目录失败')),
      saveConfig: vi.fn(async () => ({
        end: 'OMP',
        ownerKey: 'TENANT',
        customized: true,
        items: [],
      })),
      fetchValues: () => Promise.reject(new Error('目录失败')),
    })
    await settle()
    expect(mustId('omp-dashboard-error')).toBeTruthy()
    expect(isDisabled(mustId('omp-dashboard-customize-open'))).toBe(true)
    mustId('omp-dashboard-customize-open').click()
    await settle()
    expect(byId('omp-dashboard-customize-dialog')).toBeNull()
    wrapper.unmount()
  })

  it('3 计费设置加载失败禁用保存；方案列表失败落错误区', async () => {
    configureApi({ mode: 'real' })
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push(`${init?.method ?? 'GET'} ${url}`)
        if (url.includes('/api/omp/fee-items')) return json(ok([]))
        return err500()
      }),
    )
    const wrapper = await mountPage(PricingView, { tab: 'settings' })
    await settle()
    expect(mustId('omp-pricing-settings-error').textContent).toContain('计费设置加载失败')
    expect(isDisabled(mustId('omp-pricing-settings-save'))).toBe(true)
    mustId('omp-pricing-settings-save').click()
    await settle()
    expect(calls.some((c) => c.includes('pre-charge'))).toBe(false)
    expect(document.body.textContent).toContain('方案列表加载失败')
    wrapper.unmount()
  })

  it('3 方案有效状态按真实日期（系统时间 2027 年时 2026 方案已过期）', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    vi.setSystemTime(new Date('2027-06-01T10:00:00'))
    const wrapper = await mountPage(PricingView)
    await settle()
    const row = [...document.body.querySelectorAll('.el-table__row')].find((r) =>
      r.textContent?.includes('QS26112100'),
    )
    expect(row?.textContent).toContain('已过期')
    wrapper.unmount()
  })

  it('4 选仓配置非404失败：清空表单+禁用保存；物流商/渠道 real 已接通可用（深挖三十四轮同步）', async () => {
    configureApi({ mode: 'real' })
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        if (url.includes('/api/omp/customers'))
          return json(
            ok([
              { id: 11, code: 'C1', name: '客户一' },
              { id: 12, code: 'C2', name: '客户二' },
            ]),
          )
        if (url.includes('/api/omp/warehouses'))
          return json(ok([{ id: 21, code: 'W1', name: '仓一' }]))
        if (url.includes('/warehouse-routing/config')) {
          if (url.includes('customerId=12')) return err500()
          return json(
            ok({ customerId: 11, enabled: true, carrierCode: 'UPS', priorityWarehouseIds: [21] }),
          )
        }
        if (url.includes('/warehouse-routing/zones')) return json(ok([]))
        if (url.includes('/api/omp/logistics/carriers'))
          return json(ok([{ id: 1, code: 'JDT', name: '鲸达通', kind: 'CUSTOM', enabled: true }]))
        if (url.includes('/api/omp/logistics/channels'))
          return json(
            ok([
              {
                id: 2,
                code: 'ch1',
                name: '渠道1',
                carrierCode: 'JDT',
                kind: 'CARRIER',
                warehouseCodes: ['W1'],
                freightId: null,
                enabled: true,
              },
            ]),
          )
        return json(ok([]))
      }),
    )
    const wrapper = await mountPage(LogisticsView, { tab: 'routing' })
    await settle()
    await pickSelect('omp-routing-customer-select', '客户一')
    expect(mustId('omp-routing-enabled-switch').classList.contains('is-checked')).toBe(true)
    await pickSelect('omp-routing-customer-select', '客户二')
    expect(mustId('omp-routing-error').textContent).toContain('服务异常')
    expect(mustId('omp-routing-enabled-switch').classList.contains('is-checked')).toBe(false)
    expect(isDisabled(mustId('omp-routing-save'))).toBe(true)
    // 物流商/渠道页签 real-note 已接通 + 启停可用（服务端目录行）
    expect(mustId('omp-logistics-carriers-real-note').textContent).toContain('已接通服务端')
    expect(mustId('omp-logistics-channels-real-note').textContent).toContain('已接通服务端')
    const carrierSwitch = document.body.querySelector<HTMLElement>(
      '[data-testid^="omp-logistics-carrier-row-enabled-"]',
    )
    const channelSwitch = document.body.querySelector<HTMLElement>(
      '[data-testid^="omp-logistics-channel-row-enabled-"]',
    )
    expect(carrierSwitch && isDisabled(carrierSwitch)).toBe(false)
    expect(channelSwitch && isDisabled(channelSwitch)).toBe(false)
    wrapper.unmount()
  })

  it('4 渠道新建 code 唯一校验（mock）', async () => {
    const wrapper = await mountPage(LogisticsView, { tab: 'channels' })
    await settle()
    const existing = document.body
      .querySelector('[data-testid^="omp-logistics-channel-row-enabled-"]')
      ?.getAttribute('data-testid')
      ?.replace('omp-logistics-channel-row-enabled-', '')
    expect(existing).toBeTruthy()
    mustId('omp-logistics-channel-create').click()
    await settle()
    await setInput('omp-logistics-channel-code-input', existing as string)
    await setInput('omp-logistics-channel-name-input', '重复渠道')
    await pickSelect('omp-logistics-channel-warehouses-select', 'MUSE')
    mustId('omp-logistics-channel-dialog-confirm').click()
    await settle()
    expect(document.body.textContent).toContain('渠道编码已存在')
    expect(byId('omp-logistics-channel-dialog')).toBeTruthy()
    wrapper.unmount()
  })

  it('5 页签 props 同步：Warehouse/Logistics/Freight/Pricing 切 tab 生效', async () => {
    const w = await mountPage(WarehouseView, { tab: 'warehouses' })
    await w.setProps({ tab: 'locations' })
    await settle()
    expect(document.body.querySelector('.el-tabs__item.is-active')?.textContent).toContain('库区')
    w.unmount()
    document.body.innerHTML = ''
    const l = await mountPage(LogisticsView, { tab: 'carriers' })
    await l.setProps({ tab: 'channels' })
    await settle()
    expect(document.body.querySelector('.el-tabs__item.is-active')?.textContent).toContain(
      '物流渠道',
    )
    l.unmount()
    document.body.innerHTML = ''
    const f = await mountPage(FreightSetupView, { tab: 'fuel' })
    await f.setProps({ tab: 'zones' })
    await settle()
    const active = document.body.querySelector('.el-tabs__item.is-active')
    expect(active?.textContent).toContain('分区')
    f.unmount()
    document.body.innerHTML = ''
    const p = await mountPage(PricingView, { tab: 'plans' })
    await p.setProps({ tab: 'settings' })
    await settle()
    expect(document.body.querySelector('.el-tabs__item.is-active')?.textContent).toContain(
      '计费设置',
    )
    p.unmount()
  })

  it('5 全局订单切到 claims 加载认领；非认领 real 接通监管面（深挖三十五轮销锁藏）', async () => {
    configureApi({ mode: 'real' })
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        calls.push(url)
        if (url.includes('/api/omp/claims') || url.includes('/api/omp/global-orders'))
          return json(ok({ items: [], total: 0, page: 0, size: 10 }))
        return json(ok([]))
      }),
    )
    const wrapper = await mountPage(GlobalOrdersView, { tab: 'arrival' })
    await settle()
    expect(mustId('omp-global-orders-real-note').textContent).toContain('已接通')
    expect(calls.some((u) => u.includes('/api/omp/global-orders?kind=ARRIVAL'))).toBe(true)
    expect(calls.some((u) => u.includes('/api/omp/claims'))).toBe(false)
    await wrapper.setProps({ tab: 'claims' })
    await settle()
    expect(calls.some((u) => u.includes('/api/omp/claims'))).toBe(true)
    expect(byId('omp-global-orders-real-note')).toBeNull()
    wrapper.unmount()
  })

  it('6 费用单 real 整面接线（深挖三十三轮销锁藏）；金额 NaN/Infinity 拦截', async () => {
    configureApi({ mode: 'real' })
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        calls.push(url)
        if (url.includes('/api/omp/customers'))
          return json(ok([{ id: 11, code: '5PAE001', name: '客户一' }]))
        if (url.includes('/api/omp/fee-documents'))
          return json(
            ok([
              {
                id: 7,
                docNo: 'FD7',
                sourceType: 'OUTBOUND',
                sourceDocNo: 'OB7',
                customerId: 11,
                warehouseId: 21,
                totalAmount: 10,
                status: 'BILLED',
                businessDate: '2026-12-25',
                costStatus: 'CALCULATED',
                costTotalAmount: 4,
                costNote: null,
                currency: 'USD',
                settlementAmount: 10,
                adjusted: false,
                lines: [],
              },
            ]),
          )
        return json(ok([]))
      }),
    )
    const wrapper = await mountPage(FeeDocumentsView)
    await settle()
    // 列表走契约端点按客户加载，不呈演示数据
    expect(calls.some((u) => u.includes('/api/omp/fee-documents?customerId=11'))).toBe(true)
    expect(document.body.textContent).toContain('FD7')
    const adjust = document.body.querySelector<HTMLElement>(
      '[data-testid="omp-fee-documents-row-adjust-FD7"]',
    )
    const recalc = document.body.querySelector<HTMLElement>(
      '[data-testid="omp-fee-documents-row-recalculate-FD7"]',
    )
    expect(adjust && isDisabled(adjust)).toBe(false)
    expect(recalc && isDisabled(recalc)).toBe(false)
    wrapper.unmount()
    document.body.innerHTML = ''
    resetApiConfig()
    // mock 通用费用金额 Infinity 拦截
    const w2 = await mountPage(FeeDocumentsView)
    await settle()
    mustId('omp-generic-fee-create').click()
    await settle()
    await setInput('omp-generic-fee-create-amount-input', 'Infinity')
    mustId('omp-generic-fee-create-dialog-confirm').click()
    await settle()
    expect(mustId('omp-generic-fee-error').textContent).toContain('金额')
    w2.unmount()
  })

  it('7 库区/库位与费用项启停 real 禁用；仓库 type 编辑禁用、新建 enabled real 禁用明示', async () => {
    configureApi({ mode: 'real' })
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        if (url.includes('/zones') && url.includes('/locations'))
          return json(ok([{ id: 31, zoneId: 41, code: 'L1', enabled: true, systemVirtual: false }]))
        if (url.includes('/warehouses/21/zones'))
          return json(
            ok([
              {
                id: 41,
                warehouseId: 21,
                code: 'Z1',
                type: 'POSITIVE',
                enabled: true,
                systemVirtual: false,
              },
            ]),
          )
        if (url.includes('/api/omp/warehouses'))
          return json(
            ok([
              {
                id: 21,
                code: 'W1',
                name: '仓一',
                type: 'SELF',
                currency: 'USD',
                timezone: 'UTC',
                address: '',
                enabled: true,
              },
            ]),
          )
        if (url.includes('/api/omp/fee-items'))
          return json(
            ok([
              {
                id: 51,
                name: '操作费一',
                category: '入库',
                billingVariable: '件',
                enabled: true,
                applicableChannels: ['ALL_CHANNELS'],
                rules: [],
              },
            ]),
          )
        return json(ok([]))
      }),
    )
    const wrapper = await mountPage(WarehouseView, { tab: 'locations' })
    await settle()
    expect(mustId('omp-warehouse-zone-location-real-note').textContent).toContain('无')
    expect(isDisabled(mustId('omp-warehouse-zone-row-enabled-Z1'))).toBe(true)
    expect(isDisabled(mustId('omp-warehouse-location-row-enabled-L1'))).toBe(true)
    // 新建：enabled 开关 real 禁用 + 明示
    await wrapper.setProps({ tab: 'warehouses' })
    await settle()
    mustId('omp-warehouse-create').click()
    await settle()
    expect(isDisabled(mustId('omp-warehouse-enabled-switch'))).toBe(true)
    expect(mustId('omp-warehouse-enabled-real-note').textContent).toContain('不下发')
    mustId('omp-warehouse-dialog-cancel').click()
    await settle()
    // 编辑：type 禁用
    mustId('omp-warehouse-row-edit-W1').click()
    await settle()
    expect(isDisabled(mustId('omp-warehouse-type-select'))).toBe(true)
    wrapper.unmount()
    document.body.innerHTML = ''
    const p = await mountPage(PricingView, { tab: 'fees' })
    await settle()
    const feeSwitch = document.body.querySelector<HTMLElement>(
      '[data-testid^="omp-pricing-fee-row-enabled-"]',
    )
    expect(feeSwitch && isDisabled(feeSwitch)).toBe(true)
    p.unmount()
  })

  it('8 资金流水/PDA 目录错误独立区不被 load 清；客户仓库目录失败落错误区', async () => {
    configureApi({ mode: 'real' })
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        if (url.includes('/api/omp/customers') && url.includes('page='))
          return json(ok({ items: [], total: 0, page: 0, size: 20 }))
        if (url.includes('/api/omp/customers') || url.includes('/api/omp/warehouses'))
          return err500()
        if (url.includes('/balances/flows'))
          return json(ok({ items: [], total: 0, page: 0, size: 20 }))
        if (url.includes('/pda')) return json(ok({ items: [], total: 0, page: 0, size: 20 }))
        return json(ok([]))
      }),
    )
    const b = await mountPage(BalanceFlowsView)
    await settle()
    expect(mustId('omp-balance-flows-directory-error').textContent).toContain('客户目录加载失败')
    b.unmount()
    document.body.innerHTML = ''
    const d = await mountPage(PdaDevicesView)
    await settle()
    expect(mustId('omp-pda-devices-directory-error').textContent).toContain('仓库目录加载失败')
    d.unmount()
    document.body.innerHTML = ''
    const c = await mountPage(CustomerView)
    await settle()
    expect(document.body.textContent).toContain('仓库目录加载失败')
    c.unmount()
  })

  it('9 充值通过入账先确认，取消不入账', async () => {
    const wrapper = await mountPage(RechargeAuditView)
    await settle()
    const approve = document.body.querySelector<HTMLElement>(
      '[data-testid^="omp-recharge-audit-row-approve-"]',
    )
    expect(approve).toBeTruthy()
    approve?.click()
    await settle()
    expect(mustId('omp-recharge-audit-approve-dialog').textContent).toContain('入账')
    const cancel = [...document.body.querySelectorAll<HTMLElement>('.el-message-box button')].find(
      (el) => el.textContent?.trim() === '取消',
    )
    cancel?.click()
    await settle()
    expect(
      document.body.querySelector('[data-testid^="omp-recharge-audit-row-approve-"]'),
    ).toBeTruthy()
    wrapper.unmount()
  })

  it('9 公告立即发布先确认，取消不发布', async () => {
    const wrapper = await mountPage(AnnouncementsView)
    await settle()
    mustId('omp-announcements-row-publish-4').click()
    await settle()
    expect(mustId('omp-announcements-publish-dialog').textContent).toContain('立即发布')
    const cancel = [...document.body.querySelectorAll<HTMLElement>('.el-message-box button')].find(
      (el) => el.textContent?.trim() === '取消',
    )
    cancel?.click()
    await settle()
    expect(byId('omp-announcements-row-publish-4')).toBeTruthy()
    wrapper.unmount()
  })

  it('10 首页 forbidden 每次 load 重置：区间重查成功后横幅消失', async () => {
    configureApi({ mode: 'real' })
    let rangeForbidden = true
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        if (url.includes('/home/range')) {
          if (rangeForbidden) return json({ code: 'FORBIDDEN', message: '无权限', data: null }, 403)
          return json(
            ok({
              from: '2026-12-19',
              to: '2026-12-25',
              feeCaliber: 'INCURRED',
              feeCaliberLabel: '已产生费用',
              inboundOrderCount: 1,
              outboundOrderCount: 2,
              feesByCurrency: [],
            }),
          )
        }
        if (url.includes('/home/summary'))
          return json(
            {
              code: 'FORBIDDEN',
              message: '无权限',
              data: null,
            },
            403,
          )
        if (url.includes('/dashboard/fields')) return json(ok({ end: 'OMP', fields: [] }))
        if (url.includes('/dashboard/config'))
          return json(ok({ end: 'OMP', ownerKey: 'TENANT', customized: false, items: [] }))
        if (url.includes('/dashboard/values'))
          return json(
            ok({
              end: 'OMP',
              scope: 'ALL_TENANT',
              warehouseId: null,
              customerId: null,
              from: '2026-12-19',
              to: '2026-12-25',
              serverTimezone: 'UTC',
              dayAttribution: 'SERVER_DATE',
              values: [],
            }),
          )
        return json(ok({}))
      }),
    )
    const wrapper = await mountPage(HomeView)
    await settle()
    expect(byId('omp-home-forbidden')).toBeTruthy()
    rangeForbidden = false
    mustId('omp-home-range-query').click()
    await settle()
    expect(byId('omp-home-forbidden')).toBeNull()
    wrapper.unmount()
  })
})
