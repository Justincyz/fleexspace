import { describe, expect, it } from 'vitest'
import {
  ALL_CHANNELS,
  adjustmentExplanation,
  applyAdjustment,
  applyCarryStep,
  bandPriceFor,
  customersEligibleForNewPlan,
  decideVolumetricTrigger,
  feeItemAppliesToChannel,
  findPlanOverlap,
  freightSyncStatus,
  fuelRateOn,
  matchZone,
  MOCK_FEE_ITEMS,
  MOCK_FREIGHTS,
  MOCK_FREIGHT_TEMPLATES,
  MOCK_FUEL_RULES,
  MOCK_PRICING_PLANS,
  MOCK_SURCHARGES,
  MOCK_ZONE_SCHEMES,
  parseBandImport,
  parseZoneListImport,
  planEffectiveStatus,
  resolveSurcharges,
  runBillingWeightPipeline,
  syncFreightFromTemplate,
  trialFreight,
  trialOperationFees,
  unboundFeeItemsForChannel,
  validateBandRows,
  validateFeeItem,
  validateFeeItemChannels,
  validateZoneScheme,
  type Freight,
  type SurchargeDef,
  type ZoneScheme,
} from '../pricing'
import { formatMoney } from '../money'

const scheme = (id: string) => MOCK_ZONE_SCHEMES.find((s) => s.id === id)!
const freight = (id: string) => MOCK_FREIGHTS.find((f) => f.id === id)!
const feeItem = (id: string) => MOCK_FEE_ITEMS.find((f) => f.id === id)!
const surcharge = (id: string) => MOCK_SURCHARGES.find((s) => s.id === id)!

describe('分区匹配（§7.4 最具体优先）', () => {
  it('★ TC-WP08-007：空邮编行在前也不得通配抢先命中，30301 落 Z8', () => {
    const trap: ZoneScheme = {
      id: 'trap',
      name: '陷阱方案',
      rows: [
        { zone: 'Z3', country: 'US', zipFrom: null, zipTo: null },
        { zone: 'Z8', country: 'US', zipFrom: '27000', zipTo: '34299' },
      ],
    }
    const match = matchZone(trap, 'US', '30301')
    expect(match?.row.zone).toBe('Z8')
    expect(match?.fallbackOnly).toBe(false)
    // 无具体段命中时才走兜底行
    const fallback = matchZone(trap, 'US', '90210')
    expect(fallback?.row.zone).toBe('Z3')
    expect(fallback?.fallbackOnly).toBe(true)
  })

  it('TC-WP08-008：哨兵段 00000-00000 永不命中（鲸达通方案 60601 无匹配）', () => {
    expect(matchZone(scheme('zs-jdt'), 'US', '60601')).toBeNull()
    expect(matchZone(scheme('zs-jdt'), 'US', '90210')?.row.zone).toBe('Z2')
    expect(matchZone(scheme('zs-jdt'), 'US', '10001')?.row.zone).toBe('Z8')
  })

  it('辰狮方案：90210→Z2、30301→Z8、60601→Z7（TC-WP08-006/007）', () => {
    expect(matchZone(scheme('zs-chenshi'), 'US', '90210')?.row.zone).toBe('Z2')
    expect(matchZone(scheme('zs-chenshi'), 'US', '30301')?.row.zone).toBe('Z8')
    expect(matchZone(scheme('zs-chenshi'), 'US', '60601')?.row.zone).toBe('Z7')
  })

  it('无邮编范围行保存时报警（§7.4）', () => {
    const warnings = validateZoneScheme({
      id: 'x',
      name: 'x',
      rows: [{ zone: 'Z1', country: 'US', zipFrom: null, zipTo: null }],
    })
    expect(warnings).toHaveLength(1)
    expect(warnings[0]).toContain('兜底')
  })
})

describe('段表导入校验（§7.4 原子导入）', () => {
  it('TC-WP08-010：结束重量超 3 位小数整文件失败并定位行', () => {
    const { rows, errors } = parseBandImport('Z2,0.0625,1.5\nZ2,0.5,4.1745')
    expect(errors.length).toBeGreaterThan(0)
    expect(errors[0].row).toBe(1)
    expect(errors[0].message).toContain('3 位小数')
    expect(rows).toHaveLength(2) // 解析出行但 errors 非空 → 页面不得落库（原子性在校验层保证）
  })

  it('TC-WP08-011：结束重量碰撞报「重量段不连续」', () => {
    const errors = validateBandRows([
      { zone: 'Z2', endWeight: 1, price: 5 },
      { zone: 'Z2', endWeight: 1, price: 6 },
    ])
    expect(errors.some((e) => e.message.includes('重量段不连续'))).toBe(true)
  })

  it('TC-WP08-028：列数错误明确报错定位，不静默失败', () => {
    const { errors } = parseBandImport('Z2,0.5')
    expect(errors).toHaveLength(1)
    expect(errors[0].message).toContain('列数应为 3')
  })

  it('合法段表无错误', () => {
    expect(validateBandRows(MOCK_FREIGHT_TEMPLATES[1].bands)).toEqual([])
  })
})

describe('方案调整（§7.1 字面执行 + 换算明示）', () => {
  it('TC-WP07-004：加 0.5 → 1.5/件；减 0.2 → 0.8/件', () => {
    expect(applyAdjustment(1, { feeItemId: 'x', type: '加', value: 0.5 })).toBe(1.5)
    expect(applyAdjustment(1, { feeItemId: 'x', type: '减', value: 0.2 })).toBeCloseTo(0.8, 10)
  })

  it('★ TC-WP07-005：乘 1.20% 按 ×0.012 字面执行，且换算结果被明示', () => {
    const adj = { feeItemId: 'x', type: '乘' as const, value: 1.2 }
    expect(applyAdjustment(1, adj)).toBeCloseTo(0.012, 10)
    const text = adjustmentExplanation(adj, 1)
    expect(text).toContain('×0.012')
    expect(text).toContain('不是 ×1.2')
  })
})

