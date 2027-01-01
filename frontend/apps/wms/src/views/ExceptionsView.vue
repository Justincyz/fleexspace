<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  approveExceptionParcelDestruction,
  approveWmsExceptionParcelDestruction,
  buildExceptionQueue,
  confirmExceptionParcelDisposition,
  confirmWmsExceptionParcelDisposition,
  convertExceptionParcelToClaim,
  convertWmsExceptionParcelToClaim,
  customerCodeDirectory,
  exceptionDetailToRecord,
  exceptionQueueItemFromDto,
  exceptionQueueRowActions,
  formatDateTimeInTimeZone,
  getApiClient,
  getWmsExceptionParcelDetail,
  isRealApiMode,
  listDispositionStates,
  listLocations,
  listWmsCustomers,
  listWmsExceptionParcels,
  listWmsLocations,
  listWmsProducts,
  locationCodeDirectory,
  MOCK_CLAIMS,
  MOCK_CUSTOMERS,
  MOCK_DISCREPANCIES,
  MOCK_DISPOSITION_STATES,
  MOCK_EXCEPTION_PARCELS,
  MOCK_PRODUCTS,
  moveExceptionParcelToAbnormalZone,
  moveWmsExceptionParcelToAbnormalZone,
  productSkuDirectory,
  registerExceptionParcel,
  registerWmsExceptionParcel,
  rejectExceptionParcelDestruction,
  rejectWmsExceptionParcelDestruction,
  requestExceptionParcelDestruction,
  requestWmsExceptionParcelDestruction,
  validateExceptionParcelInput,
  type ClaimRecord,
  type CustomerDto,
  type DiscrepancyRecord,
  type DispositionStateDto,
  type ExceptionParcelRecord,
  type ExceptionQueueRow,
  type ExceptionQueueStatusFilter,
  type ExceptionQueueType,
  type LocationDirectoryEntryDto,
  type ProductDirectoryEntryDto,
  pageErrorText,
} from '@fleex/shared'
import { useDirtyFormDialog, useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadQueueSeq = useRequestSeq()
const openDetailSeq = useRequestSeq()
const refreshDetailIfOpenSeq = useRequestSeq()
const refreshQueueAfterWriteSeq = useRequestSeq()

/**
 * WMS 异常件处理（规格 §10.1 / §3.3 出库组；后端 WMS 异常件包 backend/README §25，
 * 契约 WMS v1.0.7；处置数据驱动化 v1.0.17 / backend §56）：队列三来源汇集——
 * 现场登记异常件（可处置）/ 待认领与到期认领单 / 待确认收货差异（后两类只读
 * 汇集，处置走各自既有页面：认领 → 到仓扫描、差异 → 收货）。现场件处理闭环：
 * 登记（落点必填）→ 移入异常区 / 转认领 / 确认处置（选项按处置状态配置集
 * EXCEPTION_PARCEL 面启用态动态渲染，不再写死枚举；去向 destinationRequired
 * 的状态必填、非必填可选填且填了留痕；DISPOSE 动作状态选中即明示将走销毁
 * 三段链、提交后 400 原文落弹窗错误区）→ 销毁（前端二次确认弹层 → 待审批 →
 * 审批/驳回）。关闭去向回读按配置集 code → name 解析呈现，去向留痕
 * dispositionDestination 在详情抽屉单列呈现。
 * 非法状态动作的后端 400 文案（ILLEGAL_STATE_TRANSITION 等）原文落页内错误区。
 * real 模式数据源为异常件端点组；mock 模式为 shared 本地口径（规则同源）。
 * 目录端点接线包（2026-12-08，契约 WMS v1.0.12，后端 §35）：队列行 SKU 与
 * 详情落点 / 次品入账库位改经产品目录（GET /api/wms/products）与库位目录
 * （GET /api/wms/locations，含系统虚拟库位 Virtual_Location）回填呈现，
 * 登记 / 处置弹窗的 real 模式数值 ID 输入改目录下拉（与 mock 分支同 testid）。
 */
const router = useRouter()
const realMode = isRealApiMode()
/**
 * 当前仓数字 ID（仓库上下文统一包，§48 换标页同口径推广）：会话装配下发的
 * WarehouseOption.id 为真源，装配缺失时回落会话上下文（既有壳层口径），
 * 皆无则 undefined（real 落既有「会话上下文缺失」错误区、不回落本地表）；
 * 壳层切仓即以新仓 ID 重载队列。mock 语义不变。
 */
const currentWarehouseId = computed<number | undefined>(() => sessionContext().warehouseId)
const operator = session.result?.profile.displayName ?? '仓库操作员A'
const warehouseTz =
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode)?.timeZone ?? 'UTC'

// ---------------------------------------------------------------------------
// 队列数据（real：端点拉取；mock：本地三来源汇集）
// ---------------------------------------------------------------------------

const mockParcels = ref<ExceptionParcelRecord[]>(
  MOCK_EXCEPTION_PARCELS.map((p) => ({ ...p, actions: p.actions.map((a) => ({ ...a })) })),
)
const mockClaims = ref<ClaimRecord[]>(MOCK_CLAIMS.map((c) => ({ ...c })))
const mockDiscrepancies = ref<DiscrepancyRecord[]>(MOCK_DISCREPANCIES.map((d) => ({ ...d })))

const realRows = ref<ExceptionQueueRow[]>([])
/**
 * 处置状态配置集（处置数据驱动化 v1.0.17）：确认处置选项与关闭去向解析的
 * 数据源——real 随队列一并拉全集；mock 用本地种子（含异常件面四内置态）。
 */
const dispStates = ref<DispositionStateDto[]>(
  realMode ? [] : MOCK_DISPOSITION_STATES.map((s) => ({ ...s })),
)
/** 确认处置可选项 = EXCEPTION_PARCEL 面启用态（配置页停用即在此消失） */
const exceptionDispositionOptions = computed(() =>
  dispStates.value.filter((s) => s.scope === 'EXCEPTION_PARCEL' && s.enabled),
)
/** 关闭去向呈现：配置集 code → 状态名；未命中（状态已删/外来代码）回落代码原文 */
function dispositionLabel(code: string | null): string {
  if (!code) return '—'
  const state = dispStates.value.find((s) => s.code === code)
  return state ? `${state.name}（${state.code}）` : code
}
/**
 * 深挖二十二轮：处置状态集与登记目录（客户/产品/库位）加载失败独立收集、
 * 明示原文，不再吞成空集冒充「未启用 / 请选落点」；刷新失败保留旧目录。
 */
