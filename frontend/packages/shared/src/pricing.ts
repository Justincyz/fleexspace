/**
 * 计费地基 Mock 数据层 —— 第 2 波（计费地基 4 页：物流管理 / 运费设置 / 报价设置 / 费用试算）。
 * 后端计费接口（WP-07/WP-08）就绪后，本层函数签名即接口契约，页面层不感知替换。
 *
 * 口径来源：规格第 7 章（计费引擎）——
 * - §7.1 方案：客户 × 仓库 × 有效期打包、须审核；同客户同仓同时段只一份应收方案（硬约束）；
 *   应收/应付同表管理、类型区分；方案调整只有 加/减/乘、按件字面执行，
 *   「乘 1.20%」= ×0.012 是最大误配陷阱，UI 必须明示换算结果（TC-WP07-005 ★）。
 * - §7.2 操作费：计费变量 1 个 × 条件变量 ≤3（AND、多行命中叠加）；适用渠道必填非空、
 *   「全部渠道」为显式取值、不得以空数组表示全部（F14 定论，2026-12-06 回填）；
 *   操作费分档重量必须真正执行体积重取大（领星原行为不生效，复刻修正，TC-WP07-009 ★）；
 *   条件变量必须与单据可录入字段一一对应，否则是永不触发的死规则（TC-WP07-011 ★）。
 * - §7.4 物流费：计费方式三选一（段总价 / 公式型 / 首续重，P0001）；模板与物流费是快照关系，
 *   模板变更不传播、须差异提示 + 一键同步（TC-WP08-009 ★）；分区最具体优先匹配，
 *   空邮编范围行禁止通配抢先命中（TC-WP08-007 ★）；段表导入整文件原子校验
 *   （结束重量 ≤3 位小数、段不连续拦截，TC-WP08-010/011）；
 *   计费重管线四步（触发取大 → 最低计费重 → 步长进位 → 落段/代入）、体积重触发四选一、
 *   进位步长、最低计费重双承载、分区行三方式匹配（清单 > 前缀 > 区间 > 无范围行）
 *   为补丁 P0005 口径（2026-12-06 用户批准并入规格 §7.4/§7.6；与后端 BillingWeights /
 *   ZoneMatcher 同口径，机制清单 P5-01~P5-13）。
 * - §7.5 附加费：生效日期窗（P0002）、互斥组取大/优先级（P0002）、燃油外挂费率（P0002）、
 *   税费按附加费类目处理（D0005）；燃油基数「运费（含附加费）」= 基础运费 + 全部其他附加费。
 * - §7.6 试算：覆盖运费 + 操作费（复刻要求，领星只试运费）；仓租只给估算口径说明；
 *   公式型/首续重按同一公式逐项列明；试算不显示包材行（F2，TC-WP07-022 ★）。
 *
 * 演示数据：领星实测保留的 MUSETEST 对象（QS26112100 总报价方案、QS26112400 鲸达通方案、
 * 辰狮 USPS 段表、FedEx Ground 燃油 29% 等），金额锚点与实测一致。
 */

import { formatMoney, microToString, moneyToMicro } from './money'
import { volumetricWeightKg, volumetricWeightLb } from './units'

// ---------------------------------------------------------------------------
// 物流商 / 物流渠道（启动文档第 2 波 #13 物流管理）
// ---------------------------------------------------------------------------

export interface LogisticsCarrier {
  /** 服务端实体 id（real 回读；mock 种子无） */
  id?: number
  code: string
  name: string
  /** 自定义物流商为仓方自建；系统物流商为平台预置 */
  kind: '自定义物流商' | '系统物流商'
  enabled: boolean
}

export type ChannelKind = '物流商渠道' | '上传物流面单' | '无需物流服务'

export interface LogisticsChannel {
  /** 服务端实体 id（real 回读；mock 种子无） */
  id?: number
  code: string
  name: string
  carrierCode: string
  kind: ChannelKind
  /** 绑仓：渠道可服务的仓库编码 */
  warehouseCodes: string[]
  /** 绑物流费：渠道计价所用的物流费 id（无需物流服务/上传面单可为空） */
  freightId: string | null
  enabled: boolean
}

export const MOCK_CARRIERS: LogisticsCarrier[] = [
  { code: 'JDT', name: 'MUSETEST-鲸达通', kind: '自定义物流商', enabled: true },
  { code: 'CHENSHI', name: '辰狮', kind: '自定义物流商', enabled: true },
  { code: 'YUNTU', name: '云途', kind: '系统物流商', enabled: true },
]

export const MOCK_CHANNELS: LogisticsChannel[] = [
  {
    code: 'ch-jdt-usps',
    name: 'MUSETEST-JDT-USPS',
    carrierCode: 'JDT',
    kind: '物流商渠道',
    warehouseCodes: ['MUSEZIYING'],
    freightId: 'fr-jdt-usps',
    enabled: true,
  },
  {
    code: 'ch-jdt-gofo',
    name: 'MUSETEST-JDT-GOFO',
    carrierCode: 'JDT',
    kind: '物流商渠道',
    warehouseCodes: ['MUSEZIYING'],
    freightId: 'fr-jdt-gofo',
    enabled: true,
  },
  {
    code: 'ch-jdt-fedex',
    name: 'MUSETEST-JDT-FEDEX',
    carrierCode: 'JDT',
    kind: '物流商渠道',
    warehouseCodes: ['MUSEZIYING'],
    freightId: 'fr-fedex-ground',
    enabled: true,
  },
  {
    code: 'ch-jdt-fedex-eco',
    name: 'MUSETEST-JDT-FEDEXECONOMY',
    carrierCode: 'JDT',
    kind: '物流商渠道',
    warehouseCodes: ['MUSEZIYING'],
    freightId: null,
    enabled: true,
  },
  {
    code: 'ch-chenshi-usps',
    name: 'MUSETEST-辰狮USPS',
    carrierCode: 'CHENSHI',
    kind: '物流商渠道',
    warehouseCodes: ['MUSEZIYING'],
    freightId: 'fr-chenshi-usps',
    enabled: true,
  },
  {
    code: 'ch-upload-label',
    name: '上传物流面单',
    carrierCode: '',
    kind: '上传物流面单',
    warehouseCodes: ['MUSEZIYING'],
    freightId: null,
    enabled: true,
  },
  {
    code: 'ch-no-service',
    name: '无需物流服务',
    carrierCode: '',
    kind: '无需物流服务',
    warehouseCodes: ['MUSEZIYING'],
    freightId: 'fr-musetest-main',
    enabled: true,
  },
  {
    code: 'ch-yuntu-line',
    name: '云途专线',
    carrierCode: 'YUNTU',
    kind: '物流商渠道',
    warehouseCodes: ['MUSEZIYING'],
    freightId: null,
    enabled: true,
  },
]

export function channelName(code: string): string {
  return MOCK_CHANNELS.find((c) => c.code === code)?.name ?? code
}

// ---------------------------------------------------------------------------
// 分区方案（规格 §7.4）
// ---------------------------------------------------------------------------

/** 分区行匹配方式（规格 §7.4 P0005：行级三选一，同方案可混用） */
export type ZoneMatchType = '区间' | '前缀' | '清单'

export interface ZoneRow {
  zone: string
  country: string
  /**
   * 区间行 = 邮编段起（null = 无邮编范围，仅国家行）；
   * 前缀行 = 邮编前缀（存于 zipFrom，zipTo 忽略，契约 ZoneRow 同口径）。
   */
  zipFrom: string | null
  /** 邮编段止（仅区间行） */
  zipTo: string | null
  /** 匹配方式（缺省 = 区间，存量行零迁移；契约 matchType RANGE/PREFIX/LIST） */
  matchType?: ZoneMatchType
  /** 清单行 = 邮编枚举（一行一值，精确命中；契约 listValues） */
  listValues?: string[]
}

export interface ZoneScheme {
  id: string
  name: string
  rows: ZoneRow[]
}

const SENTINEL = '00000'

function isSentinelRow(row: ZoneRow): boolean {
  return row.zipFrom === SENTINEL && row.zipTo === SENTINEL
}

/** 行的匹配方式（未标注的存量行按区间行处理） */
export function zoneRowMatchType(row: ZoneRow): ZoneMatchType {
  return row.matchType ?? '区间'
}

/** 分区行的具体度：有邮编段 > 仅国家行；段越窄越具体（TC-WP08-007 最具体优先） */
export function zoneRowSpecificity(row: ZoneRow): number {
  if (row.zipFrom === null || row.zipTo === null || isSentinelRow(row)) return 0
  const span = Math.abs(Number(row.zipTo) - Number(row.zipFrom))
  return 1_000_000 - (Number.isFinite(span) ? span : 999_999)
}

/** 命中方式（试算/费用单 trace 列明：区间/前缀/清单/无范围行，规格 §7.6） */
export type ZoneHitKind = '清单' | '前缀' | '区间' | '无范围行'

export interface ZoneMatch {
  row: ZoneRow
  /** 是否仅靠「无邮编范围行」兜底命中（具体段未命中） */
  fallbackOnly: boolean
  /** 本次命中的方式 */
  matchType: ZoneHitKind
  /** 命中值（清单 = 命中的枚举值；前缀 = 命中的前缀；区间 = 段；无范围行 = null） */
  matchedValue: string | null
}

/**
 * 分区匹配（规格 §7.4：最具体优先，P0005 扩展为三方式统一优先级，与后端 ZoneMatcher 同口径）：
 * 清单精确命中 > 前缀命中（前缀长者优先）> 区间命中（范围窄者优先）> 无邮编范围行。
 * 前缀不区分大小写（英邮编字母前缀可用）、空前缀永不命中；
 * 哨兵段 00000-00000 只命中字面邮编 00000 本身，不作兜底（TC-WP08-008）；
 * 无邮编范围行只作最后兜底，不得抢先通配命中（领星原行为按行序首命中，30301 被空行吞掉误计低价）。
 */
export function matchZone(scheme: ZoneScheme, country: string, zip: string): ZoneMatch | null {
  const candidates = scheme.rows.filter((r) => r.country === country || r.country === '')
  const listHit = candidates.find(
    (r) => zoneRowMatchType(r) === '清单' && (r.listValues ?? []).some((v) => v === zip),
  )
  if (listHit) return { row: listHit, fallbackOnly: false, matchType: '清单', matchedValue: zip }
  const upperZip = zip.toUpperCase()
  const prefixHits = candidates
    .filter(
      (r) =>
        zoneRowMatchType(r) === '前缀' &&
        r.zipFrom !== null &&
        r.zipFrom !== '' &&
        upperZip.startsWith((r.zipFrom as string).toUpperCase()),
    )
    .sort((a, b) => (b.zipFrom as string).length - (a.zipFrom as string).length)
  if (prefixHits.length) {
    return {
      row: prefixHits[0],
      fallbackOnly: false,
      matchType: '前缀',
      matchedValue: prefixHits[0].zipFrom,
    }
  }
  const ranged = candidates
    .filter((r) => zoneRowMatchType(r) === '区间' && r.zipFrom !== null && r.zipTo !== null)
    .filter((r) => zip >= (r.zipFrom as string) && zip <= (r.zipTo as string))
    .sort((a, b) => zoneRowSpecificity(b) - zoneRowSpecificity(a))
  if (ranged.length) {
    const row = ranged[0]
    return {
      row,
      fallbackOnly: false,
      matchType: '区间',
      matchedValue: `${row.zipFrom}~${row.zipTo}`,
    }
  }
  const fallback = candidates.find((r) => zoneRowMatchType(r) === '区间' && r.zipFrom === null)
  if (fallback)
    return { row: fallback, fallbackOnly: true, matchType: '无范围行', matchedValue: null }
  return null
}

/**
 * 分区方案保存校验（规格 §7.4）：无邮编范围行会作全国兜底，须报警确认；
 * 前缀行为空 / 清单行为空同样报警（与后端保存报警同口径：这类行永不命中，多为漏配）。
 */
export function validateZoneScheme(scheme: ZoneScheme): string[] {
  const warnings: string[] = []
  for (const row of scheme.rows) {
    const kind = zoneRowMatchType(row)
    if (kind === '前缀' && (row.zipFrom === null || row.zipFrom === '')) {
      warnings.push(`分区 ${row.zone} 前缀为空：前缀行未填邮编前缀将永不命中，保存前请确认`)
      continue
    }
    if (kind === '清单' && !(row.listValues ?? []).length) {
      warnings.push(`分区 ${row.zone} 清单为空：清单行未录入任何邮编将永不命中，保存前请确认`)
      continue
    }
    if (kind === '区间' && row.zipFrom === null) {
      warnings.push(
        `分区 ${row.zone} 无邮编范围：将作为 ${row.country || '全部国家'} 的兜底行，` +
          '只在无具体邮编段命中时生效，保存前请确认',
      )
    }
    if (kind === '区间' && row.zipFrom !== null && row.zipTo !== null && row.zipFrom > row.zipTo) {
      warnings.push(`分区 ${row.zone} 邮编段起止颠倒（${row.zipFrom} > ${row.zipTo}）`)
    }
  }
  return warnings
}

