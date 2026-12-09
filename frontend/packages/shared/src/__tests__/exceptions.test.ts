import { describe, expect, it } from 'vitest'
import {
  approveExceptionParcelDestruction,
  buildExceptionQueue,
  confirmExceptionParcelDisposition,
  convertExceptionParcelToClaim,
  exceptionQueueRowActions,
  MOCK_CLAIMS,
  MOCK_DISCREPANCIES,
  MOCK_EXCEPTION_PARCELS,
  moveExceptionParcelToAbnormalZone,
  registerExceptionParcel,
  rejectExceptionParcelDestruction,
  requestExceptionParcelDestruction,
  validateExceptionParcelInput,
  type ExceptionParcelRecord,
} from '../inbound'
import { MOCK_DISPOSITION_STATES } from '../disposition'
import type { DispositionStateDto } from '../api'

/**
 * 异常件处理本地口径单测（mock 模式规则真源，与后端 ExceptionParcelService 对齐）：
 * 登记校验（落点必填）、处理闭环状态机（移入异常区/转认领/确认处置/销毁三步）、
 * 非法状态与无去向关闭的拦截、队列三来源汇集与筛选、行内动作集按 source 分流。
 * 确认处置自 v1.0.17（backend §56）数据驱动：按 dispositionCode 在处置状态
 * 配置集 EXCEPTION_PARCEL 面解析执行，守卫与文案与后端 confirmDisposition
 * 逐条同源（自定义状态可用、退货面状态拒绝、去向必填/留痕口径）。
 */

const OPERATOR = '仓库操作员A'
const AT = '2026-12-07T06:00:00Z'
const DEFECTIVE_CODES = ['MUSEKW02']

const dispStates = (): DispositionStateDto[] => MOCK_DISPOSITION_STATES.map((s) => ({ ...s }))
const confirmCtx = { defectiveLocationCodes: DEFECTIVE_CODES, operator: OPERATOR, atIso: AT }

function freshParcel(): ExceptionParcelRecord {
  const res = registerExceptionParcel(
    {
      type: 'DAMAGED',
      locationCode: 'MUSEKW01',
      qty: 2,
      trackingNo: 'MUSETEST-TRK-201',
      customerCode: '5PAE001',
      sku: 'MUSETESTSKU01',
    },
    {
      docNo: 'EX-T-0001',
      id: 'ex-t-1',
      warehouseCode: 'MUSEZIYING',
      operator: OPERATOR,
      atIso: AT,
    },
  )
  if (!res.parcel) throw new Error('登记应成功')
  return res.parcel
}

describe('异常件登记校验（落点必填口径）', () => {
  it('类型/落点缺失与件数非法逐项报错', () => {
    expect(validateExceptionParcelInput({ type: '', locationCode: '', qty: 0 })).toEqual([
      '异常类型必填（破损 DAMAGED / 缺货 SHORTAGE）',
      '落点库位必填（异常必有落点）',
      '件数须为不小于 1 的整数',
    ])
    expect(
      validateExceptionParcelInput({ type: 'DAMAGED', locationCode: 'MUSEKW01', qty: 1 }),
    ).toEqual([])
  })

  it('登记成功：PENDING 入队 + REGISTER 留痕（落点/件数入细节）', () => {
    const parcel = freshParcel()
    expect(parcel.status).toBe('PENDING')
    expect(parcel.locationCode).toBe('MUSEKW01')
    expect(parcel.actions).toHaveLength(1)
    expect(parcel.actions[0]?.action).toBe('REGISTER')
    expect(parcel.actions[0]?.detail).toContain('MUSEKW01')
    expect(parcel.actions[0]?.createdBy).toBe(OPERATOR)
  })
})

