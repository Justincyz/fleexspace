import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import ExceptionsView from '../views/ExceptionsView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * WMS 异常件处理页 real 模式组件测试（契约 WMS v1.0.7，后端 backend/README §25.4；
 * 目录端点接线包 2026-12-08 升契约 WMS v1.0.12，后端 §35：详情 SKU 经产品目录
 * 回填、登记落点与处置次品库位改经库位目录下拉；处置数据驱动化升 v1.0.17，
 * 后端 §56：确认处置选项按处置状态配置集 EXCEPTION_PARCEL 面动态渲染、
 * confirm 下发 dispositionCode + destination、DISPOSE 选中明示三段链）：
 * 队列三来源汇集呈现（落点/关联单据/责任队列）、行内动作集按 source 分流、
 * type/status 筛选参数、登记必填校验与提交形状、销毁二次确认流
 * （未确认不提交 → confirmed=true → DESTRUCTION_PENDING → 审批关闭）、
 * 非法状态 400 文案原文落页内错误区、详情抽屉单据 + 全量留痕。
 * 以契约形状 stub fetch 在客户端边界断言；真后端联合实跑由 QA 下一轮做。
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

function customerDto(id: number, code: string) {
  return {
    id,
    code,
    name: code,
    company: code,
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
  }
}

function queueItem(overrides: Record<string, unknown>) {
  return {
    source: 'SITE_PARCEL',
    sourceId: 31,
    docNo: 'EX2612070001',
    type: 'DAMAGED',
    status: 'PENDING',
    queue: 'WMS_EXCEPTION',
    warehouseId: 21,
    customerId: 11,
    trackingNo: 'MUSETEST-TRK-201',
    productId: 61,
    qty: 2,
    locationId: 301,
    locationCode: 'MUSEKW01',
    refDocNo: 'IB2612060002',
    registeredAt: '2026-12-07T03:20:00Z',
    dispositionCode: null,
    ...overrides,
  }
}

const CLAIM_ITEM = queueItem({
  source: 'CLAIM_ORDER',
  sourceId: 7,
  docNo: 'IC2612010RS',
  type: 'UNCLAIMED',
  status: 'PENDING_CLAIM',
  queue: 'CLAIM',
  trackingNo: 'MUSETEST-CLAIM-S1',
  productId: null,
  qty: 1,
  refDocNo: 'IC2612010RS',
  registeredAt: '2026-11-30T00:00:00Z',
})
const DISC_ITEM = queueItem({
  source: 'INBOUND_DISCREPANCY',
  sourceId: 71,
  docNo: null,
  type: 'SHORTAGE',
  status: 'PENDING_CONFIRM',
  queue: 'DISCREPANCY_CONFIRM',
  trackingNo: null,
  qty: 3,
  registeredAt: '2026-12-04T02:10:00Z',
})

/** 处置状态配置集 stub（两面全集：退货面三态 + 异常件面四内置态 + 自定义必填去向态） */
function dispositionState(overrides: Record<string, unknown>) {
  return {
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
    ...overrides,
  }
}
const DISPOSITION_STATES = [
  dispositionState({}),
  dispositionState({
    id: 2,
    code: 'REPAIR_RETURN',
    name: '返修商家',
    actionType: 'RETURN_TO_MERCHANT',
    targetPart: 'DEFECTIVE',
    billingAction: 'REPAIR_QTY',
    destinationRequired: true,
    sortOrder: 2,
  }),
  dispositionState({
    id: 11,
    code: 'EXC_TO_DEFECTIVE',
    name: '转次品',
    actionType: 'PUTAWAY_DEFECTIVE',
    targetPart: 'DEFECTIVE',
    scope: 'EXCEPTION_PARCEL',
    sortOrder: 11,
  }),
  dispositionState({
    id: 12,
    code: 'EXC_RETURNED',
    name: '退回',
    actionType: 'RETURN_TO_MERCHANT',
    targetPart: 'DEFECTIVE',
    scope: 'EXCEPTION_PARCEL',
    sortOrder: 12,
  }),
  dispositionState({
    id: 13,
    code: 'EXC_DISPOSE',
    name: '销毁',
    actionType: 'DISPOSE',
    targetPart: 'DEFECTIVE',
    scope: 'EXCEPTION_PARCEL',
    sortOrder: 13,
  }),
  dispositionState({
    id: 14,
    code: 'EXC_RESTORED',
    name: '移除异常恢复',
    actionType: 'RESTORE',
    targetPart: 'DEFECTIVE',
    scope: 'EXCEPTION_PARCEL',
    sortOrder: 14,
  }),
  dispositionState({
    id: 21,
    code: 'EXC_HOLD',
    name: '暂存待客户确认',
    actionType: 'RESTORE',
    targetPart: 'DEFECTIVE',
    scope: 'EXCEPTION_PARCEL',
    destinationRequired: true,
    builtIn: false,
    sortOrder: 21,
  }),
]

