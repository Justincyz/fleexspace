import { afterEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises, type VueWrapper } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import ReceivingView from '../views/ReceivingView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 深挖二十二轮·WMS 收货 real 整包接线（契约 WMS v1.0.30）：
 * 输入为累计实收、提交换算增量 delta（>0 入 lines、=0 省略、<0 本地拦截）；
 * 提交只调 receive、完成收货单独调 finish-receiving（两步式）；超收开关
 * real 只读回读设置、confirmOverReceipt=二次确认下发；错误落提交错误区
 * 原文；目录失败落页错误区且刷新失败保留旧目录；双击守卫防双倍增量。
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
function maybeTestId(id: string): HTMLElement | null {
  return document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
}

interface LineState {
  id: number
  productId: number
  forecastQty: number
  receivedQty: number
}
interface FakeOpts {
  status?: string
  lines?: LineState[]
  blockedReason?: string | null
  allowOverReceipt?: boolean
  receiveError?: { code: string; message: string }
  /** 第 N 次客户目录请求起失败（1 起；缺省不失败） */
  failCustomersFromCall?: number
  failProductsFromCall?: number
  /** receive 在途闸门（双击守卫用） */
  receiveGate?: Promise<void>
  /** 详情在途闸门（详情未加载/竞态用） */
  detailGate?: Promise<void>
}

function stubServer(opts: FakeOpts = {}) {
  const state = {
    status: opts.status ?? 'RECEIVING',
    lines: (
      opts.lines ?? [
        { id: 71, productId: 61, forecastQty: 10, receivedQty: 7 },
        { id: 72, productId: 62, forecastQty: 5, receivedQty: 2 },
      ]
    ).map((l) => ({ ...l })),
    blockedReason: opts.blockedReason ?? null,
  }
  const calls: { url: string; method: string; body: unknown }[] = []
  let customerCalls = 0
  let productCalls = 0
  const orderDto = () => ({
    id: 41,
    tenantId: 7,
    docNo: 'IB2612070021',
    customerId: 11,
    warehouseId: 21,
    arrivalType: 'EXPRESS_PARCEL',
    loadingType: null,
    trackingNo: 'MUSETEST-TRK-101',
    stagingLocationId: null,
    expectedArrivalDate: null,
    status: state.status,
    hasAbnormal: false,
    blockedReason: state.blockedReason,
    createdAt: '2026-12-07T01:00:00',
  })
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
    const url = String(input)
    const method = init?.method ?? 'GET'
    calls.push({
      url,
      method,
      body: init?.body === undefined ? undefined : JSON.parse(String(init.body)),
    })
    if (url.includes('/api/wms/inbound-settings')) {
      return jsonResponse(ok({ warehouseId: 21, allowOverReceipt: opts.allowOverReceipt ?? true }))
    }
    if (url.endsWith('/api/wms/inbound-orders/receive')) {
      if (opts.receiveGate) await opts.receiveGate
      if (opts.receiveError) {
        return jsonResponse({ ...opts.receiveError, data: null }, 400)
      }
      const body = JSON.parse(String(init?.body)) as {
        lines: { lineId: number; qty: number }[]
      }
      for (const l of body.lines) {
        const line = state.lines.find((x) => x.id === l.lineId)
        if (line) line.receivedQty += l.qty
      }
      state.status = 'RECEIVING'
      return jsonResponse(ok(orderDto()))
    }
    if (url.endsWith('/api/wms/inbound-orders/41/finish-receiving')) {
      state.status = 'RECEIVED'
      return jsonResponse(ok(orderDto()))
    }
    if (url.includes('/api/wms/inbound-orders/41')) {
      if (opts.detailGate) await opts.detailGate
      return jsonResponse(
        ok({
          order: orderDto(),
          lines: state.lines.map((l) => ({ ...l, inboundOrderId: 41, putawayQty: 0 })),
          discrepancies: [],
        }),
      )
    }
    if (url.includes('/api/wms/inbound-orders')) {
      return jsonResponse(ok([orderDto()]))
    }
    if (url.includes('/api/wms/customers')) {
      customerCalls += 1
      if (opts.failCustomersFromCall && customerCalls >= opts.failCustomersFromCall) {
        return jsonResponse(
          { code: 'CUSTOMER_DIRECTORY_DOWN', message: '客户目录服务不可用', data: null },
          500,
        )
      }
      return jsonResponse(
        ok([
          {
            id: 11,
            code: '5PAE001',
            name: '5PAE001',
            company: '5PAE001',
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
          },
        ]),
      )
    }
    if (url.includes('/api/wms/products')) {
      productCalls += 1
      if (opts.failProductsFromCall && productCalls >= opts.failProductsFromCall) {
        return jsonResponse(
          { code: 'PRODUCT_DIRECTORY_DOWN', message: '产品目录服务不可用', data: null },
          500,
        )
      }
      return jsonResponse(
        ok(
          [61, 62].map((id) => ({
            id,
            customerId: 11,
            sku: `MUSETESTSKU${id}`,
            barcode: null,
            name: `测试产品${id}`,
            status: 'APPROVED',
            kind: 'NORMAL',
            retired: false,
            newPending: false,
          })),
        ),
      )
    }
    throw new Error(`未预期的请求: ${method} ${url}`)
  })
  vi.stubGlobal('fetch', fetchMock)
  return { state, calls }
}