describe('异常件处理闭环（状态机与拦截）', () => {
  it('移入异常区：落点转虚拟库位；重复移入拦截；关闭后动作一律 ILLEGAL_STATE_TRANSITION', () => {
    const moved = moveExceptionParcelToAbnormalZone(freshParcel(), {
      operator: OPERATOR,
      atIso: AT,
    })
    expect(moved.ok).toBe(true)
    expect(moved.parcel.locationCode).toBe('Virtual_Location')
    expect(moved.parcel.status).toBe('PENDING')
    const again = moveExceptionParcelToAbnormalZone(moved.parcel, { operator: OPERATOR, atIso: AT })
    expect(again.ok).toBe(false)
    expect(again.message).toContain('已在异常区')
    const closed = confirmExceptionParcelDisposition(
      moved.parcel,
      dispStates(),
      { dispositionCode: 'EXC_RETURNED' },
      confirmCtx,
    )
    expect(closed.ok).toBe(true)
    const illegal = moveExceptionParcelToAbnormalZone(closed.parcel, {
      operator: OPERATOR,
      atIso: AT,
    })
    expect(illegal.ok).toBe(false)
    expect(illegal.message).toContain('ILLEGAL_STATE_TRANSITION')
  })

  it('转认领：以认领单号为去向关闭；无跟踪号拦截', () => {
    const converted = convertExceptionParcelToClaim(freshParcel(), {
      claimDocNo: 'IC2612070RS',
      operator: OPERATOR,
      atIso: AT,
    })
    expect(converted.ok).toBe(true)
    expect(converted.parcel.status).toBe('CLOSED')
    expect(converted.parcel.convertedClaimDocNo).toBe('IC2612070RS')
    expect(converted.parcel.dispositionCode).toBeNull()
    const noTracking = registerExceptionParcel(
      { type: 'SHORTAGE', locationCode: 'MUSEKW01', qty: 1 },
      {
        docNo: 'EX-T-0002',
        id: 'ex-t-2',
        warehouseCode: 'MUSEZIYING',
        operator: OPERATOR,
        atIso: AT,
      },
    ).parcel!
    const blocked = convertExceptionParcelToClaim(noTracking, {
      claimDocNo: 'IC2612071RS',
      operator: OPERATOR,
      atIso: AT,
    })
    expect(blocked.ok).toBe(false)
    expect(blocked.message).toContain('无跟踪号')
  })

  it('确认处置（数据驱动）：DISPOSE 动作不在此入口；转次品须次品区库位；无去向不存在', () => {
    const parcel = freshParcel()
    const viaDispose = confirmExceptionParcelDisposition(
      parcel,
      dispStates(),
      { dispositionCode: 'EXC_DISPOSE' },
      confirmCtx,
    )
    expect(viaDispose.ok).toBe(false)
    expect(viaDispose.message).toBe(
      '销毁须走二次确认 + 审批流程（requestDestruction），不可直接确认处置',
    )
    const wrongZone = confirmExceptionParcelDisposition(
      parcel,
      dispStates(),
      { dispositionCode: 'EXC_TO_DEFECTIVE', defectiveLocationCode: 'MUSEKW01' },
      confirmCtx,
    )
    expect(wrongZone.ok).toBe(false)
    expect(wrongZone.message).toBe('转次品入账库位必须位于次品区')
    const toDefective = confirmExceptionParcelDisposition(
      parcel,
      dispStates(),
      { dispositionCode: 'EXC_TO_DEFECTIVE', defectiveLocationCode: 'MUSEKW02' },
      confirmCtx,
    )
    expect(toDefective.ok).toBe(true)
    expect(toDefective.parcel.status).toBe('CLOSED')
    expect(toDefective.parcel.dispositionCode).toBe('EXC_TO_DEFECTIVE')
    expect(toDefective.parcel.defectiveLocationCode).toBe('MUSEKW02')
    expect(toDefective.parcel.closedAtIso).toBe(AT)
  })

  it('确认处置解析链：未指定/不存在/已停用/退货面状态 → 逐项后端原文拦截', () => {
    const parcel = freshParcel()
    expect(
      confirmExceptionParcelDisposition(parcel, dispStates(), { dispositionCode: ' ' }, confirmCtx)
        .message,
    ).toBe('关闭异常件必须指定处置去向（处置状态），不允许无落点关闭')
    expect(
      confirmExceptionParcelDisposition(
        parcel,
        dispStates(),
        { dispositionCode: 'NOPE' },
        confirmCtx,
      ).message,
    ).toBe('处置状态不存在: NOPE')
    const disabled = dispStates().map((s) =>
      s.code === 'EXC_RETURNED' ? { ...s, enabled: false } : s,
    )
    expect(
      confirmExceptionParcelDisposition(
        parcel,
        disabled,
        { dispositionCode: 'EXC_RETURNED' },
        confirmCtx,
      ).message,
    ).toBe('处置状态已停用: EXC_RETURNED')
    expect(
      confirmExceptionParcelDisposition(
        parcel,
        dispStates(),
        { dispositionCode: 'REPAIR_RETURN', destination: '商家仓' },
        confirmCtx,
      ).message,
    ).toBe('处置状态不适用于异常件（非异常件面状态）: REPAIR_RETURN')
  })

  it('确认处置自定义状态：去向必填拦截原文；EXC_RETURNED 去向非必填、填了留痕', () => {
    const parcel = freshParcel()
    const withHold: DispositionStateDto[] = [
      ...dispStates(),
      {
        id: 21,
        code: 'EXC_HOLD',
        name: '暂存待客户确认',
        actionType: 'RESTORE',
        targetPart: 'DEFECTIVE',
        scope: 'EXCEPTION_PARCEL',
        billingAction: null,
        destinationRequired: true,
        builtIn: false,
        enabled: true,
        sortOrder: 21,
      },
    ]
    const missing = confirmExceptionParcelDisposition(
      parcel,
      withHold,
      { dispositionCode: 'EXC_HOLD' },
      confirmCtx,
    )
    expect(missing.ok).toBe(false)
    expect(missing.message).toBe('处置状态「暂存待客户确认」必须指定去向（处置必有落点）')
    const held = confirmExceptionParcelDisposition(
      parcel,
      withHold,
      { dispositionCode: 'EXC_HOLD', destination: '异常区 A 架' },
      confirmCtx,
    )
    expect(held.ok).toBe(true)
    expect(held.parcel.dispositionCode).toBe('EXC_HOLD')
    expect(held.parcel.dispositionDestination).toBe('异常区 A 架')
    const returnedNoDest = confirmExceptionParcelDisposition(
      parcel,
      dispStates(),
      { dispositionCode: 'EXC_RETURNED' },
      confirmCtx,
    )
    expect(returnedNoDest.ok).toBe(true)
    expect(returnedNoDest.parcel.dispositionDestination).toBeNull()
    const returnedWithDest = confirmExceptionParcelDisposition(
      parcel,
      dispStates(),
      { dispositionCode: 'EXC_RETURNED', destination: '寄回客户指定地址' },
      confirmCtx,
    )
    expect(returnedWithDest.ok).toBe(true)
    expect(returnedWithDest.parcel.dispositionDestination).toBe('寄回客户指定地址')
    expect(returnedWithDest.parcel.actions.at(-1)?.detail).toContain('destination=寄回客户指定地址')
  })

  it('销毁三步：未确认拦截 → 待审批 → 驳回回待处理 → 再申请审批通过以销毁关闭（留痕五段）', () => {
    const parcel = freshParcel()
    const unconfirmed = requestExceptionParcelDestruction(parcel, {
      confirmed: false,
      operator: OPERATOR,
      atIso: AT,
    })
    expect(unconfirmed.ok).toBe(false)
    expect(unconfirmed.message).toContain('DESTRUCTION_APPROVAL_REQUIRED')
    const requested = requestExceptionParcelDestruction(parcel, {
      confirmed: true,
      operator: OPERATOR,
      atIso: AT,
    })
    expect(requested.ok).toBe(true)
    expect(requested.parcel.status).toBe('DESTRUCTION_PENDING')
    // 待审批中不可再走普通处置
    expect(
      confirmExceptionParcelDisposition(
        requested.parcel,
        dispStates(),
        { dispositionCode: 'EXC_RETURNED' },
        confirmCtx,
      ).ok,
    ).toBe(false)
    const rejected = rejectExceptionParcelDestruction(requested.parcel, {
      operator: OPERATOR,
      atIso: AT,
    })
    expect(rejected.ok).toBe(true)
    expect(rejected.parcel.status).toBe('PENDING')
    const requested2 = requestExceptionParcelDestruction(rejected.parcel, {
      confirmed: true,
      operator: OPERATOR,
      atIso: AT,
    })
    const approved = approveExceptionParcelDestruction(requested2.parcel, {
      operator: OPERATOR,
      atIso: AT,
    })
    expect(approved.ok).toBe(true)
    expect(approved.parcel.status).toBe('CLOSED')
    // 销毁审批关闭回填异常件面 DISPOSE 启用态代码（内置 EXC_DISPOSE，§56）
    expect(approved.parcel.dispositionCode).toBe('EXC_DISPOSE')
    expect(approved.parcel.actions.map((a) => a.action)).toEqual([
      'REGISTER',
      'REQUEST_DESTRUCTION',
      'REJECT_DESTRUCTION',
      'REQUEST_DESTRUCTION',
      'APPROVE_DESTRUCTION',
    ])
  })
})