/** 清单批量导入解析：逗号/分号/换行分隔，去空白与重复（整体替换语义由调用方执行，P5-11） */
export function parseZoneListImport(text: string): string[] {
  const values = text
    .split(/[,，;；\r\n]+/)
    .map((v) => v.trim())
    .filter((v) => v.length > 0)
  return [...new Set(values)]
}

// ---------------------------------------------------------------------------
// 计费重管线（规格 §7.4 P0005：物流费级，顺序固定，与后端 BillingWeights.pipeline 同口径）
// ① 触发取大 → ② 最低计费重 → ③ 步长进位 → ④ 落段/代入（在计价处）
// ---------------------------------------------------------------------------

/** 体积重触发模式四选一（契约 volumetricTriggerMode：ALWAYS/VOLUME_THRESHOLD/MULTIPLE_THRESHOLD/ACTUAL_WEIGHT_THRESHOLD） */
export type VolumetricTriggerMode = '总是' | '体积阈值' | '倍数阈值' | '实重阈值'

/** 计费重管线参数（物流费级；模板同名字段经快照同步携带，契约 v1.0.3） */
export interface BillingWeightParams {
  /** 体积重触发模式（空 = 总是） */
  volumetricTriggerMode?: VolumetricTriggerMode | null
  /** 体积阈值（物流费体积单位：kg 制 cm³ / lb 制 in³） */
  volumetricVolumeThreshold?: number | null
  /** 倍数阈值（体积重 ≥ 实重 × 倍数才取大） */
  volumetricMultipleThreshold?: number | null
  /** 实重阈值（物流费重量单位；实重 > 阈值才取大） */
  volumetricActualThreshold?: number | null
  /** 进位步长（1 / 0.5 / 0.1 / 克级 0.001；空 = 沿用二值 carry 开关，设置后覆盖之） */
  carryStep?: number | null
  /** 物流费级最低计费重（空 = 不设） */
  minBillingWeight?: number | null
}

export interface VolumetricTriggerDecision {
  mode: VolumetricTriggerMode
  /** 是否触发体积重取大 */
  triggered: boolean
  /** 非「总是」模式未配对应阈值 → 回落总是取大（配置缺失不静默按 0，后端同口径） */
  thresholdMissing: boolean
  note: string
}

/**
 * 体积重触发判定（规格 §7.4 P0005；临界口径与后端逐字一致）：
 * 体积阈值 = 包裹体积 > 阈值（不含等号）；倍数阈值 = 体积重 ≥ 实重 × 倍数（含等号，
 * 云途新西兰式「体积重达实重 2 倍才按体积重」即此模式）；实重阈值 = 实重 > 阈值（不含等号）。
 * 未达触发条件时计费重候选 = 实重（仍继续管线 ②③）。
 */
export function decideVolumetricTrigger(
  params: BillingWeightParams,
  actualWeight: number,
  volumetricWeight: number,
  volume: number,
): VolumetricTriggerDecision {
  const mode = params.volumetricTriggerMode ?? '总是'
  switch (mode) {
    case '总是':
      return {
        mode,
        triggered: true,
        thresholdMissing: false,
        note: '触发模式=总是：体积重与实重取大',
      }
    case '体积阈值': {
      const t = params.volumetricVolumeThreshold
      if (t === null || t === undefined) {
        return {
          mode,
          triggered: true,
          thresholdMissing: true,
          note: '触发模式=体积阈值：未配体积阈值，回落总是取大',
        }
      }
      const triggered = volume > t
      return {
        mode,
        triggered,
        thresholdMissing: false,
        note: `触发模式=体积阈值：体积 ${volume} ${triggered ? '>' : '≤'} 阈值 ${t} → ${triggered ? '与实重取大' : '按实重'}`,
      }
    }
    case '倍数阈值': {
      const m = params.volumetricMultipleThreshold
      if (m === null || m === undefined) {
        return {
          mode,
          triggered: true,
          thresholdMissing: true,
          note: '触发模式=倍数阈值：未配倍数阈值，回落总是取大',
        }
      }
      const line = actualWeight * m
      const triggered = volumetricWeight >= line
      return {
        mode,
        triggered,
        thresholdMissing: false,
        note:
          `触发模式=倍数阈值：体积重 ${volumetricWeight} ${triggered ? '≥' : '<'} 实重 ${actualWeight} × ${m} = ${line}` +
          ` → ${triggered ? '按体积重' : '按实重'}`,
      }
    }
    case '实重阈值': {
      const t = params.volumetricActualThreshold
      if (t === null || t === undefined) {
        return {
          mode,
          triggered: true,
          thresholdMissing: true,
          note: '触发模式=实重阈值：未配实重阈值，回落总是取大',
        }
      }
      const triggered = actualWeight > t
      return {
        mode,
        triggered,
        thresholdMissing: false,
        note: `触发模式=实重阈值：实重 ${actualWeight} ${triggered ? '>' : '≤'} 阈值 ${t} → ${triggered ? '与体积重取大' : '按实重'}`,
      }
    }
  }
}

/** 按步长向上进位（CEILING 到步长倍数；步长 1/0.5/0.1/0.001 同式，后端同口径） */
export function applyCarryStep(weight: number, step: number): number {
  return Number((Math.ceil(weight / step - 1e-9) * step).toFixed(6))
}

export interface BillingWeightPipelineResult {
  decision: VolumetricTriggerDecision
  /** ① 触发取大后的候选计费重 */
  afterTrigger: number
  /** ② 生效的最低计费重（null = 无下限生效） */
  effectiveMinBillingWeight: number | null
  /** 最低计费重来源：'物流费级' 或胜出附加费名 */
  minSource: string | null
  /** ② 适用最低计费重后的重量 */
  afterMin: number
  /** ③ 生效步长（null = 不进位；carryStep 优先于二值开关，二值开 = 步长 1） */
  appliedStep: number | null
  /** 管线产出计费重（③ 之后，④ 落段/代入在计价处） */
  billableWeight: number
  /** 逐步说明（calc_trace 前端对应物，试算页逐步呈现，规格 §7.6） */
  steps: string[]
}

/**
 * 计费重管线 ①②③（规格 §7.4）：触发取大 → 最低计费重 → 步长进位。
 * ② 取 max（当前计费重，物流费级最低，命中且互斥胜出的附加费携带最低）——
 * 附加费承载由调用方在附加费裁决后以 surchargeMin 传入（两遍计算，后端同口径：
 * 先以物流费级最低算出胜出集，胜出项携带更高最低时以其重跑 ②③，trace 留改写痕）。
 */
export function runBillingWeightPipeline(args: {
  actualWeight: number
  volumetricWeight: number
  /** 包裹体积（物流费体积单位：kg 制 cm³ / lb 制 in³） */
  volume: number
  unit: 'kg' | 'lb'
  /** 二值进位开关（carryStep 为空时生效） */
  carry: boolean
  params: BillingWeightParams
  /** 互斥胜出附加费携带的最低计费重（第二遍传入） */
  surchargeMin?: { value: number; source: string } | null
}): BillingWeightPipelineResult {
  const { unit, params } = args
  const steps: string[] = []
  const decision = decideVolumetricTrigger(
    params,
    args.actualWeight,
    args.volumetricWeight,
    args.volume,
  )
  const afterTrigger = decision.triggered
    ? Math.max(args.actualWeight, args.volumetricWeight)
    : args.actualWeight
  steps.push(
    `管线①触发取大：实重 ${args.actualWeight}${unit}，体积重 ${args.volumetricWeight}${unit}；${decision.note} → ${afterTrigger}${unit}`,
  )
  const freightMin = params.minBillingWeight ?? null
  let effectiveMin = freightMin
  let minSource: string | null = freightMin !== null ? '物流费级' : null
  if (args.surchargeMin && (effectiveMin === null || args.surchargeMin.value > effectiveMin)) {
    effectiveMin = args.surchargeMin.value
    minSource = args.surchargeMin.source
  }
  const afterMin = effectiveMin !== null ? Math.max(afterTrigger, effectiveMin) : afterTrigger
  steps.push(
    effectiveMin !== null
      ? `管线②最低计费重：max(${afterTrigger}, ${effectiveMin}) = ${afterMin}${unit}（来源：${minSource}）`
      : `管线②最低计费重：未设下限 → ${afterMin}${unit}`,
  )
  const appliedStep =
    params.carryStep !== null && params.carryStep !== undefined
      ? params.carryStep
      : args.carry
        ? 1
        : null
  const billableWeight = appliedStep !== null ? applyCarryStep(afterMin, appliedStep) : afterMin
  steps.push(
    appliedStep !== null
      ? `管线③步长进位：步长 ${appliedStep}${unit} 向上进位 → ${billableWeight}${unit}`
      : `管线③步长进位：不进位 → ${billableWeight}${unit}`,
  )
  return {
    decision,
    afterTrigger,
    effectiveMinBillingWeight: effectiveMin,
    minSource,
    afterMin,
    appliedStep,
    billableWeight,
    steps,
  }
}

// ---------------------------------------------------------------------------
// 运费模板 / 物流费（规格 §7.4；模板 xlsx 导入式，无手工加行）
// ---------------------------------------------------------------------------

export interface BandRow {
  zone: string
  /** 结束重量（段上限，含） */
  endWeight: number
  price: number
}

export interface FreightTemplate extends BillingWeightParams {
  id: string
  name: string
  unit: 'kg' | 'lb'
  /** 体积重除数：公制 5000 / 英制 166 / FedEx 250 */
  divisor: number
  bands: BandRow[]
  updatedAt: string
}

export interface BandImportError {
  /** 1 起的行号（按导入文本行序） */
  row: number
  message: string
}

/** 小数位数（按十进制字符串口径，避免浮点误差） */
export function decimalPlaces(value: number): number {
  const text = String(value)
  const exp = text.split(/[eE]/)
  if (exp.length === 2) {
    const mantissa = exp[0].includes('.') ? exp[0].split('.')[1].length : 0
    return Math.max(0, mantissa - Number(exp[1]))
  }
  return text.includes('.') ? text.split('.')[1].length : 0
}

/**
 * 段表导入校验（规格 §7.4）：整文件原子导入——任一行不合规全文件失败、一条不落。
 * 规则：结束重量最多 3 位小数；同分区结束重量不得重复（碰撞即「重量段不连续」，
 * 如 15.999oz 向上取整与 1.000 撞行，TC-WP08-011）；同分区结束重量须递增。
 */
export function validateBandRows(rows: BandRow[]): BandImportError[] {
  const errors: BandImportError[] = []
  const seen = new Map<string, number>()
  rows.forEach((row, idx) => {
    const line = idx + 1
    // 深挖二十八轮：负重量/负价/Infinity/NaN 此前零错误通过（Infinity
    // 序列化变 null 落模板）；文本与 xlsx 两条导入路共用本校验一处收口。
    if (!Number.isFinite(row.endWeight) || row.endWeight <= 0) {
      errors.push({
        row: line,
        message: `分区 ${row.zone} 结束重量 ${row.endWeight} 须为正数，须修正后整文件重导`,
      })
    }
    if (!Number.isFinite(row.price) || row.price < 0) {
      errors.push({
        row: line,
        message: `分区 ${row.zone} 价格 ${row.price} 须为非负数，须修正后整文件重导`,
      })
    }
    if (decimalPlaces(row.endWeight) > 3) {
      errors.push({
        row: line,
        message: `分区 ${row.zone} 结束重量 ${row.endWeight} 超过 3 位小数，须修正后整文件重导`,
      })
    }
    const key = `${row.zone}|${row.endWeight}`
    if (seen.has(key)) {
      errors.push({
        row: line,
        message: `分区 ${row.zone} 结束重量 ${row.endWeight} 与第 ${seen.get(key)} 行重复（重量段不连续）`,
      })
    } else {
      seen.set(key, line)
    }
    const prev = rows
      .slice(0, idx)
      .filter((r) => r.zone === row.zone)
      .pop()
    if (prev && row.endWeight < prev.endWeight) {
      errors.push({
        row: line,
        message: `分区 ${row.zone} 结束重量 ${row.endWeight} 小于前段 ${prev.endWeight}，段序须递增`,
      })
    }
  })
  return errors
}

/** 解析段表导入文本（每行：分区,结束重量,价格）——定位错误行，绝不静默失败（TC-WP08-028） */
export function parseBandImport(text: string): { rows: BandRow[]; errors: BandImportError[] } {
  const rows: BandRow[] = []
  const errors: BandImportError[] = []
  text
    .split(/\r?\n/)
    .map((l) => l.trim())
    .filter((l) => l.length > 0)
    .forEach((line, idx) => {
      const parts = line.split(/[,，\t]/).map((p) => p.trim())
      if (parts.length !== 3) {
        errors.push({
          row: idx + 1,
          message: `列数应为 3（分区,结束重量,价格），实际 ${parts.length}`,
        })
        return
      }
      const endWeight = Number(parts[1])
      const price = Number(parts[2])
      if (!parts[0] || Number.isNaN(endWeight) || Number.isNaN(price)) {
        errors.push({ row: idx + 1, message: '分区为空或结束重量/价格不是数字' })
        return
      }
      rows.push({ zone: parts[0], endWeight, price })
    })
  if (!errors.length) errors.push(...validateBandRows(rows))
  return { rows, errors }
}