const dispositionStatesError = ref('')
const registerDirectoryErrors = ref<Record<string, string>>({})
const registerDirectoryError = computed(() =>
  Object.values(registerDirectoryErrors.value).join('；'),
)
const customerDirectory = ref<Map<number, string>>(new Map())
/** real 模式目录（队列 / 详情回填与登记、处置弹窗下拉共用） */
const customerOptions = ref<CustomerDto[]>([])
const productEntries = ref<ProductDirectoryEntryDto[]>([])
const locationEntries = ref<LocationDirectoryEntryDto[]>([])
const skuDirectory = ref<Map<number, string>>(new Map())
const locationDirectory = ref<Map<number, string>>(new Map())
/** 登记弹窗可选库位（启用中；含系统虚拟库位——异常落点可为 Virtual_Location） */
const realLocationOptions = computed(() => locationEntries.value.filter((l) => l.enabled))
/** 处置弹窗次品入账库位（次品区库位） */
const realDefectiveLocationOptions = computed(() =>
  locationEntries.value.filter((l) => l.enabled && l.zoneType === 'DEFECTIVE'),
)

const typeFilter = ref<ExceptionQueueType | ''>('')
const statusFilter = ref<ExceptionQueueStatusFilter>('OPEN')
const TYPE_OPTIONS: { value: ExceptionQueueType; label: string }[] = [
  { value: 'DAMAGED', label: '破损' },
  { value: 'SHORTAGE', label: '缺货' },
  { value: 'OVERAGE', label: '超收' },
  { value: 'UNCLAIMED', label: '待认领' },
  { value: 'EXPIRED_UNCLAIMED', label: '到期未认领' },
]
const STATUS_OPTIONS: { value: ExceptionQueueStatusFilter; label: string }[] = [
  { value: 'OPEN', label: '未出清' },
  { value: 'CLOSED', label: '已出清' },
  { value: 'ALL', label: '全部' },
]

const rows = computed<ExceptionQueueRow[]>(() =>
  realMode
    ? realRows.value
    : buildExceptionQueue({
        parcels: mockParcels.value,
        claims: mockClaims.value,
        discrepancies: mockDiscrepancies.value,
        warehouseCode: session.currentWarehouseCode,
        nowIso: new Date().toISOString(),
        warehouseTimeZone: warehouseTz,
        type: typeFilter.value,
        status: statusFilter.value,
      }),
)

const pageError = ref('')
function showError(prefix: string, error: unknown) {
  const text = pageErrorText(error)
  pageError.value = `${prefix}：${text}`
}

async function loadQueue() {
  const isCurrentLoadQueue = loadQueueSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const warehouseId = currentWarehouseId.value
  if (warehouseId === undefined) {
    pageError.value =
      '会话上下文缺失：会话装配无当前仓 warehouseId（请重新登录），无法加载异常件队列'
    return
  }
  const client = getApiClient()
  // 主队列与各目录独立 catch：一处失败不丢其余数据，目录失败收集后落各自错误区
  const dirErrors: Record<string, string> = {}
  let mainError: unknown = null
  const [dtos, customers, products, locations, states] = await Promise.all([
    listWmsExceptionParcels(client, warehouseId, {
      type: typeFilter.value || undefined,
      status: statusFilter.value,
    }).catch((error: unknown) => {
      mainError = error
      return null
    }),
    listWmsCustomers(client).catch((error: unknown) => {
      dirErrors.customers = `客户目录加载失败：${pageErrorText(error)}`
      return null
    }),
    listWmsProducts(client, warehouseId).catch((error: unknown) => {
      dirErrors.products = `产品目录加载失败：${pageErrorText(error)}`
      return null
    }),
    listWmsLocations(client, warehouseId).catch((error: unknown) => {
      dirErrors.locations = `库位目录加载失败：${pageErrorText(error)}`
      return null
    }),
    listDispositionStates(client).catch((error: unknown) => {
      dirErrors.states = `处置状态集目录加载失败：${pageErrorText(error)}`
      return null
    }),
  ])
  if (!isCurrentLoadQueue()) return
  // 目录成功才替换、失败保留旧目录；错误落区（处置弹窗 / 登记弹窗）
  if (states) {
    dispStates.value = states
    dispositionStatesError.value = ''
  } else if (dirErrors.states) {
    dispositionStatesError.value = dirErrors.states
  }
  registerDirectoryErrors.value = {
    ...(dirErrors.customers ? { customers: dirErrors.customers } : {}),
    ...(dirErrors.products ? { products: dirErrors.products } : {}),
    ...(dirErrors.locations ? { locations: dirErrors.locations } : {}),
  }
  if (customers) {
    customerDirectory.value = customerCodeDirectory(customers)
    customerOptions.value = customers
  }
  if (products) {
    productEntries.value = products
    skuDirectory.value = productSkuDirectory(products)
  }
  if (locations) {
    locationEntries.value = locations
    locationDirectory.value = locationCodeDirectory(locations)
  }
  if (dtos) {
    realRows.value = dtos.map((dto) =>
      exceptionQueueItemFromDto(dto, {
        warehouseCode: session.currentWarehouseCode,
        customerCodeById: customerDirectory.value,
        skuByProductId: skuDirectory.value,
      }),
    )
    pageError.value = ''
  } else if (mainError) {
    showError('异常件队列加载失败', mainError)
  }
}

onMounted(() => {
  if (realMode) void loadQueue()
})

/** 壳层切仓 → 以新仓装配 ID 重载队列（real；mock 队列由计算属性随仓呈现，语义不变） */
watch(
  () => session.currentWarehouseCode,
  () => {
    if (realMode) void loadQueue()
  },
)

function onFilterChange() {
  if (realMode) void loadQueue()
}

// ---------------------------------------------------------------------------
// 呈现口径（标签映射；状态原文不硬套，未登记值回落原文）
// ---------------------------------------------------------------------------

const TYPE_LABELS: Record<string, string> = {
  DAMAGED: '破损',
  SHORTAGE: '缺货',
  OVERAGE: '超收',
  UNCLAIMED: '待认领',
  EXPIRED_UNCLAIMED: '到期未认领',
}
const SOURCE_LABELS: Record<string, string> = {
  SITE_PARCEL: '现场异常件',
  CLAIM_ORDER: '认领单',
  INBOUND_DISCREPANCY: '入库差异',
}
const QUEUE_LABELS: Record<string, string> = {
  WMS_EXCEPTION: '现场异常件队列',
  CLAIM: '认领队列',
  DISCREPANCY_CONFIRM: '差异确认队列',
}
const STATUS_LABELS: Record<string, string> = {
  PENDING: '待处理',
  DESTRUCTION_PENDING: '销毁待审批',
  CLOSED: '已关闭',
  PENDING_CLAIM: '待认领',
  EXPIRED: '已到期',
  CLAIMED: '已认领',
  CONVERTED: '已转单',
  PENDING_CONFIRM: '待确认',
  CONFIRMED: '已确认',
  TOPUP_RECEIVED: '补收完成',
}

