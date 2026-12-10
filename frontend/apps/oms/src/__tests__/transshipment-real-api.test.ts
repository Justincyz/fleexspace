import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig, type MenuNode } from '@fleex/shared'
import TransshipmentView from '../views/TransshipmentView.vue'
import { session } from '../session'
import { mountPage, seedSession } from './helpers'

/**
 * 转运页面接线包 · OMS 转运单页 real 模式组件测试（契约 OMS v1.0.8，
 * 后端 backend/README §30.3）：列表（账号范围 + status 筛选）、详情（行/逐箱/
 * 计费留痕 feeTraceNote/全程留痕含 SHIP_BLOCKED）、建单多行表单与两守卫
 * 400 文案原文（目的地缺失 / FBA 无附件）、子账号无转运节点时建单入口收起
 * （D0004 呈现层同口径）。以契约形状 stub fetch 在客户端边界断言；
 * 真后端联合实跑由 QA 下一轮做。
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

function orderDto(overrides: Record<string, unknown>) {
  return {
    id: 101,
    tenantId: 7,
    docNo: 'TOO2612070001',
    customerId: 11,
    warehouseId: 21,
    destinationType: 'FBA',
    attachmentCount: 1,
    status: 'PARTIALLY_RECEIVED',
    createdAt: '2026-12-07T02:00:00Z',
    ...overrides,
  }
}

const PARTIAL = orderDto({})
const SHIPPED = orderDto({
  id: 103,
  docNo: 'TOO2612070003',
  attachmentCount: 2,
  status: 'SHIPPED',
  createdAt: '2026-12-06T02:00:00Z',
})
const CREATED = orderDto({
  id: 104,
  docNo: 'TOO2612080001',
  status: 'PENDING_RECEIPT',
  createdAt: '2026-12-08T01:00:00Z',
})

function lineView(overrides: Record<string, unknown>) {
  return {
    line: {
      id: 1001,
      transshipmentOrderId: 101,
      productId: 61,
      sku: 'MUSETESTSKU01',
      boxCount: 2,
      receivedBoxCount: 1,
      relabelQty: 0,
      status: 'RECEIVING',
      feeTraceNote: null,
      ...overrides,
    },
    boxes: [
      {
        id: 5001,
        transshipmentLineId: 1001,
        boxNo: 1,
        boxWeightKg: 1.814,
        received: true,
        shipped: false,
      },
      {
        id: 5002,
        transshipmentLineId: 1001,
        boxNo: 2,
        boxWeightKg: 27.216,
        received: false,
        shipped: false,
      },
    ],
  }
}

function detailView(order: Record<string, unknown>, lineOverrides: Record<string, unknown>) {
  return ok({
    order,
    lines: [lineView(lineOverrides)],
    traces: [
      {
        id: 9001,
        transshipmentOrderId: order.id,
        action: 'CREATE',
        fromStatus: null,
        toStatus: 'PENDING_RECEIPT',
        remark: '建单',
        createdBy: 'musetest',
        createdAt: '2026-12-07T02:00:00Z',
      },
      {
        id: 9002,
        transshipmentOrderId: order.id,
        action: 'SHIP_BLOCKED',
        fromStatus: 'PARTIALLY_RECEIVED',
        toStatus: 'PARTIALLY_RECEIVED',
        remark: '未收齐禁止出库关单：行 MUSETESTSKU01 已收 1/2 箱',
        createdBy: 'wms-operator',
        createdAt: '2026-12-07T03:30:00Z',
      },
    ],
  })
}

let createdPosted = false

function stubFetch() {
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
    const url = input
    if (url.includes('/api/oms/warehouses/business')) {
      // 建单仓库选择器业务端点（主数据簇接线包）：只回启用仓
      return jsonResponse(
        ok([{ id: 21, code: 'MUSEZIYING', name: 'MUSETEST自营仓', enabled: true }]),
      )
    }
    if (url.includes('/api/oms/outbound-orders/selectable-products')) {
      return jsonResponse(
        ok([
          { productId: 61, sku: 'MUSETESTSKU01', availableQty: 5 },
          { productId: 62, sku: 'MUSETESTSKU02', availableQty: 3 },
        ]),
      )
    }
    if (url.includes('/api/oms/transshipment-orders/101')) {
      return jsonResponse(detailView(PARTIAL, {}))
    }
    if (url.includes('/api/oms/transshipment-orders/103')) {
      return jsonResponse(
        detailView(SHIPPED, {
          receivedBoxCount: 2,
          relabelQty: 4,
          status: 'SHIPPED',
          feeTraceNote: '箱重(kg)=1.814,27.216; 散箱出库=2箱; 实际换标件数=4',
        }),
      )
    }
    if (url.includes('/api/oms/transshipment-orders')) {
      if (init?.method === 'POST') {
        const body = JSON.parse(init.body as string) as Record<string, unknown>
        if (!body.destinationType) {
          return jsonResponse(
            {
              code: 'VALIDATION_FAILED',
              message: '目的地类型（destinationType）必填：FBA / OTHER',
              data: null,
            },
            400,
          )
        }
        if (body.destinationType === 'FBA' && (body.attachmentCount as number) <= 0) {
          return jsonResponse(
            {
              code: 'VALIDATION_FAILED',
              message: '转运目的地为 FBA 时必须先上传附件（装箱单/标签），无附件不可建单',
              data: null,
            },
            400,
          )
        }
        createdPosted = true
        return jsonResponse(ok(CREATED))
      }
      if (url.includes('status=SHIPPED')) return jsonResponse(ok([SHIPPED]))
      const all = createdPosted ? [CREATED, PARTIAL, SHIPPED] : [PARTIAL, SHIPPED]
      return jsonResponse(ok(all))
    }
    throw new Error(`未预期的请求: ${url}`)
  })
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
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

function setInputValue(container: HTMLElement, value: string) {
  // el-input 的 testid 落在 input 本体、el-input-number 落在外层容器，两种落点都兼容
  const input = (
    container.tagName === 'INPUT' ? container : container.querySelector('input')
  ) as HTMLInputElement
  const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!
  setter.call(input, value)
  input.dispatchEvent(new Event('input', { bubbles: true }))
  input.dispatchEvent(new Event('change', { bubbles: true }))
}

async function pickSelectOption(selectTestId: string, optionText: string) {
  byTestId(selectTestId).click()
  await settle()
  // 同页多个 el-select 的下拉都会留在 body DOM 里：取最后一个匹配项（最后打开的下拉排在最后）
  const matches = Array.from(document.body.querySelectorAll('.el-select-dropdown__item')).filter(
    (o) => o.textContent?.includes(optionText),
  )
  const item = matches[matches.length - 1]
  if (!item) throw new Error(`未找到下拉选项：${optionText}`)
  ;(item as HTMLElement).click()
  await settle()
}

/**
 * 会话菜单集夹具（形状 = 后端 /auth/menus 装配下发经 menuNodesFromDto 规范化后的
 * MenuNode 字面）：oms.home 的目录对应为 null（后端 MenuCatalog 叶子规则恒显示），
 * oms.transshipment 为根级叶子、目录码 OMS-3.1。管理员由后端全量直通
 * （SessionAssemblyService.omsMenus → fullMenus），集内恒含转运节点；
 * 子账号集由后端按角色菜单权限集以同一叶子规则过滤（见门测试各景注记）。
 */