describe('报价方案约束（§7.1）', () => {
  it('TC-WP07-001：同客户同仓同时段第二份应收方案被硬拦截', () => {
    const conflict = findPlanOverlap(MOCK_PRICING_PLANS, {
      type: '应收',
      customerCode: '5PAE001',
      warehouseCode: 'MUSEZIYING',
      validFrom: '2026-12-01',
      validTo: '2027-01-31',
    })
    expect(conflict?.code).toBe('QS26112100')
    // 应付方案不占应收唯一约束
    expect(
      findPlanOverlap(MOCK_PRICING_PLANS, {
        type: '应付',
        customerCode: '5PAE001',
        warehouseCode: 'MUSEZIYING',
        validFrom: '2026-12-01',
        validTo: '2027-01-31',
      }),
    ).toBeNull()
    // 不重叠时段放行
    expect(
      findPlanOverlap(MOCK_PRICING_PLANS, {
        type: '应收',
        customerCode: '5PAE001',
        warehouseCode: 'MUSEZIYING',
        validFrom: '2027-01-01',
        validTo: '2027-03-31',
      }),
    ).toBeNull()
  })

  it('TC-WP07-002：新建方案客户下拉只列无生效应收方案的客户', () => {
    const eligible = customersEligibleForNewPlan(
      MOCK_PRICING_PLANS,
      ['5PAE001', '5PAE002', '5PAE003'],
      'MUSEZIYING',
      '2026-12-01',
      '2026-12-31',
    )
    expect(eligible).toEqual(['5PAE002'])
  })

  it('★ TC-WP07-016：已审核方案过止日显示「已过期」，不与计费失效分裂', () => {
    const plan = MOCK_PRICING_PLANS[0]
    expect(planEffectiveStatus(plan, '2026-12-15')).toBe('已审核')
    expect(planEffectiveStatus(plan, '2027-01-05')).toBe('已过期')
    expect(planEffectiveStatus(plan, '2026-11-01')).toBe('未生效')
  })
})

describe('计费项校验（§7.2）', () => {
  it('F14：适用渠道清空 → 后端原文拦截；显式全部渠道合法', () => {
    expect(validateFeeItemChannels({ applicableChannels: [] })).toBe(
      '适用渠道不能为空：渠道为必填项，全部渠道须显式选择 ALL_CHANNELS（F14 口径）',
    )
    expect(validateFeeItemChannels({ applicableChannels: ALL_CHANNELS })).toBeNull()
    expect(validateFeeItemChannels({ applicableChannels: ['ch-jdt-usps'] })).toBeNull()
    expect(
      validateFeeItem({ ...feeItem('fi-in-handling'), applicableChannels: [] }).errors,
    ).toContain(
      '费用项「入库操作费」适用渠道不能为空：渠道为必填项，全部渠道须显式选择 ALL_CHANNELS（F14 口径）',
    )
  })

  it('★ TC-WP07-011：条件字段「柜号 CONTAINER_NO」无单据录入字段 → 死规则按后端原文硬拦截', () => {
    const { errors } = validateFeeItem(feeItem('fi-fcl-unload'))
    expect(errors).toContain(
      '费用项「整柜卸货费（示例·含死规则条件）」条件变量「CONTAINER_NO」在单据上无录入字段（单据无柜号录入字段，引用此字段的条件永假），该规则将永假成为死规则，禁止保存（TC-WP07-011）',
    )
  })

  it('条件模型对齐：装柜方式在本系统已补录入字段（LOADING_TYPE 可达）→ 不报死规则', () => {
    const item = {
      ...feeItem('fi-in-handling'),
      rules: [
        {
          conditions: [
            { field: 'LOADING_TYPE' as const, operator: 'EQ' as const, value: 'PALLETIZED' },
          ],
          tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 0.5 }],
        },
      ],
    }
    expect(validateFeeItem(item).errors).toEqual([])
  })

  it('条件/规则/分档校验与后端 FeeItemService.validate 原文逐项对齐', () => {
    const base = feeItem('fi-in-handling')
    const name = base.name
    // 无规则行
    expect(validateFeeItem({ ...base, rules: [] }).errors).toContain(
      `费用项「${name}」至少需要一行规则`,
    )
    // 条件值为空
    expect(
      validateFeeItem({
        ...base,
        rules: [
          {
            conditions: [{ field: 'CHANNEL_CODE', operator: 'EQ', value: ' ' }],
            tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 1 }],
          },
        ],
      }).errors,
    ).toContain(`费用项「${name}」条件变量「CHANNEL_CODE」的条件值不能为空`)
    // 单行规则条件超 3 个
    const four = Array.from({ length: 4 }, () => ({
      field: 'CHANNEL_CODE' as const,
      operator: 'EQ' as const,
      value: 'X',
    }))
    expect(
      validateFeeItem({
        ...base,
        rules: [{ conditions: four, tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 1 }] }],
      }).errors,
    ).toContain(`费用项「${name}」单行规则条件变量不得超过 3 个（规格 §7.2）`)
    // 规则无分档
    expect(validateFeeItem({ ...base, rules: [{ conditions: [], tiers: [] }] }).errors).toContain(
      `费用项「${name}」每行规则至少需要一档价格`,
    )
    // 分档单价为空
    expect(
      validateFeeItem({
        ...base,
        rules: [
          { conditions: [], tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: Number.NaN }] },
        ],
      }).errors,
    ).toContain(`费用项「${name}」分档单价不能为空`)
    // 分档区间重叠（与后端同算法：排序后上一档不限或本档起点小于上一档终点）
    expect(
      validateFeeItem({
        ...base,
        rules: [
          {
            conditions: [],
            tiers: [
              { rangeFrom: null, rangeTo: 10, unitPrice: 1 },
              { rangeFrom: 5, rangeTo: null, unitPrice: 2 },
            ],
          },
        ],
      }).errors,
    ).toContain(`费用项「${name}」分档区间重叠`)
    // 衔接不重叠的分档链合法
    expect(
      validateFeeItem({
        ...base,
        rules: [
          {
            conditions: [],
            tiers: [
              { rangeFrom: null, rangeTo: 10, unitPrice: 1 },
              { rangeFrom: 10, rangeTo: null, unitPrice: 2 },
            ],
          },
        ],
      }).errors,
    ).toEqual([])
  })

  it('定价模式口径：重量型变量 PER_UNIT 按后端原文拦截；合格箱数缺单箱上限拦截', () => {
    const weight = feeItem('fi-out-processing')
    expect(weight.pricingMode).toBe('FLAT_PER_TICKET')
    expect(validateFeeItem(weight).errors).toEqual([])
    expect(validateFeeItem({ ...weight, pricingMode: 'PER_UNIT' }).errors).toContain(
      '费用项「出库处理费（鲸达通口径）」重量型计费变量须使用每票固定额（FLAT_PER_TICKET）分档定价',
    )
    const eligible = { ...feeItem('fi-in-handling'), billingVariable: 'ELIGIBLE_BOX_QTY' as const }
    expect(validateFeeItem(eligible).errors).toContain(
      '费用项「入库操作费」按合格箱数计费须设置单箱重量上限（lb）',
    )
    expect(validateFeeItem({ ...eligible, boxWeightLimitLb: 50 }).errors).toEqual([])
  })

  it('D0010：DISPOSITION_QTY 缺计费动作标识 → 后端原文拦截；配齐合法、其余变量空置不拦', () => {
    const sample = feeItem('fi-return-disposal')
    expect(sample.billingVariable).toBe('DISPOSITION_QTY')
    expect(sample.dispositionAction).toBe('DISPOSED_QTY')
    expect(validateFeeItem(sample).errors).toEqual([])
    const missing = validateFeeItem({ ...sample, dispositionAction: null })
    expect(missing.errors).toContain(
      '费用项「退件次品弃置费」按处置状态计费（DISPOSITION_QTY）必须指定计费动作标识 dispositionAction',
    )
    expect(validateFeeItem({ ...sample, dispositionAction: '  ' }).errors).toEqual(missing.errors)
    // 其余计费变量下 dispositionAction 可空置：既有件数费用项（标识为 null）不因此报错
    expect(validateFeeItem(feeItem('fi-in-handling')).errors).toEqual([])
  })

  it('渠道绑定判定与新渠道未绑提示（§7.2）', () => {
    expect(feeItemAppliesToChannel(feeItem('fi-jdt-order'), 'ch-jdt-usps')).toBe(true)
    expect(feeItemAppliesToChannel(feeItem('fi-jdt-order'), 'ch-chenshi-usps')).toBe(false)
    expect(feeItemAppliesToChannel(feeItem('fi-out-handling'), 'ch-chenshi-usps')).toBe(true)
    const unbound = unboundFeeItemsForChannel(MOCK_FEE_ITEMS, 'ch-chenshi-usps')
    expect(unbound.map((i) => i.id)).toEqual(['fi-jdt-order'])
  })
})

