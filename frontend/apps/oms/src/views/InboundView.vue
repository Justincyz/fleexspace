<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  cancelOmsInboundOrder,
  confirmOmsInboundDiscrepancy,
  listOmsBusinessWarehouses,
  confirmOverageByCustomer,
  confirmShortageByCustomer,
  createOmsInboundOrder,
  feeDocState,
  getApiClient,
  getOmsInboundOrderDetail,
  getOmsInboundOrderStatus,
  inboundDiscrepanciesFromDetail,
  inboundOrderFromDto,
  INBOUND_STATUS_FROM_API,
  INBOUND_STATUS_LABEL_FROM_API,
  inboundStatusLabelFromApi,
  isRealApiMode,
  listOmsInboundOrders,
  listOmsProducts,
  listSelectableProducts,
  MOCK_DISCREPANCIES,
  MOCK_INBOUND_ORDERS,
  omsInboundDetailToOrder,
  omsInboundSelectableProducts,
  orderInTransitQty,
  statusLabel,
  submitOmsInboundOrder,
  type DiscrepancyRecord,
  type InboundOrderDto,
  type InboundOrderRecord,
  type OmsBusinessWarehouseDto,
  type OmsInboundOrderDetailDto,
  type SelectableProductDto,
  pageErrorText,
} from '@fleex/shared'
import { useDirtyFormDialog, useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
import { useMenuGate } from '../menu-gate'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadBusinessWarehousesSeq = useRequestSeq()
const loadRealListSeq = useRequestSeq()
const ensureProductDirectorySeq = useRequestSeq()
const loadDetailSeq = useRequestSeq()
const refreshSelectedSeq = useRequestSeq()

/**
 * 入库预报（第 3 波 #17）：新建/列表/详情（常规入库）。
 * 详情同源呈现 WMS 收货生成的少收差异与补收队列（双端可见），客户可确认少收结案；
 * 产品选择只列已审核产品（驳回产品不得被入库单引用，TC-WP02-004）。
 * 计费设置面接线包（2026-12-08，契约 OMS v1.0.10，后端 §39①）：建单表单
 * 补装柜方式 loadingType——可空选择（打板 PALLETIZED / 地堆 FLOOR_LOADED），
 * 未录入即不选、提交形状为 null（无默认值，与 arrivalType 省略默认 CARTON
 * 有意不同；整柜卸货费 LOADING_TYPE 条件对 null 不命中）。real 模式提交走
 * POST /api/oms/inbound-orders（产品经可选品目录取 productId），失败原文
 * 落弹窗错误区。
 *
 * 列表/详情接真包（2026-12-09，契约 OMS v1.0.13）曾因客户维度列表/行级
 * 详情/差异确认三端点缺失降级接线（本页建单回执集合 + 差异只读，README
 * §29 登记）。real 升级小包（同日续，契约 OMS v1.0.14，后端 §55 三缺口
 * 补齐）将降级呈现全量升级：
 * - 列表切 GET /api/oms/inbound-orders 客户维度服务端分页：范围由 account
 *   归属客户在服务端定死（不自报 customerId），筛选行四件（状态/仓库/
 *   单号或跟踪号/创建时间窗）参数与契约逐项对齐、服务端执行；页首范围
 *   注记退役；
 * - 详情切 GET /api/oms/inbound-orders/{id} 行级详情：单头 + 行三量（预报/
 *   实收/已上架）+ 箱明细 + 差异行以详情回读为准，「—」占位退役；状态随
 *   详情回读跟随（另有状态端点刷新），不本地推演；
 * - 差异确认接 POST /discrepancies/{id}/confirm：PENDING_CONFIRM 才可确认，
 *   确认后以回执实体原地更新差异行、状态跟随服务端；重复确认 409 原文落
 *   详情错误区；
 * - 既有动作不回归：建单回执 DRAFT、提交预报（DRAFT/REJECTED →
 *   PENDING_REVIEW）、取消预报（→ CANCELLING 两段式）、费用单跳账单面；
 *   修改预报仍无端点、不提供。mock 模式同语义保形（本地集合执行同筛选/
 *   分页口径、确认走本地口径函数）。
 */
const realMode = isRealApiMode()
/** 页面呈现门（D-48-01 收口）：无「入库预报」菜单节点整页收起（见 menu-gate.ts 口径） */
const canAccess = useMenuGate('oms.warehouse-service.inbound')
const router = useRouter()
const apiContext = computed(() => sessionContext())
const account = computed(() => session.result?.profile.account ?? '')
const customerCode = computed(() => session.result?.profile.customerCode ?? '')

/** 装柜方式选项（枚举名与契约 InboundCreate.loadingType 逐字对齐） */
const LOADING_TYPE_OPTIONS = [
  { value: 'PALLETIZED', label: '打板' },
  { value: 'FLOOR_LOADED', label: '地堆' },
] as const

function loadingTypeLabel(value: string | null): string {
  if (value === 'PALLETIZED') return '打板'
  if (value === 'FLOOR_LOADED') return '地堆'
  return '未录入'
}

function errText(error: unknown): string {
  return pageErrorText(error)
}

const orders = ref<InboundOrderRecord[]>(
  realMode ? [] : MOCK_INBOUND_ORDERS.map((o) => ({ ...o, lines: o.lines.map((l) => ({ ...l })) })),
)
const discrepancies = ref<DiscrepancyRecord[]>(MOCK_DISCREPANCIES.map((d) => ({ ...d })))
const myOrders = computed(() => orders.value.filter((o) => o.customerCode === customerCode.value))
const selectableProducts = computed(() => omsInboundSelectableProducts(customerCode.value))

// --- real 模式服务端回读状态 ---------------------------------------------------
/** 单据数值 id（单号 → id），real 模式详情/动作寻址的凭据（列表/建单回执回填） */
const realIds = ref(new Map<string, number>())
/** 服务端状态原文（单号 → 后端 Status 枚举名），状态呈现与动作分流的唯一真源 */
const realApiStatus = ref(new Map<string, string>())
/** 服务端分页总数（real 模式分页组件 total 的真源） */
const realTotal = ref(0)
/** 当前选中单的行级详情回读原文（real 模式详情行/箱/差异的数据源） */
const realDetailDto = ref<OmsInboundOrderDetailDto | null>(null)
/** 产品目录（productId → SKU）：详情行/箱/差异的 SKU 回填，未命中回落数值 ID */
const skuByProductId = ref(new Map<number, string>())
let productDirectoryLoaded = false
/** 本页建单的会话内呈现保留（箱唛不在建单契约字段内，不作服务端事实；
 * 预计到达已是服务端字段，OMS v1.0.32 落库三端同源，不再会话保留） */
const sessionMarks = ref(new Map<string, { boxMark: string }>())
const listError = ref('')
/** 深挖二十二轮：业务仓库/产品目录失败独立收集落列表错误区，刷新失败保留旧目录；
 * 选中仓代码无法解析为 ID 时拦截查询，不下发无仓库筛选请求 */
const directoryErrors = ref<Record<string, string>>({})
const directoryError = computed(() => Object.values(directoryErrors.value).join('；'))
function setDirectoryError(key: string, message: string | null) {
  const next = { ...directoryErrors.value }
  if (message) next[key] = message
  else delete next[key]
  directoryErrors.value = next
}

const detailError = ref('')

/** 业务仓库目录（数值 ID ↔ 代码，OMS 仓库业务下拉面）：列表行仓库代码回填与
 * 仓库筛选参数解析的同源目录；未加载/未命中时回落数值串、不臆造代码 */
const businessWarehouses = ref<OmsBusinessWarehouseDto[]>([])
const warehouseCodeById = computed(
  () => new Map(businessWarehouses.value.map((w) => [w.id, w.code])),
)

async function loadBusinessWarehouses() {
  const isCurrentLoadBusinessWarehouses = loadBusinessWarehousesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  try {
    businessWarehouses.value = await listOmsBusinessWarehouses(getApiClient())
    if (!isCurrentLoadBusinessWarehouses()) return
    setDirectoryError('businessWarehouses', null)
  } catch (error) {
    if (!isCurrentLoadBusinessWarehouses()) return
    setDirectoryError('businessWarehouses', `业务仓库目录加载失败：${errText(error)}`)
  }
}

/** 状态呈现：real 以服务端回读原文的后端标签为准；mock 走前端状态机标签 */
function statusText(order: InboundOrderRecord): string {
  if (realMode) {
    const api = realApiStatus.value.get(order.code)
    if (api) return inboundStatusLabelFromApi(api)
  }
  return statusLabel('inboundOrder', order.status)
}

/** 回执实体 → 页面记录对齐（状态原文留存，行以建单载荷回填预报量）。
 * 既有记录原地更新不替换对象——el-table 当前行按对象身份跟踪，替换对象会丢选中态。 */
function applyRealDto(dto: InboundOrderDto, lines?: InboundOrderRecord['lines']) {
  const existing = orders.value.find((o) => o.code === dto.docNo)
  const mapped = inboundOrderFromDto(dto, {
    warehouseCode:
      existing?.warehouseCode ??
      warehouseCodeById.value.get(dto.warehouseId) ??
      String(dto.warehouseId),
    customerCodeById: new Map([[dto.customerId, customerCode.value]]),
  })
  const marks = sessionMarks.value.get(dto.docNo)
  mapped.boxMark = marks?.boxMark ?? existing?.boxMark ?? mapped.boxMark
  mapped.lines = lines ?? existing?.lines ?? []
  mapped.boxes = existing?.boxes
  realIds.value.set(dto.docNo, dto.id)
  realApiStatus.value.set(dto.docNo, dto.status)
  if (existing) {
    Object.assign(existing, mapped)
    return existing
  }
  orders.value.unshift(mapped)
  return mapped
}

/** 列表行回填（服务端分页回读）：单头映射 + 会话保留标记 + id/状态原文留存 */
function applyRealListItem(dto: InboundOrderDto) {
  const marks = sessionMarks.value.get(dto.docNo)
  const mapped = inboundOrderFromDto(dto, {
    warehouseCode: warehouseCodeById.value.get(dto.warehouseId) ?? String(dto.warehouseId),
    customerCodeById: new Map([[dto.customerId, customerCode.value]]),
  })
  if (marks) {
    mapped.boxMark = marks.boxMark
  }
  realIds.value.set(dto.docNo, dto.id)
  realApiStatus.value.set(dto.docNo, dto.status)
  return mapped
}

/**
 * 客户维度列表回读（服务端分页）：筛选行四件与契约逐项对齐——状态下发后端
 * 枚举名、仓库下发数值 ID、关键字原文（服务端大小写不敏感子串）、创建时间窗
 * [from 当日 00:00:00Z, to 当日 23:59:59.999Z] 双闭（与 mock 按日比较同语义）。
 * 失败保留既有列表、原文落列表错误区，不以空列表冒充回读成功。
 */
async function loadRealList() {
  const isCurrentLoadRealList = loadRealListSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (filterWarehouse.value && filterWarehouseId.value === undefined) {
    listError.value =
      `所选仓库「${filterWarehouse.value}」无法解析为仓库 ID` +
      (directoryErrors.value.businessWarehouses
        ? `：${directoryErrors.value.businessWarehouses}`
        : '：业务仓库目录未包含该仓库') +
      '；已拦截查询，未下发无仓库筛选请求'
    return
  }
  const range = filterCreatedRange.value
  try {
    const pageDto = await listOmsInboundOrders(getApiClient(), account.value, {
      status: filterStatus.value || undefined,
      warehouseId: filterWarehouseId.value,
      keyword: filterKeyword.value.trim() || undefined,
      createdFrom: range ? `${range[0]}T00:00:00.000Z` : undefined,
      createdTo: range ? `${range[1]}T23:59:59.999Z` : undefined,
      page: page.value - 1,
      size: pageSize.value,
    })
    if (!isCurrentLoadRealList()) return
    if (!pageDto || !Array.isArray(pageDto.items)) {
      throw new Error('列表回读形状异常：响应缺少 items 数组')
    }
    orders.value = pageDto.items.map(applyRealListItem)
    realTotal.value = pageDto.total
    listError.value = ''
  } catch (error) {
    if (!isCurrentLoadRealList()) return
    listError.value = `列表回读失败：${errText(error)}`
  }
}

/** 产品目录懒加载（详情 SKU 回填用）：失败不阻塞详情，SKU 回落数值 ID 呈现 */
async function ensureProductDirectory() {
  const isCurrentEnsureProductDirectory = ensureProductDirectorySeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (productDirectoryLoaded) return
  const { customerId } = apiContext.value
  if (customerId === undefined) return
  try {
    const products = await listOmsProducts(getApiClient(), customerId)
    if (!isCurrentEnsureProductDirectory()) return
    skuByProductId.value = new Map(products.map((p) => [p.id, p.sku]))
    // 深挖十九轮：成功后才置已加载（此前失败永久缓存空目录、SKU 恒 #id）
    productDirectoryLoaded = true
    setDirectoryError('products', null)
  } catch (error) {
    if (!isCurrentEnsureProductDirectory()) return
    setDirectoryError('products', `产品目录加载失败：${errText(error)}`)
  }
}

/**
 * 行级详情回读：单头状态/行三量/箱明细/差异行以回读为准原地更新选中记录
 * （不替换对象，保 el-table 选中态）；失败保留既有呈现、原文落详情错误区。
 */
async function loadDetail(order: InboundOrderRecord) {
  const isCurrentLoadDetail = loadDetailSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const id = realIds.value.get(order.code)
  if (id === undefined) return
  try {
    await ensureProductDirectory()
    if (!isCurrentLoadDetail()) return
    const detail = await getOmsInboundOrderDetail(getApiClient(), account.value, id)
    if (!isCurrentLoadDetail()) return
    realDetailDto.value = detail
    const mapped = omsInboundDetailToOrder(detail, {
      warehouseCode: order.warehouseCode,
      customerCodeById: new Map([[detail.order.customerId, customerCode.value]]),
      skuByProductId: skuByProductId.value,
    })
    const marks = sessionMarks.value.get(order.code)
    mapped.boxMark = marks?.boxMark ?? order.boxMark
    Object.assign(order, mapped)
    realApiStatus.value.set(order.code, detail.order.status)
    detailError.value = ''
  } catch (error) {
    if (!isCurrentLoadDetail()) return
    detailError.value = `详情回读失败：${errText(error)}`
  }
}

/** 状态 + 详情双回读（「刷新状态」）：状态端点与行级详情各回读一次，以服务端为准 */
async function refreshSelected() {
  const isCurrentRefreshSelected = refreshSelectedSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!selected.value) return
  const order = selected.value
  const id = realIds.value.get(order.code)
  if (id === undefined) return
  try {
    const apiStatus = await getOmsInboundOrderStatus(getApiClient(), account.value, id)
    if (!isCurrentRefreshSelected()) return
    realApiStatus.value.set(order.code, apiStatus)
    order.status = INBOUND_STATUS_FROM_API[apiStatus] ?? apiStatus.toLowerCase()
    detailError.value = ''
  } catch (error) {
    if (!isCurrentRefreshSelected()) return
    detailError.value = `状态回读失败：${errText(error)}`
    return
  }
  await loadDetail(order)
  if (!isCurrentRefreshSelected()) return
}

