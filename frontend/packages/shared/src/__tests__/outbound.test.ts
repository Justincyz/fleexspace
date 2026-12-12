import { describe, expect, it } from 'vitest'
import { MOCK_CUSTOMERS, type CustomerRecord } from '../masterdata'
import {
  balanceWarningState,
  balanceWarningStateForRows,
  buildPickLines,
  cancelExceptionOrder,
  cancelOutboundOrder,
  changeExceptionChannel,
  changeExceptionZip,
  completeOutbound,
  completePicking,
  confirmInterception,
  createManualWave,
  generateRuleWave,
  inspectOrder,
  manualWaveBlockReason,
  markWaveOrderAbnormal,
  omsDashboard,
  omsExceptionQueue,
  orderableAmount,
  outboundSelectableProducts,
  packOrder,
  rejectInterception,
  removeParcel,
  requestInterception,
  reviewScan,
  shipBlockers,
  submitOutbound,
  validateOutboundDestination,
  waveCandidates,
  weighOrder,
  wmsInterceptionQueue,
  wmsProcessingQueue,
  MOCK_INTERCEPTIONS,
  MOCK_OUTBOUND_EXCEPTIONS,
  MOCK_OUTBOUND_ORDERS,
  MOCK_WAVES,
  type OutboundOrderRecord,
} from '../outbound'

const customer = MOCK_CUSTOMERS.find((c) => c.code === '5PAE001')!
const order = (code: string): OutboundOrderRecord =>
  structuredClone(MOCK_OUTBOUND_ORDERS.find((o) => o.code === code)!)

function draftOrder(partial: Partial<OutboundOrderRecord>): OutboundOrderRecord {
  return {
    ...order('OBS2612060002'),
    omsStatus: 'pending_submit',
    ...partial,
  }
}

describe('选品口径与可下单金额', () => {
  it('TC-WP05-002 / TC-WP10-004：选品只列有可用库存的正品行，次品不进可用', () => {
    const rows = outboundSelectableProducts('5PAE001', 'MUSEZIYING')
    const skus = rows.map((r) => r.sku)
    expect(skus).toContain('MUSETESTSKU01')
    expect(skus).toContain('MUSETESTSKU02-BIG')
    // HEAVY 可用 0 不列；SKU01 可用 7 不含次品量（defectiveQty 独立列）
    expect(skus).not.toContain('MUSETESTSKU04-HEAVY')
    expect(rows.find((r) => r.sku === 'MUSETESTSKU01')?.availableQty).toBe(7)
  })

  it('可下单金额 = 余额 + 未过期授信', () => {
    expect(orderableAmount(customer)).toBe('12.600000')
    const withCredit: CustomerRecord = {
      ...customer,
      creditLimit: '10.0000',
      creditExpiry: '2099-01-01',
    }
    expect(orderableAmount(withCredit)).toBe('22.600000')
    const expired: CustomerRecord = {
      ...customer,
      creditLimit: '10.0000',
      creditExpiry: '2020-01-01',
    }
    expect(orderableAmount(expired)).toBe('12.600000')
  })
})