const HOME_NODE: MenuNode = { code: 'oms.home', title: '首页', path: '/' }
const TRANSSHIPMENT_NODE: MenuNode = {
  code: 'oms.transshipment',
  title: '转运',
  path: '/transshipment',
}
const ADMIN_MENUS: MenuNode[] = [
  HOME_NODE,
  {
    code: 'oms.inventory',
    title: '库存',
    children: [{ code: 'oms.inventory.products', title: '产品', path: '/inventory/products' }],
  },
  TRANSSHIPMENT_NODE,
]

beforeEach(() => {
  createdPosted = false
  configureApi({
    mode: 'real',
    baseUrl: 'http://api.test',
    tenantId: '7',
    context: { customerId: 11, warehouseId: 21 },
  })
  seedSession({ account: 'musetest' })
  // 管理员会话：后端菜单装配全量直通，菜单集含转运节点（建单门开）
  session.result!.menus = ADMIN_MENUS
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMS 转运单页 · real 模式（契约 v1.0.8）', () => {
  it('列表呈现本客户转运单，状态筛选按枚举名重新拉取', async () => {
    const fetchMock = stubFetch()
    const wrapper = await mountPage(TransshipmentView)
    expect(wrapper.find('[data-testid="oms-transshipment-table"]').text()).toContain(
      'TOO2612070001',
    )
    expect(wrapper.text()).toContain('部分收货')
    await pickSelectOption('oms-transshipment-status-filter', '已转运')
    const urls = fetchMock.mock.calls.map((c) => String(c[0]))
    expect(urls.some((u) => u.includes('status=SHIPPED'))).toBe(true)
    expect(wrapper.find('[data-testid="oms-transshipment-table"]').text()).not.toContain(
      'TOO2612070001',
    )
    expect(wrapper.find('[data-testid="oms-transshipment-table"]').text()).toContain(
      'TOO2612070003',
    )
  })

  it('详情：行/逐箱呈现 + SHIP_BLOCKED 拦截留痕；已关单行 feeTraceNote 原文呈现', async () => {
    stubFetch()
    const wrapper = await mountPage(TransshipmentView)
    byTestId('oms-transshipment-row-detail-TOO2612070001').click()
    await settle()
    const drawer = byTestId('oms-transshipment-detail-drawer')
    expect(drawer.textContent).toContain('MUSETESTSKU01')
    expect(drawer.textContent).toContain('1 / 2')
    expect(drawer.textContent).toContain('27.216')
    expect(drawer.textContent).toContain('出库拦截')
    expect(drawer.textContent).toContain('未收齐禁止出库关单：行 MUSETESTSKU01 已收 1/2 箱')
    // 关闭后打开已关单详情：计费留痕原文
    document.body.querySelector<HTMLElement>('.el-drawer__close-btn')?.click()
    await settle()
    byTestId('oms-transshipment-row-detail-TOO2612070003').click()
    await settle()
    expect(byTestId('oms-transshipment-detail-drawer').textContent).toContain(
      '箱重(kg)=1.814,27.216; 散箱出库=2箱; 实际换标件数=4',
    )
    expect(wrapper.text()).toContain('已转运')
  })

  it('建单：目的地缺失与 FBA 无附件的 400 文案原文落弹窗错误区；补附件后建单成功', async () => {
    stubFetch()
    const wrapper = await mountPage(TransshipmentView)
    byTestId('oms-transshipment-create').click()
    await settle()
    await pickSelectOption('oms-transshipment-create-line-product-0', 'MUSETESTSKU01')
    setInputValue(byTestId('oms-transshipment-create-line-weights-0'), '1.814, 27.216')
    await settle()
    // ① 未选目的地 → 400 明示原文
    byTestId('oms-transshipment-create-confirm').click()
    await settle()
    expect(byTestId('oms-transshipment-create-error').textContent).toContain(
      '目的地类型（destinationType）必填：FBA / OTHER',
    )
    // ② 选 FBA 但附件数 0 → 附件守卫原文
    await pickSelectOption('oms-transshipment-create-destination-select', 'FBA')
    byTestId('oms-transshipment-create-confirm').click()
    await settle()
    expect(byTestId('oms-transshipment-create-error').textContent).toContain(
      '转运目的地为 FBA 时必须先上传附件（装箱单/标签），无附件不可建单',
    )
    // ③ 附件数补 1 → 建单成功、列表出现新单
    setInputValue(byTestId('oms-transshipment-create-attachment-input'), '1')
    await settle()
    byTestId('oms-transshipment-create-confirm').click()
    await settle()
    expect(wrapper.find('[data-testid="oms-transshipment-table"]').text()).toContain(
      'TOO2612080001',
    )
  })

  it('建单多行：添加一行后两行明细一并提交（箱数 = 逐箱重量个数）', async () => {
    const fetchMock = stubFetch()
    await mountPage(TransshipmentView)
    byTestId('oms-transshipment-create').click()
    await settle()
    await pickSelectOption('oms-transshipment-create-line-product-0', 'MUSETESTSKU01')
    setInputValue(byTestId('oms-transshipment-create-line-weights-0'), '1.5')
    byTestId('oms-transshipment-create-line-add').click()
    await settle()
    await pickSelectOption('oms-transshipment-create-line-product-1', 'MUSETESTSKU02')
    setInputValue(byTestId('oms-transshipment-create-line-weights-1'), '2.5, 3.5')
    await pickSelectOption('oms-transshipment-create-destination-select', 'OTHER 其他')
    byTestId('oms-transshipment-create-confirm').click()
    await settle()
    const post = fetchMock.mock.calls.find(
      (c) => String(c[0]).includes('/api/oms/transshipment-orders') && c[1]?.method === 'POST',
    )
    expect(post).toBeTruthy()
    const body = JSON.parse(post![1]?.body as string) as {
      lines: { productId: number; boxWeightsKg: number[] }[]
    }
    expect(body.lines).toHaveLength(2)
    expect(body.lines[0]).toEqual({ productId: 61, boxWeightsKg: [1.5] })
    expect(body.lines[1]).toEqual({ productId: 62, boxWeightsKg: [2.5, 3.5] })
  })

  it('建单仓库选择器（主数据簇接线包）：选项源 = 业务端点（仅启用仓）；提交遇 WAREHOUSE_DISABLED 原文落弹窗错误区', async () => {
    const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
      const url = String(input)
      if (url.includes('/api/oms/warehouses/business')) {
        return jsonResponse(
          ok([
            { id: 21, code: 'MUSEZIYING', name: 'MUSETEST自营仓', enabled: true },
            { id: 22, code: 'MUSEER', name: '第二仓', enabled: true },
          ]),
        )
      }
      if (url.includes('/api/oms/outbound-orders/selectable-products')) {
        return jsonResponse(ok([{ productId: 61, sku: 'MUSETESTSKU01', availableQty: 5 }]))
      }
      if (url.includes('/api/oms/transshipment-orders')) {
        if (init?.method === 'POST') {
          // 状态码/文案与真后端抽验实测一致（HTTP 400、WAREHOUSE_DISABLED）
          return jsonResponse(
            {
              code: 'WAREHOUSE_DISABLED',
              message: '仓库已停用，不可新建业务单据: MUSEZIYING',
              data: null,
            },
            400,
          )
        }
        return jsonResponse(ok([PARTIAL, SHIPPED]))
      }
      throw new Error(`未预期的请求: ${url}`)
    })
    vi.stubGlobal('fetch', fetchMock)
    await mountPage(TransshipmentView)
    byTestId('oms-transshipment-create').click()
    await settle()
    // 业务端点已被调用（选项不再来自会话仓列表）
    const urls = fetchMock.mock.calls.map((c) => String(c[0]))
    expect(urls.some((u) => u.includes('/api/oms/warehouses/business'))).toBe(true)
    await pickSelectOption('oms-transshipment-create-line-product-0', 'MUSETESTSKU01')
    setInputValue(byTestId('oms-transshipment-create-line-weights-0'), '1.5')
    await pickSelectOption('oms-transshipment-create-destination-select', 'OTHER')
    byTestId('oms-transshipment-create-confirm').click()
    await settle()
    expect(byTestId('oms-transshipment-create-error').textContent).toContain(
      '[WAREHOUSE_DISABLED] 仓库已停用，不可新建业务单据: MUSEZIYING',
    )
    // 提交载荷的 warehouseId 来自业务端点所选仓（21），不是上下文写死
    const post = fetchMock.mock.calls.find(
      (c) => String(c[0]).includes('/api/oms/transshipment-orders') && c[1]?.method === 'POST',
    )
    const body = JSON.parse(post![1]?.body as string) as { warehouseId: number }
    expect(body.warehouseId).toBe(21)
  })

  it('建单门（real）：只读会话装配菜单集——后端按授权集过滤下发的节点在/不在集内决定门开/门关', async () => {
    stubFetch()
    const createExists = async () => {
      const wrapper = await mountPage(TransshipmentView)
      const exists = wrapper.find('[data-testid="oms-transshipment-create"]').exists()
      const text = wrapper.text()
      wrapper.unmount()
      return { exists, text }
    }
    const seedSub = (account: string, permissions: string[], menus: MenuNode[]) => {
      seedSession({ account })
      session.result!.profile.accountType = 'customer_sub'
      session.result!.permissions = permissions
      session.result!.menus = menus
    }

    // 景 1 · 空授权集：后端下发仅恒显示的 oms.home（目录对应 null），转运不在集内 → 门关
    seedSub('sub01', [], [HOME_NODE])
    const denied = await createExists()
    expect(denied.exists).toBe(false)
    expect(denied.text).toContain('建单入口已收起')

    // 景 2 · 授予目录子孙 OMS-3.1.5：后端叶子同链覆盖命中，转运节点下发在集内 → 门开
    seedSub('sub02', ['OMS-3.1.5'], [HOME_NODE, TRANSSHIPMENT_NODE])
    expect((await createExists()).exists).toBe(true)

    // 景 3 · 授予目录祖先 OMS-3：同链覆盖命中，转运节点下发在集内 → 门开
    seedSub('sub03', ['OMS-3'], [HOME_NODE, TRANSSHIPMENT_NODE])
    expect((await createExists()).exists).toBe(true)

    // 景 4 · 授予菜单码本身（骨架期自由字符串兼容，后端 leafGranted 直命中腿）：
    // 转运节点下发在集内 → 门开
    seedSub('sub04', ['oms.transshipment'], [HOME_NODE, TRANSSHIPMENT_NODE])
    expect((await createExists()).exists).toBe(true)

    // 景 5 · 反钉：/me 权限集含 OMS-3.1.5 但装配菜单集不含转运节点 → 仍门关。
    // real 门只认装配结果，不回落 /me 权限集 + 本地对应表推导（本包收口核心）。
    seedSub('sub05', ['OMS-3.1.5'], [HOME_NODE])
    expect((await createExists()).exists).toBe(false)

    // 景 6 · 装配缺失（menus 为空集，如装配失败无菜单）→ 门关，不回落本地表
    seedSub('sub06', ['OMS-3.1.5'], [])
    expect((await createExists()).exists).toBe(false)
  })
})