/** 可变现场件状态：动作 stub 推进状态机，队列 stub 按 status/type 参数过滤 */
let siteStatus = 'PENDING'

function makeFetch(moveError = false, dispositionGuardError = false) {
  return vi.fn(async (input: string, init?: RequestInit) => {
    const url = new URL(input)
    const path = url.pathname
    if (path === '/api/wms/disposition-states') return jsonResponse(ok(DISPOSITION_STATES))
    if (path === '/api/wms/customers') return jsonResponse(ok([customerDto(11, '5PAE001')]))
    if (path === '/api/wms/products') {
      return jsonResponse(
        ok([
          {
            id: 61,
            customerId: 11,
            sku: 'MUSETESTSKU61',
            barcode: null,
            name: '测试产品61',
            status: 'APPROVED',
            kind: 'NORMAL',
            retired: false,
            newPending: false,
          },
        ]),
      )
    }
    if (path === '/api/wms/locations') {
      return jsonResponse(
        ok([
          {
            id: 301,
            code: 'MUSEKW01',
            zoneId: 1,
            zoneCode: 'MUSEAQ01',
            zoneType: 'POSITIVE',
            warehouseId: 21,
            enabled: true,
            systemVirtual: false,
          },
          {
            id: 302,
            code: 'MUSEKW02',
            zoneId: 2,
            zoneCode: 'MUSEAQ02',
            zoneType: 'DEFECTIVE',
            warehouseId: 21,
            enabled: true,
            systemVirtual: false,
          },
          {
            id: 999,
            code: 'Virtual_Location',
            zoneId: 3,
            zoneCode: 'VIRTUAL',
            zoneType: 'POSITIVE',
            warehouseId: 21,
            enabled: true,
            systemVirtual: true,
          },
        ]),
      )
    }
    if (path === '/api/wms/exception-parcels' && init?.method !== 'POST') {
      const type = url.searchParams.get('type')
      const status = url.searchParams.get('status') ?? 'OPEN'
      let items = [queueItem({ status: siteStatus }), CLAIM_ITEM, DISC_ITEM]
      if (status === 'OPEN') items = items.filter((i) => i.status !== 'CLOSED')
      if (type) items = items.filter((i) => i.type === type)
      return jsonResponse(ok(items))
    }
    if (path === '/api/wms/exception-parcels' && init?.method === 'POST') {
      const body = JSON.parse(String(init.body)) as Record<string, unknown>
      return jsonResponse(
        ok({
          id: 99,
          docNo: 'EX2612070099',
          warehouseId: 21,
          customerId: null,
          trackingNo: body.trackingNo ?? null,
          productId: null,
          qty: body.qty ?? 1,
          type: body.type,
          sourceDocNo: null,
          locationId: body.locationId,
          status: 'PENDING',
          dispositionCode: null,
          dispositionDestination: null,
          defectiveLocationId: null,
          convertedClaimDocNo: null,
          remark: null,
          closedAt: null,
        }),
      )
    }
    if (path === '/api/wms/exception-parcels/31') {
      return jsonResponse(
        ok({
          parcel: {
            id: 31,
            docNo: 'EX2612070001',
            warehouseId: 21,
            customerId: 11,
            trackingNo: 'MUSETEST-TRK-201',
            productId: 61,
            qty: 2,
            type: 'DAMAGED',
            sourceDocNo: 'IB2612060002',
            locationId: 301,
            status: siteStatus,
            dispositionCode: siteStatus === 'CLOSED' ? 'EXC_DISPOSE' : null,
            dispositionDestination: null,
            defectiveLocationId: null,
            convertedClaimDocNo: null,
            remark: null,
            closedAt: null,
            createdAt: '2026-12-07T03:20:00Z',
          },
          actions: [
            {
              id: 1,
              parcelId: 31,
              action: 'REGISTER',
              fromStatus: null,
              toStatus: 'PENDING',
              detail: '落点 MUSEKW01，件数 2',
              remark: null,
              createdBy: 'wms-operator',
              createdAt: '2026-12-07T03:20:00Z',
            },
          ],
        }),
      )
    }
    if (path.endsWith('/move-to-abnormal-zone')) {
      if (moveError) {
        return jsonResponse(
          {
            code: 'ILLEGAL_STATE_TRANSITION',
            message: '异常件已关闭，不可再执行该操作',
            data: null,
          },
          400,
        )
      }
      return jsonResponse(ok({ id: 31 }))
    }
    if (path.endsWith('/confirm-disposition')) {
      if (dispositionGuardError) {
        // D-23-01 质量↔库区守卫：次品入账落点在正品区时内核回 400 明示文案
        return jsonResponse(
          {
            code: 'VALIDATION_FAILED',
            message: '次品库存只能入次品区库位（目标库位 MUSEKW01 位于正品区）',
            data: null,
          },
          400,
        )
      }
      const body = JSON.parse(String(init?.body)) as Record<string, unknown>
      // 后端 confirmDisposition 同口径：DISPOSE 动作走三段链、去向必填态缺去向拦截
      if (body.dispositionCode === 'EXC_DISPOSE') {
        return jsonResponse(
          {
            code: 'VALIDATION_FAILED',
            message: '销毁须走二次确认 + 审批流程（requestDestruction），不可直接确认处置',
            data: null,
          },
          400,
        )
      }
      if (body.dispositionCode === 'EXC_HOLD' && !body.destination) {
        return jsonResponse(
          {
            code: 'VALIDATION_FAILED',
            message: '处置状态「暂存待客户确认」必须指定去向（处置必有落点）',
            data: null,
          },
          400,
        )
      }
      siteStatus = 'CLOSED'
      return jsonResponse(ok({ id: 31, status: siteStatus }))
    }
    if (path.endsWith('/request-destruction')) {
      siteStatus = 'DESTRUCTION_PENDING'
      return jsonResponse(ok({ id: 31, status: siteStatus }))
    }
    if (path.endsWith('/approve-destruction')) {
      siteStatus = 'CLOSED'
      return jsonResponse(ok({ id: 31, status: siteStatus }))
    }
    if (path.endsWith('/reject-destruction')) {
      siteStatus = 'PENDING'
      return jsonResponse(ok({ id: 31, status: siteStatus }))
    }
    throw new Error(`未预期的请求: ${input}`)
  })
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

/**
 * 打开 el-select 并点选指定文案的选项。页面多 select 时各下拉 popper 同存
 * 于 body，须按该 select 输入框的 aria-controls 定位其 popper 再找选项，
 * 否则会误点其他 select 的同名选项。
 */
async function pickSelectOption(selectTestId: string, optionText: string) {
  const select = byTestId(selectTestId)
  select.click()
  await settle()
  const popperId = select.querySelector('input')?.getAttribute('aria-controls')
  const scope = (popperId && document.getElementById(popperId)) || document.body
  const item = Array.from(scope.querySelectorAll('.el-select-dropdown__item')).find((o) =>
    o.textContent?.includes(optionText),
  )
  if (!item) throw new Error(`未找到下拉选项：${optionText}`)
  ;(item as HTMLElement).click()
  await settle()
}

beforeEach(() => {
  siteStatus = 'PENDING'
  configureApi({
    mode: 'real',
    baseUrl: 'http://api.test',
    tenantId: '7',
    context: { warehouseId: 21 },
  })
  seedSession()
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('WMS 异常件处理联调 real 模式', { timeout: 30000 }, () => {
  it('队列汇集：三来源同列呈现（落点/关联单据/责任队列），首个请求参数与契约对齐', async () => {
    const fetchMock = makeFetch()
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = await mountPage(ExceptionsView)
    await settle()
    const queueCall = fetchMock.mock.calls.find(
      ([url, init]) =>
        String(url).includes('/api/wms/exception-parcels') && init?.method !== 'POST',
    )
    expect(queueCall?.[0]).toBe(
      'http://api.test/api/wms/exception-parcels?warehouseId=21&status=OPEN',
    )
    const text = wrapper.text()
    expect(text).toContain('EX2612070001')
    expect(text).toContain('IC2612010RS')
    expect(text).toContain('现场异常件队列')
    expect(text).toContain('认领队列')
    expect(text).toContain('差异确认队列')
    expect(text).toContain('IB2612060002')
    expect(text).toContain('MUSEKW01')
    expect(text).toContain('5PAE001')
  })

  it('动作集按 source 分流：现场件全动作；认领/差异行只有跳转、无处置按钮', async () => {
    vi.stubGlobal('fetch', makeFetch())
    await mountPage(ExceptionsView)
    await settle()
    // 现场件（PENDING）：详情/移入异常区/转认领/确认处置/申请销毁
    expect(maybeTestId('wms-exceptions-row-detail-SITE_PARCEL:31')).not.toBeNull()
    expect(maybeTestId('wms-exceptions-row-move-SITE_PARCEL:31')).not.toBeNull()
    expect(maybeTestId('wms-exceptions-row-convert-SITE_PARCEL:31')).not.toBeNull()
    expect(maybeTestId('wms-exceptions-row-disposition-SITE_PARCEL:31')).not.toBeNull()
    expect(maybeTestId('wms-exceptions-row-destruction-SITE_PARCEL:31')).not.toBeNull()
    // 认领行：只有去认领处置跳转
    expect(maybeTestId('wms-exceptions-row-goto-CLAIM_ORDER:7')).not.toBeNull()
    expect(maybeTestId('wms-exceptions-row-move-CLAIM_ORDER:7')).toBeNull()
    expect(maybeTestId('wms-exceptions-row-detail-CLAIM_ORDER:7')).toBeNull()
    expect(maybeTestId('wms-exceptions-row-destruction-CLAIM_ORDER:7')).toBeNull()
    // 差异行：只有去差异处置跳转
    expect(maybeTestId('wms-exceptions-row-goto-INBOUND_DISCREPANCY:71')).not.toBeNull()
    expect(maybeTestId('wms-exceptions-row-disposition-INBOUND_DISCREPANCY:71')).toBeNull()
  })

  it('类型筛选：映射为 type 参数与 status 一并重新拉取', async () => {
    const fetchMock = makeFetch()
    vi.stubGlobal('fetch', fetchMock)
    await mountPage(ExceptionsView)
    await settle()
    await pickSelectOption('wms-exceptions-type-filter', '破损')
    const urls = fetchMock.mock.calls.map(([url]) => String(url))
    expect(urls).toContain(
      'http://api.test/api/wms/exception-parcels?warehouseId=21&type=DAMAGED&status=OPEN',
    )
  })

  it('登记校验：落点库位未填 → 弹窗内错误明示且不发登记请求', async () => {
    const fetchMock = makeFetch()
    vi.stubGlobal('fetch', fetchMock)
    await mountPage(ExceptionsView)
    await settle()
    byTestId('wms-exceptions-register').click()
    await settle()
    byTestId('wms-exceptions-register-confirm').click()
    await settle()
    const errorArea = byTestId('wms-exceptions-register-error')
    expect(errorArea.textContent).toContain('落点库位必填')
    const postCalls = fetchMock.mock.calls.filter(
      ([url, init]) =>
        String(url).endsWith('/api/wms/exception-parcels') && init?.method === 'POST',
    )
    expect(postCalls).toHaveLength(0)
  })

  it('登记成功：POST 请求体形状与契约一致（必填三项 + 件数），成功后重拉队列', async () => {
    const fetchMock = makeFetch()
    vi.stubGlobal('fetch', fetchMock)
    await mountPage(ExceptionsView)
    await settle()
    byTestId('wms-exceptions-register').click()
    await settle()
    // 落点改经库位目录下拉选择（MUSEKW01 = id 301），提交参数仍为 locationId
    await pickSelectOption('wms-exceptions-register-location-select', 'MUSEKW01')
    byTestId('wms-exceptions-register-confirm').click()
    await settle()
    const postCall = fetchMock.mock.calls.find(
      ([url, init]) =>
        String(url).endsWith('/api/wms/exception-parcels') && init?.method === 'POST',
    )
    expect(postCall).toBeDefined()
    expect(JSON.parse(String(postCall![1]?.body))).toMatchObject({
      warehouseId: 21,
      type: 'DAMAGED',
      qty: 1,
      locationId: 301,
    })
    // 成功后弹窗关闭（错误区消失）且队列被重新拉取
    expect(maybeTestId('wms-exceptions-register-error')).toBeNull()
    const queueGets = fetchMock.mock.calls.filter(
      ([url, init]) => String(url).includes('/api/wms/exception-parcels') && init?.method === 'GET',
    )
    expect(queueGets.length).toBeGreaterThanOrEqual(2)
  })

  it('销毁流：二次确认弹层未勾选不提交 → 勾选提交 confirmed=true → 待审批 → 审批通过关闭并离队', async () => {
    const fetchMock = makeFetch()
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = await mountPage(ExceptionsView)
    await settle()
    byTestId('wms-exceptions-row-destruction-SITE_PARCEL:31').click()
    await settle()
    // 未勾选二次确认：弹层内报错、不发请求
    byTestId('wms-exceptions-destruction-confirm').click()
    await settle()
    expect(byTestId('wms-exceptions-destruction-error').textContent).toContain(
      'DESTRUCTION_APPROVAL_REQUIRED',
    )
    expect(fetchMock.mock.calls.some(([url]) => String(url).includes('request-destruction'))).toBe(
      false,
    )
    // 勾选后提交：confirmed=true，行转 DESTRUCTION_PENDING 并出现审批按钮
    byTestId('wms-exceptions-destruction-confirm-checkbox').click()
    await settle()
    byTestId('wms-exceptions-destruction-confirm').click()
    await settle()
    const reqCall = fetchMock.mock.calls.find(([url]) =>
      String(url).includes('/request-destruction'),
    )
    expect(reqCall?.[0]).toBe('http://api.test/api/wms/exception-parcels/31/request-destruction')
    expect(JSON.parse(String(reqCall![1]?.body))).toMatchObject({ confirmed: true })
    expect(wrapper.text()).toContain('销毁待审批')
    expect(maybeTestId('wms-exceptions-row-approve-destruction-SITE_PARCEL:31')).not.toBeNull()
    expect(maybeTestId('wms-exceptions-row-destruction-SITE_PARCEL:31')).toBeNull()
    // 审批通过：以销毁关闭，OPEN 队列不再呈现该行
    byTestId('wms-exceptions-row-approve-destruction-SITE_PARCEL:31').click()
    await settle()
    expect(fetchMock.mock.calls.some(([url]) => String(url).includes('/approve-destruction'))).toBe(
      true,
    )
    expect(wrapper.text()).not.toContain('EX2612070001')
  })

  it('非法状态动作：后端 400 的错误码与文案原文落页内错误区', async () => {
    vi.stubGlobal('fetch', makeFetch(true))
    await mountPage(ExceptionsView)
    await settle()
    byTestId('wms-exceptions-row-move-SITE_PARCEL:31').click()
    await settle()
    const errorArea = byTestId('wms-exceptions-error')
    expect(errorArea.textContent).toContain('ILLEGAL_STATE_TRANSITION')
    expect(errorArea.textContent).toContain('异常件已关闭，不可再执行该操作')
  })

  it('确认处置转次品：D-23-01 质量↔库区守卫 400 文案原文落弹窗错误区', async () => {
    const fetchMock = makeFetch(false, true)
    vi.stubGlobal('fetch', fetchMock)
    await mountPage(ExceptionsView)
    await settle()
    byTestId('wms-exceptions-row-disposition-SITE_PARCEL:31').click()
    await settle()
    // 选项按配置集动态渲染：缺省选中首个异常件面启用态 EXC_TO_DEFECTIVE
    // （转次品），次品入账库位经目录下拉（仅次品区可选 MUSEKW02）；本 stub
    // 场景的守卫 400 为 canned 响应，原文呈现断言不变
    await pickSelectOption('wms-exceptions-disposition-location-select', 'MUSEKW02')
    byTestId('wms-exceptions-disposition-confirm').click()
    await settle()
    const confirmCall = fetchMock.mock.calls.find(([url]) =>
      String(url).includes('/confirm-disposition'),
    )
    expect(JSON.parse(String(confirmCall![1]?.body))).toEqual({
      dispositionCode: 'EXC_TO_DEFECTIVE',
      defectiveLocationId: 302,
      destination: null,
    })
    const errorArea = byTestId('wms-exceptions-disposition-error')
    expect(errorArea.textContent).toContain('VALIDATION_FAILED')
    expect(errorArea.textContent).toContain(
      '次品库存只能入次品区库位（目标库位 MUSEKW01 位于正品区）',
    )
  })

  it('确认处置选项数据驱动：异常件面启用态全列（含自定义态），退货面状态不入列', async () => {
    vi.stubGlobal('fetch', makeFetch())
    await mountPage(ExceptionsView)
    await settle()
    byTestId('wms-exceptions-row-disposition-SITE_PARCEL:31').click()
    await settle()
    const dialog = byTestId('wms-exceptions-disposition-dialog')
    expect(dialog.textContent).toContain('转次品（EXC_TO_DEFECTIVE）')
    expect(dialog.textContent).toContain('退回（EXC_RETURNED）')
    expect(dialog.textContent).toContain('销毁（EXC_DISPOSE）')
    expect(dialog.textContent).toContain('移除异常恢复（EXC_RESTORED）')
    expect(dialog.textContent).toContain('暂存待客户确认（EXC_HOLD）')
    // 退货面状态（同为配置集成员）不串扰异常件处置面
    expect(dialog.textContent).not.toContain('返修商家（REPAIR_RETURN）')
    expect(dialog.textContent).not.toContain('全新入库（BRAND_NEW）')
  })

  it('去向必填态（自定义 EXC_HOLD）：缺去向 400 原文落错误区；补填后下发 destination 关闭', async () => {
    const fetchMock = makeFetch()
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = await mountPage(ExceptionsView)
    await settle()
    byTestId('wms-exceptions-row-disposition-SITE_PARCEL:31').click()
    await settle()
    byTestId('wms-exceptions-disposition-option-EXC_HOLD').click()
    await settle()
    byTestId('wms-exceptions-disposition-confirm').click()
    await settle()
    const errorArea = byTestId('wms-exceptions-disposition-error')
    expect(errorArea.textContent).toContain(
      '处置状态「暂存待客户确认」必须指定去向（处置必有落点）',
    )
    const destRoot = byTestId('wms-exceptions-disposition-destination-input')
    const input = (
      destRoot.matches('input, textarea')
        ? destRoot
        : (destRoot.querySelector('input, textarea') ?? destRoot)
    ) as HTMLInputElement
    input.value = '异常区 A 架'
    input.dispatchEvent(new Event('input', { bubbles: true }))
    await settle()
    byTestId('wms-exceptions-disposition-confirm').click()
    await settle()
    const confirmCalls = fetchMock.mock.calls.filter(([url]) =>
      String(url).includes('/confirm-disposition'),
    )
    expect(JSON.parse(String(confirmCalls.at(-1)![1]?.body))).toEqual({
      dispositionCode: 'EXC_HOLD',
      defectiveLocationId: null,
      destination: '异常区 A 架',
    })
    // 关闭成功：错误区清空且该件离队（OPEN 队列不再呈现）
    expect(maybeTestId('wms-exceptions-disposition-error')).toBeNull()
    expect(wrapper.text()).not.toContain('EX2612070001')
  })

  it('DISPOSE 选项：选中即明示销毁三段链；提交 400 原文落弹窗错误区不吞', async () => {
    vi.stubGlobal('fetch', makeFetch())
    await mountPage(ExceptionsView)
    await settle()
    byTestId('wms-exceptions-row-disposition-SITE_PARCEL:31').click()
    await settle()
    expect(maybeTestId('wms-exceptions-disposition-dispose-note')).toBeNull()
    byTestId('wms-exceptions-disposition-option-EXC_DISPOSE').click()
    await settle()
    const note = byTestId('wms-exceptions-disposition-dispose-note')
    expect(note.textContent).toContain('三段链')
    byTestId('wms-exceptions-disposition-confirm').click()
    await settle()
    const errorArea = byTestId('wms-exceptions-disposition-error')
    expect(errorArea.textContent).toContain(
      '销毁须走二次确认 + 审批流程（requestDestruction），不可直接确认处置',
    )
    // 弹窗不关、错误不吞：该件仍在队（未被误关闭）
    expect(maybeTestId('wms-exceptions-row-disposition-SITE_PARCEL:31')).not.toBeNull()
  })

  it('详情抽屉：单据字段 + 全量留痕时间线呈现（动作/迁移/操作人）', async () => {
    vi.stubGlobal('fetch', makeFetch())
    await mountPage(ExceptionsView)
    await settle()
    byTestId('wms-exceptions-row-detail-SITE_PARCEL:31').click()
    await settle()
    const drawer = byTestId('wms-exceptions-detail-drawer')
    expect(drawer.textContent).toContain('EX2612070001')
    expect(drawer.textContent).toContain('MUSEKW01')
    // 产品经产品目录回填 SKU（productId 61 不再以数值呈现）
    expect(drawer.textContent).toContain('MUSETESTSKU61')
    const actionsTable = byTestId('wms-exceptions-detail-actions-table')
    expect(actionsTable.textContent).toContain('登记')
    expect(actionsTable.textContent).toContain('落点 MUSEKW01，件数 2')
    expect(actionsTable.textContent).toContain('wms-operator')
  })
})
