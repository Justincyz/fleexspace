import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { VueWrapper } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import DefectiveDisposalView from '../views/DefectiveDisposalView.vue'
import ReturnsView from '../views/ReturnsView.vue'
import { mountPage, seedSession } from './helpers'
import { flushPromises } from '@vue/test-utils'
import { nextTick } from 'vue'

async function settle(ms = 60) {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, ms))
  await flushPromises()
  await nextTick()
}

/**
 * 处置簇页面 · real 模式契约形状 stub（处置簇接线包 2026-12-08，D0010，
 * 契约 WMS v1.0.16）：
 * - 处置状态集由 GET /disposition-states 动态下发（含自定义态），新增 POST /
 *   启停 PUT 在客户端边界断言；
 * - 弃置单列表按 warehouseId 拉取并目录回填呈现；审批 POST /approve 后回填
 *   feeDocNo；申请未确认的 400 DESTRUCTION_APPROVAL_REQUIRED 原文落点；
 * - 退件次品处置：返修提交体形状、DISPOSE 400 原文 + 销毁申请三段链入口。
 */

type FetchFn = (input: string, init?: RequestInit) => Promise<Response>

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function ok<T>(data: T) {
  return { code: '0', message: 'ok', data }
}

const STATE_ROWS = [
  {
    id: 1,
    code: 'BRAND_NEW',
    name: '全新入库',
    actionType: 'PUTAWAY_POSITIVE',
    targetPart: 'GOOD',
    scope: 'RETURN_LINE',
    billingAction: null,
    destinationRequired: false,
    builtIn: true,
    enabled: true,
    sortOrder: 1,
  },
  {
    id: 2,
    code: 'REPAIR_RETURN',
    name: '返修商家',
    actionType: 'RETURN_TO_MERCHANT',
    targetPart: 'DEFECTIVE',
    scope: 'RETURN_LINE',
    billingAction: 'REPAIR_QTY',
    destinationRequired: true,
    builtIn: true,
    enabled: true,
    sortOrder: 2,
  },
  {
    id: 3,
    code: 'DISPOSE',
    name: '弃置',
    actionType: 'DISPOSE',
    targetPart: 'DEFECTIVE',
    scope: 'RETURN_LINE',
    billingAction: 'DISPOSED_QTY',
    destinationRequired: true,
    builtIn: true,
    enabled: true,
    sortOrder: 3,
  },
  {
    id: 9,
    code: 'DEFECTIVE_STOCK',
    name: '次品上架',
    actionType: 'PUTAWAY_DEFECTIVE',
    targetPart: 'DEFECTIVE',
    scope: 'RETURN_LINE',
    billingAction: null,
    destinationRequired: false,
    builtIn: false,
    enabled: true,
    sortOrder: 4,
  },
]

const DISPOSAL_ROW = {
  id: 7,
  docNo: 'DSP00000007',
  inventoryId: 2,
  customerId: 11,
  warehouseId: 21,
  productId: 31,
  locationId: 102,
  qty: 1,
  destination: '有资质回收商',
  remark: null,
  operator: 'wms-operator',
  approver: null,
  status: 'PENDING_APPROVAL',
  requestedAt: '2026-12-08T03:20:00Z',
  executedAt: null,
  feeDocNo: null,
}

let wrappers: VueWrapper[] = []

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', context: { warehouseId: 21 } })
})

afterEach(() => {
  wrappers.forEach((w) => w.unmount())
  wrappers = []
  document.body.innerHTML = ''
  resetApiConfig()
  vi.unstubAllGlobals()
})

function byTestId(id: string): HTMLElement {
  const el = document.body.querySelector(`[data-testid="${id}"]`)
  if (!el) throw new Error(`未找到 testid=${id}`)
  return el as HTMLElement
}

async function setInputValue(testId: string, value: string) {
  const root = byTestId(testId)
  const el = (
    root.matches('input, textarea') ? root : (root.querySelector('input, textarea') ?? root)
  ) as HTMLInputElement
  el.value = value
  el.dispatchEvent(new Event('input', { bubbles: true }))
  el.dispatchEvent(new Event('change', { bubbles: true }))
  await settle()
}

