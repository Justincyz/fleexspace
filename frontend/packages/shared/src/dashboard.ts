import {
  MOCK_CUSTOMER_BALANCES,
  MOCK_WARNING_MESSAGES,
  feeDocumentReceivableTotal,
  sharedMockBillingState,
} from './billing'
import { getMockGenericFeeState } from './generic-fee'
import {
  ompHomeRangeLocal,
  ompHomeSummaryLocal,
  omsHomeRangeLocal,
  wmsHomeRangeLocal,
  wmsHomeSummaryLocal,
} from './home'
import {
  MOCK_CLAIMS,
  MOCK_DISCREPANCIES,
  MOCK_EXCEPTION_PARCELS,
  MOCK_INBOUND_ORDERS,
  MOCK_PUTAWAY_ORDERS,
  MOCK_RELABEL_WORK_RECORDS,
  MOCK_RETURNS,
  MOCK_STOCK,
} from './inbound'
import { MOCK_CUSTOMERS, MOCK_EMPLOYEES, MOCK_WAREHOUSE_RECORDS } from './masterdata'
import { sumMoney } from './money'
import { MOCK_OUTBOUND_EXCEPTIONS, MOCK_OUTBOUND_ORDERS } from './outbound'

/**
 * B5 看板字段目录前端面（D0017 / P0017 规格 §9.2，backend/README §91）：
 * 后端 DashboardFieldCatalog 单点维护 47 字段（单量 9 / 库存 8 / 费用 5 /
 * 周转 4 / 异常 7 / 时效 4 / 主数据 8 / 人效 2），前端按 key 一一映射
 * 渲染、不各端自维护字段集；real 走三端 dashboard/fields|config|values
 * （契约 OMP v1.0.36 / OMS v1.0.31 / WMS v1.0.24），mock 目录为后端
 * 目录同源镜像（key/名称/分类/单位/公式/适用端/可配参数/默认显隐排序
 * 逐字一致），配置按（端 × 归属）保存、取值同语义。公式字段口径随
 * 字段定义明示；人效 NOT_COLLECTED 取值 null 明示不臆造（D0016）。
 */
export type DashboardEnd = 'OMP' | 'OMS' | 'WMS'

export interface DashboardParamDef {
  name: string
  label: string
  type: 'INTEGER' | 'ENUM'
  defaultValue: string
  description: string
}

export interface DashboardFieldDef {
  key: string
  name: string
  category: string
  categoryLabel: string
  unit: string
  valueType: 'COUNT' | 'QTY' | 'AMOUNT_BY_CURRENCY' | 'RATIO' | 'DAYS' | 'HOURS'
  formula: string
  dataSource: string
  applicableEnds: DashboardEnd[]
  configurableParams: DashboardParamDef[]
  defaultVisible: boolean
  defaultSortOrder: number
  valueStatus: 'COLLECTED' | 'NOT_COLLECTED'
}

export interface DashboardFieldCatalog {
  end: DashboardEnd
  fields: DashboardFieldDef[]
}

export interface DashboardConfigItem {
  key: string
  visible: boolean
  sortOrder: number
  params?: Record<string, string | number>
}

export interface DashboardConfig {
  end: DashboardEnd
  ownerKey: string
  customized: boolean
  items: DashboardConfigItem[]
}

export interface DashboardValueRow {
  key: string
  name: string
  unit: string
  valueType: string
  value: number | null
  valuesByCurrency: Array<{ currency: string; amount: string; documentCount: number }> | null
  valueStatus: 'COLLECTED' | 'NOT_COLLECTED'
  note: string | null
  anomaly: boolean
}

export interface DashboardValues {
  end: DashboardEnd
  scope: 'ALL_TENANT' | 'WAREHOUSE' | 'CUSTOMER'
  warehouseId: number | null
  customerId: number | null
  from: string
  to: string
  serverTimezone: string
  dayAttribution: 'SERVER_DATE'
  values: DashboardValueRow[]
}