onMounted(() => {
  if (!realMode || !canAccess.value) return
  // 先装业务仓库目录（列表行仓库代码/筛选参数同源），再拉首页列表
  void (async () => {
    await loadBusinessWarehouses()
    await loadRealList()
  })()
})

// --- 列表筛选与分页（双模式同语义：mock 本地集合执行、real 服务端分页执行） ------
const filterStatus = ref('')
const filterWarehouse = ref('')
const filterKeyword = ref('')
const filterCreatedRange = ref<[string, string] | null>(null)
const page = ref(1)
const pageSize = ref(10)

/** 筛选所选仓库代码 → 数值 ID（服务端 warehouseId 参数）；未解析出则不下发 */
const filterWarehouseId = computed(() => {
  if (!filterWarehouse.value) return undefined
  for (const [id, code] of warehouseCodeById.value) {
    if (code === filterWarehouse.value) return id
  }
  return undefined
})

const statusFilterOptions = computed(() => {
  if (realMode) {
    // real：选项值即后端 Status 枚举名（契约 status 参数口径），标签走后端标签表
    return Object.keys(INBOUND_STATUS_LABEL_FROM_API).map((api) => ({
      value: api,
      label: inboundStatusLabelFromApi(api),
    }))
  }
  return ['draft', 'submitted', 'receiving', 'received', 'putaway_in_progress', 'completed'].map(
    (code) => ({ value: code, label: statusLabel('inboundOrder', code) }),
  )
})
const warehouseFilterOptions = computed(() => {
  // real：与服务端筛选同源的业务仓库目录优先；未加载时回落会话仓库代码
  if (realMode && businessWarehouses.value.length > 0) {
    return businessWarehouses.value.map((w) => w.code)
  }
  return (session.result?.warehouses ?? []).map((w) => w.code)
})

