import { describe, expect, it } from 'vitest'
import {
  ALL_CHANNELS,
  adjustmentExplanation,
  applyAdjustment,
  bandPriceFor,
  customersEligibleForNewPlan,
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
  planEffectiveStatus,
  resolveSurcharges,
  syncFreightFromTemplate,
  trialFreight,
  trialOperationFees,
  unboundFeeItemsForChannel,
  validateBandRows,
  validateFeeItem,
  validateFeeItemChannels,
  validateZoneScheme,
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
  it('F14：适用渠道清空 → 「物流渠道不能为空」拦截；显式全部渠道合法', () => {
    expect(validateFeeItemChannels({ applicableChannels: [] })).toBe('物流渠道不能为空')
    expect(validateFeeItemChannels({ applicableChannels: ALL_CHANNELS })).toBeNull()
    expect(validateFeeItemChannels({ applicableChannels: ['ch-jdt-usps'] })).toBeNull()
  })

  it('★ TC-WP07-011：条件变量「装柜方式」无录入字段 → 死规则报警', () => {
    const { errors, warnings } = validateFeeItem(feeItem('fi-fcl-unload'))
    expect(errors).toEqual([])
    expect(warnings.some((w) => w.includes('装柜方式') && w.includes('死规则'))).toBe(true)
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
})