describe('异常件队列汇集（三来源 + 筛选 + 动作集分流）', () => {
  const NOW = '2026-12-07T00:00:00Z'
  const TZ = 'America/Los_Angeles'
  const build = (status?: 'OPEN' | 'CLOSED' | 'ALL', type?: string) =>
    buildExceptionQueue({
      parcels: MOCK_EXCEPTION_PARCELS,
      claims: MOCK_CLAIMS,
      discrepancies: MOCK_DISCREPANCIES,
      warehouseCode: 'MUSEZIYING',
      nowIso: NOW,
      warehouseTimeZone: TZ,
      status,
      type: type as never,
    })

  it('缺省 OPEN：三来源汇集，已关闭现场件/已认领单不入列；落点/关联单据/责任队列齐备', () => {
    const rows = build()
    const sources = new Set(rows.map((r) => r.source))
    expect(sources).toEqual(new Set(['SITE_PARCEL', 'CLAIM_ORDER', 'INBOUND_DISCREPANCY']))
    expect(rows.find((r) => r.docNo === 'EX2612070004')).toBeUndefined()
    expect(rows.find((r) => r.docNo === 'IC2612050AB')).toBeUndefined()
    const site = rows.find((r) => r.docNo === 'EX2612070001')!
    expect(site.queue).toBe('WMS_EXCEPTION')
    expect(site.locationCode).toBe('MUSEKW01')
    expect(site.refDocNo).toBe('IB2612060002')
    const claim = rows.find((r) => r.source === 'CLAIM_ORDER')!
    expect(claim.type).toBe('UNCLAIMED')
    expect(claim.queue).toBe('CLAIM')
    expect(claim.locationCode).toBe('MUSEKW01')
    const disc = rows.find((r) => r.source === 'INBOUND_DISCREPANCY')!
    expect(disc.type).toBe('SHORTAGE')
    expect(disc.qty).toBe(3)
    expect(disc.queue).toBe('DISCREPANCY_CONFIRM')
    expect(disc.refDocNo).toBe('IB2612060002')
    expect(disc.locationCode).toBe('MUSEKW01')
    // 登记时间倒序
    const times = rows.map((r) => r.registeredAtIso)
    expect(times).toEqual([...times].sort().reverse())
  })

  it('认领到期：失效日后类型转 EXPIRED_UNCLAIMED 且落点转异常区虚拟库位', () => {
    const rows = buildExceptionQueue({
      parcels: [],
      claims: MOCK_CLAIMS,
      discrepancies: [],
      warehouseCode: 'MUSEZIYING',
      nowIso: '2027-01-15T00:00:00Z',
      warehouseTimeZone: TZ,
      status: 'OPEN',
    })
    const expired = rows.find((r) => r.docNo === 'IC2612010RS')!
    expect(expired.type).toBe('EXPIRED_UNCLAIMED')
    expect(expired.status).toBe('EXPIRED')
    expect(expired.locationCode).toContain('Virtual_Location')
  })

  it('type/status 筛选：DAMAGED 只留破损行；CLOSED 只留已出清行', () => {
    const damaged = build('ALL', 'DAMAGED')
    expect(damaged.length).toBeGreaterThan(0)
    expect(damaged.every((r) => r.type === 'DAMAGED')).toBe(true)
    const closed = build('CLOSED')
    expect(closed.map((r) => r.docNo)).toContain('EX2612070004')
    // 已关闭现场件的队列行关闭去向为配置集代码（EXC_RETURNED，非旧枚举）
    expect(closed.find((r) => r.docNo === 'EX2612070004')?.dispositionCode).toBe('EXC_RETURNED')
    expect(
      closed.every(
        (r) =>
          r.status === 'CLOSED' ||
          r.status === 'CLAIMED' ||
          r.status === 'CONVERTED' ||
          r.status === 'CONFIRMED' ||
          r.status === 'TOPUP_RECEIVED',
      ),
    ).toBe(true)
  })

  it('行内动作集按 source 与状态分流（§25.4）', () => {
    const rows = build('ALL')
    const site = rows.find((r) => r.docNo === 'EX2612070001')!
    expect(exceptionQueueRowActions(site)).toEqual([
      'detail',
      'move',
      'convert',
      'disposition',
      'request-destruction',
    ])
    const pending = rows.find((r) => r.docNo === 'EX2612070003')!
    expect(exceptionQueueRowActions(pending)).toEqual([
      'detail',
      'approve-destruction',
      'reject-destruction',
    ])
    const closedSite = rows.find((r) => r.docNo === 'EX2612070004')!
    expect(exceptionQueueRowActions(closedSite)).toEqual(['detail'])
    const claim = rows.find((r) => r.source === 'CLAIM_ORDER')!
    expect(exceptionQueueRowActions(claim)).toEqual(['goto-claim'])
    const disc = rows.find((r) => r.source === 'INBOUND_DISCREPANCY')!
    expect(exceptionQueueRowActions(disc)).toEqual(['goto-discrepancy'])
  })
})