const visibleOrders = computed(() => {
  const kw = filterKeyword.value.trim()
  const range = filterCreatedRange.value
  return myOrders.value.filter((o) => {
    if (filterStatus.value && o.status !== filterStatus.value) return false
    if (filterWarehouse.value && o.warehouseCode !== filterWarehouse.value) return false
    if (kw && !o.code.includes(kw) && !o.trackingNo.includes(kw)) return false
    if (range) {
      const day = o.createdAtIso.slice(0, 10)
      if (day < range[0] || day > range[1]) return false
    }
    return true
  })
})
const pagedOrders = computed(() =>
  visibleOrders.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value),
)
/** 表格数据：real 为服务端当前页（orders 即页内行），mock 为本地分页切片 */
const displayOrders = computed(() => (realMode ? orders.value : pagedOrders.value))
/** 分页总数：real 为服务端 total，mock 为本地过滤后条数 */
const listTotal = computed(() => (realMode ? realTotal.value : visibleOrders.value.length))
watch([filterStatus, filterWarehouse, filterKeyword, filterCreatedRange], () => {
  page.value = 1
})
if (realMode) {
  // 筛选/分页任一变化即服务端重查（筛选变化先经上方 watch 回到第 1 页，同批触发合并为一次）
  watch([page, pageSize, filterStatus, filterWarehouse, filterKeyword, filterCreatedRange], () => {
    void loadRealList()
  })
}