describe('附加费裁决（§7.5）', () => {
  const ctx = { date: '2026-12-01', baseFreight: 100, billableWeight: 2 }

  it('TC-WP08-034：日期窗内计费、窗外不生成行且留痕', () => {
    const inside = resolveSurcharges([surcharge('sur-peak')], ctx)
    expect(inside.lines).toHaveLength(1)
    const outside = resolveSurcharges([surcharge('sur-peak')], { ...ctx, date: '2026-06-01' })
    expect(outside.lines).toHaveLength(0)
    expect(outside.trace[0]).toContain('不在生效窗')
    // 起止日含首尾
    expect(
      resolveSurcharges([surcharge('sur-peak')], { ...ctx, date: '2026-11-15' }).lines,
    ).toHaveLength(1)
    expect(
      resolveSurcharges([surcharge('sur-peak')], { ...ctx, date: '2027-01-15' }).lines,
    ).toHaveLength(1)
  })

  it('★ TC-WP08-036：互斥组取大只收最高一项，被裁项留痕', () => {
    const defs: SurchargeDef[] = [1, 3, 2].map((amount, i) => ({
      id: `m${i}`,
      name: `AHS-${amount}`,
      category: '附加费',
      calcType: '固定金额',
      amount,
      condition: '全部',
      dateWindows: [],
      mutexGroup: 'AHS',
      mutexMode: '取大',
    }))
    const res = resolveSurcharges(defs, ctx)
    expect(res.lines).toHaveLength(1)
    expect(res.lines[0].name).toBe('AHS-3')
    expect(res.dropped).toHaveLength(2)
    expect(res.dropped[0].note).toContain('互斥')
  })

  it('TC-WP08-037：互斥组优先级收序号最小项，未入组项叠加不变', () => {
    const defs: SurchargeDef[] = [
      {
        id: 'p2',
        name: '优先-2',
        category: '附加费',
        calcType: '固定金额',
        amount: 9,
        condition: '全部',
        dateWindows: [],
        mutexGroup: 'G',
        mutexMode: '优先级',
        mutexOrder: 2,
      },
      {
        id: 'p1',
        name: '优先-1',
        category: '附加费',
        calcType: '固定金额',
        amount: 1,
        condition: '全部',
        dateWindows: [],
        mutexGroup: 'G',
        mutexMode: '优先级',
        mutexOrder: 1,
      },
      {
        id: 'free',
        name: '未入组',
        category: '附加费',
        calcType: '固定金额',
        amount: 0.5,
        condition: '全部',
        dateWindows: [],
      },
    ]
    const res = resolveSurcharges(defs, ctx)
    expect(res.lines.map((l) => l.name).sort()).toEqual(['优先-1', '未入组'])
  })

  it('TC-WP08-023：按件固定附加费（条件全部）以独立行出现 0.5000', () => {
    const res = resolveSurcharges([surcharge('sur-gofo-area')], ctx)
    expect(res.lines[0].amount).toBe('0.500000')
  })

  it('TC-WP08-040：税费按所选基数计，基数不串扰', () => {
    const res = resolveSurcharges([surcharge('sur-tax-demo')], {
      ...ctx,
      baseFreight: 200,
      otherSurchargesTotal: 50,
      fuelAmount: 20,
    })
    // 基数 = 基础运费 200 × 10% = 20（不含附加费/燃油）
    expect(res.lines[0].amount).toBe('20.000000')
    const inclAll: SurchargeDef = {
      ...surcharge('sur-tax-demo'),
      id: 'tax-all',
      taxBase: '运费（含附加费+燃油）',
    }
    const res2 = resolveSurcharges([inclAll], {
      ...ctx,
      baseFreight: 200,
      otherSurchargesTotal: 50,
      fuelAmount: 20,
    })
    // 基数 = 200 + 50 + 20 = 270 × 10% = 27
    expect(res2.lines[0].amount).toBe('27.000000')
    const onInsured: SurchargeDef = {
      ...surcharge('sur-tax-demo'),
      id: 'tax-ins',
      taxBase: '保险金额',
    }
    const res3 = resolveSurcharges([onInsured], { ...ctx, baseFreight: 200, insuredAmount: 300 })
    expect(res3.lines[0].amount).toBe('30.000000')
  })

  it('TC-WP08-041：百分比+省州按命中省州计，表外走缺省比例并留痕', () => {
    const def: SurchargeDef = {
      id: 'tax-state',
      name: '州税',
      category: '税费',
      calcType: '百分比+省州',
      stateRates: { CA: 8 },
      fallbackPercent: 5,
      condition: '全部',
      dateWindows: [],
    }
    const hit = resolveSurcharges([def], { ...ctx, baseFreight: 100, state: 'CA' })
    expect(hit.lines[0].amount).toBe('8.000000')
    const miss = resolveSurcharges([def], { ...ctx, baseFreight: 100, state: 'TX' })
    expect(miss.lines[0].amount).toBe('5.000000')
    expect(miss.lines[0].note).toContain('缺省')
  })

  it('TC-WP08-035：双不连续日期窗任一命中即计费，窗外不计；未配窗项不受影响', () => {
    const dual: SurchargeDef = {
      id: 'dual',
      name: '双窗附加费',
      category: '附加费',
      calcType: '固定金额',
      amount: 1,
      condition: '全部',
      dateWindows: [
        { from: '2026-01-01', to: '2026-01-31' },
        { from: '2026-11-15', to: '2027-01-15' },
      ],
    }
    expect(resolveSurcharges([dual], { ...ctx, date: '2026-01-20' }).lines).toHaveLength(1)
    expect(resolveSurcharges([dual], { ...ctx, date: '2026-12-01' }).lines).toHaveLength(1)
    expect(resolveSurcharges([dual], { ...ctx, date: '2026-06-01' }).lines).toHaveLength(0)
    const mixed = resolveSurcharges([dual, surcharge('sur-gofo-area')], {
      ...ctx,
      date: '2026-06-01',
    })
    expect(mixed.lines.map((l) => l.name)).toEqual(['JDT-派件区域附加费'])
  })
})