export type FreightMethod = '段总价' | '公式型' | '首续重'

export interface FormulaParams {
  /** 基础费（币种/票，可为 0） */
  baseFee: number
  /** 计费重单价（币种/单位重） */
  perUnitPrice: number
  /** 最低收费（币种/票；null = 不设下限） */
  minCharge: number | null
}

export interface FirstContinuedParams {
  firstWeight: number
  firstPrice: number
  continuedPrice: number
}

export interface FreightZoneParam {
  zone: string
  formula?: FormulaParams
  firstContinued?: FirstContinuedParams
}

export interface Freight extends BillingWeightParams {
  id: string
  name: string
  channelCode: string
  method: FreightMethod
  unit: 'kg' | 'lb'
  divisor: number
  /** 重量进位二值开关（规格 §7.4；carryStep 非空时被步长覆盖，见管线③） */
  carry: boolean
  zoneSchemeId: string
  templateId: string
  /** 段表快照（自模板导入时点复制，模板变更不传播） */
  bands: BandRow[]
  /** 超段续重单价（段总价方式；null = 不设续重） */
  overagePerUnit: number | null
  zoneParams: FreightZoneParam[]
  fuelRuleId: string | null
  surchargeIds: string[]
  /** 快照对应的模板更新时间（与模板 updatedAt 比对判同步状态） */
  templateSyncedAt: string
  enabled: boolean
}

/** 模板/物流费快照同步状态（TC-WP08-009 ★：模板变更必须有未同步提示 + 一键同步入口） */
export function freightSyncStatus(
  freight: Freight,
  template: FreightTemplate,
): '已同步' | '模板已变更未同步' {
  return freight.templateSyncedAt >= template.updatedAt ? '已同步' : '模板已变更未同步'
}

/** 一键同步：把模板段表与计费重管线六参数复制进物流费快照（后端快照同步同口径，P5-12） */
export function syncFreightFromTemplate(freight: Freight, template: FreightTemplate): Freight {
  return {
    ...freight,
    bands: template.bands.map((b) => ({ ...b })),
    volumetricTriggerMode: template.volumetricTriggerMode ?? null,
    volumetricVolumeThreshold: template.volumetricVolumeThreshold ?? null,
    volumetricMultipleThreshold: template.volumetricMultipleThreshold ?? null,
    volumetricActualThreshold: template.volumetricActualThreshold ?? null,
    carryStep: template.carryStep ?? null,
    minBillingWeight: template.minBillingWeight ?? null,
    templateSyncedAt: template.updatedAt,
  }
}

// ---------------------------------------------------------------------------
// 燃油规则（规格 §7.5）
// ---------------------------------------------------------------------------

export type FuelBase = '仅运费' | '运费（含附加费）'

export interface FuelRateSegment {
  from: string
  to: string
  /** 费率 %（固定费率 = 常数 %；外挂费率 = 费率表当期值，实际费率再 × 折扣系数） */
  rate: number
}

export interface FuelRule {
  id: string
  name: string
  source: '固定费率' | '外挂费率'
  base: FuelBase
  segments: FuelRateSegment[]
  /** 外挂费率的折扣系数（按物流费/渠道配置，如官网费率打八折 = 0.8）；固定费率不用 */
  discount?: number
}

/** 按计费日期命中费率段并算实际费率 %（外挂 = 当期值 × 折扣；TC-WP08-038） */
export function fuelRateOn(rule: FuelRule, date: string): number | null {
  const seg = rule.segments.find((s) => date >= s.from && date <= s.to)
  if (!seg) return null
  return rule.source === '外挂费率' ? seg.rate * (rule.discount ?? 1) : seg.rate
}

// ---------------------------------------------------------------------------
// 附加费（规格 §7.5：日期窗 / 互斥组 / 税费类目）
// ---------------------------------------------------------------------------

export type SurchargeCategory = '附加费' | '税费'
export type SurchargeCalcType = '固定金额' | '按重量' | '按运费比例' | '百分比' | '百分比+省州'
export type TaxBase = '运费（含附加费+燃油）' | '基础运费' | '保险金额'

export interface DateWindow {
  from: string
  to: string
}

export interface SurchargeDef {
  id: string
  name: string
  category: SurchargeCategory
  calcType: SurchargeCalcType
  /** 固定金额（币种/票） */
  amount?: number
  /** 按重量单价（币种/单位重） */
  perUnit?: number
  /** 按运费比例 / 百分比（%） */
  percent?: number
  /** 税费计费基数（类目 = 税费时） */
  taxBase?: TaxBase
  /** 百分比+省州：省州 → 比例 % */
  stateRates?: Record<string, number>
  /** 省州表外目的地的缺省比例 %（不得静默按 0，TC-WP08-041） */
  fallbackPercent?: number
  /** 触发条件描述（'全部' = 每票必收） */
  condition: string
  /** 生效日期窗（空 = 长期生效；多个区间任一命中即生效） */
  dateWindows: DateWindow[]
  /** 互斥组名（空 = 不入组、按叠加语义） */
  mutexGroup?: string
  mutexMode?: '取大' | '优先级'
  mutexOrder?: number
  /**
   * 携带的最低计费重（规格 §7.4 P0005，契约 SurchargeSave.minBillingWeight）：
   * 仅当本项命中且在互斥裁决中胜出时，在计费重管线②生效；被裁项携带的不生效。
   */
  minBillingWeight?: number | null
}

/** 附加费在计费日期是否生效（日期窗含首尾；未配窗 = 长期生效；TC-WP08-034/035） */
export function surchargeInWindow(def: SurchargeDef, date: string): boolean {
  if (!def.dateWindows.length) return true
  return def.dateWindows.some((w) => date >= w.from && date <= w.to)
}

export interface SurchargeContext {
  /** 计费日期（物流费附加费以出库完成日为准，按仓库时区） */
  date: string
  baseFreight: number
  billableWeight: number
  /** 目的地省/州（税费百分比+省州用） */
  state?: string
  insuredAmount?: number
  /** 已算定的燃油金额（税费基数「运费（含附加费+燃油）」用） */
  fuelAmount?: number
  /** 已算定的其他附加费合计（同上基数用） */
  otherSurchargesTotal?: number
}

export interface SurchargeLine {
  id: string
  name: string
  /** 6 位小数规范字符串 */
  amount: string
  note?: string
}

export interface SurchargeResolution {
  lines: SurchargeLine[]
  /** 被互斥裁掉的命中项（calc_trace 留痕：项名、金额、裁决原因） */
  dropped: SurchargeLine[]
  trace: string[]
}

function surchargeRawAmount(
  def: SurchargeDef,
  ctx: SurchargeContext,
): { amount: number; note?: string } {
  switch (def.calcType) {
    case '固定金额':
      return { amount: def.amount ?? 0 }
    case '按重量':
      return { amount: (def.perUnit ?? 0) * ctx.billableWeight }
    case '按运费比例':
      return { amount: (ctx.baseFreight * (def.percent ?? 0)) / 100 }
    case '百分比': {
      const base =
        def.taxBase === '基础运费'
          ? ctx.baseFreight
          : def.taxBase === '保险金额'
            ? (ctx.insuredAmount ?? 0)
            : ctx.baseFreight + (ctx.otherSurchargesTotal ?? 0) + (ctx.fuelAmount ?? 0)
      return {
        amount: (base * (def.percent ?? 0)) / 100,
        note: `基数=${def.taxBase ?? ''} ${base}`,
      }
    }
    case '百分比+省州': {
      const rate =
        ctx.state !== undefined && def.stateRates && ctx.state in def.stateRates
          ? def.stateRates[ctx.state]
          : def.fallbackPercent
      if (rate === undefined) return { amount: 0, note: '省州未命中且无缺省比例' }
      return {
        amount: (ctx.baseFreight * rate) / 100,
        note:
          ctx.state !== undefined && def.stateRates && ctx.state in def.stateRates
            ? `省州 ${ctx.state} 比例 ${rate}%`
            : `省州未命中，按缺省比例 ${rate}%`,
      }
    }
  }
}

/**
 * 附加费裁决（规格 §7.5）：日期窗外的项不计费且不生成行；
 * 互斥组内同票多项命中只收一项（取大 = 金额最高；优先级 = 序号最小），
 * 被裁项进 dropped 留痕；未入组项按叠加语义照常计费（TC-WP08-036/037）。
 */
export function resolveSurcharges(
  defs: SurchargeDef[],
  ctx: SurchargeContext,
): SurchargeResolution {
  const lines: SurchargeLine[] = []
  const dropped: SurchargeLine[] = []
  const trace: string[] = []
  const hits: { def: SurchargeDef; amount: number; note?: string }[] = []
  for (const def of defs) {
    if (!surchargeInWindow(def, ctx.date)) {
      trace.push(`${def.name}：不在生效窗`)
      continue
    }
    const { amount, note } = surchargeRawAmount(def, ctx)
    hits.push({ def, amount, note })
  }
  const groups = new Map<string, typeof hits>()
  for (const hit of hits) {
    if (hit.def.mutexGroup) {
      const arr = groups.get(hit.def.mutexGroup) ?? []
      arr.push(hit)
      groups.set(hit.def.mutexGroup, arr)
    } else {
      lines.push({
        id: hit.def.id,
        name: hit.def.name,
        amount: microToString(moneyToMicro(hit.amount)),
        note: hit.note,
      })
    }
  }
  for (const [group, members] of groups) {
    if (members.length === 1) {
      const m = members[0]
      lines.push({
        id: m.def.id,
        name: m.def.name,
        amount: microToString(moneyToMicro(m.amount)),
        note: m.note,
      })
      continue
    }
    const mode = members[0].def.mutexMode ?? '取大'
    const winner =
      mode === '取大'
        ? members.reduce((a, b) => (b.amount > a.amount ? b : a))
        : members.reduce((a, b) => ((b.def.mutexOrder ?? 99) < (a.def.mutexOrder ?? 99) ? b : a))
    for (const m of members) {
      const line: SurchargeLine = {
        id: m.def.id,
        name: m.def.name,
        amount: microToString(moneyToMicro(m.amount)),
        note: m.note,
      }
      if (m === winner) lines.push(line)
      else {
        dropped.push({
          ...line,
          note: `互斥组「${group}」${mode}裁决落选（胜出：${winner.def.name}）`,
        })
        trace.push(`${m.def.name}：互斥组「${group}」${mode}裁决落选`)
      }
    }
  }
  return { lines, dropped, trace }
}

// ---------------------------------------------------------------------------
// 计费项 / 操作费（规格 §7.2）
// ---------------------------------------------------------------------------

export type FeeItemCategory = '入库操作费' | '出库操作费' | '退件操作费' | '增值服务'

/** 「全部渠道」显式取值（F14：不得以空数组表示全部） */
export const ALL_CHANNELS = 'ALL' as const
export type ChannelScope = typeof ALL_CHANNELS | string[]

export interface FeeTier {
  /** 档上限（含；null = 以上） */
  upTo: number | null
  price: number
}

/**
 * 费用项条件字段（后端 FeeItemCondition.Field 全集 8 值，契约 FeeItemSave /
 * FeeItemView 的 conditions.field；与后端枚举逐字一致，不得增删改名）。
 */
export type FeeConditionField =
  | 'ARRIVAL_TYPE'
  | 'LOADING_TYPE'
  | 'CHANNEL_CODE'
  | 'CHANNEL_TYPE'
  | 'MAX_SKU_WEIGHT_KG'
  | 'MAX_SKU_WEIGHT_LB'
  | 'HAS_RELABEL_WORK'
  | 'CONTAINER_NO'

/** 费用项条件算子（后端 FeeItemCondition.Operator 全集；保存省略时后端按 EQ 落库） */
export type FeeConditionOperator = 'EQ' | 'NE' | 'GT' | 'GTE' | 'LT' | 'LTE'

export const FEE_CONDITION_OPERATOR_LABELS: Record<FeeConditionOperator, string> = {
  EQ: '等于',
  NE: '不等于',
  GT: '大于',
  GTE: '大于等于',
  LT: '小于',
  LTE: '小于等于',
}

/** 费用项条件（后端模型三段：字段 / 算子 / 值；同规则内 AND 关系，≤3 个） */
export interface FeeItemCondition {
  field: FeeConditionField
  operator: FeeConditionOperator
  value: string
}