function resetFilters() {
  filterStatus.value = ''
  filterWarehouse.value = ''
  filterKeyword.value = ''
  filterCreatedRange.value = null
  page.value = 1
}

const selectedCode = ref('')
const selected = computed(() => myOrders.value.find((o) => o.code === selectedCode.value))
const selectedDiscrepancies = computed<DiscrepancyRecord[]>(() => {
  if (!selected.value) return []
  if (realMode) {
    // 差异行以行级详情回读为准（详情 DTO 与选中单对齐时才呈现，SKU 经行→产品目录解析）
    const detail = realDetailDto.value
    const id = realIds.value.get(selected.value.code)
    if (!detail || id === undefined || detail.order.id !== id) return []
    return inboundDiscrepanciesFromDetail(detail, {
      customerCode: customerCode.value,
      skuByProductId: skuByProductId.value,
    })
  }
  return discrepancies.value.filter((d) => d.inboundOrderCode === selectedCode.value)
})
/** 箱明细：仅 real 详情回读填充（mock 种子无箱明细数据，整段不呈现） */
const selectedBoxes = computed(() => selected.value?.boxes ?? [])

/**
 * real 差异确认可达性：以详情回读原文状态为准——仅 PENDING_CONFIRM 可确认
 * （少收 CONFIRMED 后仍在补收队列、页面状态同为待补收，但重复确认回 409，
 * 故按钮分流必须看服务端原文状态而非页面映射状态）。
 */
function realDiscrepancyAction(disc: DiscrepancyRecord): 'shortage' | 'overage' | null {
  const dto = realDetailDto.value?.discrepancies.find((d) => String(d.id) === disc.id)
  if (!dto || dto.status !== 'PENDING_CONFIRM') return null
  return dto.type === 'OVERAGE' ? 'overage' : 'shortage'
}
const selectedFee = computed(() =>
  !realMode && selected.value ? feeDocState(selected.value) : null,
)

/** 详情动作分流（real 模式，后端 InboundService 状态前置逐字对齐） */
const selectedApiStatus = computed(() =>
  selected.value ? (realApiStatus.value.get(selected.value.code) ?? '') : '',
)
const canSubmit = computed(
  () => realMode && (selectedApiStatus.value === 'DRAFT' || selectedApiStatus.value === 'REJECTED'),
)
const canCancel = computed(
  () =>
    realMode &&
    ['DRAFT', 'PENDING_REVIEW', 'REJECTED', 'SUBMITTED'].includes(selectedApiStatus.value),
)

async function onSelect(order: InboundOrderRecord | null) {
  selectedCode.value = order?.code ?? ''
  detailError.value = ''
  if (realMode && order) await loadDetail(order)
}

async function submitSelected() {
  if (!selected.value) return
  const id = realIds.value.get(selected.value.code)
  if (id === undefined) return
  try {
    const dto = await submitOmsInboundOrder(getApiClient(), account.value, id)
    applyRealDto(dto)
    detailError.value = ''
    ElMessage.success('预报已提交，待 OMP 审核')
  } catch (error) {
    detailError.value = `提交失败：${errText(error)}`
  }
}