/** 后端 47 字段目录同源镜像（mock 真源；real 以服务端下发为准） */
export const DASHBOARD_FIELD_CATALOG: DashboardFieldDef[] = [
  {
    key: 'inbound_order_count',
    name: '入库单量',
    category: 'ORDER',
    categoryLabel: '单量',
    unit: '单',
    valueType: 'COUNT',
    formula: '区间内按创建时间计的入库单数（全部状态）',
    dataSource: '入库单',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: true,
    defaultSortOrder: 10,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'outbound_order_count',
    name: '出库单量',
    category: 'ORDER',
    categoryLabel: '单量',
    unit: '单',
    valueType: 'COUNT',
    formula: '区间内按创建时间计的出库单数（全部状态）',
    dataSource: '出库单',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: true,
    defaultSortOrder: 20,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'inbound_completed_count',
    name: '入库完成单量',
    category: 'ORDER',
    categoryLabel: '单量',
    unit: '单',
    valueType: 'COUNT',
    formula: '区间内创建且已完成（COMPLETED）的入库单数',
    dataSource: '入库单',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 30,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'outbound_shipped_count',
    name: '出库已发货单量',
    category: 'ORDER',
    categoryLabel: '单量',
    unit: '单',
    valueType: 'COUNT',
    formula: '区间内创建且 WMS 状态已发货（SHIPPED）的出库单数',
    dataSource: '出库单',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: true,
    defaultSortOrder: 40,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'outbound_cancelled_count',
    name: '出库取消单量',
    category: 'ORDER',
    categoryLabel: '单量',
    unit: '单',
    valueType: 'COUNT',
    formula: '区间内创建且 OMS 状态已取消（CANCELLED）的出库单数',
    dataSource: '出库单',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 50,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'return_order_count',
    name: '退件单量',
    category: 'ORDER',
    categoryLabel: '单量',
    unit: '单',
    valueType: 'COUNT',
    formula: '区间内按创建时间计的退件单数（全部状态）',
    dataSource: '退件单',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 60,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'pending_receiving_count',
    name: '待收货',
    category: 'ORDER',
    categoryLabel: '单量',
    unit: '单',
    valueType: 'COUNT',
    formula: '当前待收货队列：入库单 SUBMITTED+RECEIVING（同 WMS 首页队列口径）',
    dataSource: '入库单',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: true,
    defaultSortOrder: 70,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'pending_putaway_count',
    name: '待上架',
    category: 'ORDER',
    categoryLabel: '单量',
    unit: '单',
    valueType: 'COUNT',
    formula: '当前待上架队列：上架单 PENDING+IN_PROGRESS（同 WMS 首页队列口径）',
    dataSource: '上架单',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: true,
    defaultSortOrder: 80,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'pending_outbound_count',
    name: '待出库',
    category: 'ORDER',
    categoryLabel: '单量',
    unit: '单',
    valueType: 'COUNT',
    formula:
      '当前待出库队列：出库单 WMS 状态 PENDING/PICKING/PENDING_REVIEW/PENDING_OUTBOUND（同 WMS 首页队列口径）',
    dataSource: '出库单',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: true,
    defaultSortOrder: 90,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'stock_total_qty',
    name: '在库总数',
    category: 'STOCK',
    categoryLabel: '库存',
    unit: '件',
    valueType: 'QTY',
    formula: '在库总量（可用+锁定，含次品），不含在途',
    dataSource: '库存账本',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: true,
    defaultSortOrder: 110,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'stock_available_qty',
    name: '可用库存',
    category: 'STOCK',
    categoryLabel: '库存',
    unit: '件',
    valueType: 'QTY',
    formula: '可用量合计（正品+次品账本可用列）',
    dataSource: '库存账本',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: true,
    defaultSortOrder: 120,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'stock_locked_qty',
    name: '锁定库存',
    category: 'STOCK',
    categoryLabel: '库存',
    unit: '件',
    valueType: 'QTY',
    formula: '锁定量合计（已锁单未扣减）',
    dataSource: '库存账本',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 130,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'stock_defective_qty',
    name: '次品库存',
    category: 'STOCK',
    categoryLabel: '库存',
    unit: '件',
    valueType: 'QTY',
    formula: '次品账本在库总量（不可出库）',
    dataSource: '库存账本',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 140,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'available_sku_count',
    name: '有库存 SKU 数',
    category: 'STOCK',
    categoryLabel: '库存',
    unit: '个',
    valueType: 'COUNT',
    formula: '按产品汇总可用量 > 0 的产品数',
    dataSource: '库存账本',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: true,
    defaultSortOrder: 150,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'in_transit_qty',
    name: '在途数量',
    category: 'STOCK',
    categoryLabel: '库存',
    unit: '件',
    valueType: 'QTY',
    formula:
      '单据派生在途：已预报未收货 + 已收货未上架（规格 §6.1，D-53-01；账本 qty_in_transit 列不作真源）',
    dataSource: '入库单据',
    applicableEnds: ['OMP', 'OMS'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 160,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'aged_stock_qty',
    name: '长库龄库存',
    category: 'STOCK',
    categoryLabel: '库存',
    unit: '件',
    valueType: 'QTY',
    formula: '批次上架日距今达到 agedDays 阈值的在库件数（默认 90 天）',
    dataSource: '库存账本',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [
      {
        name: 'agedDays',
        label: '库龄阈值（天）',
        type: 'INTEGER',
        defaultValue: '90',
        description: '批次上架日（batchNo）距今达到该天数计入长库龄库存',
      },
    ],
    defaultVisible: false,
    defaultSortOrder: 170,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'expiring_stock_qty',
    name: '临期库存',
    category: 'STOCK',
    categoryLabel: '库存',
    unit: '件',
    valueType: 'QTY',
    formula: '失效日期在未来 expiryWithinDays 天内（含已过期）的在库件数（默认 30 天）',
    dataSource: '库存账本',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [
      {
        name: 'expiryWithinDays',
        label: '临期窗口（天）',
        type: 'INTEGER',
        defaultValue: '30',
        description: '失效日期在未来该天数内（含已过期）计入临期库存',
      },
    ],
    defaultVisible: false,
    defaultSortOrder: 180,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'fee_incurred_by_currency',
    name: '已产生费用',
    category: 'FEE',
    categoryLabel: '费用',
    unit: '币种金额',
    valueType: 'AMOUNT_BY_CURRENCY',
    formula:
      '区间内按 businessDate 计：已计价/已出账费用单（BILLED/POSTED）+ 未作废通用费用，逐币种单列不折算；通用费用无仓库归属，WMS 当前仓口径不计',
    dataSource: '费用单+通用费用',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [
      {
        name: 'feeCaliber',
        label: '费用口径',
        type: 'ENUM',
        defaultValue: 'INCURRED',
        description:
          'INCURRED=已产生（默认）；SETTLED=已结算（已出账，保留口径，同首页费用卡 D0016）',
      },
    ],
    defaultVisible: true,
    defaultSortOrder: 210,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'fee_settled_by_currency',
    name: '已结算费用',
    category: 'FEE',
    categoryLabel: '费用',
    unit: '币种金额',
    valueType: 'AMOUNT_BY_CURRENCY',
    formula:
      '区间内按 businessDate 计：已出账费用单（POSTED，settlementAmount 优先）+ 已出账通用费用，逐币种单列不折算',
    dataSource: '费用单+通用费用',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 220,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'fee_unbilled_by_currency',
    name: '未计费费用',
    category: 'FEE',
    categoryLabel: '费用',
    unit: '币种金额',
    valueType: 'AMOUNT_BY_CURRENCY',
    formula: '区间内未计费费用单（UNBILLED）逐币种合计',
    dataSource: '费用单',
    applicableEnds: ['OMP', 'OMS'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 230,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'bill_unwritten_off_by_currency',
    name: '账单未核销金额',
    category: 'FEE',
    categoryLabel: '费用',
    unit: '币种金额',
    valueType: 'AMOUNT_BY_CURRENCY',
    formula: '未废弃账单 totalAmount - writtenOffAmount 逐币种合计（当前时点，不限区间）',
    dataSource: '账单',
    applicableEnds: ['OMP', 'OMS'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 240,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'customer_balance_by_currency',
    name: '客户余额',
    category: 'FEE',
    categoryLabel: '费用',
    unit: '币种金额',
    valueType: 'AMOUNT_BY_CURRENCY',
    formula: '客户多币种余额逐币种单列（OMS 本客户；OMP 全租户客户余额合计）',
    dataSource: '客户余额',
    applicableEnds: ['OMP', 'OMS'],
    configurableParams: [],
    defaultVisible: true,
    defaultSortOrder: 250,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'inventory_turnover_rate',
    name: '库存周转率',
    category: 'TURNOVER',
    categoryLabel: '周转',
    unit: '倍',
    valueType: 'RATIO',
    formula:
      '区间出库扣减件数（库存流水 DEDUCT_OUT）÷ 期末正品在库件数；目录默认口径，运营考核定案后可经窗口参数与口径修订调整；分母为 0 时为 null',
    dataSource: '库存流水+库存账本',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [
      {
        name: 'windowDays',
        label: '统计窗口（天）',
        type: 'INTEGER',
        defaultValue: '30',
        description:
          '公式字段统计窗口；取值面给定 from/to 时以区间天数为准，本参数为未给区间时的默认窗口',
      },
    ],
    defaultVisible: true,
    defaultSortOrder: 310,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'turnover_days',
    name: '周转天数',
    category: 'TURNOVER',
    categoryLabel: '周转',
    unit: '天',
    valueType: 'DAYS',
    formula: '区间天数 ÷ 库存周转率（同周转率口径）；周转率为 0 或分母为 0 时为 null',
    dataSource: '库存流水+库存账本',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [
      {
        name: 'windowDays',
        label: '统计窗口（天）',
        type: 'INTEGER',
        defaultValue: '30',
        description:
          '公式字段统计窗口；取值面给定 from/to 时以区间天数为准，本参数为未给区间时的默认窗口',
      },
    ],
    defaultVisible: true,
    defaultSortOrder: 320,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'stock_to_sales_ratio',
    name: '存销比',
    category: 'TURNOVER',
    categoryLabel: '周转',
    unit: '倍',
    valueType: 'RATIO',
    formula:
      '期末正品在库件数 ÷ 区间日均出库扣减件数（区间扣减 ÷ 区间天数）；区间扣减为 0 时为 null',
    dataSource: '库存流水+库存账本',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [
      {
        name: 'windowDays',
        label: '统计窗口（天）',
        type: 'INTEGER',
        defaultValue: '30',
        description:
          '公式字段统计窗口；取值面给定 from/to 时以区间天数为准，本参数为未给区间时的默认窗口',
      },
    ],
    defaultVisible: false,
    defaultSortOrder: 330,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'outbound_deducted_qty',
    name: '出库扣减件数',
    category: 'TURNOVER',
    categoryLabel: '周转',
    unit: '件',
    valueType: 'QTY',
    formula: '区间内库存流水 DEDUCT_OUT 扣减件数合计（周转公式分子）',
    dataSource: '库存流水',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [
      {
        name: 'windowDays',
        label: '统计窗口（天）',
        type: 'INTEGER',
        defaultValue: '30',
        description:
          '公式字段统计窗口；取值面给定 from/to 时以区间天数为准，本参数为未给区间时的默认窗口',
      },
    ],
    defaultVisible: false,
    defaultSortOrder: 340,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'exception_parcel_pending_count',
    name: '异常件待处理',
    category: 'EXCEPTION',
    categoryLabel: '异常',
    unit: '单',
    valueType: 'COUNT',
    formula: '当前异常件 PENDING+DESTRUCTION_PENDING 数（异常必有落点队列）',
    dataSource: '异常件',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: true,
    defaultSortOrder: 410,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'claim_pending_count',
    name: '认领单待认领',
    category: 'EXCEPTION',
    categoryLabel: '异常',
    unit: '单',
    valueType: 'COUNT',
    formula: '当前认领单 PENDING_CLAIM 数',
    dataSource: '认领单',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 420,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'outbound_exception_open_count',
    name: '出库异常待处理',
    category: 'EXCEPTION',
    categoryLabel: '异常',
    unit: '单',
    valueType: 'COUNT',
    formula: '当前出库异常 OPEN 数',
    dataSource: '出库异常',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 430,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'interception_pending_count',
    name: '截单待处理',
    category: 'EXCEPTION',
    categoryLabel: '异常',
    unit: '单',
    valueType: 'COUNT',
    formula: '当前截单申请 REQUESTED 数（同 WMS 首页队列口径）',
    dataSource: '截单申请',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 440,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'relabel_pending_count',
    name: '换标待处理',
    category: 'EXCEPTION',
    categoryLabel: '异常',
    unit: '单',
    valueType: 'COUNT',
    formula: '当前换标作业 PENDING+TO_PICK+PROCESSING 数（同 WMS 首页队列口径）',
    dataSource: '换标作业',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 450,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'discrepancy_pending_count',
    name: '收货差异待确认',
    category: 'EXCEPTION',
    categoryLabel: '异常',
    unit: '单',
    valueType: 'COUNT',
    formula: '当前收货差异 PENDING_CONFIRM 数（少收/多收待确认队列）',
    dataSource: '收货差异',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 460,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'warning_pending_count',
    name: '预警待处理',
    category: 'EXCEPTION',
    categoryLabel: '异常',
    unit: '条',
    valueType: 'COUNT',
    formula: '当前预警消息 PENDING 数（系统提示队列，D0011）',
    dataSource: '预警消息',
    applicableEnds: ['OMP', 'WMS'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 470,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'avg_outbound_cycle_hours',
    name: '出库平均周期',
    category: 'TIMELINESS',
    categoryLabel: '时效',
    unit: '小时',
    valueType: 'HOURS',
    formula:
      '区间内已发货出库单（创建时间 → 最后更新时间）平均小时数；无发货时刻字段，以状态落 SHIPPED 的更新时刻为终点口径明示',
    dataSource: '出库单',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 510,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'avg_inbound_cycle_hours',
    name: '入库平均周期',
    category: 'TIMELINESS',
    categoryLabel: '时效',
    unit: '小时',
    valueType: 'HOURS',
    formula: '区间内已完成入库单（创建时间 → 最后更新时间）平均小时数；终点口径同出库周期明示',
    dataSource: '入库单',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 520,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'overdue_pending_outbound_count',
    name: '待出库超时',
    category: 'TIMELINESS',
    categoryLabel: '时效',
    unit: '单',
    valueType: 'COUNT',
    formula: '待出库队列中创建至今超过 overdueHours（默认 48 小时）的单数',
    dataSource: '出库单',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [
      {
        name: 'overdueHours',
        label: '超时阈值（小时）',
        type: 'INTEGER',
        defaultValue: '48',
        description: '待处理单据创建至今超过该小时数计入超时队列',
      },
    ],
    defaultVisible: false,
    defaultSortOrder: 530,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'overdue_pending_receiving_count',
    name: '待收货超时',
    category: 'TIMELINESS',
    categoryLabel: '时效',
    unit: '单',
    valueType: 'COUNT',
    formula: '待收货队列中创建至今超过 overdueHours（默认 48 小时）的单数',
    dataSource: '入库单',
    applicableEnds: ['OMP', 'OMS', 'WMS'],
    configurableParams: [
      {
        name: 'overdueHours',
        label: '超时阈值（小时）',
        type: 'INTEGER',
        defaultValue: '48',
        description: '待处理单据创建至今超过该小时数计入超时队列',
      },
    ],
    defaultVisible: false,
    defaultSortOrder: 540,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'customer_total',
    name: '客户总数',
    category: 'MASTER',
    categoryLabel: '主数据',
    unit: '个',
    valueType: 'COUNT',
    formula: '客户总数（不含软删）',
    dataSource: '客户',
    applicableEnds: ['OMP'],
    configurableParams: [],
    defaultVisible: true,
    defaultSortOrder: 610,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'customer_active',
    name: '可用客户',
    category: 'MASTER',
    categoryLabel: '主数据',
    unit: '个',
    valueType: 'COUNT',
    formula: '状态 ACTIVE 客户数（不含软删）',
    dataSource: '客户',
    applicableEnds: ['OMP'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 620,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'customer_pending',
    name: '待激活客户',
    category: 'MASTER',
    categoryLabel: '主数据',
    unit: '个',
    valueType: 'COUNT',
    formula: '状态 PENDING_ACTIVATION 客户数（不含软删）',
    dataSource: '客户',
    applicableEnds: ['OMP'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 630,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'warehouse_total',
    name: '仓库总数',
    category: 'MASTER',
    categoryLabel: '主数据',
    unit: '个',
    valueType: 'COUNT',
    formula: '仓库总数',
    dataSource: '仓库',
    applicableEnds: ['OMP'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 640,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'warehouse_enabled',
    name: '启用仓库',
    category: 'MASTER',
    categoryLabel: '主数据',
    unit: '个',
    valueType: 'COUNT',
    formula: '启用仓库数',
    dataSource: '仓库',
    applicableEnds: ['OMP'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 650,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'pending_review_product_count',
    name: '待审核产品',
    category: 'MASTER',
    categoryLabel: '主数据',
    unit: '个',
    valueType: 'COUNT',
    formula: '产品状态 PENDING_REVIEW 数',
    dataSource: '产品',
    applicableEnds: ['OMP'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 660,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'employee_total',
    name: '员工总数',
    category: 'MASTER',
    categoryLabel: '主数据',
    unit: '个',
    valueType: 'COUNT',
    formula: '员工总数',
    dataSource: '员工',
    applicableEnds: ['OMP'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 670,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'employee_enabled',
    name: '启用员工',
    category: 'MASTER',
    categoryLabel: '主数据',
    unit: '个',
    valueType: 'COUNT',
    formula: '状态 ENABLED 员工数',
    dataSource: '员工',
    applicableEnds: ['OMP'],
    configurableParams: [],
    defaultVisible: false,
    defaultSortOrder: 680,
    valueStatus: 'COLLECTED',
  },
  {
    key: 'outbound_orders_per_operator',
    name: '人均出库单量',
    category: 'EFFICIENCY',
    categoryLabel: '人效',
    unit: '单/人',
    valueType: 'RATIO',
    formula:
      '区间出库单量 ÷ 作业人数；作业人归属采集面未定（D0016 本期不做），采集面落地前取值 null 明示',
    dataSource: '出库单+作业人归属（未采集）',
    applicableEnds: ['OMP', 'WMS'],
    configurableParams: [
      {
        name: 'windowDays',
        label: '统计窗口（天）',
        type: 'INTEGER',
        defaultValue: '30',
        description:
          '公式字段统计窗口；取值面给定 from/to 时以区间天数为准，本参数为未给区间时的默认窗口',
      },
    ],
    defaultVisible: false,
    defaultSortOrder: 710,
    valueStatus: 'NOT_COLLECTED',
  },
  {
    key: 'picked_qty_per_operator',
    name: '人均拣货件数',
    category: 'EFFICIENCY',
    categoryLabel: '人效',
    unit: '件/人',
    valueType: 'RATIO',
    formula:
      '区间拣货件数 ÷ 作业人数；作业人归属采集面未定（D0016 本期不做），采集面落地前取值 null 明示',
    dataSource: '拣货记录+作业人归属（未采集）',
    applicableEnds: ['OMP', 'WMS'],
    configurableParams: [
      {
        name: 'windowDays',
        label: '统计窗口（天）',
        type: 'INTEGER',
        defaultValue: '30',
        description:
          '公式字段统计窗口；取值面给定 from/to 时以区间天数为准，本参数为未给区间时的默认窗口',
      },
    ],
    defaultVisible: false,
    defaultSortOrder: 720,
    valueStatus: 'NOT_COLLECTED',
  },
]

export function dashboardFieldsLocal(end: DashboardEnd): DashboardFieldCatalog {
  return {
    end,
    fields: DASHBOARD_FIELD_CATALOG.filter((f) => f.applicableEnds.includes(end)).map((f) => ({
      ...f,
      applicableEnds: [...f.applicableEnds],
      configurableParams: f.configurableParams.map((p) => ({ ...p })),
    })),
  }
}

function defaultConfigItems(end: DashboardEnd): DashboardConfigItem[] {
  return dashboardFieldsLocal(end)
    .fields.slice()
    .sort((a, b) => a.defaultSortOrder - b.defaultSortOrder)
    .map((f) => ({
      key: f.key,
      visible: f.defaultVisible,
      sortOrder: f.defaultSortOrder,
      params: Object.fromEntries(f.configurableParams.map((p) => [p.name, p.defaultValue])),
    }))
}

/** mock 配置存储：按（端 × 归属）隔离，同后端 bl_dashboard_config 唯一口径 */
const mockConfigs = new Map<string, DashboardConfigItem[]>()

export function dashboardConfigLocal(end: DashboardEnd, ownerKey: string): DashboardConfig {
  const saved = mockConfigs.get(`${end}:${ownerKey}`)
  return {
    end,
    ownerKey,
    customized: saved !== undefined,
    items: (saved ?? defaultConfigItems(end)).map((i) => ({ ...i, params: { ...i.params } })),
  }
}

export function saveDashboardConfigLocal(
  end: DashboardEnd,
  ownerKey: string,
  items: DashboardConfigItem[],
): DashboardConfig {
  const catalog = new Map(DASHBOARD_FIELD_CATALOG.map((f) => [f.key, f]))
  const seen = new Set<string>()
  for (const item of items) {
    const def = catalog.get(item.key)
    if (!def) throw new Error(`字段 ${item.key} 不在看板字段目录内`)
    if (!def.applicableEnds.includes(end)) throw new Error(`字段 ${item.key} 不适用于 ${end} 端`)
    if (seen.has(item.key)) throw new Error(`字段 ${item.key} 重复勾选`)
    seen.add(item.key)
  }
  const normalized = items
    .slice()
    .sort((a, b) => a.sortOrder - b.sortOrder)
    .map((i) => ({ ...i, params: { ...i.params } }))
  mockConfigs.set(`${end}:${ownerKey}`, normalized)
  return dashboardConfigLocal(end, ownerKey)
}

export interface DashboardValuesLocalQuery {
  keys?: string[]
  from?: string
  to?: string
  /** OMS 本客户 / WMS 当前仓 mock 范围键 */
  customerCode?: string
  warehouseCode?: string
}

/**
 * mock 取值：范围口径同首页（OMP 全租户 / OMS 本客户 / WMS 当前仓），
 * 显式 keys 优先、未给按保存配置可见项（顺序同配置）、无配置按默认
 * 可见项；逐币种单列不折算；公式字段 note 明示分子分母；人效恒
 * null + NOT_COLLECTED。区间默认近 7 日（同 home 区间引擎）。
 */
export function dashboardValuesLocal(
  end: DashboardEnd,
  ownerKey: string,
  query: DashboardValuesLocalQuery = {},
): DashboardValues {
  const range =
    end === 'OMP'
      ? ompHomeRangeLocal(query)
      : end === 'OMS'
        ? omsHomeRangeLocal(query.customerCode ?? '', query)
        : wmsHomeRangeLocal(query.warehouseCode ?? '', query)
  const config = dashboardConfigLocal(end, ownerKey)
  const paramOf = (key: string, name: string): string | undefined => {
    const v = config.items.find((i) => i.key === key)?.params?.[name]
    return v === undefined ? undefined : String(v)
  }
  const keys =
    query.keys ??
    config.items
      .filter((i) => i.visible)
      .sort((a, b) => a.sortOrder - b.sortOrder)
      .map((i) => i.key)
  const inScope = (customerCode: string, warehouseCode: string) =>
    (end !== 'OMS' || !query.customerCode || customerCode === query.customerCode) &&
    (end !== 'WMS' || !query.warehouseCode || warehouseCode === query.warehouseCode)
  const inRange = (iso: string) => {
    const d = iso.slice(0, 10)
    return d >= range.from && d <= range.to
  }
  const stock = MOCK_STOCK.filter((r) => inScope(r.customerCode, r.warehouseCode))
  const stockTotal = stock.reduce((s, r) => s + r.availableQty + r.lockedQty + r.defectiveQty, 0)
  const positiveStock = stock.reduce((s, r) => s + r.availableQty + r.lockedQty, 0)
  const outbound = MOCK_OUTBOUND_ORDERS.filter((o) => inScope(o.customerCode, o.warehouseCode))
  const inbound = MOCK_INBOUND_ORDERS.filter((o) => inScope(o.customerCode, o.warehouseCode))
  const deducted = outbound
    .filter((o) => o.wmsStatus === 'shipped' && inRange(o.createdAtIso))
    .reduce((s, o) => s + o.lines.reduce((a, l) => a + l.qty, 0), 0)
  const rangeDays = Math.round((Date.parse(range.to) - Date.parse(range.from)) / 86_400_000) + 1
  const turnover = positiveStock > 0 ? deducted / positiveStock : null

  const byCurrency = (rows: Array<{ currency: string; amount: string }>) => {
    const map = new Map<string, { amounts: string[]; documentCount: number }>()
    for (const row of rows) {
      const acc = map.get(row.currency) ?? { amounts: [], documentCount: 0 }
      acc.amounts.push(row.amount)
      acc.documentCount += 1
      map.set(row.currency, acc)
    }
    return [...map.entries()]
      .sort(([a], [b]) => a.localeCompare(b))
      .map(([currency, acc]) => ({
        currency,
        amount: sumMoney(acc.amounts),
        documentCount: acc.documentCount,
      }))
  }
  const feeRows = (statuses: string[], genericStatuses: string[], settled = false) => {
    const rows: Array<{ currency: string; amount: string }> = []
    for (const doc of sharedMockBillingState().feeDocuments) {
      if (!inScope(doc.customerCode, doc.warehouseCode)) continue
      if (doc.businessDate < range.from || doc.businessDate > range.to) continue
      if (!statuses.includes(doc.status)) continue
      rows.push({
        currency: doc.currency,
        amount: settled
          ? (doc.settlementAmount ?? feeDocumentReceivableTotal(doc))
          : feeDocumentReceivableTotal(doc),
      })
    }
    if (end !== 'WMS') {
      for (const record of getMockGenericFeeState().records) {
        if (end === 'OMS' && query.customerCode && record.customerCode !== query.customerCode)
          continue
        if (record.businessDate < range.from || record.businessDate > range.to) continue
        if (!genericStatuses.includes(record.status)) continue
        rows.push({ currency: record.currency, amount: record.amount })
      }
    }
    return byCurrency(rows)
  }

  const ompSummary = end === 'OMP' ? ompHomeSummaryLocal() : null
  const wmsSummary = end === 'WMS' ? wmsHomeSummaryLocal(query.warehouseCode ?? '') : null
  const overdueHours = Number(paramOf('overdue_pending_outbound_count', 'overdueHours') ?? 48)
  const overdue = (createdAtIso: string) =>
    Date.now() - Date.parse(createdAtIso) > overdueHours * 3_600_000

  const scalar: Record<string, { value: number | null; note?: string }> = {
    inbound_order_count: { value: range.inboundOrderCount },
    outbound_order_count: { value: range.outboundOrderCount },
    inbound_completed_count: {
      value: inbound.filter((o) => inRange(o.createdAtIso) && o.status === 'completed').length,
    },
    outbound_shipped_count: {
      value: outbound.filter((o) => inRange(o.createdAtIso) && o.wmsStatus === 'shipped').length,
    },
    outbound_cancelled_count: {
      value: outbound.filter((o) => inRange(o.createdAtIso) && o.omsStatus === 'cancelled').length,
    },
    return_order_count: {
      value: MOCK_RETURNS.filter(
        (r) =>
          inScope(r.customerCode, r.warehouseCode) &&
          r.arrivedAtIso !== null &&
          inRange(r.arrivedAtIso),
      ).length,
    },
    pending_receiving_count: {
      value: inbound.filter((o) => ['submitted', 'receiving'].includes(o.status)).length,
    },
    pending_putaway_count: {
      value: MOCK_PUTAWAY_ORDERS.filter(
        (o) =>
          (end !== 'WMS' || !query.warehouseCode || o.warehouseCode === query.warehouseCode) &&
          ['pending', 'in_progress'].includes(o.status),
      ).length,
    },
    pending_outbound_count: {
      value:
        wmsSummary?.pendingOutboundCount ??
        outbound.filter(
          (o) =>
            o.wmsStatus !== null &&
            ['pending', 'picking', 'pending_review', 'pending_outbound'].includes(o.wmsStatus) &&
            !o.abnormalHold,
        ).length,
    },
    stock_total_qty: { value: stockTotal },
    stock_available_qty: { value: stock.reduce((s, r) => s + r.availableQty, 0) },
    stock_locked_qty: { value: stock.reduce((s, r) => s + r.lockedQty, 0) },
    stock_defective_qty: { value: stock.reduce((s, r) => s + r.defectiveQty, 0) },
    available_sku_count: {
      value: new Set(stock.filter((r) => r.availableQty > 0).map((r) => r.sku)).size,
    },
    in_transit_qty: {
      value: inbound
        .filter((o) => ['submitted', 'receiving'].includes(o.status))
        .reduce(
          (s, o) => s + o.lines.reduce((a, l) => a + Math.max(l.forecastQty - l.putawayQty, 0), 0),
          0,
        ),
      note: '单据派生在途（已预报未收货 + 已收货未上架）',
    },
    aged_stock_qty: {
      value: 0,
      note: `库龄阈值 ${paramOf('aged_stock_qty', 'agedDays') ?? 90} 天；mock 账本无批次上架日`,
    },
    expiring_stock_qty: {
      value: 0,
      note: `临期窗口 ${paramOf('expiring_stock_qty', 'expiryWithinDays') ?? 30} 天；mock 账本无失效日期`,
    },
    inventory_turnover_rate: {
      value: turnover,
      note:
        turnover === null
          ? `期末正品在库为 0，周转率无值（分子出库扣减 ${deducted} 件）`
          : `分子出库扣减 ${deducted} 件 ÷ 分母期末正品在库 ${positiveStock} 件（区间 ${rangeDays} 天）`,
    },
    turnover_days: {
      value: turnover !== null && turnover > 0 ? rangeDays / turnover : null,
      note: `区间天数 ${rangeDays} ÷ 周转率${turnover === null ? '（无值）' : ` ${turnover}`}`,
    },
    stock_to_sales_ratio: {
      value: deducted > 0 ? positiveStock / (deducted / rangeDays) : null,
      note:
        deducted > 0
          ? `期末正品在库 ${positiveStock} 件 ÷ 日均扣减 ${deducted}/${rangeDays} 件`
          : '区间出库扣减为 0，存销比无值',
    },
    outbound_deducted_qty: { value: deducted, note: '周转公式分子（mock 按已发货单行件数）' },
    exception_parcel_pending_count: {
      value: MOCK_EXCEPTION_PARCELS.filter(
        (p) =>
          inScope(p.customerCode ?? '', p.warehouseCode) &&
          ['PENDING', 'DESTRUCTION_PENDING'].includes(p.status),
      ).length,
    },
    claim_pending_count: {
      value: MOCK_CLAIMS.filter(
        (c) => inScope(c.customerCode ?? '', c.warehouseCode) && c.status === 'pending',
      ).length,
    },
    outbound_exception_open_count: {
      value: MOCK_OUTBOUND_EXCEPTIONS.filter(
        (e) =>
          (end !== 'OMS' || !query.customerCode || e.customerCode === query.customerCode) &&
          e.status === 'OPEN',
      ).length,
    },
    interception_pending_count: {
      value: outbound.filter((o) => o.interceptionStatus === 'REQUESTED').length,
    },
    relabel_pending_count: {
      value:
        wmsSummary?.pendingRelabelCount ??
        MOCK_RELABEL_WORK_RECORDS.filter((r) =>
          ['PENDING', 'TO_PICK', 'PROCESSING'].includes(r.status),
        ).length,
    },
    discrepancy_pending_count: {
      value: MOCK_DISCREPANCIES.filter((d) =>
        ['pending_topup', 'overage_pending'].includes(d.status),
      ).length,
    },
    warning_pending_count: {
      value: MOCK_WARNING_MESSAGES.filter((m) => !m.handled).length,
    },
    avg_outbound_cycle_hours: { value: null, note: 'mock 无发货时刻，周期无值明示' },
    avg_inbound_cycle_hours: { value: null, note: 'mock 无完成时刻，周期无值明示' },
    overdue_pending_outbound_count: {
      value: outbound.filter(
        (o) =>
          o.wmsStatus !== null &&
          ['pending', 'picking', 'pending_review', 'pending_outbound'].includes(o.wmsStatus) &&
          overdue(o.createdAtIso),
      ).length,
      note: `超时阈值 ${overdueHours} 小时`,
    },
    overdue_pending_receiving_count: {
      value: inbound.filter(
        (o) => ['submitted', 'receiving'].includes(o.status) && overdue(o.createdAtIso),
      ).length,
      note: `超时阈值 ${overdueHours} 小时`,
    },
    customer_total: { value: ompSummary?.customerTotal ?? MOCK_CUSTOMERS.length },
    customer_active: { value: ompSummary?.customerActive ?? null },
    customer_pending: { value: ompSummary?.customerPending ?? null },
    warehouse_total: { value: ompSummary?.warehouseTotal ?? MOCK_WAREHOUSE_RECORDS.length },
    warehouse_enabled: { value: ompSummary?.warehouseEnabled ?? null },
    pending_review_product_count: { value: ompSummary?.pendingReviewProductCount ?? null },
    employee_total: { value: ompSummary?.employeeTotal ?? MOCK_EMPLOYEES.length },
    employee_enabled: { value: ompSummary?.employeeEnabled ?? null },
  }
  const currencyRows: Record<string, ReturnType<typeof byCurrency>> = {
    fee_incurred_by_currency:
      paramOf('fee_incurred_by_currency', 'feeCaliber') === 'SETTLED'
        ? feeRows(['POSTED'], ['BILLED'], true)
        : feeRows(['BILLED', 'POSTED'], ['UNBILLED', 'BILLED']),
    fee_settled_by_currency: feeRows(['POSTED'], ['BILLED'], true),
    fee_unbilled_by_currency: feeRows(['UNBILLED'], []),
    bill_unwritten_off_by_currency: byCurrency(
      sharedMockBillingState().bills.filter(
        (b) =>
          (end !== 'OMS' || !query.customerCode || b.customerCode === query.customerCode) &&
          b.status !== 'DISCARDED',
      ).map((b) => ({
        currency: b.currency,
        amount: sumMoney([b.totalAmount, `-${b.writtenOffAmount}`]),
      })),
    ),
    customer_balance_by_currency: byCurrency(
      MOCK_CUSTOMER_BALANCES.filter(
        (b) => end !== 'OMS' || !query.customerCode || b.customerCode === query.customerCode,
      ).map((b) => ({ currency: b.currency, amount: b.balance })),
    ),
  }

  const catalog = new Map(DASHBOARD_FIELD_CATALOG.map((f) => [f.key, f]))
  const values: DashboardValueRow[] = keys.map((key) => {
    const def = catalog.get(key)
    if (!def) throw new Error(`字段 ${key} 不在看板字段目录内`)
    if (def.valueStatus === 'NOT_COLLECTED') {
      return {
        key,
        name: def.name,
        unit: def.unit,
        valueType: def.valueType,
        value: null,
        valuesByCurrency: null,
        valueStatus: 'NOT_COLLECTED',
        note: '作业人归属未采集（D0016 本期不做），取值明示无值',
        anomaly: false,
      }
    }
    if (def.valueType === 'AMOUNT_BY_CURRENCY') {
      const rows = currencyRows[key] ?? []
      return {
        key,
        name: def.name,
        unit: def.unit,
        valueType: def.valueType,
        value: null,
        valuesByCurrency: rows,
        valueStatus: 'COLLECTED',
        note: '逐币种单列，不折算',
        anomaly: rows.some((r) => Number(r.amount) < 0),
      }
    }
    const cell = scalar[key] ?? { value: null, note: 'mock 无此字段数据源，明示无值' }
    return {
      key,
      name: def.name,
      unit: def.unit,
      valueType: def.valueType,
      value: cell.value,
      valuesByCurrency: null,
      valueStatus: 'COLLECTED',
      note: cell.note ?? null,
      anomaly: cell.value !== null && cell.value < 0,
    }
  })

  return {
    end,
    scope: range.scope,
    warehouseId: range.warehouseId,
    customerId: range.customerId,
    from: range.from,
    to: range.to,
    serverTimezone: range.serverTimezone,
    dayAttribution: 'SERVER_DATE',
    values,
  }
}

/** 看板卡值呈现：人效未采集明示、逐币种逐行、单值带单位、无值 '—' */
export function formatDashboardValue(row: DashboardValueRow): string {
  if (row.valueStatus === 'NOT_COLLECTED') return '未采集'
  if (row.valuesByCurrency) {
    if (!row.valuesByCurrency.length) return '暂无'
    return row.valuesByCurrency.map((r) => `${r.amount} ${r.currency}`).join(' · ')
  }
  if (row.value === null) return '—'
  const num =
    row.valueType === 'RATIO' || row.valueType === 'DAYS' || row.valueType === 'HOURS'
      ? Number(row.value.toFixed(4)).toString()
      : String(row.value)
  return `${num} ${row.unit}`
}