const ACTION_LABELS: Record<string, string> = {
  REGISTER: '登记',
  MOVE_TO_ABNORMAL_ZONE: '移入异常区',
  CONVERT_TO_CLAIM: '转认领',
  CONFIRM_DISPOSITION: '确认处置',
  REQUEST_DESTRUCTION: '申请销毁',
  APPROVE_DESTRUCTION: '销毁审批通过',
  REJECT_DESTRUCTION: '销毁审批驳回',
}
const fmtTime = (iso: string) => (iso ? formatDateTimeInTimeZone(iso, warehouseTz) : '—')
const actionsOf = (row: ExceptionQueueRow) => exceptionQueueRowActions(row)

// ---------------------------------------------------------------------------
// 登记（类型/数量/落点必填，校验口径对齐后端 RegisterRequest）
// ---------------------------------------------------------------------------

const warehouseLocations = computed(() =>
  listLocations(session.currentWarehouseCode).filter((l) => l.enabled),
)
const defectiveLocations = computed(() =>
  warehouseLocations.value.filter((l) => l.zoneCode === 'MUSEAQ02'),
)
const registerDialog = reactive({
  visible: false,
  type: 'DAMAGED',
  qty: 1,
  locationCode: '',
  locationId: undefined as number | undefined,
  trackingNo: '',
  customerCode: '' as string,
  customerId: undefined as number | undefined,
  sku: '' as string,
  productId: undefined as number | undefined,
  sourceDocNo: '',
  remark: '',
  error: '',
})

/** 登记弹窗错误区合成：提交错误 + 目录加载失败（目录失败不被打开弹窗清掉） */
const registerErrorText = computed(() => {
  if (!registerDialog.error) return registerDirectoryError.value
  if (!registerDirectoryError.value || registerDialog.error.includes(registerDirectoryError.value))
    return registerDialog.error
  return `${registerDialog.error}；${registerDirectoryError.value}`
})

// 深挖二十六轮：登记异常件弹窗脏守卫（visible/error 不入快照）
const {
  markClean: markRegisterClean,
  onClosed: onRegisterClosed,
  beforeClose: registerBeforeClose,
  saving: registerSaving,
  runSaving: runRegisterSaving,
  requestClose: requestCloseRegister,
} = useDirtyFormDialog(
  () =>
    registerDialog.visible
      ? {
          type: registerDialog.type,
          qty: registerDialog.qty,
          locationCode: registerDialog.locationCode,
          locationId: registerDialog.locationId,
          trackingNo: registerDialog.trackingNo,
          customerCode: registerDialog.customerCode,
          customerId: registerDialog.customerId,
          sku: registerDialog.sku,
          productId: registerDialog.productId,
          sourceDocNo: registerDialog.sourceDocNo,
          remark: registerDialog.remark,
        }
      : null,
  {
    leave: 'wms-exceptions-register-dirty-leave-dialog',
    close: 'wms-exceptions-register-dirty-close-dialog',
  },
)

function openRegister() {
  registerDialog.type = 'DAMAGED'
  registerDialog.qty = 1
  registerDialog.locationCode = ''
  registerDialog.locationId = undefined
  registerDialog.trackingNo = ''
  registerDialog.customerCode = ''
  registerDialog.customerId = undefined
  registerDialog.sku = ''
  registerDialog.productId = undefined
  registerDialog.sourceDocNo = ''
  registerDialog.remark = ''
  registerDialog.error = ''
  registerDialog.visible = true
  markRegisterClean()
}

// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitRegister() {
  await runRegisterSaving(async () => {
    await submitRegisterInner()
  })
}
async function submitRegisterInner() {
  // 落点库位必填：库位目录失败且未选落点时报根因拦截，不冒充「请选落点」、不发请求
  if (
    realMode &&
    registerDirectoryErrors.value.locations &&
    registerDialog.locationId === undefined
  ) {
    registerDialog.error = `${registerDirectoryErrors.value.locations}；落点库位必填，库位目录恢复后请重新选择落点再登记`
    return
  }
  const errors = validateExceptionParcelInput({
    type: registerDialog.type,
    locationCode: realMode
      ? registerDialog.locationId === undefined
        ? ''
        : String(registerDialog.locationId)
      : registerDialog.locationCode,
    qty: registerDialog.qty,
  })
  if (errors.length) {
    registerDialog.error = errors.join('；')
    return
  }
  registerDialog.error = ''
  if (realMode) {
    const warehouseId = currentWarehouseId.value
    if (warehouseId === undefined) {
      registerDialog.error = '会话上下文缺失：会话装配无当前仓 warehouseId（请重新登录）'
      return
    }
    try {
      const created = await registerWmsExceptionParcel(getApiClient(), {
        warehouseId,
        type: registerDialog.type,
        trackingNo: registerDialog.trackingNo.trim() || null,
        customerId: registerDialog.customerId ?? null,
        productId: registerDialog.productId ?? null,
        qty: registerDialog.qty,
        locationId: registerDialog.locationId!,
        sourceDocNo: registerDialog.sourceDocNo.trim() || null,
        remark: registerDialog.remark.trim() || null,
      })
      markRegisterClean()
      registerDialog.visible = false
      ElMessage.success(`异常件已登记：${created.docNo}（落点必填，登记即入队并留痕）`)
      await refreshQueueAfterWrite()
    } catch (error) {
      const text = pageErrorText(error)
      registerDialog.error = `登记失败：${text}`
    }
    return
  }
  const seq = mockParcels.value.length + 1
  const res = registerExceptionParcel(
    {
      type: registerDialog.type,
      locationCode: registerDialog.locationCode,
      qty: registerDialog.qty,
      trackingNo: registerDialog.trackingNo,
      customerCode: registerDialog.customerCode || null,
      sku: registerDialog.sku || null,
      sourceDocNo: registerDialog.sourceDocNo,
      remark: registerDialog.remark,
    },
    {
      docNo: `EX261207${String(seq).padStart(4, '0')}`,
      id: `mock-ex-${Date.now()}`,
      warehouseCode: session.currentWarehouseCode,
      operator,
      atIso: new Date().toISOString(),
    },
  )
  if (!res.ok || !res.parcel) {
    registerDialog.error = res.errors.join('；')
    return
  }
  mockParcels.value.unshift(res.parcel)
  markRegisterClean()
  registerDialog.visible = false
  ElMessage.success(`异常件已登记：${res.parcel.docNo}（落点必填，登记即入队并留痕）`)
}

// ---------------------------------------------------------------------------
// 详情抽屉（单据 + 全量留痕；仅现场件有详情端点）
// ---------------------------------------------------------------------------

const detailDrawer = reactive({ visible: false })
const detailParcel = ref<ExceptionParcelRecord | null>(null)
const detailError = ref('')