async function cancelSelected() {
  if (!selected.value) return
  const id = realIds.value.get(selected.value.code)
  if (id === undefined) return
  try {
    const dto = await cancelOmsInboundOrder(getApiClient(), account.value, id)
    applyRealDto(dto)
    detailError.value = ''
    ElMessage.success('已申请取消：单据进入取消中，待 OMP 完成取消')
  } catch (error) {
    detailError.value = `取消失败：${errText(error)}`
  }
}

function confirmShortage(disc: DiscrepancyRecord) {
  if (realMode) {
    void confirmRealDiscrepancy(disc)
    return
  }
  const idx = discrepancies.value.findIndex((d) => d.id === disc.id)
  if (idx >= 0) discrepancies.value[idx] = confirmShortageByCustomer(disc)
  ElMessage.success('已确认少收结案：差异关闭，补收队列同步更新（WMS 侧可见）')
}

function confirmOverage(disc: DiscrepancyRecord) {
  if (realMode) {
    void confirmRealDiscrepancy(disc)
    return
  }
  const idx = discrepancies.value.findIndex((d) => d.id === disc.id)
  if (idx >= 0) discrepancies.value[idx] = confirmOverageByCustomer(disc)
  ElMessage.success('已确认超收结案：OVERAGE 差异记录关闭（WMS 侧可见）')
}

/**
 * real 差异确认：POST confirm 端点，回执实体原地替换详情 DTO 对应行——呈现
 * 状态随服务端跟随（少收 CONFIRMED 仍待补收、超收 CONFIRMED 关闭）；
 * 重复确认等失败原文（含 409）落详情错误区，不本地改状态。
 */
async function confirmRealDiscrepancy(disc: DiscrepancyRecord) {
  const detail = realDetailDto.value
  if (!detail) return
  const idx = detail.discrepancies.findIndex((d) => String(d.id) === disc.id)
  if (idx < 0) return
  try {
    const updated = await confirmOmsInboundDiscrepancy(
      getApiClient(),
      account.value,
      detail.discrepancies[idx]!.id,
    )
    detail.discrepancies[idx] = updated
    detailError.value = ''
    ElMessage.success(
      updated.type === 'OVERAGE'
        ? '已确认超收结案：OVERAGE 差异记录关闭（WMS 侧可见）'
        : '已确认少收：差异进入补收队列（WMS 侧可见），补收达预报量后自动关闭',
    )
  } catch (error) {
    detailError.value = `差异确认失败：${errText(error)}`
  }
}

// --- 新建预报 -----------------------------------------------------------------
const dialogVisible = ref(false)
const createError = ref('')
const realProducts = ref<SelectableProductDto[]>([])
const form = reactive({
  trackingNo: '',
  boxMark: '',
  expectedArrivalDate: '',
  sku: '',
  qty: 1,
  /** 装柜方式：'' = 未录入（提交 null）；real 模式 productId 经可选品目录解析 */
  loadingType: '' as '' | 'PALLETIZED' | 'FLOOR_LOADED',
  productId: null as number | null,
})

// 深挖二十六轮：新建入库预报弹窗脏守卫（snapshot 排除 visible/error/选项源 realProducts）
const {
  markClean: markInboundCreateClean,
  onClosed: onInboundCreateClosed,
  beforeClose: inboundCreateBeforeClose,
  saving: inboundCreateSaving,
  runSaving: runInboundCreateSaving,
  requestClose: requestCloseInboundCreate,
} = useDirtyFormDialog(() => (dialogVisible.value ? { ...form } : null), {
  leave: 'oms-inbound-create-dirty-leave-dialog',
  close: 'oms-inbound-create-dirty-close-dialog',
})

async function openCreate() {
  Object.assign(form, {
    trackingNo: '',
    boxMark: '',
    expectedArrivalDate: '',
    sku: '',
    qty: 1,
    loadingType: '' as '' | 'PALLETIZED' | 'FLOOR_LOADED',
    productId: null,
  })
  createError.value = ''
  dialogVisible.value = true
  markInboundCreateClean()
  if (realMode) {
    const { customerId, warehouseId } = apiContext.value
    if (customerId === undefined || warehouseId === undefined) {
      createError.value =
        '会话上下文缺失：会话装配无 customerId / warehouseId（请重新登录），无法加载可选产品'
      return
    }
    try {
      realProducts.value = await listSelectableProducts(getApiClient(), customerId, warehouseId)
    } catch (error) {
      createError.value = `可选产品加载失败：${errText(error)}`
    }
  }
}

// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitCreate() {
  await runInboundCreateSaving(async () => {
    await submitCreateInner()
  })
}
async function submitCreateInner() {
  createError.value = ''
  if (!form.trackingNo.trim()) return ElMessage.error('跟踪号必填')
  if (form.qty <= 0) return ElMessage.error('预报数量必须大于 0')
  if (realMode) {
    const { customerId, warehouseId } = apiContext.value
    if (customerId === undefined || warehouseId === undefined) {
      createError.value =
        '会话上下文缺失：会话装配无 customerId / warehouseId（请重新登录），无法建单'
      return
    }
    if (form.productId === null) {
      createError.value = '请选择产品（仅已审核产品可被入库单引用）'
      return
    }
    try {
      const dto = await createOmsInboundOrder(getApiClient(), account.value, {
        customerId,
        warehouseId,
        loadingType: form.loadingType === '' ? null : form.loadingType,
        trackingNo: form.trackingNo.trim(),
        // 预计到达服务端落库（OMS v1.0.32）；未填 = null 未申报，不伪造
        expectedArrivalDate: form.expectedArrivalDate || null,
        lines: [{ productId: form.productId, forecastQty: form.qty }],
      })
      const product = realProducts.value.find((p) => p.productId === form.productId)
      // 深挖三十轮：箱唛 real 未接通（建单契约无此字段），输入已禁用，
      // 不再会话保留冒充服务端事实
      applyRealDto(dto, [
        { sku: product?.sku ?? '', forecastQty: form.qty, receivedQty: 0, putawayQty: 0 },
      ])
      markInboundCreateClean()
      dialogVisible.value = false
      ElMessage.success('入库预报已建（草稿），请在详情中提交预报')
      // 回第 1 页以服务端分页真源刷新列表（新单 id 降序居首；筛选命中与否以服务端为准）
      page.value = 1
      await loadRealList()
    } catch (error) {
      createError.value = `建单失败：${errText(error)}`
    }
    return
  }
  if (!form.sku) return ElMessage.error('请选择产品（仅已审核产品可被入库单引用）')
  orders.value.unshift({
    code: `IB${Date.now().toString().slice(-10)}`,
    customerCode: customerCode.value,
    warehouseCode: session.result?.warehouses[0]?.code ?? 'MUSEZIYING',
    trackingNo: form.trackingNo.trim(),
    boxMark: form.boxMark,
    expectedArrivalDate: form.expectedArrivalDate,
    status: 'submitted',
    lines: [{ sku: form.sku, forecastQty: form.qty, receivedQty: 0, putawayQty: 0 }],
    createdAtIso: new Date().toISOString(),
    preCharge: false,
    loadingType: form.loadingType === '' ? null : form.loadingType,
  })
  markInboundCreateClean()
  dialogVisible.value = false
  ElMessage.success('入库预报已提交，等待仓库收货')
}
</script>