describe('提交链：截断确认 / 校验落点 / D0007 门槛', () => {
  it('TC-WP05-001：超量必须显式提示截断并让客户确认，确认后按可用量成单', () => {
    const o = draftOrder({
      channelCode: 'ch-no-service',
      lines: [{ sku: 'MUSETESTSKU01', qty: 999, lockedQty: 0 }],
    })
    const first = submitOutbound(o, { customer, trialAmount: '6.500000' })
    expect(first.outcome).toBe('TRUNCATION_CONFIRMATION_REQUIRED')
    expect(first.truncations).toEqual([
      { sku: 'MUSETESTSKU01', requestedQty: 999, availableQty: 7 },
    ])
    // 未确认：不成单、不锁定
    expect(first.order.omsStatus).toBe('pending_submit')
    expect(first.order.lines[0].lockedQty).toBe(0)
    const confirmed = submitOutbound(o, {
      customer,
      trialAmount: '6.500000',
      confirmTruncation: true,
    })
    expect(confirmed.outcome).toBe('SUBMITTED')
    expect(confirmed.order.lines[0].qty).toBe(7)
    expect(confirmed.order.lines[0].lockedQty).toBe(7)
    expect(confirmed.order.wmsStatus).toBe('pending')
  })

  it('TC-WP05-001：可用为 0 的行确认截断后仍明确拒绝（不静默、不成 0 量单）', () => {
    const o = draftOrder({ lines: [{ sku: 'MUSETESTSKU04-HEAVY', qty: 1, lockedQty: 0 }] })
    const res = submitOutbound(o, { customer, trialAmount: '34.000000', confirmTruncation: true })
    expect(res.outcome).toBe('ERROR')
    expect(res.errorCode).toBe('INSUFFICIENT_STOCK')
  })

  it('TC-WP06-001 ★：未分区目的地提交不拦截、直入 OMS 异常、不锁定库存；改址+改渠道后可重提', () => {
    const o = draftOrder({
      channelCode: 'ch-jdt-gofo',
      recipientZip: '60601',
      recipientState: 'IL',
      recipientCity: 'Chicago',
      lines: [{ sku: 'MUSETESTSKU01', qty: 1, lockedQty: 0 }],
    })
    const res = submitOutbound(o, { customer, trialAmount: '0.000000' })
    expect(res.outcome).toBe('VALIDATION_FAILED_ABNORMAL')
    expect(res.exception?.reason).toBe('分区称重校验：收件邮编超出物流渠道的分区范围')
    expect(res.order.omsStatus).toBe('exception')
    expect(res.order.lines[0].lockedQty).toBe(0) // 不锁定库存
    // 出清路径：改渠道（仓库面单）+ 改址 → 回待提交 → 重提成功并锁定
    const ch = changeExceptionChannel(res.order, res.exception!, {
      channelCode: 'ch-chenshi-usps',
      channelType: 'WAREHOUSE_LABEL',
      labelFileRef: null,
    })
    expect(ch.ok).toBe(true)
    const rezip = changeExceptionZip(ch.order, ch.exception, '90210')
    expect(rezip.order.omsStatus).toBe('pending_submit')
    const resub = submitOutbound(rezip.order, { customer, trialAmount: '5.945500' })
    expect(resub.outcome).toBe('SUBMITTED')
    expect(resub.order.lines[0].lockedQty).toBe(1)
  })

  it('TC-WP06-001：异常单取消出清——队列减少、无费用单', () => {
    const o = order('OBS2612060008')
    const exc = structuredClone(MOCK_OUTBOUND_EXCEPTIONS[0])
    const res = cancelExceptionOrder(o, exc)
    expect(res.order.omsStatus).toBe('cancelled')
    expect(res.exception.status).toBe('CANCELLED')
    expect(omsExceptionQueue([res.exception], '5PAE001')).toHaveLength(0)
    expect(res.order.feeDocCode).toBeNull()
  })

  it('TC-WP06-002 ★：超段（BIG 计费重）三次提交行为一致、恒不锁定（F1 定案）', () => {
    for (let i = 0; i < 3; i++) {
      const o = draftOrder({
        channelCode: 'ch-chenshi-usps',
        lines: [{ sku: 'MUSETESTSKU02-BIG', qty: 1, lockedQty: 0 }],
      })
      const res = submitOutbound(o, { customer, trialAmount: '0.000000' })
      expect(res.outcome).toBe('VALIDATION_FAILED_ABNORMAL')
      expect(res.exception?.type).toBe('分区称重校验')
      expect(res.order.lines[0].lockedQty).toBe(0)
    }
  })

  it('TC-WP06-003 ★：提交按试算校验可下单——余额 31.6 / 试算 112 拦截并明示两金额', () => {
    const poor: CustomerRecord = {
      ...customer,
      balances: { USD: '31.6000' },
      creditLimit: '0.0000',
    }
    const o = draftOrder({ lines: [{ sku: 'MUSETESTSKU04-HEAVY', qty: 2, lockedQty: 0 }] })
    // HEAVY 可用 0 会先触发截断确认；此处以可用量内的行验证门槛本体
    const o2 = draftOrder({ lines: [{ sku: 'MUSETESTSKU01', qty: 1, lockedQty: 0 }] })
    void o
    const res = submitOutbound(o2, { customer: poor, trialAmount: '112.000000' })
    expect(res.outcome).toBe('ERROR')
    expect(res.errorCode).toBe('ORDERABLE_INSUFFICIENT')
    expect(res.message).toContain('112.000000')
    expect(res.message).toContain('31.600000')
    expect(res.order.lines[0].lockedQty).toBe(0)
  })

  it('TC-WP06-004：限制下单金额在提交环节生效——试算超限拦截并明示', () => {
    const limited: CustomerRecord = {
      ...customer,
      balances: { USD: '100.0000' },
      orderLimitAmount: '5.0000',
    }
    const o = draftOrder({ lines: [{ sku: 'MUSETESTSKU01', qty: 1, lockedQty: 0 }] })
    const res = submitOutbound(o, { customer: limited, trialAmount: '6.500000' })
    expect(res.outcome).toBe('ERROR')
    expect(res.errorCode).toBe('ORDER_LIMIT_EXCEEDED')
    expect(res.message).toContain('5.0000')
  })

  it('TC-WP06-005：无方案客户门槛唯一口径——可下单 ≤0 拦截；授信后试算 0 不拦截', () => {
    const eur = MOCK_CUSTOMERS.find((c) => c.code === '5PAE002')!
    const o = draftOrder({
      customerCode: '5PAE002',
      channelCode: 'ch-no-service',
      lines: [{ sku: 'MUSE-J10-001', qty: 1, lockedQty: 0 }],
    })
    const blocked = submitOutbound(o, { customer: eur, trialAmount: '0.000000' })
    expect(blocked.outcome).toBe('ERROR')
    expect(blocked.errorCode).toBe('ORDERABLE_INSUFFICIENT')
    expect(blocked.message).toContain('可下单金额不足')
    const credited: CustomerRecord = { ...eur, creditLimit: '10.0000' }
    expect(orderableAmount(credited)).toBe('9.880000')
    const ok = submitOutbound(o, { customer: credited, trialAmount: '0.000000' })
    expect(ok.outcome).toBe('SUBMITTED') // 无报价本身不拦截，费用 0 元
  })

  it('TC-WP05-011：异常单改上传面单渠道未传面单文件 → 报红拦截', () => {
    const o = order('OBS2612060008')
    const exc = structuredClone(MOCK_OUTBOUND_EXCEPTIONS[0])
    const noFile = changeExceptionChannel(o, exc, {
      channelCode: 'ch-upload-label',
      channelType: 'UPLOAD_LABEL',
      labelFileRef: null,
    })
    expect(noFile.ok).toBe(false)
    expect(noFile.message).toContain('面单文件必填')
    const withFile = changeExceptionChannel(o, exc, {
      channelCode: 'ch-upload-label',
      channelType: 'UPLOAD_LABEL',
      labelFileRef: 'label-file-001',
    })
    expect(withFile.ok).toBe(true)
    expect(withFile.order.omsStatus).toBe('pending_submit')
  })
})