/** 费用项分档（后端模型：rangeFrom / rangeTo / unitPrice；边界可空 = 不限） */
export interface FeeItemTierBand {
  rangeFrom: number | null
  rangeTo: number | null
  unitPrice: number
}

/** 费用项规则行（条件集 + 分档集；保存时整体替换，规格 §7.2） */
export interface FeeItemRule {
  conditions: FeeItemCondition[]
  tiers: FeeItemTierBand[]
}

/**
 * 条件字段 → 单据录入字段登记（与后端 BillableFieldRegistry 逐项同源镜像）：
 * 条件字段必须与单据可录入字段一一对应——无录入字段的字段保存时被后端死规则
 * 校验拦截（领星整柜卸货费教训：装柜方式在领星无录入入口、AND 永假，批次 K
 * 定论，TC-WP07-011）。本系统已给 InboundOrder 补 loadingType 录入字段，故
 * LOADING_TYPE 可达；CONTAINER_NO 无录入字段、引用即死规则（后端演示口径）。
 */
export const FEE_CONDITION_FIELD_REGISTRY: Record<
  FeeConditionField,
  { label: string; documentLanding: string; enterable: boolean; note: string }
> = {
  ARRIVAL_TYPE: {
    label: '到仓方式',
    documentLanding: 'InboundOrder.arrivalType',
    enterable: true,
    note: '到仓方式，OMS 建单录入',
  },
  LOADING_TYPE: {
    label: '装柜方式',
    documentLanding: 'InboundOrder.loadingType',
    enterable: true,
    note: '装柜方式，WP-07 补录入字段（领星无此入口为缺陷）',
  },
  CHANNEL_CODE: {
    label: '物流渠道代码',
    documentLanding: 'OutboundOrder.channelCode',
    enterable: true,
    note: '物流渠道代码，OMS 建单选择',
  },
  CHANNEL_TYPE: {
    label: '渠道类型',
    documentLanding: 'OutboundOrder.channelType',
    enterable: true,
    note: '渠道类型，OMS 建单选择',
  },
  MAX_SKU_WEIGHT_KG: {
    label: '最重单件 SKU 重量（kg）',
    documentLanding: 'Product.weightKg / measuredWeightKg',
    enterable: true,
    note: '产品重量主数据，单据行引用',
  },
  MAX_SKU_WEIGHT_LB: {
    label: '最重单件 SKU 重量（lb）',
    documentLanding: 'Product.weightKg / measuredWeightKg',
    enterable: true,
    note: '产品重量主数据（lb 换算）',
  },
  HAS_RELABEL_WORK: {
    label: '是否有换标作业记录',
    documentLanding: '换标作业记录',
    enterable: true,
    note: '条件费用须有触发凭证才计（TC-WP07-013）',
  },
  CONTAINER_NO: {
    label: '柜号',
    documentLanding: '（无）',
    enterable: false,
    note: '单据无柜号录入字段，引用此字段的条件永假',
  },
}

export interface FeeItem {
  id: string
  name: string
  category: FeeItemCategory
  /**
   * 计费变量（1 个）。前四值为页面口径标签；DISPOSITION_QTY 为后端计费变量
   * 枚举名原文（D0010 按处置状态计费，契约 OMP v1.0.14 FeeItemSave.calcVariable
   * 全集 11 值，编辑面只增本包涉及的这一值，其余枚举值不在本面呈现）。
   * 主数据簇接线包（2026-12-09）：费用项列表接真后，服务端既有费用项可带
   * 其余枚举值（BOX_QTY 等）——如实以枚举名原文呈现，不臆造页面标签；
   * 编辑下拉仍只提供页面口径五值，新建/改选只走五值，原文值保存时原样回传。
   */
  billingVariable:
    | '件数'
    | '票数'
    | '票总重'
    | '单SKU重量'
    | 'DISPOSITION_QTY'
    | 'BOX_QTY'
    | 'ELIGIBLE_BOX_QTY'
    | 'SKU_KIND_COUNT'
    | 'RELABEL_QTY'
    | 'COUNTED_QTY'
    | 'DISPOSED_QTY'
  /**
   * 计费动作标识（D0010，契约 FeeItemSave.dispositionAction，maxLength 32，可空）：
   * 计费变量 = DISPOSITION_QTY 时必填非空（缺失由后端 FeeItemService.validate
   * 回 400 VALIDATION_FAILED 明示，本地 validateFeeItem 同源镜像）；计费量取
   * 处置状态 billingAction 与本标识相同的事实量。其余计费变量下可空置。
   */
  dispositionAction: string | null
  /**
   * 定价模式（契约 FeeItemSave.pricingMode 枚举原文，回读/保存逐字回环）：
   * PER_UNIT 按计费量逐件计价；FLAT_PER_TICKET 每票固定额。重量型计费变量
   * （票总重/单SKU重量）后端强制 FLAT_PER_TICKET（validateFeeItem 同源拦截）。
   */
  pricingMode: 'PER_UNIT' | 'FLAT_PER_TICKET'
  /**
   * 规则集（后端模型，权威编辑/回读面）：条件（字段/算子/值）+ 分档
   * （rangeFrom/rangeTo/unitPrice），顺序即回读序、保存整体替换。
   * 既有标签式条件（到仓方式/装柜方式等中文标签）仅在 mock 种子里保形映射
   * 到本模型（见 MOCK_FEE_ITEMS），页面与保存一律走本模型。
   */
  rules: FeeItemRule[]
  weightUnit: 'kg' | 'lb'
  /** 分档重量口径；取大必须真正执行（复刻修正） */
  weightBasis: '实重' | '实重与体积重取大'
  /**
   * 体积重除数（契约 FeeItemSave.dimDivisor，可空；编辑面已呈现——标量字段
   * 编辑面补齐包 2026-12-10）。后端语义（FeeCalculationService.ticketWeight）：
   * 仅计费变量 = 票总重且 weightBasis = 实重与体积重取大时消费，体积重 =
   * 总体积（cm³）÷ 除数（kg 口径）；为 null 时引擎取缺省 5000。后端保存面
   * 对本字段无任何校验（控制器无 BV、服务层 validate 不涉及）。
   */
  dimDivisor: number | null
  /**
   * 单箱重量上限 lb（契约 FeeItemSave.boxWeightLimitLb，可空；编辑面已呈现）。
   * 后端语义（FeeCalculationService.measure）：仅计费变量 = ELIGIBLE_BOX_QTY
   * 时消费，统计单箱重量 ≤ 上限（lb，含等于）的箱数；该变量下为 null 时
   * 保存被服务层拦截（validateFeeItem 同源镜像原文）。其余变量下不消费。
   */
  boxWeightLimitLb: number | null
  /**
   * 免计数量（减免量，契约 FeeItemSave.freeQty，不可空、缺省 0；编辑面已
   * 呈现）。后端语义（FeeCalculationService.calculateItem）：仅 PER_UNIT
   * 定价模式消费——计费量先扣减免量再计价，扣后 ≤ 0 则该规则行不计费；
   * FLAT_PER_TICKET 不消费。落库口径：请求省略/null 时后端控制器不赋值、
   * 实体缺省 0（FeeItemView.freeQty 非空），故编辑面清空按 0 保存、无 null 态。
   */
  freeQty: number
  /**
   * 最低收费（契约 FeeItemSave.minCharge，可空；编辑面已呈现）。后端语义
   * （FeeCalculationService.clamp，两种定价模式均经）：命中金额 > 0 且低于
   * 下限时按下限收取；null = 不设下限。后端保存面无校验（含与 maxCharge
   * 的大小关系，后端不拦、前端不另立口径）。
   */
  minCharge: number | null
  /**
   * 最高收费（契约 FeeItemSave.maxCharge，可空；编辑面已呈现）。后端语义
   * （FeeCalculationService.clamp）：命中金额高于上限时按上限封顶；null =
   * 不设上限。后端保存面无校验（同 minCharge 注）。
   */
  maxCharge: number | null
  /**
   * 试算/列表引擎-facing 分档阶梯（派生视图，不变量：≡ rules[0] 的分档链以
   * upTo 形式表示，见 feeItemLadderFromRules）。权威数据在 rules；一切构造/
   * 变更路径必须经该 helper 同步本字段，禁止手写两套。
   */
  tiers: FeeTier[]
  applicableChannels: ChannelScope
  enabled: boolean
}

/** rules[0] 分档链 → FeeTier 阶梯（rangeTo → upTo、unitPrice → price，顺序不变） */
export function feeItemLadderFromRules(rules: FeeItemRule[]): FeeTier[] {
  return (rules[0]?.tiers ?? []).map((band) => ({ upTo: band.rangeTo, price: band.unitPrice }))
}

/**
 * 计费项渠道口径校验（F14 定论）：适用渠道必填非空，清空保存必须拦截。
 * 返回后端 FeeItemService.validate 校验 1 的文案（不含费用项名前缀，
 * validateFeeItem 拼全后端原文）。
 */
export function validateFeeItemChannels(item: Pick<FeeItem, 'applicableChannels'>): string | null {
  if (Array.isArray(item.applicableChannels) && item.applicableChannels.length === 0) {
    return '适用渠道不能为空：渠道为必填项，全部渠道须显式选择 ALL_CHANNELS（F14 口径）'
  }
  return null
}

export interface FeeItemValidation {
  errors: string[]
  warnings: string[]
}

/**
 * 费用项保存校验（与后端 FeeItemService.validate 逐项同源镜像，mock 模式本地
 * 判定与 real 模式后端判定同文案同结论；real 模式本函数为前端预检、后端原文
 * 仍为最终判定）。warnings 自条件模型对齐后端后恒空（后端校验全为硬拦截，
 * 无警告级口径），保留字段形状供页面呈现层兼容。
 */
export function validateFeeItem(item: FeeItem): FeeItemValidation {
  const errors: string[] = []
  const warnings: string[] = []
  if (!item.name.trim()) errors.push('费用项名称不能为空')
  // D0010：DISPOSITION_QTY 必须配计费动作标识（与 FeeItemService.validate 原文
  // 同源，防静默 0 量不计费）；其余计费变量下 dispositionAction 可空置不校验
  if (
    item.billingVariable === 'DISPOSITION_QTY' &&
    !(item.dispositionAction && item.dispositionAction.trim())
  ) {
    errors.push(
      `费用项「${item.name}」按处置状态计费（DISPOSITION_QTY）必须指定计费动作标识 dispositionAction`,
    )
  }
  // 重量型计费变量 + PER_UNIT → 后端原文拦截（计费量落整数件数、重量须按票计）
  if (
    item.pricingMode === 'PER_UNIT' &&
    (item.billingVariable === '票总重' || item.billingVariable === '单SKU重量')
  ) {
    errors.push(`费用项「${item.name}」重量型计费变量须使用每票固定额（FLAT_PER_TICKET）分档定价`)
  }
  if (item.billingVariable === 'ELIGIBLE_BOX_QTY' && item.boxWeightLimitLb == null) {
    errors.push(`费用项「${item.name}」按合格箱数计费须设置单箱重量上限（lb）`)
  }
  const channelError = validateFeeItemChannels(item)
  if (channelError) errors.push(`费用项「${item.name}」${channelError}`)
  if (!item.rules.length) {
    errors.push(`费用项「${item.name}」至少需要一行规则`)
  }
  for (const rule of item.rules) {
    if (rule.conditions.length > 3) {
      errors.push(`费用项「${item.name}」单行规则条件变量不得超过 3 个（规格 §7.2）`)
    }
    for (const condition of rule.conditions) {
      if (!condition.value || !condition.value.trim()) {
        errors.push(`费用项「${item.name}」条件变量「${condition.field}」的条件值不能为空`)
      }
      const meta = FEE_CONDITION_FIELD_REGISTRY[condition.field]
      if (meta && !meta.enterable) {
        errors.push(
          `费用项「${item.name}」条件变量「${condition.field}」在单据上无录入字段（${meta.note}），该规则将永假成为死规则，禁止保存（TC-WP07-011）`,
        )
      }
    }
    if (!rule.tiers.length) {
      errors.push(`费用项「${item.name}」每行规则至少需要一档价格`)
    }
    for (const band of rule.tiers) {
      if (band.unitPrice == null || Number.isNaN(band.unitPrice)) {
        errors.push(`费用项「${item.name}」分档单价不能为空`)
      }
    }
    // 分档重叠判定与后端同算法：按 rangeFrom 升序（null 视为 -∞）后，相邻
    // 上一档 rangeTo 为空（不限）或本档 rangeFrom 小于上一档 rangeTo 即重叠
    const sorted = [...rule.tiers].sort(
      (a, b) =>
        (a.rangeFrom ?? Number.NEGATIVE_INFINITY) - (b.rangeFrom ?? Number.NEGATIVE_INFINITY),
    )
    for (let i = 1; i < sorted.length; i++) {
      const prevTo = sorted[i - 1].rangeTo
      const curFrom = sorted[i].rangeFrom
      if (prevTo === null || (curFrom !== null && curFrom < prevTo)) {
        errors.push(`费用项「${item.name}」分档区间重叠`)
        break
      }
    }
  }
  return { errors, warnings }
}

