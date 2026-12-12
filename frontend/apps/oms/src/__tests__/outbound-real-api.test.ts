import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import OutboundView from '../views/OutboundView.vue'
import { session } from '../session'
import { mountPage, seedSession } from './helpers'

/**
 * 联调轮 · OMS 出库 real 模式组件测试（对应 QA 第 15 轮方案②的 D0007 前端侧呈现）：
 * 在客户端边界打桩契约形状响应，断言——
 * - 建单：POST /api/oms/outbound-orders 的路径/account 参数/数值 ID 与行内容；
 * - 提交门槛：ORDERABLE_INSUFFICIENT / ORDER_LIMIT_EXCEEDED 两错误码连同后端明示文案
 *   （含试算金额与可下单/限额数字）在页内错误区明示，不收敛为笼统失败；
 * - 截断确认：TRUNCATION_CONFIRMATION_REQUIRED 双值明示后走 confirm-truncation；
 * - 提交成功：状态推进为仓库处理中。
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

const ORDER_DTO = {
  id: 9,
  tenantId: 7,
  docNo: 'OBS2612070001',
  customerId: 11,
  warehouseId: 21,
  channelCode: 'ch-chenshi-usps',
  channelType: 'WAREHOUSE_LABEL',
  recipientName: 'John Smith',
  recipientCountry: 'US',
  recipientState: 'CA',
  recipientCity: 'Los Angeles',
  recipientAddress: '1234 Main Street',
  recipientZip: '90210',
  addressType: 'RESIDENTIAL',
  currency: 'USD',
  omsStatus: 'PENDING_SUBMIT',
  wmsStatus: 'NOT_SYNCED',
  interceptionStatus: 'NONE',
  reviewed: false,
  actualWeightKg: null,
  labelFileRef: null,
  waveId: null,
  createdAt: '2026-12-07T01:00:00',
}

type SubmitBehavior =
  { kind: 'insufficient' } | { kind: 'limit' } | { kind: 'submitted' } | { kind: 'truncation' }

function stubFetch(behavior: SubmitBehavior, opts?: { twoProducts?: boolean }) {
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
    const url = input
    if (url.includes('/api/oms/outbound-orders/selectable-products')) {
      return jsonResponse(
        ok(
          opts?.twoProducts
            ? [
                { productId: 101, sku: 'MUSETESTSKU01', availableQty: 7 },
                { productId: 102, sku: 'MUSETESTSKU02', availableQty: 5 },
              ]
            : [{ productId: 101, sku: 'MUSETESTSKU01', availableQty: 7 }],
        ),
      )
    }
    if (url.includes('/api/oms/outbound-orders/9/confirm-truncation')) {
      return jsonResponse(
        ok({ ...ORDER_DTO, omsStatus: 'WAREHOUSE_PROCESSING', wmsStatus: 'PENDING' }),
      )
    }
    if (url.includes('/api/oms/outbound-orders/9/submit')) {
      if (behavior.kind === 'insufficient') {
        return jsonResponse(
          {
            code: 'ORDERABLE_INSUFFICIENT',
            message:
              '可下单金额 31.6000 不足以覆盖本单试算金额 112.0000 USD（提交时按试算金额校验，D0007 口径），已拦截提交',
            data: null,
          },
          400,
        )
      }
      if (behavior.kind === 'limit') {
        return jsonResponse(
          {
            code: 'ORDER_LIMIT_EXCEEDED',
            message: '本单试算金额 112.0000 USD 超过限制下单金额 50.0000，已拦截提交',
            data: null,
          },
          400,
        )
      }
      if (behavior.kind === 'truncation') {
        return jsonResponse(
          ok({
            outcome: 'TRUNCATION_CONFIRMATION_REQUIRED',
            truncations: [
              { productId: 101, sku: 'MUSETESTSKU01', requestedQty: 10, availableQty: 7 },
            ],
            message: '存在超量行，须确认截断',
          }),
        )
      }
      return jsonResponse(
        ok({ outcome: 'SUBMITTED', truncations: [], message: '提交成功：库存已锁定' }),
      )
    }
    if (
      url.endsWith('/api/oms/outbound-orders?account=musetest') ||
      url.includes('/api/oms/outbound-orders?')
    ) {
      // 建单 POST 回订单实体；列表 GET（v1.0.20 行形状为视图行 {order, waveCode}）
      // 本文件聚焦建单/提交，列表回空集（建单走本地 unshift 呈现，不依赖列表重拉）
      if (init?.method === 'POST') return jsonResponse(ok(ORDER_DTO))
      return jsonResponse(ok([]))
    }
    throw new Error(`未预期的请求: ${url} ${init?.method}`)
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

function bodyButton(text: string, scope: HTMLElement = document.body): HTMLButtonElement {
  const btn = [...scope.querySelectorAll('button')].find((b) => b.textContent === text)
  if (!btn) throw new Error(`未找到按钮: ${text}`)
  return btn as HTMLButtonElement
}

/** 经真实 UI 路径建一单：打开弹窗 → 选产品 → 填邮编 → 确认建单 */
async function createOrderViaDialog(wrapper: Awaited<ReturnType<typeof mountPage>>) {
  bodyButton('新建出库单', wrapper.element as HTMLElement).click()
  await settle()
  const productSelect = document.body.querySelector<HTMLElement>(
    '[data-testid="oms-outbound-line-product-select-0"]',
  )
  productSelect?.click()
  await settle()
  const item = [...document.body.querySelectorAll('.el-select-dropdown__item')].find((i) =>
    (i.textContent ?? '').includes('MUSETESTSKU01'),
  )
  if (!item) throw new Error('产品下拉未出现 MUSETESTSKU01（selectable-products 未生效）')
  ;(item as HTMLElement).click()
  await settle()
  const zipInput = document.body.querySelector<HTMLInputElement>(
    '[data-testid="oms-outbound-recipient-zip-input"]',
  )
  if (!zipInput) throw new Error('未找到邮编输入')
  zipInput.value = '90210'
  zipInput.dispatchEvent(new Event('input', { bubbles: true }))
  await settle()
  await wrapper.find('[data-testid="oms-outbound-dialog-confirm"]').trigger('click')
  await settle()
}

