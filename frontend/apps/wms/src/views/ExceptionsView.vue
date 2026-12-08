<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  ApiError,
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
  listLocations,
  listWmsCustomers,
  listWmsExceptionParcels,
  listWmsLocations,
  listWmsProducts,
  locationCodeDirectory,
  MOCK_CLAIMS,
  MOCK_CUSTOMERS,
  MOCK_DISCREPANCIES,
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
  resolveApiConfig,
  validateExceptionParcelInput,
  type ClaimRecord,
  type CustomerDto,
  type DiscrepancyRecord,
  type ExceptionParcelRecord,
  type ExceptionQueueRow,
  type ExceptionQueueStatusFilter,
  type ExceptionQueueType,
  type LocationDirectoryEntryDto,
  type ProductDirectoryEntryDto,
} from '@fleex/shared'
import { session } from '../session'

/**
 * WMS 异常件处理（规格 §10.1 / §3.3 出库组；后端 WMS 异常件包 backend/README §25，
 * 契约 WMS v1.0.7）：队列三来源汇集——现场登记异常件（可处置）/ 待认领与到期
 * 认领单 / 待确认收货差异（后两类只读汇集，处置走各自既有页面：认领 → 到仓
 * 扫描、差异 → 收货）。现场件处理闭环：登记（落点必填）→ 移入异常区 / 转认领 /
 * 确认处置（转次品/退回/恢复）→ 销毁（前端二次确认弹层 → 待审批 → 审批/驳回）。
 * 非法状态动作的后端 400 文案（ILLEGAL_STATE_TRANSITION 等）原文落页内错误区。
 * real 模式数据源为异常件端点组；mock 模式为 shared 本地口径（规则同源）。
 * 目录端点接线包（2026-12-08，契约 WMS v1.0.12，后端 §35）：队列行 SKU 与
 * 详情落点 / 次品入账库位改经产品目录（GET /api/wms/products）与库位目录
 * （GET /api/wms/locations，含系统虚拟库位 Virtual_Location）回填呈现，
 * 登记 / 处置弹窗的 real 模式数值 ID 输入改目录下拉（与 mock 分支同 testid）。
 */
const router = useRouter()
const realMode = isRealApiMode()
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
  const text = error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
  pageError.value = `${prefix}：${text}`
}

async function loadQueue() {
  const warehouseId = resolveApiConfig().context.warehouseId
  if (warehouseId === undefined) {
    pageError.value = '联调上下文缺失：未配置 warehouseId（VITE_WAREHOUSE_ID），无法加载异常件队列'
    return
  }
  const client = getApiClient()
  try {
    const [dtos, customers, products, locations] = await Promise.all([
      listWmsExceptionParcels(client, warehouseId, {
        type: typeFilter.value || undefined,
        status: statusFilter.value,
      }),
      listWmsCustomers(client).catch(() => []),
      listWmsProducts(client, warehouseId).catch(() => []),
      listWmsLocations(client, warehouseId).catch(() => []),
    ])
    const directory = customerCodeDirectory(customers)
    customerDirectory.value = directory
    customerOptions.value = customers
    productEntries.value = products
    locationEntries.value = locations
    skuDirectory.value = productSkuDirectory(products)
    locationDirectory.value = locationCodeDirectory(locations)
    realRows.value = dtos.map((dto) =>
      exceptionQueueItemFromDto(dto, {
        warehouseCode: session.currentWarehouseCode,
        customerCodeById: directory,
        skuByProductId: skuDirectory.value,
      }),
    )
    pageError.value = ''
  } catch (error) {
    showError('异常件队列加载失败', error)
  }
}

onMounted(() => {
  if (realMode) void loadQueue()
})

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
const DISPOSITION_LABELS: Record<string, string> = {
  TO_DEFECTIVE: '转次品',
  DESTRUCTION: '销毁',
  RETURNED: '退回',
  RESTORED: '移除异常恢复',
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
}

