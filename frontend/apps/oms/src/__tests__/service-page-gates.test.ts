import { afterEach, describe, expect, it, vi } from 'vitest'
import { configureApi, resetApiConfig, type MenuNode } from '@fleex/shared'
import ClaimsView from '../views/ClaimsView.vue'
import InboundView from '../views/InboundView.vue'
import OutboundView from '../views/OutboundView.vue'
import { session } from '../session'
import { mountPage, seedSession } from './helpers'

/**
 * D-48-01 修复钉（QA 第 48 轮 S2，TC-WP01-006 直链腿）：OMS 服务页呈现层
 * 授权收口——无菜单节点子账号直链进入整页收起（无权限提示在册，列表/
 * 新建入口/下单表单均不渲染），有节点正对照照常呈现。判定口径与转运页
 * canCreate 同源（menu-gate.ts）：real 读会话装配菜单集、mock 按权限集 +
 * 本地对应表同链覆盖；mock/real 同语义。服务端守卫（D0004）不变。
 */

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

function seedSub(permissions: string[]): void {
  seedSession({ account: 'subgate01' })
  session.result!.profile.accountType = 'customer_sub'
  session.result!.permissions = permissions
}

describe('OMS 服务页呈现门 · mock 模式（D-48-01）', { timeout: 30000 }, () => {
  it('出库页：仅授库存（OMS-2.4）子账号整页收起——无新建入口/列表/下单表单', async () => {
    seedSub(['OMS-2.4'])
    const wrapper = await mountPage(OutboundView)
    expect(wrapper.find('[data-testid="oms-outbound-forbidden"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('无「小包出库单」权限')
    expect(wrapper.find('[data-testid="oms-outbound-create"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="oms-outbound-table"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="oms-outbound-dialog"]').exists()).toBe(false)
  })

  it('出库页正对照：授 OMS-2.3 / 子孙 OMS-2.3.1 / 管理员均照常呈现新建入口', async () => {
    seedSub(['OMS-2.3'])
    const granted = await mountPage(OutboundView)
    expect(granted.find('[data-testid="oms-outbound-create"]').exists()).toBe(true)
    expect(granted.find('[data-testid="oms-outbound-forbidden"]').exists()).toBe(false)
    granted.unmount()

    // 子孙节点覆盖与服务端 D0004 守卫同口径（角色含目标节点子孙即放行）
    seedSub(['OMS-2.3.1'])
    const descendant = await mountPage(OutboundView)
    expect(descendant.find('[data-testid="oms-outbound-create"]').exists()).toBe(true)
    descendant.unmount()

    seedSession()
    const admin = await mountPage(OutboundView)
    expect(admin.find('[data-testid="oms-outbound-create"]').exists()).toBe(true)
  })

  it('入库页：无 OMS-2.1 子账号整页收起，授 OMS-2.1 照常呈现', async () => {
    seedSub(['OMS-2.4'])
    const denied = await mountPage(InboundView)
    expect(denied.find('[data-testid="oms-inbound-forbidden"]').exists()).toBe(true)
    expect(denied.find('[data-testid="oms-inbound-create"]').exists()).toBe(false)
    denied.unmount()

    seedSub(['OMS-2.1'])
    const granted = await mountPage(InboundView)
    expect(granted.find('[data-testid="oms-inbound-create"]').exists()).toBe(true)
    expect(granted.find('[data-testid="oms-inbound-forbidden"]').exists()).toBe(false)
  })

  it('认领页：无 OMS-2.6 子账号整页收起，授 OMS-2.6 照常呈现', async () => {
    seedSub([])
    const denied = await mountPage(ClaimsView)
    expect(denied.find('[data-testid="oms-claims-forbidden"]').exists()).toBe(true)
    expect(denied.find('[data-testid="oms-claims-table"]').exists()).toBe(false)
    denied.unmount()

    seedSub(['OMS-2.6'])
    const granted = await mountPage(ClaimsView)
    expect(granted.find('[data-testid="oms-claims-table"]').exists()).toBe(true)
    expect(granted.find('[data-testid="oms-claims-forbidden"]').exists()).toBe(false)
  })
})

describe('OMS 服务页呈现门 · real 模式读装配菜单集（D-48-01）', { timeout: 30000 }, () => {
  const WAREHOUSE_SERVICE: MenuNode = {
    code: 'oms.warehouse-service',
    title: '仓储服务',
    children: [
      { code: 'oms.warehouse-service.inbound', title: '入库预报', path: '/service/inbound' },
      { code: 'oms.warehouse-service.outbound', title: '小包出库单', path: '/service/outbound' },
    ],
  }
  const STOCK_ONLY: MenuNode[] = [
    { code: 'oms.home', title: '首页', path: '/' },
    {
      code: 'oms.inventory',
      title: '库存',
      children: [{ code: 'oms.inventory.products', title: '产品', path: '/inventory/products' }],
    },
  ]

  function stubFetch() {
    const fetchMock = vi.fn(
      async (_input: string) =>
        new Response(JSON.stringify({ code: '0', message: 'ok', data: [] }), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        }),
    )
    vi.stubGlobal('fetch', fetchMock)
    return fetchMock
  }

  function seedRealSub(menus: MenuNode[]): void {
    configureApi({
      mode: 'real',
      baseUrl: 'http://api.test',
      tenantId: '7',
      context: { customerId: 11, warehouseId: 21 },
    })
    seedSession({ account: 'subgate02' })
    session.result!.profile.accountType = 'customer_sub'
    session.result!.menus = menus
  }

  it('出库页：装配集无出库节点整页收起且不拉列表；含节点照常呈现', async () => {
    const fetchMock = stubFetch()
    seedRealSub(STOCK_ONLY)
    const denied = await mountPage(OutboundView)
    expect(denied.find('[data-testid="oms-outbound-forbidden"]').exists()).toBe(true)
    expect(denied.find('[data-testid="oms-outbound-create"]').exists()).toBe(false)
    expect(denied.find('[data-testid="oms-outbound-dialog"]').exists()).toBe(false)
    // 门关不发列表请求（无权限面不取数）
    expect(fetchMock.mock.calls.some((c) => String(c[0]).includes('outbound-orders'))).toBe(false)
    denied.unmount()

    seedRealSub([WAREHOUSE_SERVICE])
    const granted = await mountPage(OutboundView)
    expect(granted.find('[data-testid="oms-outbound-create"]').exists()).toBe(true)
    expect(granted.find('[data-testid="oms-outbound-table"]').exists()).toBe(true)
    expect(granted.find('[data-testid="oms-outbound-forbidden"]').exists()).toBe(false)
  })

  it('入库页：装配集无入库节点整页收起且不拉列表', async () => {
    const fetchMock = stubFetch()
    seedRealSub(STOCK_ONLY)
    const denied = await mountPage(InboundView)
    expect(denied.find('[data-testid="oms-inbound-forbidden"]').exists()).toBe(true)
    expect(denied.find('[data-testid="oms-inbound-create"]').exists()).toBe(false)
    expect(fetchMock.mock.calls.some((c) => String(c[0]).includes('inbound-orders'))).toBe(false)
  })
})