beforeEach(() => {
  configureApi({
    mode: 'real',
    baseUrl: 'http://api.test',
    tenantId: '7',
    context: { customerId: 11, warehouseId: 21 },
  })
  seedSession({ account: 'musetest' })
  // 管理员会话菜单装配全量直通（D-48-01 页面门 real 读装配集，夹具须含本页节点）
  session.result!.menus = [
    { code: 'oms.warehouse-service.outbound', title: '小包出库单', path: '/service/outbound' },
  ]
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMS 出库联调 real 模式（D0007 前端侧呈现）', { timeout: 30000 }, () => {
  it('建单：请求路径/account/数值 ID/行内容与契约对齐，单据回显待提交', async () => {
    const fetchMock = stubFetch({ kind: 'submitted' })
    const wrapper = await mountPage(OutboundView)
    await createOrderViaDialog(wrapper)
    const createCall = fetchMock.mock.calls.find(
      ([url, init]) =>
        url.includes('/api/oms/outbound-orders') &&
        init?.method === 'POST' &&
        !url.includes('submit'),
    )
    expect(createCall?.[0]).toBe('http://api.test/api/oms/outbound-orders?account=musetest')
    const body = JSON.parse(String(createCall?.[1]?.body)) as {
      customerId: number
      warehouseId: number
      lines: { productId: number; qty: number }[]
    }
    expect(body.customerId).toBe(11)
    expect(body.warehouseId).toBe(21)
    expect(body.lines).toEqual([{ productId: 101, qty: 1 }])
    expect(wrapper.text()).toContain('OBS2612070001')
    expect(wrapper.text()).toContain('待提交')
  })

  it('建单多行（契约 OMS v1.0.23）：加行选第二产品，请求体 lines 按行序下发两行', async () => {
    const fetchMock = stubFetch({ kind: 'submitted' }, { twoProducts: true })
    const wrapper = await mountPage(OutboundView)
    bodyButton('新建出库单', wrapper.element as HTMLElement).click()
    await settle()
    // 经 aria-controls 定位该 select 自己的 popper（多 select 时下拉项须按 popper 定界，
    // 沿 exception-parcels-real-api 先例），避免命中其他 select 残留的下拉项
    const openPopper = async (selectTestid: string) => {
      const select = document.body.querySelector<HTMLElement>(`[data-testid="${selectTestid}"]`)
      if (!select) throw new Error(`未找到 select: ${selectTestid}`)
      const popperId = select.querySelector('input')?.getAttribute('aria-controls')
      select.click()
      await settle()
      const popper = popperId ? document.getElementById(popperId) : null
      if (!popper) throw new Error(`未找到下拉 popper: ${selectTestid}`)
      return popper
    }
    const pickIn = (popper: HTMLElement, text: string) => {
      const item = [...popper.querySelectorAll<HTMLElement>('.el-select-dropdown__item')].find(
        (i) => (i.textContent ?? '').includes(text),
      )
      if (!item) throw new Error(`下拉未出现选项：${text}`)
      return item
    }
    // 第一行选 SKU01
    pickIn(await openPopper('oms-outbound-line-product-select-0'), 'MUSETESTSKU01').click()
    await settle()
    // 加行 → 第二行出现；第一行已选的 SKU01 在第二行下拉中禁用（源头防重复）
    await wrapper.find('[data-testid="oms-outbound-line-add"]').trigger('click')
    await settle()
    expect(
      document.body.querySelector('[data-testid="oms-outbound-line-product-select-1"]'),
    ).not.toBeNull()
    const popper2 = await openPopper('oms-outbound-line-product-select-1')
    expect(pickIn(popper2, 'MUSETESTSKU01').classList.contains('is-disabled')).toBe(true)
    pickIn(popper2, 'MUSETESTSKU02').click()
    await settle()
    // 第二行数量改 3
    const qtyInput = document.body.querySelector<HTMLInputElement>(
      '[data-testid="oms-outbound-line-qty-input-1"] input',
    )
    if (!qtyInput) throw new Error('未找到第二行数量输入')
    qtyInput.value = '3'
    qtyInput.dispatchEvent(new Event('input', { bubbles: true }))
    qtyInput.dispatchEvent(new Event('change', { bubbles: true }))
    await settle()
    // 邮编 + 确认
    const zipInput = document.body.querySelector<HTMLInputElement>(
      '[data-testid="oms-outbound-recipient-zip-input"]',
    )
    if (!zipInput) throw new Error('未找到邮编输入')
    zipInput.value = '90210'
    zipInput.dispatchEvent(new Event('input', { bubbles: true }))
    await settle()
    await wrapper.find('[data-testid="oms-outbound-dialog-confirm"]').trigger('click')
    await settle()
    const createCall = fetchMock.mock.calls.find(
      ([url, init]) =>
        url.includes('/api/oms/outbound-orders') &&
        init?.method === 'POST' &&
        !url.includes('submit'),
    )
    const body = JSON.parse(String(createCall?.[1]?.body)) as {
      lines: { productId: number; qty: number }[]
    }
    expect(body.lines).toEqual([
      { productId: 101, qty: 1 },
      { productId: 102, qty: 3 },
    ])
    expect(wrapper.text()).toContain('OBS2612070001')
  })

  it('提交被可下单门槛拦截：ORDERABLE_INSUFFICIENT + 试算/可下单双金额在页内明示', async () => {
    stubFetch({ kind: 'insufficient' })
    const wrapper = await mountPage(OutboundView)
    await createOrderViaDialog(wrapper)
    await wrapper.find('[data-testid="oms-outbound-row-submit-OBS2612070001"]').trigger('click')
    await settle()
    const alert = wrapper.find('[data-testid="oms-outbound-submit-error"]')
    expect(alert.exists()).toBe(true)
    expect(alert.text()).toContain('[ORDERABLE_INSUFFICIENT]')
    expect(alert.text()).toContain('可下单金额 31.6000')
    expect(alert.text()).toContain('试算金额 112.0000 USD')
    // 订单未被误推进，仍待提交
    const row = wrapper.findAll('tr').find((r) => r.text().includes('OBS2612070001'))
    expect(row?.text()).toContain('待提交')
  })

  it('提交被限额拦截：ORDER_LIMIT_EXCEEDED + 试算/限额双金额在页内明示', async () => {
    stubFetch({ kind: 'limit' })
    const wrapper = await mountPage(OutboundView)
    await createOrderViaDialog(wrapper)
    await wrapper.find('[data-testid="oms-outbound-row-submit-OBS2612070001"]').trigger('click')
    await settle()
    const alert = wrapper.find('[data-testid="oms-outbound-submit-error"]')
    expect(alert.exists()).toBe(true)
    expect(alert.text()).toContain('[ORDER_LIMIT_EXCEEDED]')
    expect(alert.text()).toContain('试算金额 112.0000 USD')
    expect(alert.text()).toContain('限制下单金额 50.0000')
  })

  it('截断确认：双值明示（请求 10 / 可用 7）确认后走 confirm-truncation 并推进', async () => {
    const fetchMock = stubFetch({ kind: 'truncation' })
    const wrapper = await mountPage(OutboundView)
    await createOrderViaDialog(wrapper)
    await wrapper.find('[data-testid="oms-outbound-row-submit-OBS2612070001"]').trigger('click')
    await settle()
    const box = document.body.querySelector('.el-message-box')
    expect(box?.textContent).toContain('请求 10')
    expect(box?.textContent).toContain('可用 7')
    bodyButton('确认截断并提交').click()
    await settle()
    const confirmCall = fetchMock.mock.calls.find(([url]) => url.includes('confirm-truncation'))
    expect(confirmCall?.[0]).toContain(
      '/api/oms/outbound-orders/9/confirm-truncation?account=musetest',
    )
    const row = wrapper.findAll('tr').find((r) => r.text().includes('OBS2612070001'))
    expect(row?.text()).toContain('仓库处理中')
  })

  it('提交成功：状态推进为仓库处理中', async () => {
    stubFetch({ kind: 'submitted' })
    const wrapper = await mountPage(OutboundView)
    await createOrderViaDialog(wrapper)
    await wrapper.find('[data-testid="oms-outbound-row-submit-OBS2612070001"]').trigger('click')
    await settle()
    const row = wrapper.findAll('tr').find((r) => r.text().includes('OBS2612070001'))
    expect(row?.text()).toContain('仓库处理中')
    expect(wrapper.find('[data-testid="oms-outbound-submit-error"]').exists()).toBe(false)
  })
})