export function feeItemAppliesToChannel(item: FeeItem, channelCode: string): boolean {
  if (item.applicableChannels === ALL_CHANNELS) return true
  return item.applicableChannels.includes(channelCode)
}

/** 新建渠道时提示：尚未绑定到该渠道的费用项清单（规格 §7.2 复刻要求） */
export function unboundFeeItemsForChannel(items: FeeItem[], channelCode: string): FeeItem[] {
  return items.filter((i) => i.enabled && !feeItemAppliesToChannel(i, channelCode))
}

// ---------------------------------------------------------------------------
// 报价方案（规格 §7.1）
// ---------------------------------------------------------------------------

export type PlanType = '应收' | '应付'
export type PlanStatus = '草稿' | '待审核' | '已审核' | '已废弃'

export type AdjustmentType = '加' | '减' | '乘'

export interface PlanAdjustment {
  feeItemId: string
  type: AdjustmentType
  /** 加/减 = 金额（币种/件）；乘 = 百分比数值（如 1.20 表示 1.20%） */
  value: number
}

export interface PricingPlan {
  id: string
  code: string
  name: string
  type: PlanType
  customerCode: string
  warehouseCode: string
  validFrom: string
  validTo: string
  status: PlanStatus
  currency: string
  feeItemIds: string[]
  freightIds: string[]
  /** 方案级燃油 %（与附加费式燃油二选一，避免双重计收） */
  fuelPercent: number | null
  adjustments: PlanAdjustment[]
}

/** 调整字面执行（TC-WP07-004）：加 → 单价 +值/件；减 → 单价 −值/件；乘 → 单价 ×（值/100） */
export function applyAdjustment(basePrice: number, adj: PlanAdjustment): number {
  switch (adj.type) {
    case '加':
      return basePrice + adj.value
    case '减':
      return basePrice - adj.value
    case '乘':
      return basePrice * (adj.value / 100)
  }
}

/**
 * 调整换算明示（TC-WP07-005 ★）：「乘 1.20%」实际倍率 ×0.012，
 * 配置 UI 必须把换算结果摆到明处防误配（领星原行为无提示、静默按 0.012 实扣）。
 */
export function adjustmentExplanation(adj: PlanAdjustment, basePrice?: number): string {
  if (adj.type === '乘') {
    const multiplier = adj.value / 100
    const base =
      basePrice !== undefined
        ? `，单价 ${formatMoney(basePrice)} 将按 ${formatMoney(applyAdjustment(basePrice, adj))} 计`
        : ''
    return `乘 ${adj.value}% → 实际倍率 ×${multiplier}${base}（注意：不是 ×${adj.value}）`
  }
  const sign = adj.type === '加' ? '+' : '−'
  const base =
    basePrice !== undefined
      ? `，单价 ${formatMoney(basePrice)} → ${formatMoney(applyAdjustment(basePrice, adj))}`
      : ''
  return `${adj.type} ${formatMoney(adj.value)}/件（单价 ${sign}${formatMoney(adj.value)}${base}）`
}

/** 同客户 × 同仓 × 同时段应收方案唯一（TC-WP07-001 硬拦截；应付方案不占此约束） */
export function findPlanOverlap(
  plans: PricingPlan[],
  candidate: Pick<PricingPlan, 'type' | 'customerCode' | 'warehouseCode' | 'validFrom' | 'validTo'>,
  excludeId?: string,
): PricingPlan | null {
  if (candidate.type !== '应收') return null
  return (
    plans.find(
      (p) =>
        p.id !== excludeId &&
        p.type === '应收' &&
        p.status !== '已废弃' &&
        p.customerCode === candidate.customerCode &&
        p.warehouseCode === candidate.warehouseCode &&
        p.validFrom <= candidate.validTo &&
        candidate.validFrom <= p.validTo,
    ) ?? null
  )
}

/**
 * 方案显示状态（TC-WP07-016 ★ 复刻修正）：已审核方案过了有效期止日，
 * 显示必须转「已过期」，不得出现「状态已审核却计费失效」的分裂（领星原行为缺陷）。
 */
export function planEffectiveStatus(
  plan: PricingPlan,
  date: string,
): PlanStatus | '已过期' | '未生效' {
  if (plan.status === '已审核') {
    if (date > plan.validTo) return '已过期'
    if (date < plan.validFrom) return '未生效'
  }
  return plan.status
}

/** 新建方案的客户下拉（TC-WP07-002）：只列无重叠生效应收方案的客户 */
export function customersEligibleForNewPlan(
  plans: PricingPlan[],
  customerCodes: string[],
  warehouseCode: string,
  validFrom: string,
  validTo: string,
): string[] {
  return customerCodes.filter(
    (code) =>
      !findPlanOverlap(plans, {
        type: '应收',
        customerCode: code,
        warehouseCode,
        validFrom,
        validTo,
      }),
  )
}

// ---------------------------------------------------------------------------
// 费用试算（规格 §7.6：运费 + 操作费同源试算；仓租只给估算说明；无包材行）
// ---------------------------------------------------------------------------

export const TRIAL_RENT_NOTE =
  '仓租不在试算金额内：仓租按「库龄分档 × 日历月」矩阵逐日计、T+1 出单，此处仅作口径说明，实扣以仓租单为准。'

export interface TrialInput {
  freight: Freight
  scheme: ZoneScheme
  country: string
  zip: string
  /** 实重（与物流费同单位） */
  actualWeight: number
  /** 长宽高（公制 cm / 英制 in，随物流费单位） */
  length: number
  width: number
  height: number
  /** 计费日期（附加费日期窗/燃油费率段判定） */
  date: string
  surcharges: SurchargeDef[]
  fuelRule?: FuelRule | null
  /** 方案级燃油 %（与燃油规则二选一） */
  planFuelPercent?: number | null
  state?: string
  insuredAmount?: number
}

export interface TrialLine {
  label: string
  /** 6 位小数规范字符串 */
  amount: string
  note?: string
}

export interface TrialResult {
  matched: boolean
  zone: string | null
  /** 分区命中方式（规格 §7.6：试算须列明命中行与匹配方式） */
  matchType: ZoneHitKind | null
  /** 分区命中值（清单值 / 前缀 / 区间段） */
  matchedValue: string | null
  volumetricWeight: number
  billableWeight: number
  baseFreight: string
  lines: TrialLine[]
  /** 被互斥裁掉的命中项（留痕展示） */
  dropped: SurchargeLine[]
  /** 逐步计算说明（calc_trace 的前端对应物：管线四步逐步呈现，规格 §7.6） */
  steps: string[]
  total: string
  warning: string | null
}

function toAmount(value: number): string {
  return microToString(moneyToMicro(value))
}

function sumAmounts(amounts: string[]): string {
  let total = 0n
  for (const a of amounts) total += moneyToMicro(a)
  return microToString(total)
}

/** 段总价方式落段：首个结束重量 ≥ 计费重的段；超最大段按续重价（封顶段价 + 超段 × 续重单价） */
export function bandPriceFor(
  freight: Freight,
  zone: string,
  billableWeight: number,
): number | null {
  const bands = freight.bands
    .filter((b) => b.zone === zone)
    .sort((a, b) => a.endWeight - b.endWeight)
  if (!bands.length) return null
  const hit = bands.find((b) => billableWeight <= b.endWeight)
  if (hit) return hit.price
  if (freight.overagePerUnit === null) return null
  const last = bands[bands.length - 1]
  return last.price + Math.ceil(billableWeight - last.endWeight) * freight.overagePerUnit
}

/**
 * 运费试算（与实扣同源同算法）：计费重走 §7.4 管线四步（触发取大 → 最低计费重 →
 * 步长进位 → 落段/代入），逐步写入 steps（规格 §7.6：试算须逐步展示管线与分区命中方式）；
 * 基础运费按物流费方式（段总价/公式型/首续重）代入，公式与参数逐项列明（TC-WP08-033）；
 * 附加费走日期窗 + 互斥裁决；燃油按规则基数或方案级 %；
 * 附加费携带最低计费重按两遍计算承载（胜出项携带更高最低时重跑管线 ②③ 并改写落段，P5-06/07）。
 * 未匹配分区：warning 明示、金额 0、不拦截（订单将入异常队列，规格 §7.4）。
 */
export function trialFreight(input: TrialInput): TrialResult {
  const { freight, scheme } = input
  const steps: string[] = []
  const volumetric =
    freight.unit === 'kg'
      ? volumetricWeightKg(input.length, input.width, input.height, freight.divisor)
      : volumetricWeightLb(input.length, input.width, input.height, freight.divisor)
  const volume = input.length * input.width * input.height
  const pipelineArgs = {
    actualWeight: input.actualWeight,
    volumetricWeight: volumetric,
    volume,
    unit: freight.unit,
    carry: freight.carry,
    params: freight as BillingWeightParams,
  }
  let pipeline = runBillingWeightPipeline(pipelineArgs)
  steps.push(...pipeline.steps)
  const match = matchZone(scheme, input.country, input.zip)
  if (!match) {
    return {
      matched: false,
      zone: null,
      matchType: null,
      matchedValue: null,
      volumetricWeight: volumetric,
      billableWeight: pipeline.billableWeight,
      baseFreight: '0.000000',
      lines: [],
      dropped: [],
      steps,
      total: '0.000000',
      warning: '未匹配到分区：试算金额为 0；提交不拦截，订单将进入异常队列（分区称重校验）',
    }
  }
  const zone = match.row.zone
  steps.push(
    match.fallbackOnly
      ? `分区命中：${zone}（无邮编范围行兜底）`
      : `分区命中：${zone}（匹配方式=${match.matchType}，命中值=${match.matchedValue ?? '—'}，邮编 ${input.zip}）`,
  )

  /** 管线④：按计费重落段/代入公式，返回基础运费与说明（与实扣同源） */
  const computeBase = (billable: number): { base: number | null; step: string } => {
    if (freight.method === '段总价') {
      const base = bandPriceFor(freight, zone, billable)
      return {
        base,
        step: `管线④落段：方式=段总价，分区 ${zone} 计费重 ${billable}${freight.unit} 落段价 ${base ?? '—'}`,
      }
    }
    if (freight.method === '公式型') {
      const params = freight.zoneParams.find((p) => p.zone === zone)?.formula
      if (!params) return { base: null, step: '' }
      const formulaValue = params.baseFee + params.perUnitPrice * billable
      const base =
        params.minCharge !== null ? Math.max(formulaValue, params.minCharge) : formulaValue
      return {
        base,
        step:
          `管线④代入：方式=公式型，max(基础费 ${params.baseFee} + 单价 ${params.perUnitPrice} × 计费重 ${billable}, ` +
          `最低收费 ${params.minCharge ?? '不设'}) = ${base}`,
      }
    }
    const params = freight.zoneParams.find((p) => p.zone === zone)?.firstContinued
    if (!params) return { base: null, step: '' }
    const base =
      params.firstPrice + params.continuedPrice * Math.max(billable - params.firstWeight, 0)
    return {
      base,
      step:
        `管线④代入：方式=首续重，首重 ${params.firstWeight}${freight.unit} 价 ${params.firstPrice} + ` +
        `续重单价 ${params.continuedPrice} × max(${billable} − ${params.firstWeight}, 0) = ${base}`,
    }
  }

  /** 附加费 + 燃油 + 税费一遍裁决（附加费基数含燃油时按「附加费 → 燃油 → 税费」序） */
  const resolveCharges = (
    billable: number,
    base: number,
  ): {
    lines: TrialLine[]
    dropped: SurchargeLine[]
    traceSteps: string[]
    winners: SurchargeDef[]
  } => {
    const lines: TrialLine[] = []
    const traceSteps: string[] = []
    const nonTax = input.surcharges.filter((s) => s.category !== '税费')
    const taxes = input.surcharges.filter((s) => s.category === '税费')
    const surRes = resolveSurcharges(nonTax, {
      date: input.date,
      baseFreight: base,
      billableWeight: billable,
      state: input.state,
      insuredAmount: input.insuredAmount,
    })
    for (const t of surRes.trace) traceSteps.push(`附加费：${t}`)
    for (const l of surRes.lines) lines.push({ label: l.name, amount: l.amount, note: l.note })
    const surchargeTotal = sumAmounts(surRes.lines.map((l) => l.amount))
    let fuelAmount = '0.000000'
    if (input.fuelRule) {
      const rate = fuelRateOn(input.fuelRule, input.date)
      if (rate !== null) {
        const baseAmount =
          input.fuelRule.base === '运费（含附加费）'
            ? Number(sumAmounts([toAmount(base), surchargeTotal]))
            : base
        fuelAmount = toAmount((baseAmount * rate) / 100)
        lines.push({
          label: `燃油附加费（${input.fuelRule.name}）`,
          amount: fuelAmount,
          note: `费率 ${rate}% × 基数 ${input.fuelRule.base} ${formatMoney(baseAmount)}`,
        })
        traceSteps.push(`燃油：${input.fuelRule.name} 费率 ${rate}%，基数=${input.fuelRule.base}`)
      }
    } else if (input.planFuelPercent) {
      fuelAmount = toAmount((base * input.planFuelPercent) / 100)
      lines.push({
        label: '燃油附加费（方案级）',
        amount: fuelAmount,
        note: `基础运费 × ${input.planFuelPercent}%`,
      })
    }
    const dropped = [...surRes.dropped]
    const winnerIds = new Set(surRes.lines.map((l) => l.id))
    if (taxes.length) {
      const taxRes = resolveSurcharges(taxes, {
        date: input.date,
        baseFreight: base,
        billableWeight: billable,
        state: input.state,
        insuredAmount: input.insuredAmount,
        fuelAmount: Number(fuelAmount),
        otherSurchargesTotal: Number(surchargeTotal),
      })
      for (const l of taxRes.lines) lines.push({ label: l.name, amount: l.amount, note: l.note })
      for (const l of taxRes.lines) winnerIds.add(l.id)
      dropped.push(...taxRes.dropped)
    }
    const winners = input.surcharges.filter((s) => winnerIds.has(s.id))
    return { lines, dropped, traceSteps, winners }
  }

  let billable = pipeline.billableWeight
  let baseCalc = computeBase(billable)
  if (baseCalc.base === null) {
    return {
      matched: false,
      zone,
      matchType: match.matchType,
      matchedValue: match.matchedValue,
      volumetricWeight: volumetric,
      billableWeight: billable,
      baseFreight: '0.000000',
      lines: [],
      dropped: [],
      steps,
      total: '0.000000',
      warning: `分区 ${zone} 无可用价格（段表/参数未配置），试算金额为 0`,
    }
  }
  let charges = resolveCharges(billable, baseCalc.base)
  // 最低计费重第二遍（P5-06/07）：胜出附加费携带更高最低 → 改写下限、重跑管线 ②③ 与落段
  const carrier = charges.winners.reduce<{ value: number; source: string } | null>(
    (acc, def) =>
      def.minBillingWeight !== null &&
      def.minBillingWeight !== undefined &&
      (acc === null || def.minBillingWeight > acc.value)
        ? { value: def.minBillingWeight, source: def.name }
        : acc,
    null,
  )
  if (
    carrier &&
    (pipeline.effectiveMinBillingWeight === null ||
      carrier.value > pipeline.effectiveMinBillingWeight)
  ) {
    steps.push(
      `最低计费重改写：附加费「${carrier.source}」命中且互斥胜出，携带最低计费重 ${carrier.value}${freight.unit}（来源：${carrier.source}），重跑管线②③`,
    )
    pipeline = runBillingWeightPipeline({ ...pipelineArgs, surchargeMin: carrier })
    steps.push(...pipeline.steps.slice(1))
    billable = pipeline.billableWeight
    const rerunBase = computeBase(billable)
    if (rerunBase.base !== null) {
      baseCalc = rerunBase
      charges = resolveCharges(billable, rerunBase.base)
    }
  }
  const base = baseCalc.base as number
  steps.push(baseCalc.step, ...charges.traceSteps)
  const lines: TrialLine[] = [{ label: '基础运费', amount: toAmount(base) }, ...charges.lines]
  const total = sumAmounts(lines.map((l) => l.amount))
  return {
    matched: true,
    zone,
    matchType: match.matchType,
    matchedValue: match.matchedValue,
    volumetricWeight: volumetric,
    billableWeight: billable,
    baseFreight: toAmount(base),
    lines,
    dropped: charges.dropped,
    steps,
    total,
    warning: null,
  }
}