describe('燃油（§7.5）', () => {
  it('TC-WP08-038：外挂费率 = 当期费率值 × 折扣系数（29 × 0.8 = 23.2）', () => {
    const eco = MOCK_FUEL_RULES.find((r) => r.id === 'fuel-fedex-eco')!
    expect(fuelRateOn(eco, '2026-06-01')).toBeCloseTo(23.2, 10)
    const ground = MOCK_FUEL_RULES.find((r) => r.id === 'fuel-fedex-ground')!
    expect(fuelRateOn(ground, '2026-06-01')).toBe(29)
    expect(fuelRateOn(ground, '2027-06-01')).toBeNull()
  })
})

describe('运费试算（§7.6 同源试算）', () => {
  it('一单到底锚点运费侧：SKU01 0.5kg → 90210 基础 5 + 方案燃油 10% = 5.5（TC-WP09-001 运费构成）', () => {
    const res = trialFreight({
      freight: freight('fr-musetest-main'),
      scheme: scheme('zs-musetest'),
      country: 'US',
      zip: '90210',
      actualWeight: 0.5,
      length: 10,
      width: 8,
      height: 5,
      date: '2026-12-01',
      surcharges: [],
      planFuelPercent: 10,
    })
    expect(res.matched).toBe(true)
    expect(res.baseFreight).toBe('5.000000')
    expect(res.total).toBe('5.500000')
  })

  it('TC-WP08-002 运费侧：35kg 超段 = 封顶 20 + 续重 5×2 = 30', () => {
    expect(bandPriceFor(freight('fr-musetest-main'), 'Z1', 35)).toBe(30)
    expect(bandPriceFor(freight('fr-musetest-main'), 'Z1', 0.5)).toBe(5)
  })

  it('★ TC-WP08-022：FedEx Ground 燃油按（运费+附加费）计 = 2.9479', () => {
    const res = trialFreight({
      freight: freight('fr-fedex-ground'),
      scheme: scheme('zs-jdt'),
      country: 'US',
      zip: '10001',
      actualWeight: 1,
      length: 5,
      width: 4,
      height: 3,
      date: '2026-12-01',
      surcharges: [surcharge('sur-fedex-residential')],
      fuelRule: MOCK_FUEL_RULES.find((r) => r.id === 'fuel-fedex-ground'),
    })
    expect(res.baseFreight).toBe('7.671900')
    const fuel = res.lines.find((l) => l.label.includes('燃油'))
    expect(fuel && formatMoney(fuel.amount)).toBe('2.9479')
    // 运费侧合计按未舍入值：7.6719 + 2.4931 + 2.94785 = 13.11285（展示 4 位时燃油行显 2.9479，§2.3）
    // 注意：此为「运费构成小计」，不含操作费行——整票对账基线见 TC-WP08-026
    expect(res.total).toBe('13.112850')
  })

  it('★ TC-WP08-026：整票构成基线含 JDT-订单处理费行，与批次 V 实测总价 13.6129 一致', () => {
    // 批次 V 实测：Ground 1LB = 运费 7.6719 + 住宅 2.4931 + 燃油 2.9479 + 订单处理费 0.5 = 13.6129。
    // 实测总价本含处理费行；第 2 波比对基线取的是运费构成小计 13.112850（未列处理费行），
    // 系构成列示口径差、非计收口径分歧（WP-07 对账定论，QA 第 10 轮 S3-3 复核成立）。
    const freightRes = trialFreight({
      freight: freight('fr-fedex-ground'),
      scheme: scheme('zs-jdt'),
      country: 'US',
      zip: '10001',
      actualWeight: 1,
      length: 5,
      width: 4,
      height: 3,
      date: '2026-12-01',
      surcharges: [surcharge('sur-fedex-residential')],
      fuelRule: MOCK_FUEL_RULES.find((r) => r.id === 'fuel-fedex-ground'),
    })
    const op = trialOperationFees([feeItem('fi-jdt-order')], {
      category: '出库操作费',
      channelCode: 'ch-jdt-fedex',
      qty: 1,
      ticketWeight: 1,
    })
    expect(op.lines).toHaveLength(1)
    expect(op.lines[0].label).toBe('JDT-订单处理费')
    expect(op.lines[0].amount).toBe('0.500000')
    const grand = Number(freightRes.total) + Number(op.total)
    expect(formatMoney(grand.toFixed(6))).toBe('13.6129')
  })

  it('TC-WP08-012/014：辰狮 8OZ 落 oz 段 4.1745，1LB 回归 5.9455 不受扰动', () => {
    const base = {
      freight: freight('fr-chenshi-usps'),
      scheme: scheme('zs-chenshi'),
      country: 'US',
      zip: '90210',
      length: 4,
      width: 3,
      height: 2,
      date: '2026-12-01',
      surcharges: [],
    }
    expect(trialFreight({ ...base, actualWeight: 0.5 }).baseFreight).toBe('4.174500')
    expect(trialFreight({ ...base, actualWeight: 1 }).baseFreight).toBe('5.945500')
  })

  it('未匹配分区：warning 明示、金额 0、不拦截（§7.4）', () => {
    const res = trialFreight({
      freight: freight('fr-jdt-usps'),
      scheme: scheme('zs-jdt'),
      country: 'US',
      zip: '60601',
      actualWeight: 1,
      length: 4,
      width: 3,
      height: 2,
      date: '2026-12-01',
      surcharges: [],
    })
    expect(res.matched).toBe(false)
    expect(res.total).toBe('0.000000')
    expect(res.warning).toContain('未匹配到分区')
  })

  it('TC-WP08-029/030：公式型 max(基础费 + 单价×计费重, 最低收费)，轻票取最低收费', () => {
    const base = {
      freight: freight('fr-formula-demo'),
      scheme: scheme('zs-musetest'),
      country: 'US',
      zip: '90210',
      length: 5,
      width: 4,
      height: 3,
      date: '2026-12-01',
      surcharges: [],
    }
    const heavy = trialFreight({ ...base, actualWeight: 10 })
    expect(heavy.baseFreight).toBe('32.000000')
    expect(heavy.steps.some((s) => s.includes('公式型'))).toBe(true)
    const light = trialFreight({ ...base, actualWeight: 0.5 })
    expect(light.baseFreight).toBe('5.000000')
  })

  it('TC-WP08-001 试算侧：辰狮 4lb → 10001 落 Z8 段 14.1335', () => {
    const res = trialFreight({
      freight: freight('fr-chenshi-usps'),
      scheme: scheme('zs-chenshi'),
      country: 'US',
      zip: '10001',
      actualWeight: 4,
      length: 4,
      width: 3,
      height: 2,
      date: '2026-12-01',
      surcharges: [],
    })
    expect(res.zone).toBe('Z8')
    expect(res.baseFreight).toBe('14.133500')
  })

  it('TC-WP08-031：纯线性是公式型特例（固定费 + 单价×W，无最低收费）', () => {
    const linear = {
      ...freight('fr-formula-demo'),
      zoneParams: [{ zone: 'Z1', formula: { baseFee: 17, perUnitPrice: 87, minCharge: null } }],
    }
    const res = trialFreight({
      freight: linear,
      scheme: scheme('zs-musetest'),
      country: 'US',
      zip: '90210',
      actualWeight: 2,
      length: 5,
      width: 4,
      height: 3,
      date: '2026-12-01',
      surcharges: [],
    })
    expect(res.baseFreight).toBe('191.000000')
  })

  it('TC-WP08-032：首续重 W≤W0 收首重价，W>W0 加续重', () => {
    const base = {
      freight: freight('fr-first-demo'),
      scheme: scheme('zs-musetest'),
      country: 'US',
      zip: '90210',
      length: 5,
      width: 4,
      height: 3,
      date: '2026-12-01',
      surcharges: [],
    }
    expect(trialFreight({ ...base, actualWeight: 0.5 }).baseFreight).toBe('5.000000')
    expect(trialFreight({ ...base, actualWeight: 3 }).baseFreight).toBe('9.000000')
  })

  it('★ TC-WP08-009：模板变更后物流费呈未同步，同步后段表一致', () => {
    const template = { ...MOCK_FREIGHT_TEMPLATES[0], updatedAt: '2026-12-05' }
    const f = freight('fr-musetest-main')
    expect(freightSyncStatus(f, template)).toBe('模板已变更未同步')
    const synced = syncFreightFromTemplate(f, template)
    expect(freightSyncStatus(synced, template)).toBe('已同步')
    expect(synced.bands).toEqual(template.bands)
  })
})