async function submitRegister() {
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
    const warehouseId = resolveApiConfig().context.warehouseId
    if (warehouseId === undefined) {
      registerDialog.error = '联调上下文缺失：未配置 warehouseId（VITE_WAREHOUSE_ID）'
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
      registerDialog.visible = false
      ElMessage.success(`异常件已登记：${created.docNo}（落点必填，登记即入队并留痕）`)
      await loadQueue()
    } catch (error) {
      const text = error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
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
      const text = error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
      detailError.value = `异常件详情加载失败：${text}`
    }
    return
  }
  detailParcel.value =
    mockParcels.value.find((p) => p.id === row.sourceId) ??
    mockParcels.value.find((p) => p.docNo === row.docNo) ??
    null
  if (!detailParcel.value) detailError.value = '未找到该异常件的本地记录'
}

/** 动作成功后同步详情抽屉（同一件仍打开时刷新留痕） */
async function refreshDetailIfOpen(row: ExceptionQueueRow) {
  if (detailDrawer.visible && detailParcel.value?.docNo === row.docNo) {
    await openDetail(row)
  }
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
) {
  if (realMode) {
    try {
      await realCall(Number(row.sourceId))
      pageError.value = ''
      await loadQueue()
      await refreshDetailIfOpen(row)
    } catch (error) {
      showError(failPrefix, error)
    }
    return
  }
  const parcel = mockParcelOf(row)
  if (!parcel) return
  const res = mockCall(parcel)
  if (!res.ok) {
    pageError.value = `${failPrefix}：${res.message}`
    return
  }
  pageError.value = ''
  replaceMockParcel(res.parcel)
  if (detailParcel.value?.id === res.parcel.id) detailParcel.value = res.parcel
  ElMessage.success(res.message)
}

async function doMove(row: ExceptionQueueRow) {
  await runAction(
    row,
    (id) => moveWmsExceptionParcelToAbnormalZone(getApiClient(), id),
    (parcel) =>
      moveExceptionParcelToAbnormalZone(parcel, {
        operator,
        atIso: new Date().toISOString(),
      }),
    '移入异常区失败',
  )
  if (!pageError.value && realMode) ElMessage.success('已移入异常区（落点转系统虚拟库位）')
}