describe('波次与拣货', () => {
  it('TC-WP05-003：规则波次不足量未勾单独成波 → 失败且报真实单量', () => {
    const orders = MOCK_OUTBOUND_ORDERS.map((o) => structuredClone(o))
    const res = generateRuleWave(
      orders,
      { name: '每波100单', capacity: 100, allowPartial: false },
      'MUSEZIYING',
      'W2612060099',
      '仓库操作员A',
    )
    expect(res.ok).toBe(false)
    expect(res.message).toContain('候选单量 3')
    expect(res.message).toContain('100')
    const partial = generateRuleWave(
      orders,
      { name: '每波100单', capacity: 100, allowPartial: true },
      'MUSEZIYING',
      'W2612060099',
      '仓库操作员A',
    )
    expect(partial.ok).toBe(true)
    expect(partial.wave?.orderCodes).toHaveLength(3)
  })

  it('TC-WP05-004：同 SKU 多单合并一行拣货任务；手工波次规则名为 null 属正常', () => {
    const orders = MOCK_OUTBOUND_ORDERS.map((o) => structuredClone(o))
    const manual = createManualWave(orders, ['OBS2612060003', 'OBS2612060012'], 'W2612060100', null)
    expect(manual.ok).toBe(true)
    expect(manual.wave?.ruleName).toBeNull()
    const summary = buildPickLines(manual.wave!, manual.orders, 'SUMMARY')
    const sku01 = summary.filter((l) => l.sku === 'MUSETESTSKU01')
    expect(sku01).toHaveLength(1)
    expect(sku01[0].qty).toBe(5) // 2 + 3 合并
    expect(sku01[0].locationCode).toBe('MUSEKW01')
    const perOrder = buildPickLines(manual.wave!, manual.orders, 'PER_ORDER')
    expect(perOrder.filter((l) => l.sku === 'MUSETESTSKU01')).toHaveLength(2)
  })

  it('TC-WP06-008 ★（波次路）：截单中订单被规则候选排除、手工入波硬拦', () => {
    const orders = MOCK_OUTBOUND_ORDERS.map((o) => structuredClone(o))
    const candidates = waveCandidates(orders, 'MUSEZIYING').map((o) => o.code)
    expect(candidates).not.toContain('OBS2612060010')
    expect(manualWaveBlockReason(order('OBS2612060010'))).toContain('截单处理中')
    const manual = createManualWave(orders, ['OBS2612060010'], 'W2612060101', null)
    expect(manual.ok).toBe(false)
  })

  it('TC-WP05-005：标记异常移出波次（归零消散）；确认异常必填原因、OMS 可见、锁定保留', () => {
    const wave = structuredClone(MOCK_WAVES[0])
    const orders = MOCK_OUTBOUND_ORDERS.map((o) => structuredClone(o))
    const noReason = markWaveOrderAbnormal(wave, orders, 'OBS2612060004', 'confirm', '  ')
    expect(noReason.ok).toBe(false)
    const confirmed = markWaveOrderAbnormal(
      wave,
      orders,
      'OBS2612060004',
      'confirm',
      '包裹破损待查',
    )
    expect(confirmed.ok).toBe(true)
    expect(confirmed.exception?.reason).toBe('包裹破损待查')
    expect(confirmed.exception?.omsVisible).toBe(true)
    const held = confirmed.orders.find((o) => o.code === 'OBS2612060004')!
    expect(held.abnormalHold).toBe(true)
    expect(held.lines[0].lockedQty).toBe(1) // 锁定保留
    expect(confirmed.wave.orderCodes).toEqual(['OBS2612060010'])
    // 移除异常：最后一单移出 → 波次消散，订单回待处理
    const removed = markWaveOrderAbnormal(
      confirmed.wave,
      confirmed.orders,
      'OBS2612060010',
      'remove',
      '',
    )
    expect(removed.wave.status).toBe('dissolved')
    expect(removed.orders.find((o) => o.code === 'OBS2612060010')?.wmsStatus).toBe('pending')
  })

  it('拣货完成不推进截单中订单（同波正常单照常转待复核）', () => {
    const wave = structuredClone(MOCK_WAVES[0])
    const orders = MOCK_OUTBOUND_ORDERS.map((o) => structuredClone(o))
    const done = completePicking(wave, orders)
    expect(done.orders.find((o) => o.code === 'OBS2612060004')?.wmsStatus).toBe('pending_review')
    expect(done.orders.find((o) => o.code === 'OBS2612060010')?.wmsStatus).toBe('picking')
  })
})