describe('操作费试算（§7.2/§7.6）', () => {
  it('一单到底锚点操作费侧：QS26112100 出库操作费 $1/件 × 1（TC-WP09-001 操作费构成）', () => {
    const planItems = MOCK_FEE_ITEMS.filter((i) => MOCK_PRICING_PLANS[0].feeItemIds.includes(i.id))
    const { lines, total } = trialOperationFees(planItems, {
      category: '出库操作费',
      channelCode: 'ch-no-service',
      qty: 1,
      ticketWeight: 0.5,
    })
    expect(lines).toHaveLength(1)
    expect(lines[0].label).toBe('出库操作费')
    expect(lines[0].amount).toBe('1.000000')
    expect(total).toBe('1.000000')
    // 增值服务永不进试算（费用单手动调整时勾选）
    const vas = trialOperationFees(MOCK_FEE_ITEMS, {
      category: '出库操作费',
      channelCode: 'ch-no-service',
      qty: 1,
      ticketWeight: 0.5,
    })
    expect(vas.lines.some((l) => l.label === '转运贴换标费')).toBe(false)
  })

  it('★ TC-WP07-009：操作费分档真正执行体积重取大（50×50×50cm、实重 1lb → $3 档）', () => {
    const { lines } = trialOperationFees([feeItem('fi-out-processing')], {
      category: '出库操作费',
      channelCode: 'ch-jdt-usps',
      qty: 1,
      ticketWeight: 1, // lb
      length: 50,
      width: 50,
      height: 50, // cm → 体积重远超实重
    })
    expect(lines[0].amount).toBe('3.000000')
  })

  it('TC-WP07-006：出库处理费按票总重分档逐档命中', () => {
    const cases: [number, string][] = [
      [1, '0.500000'],
      [4, '0.650000'],
      [10, '0.800000'],
      [30, '2.500000'],
      [60, '3.000000'],
      [120, '5.000000'],
    ]
    for (const [weight, expected] of cases) {
      const { lines } = trialOperationFees([feeItem('fi-out-processing')], {
        category: '出库操作费',
        channelCode: 'ch-jdt-usps',
        qty: 1,
        ticketWeight: weight,
      })
      expect(lines[0].amount).toBe(expected)
    }
  })

  it('TC-WP07-014：费用项未绑渠道的订单不计此费', () => {
    const { lines } = trialOperationFees([feeItem('fi-jdt-order')], {
      category: '出库操作费',
      channelCode: 'ch-chenshi-usps',
      qty: 1,
      ticketWeight: 1,
    })
    expect(lines).toHaveLength(0)
    const bound = trialOperationFees([feeItem('fi-jdt-order')], {
      category: '出库操作费',
      channelCode: 'ch-jdt-usps',
      qty: 1,
      ticketWeight: 1,
    })
    expect(bound.lines[0].amount).toBe('0.500000')
  })

  // 盘点 A11：mock 试算与后端 FeeCalculationService 同口径（五标量全消费）。
  // 判别值同 frontend/README §46 真后端抽验（单价 1/件、freeQty 2、min 3、max 8）。
  it('A11 五标量：freeQty 扣减 / 全额减免不出线 / min 下限 / max 封顶', () => {
    const item = { ...feeItem('fi-out-handling'), freeQty: 2, minCharge: 3, maxCharge: 8 }
    const run = (qty: number) =>
      trialOperationFees([item], {
        category: '出库操作费',
        channelCode: 'ch-jdt-usps',
        qty,
        ticketWeight: 1,
      })
    expect(run(10).lines[0].amount).toBe('8.000000') // (10−2)×1
    expect(run(4).lines[0].amount).toBe('3.000000') // (4−2)×1=2 → minCharge 3
    expect(run(20).lines[0].amount).toBe('8.000000') // (20−2)×1=18 → maxCharge 8
    expect(run(1).lines).toHaveLength(0) // 减免覆盖全部计费量 → 不出线
    expect(run(2).lines).toHaveLength(0) // 扣后恰 0 → 不出线
  })

  it('A11 dimDivisor：体积重按费用项除数换算（null 缺省 5000），lb 按 kg 换算不走 166', () => {
    const base = {
      ...feeItem('fi-out-processing'),
      weightUnit: 'kg' as const,
      rules: [
        {
          conditions: [],
          tiers: [
            { rangeFrom: null, rangeTo: 16, unitPrice: 1 },
            { rangeFrom: 16, rangeTo: null, unitPrice: 10 },
          ],
        },
      ],
    }
    const ctx = {
      category: '出库操作费' as const,
      channelCode: 'ch-jdt-usps',
      qty: 1,
      ticketWeight: 1,
      length: 90,
      width: 100,
      height: 10, // 90000cm³
    }
    // 除数 6000 → 体积重 15kg 落一档；缺省 5000 → 18kg 落二档（§46 判别场景）
    expect(trialOperationFees([{ ...base, dimDivisor: 6000 }], ctx).lines[0].amount).toBe(
      '1.000000',
    )
    expect(trialOperationFees([{ ...base, dimDivisor: null }], ctx).lines[0].amount).toBe(
      '10.000000',
    )
    // lb 口径：50000cm³ ÷ 5000 = 10kg = 22.0462lb（后端 kgToLb），非 in³/166
    const lbItem = {
      ...base,
      weightUnit: 'lb' as const,
      rules: [
        {
          conditions: [],
          tiers: [
            { rangeFrom: null, rangeTo: 20, unitPrice: 1 },
            { rangeFrom: 20, rangeTo: null, unitPrice: 10 },
          ],
        },
      ],
    }
    const lbCtx = { ...ctx, length: 50, width: 100, height: 10 }
    expect(trialOperationFees([lbItem], lbCtx).lines[0].amount).toBe('10.000000')
  })

  // 盘点 A12：逐箱重量事实进试算，ELIGIBLE_BOX_QTY 按上限（含等于）数合格箱。
  it('A12 ELIGIBLE_BOX_QTY：逐箱重量 ≤ 上限（含等于）计箱；无逐箱事实/无上限不出线', () => {
    const item = {
      ...feeItem('fi-out-handling'),
      billingVariable: 'ELIGIBLE_BOX_QTY' as const,
      boxWeightLimitLb: 50,
      rules: [{ conditions: [], tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 2 }] }],
    }
    const ctx = {
      category: '出库操作费' as const,
      channelCode: 'ch-jdt-usps',
      qty: 3,
      ticketWeight: 140,
    }
    const hit = trialOperationFees([item], { ...ctx, boxWeightsLb: [10, 50, 80] })
    expect(hit.lines[0].amount).toBe('4.000000') // 10、50 两箱合格 × 2
    expect(hit.lines[0].note).toContain('合格箱数 2')
    // 未带逐箱事实 → 空箱集计费量 0 → 不出线（与后端空 boxWeightsLb 同口径）
    expect(trialOperationFees([item], ctx).lines).toHaveLength(0)
    // 上限为 null → measure 为空跳过（保存面已拦截，引擎兜底同后端）
    expect(
      trialOperationFees([{ ...item, boxWeightLimitLb: null }], {
        ...ctx,
        boxWeightsLb: [10],
      }).lines,
    ).toHaveLength(0)
    // BOX_QTY 取箱数事实（缺省由逐箱集长度派生）
    const boxQtyItem = { ...item, billingVariable: 'BOX_QTY' as const, boxWeightLimitLb: null }
    expect(
      trialOperationFees([boxQtyItem], { ...ctx, boxWeightsLb: [10, 50, 80] }).lines[0].amount,
    ).toBe('6.000000')
  })

  it('A11 规则条件 AND / 多行叠加 / 无档命中不出线（不回落末档）', () => {
    const conditional = {
      ...feeItem('fi-out-handling'),
      rules: [
        {
          conditions: [
            { field: 'ARRIVAL_TYPE' as const, operator: 'EQ' as const, value: 'CARTON' },
          ],
          tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 1 }],
        },
        {
          conditions: [
            { field: 'HAS_RELABEL_WORK' as const, operator: 'EQ' as const, value: 'true' },
          ],
          tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 0.5 }],
        },
      ],
    }
    const ctx = {
      category: '出库操作费' as const,
      channelCode: 'ch-jdt-usps',
      qty: 2,
      ticketWeight: 1,
    }
    expect(trialOperationFees([conditional], ctx).lines).toHaveLength(0)
    const both = trialOperationFees([conditional], {
      ...ctx,
      arrivalType: 'CARTON',
      hasRelabelWork: true,
    })
    expect(both.lines).toHaveLength(2) // 多行命中叠加（后端同口径）
    expect(both.total).toBe('3.000000')
    // 票总重超最大档（120lb）→ 无档命中不出线，不再回落末档价
    expect(
      trialOperationFees([feeItem('fi-out-processing')], { ...ctx, ticketWeight: 121 }).lines,
    ).toHaveLength(0)
  })

  it('A11 定价模式与方案调整：FLAT 不消费 freeQty、PER_UNIT 票数计费量 1、调整字面执行', () => {
    const flat = { ...feeItem('fi-out-processing'), freeQty: 5, minCharge: 2 }
    const flatRes = trialOperationFees([flat], {
      category: '出库操作费',
      channelCode: 'ch-jdt-usps',
      qty: 9,
      ticketWeight: 1,
    })
    expect(flatRes.lines[0].amount).toBe('2.000000') // 档价 0.5 → minCharge 2，freeQty 不扣
    const adjusted = trialOperationFees([feeItem('fi-out-handling')], {
      category: '出库操作费',
      channelCode: 'ch-jdt-usps',
      qty: 10,
      ticketWeight: 1,
      adjustments: [{ feeItemId: 'fi-out-handling', type: '乘', value: 120 }],
    })
    expect(adjusted.lines[0].amount).toBe('12.000000') // 单价 1×(120/100)=1.2 × 10 件
  })
})