export interface OperationFeeContext {
  /** 试算相位：入库试算只算入库操作费、出库试算只算出库操作费（增值服务永不进试算） */
  category: FeeItemCategory
  channelCode: string
  /** 件数（计费变量 = 件数时按件计） */
  qty: number
  /** 票总重（与费用项 weightUnit 不同单位时由调用方换算，同 maxSkuWeight 口径） */
  ticketWeight: number
  /** 长宽高（cm；票总重取大口径时体积重 = 总体积 ÷ 费用项 dimDivisor，kg 后按单位换算） */
  length?: number
  width?: number
  height?: number
  /**
   * 逐箱重量事实（lb，盘点 A12）：ELIGIBLE_BOX_QTY 按 ≤ boxWeightLimitLb
   * （含等于）数合格箱；未带 = 空箱集（与后端 FeeFacts.boxWeightsLb 缺省
   * 同口径，合格箱数 0）。BOX_QTY 缺省由本集长度派生。
   */
  boxWeightsLb?: number[]
  /** 箱数（BOX_QTY；缺省 = boxWeightsLb 长度，再缺省 0） */
  boxQty?: number
  /** SKU 种类数（SKU_KIND_COUNT；缺省 0） */
  skuKindCount?: number
  /** 换标件数（RELABEL_QTY；缺省 0） */
  relabelQty?: number
  /** 清点件数（COUNTED_QTY；缺省 0） */
  countedQty?: number
  /** 弃置件数（DISPOSED_QTY；缺省 0） */
  disposedQty?: number
  /** 处置量（DISPOSITION_QTY，键 = 处置状态 billingAction；缺省空） */
  dispositionQuantities?: Record<string, number>
  /** 最重单 SKU 重量（单SKU重量 / MAX_SKU_WEIGHT_KG·LB 条件，与费用项 weightUnit 同单位） */
  maxSkuWeight?: number
  /** 到仓方式（ARRIVAL_TYPE 条件） */
  arrivalType?: string
  /** 装柜方式（LOADING_TYPE 条件） */
  loadingType?: string
  /** 渠道类型（CHANNEL_TYPE 条件） */
  channelType?: string
  /** 是否有换标作业记录（HAS_RELABEL_WORK 条件；缺省 false） */
  hasRelabelWork?: boolean
  /** 方案调整（后端 PlanFeeItem.adjustedUnitPrice 同口径：按费用项 id 字面执行） */
  adjustments?: PlanAdjustment[]
}

/** 后端 FeeCalculationService.DEFAULT_DIM_DIVISOR：dimDivisor 为 null 时引擎缺省除数 */
const DEFAULT_DIM_DIVISOR = 5000

/** 条件判定（后端 FeeCalculationService.conditionMatches 逐项镜像） */
function feeConditionMatches(condition: FeeItemCondition, ctx: OperationFeeContext): boolean {
  const stringMatches = (actual: string | undefined): boolean => {
    if (actual === undefined) return false
    switch (condition.operator) {
      case 'EQ':
        return actual === condition.value
      case 'NE':
        return actual !== condition.value
      default:
        return false
    }
  }
  const numericMatches = (actual: number | undefined): boolean => {
    if (actual === undefined) return false
    const expected = Number(condition.value)
    switch (condition.operator) {
      case 'EQ':
        return actual === expected
      case 'NE':
        return actual !== expected
      case 'GT':
        return actual > expected
      case 'GTE':
        return actual >= expected
      case 'LT':
        return actual < expected
      case 'LTE':
        return actual <= expected
    }
  }
  switch (condition.field) {
    case 'ARRIVAL_TYPE':
      return stringMatches(ctx.arrivalType)
    case 'LOADING_TYPE':
      return stringMatches(ctx.loadingType)
    case 'CHANNEL_CODE':
      return stringMatches(ctx.channelCode)
    case 'CHANNEL_TYPE':
      return stringMatches(ctx.channelType)
    case 'MAX_SKU_WEIGHT_KG':
    case 'MAX_SKU_WEIGHT_LB':
      // ctx.maxSkuWeight 与费用项 weightUnit 同单位（调用方换算，TrialView 分单位
      // 调用先例）；条件字段单位与费用项单位不一致时由调用方保证同口径传入
      return numericMatches(ctx.maxSkuWeight)
    case 'HAS_RELABEL_WORK': {
      const expected = condition.value === 'true'
      const actual = ctx.hasRelabelWork ?? false
      if (condition.operator === 'EQ') return actual === expected
      if (condition.operator === 'NE') return actual !== expected
      return false
    }
    case 'CONTAINER_NO':
      return false // 无录入字段：永假（保存时已被死规则校验拦截，此处兜底，同后端）
  }
}

/** 票总重（后端 ticketWeight 镜像）：取大口径体积重 = 总体积 cm³ ÷ dimDivisor（kg）后按单位换算 */
function trialTicketWeight(item: FeeItem, ctx: OperationFeeContext): number {
  if (item.weightBasis !== '实重与体积重取大') return ctx.ticketWeight
  if (!ctx.length || !ctx.width || !ctx.height) return ctx.ticketWeight
  const divisor = item.dimDivisor ?? DEFAULT_DIM_DIVISOR
  const volumetricKg = volumetricWeightKg(ctx.length, ctx.width, ctx.height, divisor)
  const volumetric = item.weightUnit === 'lb' ? volumetricKg / 0.45359237 : volumetricKg
  return Math.max(ctx.ticketWeight, volumetric)
}

/** 计费量（后端 measure 镜像；null = 本规则行跳过） */
function trialMeasure(item: FeeItem, ctx: OperationFeeContext): number | null {
  switch (item.billingVariable) {
    case '件数':
      return ctx.qty
    case 'BOX_QTY':
      return ctx.boxQty ?? ctx.boxWeightsLb?.length ?? 0
    case 'ELIGIBLE_BOX_QTY': {
      if (item.boxWeightLimitLb == null) return null
      const limit = item.boxWeightLimitLb
      return (ctx.boxWeightsLb ?? []).filter((w) => w <= limit).length
    }
    case 'SKU_KIND_COUNT':
      return ctx.skuKindCount ?? 0
    case 'RELABEL_QTY':
      return ctx.relabelQty ?? 0
    case 'COUNTED_QTY':
      return ctx.countedQty ?? 0
    case 'DISPOSED_QTY':
      return ctx.disposedQty ?? 0
    case 'DISPOSITION_QTY':
      return item.dispositionAction ? (ctx.dispositionQuantities?.[item.dispositionAction] ?? 0) : 0
    case '票数':
      return 1
    case '票总重':
      return trialTicketWeight(item, ctx)
    case '单SKU重量':
      return ctx.maxSkuWeight ?? null
  }
}

const MEASURE_LABELS: Record<FeeItem['billingVariable'], string> = {
  件数: '件数',
  票数: '票数',
  票总重: '票总重',
  单SKU重量: '单SKU重量',
  DISPOSITION_QTY: '处置量',
  BOX_QTY: '箱数',
  ELIGIBLE_BOX_QTY: '合格箱数',
  SKU_KIND_COUNT: 'SKU种类数',
  RELABEL_QTY: '换标件数',
  COUNTED_QTY: '清点件数',
  DISPOSED_QTY: '弃置件数',
}

/**
 * 操作费试算（规格 §7.2/§7.6，盘点 A11+A12 对齐）：与后端 FeeCalculationService
 * 逐项同口径——适用渠道过滤（未绑渠道不计，TC-WP07-014）、增值服务永不自动计、
 * 逐规则行条件 AND 判定、多行命中叠加、计费量按变量取事实（逐箱重量含
 * ELIGIBLE_BOX_QTY 合格箱数）、分档 (rangeFrom, rangeTo] 落档（无档命中不出线，
 * 不回落末档）、方案调整字面执行、PER_UNIT 先扣 freeQty（扣后 ≤0 不出线）/
 * FLAT_PER_TICKET 按票固定额不消费 freeQty、min/max clamp（金额 >0 时）。
 * 票总重取大真正执行体积重（TC-WP07-009 ★），除数取费用项 dimDivisor
 * （null 缺省 5000，kg 口径后换 lb，不走英制 166）。
 */