async function openDetail(row: ExceptionQueueRow) {
  const isCurrentOpenDetail = openDetailSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  detailError.value = ''
  detailParcel.value = null
  detailDrawer.visible = true
  if (realMode) {
    try {
      const detail = await getWmsExceptionParcelDetail(getApiClient(), Number(row.sourceId))
      detailParcel.value = exceptionDetailToRecord(detail, {
        warehouseCode: session.currentWarehouseCode,
        customerCodeById: customerDirectory.value,
        skuByProductId: skuDirectory.value,
        locationCodeById: locationDirectory.value,
        locationCode: row.locationCode,
        registeredAtIso: row.registeredAtIso,
      })
    } catch (error) {
      if (!isCurrentOpenDetail()) return
      const text = pageErrorText(error)
      detailError.value = `异常件详情加载失败：${text}`
    }
    return
  }
  if (!isCurrentOpenDetail()) return
  detailParcel.value =
    mockParcels.value.find((p) => p.id === row.sourceId) ??
    mockParcels.value.find((p) => p.docNo === row.docNo) ??
    null
  if (!detailParcel.value) detailError.value = '未找到该异常件的本地记录'
}

/** 动作成功后同步详情抽屉（同一件仍打开时刷新留痕） */
async function refreshDetailIfOpen(row: ExceptionQueueRow) {
  const isCurrentRefreshDetailIfOpen = refreshDetailIfOpenSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (detailDrawer.visible && detailParcel.value?.docNo === row.docNo) {
    await openDetail(row)
  }
  if (!isCurrentRefreshDetailIfOpen()) return
}

// ---------------------------------------------------------------------------
// 现场件动作（real 走端点、mock 走本地同源规则；失败文案原文落页内错误区）
// ---------------------------------------------------------------------------

function replaceMockParcel(next: ExceptionParcelRecord) {
  const idx = mockParcels.value.findIndex((p) => p.id === next.id)
  if (idx >= 0) mockParcels.value[idx] = next
}

function mockParcelOf(row: ExceptionQueueRow): ExceptionParcelRecord | undefined {
  return mockParcels.value.find((p) => p.id === row.sourceId)
}

async function runAction(
  row: ExceptionQueueRow,
  realCall: (id: number) => Promise<unknown>,
  mockCall: (parcel: ExceptionParcelRecord) => {
    ok: boolean
    message: string
    parcel: ExceptionParcelRecord
  },
  failPrefix: string,
): Promise<boolean> {
  if (realMode) {
    try {
      await realCall(Number(row.sourceId))
    } catch (error) {
      showError(failPrefix, error)
      return false
    }
    // 深挖三十轮：写成功与刷新分账——成功事实独立返回，刷新失败明示
    // 「已落服务端、列表刷新失败请手动刷新」，成功提示不依赖 !pageError
    pageError.value = ''
    await loadQueue()
    if (pageError.value) {
      pageError.value = `动作已落服务端、列表刷新失败请手动刷新（${pageError.value}）`
    }
    await refreshDetailIfOpen(row)
    return true
  }
  const parcel = mockParcelOf(row)
  if (!parcel) return false
  const res = mockCall(parcel)
  if (!res.ok) {
    pageError.value = `${failPrefix}：${res.message}`
    return false
  }
  pageError.value = ''
  replaceMockParcel(res.parcel)
  if (detailParcel.value?.id === res.parcel.id) detailParcel.value = res.parcel
  ElMessage.success(res.message)
  return true
}

/** 写成功后刷新队列：失败明示已落服务端（登记/处置/销毁申请共用） */
async function refreshQueueAfterWrite() {
  const isCurrentRefreshQueueAfterWrite = refreshQueueAfterWriteSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  await loadQueue()
  if (!isCurrentRefreshQueueAfterWrite()) return
  if (pageError.value) {
    pageError.value = `已落服务端、列表刷新失败请手动刷新（${pageError.value}）`
  }
}

async function doMove(row: ExceptionQueueRow) {
  const done = await runAction(
    row,
    (id) => moveWmsExceptionParcelToAbnormalZone(getApiClient(), id),
    (parcel) =>
      moveExceptionParcelToAbnormalZone(parcel, {
        operator,
        atIso: new Date().toISOString(),
      }),
    '移入异常区失败',
  )
  if (done && realMode) ElMessage.success('已移入异常区（落点转系统虚拟库位）')
}

async function doConvert(row: ExceptionQueueRow) {
  const done = await runAction(
    row,
    (id) => convertWmsExceptionParcelToClaim(getApiClient(), id),
    (parcel) =>
      convertExceptionParcelToClaim(parcel, {
        claimDocNo: `IC${Date.now().toString().slice(-8)}RS`,
        operator,
        atIso: new Date().toISOString(),
      }),
    '转认领失败',
  )
  if (done && realMode) ElMessage.success('已转认领并关闭（认领单承接，落点承接当前库位）')
}

async function doApproveDestruction(row: ExceptionQueueRow) {
  const done = await runAction(
    row,
    (id) => approveWmsExceptionParcelDestruction(getApiClient(), id),
    (parcel) =>
      approveExceptionParcelDestruction(parcel, {
        operator,
        atIso: new Date().toISOString(),
      }),
    '销毁审批失败',
  )
  if (done && realMode) ElMessage.success('销毁审批通过，异常件已以销毁去向关闭')
}

async function doRejectDestruction(row: ExceptionQueueRow) {
  const done = await runAction(
    row,
    (id) => rejectWmsExceptionParcelDestruction(getApiClient(), id),
    (parcel) =>
      rejectExceptionParcelDestruction(parcel, {
        operator,
        atIso: new Date().toISOString(),
      }),
    '销毁驳回失败',
  )
  if (done && realMode) ElMessage.success('销毁申请已驳回，异常件回待处理')
}

// ---------------------------------------------------------------------------
// 确认处置弹窗（数据驱动：选项按配置集 EXCEPTION_PARCEL 面启用态渲染；
// 去向按选中状态 destinationRequired 呈现必填/选填；DISPOSE 动作状态选中
// 即明示销毁三段链，提交仍透传、后端 400 原文落弹窗错误区不吞）
// ---------------------------------------------------------------------------

const dispositionDialog = reactive({
  visible: false,
  rowKey: '',
  dispositionCode: '',
  destination: '',
  defectiveLocationCode: '',
  defectiveLocationId: undefined as number | undefined,
  error: '',
})
let dispositionRow: ExceptionQueueRow | null = null

/** 当前选中的处置状态（选项集内解析；未选/已停用回落 undefined） */
const selectedDispositionState = computed(() =>
  exceptionDispositionOptions.value.find((s) => s.code === dispositionDialog.dispositionCode),
)
/** 选中状态为 DISPOSE 落点动作：confirm 入口不可直接关闭，须走销毁三段链 */
const selectedIsDispose = computed(() => selectedDispositionState.value?.actionType === 'DISPOSE')
/** 选中状态为转次品落点动作：须指定次品区入账库位 */
const selectedIsPutawayDefective = computed(
  () => selectedDispositionState.value?.actionType === 'PUTAWAY_DEFECTIVE',
)