async function pickSelectOption(selectTestId: string, text: string) {
  const select = byTestId(selectTestId)
  select.dispatchEvent(new MouseEvent('mousedown', { bubbles: true }))
  select.dispatchEvent(new MouseEvent('click', { bubbles: true }))
  await settle(120)
  const dropdownId =
    select.querySelector('input')?.getAttribute('aria-controls') ??
    select.getAttribute('aria-controls')
  const scope: ParentNode = dropdownId
    ? (document.getElementById(dropdownId) ?? document.body)
    : document.body
  const items = [...scope.querySelectorAll('.el-select-dropdown__item')]
  const item = items.find((el) => el.textContent?.includes(text))
  if (!item) {
    throw new Error(
      `下拉 ${selectTestId} 未找到选项「${text}」，候选：${items.map((el) => el.textContent).join(' | ')}`,
    )
  }
  ;(item as HTMLElement).dispatchEvent(new MouseEvent('click', { bubbles: true }))
  await settle()
}

function directoriesFetch(extra?: (url: string, init?: RequestInit) => Response | null) {
  return vi.fn<FetchFn>(async (url, init) => {
    const handled = extra?.(url, init)
    if (handled) return handled
    if (url.includes('/api/wms/disposition-states')) return jsonResponse(ok(STATE_ROWS))
    if (url.includes('/api/wms/customers'))
      return jsonResponse(ok([{ id: 11, code: '5PAE001', name: 'MUSETEST-USD' }]))
    if (url.includes('/api/wms/products'))
      return jsonResponse(ok([{ id: 31, customerId: 11, sku: 'MUSETESTSKU01' }]))
    if (url.includes('/api/wms/locations'))
      return jsonResponse(
        ok([
          {
            id: 101,
            warehouseId: 21,
            zoneId: 201,
            zoneCode: 'MUSEZZ01',
            zoneType: 'POSITIVE',
            code: 'MUSEKW01',
            enabled: true,
            systemVirtual: false,
          },
          {
            id: 102,
            warehouseId: 21,
            zoneId: 202,
            zoneCode: 'MUSECZ01',
            zoneType: 'DEFECTIVE',
            code: 'MUSEKW02',
            enabled: true,
            systemVirtual: false,
          },
        ]),
      )
    if (url.includes('/api/wms/inventory/location-stock'))
      return jsonResponse(ok({ items: [], total: 0, page: 1, size: 200 }))
    if (url.includes('/api/wms/inventory/defective-disposals'))
      return jsonResponse(ok([DISPOSAL_ROW]))
    throw new Error(`未预期的请求：${url}`)
  })
}