describe('复核 / 称重 / 打包 / 出库硬拦截', () => {
  it('TC-WP05-006/008：包裹复核首扫即登记，扫码与人工录入同入口；两路写同一标记', () => {
    const o = order('OBS2612060005')
    const byBarcode = reviewScan(o, 'MUSETEST-FNSKU-001')
    expect(byBarcode.ok).toBe(true)
    expect(byBarcode.order.reviewedQty).toBe(1)
    expect(byBarcode.order.reviewed).toBe(false)
    const bySku = reviewScan(byBarcode.order, 'MUSETESTSKU01')
    expect(bySku.order.reviewedQty).toBe(2)
    expect(bySku.order.reviewed).toBe(true)
    const unknown = reviewScan(o, 'NOT-EXIST')
    expect(unknown.ok).toBe(false)
    expect(unknown.message).toContain('商品不存在')
    // 复核/验货整单验写同一标记
    const inspected = inspectOrder(order('OBS2612060005'))
    expect(inspected.order.reviewed).toBe(true)
    expect(inspected.order.reviewedQty).toBe(2)
  })

  it('TC-WP05-007 ★：未复核包裹两条出库路径均硬拦截（PARCEL_NOT_REVIEWED）', () => {
    const unreviewed = order('OBS2612060005')
    const blockers = shipBlockers(unreviewed)
    expect(blockers.map((b) => b.errorCode)).toContain('PARCEL_NOT_REVIEWED')
    const complete = completeOutbound(unreviewed)
    expect(complete.ok).toBe(false)
    expect(complete.errorCode).toBe('PARCEL_NOT_REVIEWED')
    // 快捷出库同收口：待处理未复核单同样拦截
    const quick = completeOutbound(order('OBS2612060007'))
    expect(quick.ok).toBe(false)
    expect(quick.errorCode).toBe('PARCEL_NOT_REVIEWED')
  })

  it('出库完成：扣减时点收口、双状态 SHIPPED、分区出库即定、费用单生成', () => {
    const done = completeOutbound(order('OBS2612060006'))
    expect(done.ok).toBe(true)
    expect(done.order.omsStatus).toBe('shipped')
    expect(done.order.zone).toBe('Z2') // 辰狮分区 zs-chenshi：90210 → Z2，出库即定（不先显「-」）
    expect(done.order.feeAmount).toBe('6.500000')
    expect(done.order.parcels[0].status).toBe('shipped')
  })

  it('TC-WP05-009：称重范围校验、计费重取大、已拆包单禁称重', () => {
    const o = order('OBS2612060005')
    expect(weighOrder(o, 0).ok).toBe(false)
    expect(weighOrder(o, 10000).ok).toBe(false)
    const weighed = weighOrder(o, 1)
    expect(weighed.ok).toBe(true)
    expect(weighed.billingWeightKg).toBe(1) // 体积重 0.16kg < 称重 1kg，取称重值
    const split: OutboundOrderRecord = {
      ...order('OBS2612060006'),
      parcels: [
        {
          parcelNo: 1,
          weightKg: 0.3,
          lengthCm: 10,
          widthCm: 8,
          heightCm: 5,
          zone: null,
          status: 'pending',
        },
        {
          parcelNo: 2,
          weightKg: 0.2,
          lengthCm: 10,
          widthCm: 8,
          heightCm: 5,
          zone: null,
          status: 'pending',
        },
      ],
    }
    expect(weighOrder(split, 1).ok).toBe(false)
    expect(weighOrder(split, 1).message).toContain('已拆包')
  })

  it('TC-WP05-010：拆包仅待复核/待出库、每箱必填尺寸重量、序号续编、子包裹可单独移除', () => {
    const base: OutboundOrderRecord = { ...order('OBS2612060005'), parcels: [] }
    const missing = packOrder(base, [{ weightKg: 0, lengthCm: 10, widthCm: 8, heightCm: 5 }])
    expect(missing.ok).toBe(false)
    const packed = packOrder(base, [
      { weightKg: 0.3, lengthCm: 10, widthCm: 8, heightCm: 5 },
      { weightKg: 0.2, lengthCm: 10, widthCm: 8, heightCm: 5 },
    ])
    expect(packed.ok).toBe(true)
    expect(packed.order.parcels.map((p) => p.parcelNo)).toEqual([1, 2])
    expect(packed.order.wmsStatus).toBe('pending_outbound')
    const removed = removeParcel(packed.order, 2)
    expect(removed.order.parcels.map((p) => p.parcelNo)).toEqual([1])
    const wrongState = packOrder(order('OBS2612060003'), [
      { weightKg: 1, lengthCm: 1, widthCm: 1, heightCm: 1 },
    ])
    expect(wrongState.ok).toBe(false)
  })

  it('校验函数：90210 命中分区、无物流费渠道不校验', () => {
    expect(validateOutboundDestination(order('OBS2612060002'))).toBeNull()
    expect(validateOutboundDestination(order('OBS2612060001'))).toBeNull()
  })
})