// 深挖二十六轮：确认异常处置弹窗脏守卫（visible/rowKey/error 不入快照）
const {
  markClean: markDispositionClean,
  onClosed: onDispositionClosed,
  beforeClose: dispositionBeforeClose,
  saving: dispositionSaving,
  runSaving: runDispositionSaving,
  requestClose: requestCloseDisposition,
} = useDirtyFormDialog(
  () =>
    dispositionDialog.visible
      ? {
          dispositionCode: dispositionDialog.dispositionCode,
          destination: dispositionDialog.destination,
          defectiveLocationCode: dispositionDialog.defectiveLocationCode,
          defectiveLocationId: dispositionDialog.defectiveLocationId,
        }
      : null,
  {
    leave: 'wms-exceptions-disposition-dirty-leave-dialog',
    close: 'wms-exceptions-disposition-dirty-close-dialog',
  },
)

function openDisposition(row: ExceptionQueueRow) {
  dispositionRow = row
  dispositionDialog.rowKey = row.key
  dispositionDialog.dispositionCode = exceptionDispositionOptions.value[0]?.code ?? ''
  dispositionDialog.destination = ''
  dispositionDialog.defectiveLocationCode = defectiveLocations.value[0]?.code ?? ''
  dispositionDialog.defectiveLocationId = undefined
  dispositionDialog.error = ''
  dispositionDialog.visible = true
  markDispositionClean()
}

// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitDisposition() {
  await runDispositionSaving(async () => {
    await submitDispositionInner()
  })
}
async function submitDispositionInner() {
  const row = dispositionRow
  if (!row) return
  // 处置状态集加载失败 / 未选去向：弹窗明示拦截，不发处置请求
  if (dispositionStatesError.value) {
    dispositionDialog.error = `${dispositionStatesError.value}；处置暂不可用，请重试`
    return
  }
  if (!dispositionDialog.dispositionCode) {
    dispositionDialog.error =
      exceptionDispositionOptions.value.length === 0
        ? '处置状态配置集暂无启用的异常件面状态：请先在「次品处理」页处置状态配置中启用'
        : '请选择处置去向'
    return
  }
  dispositionDialog.error = ''
  const code = dispositionDialog.dispositionCode
  const destination = dispositionDialog.destination.trim() || null
  if (realMode) {
    try {
      await confirmWmsExceptionParcelDisposition(getApiClient(), Number(row.sourceId), {
        dispositionCode: code,
        defectiveLocationId: selectedIsPutawayDefective.value
          ? (dispositionDialog.defectiveLocationId ?? null)
          : null,
        destination,
      })
      markDispositionClean()
      dispositionDialog.visible = false
      pageError.value = ''
      ElMessage.success(`已确认处置并关闭（${dispositionLabel(code)}）`)
      await refreshQueueAfterWrite()
      await refreshDetailIfOpen(row)
    } catch (error) {
      const text = pageErrorText(error)
      dispositionDialog.error = `确认处置失败：${text}`
    }
    return
  }
  const parcel = mockParcelOf(row)
  if (!parcel) return
  const res = confirmExceptionParcelDisposition(
    parcel,
    dispStates.value,
    {
      dispositionCode: code,
      destination,
      defectiveLocationCode: selectedIsPutawayDefective.value
        ? dispositionDialog.defectiveLocationCode
        : null,
    },
    {
      defectiveLocationCodes: defectiveLocations.value.map((l) => l.code),
      operator,
      atIso: new Date().toISOString(),
    },
  )
  if (!res.ok) {
    dispositionDialog.error = res.message
    return
  }
  replaceMockParcel(res.parcel)
  if (detailParcel.value?.id === res.parcel.id) detailParcel.value = res.parcel
  markDispositionClean()
  dispositionDialog.visible = false
  ElMessage.success(res.message)
}

// ---------------------------------------------------------------------------
// 销毁申请弹窗（前端二次确认弹层：未勾选确认不提交，后端未确认同以
// DESTRUCTION_APPROVAL_REQUIRED 拒绝；提交后状态 DESTRUCTION_PENDING 待审批）
// ---------------------------------------------------------------------------

const destructionDialog = reactive({
  visible: false,
  confirmed: false,
  remark: '',
  error: '',
})
let destructionRow: ExceptionQueueRow | null = null

// 深挖二十六轮：销毁申请弹窗脏守卫（有二次确认勾选+备注输入，非纯确认；visible/error 不入快照）
const {
  markClean: markDestructionClean,
  onClosed: onDestructionClosed,
  beforeClose: destructionBeforeClose,
  saving: destructionSaving,
  runSaving: runDestructionSaving,
  requestClose: requestCloseDestruction,
} = useDirtyFormDialog(
  () =>
    destructionDialog.visible
      ? { confirmed: destructionDialog.confirmed, remark: destructionDialog.remark }
      : null,
  {
    leave: 'wms-exceptions-destruction-dirty-leave-dialog',
    close: 'wms-exceptions-destruction-dirty-close-dialog',
  },
)

function openDestruction(row: ExceptionQueueRow) {
  destructionRow = row
  destructionDialog.confirmed = false
  destructionDialog.remark = ''
  destructionDialog.error = ''
  destructionDialog.visible = true
  markDestructionClean()
}

// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitDestruction() {
  await runDestructionSaving(async () => {
    await submitDestructionInner()
  })
}
async function submitDestructionInner() {
  const row = destructionRow
  if (!row) return
  if (!destructionDialog.confirmed) {
    destructionDialog.error =
      'DESTRUCTION_APPROVAL_REQUIRED：销毁申请须二次确认后提交（未确认不提交，后端同口径拒绝）'
    return
  }
  destructionDialog.error = ''
  if (realMode) {
    try {
      await requestWmsExceptionParcelDestruction(getApiClient(), Number(row.sourceId), {
        confirmed: true,
        remark: destructionDialog.remark.trim() || null,
      })
      markDestructionClean()
      destructionDialog.visible = false
      pageError.value = ''
      ElMessage.success('销毁申请已提交，进入待审批（DESTRUCTION_PENDING）')
      await refreshQueueAfterWrite()
      await refreshDetailIfOpen(row)
    } catch (error) {
      const text = pageErrorText(error)
      destructionDialog.error = `销毁申请失败：${text}`
    }
    return
  }
  const parcel = mockParcelOf(row)
  if (!parcel) return
  const res = requestExceptionParcelDestruction(parcel, {
    confirmed: true,
    operator,
    atIso: new Date().toISOString(),
    remark: destructionDialog.remark,
  })
  if (!res.ok) {
    destructionDialog.error = res.message
    return
  }
  replaceMockParcel(res.parcel)
  if (detailParcel.value?.id === res.parcel.id) detailParcel.value = res.parcel
  markDestructionClean()
  destructionDialog.visible = false
  ElMessage.success(res.message)
}

// ---------------------------------------------------------------------------
// 只读行跳转（认领/差异处置走各自既有页面）
// ---------------------------------------------------------------------------