<template>
  <div>
    <h2 class="page-title">入库预报</h2>
    <!-- 无菜单节点直链处置（D-48-01）：整页收起 + 无权限提示（仿 AccountsView 管理面先例），
         列表/新建入口/下单表单均不渲染；授权边界仍在服务端 -->
    <template v-if="!canAccess">
      <el-alert
        type="warning"
        show-icon
        :closable="false"
        data-testid="oms-inbound-forbidden"
        title="当前账号角色无「入库预报」权限：本页不可见（菜单未装配，直链同样收口）。"
      />
      <p class="note">
        如需入库预报，请联系本客户管理员账号为当前角色开通「仓储服务 / 入库预报」权限。
      </p>
    </template>
    <template v-else>
      <el-button type="primary" data-testid="oms-inbound-create" @click="openCreate"
        >新建入库预报</el-button
      >
      <el-button
        data-testid="oms-inbound-exception-parcels-entry"
        @click="router.push('/service/exception-parcels')"
        >异常件（只读）</el-button
      >
      <el-alert
        v-if="listError || directoryError"
        class="scope-note"
        type="error"
        :closable="false"
        :title="[listError, directoryError].filter(Boolean).join('；')"
        data-testid="oms-inbound-list-error"
      />
      <div class="filters">
        <el-select
          v-model="filterStatus"
          clearable
          placeholder="全部状态"
          class="filter-item"
          data-testid="oms-inbound-filter-status"
        >
          <el-option
            v-for="option in statusFilterOptions"
            :key="option.value"
            :label="option.label"
            :value="option.value"
          />
        </el-select>
        <el-select
          v-model="filterWarehouse"
          clearable
          placeholder="全部仓库"
          class="filter-item"
          data-testid="oms-inbound-filter-warehouse"
        >
          <el-option
            v-for="code in warehouseFilterOptions"
            :key="code"
            :label="code"
            :value="code"
          />
        </el-select>
        <el-input
          v-model="filterKeyword"
          clearable
          placeholder="入库单号 / 跟踪号"
          class="filter-item filter-keyword"
          data-testid="oms-inbound-filter-keyword"
        />
        <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
        <div data-testid="oms-inbound-filter-created-range">
          <el-date-picker
            v-model="filterCreatedRange"
            type="daterange"
            value-format="YYYY-MM-DD"
            range-separator="至"
            start-placeholder="创建起"
            end-placeholder="创建止"
          />
        </div>
        <el-button data-testid="oms-inbound-filter-reset" @click="resetFilters">重置</el-button>
      </div>
      <el-table
        :data="displayOrders"
        border
        class="tbl"
        data-testid="oms-inbound-table"
        highlight-current-row
        @current-change="onSelect"
      >
        <el-table-column prop="code" label="入库单号" width="150" />
        <el-table-column prop="trackingNo" label="跟踪号" min-width="160" />
        <el-table-column label="箱唛" width="130">
          <template #default="{ row }">{{ row.boxMark || '—' }}</template>
        </el-table-column>
        <el-table-column label="预计到达" width="110">
          <template #default="{ row }">{{ row.expectedArrivalDate || '—' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="140">
          <template #default="{ row }">{{ statusText(row) }}</template>
        </el-table-column>
        <el-table-column label="在途量" width="90">
          <template #default="{ row }">{{ realMode ? '—' : orderInTransitQty(row) }}</template>
        </el-table-column>
      </el-table>
      <el-pagination
        v-model:current-page="page"
        v-model:page-size="pageSize"
        class="pager"
        layout="total, sizes, prev, pager, next"
        :page-sizes="[10, 20, 50]"
        :total="listTotal"
        data-testid="oms-inbound-pagination"
      />

      <div v-if="selected" class="detail">
        <h3 class="section-title">入库单详情 · {{ selected.code }}</h3>
        <p class="note">
          装柜方式：<span data-testid="oms-inbound-detail-loading-type">{{
            loadingTypeLabel(selected.loadingType)
          }}</span
          >（未录入时整柜卸货费条件不命中）
        </p>
        <div v-if="realMode" class="actions">
          <el-button
            size="small"
            data-testid="oms-inbound-detail-status-refresh"
            @click="refreshSelected"
            >刷新状态</el-button
          >
          <el-button
            v-if="canSubmit"
            size="small"
            type="primary"
            data-testid="oms-inbound-detail-submit"
            @click="submitSelected"
            >提交预报</el-button
          >
          <el-button
            v-if="canCancel"
            size="small"
            type="danger"
            data-testid="oms-inbound-detail-cancel"
            @click="cancelSelected"
            >取消预报</el-button
          >
          <span class="note"
            >状态以服务端回读为准；提交后待 OMP 审核，取消为两段式（取消中 → OMP
            完成取消）；修改预报无服务端端点，如需变更请取消后重建</span
          >
        </div>
        <el-alert
          v-if="detailError"
          class="scope-note"
          type="error"
          :closable="false"
          :title="detailError"
          data-testid="oms-inbound-detail-error"
        />
        <el-table :data="selected.lines" border data-testid="oms-inbound-detail-table">
          <el-table-column prop="sku" label="SKU" min-width="200" />
          <el-table-column prop="forecastQty" label="预报" width="90" />
          <el-table-column prop="receivedQty" label="实收" width="90" />
          <el-table-column prop="putawayQty" label="已上架" width="90" />
        </el-table>
        <div v-if="selectedBoxes.length" class="boxes">
          <h4 class="section-title">箱明细（分箱收货：一箱一行，每箱一张独立上架单）</h4>
          <el-table :data="selectedBoxes" border data-testid="oms-inbound-detail-boxes-table">
            <el-table-column prop="boxMarkNo" label="箱唛号" min-width="160" />
            <el-table-column label="箱条码" min-width="160">
              <template #default="{ row }">{{ row.boxBarcode || '—' }}</template>
            </el-table-column>
            <el-table-column prop="sku" label="SKU" min-width="160" />
            <el-table-column prop="qty" label="箱内件数" width="90" />
            <el-table-column label="形态" width="90">
              <template #default="{ row }">{{ row.asBox ? '整箱上架' : '散件' }}</template>
            </el-table-column>
            <el-table-column label="上架单" width="110">
              <template #default="{ row }">{{ row.putawayOrderId ?? '—' }}</template>
            </el-table-column>
          </el-table>
        </div>
        <el-alert
          v-if="selectedFee"
          class="fee-note"
          type="info"
          :closable="false"
          :title="selectedFee.note"
        />
        <p v-if="realMode" class="fee-note">
          费用单生成状态以账单面回读为准：
          <el-button
            size="small"
            data-testid="oms-inbound-detail-fee-bills-link"
            @click="router.push('/account/bills')"
            >去账单查看费用单</el-button
          >
        </p>
        <div v-if="selectedDiscrepancies.length" class="disc">
          <h4 class="section-title">
            差异记录与队列（少收差异与补收队列 / 超收确认，与 WMS 同源双端可见）
          </h4>
          <el-table
            :data="selectedDiscrepancies"
            border
            data-testid="oms-inbound-discrepancy-table"
          >
            <el-table-column prop="id" label="差异编号" width="180" />
            <el-table-column label="SKU" min-width="180">
              <template #default="{ row }">{{ row.sku || '—' }}</template>
            </el-table-column>
            <el-table-column label="类型" width="80">
              <template #default="{ row }">{{ row.kind === 'overage' ? '超收' : '少收' }}</template>
            </el-table-column>
            <el-table-column prop="forecastQty" label="预报" width="80" />
            <el-table-column prop="receivedQty" label="实收" width="80" />
            <el-table-column prop="diffQty" label="差异量" width="90" />
            <el-table-column label="状态" width="170">
              <template #default="{ row }">
                {{
                  row.status === 'pending_topup'
                    ? '待补收（队列中）'
                    : row.status === 'overage_pending'
                      ? '超收待确认（队列中）'
                      : row.status === 'closed_topup'
                        ? '已关闭（补收完成）'
                        : '已关闭（客户确认）'
                }}
                <span v-if="row.closeReason" class="note">{{ row.closeReason }}</span>
              </template>
            </el-table-column>
            <el-table-column label="客户确认" width="130">
              <template #default="{ row }">
                <el-button
                  v-if="!realMode && row.status === 'pending_topup'"
                  size="small"
                  type="primary"
                  :data-testid="`oms-inbound-row-confirm-shortage-${row.id}`"
                  @click="confirmShortage(row)"
                >
                  确认少收结案
                </el-button>
                <el-button
                  v-if="!realMode && row.status === 'overage_pending'"
                  size="small"
                  type="primary"
                  :data-testid="`oms-inbound-row-confirm-overage-${row.id}`"
                  @click="confirmOverage(row)"
                >
                  确认超收结案
                </el-button>
                <el-button
                  v-if="realMode && realDiscrepancyAction(row) === 'shortage'"
                  size="small"
                  type="primary"
                  :data-testid="`oms-inbound-row-confirm-shortage-${row.id}`"
                  @click="confirmShortage(row)"
                >
                  确认少收
                </el-button>
                <el-button
                  v-if="realMode && realDiscrepancyAction(row) === 'overage'"
                  size="small"
                  type="primary"
                  :data-testid="`oms-inbound-row-confirm-overage-${row.id}`"
                  @click="confirmOverage(row)"
                >
                  确认超收
                </el-button>
              </template>
            </el-table-column>
          </el-table>
          <p class="note">少收按实收计费；补收达预报量后差异自动关闭（TOPUP_RECEIVED）。</p>
        </div>
      </div>

      <el-dialog
        v-model="dialogVisible"
        title="新建入库预报（常规入库）"
        width="520px"
        data-testid="oms-inbound-dialog"
        :before-close="inboundCreateBeforeClose"
        @closed="onInboundCreateClosed"
      >
        <el-form :model="form" label-width="100px">
          <el-form-item label="跟踪号"
            ><el-input v-model="form.trackingNo" data-testid="oms-inbound-tracking-input"
          /></el-form-item>
          <el-form-item label="箱唛">
            <el-input
              v-model="form.boxMark"
              :disabled="realMode"
              data-testid="oms-inbound-box-mark-input"
            />
            <span v-if="realMode" class="note" data-testid="oms-inbound-box-mark-real-note">
              箱唛未接通服务端（建单契约无此字段），真实模式不录入、不保存
            </span>
          </el-form-item>
          <el-form-item label="预计到达">
            <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
            <div data-testid="oms-inbound-expected-arrival-picker">
              <el-date-picker
                v-model="form.expectedArrivalDate"
                type="date"
                value-format="YYYY-MM-DD"
              />
            </div>
          </el-form-item>
          <el-form-item label="产品">
            <el-select
              v-if="realMode"
              v-model="form.productId"
              placeholder="仅已审核产品"
              data-testid="oms-inbound-product-select"
            >
              <el-option
                v-for="p in realProducts"
                :key="p.productId"
                :label="p.sku"
                :value="p.productId"
              />
            </el-select>
            <el-select
              v-else
              v-model="form.sku"
              placeholder="仅已审核产品"
              data-testid="oms-inbound-product-select"
            >
              <el-option
                v-for="p in selectableProducts"
                :key="p.id"
                :label="`${p.sku}（${p.name}）`"
                :value="p.sku"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="预报数量"
            ><el-input-number v-model="form.qty" :min="1" data-testid="oms-inbound-qty-input"
          /></el-form-item>
          <el-form-item label="装柜方式">
            <el-select
              v-model="form.loadingType"
              clearable
              placeholder="未录入（可不选）"
              data-testid="oms-inbound-loading-type-select"
            >
              <el-option
                v-for="option in LOADING_TYPE_OPTIONS"
                :key="option.value"
                :label="option.label"
                :value="option.value"
              />
            </el-select>
            <span class="note">整柜到仓时录入；未录入不影响其余计费条件</span>
          </el-form-item>
        </el-form>
        <el-alert
          v-if="createError"
          :title="createError"
          type="error"
          show-icon
          data-testid="oms-inbound-create-error"
          @close="createError = ''"
        />
        <template #footer>
          <el-button
            data-testid="oms-inbound-dialog-cancel"
            @click="requestCloseInboundCreate(() => (dialogVisible = false))"
            >取消</el-button
          >
          <el-button
            type="primary"
            data-testid="oms-inbound-dialog-confirm"
            :loading="inboundCreateSaving"
            :disabled="inboundCreateSaving"
            @click="submitCreate"
            >提交预报</el-button
          >
        </template>
      </el-dialog>
    </template>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.section-title {
  font-size: 15px;
  margin: 18px 0 10px;
}
.tbl {
  margin-top: 14px;
}
.filters {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
  margin-top: 14px;
}
.filter-item {
  width: 180px;
}
.filter-keyword {
  width: 220px;
}
.pager {
  margin-top: 12px;
}
.scope-note {
  margin-top: 12px;
}
.actions {
  display: flex;
  gap: 8px;
  align-items: center;
  margin: 10px 0;
}
.detail {
  margin-top: 8px;
}
.fee-note {
  margin-top: 14px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-left: 8px;
}