describe('计费重管线（§7.4 P0005：触发四选一 / 步长 / 最低计费重）', () => {
  const pipe = (args: Parameters<typeof runBillingWeightPipeline>[0]) =>
    runBillingWeightPipeline({ unit: 'kg', carry: false, volume: 0, ...args })

  it('P5-01 倍数阈值临界（含等号）：1.999 不触发 / 恰 2.000 触发 / 体积重 6 < 实重 5×2 不触发', () => {
    const params = { volumetricTriggerMode: '倍数阈值' as const, volumetricMultipleThreshold: 2 }
    expect(pipe({ actualWeight: 1, volumetricWeight: 1.999, params }).afterTrigger).toBe(1)
    expect(pipe({ actualWeight: 1, volumetricWeight: 2, params }).afterTrigger).toBe(2)
    expect(pipe({ actualWeight: 5, volumetricWeight: 6, params }).afterTrigger).toBe(5)
    const hit = pipe({ actualWeight: 1, volumetricWeight: 2, params })
    expect(hit.decision.triggered).toBe(true)
    expect(hit.steps.join()).toContain('倍数阈值')
  })

  it('P5-02 体积阈值（不含等号）：99999 不触发 / 恰 100000 不触发 / 100001 触发取大', () => {
    const params = { volumetricTriggerMode: '体积阈值' as const, volumetricVolumeThreshold: 100000 }
    const base = { actualWeight: 1, volumetricWeight: 20.0002, params }
    expect(pipe({ ...base, volume: 99999 }).afterTrigger).toBe(1)
    expect(pipe({ ...base, volume: 100000 }).afterTrigger).toBe(1)
    expect(pipe({ ...base, volume: 100001 }).afterTrigger).toBe(20.0002)
  })

  it('P5-03 实重阈值（不含等号）：实重恰 3 不触发 / 3.5 触发取大 10', () => {
    const params = { volumetricTriggerMode: '实重阈值' as const, volumetricActualThreshold: 3 }
    expect(pipe({ actualWeight: 3, volumetricWeight: 10, params }).afterTrigger).toBe(3)
    expect(pipe({ actualWeight: 3.5, volumetricWeight: 10, params }).afterTrigger).toBe(10)
  })

  it('非「总是」模式未配对应阈值 → 回落总是取大并在 trace 注明（不静默按 0）', () => {
    const d = decideVolumetricTrigger({ volumetricTriggerMode: '倍数阈值' }, 1, 5, 0)
    expect(d.triggered).toBe(true)
    expect(d.thresholdMissing).toBe(true)
    expect(d.note).toContain('回落总是取大')
  })

  it('P5-04 进位步长：0.5 → 1.5、0.1 → 1.3、克级 0.001 → 1.235；步长 1 覆盖二值关；无步长沿用二值', () => {
    expect(applyCarryStep(1.2, 0.5)).toBe(1.5)
    expect(applyCarryStep(1.23, 0.1)).toBe(1.3)
    expect(applyCarryStep(1.2345, 0.001)).toBe(1.235)
    const base = { actualWeight: 1.2, volumetricWeight: 0 }
    expect(pipe({ ...base, params: { carryStep: 1 } }).billableWeight).toBe(2)
    expect(pipe({ ...base, params: {} }).billableWeight).toBe(1.2)
    expect(pipe({ ...base, carry: true, params: {} }).billableWeight).toBe(2)
    expect(pipe({ ...base, params: { carryStep: 0.5 } }).appliedStep).toBe(0.5)
  })

  it('P5-05 物流费级最低计费重：最低 40 使 10kg 票计费重 40，trace 标来源「物流费级」', () => {
    const r = pipe({ actualWeight: 10, volumetricWeight: 0, params: { minBillingWeight: 40 } })
    expect(r.billableWeight).toBe(40)
    expect(r.minSource).toBe('物流费级')
    expect(r.steps.join()).toContain('来源：物流费级')
  })
})