describe('截单与回库上架', () => {
  it('TC-WP06-009：取消矩阵——草稿直取消；已提交无直接取消、指引截单', () => {
    const draft = cancelOutboundOrder(order('OBS2612060001'))
    expect(draft.ok).toBe(true)
    const submitted = cancelOutboundOrder(order('OBS2612060003'))
    expect(submitted.ok).toBe(false)
    expect(submitted.message).toContain('截单')
    const reqDraft = requestInterception(order('OBS2612060001'), 'INT-X')
    expect(reqDraft.ok).toBe(false)
    expect(reqDraft.message).toContain('直接取消')
  })

  it('TC-WP06-006：波次前截单 → 直接取消，无回库单、无费用单、锁定释放', () => {
    const req = requestInterception(order('OBS2612060003'), 'INT-261206-101')
    expect(req.ok).toBe(true)
    expect(req.request?.stage).toBe('PRE_WAVE')
    const done = confirmInterception(req.order, req.request!)
    expect(done.request.completionMode).toBe('DIRECT_CANCEL')
    expect(done.returnToStock).toBeNull()
    expect(done.order.omsStatus).toBe('cancelled')
    expect(done.order.lines[0].lockedQty).toBe(0)
    expect(done.order.feeDocCode).toBeNull()
  })

  it('TC-WP06-007 ★：已入波截单 → 回库上架单自动生成、明细回原锁定库位、锁定释放', () => {
    const req = requestInterception(order('OBS2612060004'), 'INT-261206-102')
    expect(req.request?.stage).toBe('IN_WAVE')
    const done = confirmInterception(req.order, req.request!)
    expect(done.request.completionMode).toBe('RETURN_TO_STOCK')
    expect(done.request.returnToStockDocNo).toBe(done.returnToStock?.code)
    expect(done.returnToStock?.lines).toEqual([
      { sku: 'MUSETESTSKU01', qty: 1, locationCode: 'MUSEKW01' },
      { sku: 'MUSETESTSKU02-BIG', qty: 1, locationCode: 'MUSEKW01' },
    ])
    expect(done.order.waveCode).toBeNull()
    expect(done.order.lines.every((l) => l.lockedQty === 0)).toBe(true)
    expect(done.order.omsStatus).toBe('cancelled')
  })

  it('TC-WP06-007 ★：已打包截单 → 包裹置 REMOVED 回架', () => {
    const req = requestInterception(order('OBS2612060006'), 'INT-261206-103')
    expect(req.request?.stage).toBe('PACKED')
    const done = confirmInterception(req.order, req.request!)
    expect(done.order.parcels[0].status).toBe('removed')
    expect(done.returnToStock?.lines[0].qty).toBe(1)
  })

  it('TC-WP06-008 ★（复核/出库路）：截单中订单复核与出库均硬拦', () => {
    const intercepting = order('OBS2612060010')
    expect(reviewScan(intercepting, 'MUSETESTSKU01').ok).toBe(false)
    expect(shipBlockers(intercepting).map((b) => b.errorCode)).toContain('INTERCEPTION_IN_PROGRESS')
    expect(completeOutbound(intercepting).ok).toBe(false)
  })

  it('拒绝截单：原因必填；拒绝后订单分毫不动、状态位清零可继续出库', () => {
    const req = requestInterception(order('OBS2612060004'), 'INT-261206-104')
    const noReason = rejectInterception(req.order, req.request!, ' ')
    expect(noReason.ok).toBe(false)
    const rejected = rejectInterception(req.order, req.request!, '客户改口不要了')
    expect(rejected.ok).toBe(true)
    expect(rejected.order.interceptionStatus).toBe('NONE')
    expect(rejected.order.wmsStatus).toBe('picking')
    expect(rejected.order.lines[0].lockedQty).toBe(1)
  })

  it('截单队列 FIFO：仅 REQUESTED、按发起序', () => {
    const queue = wmsInterceptionQueue(MOCK_INTERCEPTIONS, 'MUSEZIYING')
    expect(queue.map((r) => r.id)).toEqual(['INT-261206-001'])
  })

  it('TC-WP06-010 ★：停用客户在途单不冻结但全程显式标记', () => {
    const queue = wmsProcessingQueue(MOCK_OUTBOUND_ORDERS, 'MUSEZIYING')
    const disabledRow = queue.find((o) => o.code === 'OBS2612060011')!
    expect(disabledRow.customerDisabled).toBe(true)
    expect(disabledRow.customerDisabledNotice).toContain('已停用')
    const normalRow = queue.find((o) => o.code === 'OBS2612060003')!
    expect(normalRow.customerDisabled).toBe(false)
    // 标记下作业照常：复核可推进（不冻结）
    expect(reviewScan(order('OBS2612060011'), 'MUSETESTSKU01').ok).toBe(true)
  })
})