describe('WMS 次品处理 real 模式（契约形状 stub）', () => {
  it('弃置队列：按 warehouseId 拉取并目录回填呈现；审批后回填 feeDocNo', async () => {
    seedSession()
    let approved = false
    const fetchFn = directoriesFetch((url, init) => {
      if (url.includes('/defective-disposals/7/approve') && init?.method === 'POST') {
        approved = true
        return jsonResponse(
          ok({
            ...DISPOSAL_ROW,
            status: 'EXECUTED',
            approver: 'wms-operator',
            feeDocNo: 'TR#2026120800007',
            executedAt: '2026-12-08T05:00:00Z',
          }),
        )
      }
      if (url.includes('/api/wms/inventory/defective-disposals') && approved) {
        return jsonResponse(
          ok([{ ...DISPOSAL_ROW, status: 'EXECUTED', feeDocNo: 'TR#2026120800007' }]),
        )
      }
      return null
    })
    vi.stubGlobal('fetch', fetchFn)
    wrappers.push(await mountPage(DefectiveDisposalView as never, { tab: 'disposals' }))
    const listCall = fetchFn.mock.calls.find((c) => String(c[0]).includes('defective-disposals?'))
    expect(String(listCall?.[0])).toContain('warehouseId=21')
    const text = document.body.textContent ?? ''
    expect(text).toContain('DSP00000007')
    expect(text).toContain('5PAE001')
    expect(text).toContain('MUSETESTSKU01')
    expect(text).toContain('MUSEKW02')

    byTestId('wms-disposition-row-approve-DSP00000007').click()
    await settle()
    expect(document.body.textContent).toContain('TR#2026120800007')
    expect(document.body.textContent).toContain('已执行')
  })

  it('申请未确认：后端 DESTRUCTION_APPROVAL_REQUIRED 原文落在申请区', async () => {
    seedSession()
    const fetchFn = directoriesFetch((url, init) => {
      if (url.endsWith('/api/wms/inventory/defective-disposals') && init?.method === 'POST') {
        return jsonResponse(
          {
            code: 'DESTRUCTION_APPROVAL_REQUIRED',
            message: '弃置为不可逆操作，须二次确认后提交审批（口径同销毁，D0010）',
            data: null,
          },
          400,
        )
      }
      if (url.includes('/api/wms/inventory/location-stock')) {
        return jsonResponse(
          ok({
            items: [
              {
                id: 2,
                customerId: 11,
                warehouseId: 21,
                productId: 31,
                locationId: 102,
                batchNo: null,
                expiryDate: null,
                quality: 'DEFECTIVE',
                qtyTotal: 1,
                qtyAvailable: 1,
                qtyLocked: 0,
                qtyInTransit: 0,
              },
            ],
            total: 1,
            page: 1,
            size: 200,
          }),
        )
      }
      return null
    })
    vi.stubGlobal('fetch', fetchFn)
    wrappers.push(await mountPage(DefectiveDisposalView as never, { tab: 'disposals' }))
    await pickSelectOption('wms-disposition-apply-row-select', 'MUSETESTSKU01')
    await setInputValue('wms-disposition-apply-destination-input', '有资质回收商')
    byTestId('wms-disposition-apply-submit').click()
    await settle()
    expect(byTestId('wms-disposition-apply-error').textContent).toContain(
      '[DESTRUCTION_APPROVAL_REQUIRED] 弃置为不可逆操作，须二次确认后提交审批（口径同销毁，D0010）',
    )
  })

  it('处置状态配置：列表动态下发含自定义态；新增 POST 体、停用 PUT 体逐字', async () => {
    seedSession()
    const fetchFn = directoriesFetch((url, init) => {
      if (url.endsWith('/api/wms/disposition-states') && init?.method === 'POST') {
        return jsonResponse(ok({ ...STATE_ROWS[3], id: 10, code: 'GRADE_B', name: 'B 级处理' }))
      }
      if (url.includes('/api/wms/disposition-states/') && init?.method === 'PUT') {
        return jsonResponse(ok({ ...STATE_ROWS[2], enabled: false }))
      }
      return null
    })
    vi.stubGlobal('fetch', fetchFn)
    wrappers.push(await mountPage(DefectiveDisposalView as never, { tab: 'states' }))
    const text = document.body.textContent ?? ''
    expect(text).toContain('DEFECTIVE_STOCK')
    expect(text).toContain('次品上架')

    byTestId('wms-disposition-states-create').click()
    await settle()
    await setInputValue('wms-disposition-state-create-code-input', 'GRADE_B')
    await setInputValue('wms-disposition-state-create-name-input', 'B 级处理')
    byTestId('wms-disposition-state-create-confirm').click()
    await settle()
    const postCall = fetchFn.mock.calls.find(
      (c) => String(c[0]).endsWith('/api/wms/disposition-states') && c[1]?.method === 'POST',
    )
    expect(postCall).toBeTruthy()
    expect(JSON.parse(String(postCall![1]?.body))).toMatchObject({
      code: 'GRADE_B',
      name: 'B 级处理',
      actionType: 'PUTAWAY_DEFECTIVE',
      targetPart: 'DEFECTIVE',
      scope: 'RETURN_LINE',
    })

    byTestId('wms-disposition-states-row-enabled-DISPOSE').click()
    await settle()
    const putCall = fetchFn.mock.calls.find(
      (c) => String(c[0]).includes('/api/wms/disposition-states/3') && c[1]?.method === 'PUT',
    )
    expect(putCall).toBeTruthy()
    expect(JSON.parse(String(putCall![1]?.body))).toEqual({ enabled: false })
  })

  it('处置状态配置（两面）：scope 筛选走服务端 ?scope=；异常件面建态 POST 透传 scope + RESTORE', async () => {
    seedSession()
    const excRows = [
      {
        id: 11,
        code: 'EXC_TO_DEFECTIVE',
        name: '转次品',
        actionType: 'PUTAWAY_DEFECTIVE',
        targetPart: 'DEFECTIVE',
        scope: 'EXCEPTION_PARCEL',
        billingAction: null,
        destinationRequired: false,
        builtIn: true,
        enabled: true,
        sortOrder: 11,
      },
      {
        id: 14,
        code: 'EXC_RESTORED',
        name: '移除异常恢复',
        actionType: 'RESTORE',
        targetPart: 'DEFECTIVE',
        scope: 'EXCEPTION_PARCEL',
        billingAction: null,
        destinationRequired: false,
        builtIn: true,
        enabled: true,
        sortOrder: 14,
      },
    ]
    const fetchFn = directoriesFetch((url, init) => {
      if (url.includes('/api/wms/disposition-states')) {
        if (init?.method === 'POST') {
          const body = JSON.parse(String(init.body)) as Record<string, unknown>
          return jsonResponse(ok({ id: 21, builtIn: false, enabled: true, ...body }))
        }
        if (url.includes('scope=EXCEPTION_PARCEL')) return jsonResponse(ok(excRows))
        if (url.includes('scope=RETURN_LINE')) return jsonResponse(ok(STATE_ROWS))
        return jsonResponse(ok([...STATE_ROWS, ...excRows]))
      }
      return null
    })
    vi.stubGlobal('fetch', fetchFn)
    wrappers.push(await mountPage(DefectiveDisposalView as never, { tab: 'states' }))
    // 未筛选：两面同表呈现（适用面列区分）
    let text = document.body.textContent ?? ''
    expect(text).toContain('BRAND_NEW')
    expect(text).toContain('EXC_TO_DEFECTIVE')
    expect(text).toContain('退货处置面')
    expect(text).toContain('异常件处置面')
    // 筛选异常件面：经后端 ?scope= 重拉，退货面状态离表
    await pickSelectOption('wms-disposition-states-scope-filter', '异常件处置面')
    const scopedCall = fetchFn.mock.calls.find((c) =>
      String(c[0]).includes('disposition-states?scope=EXCEPTION_PARCEL'),
    )
    expect(scopedCall).toBeTruthy()
    text = document.body.textContent ?? ''
    expect(text).toContain('EXC_RESTORED')
    expect(text).not.toContain('BRAND_NEW')
    // 在异常件面筛选下新增：默认建在该面；选 RESTORE 动作，POST 体逐字带 scope
    byTestId('wms-disposition-states-create').click()
    await settle()
    await setInputValue('wms-disposition-state-create-code-input', 'EXC_HOLD')
    await setInputValue('wms-disposition-state-create-name-input', '暂存待客户确认')
    await pickSelectOption('wms-disposition-state-create-action-select', '移除异常恢复')
    byTestId('wms-disposition-state-create-confirm').click()
    await settle()
    const postCall = fetchFn.mock.calls.find(
      (c) => String(c[0]).endsWith('/api/wms/disposition-states') && c[1]?.method === 'POST',
    )
    expect(postCall).toBeTruthy()
    expect(JSON.parse(String(postCall![1]?.body))).toMatchObject({
      code: 'EXC_HOLD',
      name: '暂存待客户确认',
      actionType: 'RESTORE',
      targetPart: 'DEFECTIVE',
      scope: 'EXCEPTION_PARCEL',
    })
    expect(document.body.textContent).toContain('EXC_HOLD')
  })
})