async function mountReceiving(wrapperRef: { w?: VueWrapper }) {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
  seedSession()
  const wrapper = await mountPage(ReceivingView)
  wrapperRef.w = wrapper
  await settle()
  const row = wrapper.findAll('tr').find((r) => r.text().includes('IB2612070021'))
  if (!row) throw new Error('未找到入库单行')
  await row.trigger('click')
  await settle()
  return wrapper
}

async function setQty(lineId: number, value: number) {
  const input = byTestId(`wms-receiving-row-qty-input-${lineId}`).querySelector('input')
  if (!input) throw new Error(`未找到数量输入框: ${lineId}`)
  input.value = String(value)
  input.dispatchEvent(new Event('input', { bubbles: true }))
  input.dispatchEvent(new Event('change', { bubbles: true }))
  await settle()
}
function qtyValue(lineId: number): string {
  const input = byTestId(`wms-receiving-row-qty-input-${lineId}`).querySelector('input')
  return input?.value ?? ''
}
const receiveCalls = (calls: { url: string; body: unknown }[]) =>
  calls.filter((c) => c.url.endsWith('/api/wms/inbound-orders/receive'))
const finishCalls = (calls: { url: string; body: unknown }[]) =>
  calls.filter((c) => c.url.endsWith('/finish-receiving'))

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('深挖二十二轮·WMS 收货 real 接线', { timeout: 60000 }, () => {
  it('累计输入换算增量：>0 入 lines、=0 省略；成功重载后输入以新已收重置；开关只读回读', async () => {
    const { calls } = stubServer({ allowOverReceipt: true })
    const ref: { w?: VueWrapper } = {}
    const wrapper = await mountReceiving(ref)
    expect(maybeTestId('wms-receiving-real-note')).toBeNull()
    expect(wrapper.text()).toContain('累计实收')
    // 超收开关 real 只读回读设置（开启态、不可改）
    const sw = byTestId('wms-receiving-overage-switch')
    expect(sw.classList.contains('is-checked')).toBe(true)
    expect(sw.classList.contains('is-disabled')).toBe(true)
    // 预填为累计实收（已收 7 / 2）
    expect(qtyValue(71)).toBe('7')
    expect(qtyValue(72)).toBe('2')
    await setQty(71, 10)
    byTestId('wms-receiving-submit').click()
    await settle()
    expect(receiveCalls(calls)).toHaveLength(1)
    expect(receiveCalls(calls)[0]?.body).toEqual({
      orderId: 41,
      lines: [{ lineId: 71, qty: 3 }],
      confirmOverReceipt: false,
    })
    expect(finishCalls(calls)).toHaveLength(0)
    // 重载列表+详情后输入重置为新已收
    expect(qtyValue(71)).toBe('10')
    expect(qtyValue(72)).toBe('2')
    expect(maybeTestId('wms-receiving-submit-error')).toBeNull()
  })

  it('全零增量不发请求并明示无新增量', async () => {
    const { calls } = stubServer()
    const ref: { w?: VueWrapper } = {}
    await mountReceiving(ref)
    byTestId('wms-receiving-submit').click()
    await settle()
    expect(receiveCalls(calls)).toHaveLength(0)
    expect(byTestId('wms-receiving-submit-error').textContent).toContain('无新增量')
  })

  it('调减本地拦截明示（无调减端点），不发请求', async () => {
    const { calls } = stubServer()
    const ref: { w?: VueWrapper } = {}
    await mountReceiving(ref)
    await setQty(71, 5)
    byTestId('wms-receiving-submit').click()
    await settle()
    expect(receiveCalls(calls)).toHaveLength(0)
    const err = byTestId('wms-receiving-submit-error').textContent ?? ''
    expect(err).toContain('MUSETESTSKU61')
    expect(err).toContain('调减')
  })

  it('全零收货（整单未到）本地明示拦截，不发请求', async () => {
    const { calls } = stubServer({
      status: 'SUBMITTED',
      lines: [{ id: 71, productId: 61, forecastQty: 10, receivedQty: 0 }],
    })
    const ref: { w?: VueWrapper } = {}
    await mountReceiving(ref)
    expect(qtyValue(71)).toBe('0')
    byTestId('wms-receiving-submit').click()
    await settle()
    expect(receiveCalls(calls)).toHaveLength(0)
    expect(byTestId('wms-receiving-submit-error').textContent).toContain('整单未到')
  })

  it('超收二次确认下发 confirmOverReceipt，成功后清二次确认', async () => {
    const { calls } = stubServer({ allowOverReceipt: true })
    const ref: { w?: VueWrapper } = {}
    await mountReceiving(ref)
    await setQty(71, 12)
    const checkbox = byTestId('wms-receiving-overage-confirm').querySelector('input')
    checkbox?.click()
    await settle()
    byTestId('wms-receiving-submit').click()
    await settle()
    expect(receiveCalls(calls)[0]?.body).toEqual({
      orderId: 41,
      lines: [{ lineId: 71, qty: 5 }],
      confirmOverReceipt: true,
    })
    const after = byTestId('wms-receiving-overage-confirm').querySelector('input')
    expect(after?.checked).toBe(false)
  })

  it('finish 门控：submitted 不可完成、receiving 两步确认后调 finish（无业务 body），完成后双禁用', async () => {
    const submitted = stubServer({ status: 'SUBMITTED' })
    const ref: { w?: VueWrapper } = {}
    await mountReceiving(ref)
    expect((byTestId('wms-receiving-submit') as HTMLButtonElement).disabled).toBe(false)
    expect((byTestId('wms-receiving-finish') as HTMLButtonElement).disabled).toBe(true)
    expect(finishCalls(submitted.calls)).toHaveLength(0)
    ref.w?.unmount()
    document.body.innerHTML = ''

    const receiving = stubServer({ status: 'RECEIVING' })
    await mountReceiving(ref)
    expect((byTestId('wms-receiving-finish') as HTMLButtonElement).disabled).toBe(false)
    byTestId('wms-receiving-finish').click()
    await settle()
    // 第一步只出确认提示（生成差异/上架单），不发请求
    expect(finishCalls(receiving.calls)).toHaveLength(0)
    expect(byTestId('wms-receiving-finish').textContent).toContain('生成差异')
    byTestId('wms-receiving-finish').click()
    await settle()
    expect(finishCalls(receiving.calls)).toHaveLength(1)
    expect(finishCalls(receiving.calls)[0]?.url).toBe(
      'http://api.test/api/wms/inbound-orders/41/finish-receiving',
    )
    expect(finishCalls(receiving.calls)[0]?.body).toEqual({})
    // 重载后状态 RECEIVED：提交与完成均禁用并明示
    expect((byTestId('wms-receiving-submit') as HTMLButtonElement).disabled).toBe(true)
    expect((byTestId('wms-receiving-finish') as HTMLButtonElement).disabled).toBe(true)
    expect(ref.w?.text()).toContain('不可提交收货')
  })

  it('后端错误原文落提交错误区；单头 blockedReason 映射呈现', async () => {
    const { calls } = stubServer({
      status: 'SUBMITTED',
      lines: [{ id: 71, productId: 61, forecastQty: 10, receivedQty: 0 }],
      blockedReason: '产品 MUSETESTSKU61 未完成新品维护，收货阻塞（待 WMS 新品维护）',
      receiveError: {
        code: 'NEW_PRODUCT_MAINTENANCE_REQUIRED',
        message: '产品 MUSETESTSKU61 未完成新品维护，收货阻塞（待 WMS 新品维护）',
      },
    })
    const ref: { w?: VueWrapper } = {}
    const wrapper = await mountReceiving(ref)
    expect(wrapper.text()).toContain('收货阻塞')
    await setQty(71, 10)
    byTestId('wms-receiving-submit').click()
    await settle()
    expect(receiveCalls(calls)).toHaveLength(1)
    const err = byTestId('wms-receiving-submit-error').textContent ?? ''
    expect(err).toContain('NEW_PRODUCT_MAINTENANCE_REQUIRED')
    expect(err).toContain('未完成新品维护')
  })

  it('双击守卫：receive 在途禁用提交/完成/输入，只发一次（无幂等键防双倍增量）', async () => {
    let release: (() => void) | undefined
    const gate = new Promise<void>((resolve) => {
      release = resolve
    })
    const { calls } = stubServer({ receiveGate: gate })
    const ref: { w?: VueWrapper } = {}
    await mountReceiving(ref)
    await setQty(71, 9)
    byTestId('wms-receiving-submit').click()
    await settle()
    expect((byTestId('wms-receiving-submit') as HTMLButtonElement).disabled).toBe(true)
    expect((byTestId('wms-receiving-finish') as HTMLButtonElement).disabled).toBe(true)
    const input = byTestId('wms-receiving-row-qty-input-71').querySelector('input')
    expect(input?.disabled).toBe(true)
    byTestId('wms-receiving-submit').click()
    await settle()
    release?.()
    await settle()
    expect(receiveCalls(calls)).toHaveLength(1)
    expect(receiveCalls(calls)[0]?.body).toEqual({
      orderId: 41,
      lines: [{ lineId: 71, qty: 2 }],
      confirmOverReceipt: false,
    })
  })

  it('详情未加载完成禁止提交', async () => {
    let release: (() => void) | undefined
    const gate = new Promise<void>((resolve) => {
      release = resolve
    })
    stubServer({ detailGate: gate })
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
    seedSession()
    const wrapper = await mountPage(ReceivingView)
    await settle()
    const row = wrapper.findAll('tr').find((r) => r.text().includes('IB2612070021'))
    await row?.trigger('click')
    await settle()
    expect((byTestId('wms-receiving-submit') as HTMLButtonElement).disabled).toBe(true)
    expect((byTestId('wms-receiving-finish') as HTMLButtonElement).disabled).toBe(true)
    release?.()
    await settle()
    expect((byTestId('wms-receiving-submit') as HTMLButtonElement).disabled).toBe(false)
  })

  it('目录失败落页错误区不吞空；刷新失败保留旧目录', async () => {
    // 首载客户目录即失败：列表仍呈现、错误区明示目录失败原文
    stubServer({ failCustomersFromCall: 1, failProductsFromCall: 1 })
    const ref: { w?: VueWrapper } = {}
    const wrapper = await mountReceiving(ref)
    const err = byTestId('wms-receiving-error').textContent ?? ''
    expect(err).toContain('客户目录')
    expect(err).toContain('CUSTOMER_DIRECTORY_DOWN')
    expect(err).toContain('产品目录')
    expect(err).toContain('PRODUCT_DIRECTORY_DOWN')
    expect(wrapper.text()).toContain('IB2612070021')
    ref.w?.unmount()
    document.body.innerHTML = ''

    // 首载成功、提交后重载目录失败：旧目录保留（客户代码不回落数值 ID）
    stubServer({ failCustomersFromCall: 2, failProductsFromCall: 2 })
    const wrapper2 = await mountReceiving(ref)
    expect(wrapper2.text()).toContain('5PAE001')
    await setQty(71, 8)
    byTestId('wms-receiving-submit').click()
    await settle()
    expect(byTestId('wms-receiving-error').textContent).toContain('CUSTOMER_DIRECTORY_DOWN')
    expect(byTestId('wms-receiving-error').textContent).toContain('PRODUCT_DIRECTORY_DOWN')
    expect(wrapper2.text()).toContain('5PAE001')
    // 旧产品目录保留：详情行 SKU 不回落数值 ID
    expect(wrapper2.text()).toContain('MUSETESTSKU61')
  })

  it('切换单据竞态：过期详情响应不覆盖当前选中单', async () => {
    let release: (() => void) | undefined
    const gate = new Promise<void>((resolve) => {
      release = resolve
    })
    const dto = (id: number, docNo: string) => ({
      id,
      tenantId: 7,
      docNo,
      customerId: 11,
      warehouseId: 21,
      arrivalType: 'EXPRESS_PARCEL',
      loadingType: null,
      trackingNo: `TRK-${id}`,
      stagingLocationId: null,
      expectedArrivalDate: null,
      status: 'RECEIVING',
      hasAbnormal: false,
      blockedReason: null,
      createdAt: '2026-12-07T01:00:00',
    })
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/api/wms/inbound-settings')) {
          return jsonResponse(ok({ warehouseId: 21, allowOverReceipt: false }))
        }
        if (url.includes('/api/wms/inbound-orders/41')) {
          await gate
          return jsonResponse(
            ok({
              order: dto(41, 'IB2612070021'),
              lines: [
                {
                  id: 71,
                  inboundOrderId: 41,
                  productId: 61,
                  forecastQty: 10,
                  receivedQty: 7,
                  putawayQty: 0,
                },
              ],
              discrepancies: [],
            }),
          )
        }
        if (url.includes('/api/wms/inbound-orders/42')) {
          return jsonResponse(
            ok({
              order: dto(42, 'IB2612070022'),
              lines: [
                {
                  id: 81,
                  inboundOrderId: 42,
                  productId: 62,
                  forecastQty: 5,
                  receivedQty: 2,
                  putawayQty: 0,
                },
              ],
              discrepancies: [],
            }),
          )
        }
        if (url.includes('/api/wms/inbound-orders')) {
          return jsonResponse(ok([dto(41, 'IB2612070021'), dto(42, 'IB2612070022')]))
        }
        if (url.includes('/api/wms/customers')) {
          return jsonResponse(
            ok([
              {
                id: 11,
                code: '5PAE001',
                name: '5PAE001',
                company: '5PAE001',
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
              },
            ]),
          )
        }
        if (url.includes('/api/wms/products')) {
          return jsonResponse(
            ok(
              [61, 62].map((id) => ({
                id,
                customerId: 11,
                sku: `MUSETESTSKU${id}`,
                barcode: null,
                name: `测试产品${id}`,
                status: 'APPROVED',
                kind: 'NORMAL',
                retired: false,
                newPending: false,
              })),
            ),
          )
        }
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
    seedSession()
    const wrapper = await mountPage(ReceivingView)
    await settle()
    const row41 = wrapper.findAll('tr').find((r) => r.text().includes('IB2612070021'))
    await row41?.trigger('click')
    await settle()
    const row42 = wrapper.findAll('tr').find((r) => r.text().includes('IB2612070022'))
    await row42?.trigger('click')
    await settle()
    expect(qtyValue(81)).toBe('2')
    release?.()
    await settle()
    // 过期 41 详情丢弃：仍呈现 42 的行与输入，提交门控仍为 42 已加载
    expect(maybeTestId('wms-receiving-row-qty-input-71')).toBeNull()
    expect(qtyValue(81)).toBe('2')
    expect(wrapper.text()).toContain('收货录入 · IB2612070022')
    expect((byTestId('wms-receiving-submit') as HTMLButtonElement).disabled).toBe(false)
  })
})