describe('OMS 首页仪表盘（#27）', () => {
  it('TC-WP10-004/007：双口径分开命名标注；异常卡计数与队列同源', () => {
    const dash = omsDashboard('5PAE001', MOCK_OUTBOUND_EXCEPTIONS)
    expect(dash.stockInWarehouse).toBe(9) // SKU01 7 + BIG 2 + HEAVY 0（在库口径）
    expect(dash.stockTotalOmsCaliber).toBe(dash.stockInWarehouse + dash.stockInTransit)
    expect(dash.stockCaliberNote).toContain('OMS 口径')
    expect(dash.availableSkuOmsCaliber).toBe(5) // 在册已审核（含系统产品 ceshi）
    expect(dash.availableSkuNote).toContain('系统产品 1 个')
    expect(dash.openExceptionCount).toBe(1)
    expect(dash.balance).toBe('12.6000')
  })

  it('余额预警：可下单 < 预警余额时触发（OMS 实时比对）', () => {
    const warnCustomer: CustomerRecord = { ...customer, warningBalance: '20.0000' }
    const dash = omsDashboard('5PAE001', [], [{ ...warnCustomer }])
    expect(dash.balanceWarning).toBe(true)
    expect(dash.balanceWarningText).toContain('余额预警')
    const calm = omsDashboard('5PAE001', [])
    expect(calm.balanceWarning).toBe(false)
  })

  it('balanceWarningState：未配置不预警、等于阈值不触发、低于触发且文案带阈值原文', () => {
    expect(balanceWarningState('-100', null)).toEqual({ triggered: false, text: null })
    expect(balanceWarningState('999999', '999999').triggered).toBe(false)
    const hit = balanceWarningState('12.6000', '999999')
    expect(hit.triggered).toBe(true)
    expect(hit.text).toContain('999999')
    expect(hit.text).toContain('12.6000')
  })

  it('balanceWarningStateForRows：逐币种任一触发即红、文案带币种与阈值原文，未配置币种不参与', () => {
    const row = (currency: string, orderableAmount: string, warningBalance: string | null) => ({
      currency,
      balance: orderableAmount,
      creditLimit: '0',
      orderableAmount,
      warningBalance,
    })
    // 全未触发（含阈值未配置与等于阈值）
    expect(balanceWarningStateForRows([row('USD', '100', null), row('EUR', '50', '50')])).toEqual({
      triggered: false,
      text: null,
    })
    expect(balanceWarningStateForRows([])).toEqual({ triggered: false, text: null })
    // 单币种触发：文案带币种 + 可下单 + 阈值原文
    const single = balanceWarningStateForRows([
      row('USD', '12.6000', '999999'),
      row('EUR', '50', null),
    ])
    expect(single.triggered).toBe(true)
    expect(single.text).toContain('USD')
    expect(single.text).toContain('999999')
    expect(single.text).not.toContain('EUR')
    // 多币种同触发：逐币种并列
    const multi = balanceWarningStateForRows([row('EUR', '1', '10'), row('USD', '2', '20')])
    expect(multi.triggered).toBe(true)
    expect(multi.text).toContain('EUR')
    expect(multi.text).toContain('USD')
  })
})