export function trialOperationFees(
  items: FeeItem[],
  ctx: OperationFeeContext,
): { lines: TrialLine[]; total: string } {
  const lines: TrialLine[] = []
  for (const item of items) {
    if (!item.enabled) continue
    if (item.category === '增值服务') continue // 增值服务只在费用单手动调整时勾选（后端同口径）
    if (item.category !== ctx.category) continue
    if (!feeItemAppliesToChannel(item, ctx.channelCode)) continue
    const adjustment = ctx.adjustments?.find((a) => a.feeItemId === item.id)
    for (const rule of item.rules) {
      if (!rule.conditions.every((c) => feeConditionMatches(c, ctx))) continue
      const measure = trialMeasure(item, ctx)
      if (measure === null) continue
      const tier = rule.tiers.find(
        (t) =>
          (t.rangeFrom === null || measure > t.rangeFrom) &&
          (t.rangeTo === null || measure <= t.rangeTo),
      )
      if (!tier) continue
      const unitPrice = adjustment ? applyAdjustment(tier.unitPrice, adjustment) : tier.unitPrice
      let amount: number
      let note: string
      if (item.pricingMode === 'FLAT_PER_TICKET') {
        amount = unitPrice
        note = `按${MEASURE_LABELS[item.billingVariable]} ${measure} 分档 ${formatMoney(unitPrice)}/票`
      } else {
        const billable = measure - item.freeQty
        if (billable <= 0) continue // 减免量覆盖全部计费量 → 不计费（后端同口径）
        amount = unitPrice * billable
        note =
          `${MEASURE_LABELS[item.billingVariable]} ${measure}` +
          (item.freeQty > 0 ? ` − 免计 ${item.freeQty}` : '') +
          ` × ${formatMoney(unitPrice)}`
      }
      if (amount > 0) {
        if (item.minCharge !== null && amount < item.minCharge) {
          note += ` → 最低收费 ${formatMoney(item.minCharge)}`
          amount = item.minCharge
        }
        if (item.maxCharge !== null && amount > item.maxCharge) {
          note += ` → 最高收费 ${formatMoney(item.maxCharge)}`
          amount = item.maxCharge
        }
      }
      if (amount === 0 && item.pricingMode === 'PER_UNIT') continue
      lines.push({ label: item.name, amount: toAmount(amount), note })
    }
  }
  return { lines, total: sumAmounts(lines.map((l) => l.amount)) }
}

/**
 * 入库试算（backend §115，契约 OMP v1.0.48）：只算入库操作费
 * （INBOUND_OPERATION，与上架实扣同分类口径，含逐箱 ELIGIBLE_BOX_QTY）；
 * 入库无尾程物流费，freightTotal 恒 0 由呈现面明示。无渠道事实，
 * 仅 ALL_CHANNELS 费用项命中（同后端入库 FeeFacts 无 channelCode 口径）。
 */
export function trialInboundFees(
  items: FeeItem[],
  ctx: Omit<OperationFeeContext, 'category' | 'channelCode'>,
): { lines: TrialLine[]; total: string } {
  return trialOperationFees(items, { ...ctx, category: '入库操作费', channelCode: '' })
}

// ---------------------------------------------------------------------------
// 演示种子（领星实测 MUSETEST 对象）
// ---------------------------------------------------------------------------

export const MOCK_ZONE_SCHEMES: ZoneScheme[] = [
  {
    id: 'zs-musetest',
    name: 'MUSETEST分区（QS26112100）',
    rows: [{ zone: 'Z1', country: 'US', zipFrom: '90000', zipTo: '99999' }],
  },
  {
    id: 'zs-jdt',
    name: '鲸达通VIP分区',
    rows: [
      { zone: 'Z2', country: 'US', zipFrom: '90000', zipTo: '99999' },
      { zone: 'Z3', country: 'US', zipFrom: '00000', zipTo: '00000' },
      { zone: 'Z4', country: 'US', zipFrom: '00000', zipTo: '00000' },
      { zone: 'Z5', country: 'US', zipFrom: '00000', zipTo: '00000' },
      { zone: 'Z6', country: 'US', zipFrom: '00000', zipTo: '00000' },
      { zone: 'Z7', country: 'US', zipFrom: '00000', zipTo: '00000' },
      { zone: 'Z8', country: 'US', zipFrom: '10000', zipTo: '21299' },
    ],
  },
  {
    id: 'zs-chenshi',
    name: 'MUSETEST-辰狮USPS美西分区',
    rows: [
      { zone: 'Z2', country: 'US', zipFrom: '90000', zipTo: '99999' },
      { zone: 'Z7', country: 'US', zipFrom: '60601', zipTo: '60626' },
      { zone: 'Z8', country: 'US', zipFrom: '10000', zipTo: '34299' },
    ],
  },
  {
    // P0005 三方式混用示例：区间 + 数字前缀 + 字母前缀 + 清单（命中优先级 清单 > 前缀 > 区间）
    id: 'zs-p0005',
    name: 'P0005三方式示例分区',
    rows: [
      { zone: 'Z2', country: 'US', zipFrom: '90000', zipTo: '99999' },
      { zone: 'Z8', country: 'US', zipFrom: '10000', zipTo: '34299' },
      { zone: 'Z8', country: 'US', zipFrom: '303', zipTo: null, matchType: '前缀' },
      {
        zone: 'Z9',
        country: 'US',
        zipFrom: null,
        zipTo: null,
        matchType: '清单',
        listValues: ['60601', '60602'],
      },
      { zone: 'Z5', country: 'GB', zipFrom: 'IV', zipTo: null, matchType: '前缀' },
    ],
  },
]

export const MOCK_FREIGHT_TEMPLATES: FreightTemplate[] = [
  {
    id: 'tpl-musetest',
    name: 'MUSETEST物流费模板',
    unit: 'kg',
    divisor: 5000,
    bands: [
      { zone: 'Z1', endWeight: 1, price: 5 },
      { zone: 'Z1', endWeight: 5, price: 8 },
      { zone: 'Z1', endWeight: 10, price: 12 },
      { zone: 'Z1', endWeight: 30, price: 20 },
    ],
    updatedAt: '2026-11-21',
  },
  {
    id: 'tpl-chenshi-usps',
    name: 'MUSETEST-辰狮USPS小件模板',
    unit: 'lb',
    divisor: 166,
    bands: [
      { zone: 'Z2', endWeight: 0.5, price: 4.1745 },
      { zone: 'Z2', endWeight: 1, price: 5.9455 },
      { zone: 'Z2', endWeight: 2, price: 6.1295 },
      { zone: 'Z8', endWeight: 4, price: 14.1335 },
    ],
    updatedAt: '2026-11-26',
  },
]

export const MOCK_FUEL_RULES: FuelRule[] = [
  {
    id: 'fuel-fedex-ground',
    name: 'JDT-FedEx燃油附加费',
    source: '固定费率',
    base: '运费（含附加费）',
    segments: [{ from: '2026-01-01', to: '2026-12-31', rate: 29 }],
  },
  {
    id: 'fuel-fedex-eco',
    name: 'JDT-FedExEconomy燃油（外挂）',
    source: '外挂费率',
    base: '仅运费',
    segments: [{ from: '2026-01-01', to: '2026-12-31', rate: 29 }],
    discount: 0.8,
  },
]

export const MOCK_SURCHARGES: SurchargeDef[] = [
  {
    id: 'sur-gofo-area',
    name: 'JDT-派件区域附加费',
    category: '附加费',
    calcType: '固定金额',
    amount: 0.5,
    condition: '全部',
    dateWindows: [],
  },
  {
    id: 'sur-fedex-residential',
    name: 'JDT-FedEx住宅派送费',
    category: '附加费',
    calcType: '固定金额',
    amount: 2.4931,
    condition: '全部',
    dateWindows: [],
  },
  {
    id: 'sur-peak',
    name: '旺季附加费（示例）',
    category: '附加费',
    calcType: '固定金额',
    amount: 0.5,
    condition: '全部',
    dateWindows: [{ from: '2026-11-15', to: '2027-01-15' }],
  },
  {
    id: 'sur-tax-demo',
    name: '州税（示例）',
    category: '税费',
    calcType: '百分比',
    percent: 10,
    taxBase: '基础运费',
    condition: '全部',
    dateWindows: [],
  },
  {
    // P0005 承载示例：命中且互斥胜出时，其携带的最低计费重在管线②生效（未绑物流费，仅作配置演示）
    id: 'sur-ahs-demo',
    name: 'AHS超大件附加费（示例·携带最低计费重）',
    category: '附加费',
    calcType: '固定金额',
    amount: 10,
    condition: '全部',
    dateWindows: [],
    minBillingWeight: 40,
  },
]

export const MOCK_FREIGHTS: Freight[] = [
  {
    id: 'fr-musetest-main',
    name: 'MUSETEST-总方案物流费',
    channelCode: 'ch-no-service',
    method: '段总价',
    unit: 'kg',
    divisor: 5000,
    carry: false,
    zoneSchemeId: 'zs-musetest',
    templateId: 'tpl-musetest',
    bands: MOCK_FREIGHT_TEMPLATES[0].bands.map((b) => ({ ...b })),
    overagePerUnit: 2,
    zoneParams: [],
    fuelRuleId: null,
    surchargeIds: [],
    templateSyncedAt: '2026-11-21',
    enabled: true,
  },
  {
    id: 'fr-jdt-usps',
    name: 'MUSETEST-JDT-USPS物流费',
    channelCode: 'ch-jdt-usps',
    method: '段总价',
    unit: 'lb',
    divisor: 166,
    carry: false,
    zoneSchemeId: 'zs-jdt',
    templateId: 'tpl-chenshi-usps',
    bands: [
      { zone: 'Z2', endWeight: 1, price: 5.7031 },
      { zone: 'Z8', endWeight: 1, price: 8.988 },
    ],
    overagePerUnit: null,
    zoneParams: [],
    fuelRuleId: null,
    surchargeIds: [],
    templateSyncedAt: '2026-11-24',
    enabled: true,
  },
  {
    id: 'fr-jdt-gofo',
    name: 'MUSETEST-JDT-GOFO物流费',
    channelCode: 'ch-jdt-gofo',
    method: '段总价',
    unit: 'lb',
    divisor: 166,
    carry: false,
    zoneSchemeId: 'zs-jdt',
    templateId: 'tpl-chenshi-usps',
    bands: [
      { zone: 'Z2', endWeight: 1, price: 5.995 },
      { zone: 'Z8', endWeight: 1, price: 5.7459 },
    ],
    overagePerUnit: null,
    zoneParams: [],
    fuelRuleId: null,
    surchargeIds: ['sur-gofo-area'],
    templateSyncedAt: '2026-11-24',
    enabled: true,
  },
  {
    id: 'fr-fedex-ground',
    name: 'MUSETEST-JDT-FEDEX物流费',
    channelCode: 'ch-jdt-fedex',
    method: '段总价',
    unit: 'lb',
    divisor: 250,
    carry: false,
    zoneSchemeId: 'zs-jdt',
    templateId: 'tpl-chenshi-usps',
    bands: [
      { zone: 'Z2', endWeight: 20, price: 7.3188 },
      { zone: 'Z8', endWeight: 1, price: 7.6719 },
      { zone: 'Z8', endWeight: 20, price: 10.6572 },
    ],
    overagePerUnit: null,
    zoneParams: [],
    fuelRuleId: 'fuel-fedex-ground',
    surchargeIds: ['sur-fedex-residential'],
    templateSyncedAt: '2026-11-24',
    enabled: true,
  },
  {
    id: 'fr-chenshi-usps',
    name: 'MUSETEST-辰狮USPS小件',
    channelCode: 'ch-chenshi-usps',
    method: '段总价',
    unit: 'lb',
    divisor: 166,
    carry: false,
    zoneSchemeId: 'zs-chenshi',
    templateId: 'tpl-chenshi-usps',
    bands: MOCK_FREIGHT_TEMPLATES[1].bands.map((b) => ({ ...b })),
    overagePerUnit: null,
    zoneParams: [],
    fuelRuleId: null,
    surchargeIds: [],
    templateSyncedAt: '2026-11-26',
    enabled: true,
  },
  {
    id: 'fr-formula-demo',
    name: '公式型示例（基础费+单价）',
    channelCode: 'ch-yuntu-line',
    method: '公式型',
    unit: 'kg',
    divisor: 5000,
    carry: false,
    zoneSchemeId: 'zs-musetest',
    templateId: 'tpl-musetest',
    bands: [],
    overagePerUnit: null,
    zoneParams: [{ zone: 'Z1', formula: { baseFee: 2, perUnitPrice: 3, minCharge: 5 } }],
    fuelRuleId: null,
    surchargeIds: [],
    templateSyncedAt: '2026-11-21',
    enabled: true,
  },
  {
    // P0005 机制示例：倍数阈值触发（云途新西兰式「体积重 ≥ 实重 × 2 才按体积重」，仅借机制参数、不钉价格）
    id: 'fr-p0005-multiple',
    name: 'P0005示例-倍数阈值物流费',
    channelCode: 'ch-yuntu-line',
    method: '段总价',
    unit: 'kg',
    divisor: 6000,
    carry: false,
    carryStep: 0.1,
    volumetricTriggerMode: '倍数阈值',
    volumetricMultipleThreshold: 2,
    zoneSchemeId: 'zs-musetest',
    templateId: 'tpl-musetest',
    bands: [{ zone: 'Z1', endWeight: 40, price: 30 }],
    overagePerUnit: null,
    zoneParams: [],
    fuelRuleId: null,
    surchargeIds: [],
    templateSyncedAt: '2026-12-06',
    enabled: true,
  },
  {
    id: 'fr-first-demo',
    name: '首续重示例',
    channelCode: 'ch-yuntu-line',
    method: '首续重',
    unit: 'kg',
    divisor: 5000,
    carry: false,
    zoneSchemeId: 'zs-musetest',
    templateId: 'tpl-musetest',
    bands: [],
    overagePerUnit: null,
    zoneParams: [
      { zone: 'Z1', firstContinued: { firstWeight: 1, firstPrice: 5, continuedPrice: 2 } },
    ],
    fuelRuleId: null,
    surchargeIds: [],
    templateSyncedAt: '2026-11-21',
    enabled: true,
  },
]