/* ui/redesign 全页收敛（2026-12-31，按 Kite 设计+设计语言，只改样式）：
   页标题深蓝加粗、次级文字统一、工具栏/筛选行距、错误与空状态呈现、
   表格数字等宽；全局元素层见 styles/tokens.css。 */
.page-title{color:var(--fs-navy-900);font-weight:800;letter-spacing:.01em}
.section-title,.guide-title,.expand-title,.cat-title{color:var(--fs-navy-900);font-weight:700}
.note,.hint,.muted,.form-note,.field-note,.formula-note,.scope-note,.fee-note,.page-note{color:var(--fs-text-secondary)}
.toolbar,.filter-row,.filter-form,.page-head{row-gap:8px}
.load-error,.dialog-error,.list-error,.submit-error,.dialog-alert,.page-alert,.warning,.notice{border-radius:var(--fs-radius-panel)}
.stat-card,.dashboard-card,.result-panel,.guide-panel,.destroy-panel{border-radius:var(--fs-radius-card)}
.tbl,.detail{font-variant-numeric:tabular-nums}
.pager{margin-top:14px}
.tag-gap{margin-left:6px}

/* OMS 客户自助：费用/余额数字等宽、时间线与状态呈现 */
.tl-step{font-weight:600;color:var(--fs-navy-900)}
.tl-arrow{color:var(--fs-navy-300)}
.anomaly-text{color:var(--fs-exception);font-weight:700}
.secret{font-variant-numeric:tabular-nums;word-break:break-all}
.codes{font-variant-numeric:tabular-nums}
.full-width{width:100%}
</style>