function gotoClaim() {
  void router.push('/inbound/arrival-scan')
}
function gotoDiscrepancy() {
  void router.push('/inbound/receiving')
}
</script>

<template>
  <div>
    <h2 class="page-title">异常件处理（{{ session.currentWarehouseCode }}）</h2>
    <p class="note">
      异常必有落点：队列汇集三类包裹级异常——现场登记异常件（本页处置）、待认领/到期认领单、待确认收货差异（后两类只读汇集，处置走各自页面）。现场件关闭必须有去向；销毁走二次确认
      + 审批，全程留痕。
    </p>
    <el-form inline class="filter-form">
      <el-form-item label="异常类型">
        <el-select
          v-model="typeFilter"
          data-testid="wms-exceptions-type-filter"
          placeholder="全部类型"
          clearable
          style="width: 170px"
          @change="onFilterChange"
        >
          <el-option
            v-for="opt in TYPE_OPTIONS"
            :key="opt.value"
            :label="opt.label"
            :value="opt.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="出清状态">
        <el-select
          v-model="statusFilter"
          data-testid="wms-exceptions-status-filter"
          style="width: 130px"
          @change="onFilterChange"
        >
          <el-option
            v-for="opt in STATUS_OPTIONS"
            :key="opt.value"
            :label="opt.label"
            :value="opt.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" data-testid="wms-exceptions-register" @click="openRegister"
          >登记异常件</el-button
        >
      </el-form-item>
    </el-form>
    <el-alert
      v-if="pageError"
      type="error"
      :closable="false"
      :title="pageError"
      data-testid="wms-exceptions-error"
      class="load-error"
    />
    <el-table :data="rows" border data-testid="wms-exceptions-table">
      <el-table-column label="来源" width="110">
        <template #default="{ row }">{{ SOURCE_LABELS[row.source] ?? row.source }}</template>
      </el-table-column>
      <el-table-column label="单号" width="150">
        <template #default="{ row }">{{ row.docNo ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="类型" width="100">
        <template #default="{ row }">{{ TYPE_LABELS[row.type] ?? row.type }}</template>
      </el-table-column>
      <el-table-column label="状态" width="120">
        <template #default="{ row }">
          <el-tag
            :type="
              row.status === 'CLOSED' || row.status === 'CLAIMED' || row.status === 'CONVERTED'
                ? 'success'
                : row.status === 'DESTRUCTION_PENDING'
                  ? 'danger'
                  : 'warning'
            "
          >
            {{ STATUS_LABELS[row.status] ?? row.status }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="qty" label="件数" width="70" />
      <el-table-column label="落点库位" width="150">
        <template #default="{ row }">{{ row.locationCode ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="关联单据" width="150">
        <template #default="{ row }">{{ row.refDocNo ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="责任队列" width="140">
        <template #default="{ row }">{{ QUEUE_LABELS[row.queue] ?? row.queue }}</template>
      </el-table-column>
      <el-table-column label="客户" width="100">
        <template #default="{ row }">{{ row.customerCode ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="跟踪号" min-width="150">
        <template #default="{ row }">{{ row.trackingNo ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="登记时间" width="170">
        <template #default="{ row }">{{ fmtTime(row.registeredAtIso) }}</template>
      </el-table-column>
      <el-table-column label="关闭去向" width="150">
        <template #default="{ row }">{{ dispositionLabel(row.dispositionCode) }}</template>
      </el-table-column>
      <el-table-column label="处置" width="330" fixed="right">
        <template #default="{ row }">
          <el-button
            v-if="actionsOf(row).includes('detail')"
            size="small"
            :data-testid="`wms-exceptions-row-detail-${row.key}`"
            @click="openDetail(row)"
            >详情</el-button
          >
          <el-button
            v-if="actionsOf(row).includes('move')"
            size="small"
            :data-testid="`wms-exceptions-row-move-${row.key}`"
            @click="doMove(row)"
            >移入异常区</el-button
          >
          <el-button
            v-if="actionsOf(row).includes('convert')"
            size="small"
            :data-testid="`wms-exceptions-row-convert-${row.key}`"
            @click="doConvert(row)"
            >转认领</el-button
          >
          <el-button
            v-if="actionsOf(row).includes('disposition')"
            size="small"
            type="primary"
            :data-testid="`wms-exceptions-row-disposition-${row.key}`"
            @click="openDisposition(row)"
            >确认处置</el-button
          >
          <el-button
            v-if="actionsOf(row).includes('request-destruction')"
            size="small"
            type="danger"
            :data-testid="`wms-exceptions-row-destruction-${row.key}`"
            @click="openDestruction(row)"
            >申请销毁</el-button
          >
          <el-button
            v-if="actionsOf(row).includes('approve-destruction')"
            size="small"
            type="danger"
            :data-testid="`wms-exceptions-row-approve-destruction-${row.key}`"
            @click="doApproveDestruction(row)"
            >销毁通过</el-button
          >
          <el-button
            v-if="actionsOf(row).includes('reject-destruction')"
            size="small"
            :data-testid="`wms-exceptions-row-reject-destruction-${row.key}`"
            @click="doRejectDestruction(row)"
            >销毁驳回</el-button
          >
          <el-button
            v-if="actionsOf(row).includes('goto-claim')"
            size="small"
            type="primary"
            :data-testid="`wms-exceptions-row-goto-${row.key}`"
            @click="gotoClaim"
            >去认领处置</el-button
          >
          <el-button
            v-if="actionsOf(row).includes('goto-discrepancy')"
            size="small"
            type="primary"
            :data-testid="`wms-exceptions-row-goto-${row.key}`"
            @click="gotoDiscrepancy"
            >去差异处置</el-button
          >
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-if="rows.length === 0" description="暂无符合条件的异常件" />

    <!-- 登记弹窗 -->
    <el-dialog
      v-model="registerDialog.visible"
      title="登记现场异常件"
      width="520px"
      data-testid="wms-exceptions-register-dialog"
      :before-close="registerBeforeClose"
      @closed="onRegisterClosed"
    >
      <el-alert
        v-if="registerErrorText"
        type="error"
        :closable="false"
        :title="registerErrorText"
        data-testid="wms-exceptions-register-error"
        class="dialog-error"
      />
      <el-form label-width="90px">
        <el-form-item label="异常类型" required>
          <el-select
            v-model="registerDialog.type"
            data-testid="wms-exceptions-register-type-select"
            style="width: 200px"
          >
            <el-option label="破损 DAMAGED" value="DAMAGED" />
            <el-option label="缺货 SHORTAGE" value="SHORTAGE" />
          </el-select>
        </el-form-item>
        <el-form-item label="件数">
          <el-input-number
            v-model="registerDialog.qty"
            :min="1"
            data-testid="wms-exceptions-register-qty-input"
          />
        </el-form-item>
        <el-form-item label="落点库位" required>
          <el-select
            v-if="!realMode"
            v-model="registerDialog.locationCode"
            data-testid="wms-exceptions-register-location-select"
            placeholder="必选：包裹当前物理落点"
            style="width: 260px"
          >
            <el-option
              v-for="loc in warehouseLocations"
              :key="loc.code"
              :label="`${loc.code}（${loc.zoneCode}）`"
              :value="loc.code"
            />
          </el-select>
          <el-select
            v-else
            v-model="registerDialog.locationId"
            data-testid="wms-exceptions-register-location-select"
            placeholder="必选：包裹当前物理落点"
            style="width: 260px"
          >
            <el-option
              v-for="loc in realLocationOptions"
              :key="loc.id"
              :label="`${loc.code}（${loc.zoneCode}）`"
              :value="loc.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="跟踪号">
          <el-input
            v-model="registerDialog.trackingNo"
            placeholder="选填；转认领时必填"
            data-testid="wms-exceptions-register-tracking-input"
          />
        </el-form-item>
        <el-form-item label="客户">
          <el-select
            v-if="!realMode"
            v-model="registerDialog.customerCode"
            data-testid="wms-exceptions-register-customer-select"
            placeholder="选填（无主件可空）"
            clearable
            style="width: 220px"
          >
            <el-option v-for="c in MOCK_CUSTOMERS" :key="c.code" :label="c.code" :value="c.code" />
          </el-select>
          <el-select
            v-else
            v-model="registerDialog.customerId"
            data-testid="wms-exceptions-register-customer-select"
            placeholder="选填（无主件可空）"
            clearable
            style="width: 220px"
          >
            <el-option v-for="c in customerOptions" :key="c.id" :label="c.code" :value="c.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="产品">
          <el-select
            v-if="!realMode"
            v-model="registerDialog.sku"
            data-testid="wms-exceptions-register-product-select"
            placeholder="选填"
            clearable
            style="width: 260px"
          >
            <el-option v-for="p in MOCK_PRODUCTS" :key="p.sku" :label="p.sku" :value="p.sku" />
          </el-select>
          <el-select
            v-else
            v-model="registerDialog.productId"
            data-testid="wms-exceptions-register-product-select"
            placeholder="选填"
            clearable
            style="width: 260px"
          >
            <el-option v-for="p in productEntries" :key="p.id" :label="p.sku" :value="p.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="关联单据">
          <el-input
            v-model="registerDialog.sourceDocNo"
            placeholder="选填：来源入库单/退件单/出库单号"
            data-testid="wms-exceptions-register-source-doc-input"
          />
        </el-form-item>
        <el-form-item label="备注">
          <el-input
            v-model="registerDialog.remark"
            placeholder="选填"
            data-testid="wms-exceptions-register-remark-input"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="wms-exceptions-register-cancel"
          @click="requestCloseRegister(() => (registerDialog.visible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="wms-exceptions-register-confirm"
          :loading="registerSaving"
          :disabled="registerSaving"
          @click="submitRegister"
          >登记入队</el-button
        >
      </template>
    </el-dialog>

    <!-- 详情抽屉：单据 + 全量留痕 -->
    <el-drawer
      v-model="detailDrawer.visible"
      title="异常件详情"
      size="560px"
      data-testid="wms-exceptions-detail-drawer"
    >
      <el-alert
        v-if="detailError"
        type="error"
        :closable="false"
        :title="detailError"
        data-testid="wms-exceptions-detail-error"
        class="dialog-error"
      />
      <template v-if="detailParcel">
        <el-descriptions :column="2" border>
          <el-descriptions-item label="单号">{{ detailParcel.docNo }}</el-descriptions-item>
          <el-descriptions-item label="类型">
            {{ TYPE_LABELS[detailParcel.type] ?? detailParcel.type }}
          </el-descriptions-item>
          <el-descriptions-item label="状态">
            {{ STATUS_LABELS[detailParcel.status] ?? detailParcel.status }}
          </el-descriptions-item>
          <el-descriptions-item label="件数">{{ detailParcel.qty }}</el-descriptions-item>
          <el-descriptions-item label="落点库位">{{
            detailParcel.locationCode
          }}</el-descriptions-item>
          <el-descriptions-item label="客户">{{
            detailParcel.customerCode ?? '—'
          }}</el-descriptions-item>
          <el-descriptions-item label="跟踪号">{{
            detailParcel.trackingNo ?? '—'
          }}</el-descriptions-item>
          <el-descriptions-item label="产品">{{ detailParcel.sku ?? '—' }}</el-descriptions-item>
          <el-descriptions-item label="关联单据">
            {{ detailParcel.sourceDocNo ?? '—' }}
          </el-descriptions-item>
          <el-descriptions-item label="关闭去向">
            {{
              detailParcel.dispositionCode
                ? dispositionLabel(detailParcel.dispositionCode)
                : detailParcel.convertedClaimDocNo
                  ? `转认领 ${detailParcel.convertedClaimDocNo}`
                  : '—'
            }}
          </el-descriptions-item>
          <el-descriptions-item label="处置去向留痕">
            {{ detailParcel.dispositionDestination ?? '—' }}
          </el-descriptions-item>
          <el-descriptions-item label="登记时间">
            {{ fmtTime(detailParcel.registeredAtIso) }}
          </el-descriptions-item>
          <el-descriptions-item label="关闭时间">
            {{ detailParcel.closedAtIso ? fmtTime(detailParcel.closedAtIso) : '—' }}
          </el-descriptions-item>
        </el-descriptions>
        <h3 class="section-title">处理留痕（谁 / 何时 / 动作 / 状态迁移 / 细节）</h3>
        <el-table
          :data="detailParcel.actions"
          border
          data-testid="wms-exceptions-detail-actions-table"
        >
          <el-table-column label="动作" width="130">
            <template #default="{ row }">
              {{ ACTION_LABELS[row.action] ?? row.action }}
            </template>
          </el-table-column>
          <el-table-column label="状态迁移" width="170">
            <template #default="{ row }">
              {{ row.fromStatus ?? '—' }} → {{ row.toStatus ?? '—' }}
            </template>
          </el-table-column>
          <el-table-column label="细节" min-width="180">
            <template #default="{ row }">{{ row.detail ?? '—' }}</template>
          </el-table-column>
          <el-table-column prop="createdBy" label="操作人" width="110" />
          <el-table-column label="时间" width="170">
            <template #default="{ row }">{{ fmtTime(row.createdAtIso) }}</template>
          </el-table-column>
        </el-table>
      </template>
    </el-drawer>

    <!-- 确认处置弹窗 -->
    <el-dialog
      v-model="dispositionDialog.visible"
      title="确认异常处置"
      width="480px"
      data-testid="wms-exceptions-disposition-dialog"
      :before-close="dispositionBeforeClose"
      @closed="onDispositionClosed"
    >
      <el-alert
        v-if="dispositionDialog.error"
        type="error"
        :closable="false"
        :title="dispositionDialog.error"
        data-testid="wms-exceptions-disposition-error"
        class="dialog-error"
      />
      <el-alert
        v-if="dispositionStatesError"
        type="error"
        :closable="false"
        :title="`${dispositionStatesError}；处置暂不可用，请重试`"
        data-testid="wms-exceptions-disposition-states-error"
        class="dialog-error"
      />
      <el-form label-width="100px">
        <el-form-item label="处置去向" required>
          <el-radio-group
            v-model="dispositionDialog.dispositionCode"
            data-testid="wms-exceptions-disposition-select"
          >
            <el-radio
              v-for="s in exceptionDispositionOptions"
              :key="s.code"
              :value="s.code"
              :data-testid="`wms-exceptions-disposition-option-${s.code}`"
            >
              {{ s.name }}（{{ s.code }}）
            </el-radio>
          </el-radio-group>
          <p
            v-if="exceptionDispositionOptions.length === 0 && !dispositionStatesError"
            class="note"
          >
            处置状态配置集暂无启用的异常件面状态：请先在「次品处理」页处置状态配置中启用。
          </p>
          <el-alert
            v-if="selectedIsDispose"
            type="warning"
            :closable="false"
            title="该状态为销毁落点：确认处置入口不可直接关闭，提交将返回后端原文错误；销毁须走「申请销毁（二次确认）→ 审批 → 以销毁关闭」三段链。"
            data-testid="wms-exceptions-disposition-dispose-note"
            style="margin-top: 8px"
          />
        </el-form-item>
        <el-form-item
          v-if="selectedDispositionState"
          :label="selectedDispositionState.destinationRequired ? '去向（必填）' : '去向'"
          :required="selectedDispositionState.destinationRequired"
        >
          <el-input
            v-model="dispositionDialog.destination"
            :placeholder="
              selectedDispositionState.destinationRequired
                ? '该状态要求指定去向（处置必有落点）'
                : '选填：填写后将留痕于处置记录'
            "
            data-testid="wms-exceptions-disposition-destination-input"
          />
          <p class="note" style="margin: 4px 0 0">
            {{
              selectedDispositionState.destinationRequired
                ? '该处置状态要求填写去向，未填提交将被拦截（原文错误直显）。'
                : '该处置状态去向非必填；一旦填写即留痕，关闭后在详情「处置去向留痕」回读。'
            }}
          </p>
        </el-form-item>
        <el-form-item v-if="selectedIsPutawayDefective" label="次品入账库位">
          <el-select
            v-if="!realMode"
            v-model="dispositionDialog.defectiveLocationCode"
            data-testid="wms-exceptions-disposition-location-select"
            style="width: 240px"
          >
            <el-option
              v-for="loc in defectiveLocations"
              :key="loc.code"
              :label="`${loc.code}（次品区）`"
              :value="loc.code"
            />
          </el-select>
          <el-select
            v-else
            v-model="dispositionDialog.defectiveLocationId"
            data-testid="wms-exceptions-disposition-location-select"
            placeholder="选填：缺省取当前落点（须次品区库位）"
            clearable
            style="width: 240px"
          >
            <el-option
              v-for="loc in realDefectiveLocationOptions"
              :key="loc.id"
              :label="`${loc.code}（次品区）`"
              :value="loc.id"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="wms-exceptions-disposition-cancel"
          @click="requestCloseDisposition(() => (dispositionDialog.visible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          :disabled="!!dispositionStatesError || dispositionSaving"
          data-testid="wms-exceptions-disposition-confirm"
          :loading="dispositionSaving"
          @click="submitDisposition"
          >确认处置并关闭</el-button
        >
      </template>
    </el-dialog>

    <!-- 销毁申请弹窗（二次确认弹层） -->
    <el-dialog
      v-model="destructionDialog.visible"
      title="申请销毁（二次确认）"
      width="480px"
      data-testid="wms-exceptions-destruction-dialog"
      :before-close="destructionBeforeClose"
      @closed="onDestructionClosed"
    >
      <el-alert
        type="warning"
        :closable="false"
        title="销毁不可逆：提交后进入待审批，审批通过才以销毁为去向关闭；无二次确认的申请后端以 DESTRUCTION_APPROVAL_REQUIRED 拒绝。"
      />
      <el-alert
        v-if="destructionDialog.error"
        type="error"
        :closable="false"
        :title="destructionDialog.error"
        data-testid="wms-exceptions-destruction-error"
        class="dialog-error"
      />
      <el-form label-width="90px" class="destruction-form">
        <el-form-item label="二次确认" required>
          <el-checkbox
            v-model="destructionDialog.confirmed"
            data-testid="wms-exceptions-destruction-confirm-checkbox"
          >
            已核对异常件单号、件数与落点，确认申请销毁
          </el-checkbox>
        </el-form-item>
        <el-form-item label="备注">
          <el-input
            v-model="destructionDialog.remark"
            placeholder="选填"
            data-testid="wms-exceptions-destruction-remark-input"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="wms-exceptions-destruction-cancel"
          @click="requestCloseDestruction(() => (destructionDialog.visible = false))"
          >取消</el-button
        >
        <el-button
          type="danger"
          data-testid="wms-exceptions-destruction-confirm"
          :loading="destructionSaving"
          :disabled="destructionSaving"
          @click="submitDestruction"
          >提交销毁申请</el-button
        >
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 12px;
  font-size: 20px;
}
.section-title {
  font-size: 15px;
  margin: 18px 0 10px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin: 0 0 12px;
}
.filter-form {
  margin-bottom: 4px;
}
.load-error {
  margin-bottom: 12px;
}
.dialog-error {
  margin-bottom: 12px;
}
.destruction-form {
  margin-top: 14px;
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

/* WMS 扫码站（设计语言：大输入/大点击目标/结果大字，行高52） */
.station,.scan-row,.gate-form{font-size:15px}
.station .el-input__wrapper,.scan-row .el-input__wrapper,.gate-form .el-input__wrapper{min-height:52px;border-radius:14px!important}
.station .el-input__inner,.scan-row .el-input__inner{font-size:18px;font-weight:600;letter-spacing:.02em}
.station .el-button,.scan-row .el-button,.bottom-bar .el-button{min-height:48px;padding:0 24px;font-size:15px}
.progress{font-size:17px;font-weight:700;color:var(--fs-navy-900);font-variant-numeric:tabular-nums}
.result-panel{background:#e6f4ec;border:1px solid #bfe3cf;color:var(--fs-success);padding:14px 18px;font-weight:600}
.blocker{color:var(--fs-exception);font-weight:700}
.bottom-bar{position:sticky;bottom:0;background:rgb(255 255 255/92%);backdrop-filter:blur(var(--fs-glass-blur));padding:12px 0;z-index:5}
.line-location{font-weight:700;color:var(--fs-navy-900)}
</style>