export const MOCK_FEE_ITEMS: FeeItem[] = [
  {
    id: 'fi-in-handling',
    name: '入库操作费',
    category: '入库操作费',
    billingVariable: '件数',
    dispositionAction: null,
    pricingMode: 'PER_UNIT',
    rules: [{ conditions: [], tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 0.5 }] }],
    dimDivisor: null,
    boxWeightLimitLb: null,
    freeQty: 0,
    minCharge: null,
    maxCharge: null,
    weightUnit: 'kg',
    weightBasis: '实重',
    tiers: [{ upTo: null, price: 0.5 }],
    applicableChannels: ALL_CHANNELS,
    enabled: true,
  },
  {
    id: 'fi-out-handling',
    name: '出库操作费',
    category: '出库操作费',
    billingVariable: '件数',
    dispositionAction: null,
    pricingMode: 'PER_UNIT',
    rules: [{ conditions: [], tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 1 }] }],
    dimDivisor: null,
    boxWeightLimitLb: null,
    freeQty: 0,
    minCharge: null,
    maxCharge: null,
    weightUnit: 'kg',
    weightBasis: '实重',
    tiers: [{ upTo: null, price: 1 }],
    applicableChannels: ALL_CHANNELS,
    enabled: true,
  },
  {
    id: 'fi-out-processing',
    name: '出库处理费（鲸达通口径）',
    category: '出库操作费',
    billingVariable: '票总重',
    dispositionAction: null,
    pricingMode: 'FLAT_PER_TICKET',
    rules: [
      {
        conditions: [],
        tiers: [
          { rangeFrom: null, rangeTo: 1, unitPrice: 0.5 },
          { rangeFrom: 1, rangeTo: 4, unitPrice: 0.65 },
          { rangeFrom: 4, rangeTo: 10, unitPrice: 0.8 },
          { rangeFrom: 10, rangeTo: 30, unitPrice: 2.5 },
          { rangeFrom: 30, rangeTo: 60, unitPrice: 3 },
          { rangeFrom: 60, rangeTo: 120, unitPrice: 5 },
        ],
      },
    ],
    dimDivisor: null,
    boxWeightLimitLb: null,
    freeQty: 0,
    minCharge: null,
    maxCharge: null,
    weightUnit: 'lb',
    weightBasis: '实重与体积重取大',
    tiers: [
      { upTo: 1, price: 0.5 },
      { upTo: 4, price: 0.65 },
      { upTo: 10, price: 0.8 },
      { upTo: 30, price: 2.5 },
      { upTo: 60, price: 3 },
      { upTo: 120, price: 5 },
    ],
    applicableChannels: ALL_CHANNELS,
    enabled: true,
  },
  {
    id: 'fi-jdt-order',
    name: 'JDT-订单处理费',
    category: '出库操作费',
    billingVariable: '票数',
    dispositionAction: null,
    pricingMode: 'PER_UNIT',
    rules: [{ conditions: [], tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 0.5 }] }],
    dimDivisor: null,
    boxWeightLimitLb: null,
    freeQty: 0,
    minCharge: null,
    maxCharge: null,
    weightUnit: 'kg',
    weightBasis: '实重',
    tiers: [{ upTo: null, price: 0.5 }],
    applicableChannels: [
      'ch-upload-label',
      'ch-no-service',
      'ch-jdt-usps',
      'ch-jdt-gofo',
      'ch-jdt-fedex',
      'ch-jdt-fedex-eco',
    ],
    enabled: true,
  },
  {
    id: 'fi-fcl-unload',
    name: '整柜卸货费（示例·含死规则条件）',
    category: '入库操作费',
    billingVariable: '票数',
    dispositionAction: null,
    pricingMode: 'PER_UNIT',
    // 标签式条件保形映射（mock 种子）：到仓方式 → ARRIVAL_TYPE；本条目的
    // 「含死规则条件」演示在后端模型下落 CONTAINER_NO（柜号无录入字段，
    // 后端 BillableFieldRegistry 演示口径）——整柜费以柜号为条件正是领星
    // 整柜卸货费死规则的同型场景；装柜方式在本系统已补录入字段（可达）。
    rules: [
      {
        conditions: [
          { field: 'ARRIVAL_TYPE', operator: 'EQ', value: 'FCL_40HQ' },
          { field: 'CONTAINER_NO', operator: 'EQ', value: 'MSKU1234567' },
        ],
        tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 150 }],
      },
    ],
    dimDivisor: null,
    boxWeightLimitLb: null,
    freeQty: 0,
    minCharge: null,
    maxCharge: null,
    weightUnit: 'kg',
    weightBasis: '实重',
    tiers: [{ upTo: null, price: 150 }],
    applicableChannels: ALL_CHANNELS,
    enabled: true,
  },
  {
    id: 'fi-vas-relabel',
    name: '转运贴换标费',
    category: '增值服务',
    billingVariable: '件数',
    dispositionAction: null,
    pricingMode: 'PER_UNIT',
    rules: [{ conditions: [], tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 0.5 }] }],
    dimDivisor: null,
    boxWeightLimitLb: null,
    freeQty: 0,
    minCharge: null,
    maxCharge: null,
    weightUnit: 'kg',
    weightBasis: '实重',
    tiers: [{ upTo: null, price: 0.5 }],
    applicableChannels: ALL_CHANNELS,
    enabled: true,
  },
  {
    // D0010 样例：按处置状态计费——计费量取处置事实中 billingAction =
    // DISPOSED_QTY 的弃置件数（内置 DISPOSE 态标识）；标识缺失保存必被拦截
    id: 'fi-return-disposal',
    name: '退件次品弃置费',
    category: '退件操作费',
    billingVariable: 'DISPOSITION_QTY',
    dispositionAction: 'DISPOSED_QTY',
    pricingMode: 'PER_UNIT',
    rules: [{ conditions: [], tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 0.8 }] }],
    dimDivisor: null,
    boxWeightLimitLb: null,
    freeQty: 0,
    minCharge: null,
    maxCharge: null,
    weightUnit: 'kg',
    weightBasis: '实重',
    tiers: [{ upTo: null, price: 0.8 }],
    applicableChannels: ALL_CHANNELS,
    enabled: true,
  },
]

export const MOCK_PRICING_PLANS: PricingPlan[] = [
  {
    id: 'plan-qs26112100',
    code: 'QS26112100',
    name: 'MUSETEST总报价方案',
    type: '应收',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    validFrom: '2026-11-21',
    validTo: '2026-12-31',
    status: '已审核',
    currency: 'USD',
    feeItemIds: ['fi-in-handling', 'fi-out-handling'],
    freightIds: ['fr-musetest-main'],
    fuelPercent: 10,
    adjustments: [],
  },
  {
    id: 'plan-qs26112400',
    code: 'QS26112400',
    name: '鲸达通海外仓报价方案',
    type: '应收',
    customerCode: '5PAE003',
    warehouseCode: 'MUSEZIYING',
    validFrom: '2026-11-24',
    validTo: '2027-12-31',
    status: '已审核',
    currency: 'USD',
    feeItemIds: ['fi-out-processing', 'fi-jdt-order'],
    freightIds: ['fr-jdt-usps', 'fr-jdt-gofo', 'fr-fedex-ground'],
    fuelPercent: null,
    adjustments: [],
  },
  {
    id: 'plan-qs26112101-cost',
    code: 'QS26112101',
    name: 'MUSETEST成本方案（应付）',
    type: '应付',
    customerCode: '5PAE001',
    warehouseCode: 'MUSEZIYING',
    validFrom: '2026-11-21',
    validTo: '2026-12-31',
    status: '已审核',
    currency: 'USD',
    feeItemIds: ['fi-in-handling', 'fi-out-handling'],
    freightIds: ['fr-musetest-main'],
    fuelPercent: null,
    adjustments: [],
  },
]

// ---------------------------------------------------------------------------
// 方案仓租表（计费设置面接线包 2026-12-08，契约 OMP v1.0.10，后端
// backend/README §39④）：按库存类型分表（PRODUCT 产品 / BOX 箱 / RETURN
// 退货），整表替换保存；月费率矩阵键为月份 1..12（/CBM/天），可缺月——
// 缺月不拦截保存，但保存响应 missingMonthWarnings 逐条明示（禁止静默 0，
// TC-WP07-018）；查询未配表回 404 明示、不返回空壳。
// 页面记录口径：planKey 为页面侧方案键（mock = 方案字符串 id、real = 数值
// id 的字符串形），费率为字符串（内部口径，展示走 formatMoney / 原文）。
// ---------------------------------------------------------------------------

export type RentInventoryType = 'PRODUCT' | 'BOX' | 'RETURN'

export const RENT_INVENTORY_TYPE_LABELS: Record<RentInventoryType, string> = {
  PRODUCT: '产品库存',
  BOX: '箱库存',
  RETURN: '退货库存',
}

export interface RentTierRecord {
  /** 库龄起始天（含） */
  fromAgeDays: number
  /** 库龄截止天（含）；null = 无上限 */
  toAgeDays: number | null
  /** 月费率：键为月份 1..12，缺月即不在 map 中 */
  monthlyRates: Record<number, string>
}

export interface RentTableRecord {
  planKey: string
  inventoryType: RentInventoryType
  /** 最小计费体积 CBM；null = 不设 */
  minBillableVolumeCbm: string | null
  tiers: RentTierRecord[]
}

function fullYearRates(rate: string): Record<number, string> {
  const out: Record<number, string> = {}
  for (let m = 1; m <= 12; m++) out[m] = rate
  return out
}

/**
 * 仓租表 mock 样例：QS26112100（plan-qs26112100）产品库存两档齐全；
 * 同方案箱库存一档且缺 11/12 月费率（保存演示缺月报警的保形样例）。
 */
export const MOCK_RENT_TABLES: RentTableRecord[] = [
  {
    planKey: 'plan-qs26112100',
    inventoryType: 'PRODUCT',
    minBillableVolumeCbm: null,
    tiers: [
      { fromAgeDays: 1, toAgeDays: 45, monthlyRates: fullYearRates('1.500000') },
      { fromAgeDays: 46, toAgeDays: null, monthlyRates: fullYearRates('2.500000') },
    ],
  },
  {
    planKey: 'plan-qs26112100',
    inventoryType: 'BOX',
    minBillableVolumeCbm: '0.500000',
    tiers: [
      {
        fromAgeDays: 1,
        toAgeDays: 90,
        monthlyRates: {
          1: '0.800000',
          2: '0.800000',
          3: '0.800000',
          4: '0.800000',
          5: '0.800000',
          6: '0.800000',
          7: '0.800000',
          8: '0.800000',
          9: '0.800000',
          10: '0.800000',
        },
      },
    ],
  },
]

/**
 * 缺月报警本地规则（与 RentService.saveRentTable 逐字同源，TC-WP07-018）：
 * 每档逐月核对，缺月生成一条明示文案（档区间以「from~to」呈现、无上限
 * 记 ∞）；费率为空串视同缺月（页面未填）。
 */
export function rentMissingMonthWarningsLocal(tiers: RentTierRecord[]): string[] {
  const warnings: string[] = []
  for (const tier of tiers) {
    for (let month = 1; month <= 12; month++) {
      const rate = tier.monthlyRates[month]
      if (rate === undefined || rate === '') {
        warnings.push(
          `库龄档 ${tier.fromAgeDays}~${tier.toAgeDays === null ? '∞' : tier.toAgeDays} 天缺 ${month} 月费率：该月仓租将按 0 计并在费用单标注原因（禁止静默 0，请补齐费率）`,
        )
      }
    }
  }
  return warnings
}

export interface SaveRentTableLocalResult {
  table: RentTableRecord
  missingMonthWarnings: string[]
}

/** 仓租表保存本地规则：同方案同库存类型整表替换，返回保存后表 + 缺月报警 */
export function saveRentTableLocal(
  store: RentTableRecord[],
  table: RentTableRecord,
): { store: RentTableRecord[]; result: SaveRentTableLocalResult } {
  const next = store.filter(
    (t) => !(t.planKey === table.planKey && t.inventoryType === table.inventoryType),
  )
  const saved: RentTableRecord = {
    ...table,
    tiers: table.tiers.map((t) => ({ ...t, monthlyRates: { ...t.monthlyRates } })),
  }
  next.push(saved)
  return {
    store: next,
    result: { table: saved, missingMonthWarnings: rentMissingMonthWarningsLocal(saved.tiers) },
  }
}

export function findRentTableLocal(
  store: RentTableRecord[],
  planKey: string,
  inventoryType: RentInventoryType,
): RentTableRecord | null {
  return store.find((t) => t.planKey === planKey && t.inventoryType === inventoryType) ?? null
}