describe('WMS 退件次品处置 real 模式（契约形状 stub）', () => {
  it('返修：状态动态下发、去向呈现，提交体逐字（dispositionCode + destination）', async () => {
    seedSession()
    const fetchFn = directoriesFetch((url, init) => {
      if (url.includes('/process-defective') && init?.method === 'POST') {
        return jsonResponse(
          ok({
            id: 5,
            docNo: 'RT2612080001',
            type: 'RETURN',
            customerId: 11,
            warehouseId: 21,
            trackingNo: 'MUSETEST-RT-01',
            status: 'PROCESSED',
            arrivalStatus: 'ARRIVED',
          }),
        )
      }
      return null
    })
    vi.stubGlobal('fetch', fetchFn)
    wrappers.push(await mountPage(ReturnsView as never, { tab: 'defective' }))
    await setInputValue('wms-returns-defective-order-id-input', '5')
    await setInputValue('wms-returns-defective-line-id-input', '51')
    await pickSelectOption('wms-returns-defective-state-select', '返修商家')
    await setInputValue('wms-returns-defective-destination-input', '商家售后仓')
    byTestId('wms-returns-defective-submit').click()
    await settle()
    const call = fetchFn.mock.calls.find((c) => String(c[0]).includes('/process-defective'))
    expect(String(call?.[0])).toBe('http://api.test/api/wms/return-orders/5/process-defective')
    expect(JSON.parse(String(call![1]?.body))).toEqual({
      lineId: 51,
      dispositionCode: 'REPAIR_RETURN',
      locationId: null,
      destination: '商家售后仓',
    })
    expect(byTestId('wms-returns-defective-result').textContent).toContain('RT2612080001')
    // 退货面只按 RETURN_LINE 拉取处置状态（异常件面状态不串扰，§56）
    const statesCall = fetchFn.mock.calls.find((c) => String(c[0]).includes('/disposition-states'))
    expect(String(statesCall?.[0])).toBe(
      'http://api.test/api/wms/disposition-states?scope=RETURN_LINE',
    )
  })

  it('自定义态（次品上架）呈现库位选择并回传 locationId', async () => {
    seedSession()
    const fetchFn = directoriesFetch((url, init) => {
      if (url.includes('/process-defective') && init?.method === 'POST') {
        return jsonResponse(
          ok({
            id: 5,
            docNo: 'RT2612080001',
            type: 'RETURN',
            customerId: 11,
            warehouseId: 21,
            trackingNo: 'MUSETEST-RT-01',
            status: 'PROCESSED',
            arrivalStatus: 'ARRIVED',
          }),
        )
      }
      return null
    })
    vi.stubGlobal('fetch', fetchFn)
    wrappers.push(await mountPage(ReturnsView as never, { tab: 'defective' }))
    await setInputValue('wms-returns-defective-order-id-input', '5')
    await setInputValue('wms-returns-defective-line-id-input', '51')
    await pickSelectOption('wms-returns-defective-state-select', '次品上架')
    await pickSelectOption('wms-returns-defective-location-select', 'MUSEKW02')
    byTestId('wms-returns-defective-submit').click()
    await settle()
    const call = fetchFn.mock.calls.find((c) => String(c[0]).includes('/process-defective'))
    expect(JSON.parse(String(call![1]?.body))).toEqual({
      lineId: 51,
      dispositionCode: 'DEFECTIVE_STOCK',
      locationId: 102,
      destination: null,
    })
  })

  it('DISPOSE：400 原文呈现 + 销毁申请入口走 request-destruction', async () => {
    seedSession()
    const fetchFn = directoriesFetch((url, init) => {
      if (url.includes('/process-defective') && init?.method === 'POST') {
        return jsonResponse(
          {
            code: 'VALIDATION_FAILED',
            message: '弃置须走二次确认 + 审批流程（requestDestruction），不可直接处置',
            data: null,
          },
          400,
        )
      }
      if (url.includes('/request-destruction') && init?.method === 'POST') {
        return jsonResponse(
          ok({
            id: 3,
            returnOrderId: 5,
            returnLineId: 51,
            locationId: 102,
            qty: 1,
            operator: 'wms-operator',
            approver: null,
            status: 'PENDING_APPROVAL',
            requestedAt: '2026-12-08T03:30:00Z',
            executedAt: null,
          }),
        )
      }
      return null
    })
    vi.stubGlobal('fetch', fetchFn)
    wrappers.push(await mountPage(ReturnsView as never, { tab: 'defective' }))
    await setInputValue('wms-returns-defective-order-id-input', '5')
    await setInputValue('wms-returns-defective-line-id-input', '51')
    await pickSelectOption('wms-returns-defective-state-select', '弃置')
    await setInputValue('wms-returns-defective-destination-input', '销毁场')
    byTestId('wms-returns-defective-submit').click()
    await settle()
    expect(byTestId('wms-returns-defective-error').textContent).toContain(
      '弃置须走二次确认 + 审批流程（requestDestruction），不可直接处置',
    )
    await pickSelectOption('wms-returns-defective-destroy-location-select', 'MUSEKW02')
    byTestId('wms-returns-defective-destroy-confirm-checkbox').click()
    await settle()
    byTestId('wms-returns-defective-destroy-submit').click()
    await settle()
    const destroyCall = fetchFn.mock.calls.find((c) =>
      String(c[0]).includes('/request-destruction'),
    )
    expect(JSON.parse(String(destroyCall![1]?.body))).toEqual({
      lineId: 51,
      locationId: 102,
      confirmed: true,
    })
    expect(byTestId('wms-returns-defective-destroy-result').textContent).toContain(
      'PENDING_APPROVAL',
    )
  })
})