async function doConvert(row: ExceptionQueueRow) {
  await runAction(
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
  if (!pageError.value && realMode)
    ElMessage.success('已转认领并关闭（认领单承接，落点承接当前库位）')
}

async function doApproveDestruction(row: ExceptionQueueRow) {
  await runAction(
    row,
    (id) => approveWmsExceptionParcelDestruction(getApiClient(), id),
    (parcel) =>
      approveExceptionParcelDestruction(parcel, {
        operator,
        atIso: new Date().toISOString(),
      }),
    '销毁审批失败',
  )
  if (!pageError.value && realMode) ElMessage.success('销毁审批通过，异常件已以销毁去向关闭')
}

async function doRejectDestruction(row: ExceptionQueueRow) {
  await runAction(
    row,
    (id) => rejectWmsExceptionParcelDestruction(getApiClient(), id),
    (parcel) =>
      rejectExceptionParcelDestruction(parcel, {
        operator,
        atIso: new Date().toISOString(),
      }),
    '销毁驳回失败',
  )
  if (!pageError.value && realMode) ElMessage.success('销毁申请已驳回，异常件回待处理')
}

// ---------------------------------------------------------------------------
// 确认处置弹窗（去向三选一；转次品须次品区库位）
// ---------------------------------------------------------------------------

const dispositionDialog = reactive({
  visible: false,
  rowKey: '',
  disposition: 'TO_DEFECTIVE',
  defectiveLocationCode: '',
  defectiveLocationId: undefined as number | undefined,
  error: '',
})
let dispositionRow: ExceptionQueueRow | null = null

function openDisposition(row: ExceptionQueueRow) {
  dispositionRow = row
  dispositionDialog.rowKey = row.key
  dispositionDialog.disposition = 'TO_DEFECTIVE'
  dispositionDialog.defectiveLocationCode = defectiveLocations.value[0]?.code ?? ''
  dispositionDialog.defectiveLocationId = undefined
  dispositionDialog.error = ''
  dispositionDialog.visible = true
}

async function submitDisposition() {
  const row = dispositionRow
  if (!row) return
  dispositionDialog.error = ''
  if (realMode) {
    try {
      await confirmWmsExceptionParcelDisposition(getApiClient(), Number(row.sourceId), {
        disposition: dispositionDialog.disposition,
        defectiveLocationId:
          dispositionDialog.disposition === 'TO_DEFECTIVE'
            ? (dispositionDialog.defectiveLocationId ?? null)
            : null,
      })
      dispositionDialog.visible = false
      pageError.value = ''
      ElMessage.success(
        `已确认处置并关闭（去向 ${DISPOSITION_LABELS[dispositionDialog.disposition] ?? dispositionDialog.disposition}）`,
      )
      await loadQueue()
      await refreshDetailIfOpen(row)
    } catch (error) {
      const text = error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
      dispositionDialog.error = `确认处置失败：${text}`
    }
    return
  }
  const parcel = mockParcelOf(row)
  if (!parcel) return
  const res = confirmExceptionParcelDisposition(parcel, dispositionDialog.disposition, {
    defectiveLocationCode:
      dispositionDialog.disposition === 'TO_DEFECTIVE'
        ? dispositionDialog.defectiveLocationCode
        : null,
    defectiveLocationCodes: defectiveLocations.value.map((l) => l.code),
    operator,
    atIso: new Date().toISOString(),
  })
  if (!res.ok) {
    dispositionDialog.error = res.message
    return
  }
  replaceMockParcel(res.parcel)
  if (detailParcel.value?.id === res.parcel.id) detailParcel.value = res.parcel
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

function openDestruction(row: ExceptionQueueRow) {
  destructionRow = row
  destructionDialog.confirmed = false
  destructionDialog.remark = ''
  destructionDialog.error = ''
  destructionDialog.visible = true
}

async function submitDestruction() {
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
      destructionDialog.visible = false
      pageError.value = ''
      ElMessage.success('销毁申请已提交，进入待审批（DESTRUCTION_PENDING）')
      await loadQueue()
      await refreshDetailIfOpen(row)
    } catch (error) {
      const text = error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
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
      <el-table-column label="关闭去向" width="110">
        <template #default="{ row }">
          {{
            row.disposition ? (DISPOSITION_LABELS[row.disposition] ?? row.disposition) : '—'
          }}</template
        >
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
    >
      <el-alert
        v-if="registerDialog.error"
        type="error"
        :closable="false"
        :title="registerDialog.error"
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
          @click="registerDialog.visible = false"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="wms-exceptions-register-confirm"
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
              detailParcel.disposition
                ? (DISPOSITION_LABELS[detailParcel.disposition] ?? detailParcel.disposition)
                : detailParcel.convertedClaimDocNo
                  ? `转认领 ${detailParcel.convertedClaimDocNo}`
                  : '—'
            }}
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
    >
      <el-alert
        v-if="dispositionDialog.error"
        type="error"
        :closable="false"
        :title="dispositionDialog.error"
        data-testid="wms-exceptions-disposition-error"
        class="dialog-error"
      />
      <el-form label-width="100px">
        <el-form-item label="处置去向" required>
          <el-radio-group
            v-model="dispositionDialog.disposition"
            data-testid="wms-exceptions-disposition-select"
          >
            <el-radio value="TO_DEFECTIVE">转次品</el-radio>
            <el-radio value="RETURNED">退回</el-radio>
            <el-radio value="RESTORED">移除异常恢复</el-radio>
          </el-radio-group>
          <p class="note">销毁不在此入口：须走「申请销毁（二次确认）→ 审批」闭环。</p>
        </el-form-item>
        <el-form-item v-if="dispositionDialog.disposition === 'TO_DEFECTIVE'" label="次品入账库位">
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
          @click="dispositionDialog.visible = false"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="wms-exceptions-disposition-confirm"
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
          @click="destructionDialog.visible = false"
          >取消</el-button
        >
        <el-button
          type="danger"
          data-testid="wms-exceptions-destruction-confirm"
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
  color: #8492a6;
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
</style>