describe('分区三方式匹配（§7.4 P0005：清单 > 前缀 > 区间 > 无范围行）', () => {
  it('P5-08 前缀 > 区间、长前缀 > 短前缀、字母前缀命中英邮编（不区分大小写）', () => {
    const s: ZoneScheme = {
      id: 'p5-08',
      name: '前缀测试',
      rows: [
        { zone: 'Z8', country: 'US', zipFrom: '10000', zipTo: '34299' },
        { zone: 'Z9', country: 'US', zipFrom: '303', zipTo: null, matchType: '前缀' },
        { zone: 'Z1', country: 'US', zipFrom: '90', zipTo: null, matchType: '前缀' },
        { zone: 'Z2', country: 'US', zipFrom: '902', zipTo: null, matchType: '前缀' },
      ],
    }
    const atl = matchZone(s, 'US', '30301')
    expect(atl?.row.zone).toBe('Z9')
    expect(atl?.matchType).toBe('前缀')
    expect(atl?.matchedValue).toBe('303')
    expect(matchZone(s, 'US', '90210')?.row.zone).toBe('Z2')
    const uk = matchZone(scheme('zs-p0005'), 'GB', 'iv1 1aa')
    expect(uk?.row.zone).toBe('Z5')
    expect(uk?.matchType).toBe('前缀')
  })

  it('P5-09 清单精确 > 前缀 > 区间三级回落，trace 记命中方式与命中值', () => {
    const s: ZoneScheme = {
      id: 'p5-09',
      name: '清单测试',
      rows: [
        { zone: 'Z7', country: 'US', zipFrom: '60000', zipTo: '60999' },
        { zone: 'Z8', country: 'US', zipFrom: '606', zipTo: null, matchType: '前缀' },
        {
          zone: 'Z9',
          country: 'US',
          zipFrom: null,
          zipTo: null,
          matchType: '清单',
          listValues: ['60601'],
        },
      ],
    }
    const exact = matchZone(s, 'US', '60601')
    expect(exact?.row.zone).toBe('Z9')
    expect(exact?.matchType).toBe('清单')
    expect(exact?.matchedValue).toBe('60601')
    expect(matchZone(s, 'US', '60602')?.row.zone).toBe('Z8')
    expect(matchZone(s, 'US', '60701')?.row.zone).toBe('Z7')
    expect(matchZone(scheme('zs-p0005'), 'US', '60601')?.row.zone).toBe('Z9')
  })

  it('P5-13 优先级全序与边界：哨兵只命中字面 00000、空前缀永不命中、无范围行只兜底', () => {
    const sentinel = matchZone(scheme('zs-jdt'), 'US', '00000')
    expect(sentinel?.matchType).toBe('区间')
    const emptyPrefix: ZoneScheme = {
      id: 'p5-13',
      name: '空前缀',
      rows: [
        { zone: 'Z1', country: 'US', zipFrom: '', zipTo: null, matchType: '前缀' },
        { zone: 'Z2', country: 'US', zipFrom: '90000', zipTo: '99999' },
      ],
    }
    expect(matchZone(emptyPrefix, 'US', '90210')?.row.zone).toBe('Z2')
    expect(matchZone(emptyPrefix, 'US', '60601')).toBeNull()
  })

  it('保存报警与清单导入：前缀为空 / 清单为空报警；批量导入分隔解析去重', () => {
    const s: ZoneScheme = {
      id: 'p5-warn',
      name: '报警测试',
      rows: [
        { zone: 'Z1', country: 'US', zipFrom: '', zipTo: null, matchType: '前缀' },
        {
          zone: 'Z2',
          country: 'US',
          zipFrom: null,
          zipTo: null,
          matchType: '清单',
          listValues: [],
        },
      ],
    }
    const warnings = validateZoneScheme(s)
    expect(warnings.some((w) => w.includes('前缀为空'))).toBe(true)
    expect(warnings.some((w) => w.includes('清单为空'))).toBe(true)
    expect(parseZoneListImport('60601, 60602；60603\n60601')).toEqual(['60601', '60602', '60603'])
  })

  it('P5-12 模板同步携带管线参数：同步后物流费参数与模板一致', () => {
    const template = {
      ...MOCK_FREIGHT_TEMPLATES[0],
      volumetricTriggerMode: '倍数阈值' as const,
      volumetricMultipleThreshold: 2,
      carryStep: 0.5,
      minBillingWeight: 3,
    }
    const synced = syncFreightFromTemplate(freight('fr-musetest-main'), template)
    expect(synced.volumetricTriggerMode).toBe('倍数阈值')
    expect(synced.volumetricMultipleThreshold).toBe(2)
    expect(synced.carryStep).toBe(0.5)
    expect(synced.minBillingWeight).toBe(3)
  })
})

describe('试算同源（§7.6 P0005：管线 trace 与附加费最低计费重承载）', () => {
  const testScheme: ZoneScheme = {
    id: 'zs-test',
    name: '测试分区',
    rows: [{ zone: 'Z2', country: 'US', zipFrom: '90000', zipTo: '99999' }],
  }
  const mkFreight = (patch: Partial<Freight> = {}): Freight => ({
    id: 'fr-test',
    name: '测试物流费',
    channelCode: 'ch-test',
    method: '段总价',
    unit: 'lb',
    divisor: 166,
    carry: false,
    zoneSchemeId: 'zs-test',
    templateId: 'tpl-test',
    bands: [
      { zone: 'Z2', endWeight: 20, price: 5 },
      { zone: 'Z2', endWeight: 100, price: 20 },
    ],
    overagePerUnit: null,
    zoneParams: [],
    fuelRuleId: null,
    surchargeIds: [],
    templateSyncedAt: '2026-12-06',
    enabled: true,
    ...patch,
  })
  const trialArgs = (patch: Partial<Parameters<typeof trialFreight>[0]> = {}) => ({
    freight: mkFreight(),
    scheme: testScheme,
    country: 'US',
    zip: '90210',
    actualWeight: 10,
    length: 1,
    width: 1,
    height: 1,
    date: '2026-12-01',
    surcharges: [] as SurchargeDef[],
    ...patch,
  })

  it('P5-06 附加费携带最低计费重：10lb 票被改写至 40、段价随之跳段，trace 含改写与来源', () => {
    const ahs: SurchargeDef = {
      id: 'sur-ahs-test',
      name: 'AHS测试附加费',
      category: '附加费',
      calcType: '固定金额',
      amount: 10,
      condition: '全部',
      dateWindows: [],
      minBillingWeight: 40,
    }
    const r = trialFreight(trialArgs({ surcharges: [ahs] }))
    expect(r.billableWeight).toBe(40)
    expect(r.baseFreight).toBe('20.000000')
    expect(r.total).toBe('30.000000')
    expect(r.steps.join()).toContain('最低计费重改写')
    expect(r.steps.join()).toContain('AHS测试附加费')
  })

  it('P5-07 互斥承载双向：取大胜出项携带生效、被裁项不生效；优先级胜出项携带生效', () => {
    const mk = (patch: Partial<SurchargeDef>): SurchargeDef => ({
      id: 'x',
      name: 'x',
      category: '附加费',
      calcType: '固定金额',
      condition: '全部',
      dateWindows: [],
      mutexGroup: 'G',
      ...patch,
    })
    const byMax = trialFreight(
      trialArgs({
        surcharges: [
          mk({ id: 'a', name: '甲', amount: 10, minBillingWeight: 40, mutexMode: '取大' }),
          mk({ id: 'b', name: '乙', amount: 6, minBillingWeight: 90, mutexMode: '取大' }),
        ],
      }),
    )
    expect(byMax.billableWeight).toBe(40)
    const byPriority = trialFreight(
      trialArgs({
        surcharges: [
          mk({
            id: 'a',
            name: '甲',
            amount: 10,
            minBillingWeight: 40,
            mutexMode: '优先级',
            mutexOrder: 2,
          }),
          mk({
            id: 'b',
            name: '乙',
            amount: 6,
            minBillingWeight: 90,
            mutexMode: '优先级',
            mutexOrder: 1,
          }),
        ],
      }),
    )
    expect(byPriority.billableWeight).toBe(90)
    expect(byPriority.dropped.map((d) => d.name)).toContain('甲')
  })

  it('P5-10 试算 trace 含触发模式 / 管线逐步 / 分区命中方式，试算值与管线一致', () => {
    const r = trialFreight({
      freight: freight('fr-p0005-multiple'),
      scheme: scheme('zs-musetest'),
      country: 'US',
      zip: '90210',
      actualWeight: 0.5,
      length: 30,
      width: 20,
      height: 10,
      date: '2026-12-01',
      surcharges: [],
    })
    // 体积 6000cm³、除数 6000 → 体积重 1.0，恰 = 实重 0.5 × 2（含等号触发）→ 计费重 1.0
    expect(r.billableWeight).toBe(1)
    expect(r.total).toBe('30.000000')
    const joined = r.steps.join()
    expect(joined).toContain('倍数阈值')
    expect(joined).toContain('管线①')
    expect(joined).toContain('管线③')
    expect(joined).toContain('管线④')
    expect(joined).toContain('匹配方式=区间')
    expect(r.matchType).toBe('区间')
  })
})
