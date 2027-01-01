<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  approveDefectiveDisposal,
  approveDefectiveDisposalLocal,
  createDispositionState,
  createDispositionStateLocal,
  customerCodeDirectory,
  DEFECTIVE_DISPOSAL_STATUS_LABELS,
  defectiveDisposalFromDto,
  DISPOSITION_ACTION_TYPE_LABELS,
  DISPOSITION_SCOPE_LABELS,
  DISPOSITION_TARGET_PART_LABELS,
  formatDateTimeInTimeZone,
  getApiClient,
  getDefectiveDisposal,
  isRealApiMode,
  listDefectiveDisposals,
  listDispositionStates,
  listWmsCustomers,
  listWmsLocations,
  listWmsLocationStock,
  listWmsProducts,
  locationCodeDirectory,
  locationStockFromDto,
  MOCK_ADJUSTABLE_ROWS,
  MOCK_DEFECTIVE_DISPOSALS,
  MOCK_DISPOSITION_STATES,
  productSkuDirectory,
  rejectDefectiveDisposal,
  rejectDefectiveDisposalLocal,
  requestDefectiveDisposal,
  requestDefectiveDisposalLocal,
  updateDispositionState,
  updateDispositionStateLocal,
  type AdjustableInventoryRow,
  type DefectiveDisposalDto,
  type DefectiveDisposalRecord,
  type DefectiveDisposalStatus,
  type DispositionActionType,
  type DispositionScope,
  type DispositionStateDto,
  type DispositionTargetPart,
  type LocationDirectoryEntryDto,
  type LocationStockRecord,
  pageErrorText,
} from '@fleex/shared'
import { useDirtyFormDialog, useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadStatesSeq = useRequestSeq()
const loadDisposalSupportSeq = useRequestSeq()
const loadDisposalsSeq = useRequestSeq()
const openDetailSeq = useRequestSeq()

/**
 * 次品处理（库内 · 目录 WMS-4.10；处置簇接线包 2026-12-08，契约 WMS
 * v1.0.16，后端 backend/README §42 / D0010）：
 * - 次品弃置单：已入账次品核查判定不可入库后的弃置路径——申请（库存次品行
 *   发起、二次确认、去向必填）→ 待审批队列 → 审批执行（出仓落
 *   DEFECTIVE_DISPOSE 流水 + 弃置费用单回填 feeDocNo）/ 驳回（库存不动）。
 *   未确认回 DESTRUCTION_APPROVAL_REQUIRED、正品行/量超可用等守卫原文落
 *   错误区（不吞、不改写）。real 接 defective-disposals 五面；mock 走 shared
 *   本地规则同文案运行。
 * - 处置状态配置：处置状态集数据化维护——两面分面呈现（适用面 scope，
 *   v1.0.17 / backend §56：RETURN_LINE 退货面内置三态 BRAND_NEW 全新入库 /
 *   REPAIR_RETURN 返修商家 / DISPOSE 弃置；EXCEPTION_PARCEL 异常件面内置
 *   四态 EXC_TO_DEFECTIVE 转次品 / EXC_RETURNED 退回 / EXC_DISPOSE 销毁 /
 *   EXC_RESTORED 移除异常恢复）与自定义态同表呈现（落点动作 / 适用部分 /
 *   适用面 / 计费标识 / 去向必填 / 启停 / 排序），可按适用面筛选（real 走
 *   后端 ?scope=、mock 本地过滤）；新增自定义状态（code 大写蛇形校验、面/
 *   动作适配矩阵均与后端原文错误透出）、编辑可变字段与启停。real 接
 *   disposition-states 三面；mock 走本地规则同文案。
 */
const props = defineProps<{ tab?: 'disposals' | 'states' }>()
const activeTab = ref(props.tab ?? 'disposals')
const realMode = isRealApiMode()
/**
 * 当前仓数字 ID（仓库上下文统一包，§48 换标页同口径推广）：会话装配下发的
 * WarehouseOption.id 为真源，装配缺失时回落会话上下文（既有壳层口径），
 * 皆无则 undefined（real 落既有「会话上下文缺失」错误区、不回落本地表）；
 * 壳层切仓即以新仓 ID 重载目录/库存行与弃置队列（处置状态集为租户维度、
 * 不随仓重载）。mock 语义不变。
 */
const currentWarehouseId = computed<number | undefined>(() => sessionContext().warehouseId)
const warehouseTz = computed(
  () =>
    session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode)?.timeZone ??
    'UTC',
)
const operator = session.result?.profile.displayName ?? '仓库操作员A'

function warehouseIdOrError(setError: (text: string) => void): number | null {
  const warehouseId = currentWarehouseId.value
  if (warehouseId === undefined) {
    setError('会话上下文缺失：会话装配无当前仓 warehouseId（请重新登录），无法加载次品处理数据')
    return null
  }
  return warehouseId
}

function errorText(error: unknown): string {
  return pageErrorText(error)
}

function fmt(iso: string | null): string {
  return iso ? formatDateTimeInTimeZone(iso, warehouseTz.value) : '—'
}

// ---------------------------------------------------------------------------
// 处置状态配置
// ---------------------------------------------------------------------------

const states = ref<DispositionStateDto[]>(
  realMode ? [] : MOCK_DISPOSITION_STATES.map((s) => ({ ...s })),
)
const statesError = ref('')
/** 适用面筛选：'' = 全部两面；real 模式经后端 ?scope= 筛选、mock 本地过滤 */
const stateScopeFilter = ref<DispositionScope | ''>('')
const visibleStates = computed(() =>
  realMode
    ? states.value
    : states.value.filter((s) => !stateScopeFilter.value || s.scope === stateScopeFilter.value),
)

async function loadStates() {
  const isCurrentLoadStates = loadStatesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  try {
    states.value = await listDispositionStates(getApiClient(), stateScopeFilter.value || undefined)
    if (!isCurrentLoadStates()) return
    statesError.value = ''
  } catch (error) {
    if (!isCurrentLoadStates()) return
    statesError.value = `处置状态加载失败：${errorText(error)}`
  }
}

function onStateScopeFilterChange() {
  if (realMode) void loadStates()
}

const SCOPE_OPTIONS = (Object.keys(DISPOSITION_SCOPE_LABELS) as DispositionScope[]).map(
  (value) => ({ value, label: DISPOSITION_SCOPE_LABELS[value] }),
)

const ACTION_OPTIONS = (Object.keys(DISPOSITION_ACTION_TYPE_LABELS) as DispositionActionType[]).map(
  (value) => ({ value, label: DISPOSITION_ACTION_TYPE_LABELS[value] }),
)
const TARGET_OPTIONS = (Object.keys(DISPOSITION_TARGET_PART_LABELS) as DispositionTargetPart[]).map(
  (value) => ({ value, label: DISPOSITION_TARGET_PART_LABELS[value] }),
)

const createDialog = ref(false)
const createError = ref('')
const createForm = reactive({
  code: '',
  name: '',
  actionType: 'PUTAWAY_DEFECTIVE' as DispositionActionType,
  targetPart: 'DEFECTIVE' as DispositionTargetPart,
  scope: 'RETURN_LINE' as DispositionScope,
  billingAction: '',
  destinationRequired: false,
  sortOrder: 4,
})

// 深挖二十六轮：新增处置状态弹窗脏守卫（tracker+离开+关闭路；createError 不入快照）
const {
  markClean: markCreateClean,
  onClosed: onCreateClosed,
  beforeClose: createBeforeClose,
  saving: createSaving,
  runSaving: runCreateSaving,
  requestClose: requestCloseCreate,
} = useDirtyFormDialog(() => (createDialog.value ? { ...createForm } : null), {
  leave: 'wms-disposition-state-create-dirty-leave-dialog',
  close: 'wms-disposition-state-create-dirty-close-dialog',
})

function openStateCreate() {
  Object.assign(createForm, {
    code: '',
    name: '',
    actionType: 'PUTAWAY_DEFECTIVE',
    targetPart: 'DEFECTIVE',
    // 自某面筛选下打开新增时，默认建在该面（仍可改选）
    scope: stateScopeFilter.value || 'RETURN_LINE',
    billingAction: '',
    destinationRequired: false,
    sortOrder: states.value.length + 1,
  })
  createError.value = ''
  createDialog.value = true
  markCreateClean()
}

/** 适用面切换：异常件面无正/次品清点分流，适用部分随面固定为次品部分 */
function onCreateScopeChange(scope: DispositionScope) {
  if (scope === 'EXCEPTION_PARCEL') createForm.targetPart = 'DEFECTIVE'
}

// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitStateCreate() {
  await runCreateSaving(async () => {
    await submitStateCreateInner()
  })
}
async function submitStateCreateInner() {
  createError.value = ''
  const payload = {
    code: createForm.code.trim(),
    name: createForm.name,
    actionType: createForm.actionType,
    targetPart: createForm.targetPart,
    scope: createForm.scope,
    billingAction: createForm.billingAction.trim() || null,
    destinationRequired: createForm.destinationRequired,
    sortOrder: createForm.sortOrder,
  }
  if (realMode) {
    try {
      const created = await createDispositionState(getApiClient(), payload)
      if (stateScopeFilter.value && created.scope !== stateScopeFilter.value) {
        // 当前筛选面与新建状态不同面：按筛选口径重拉，不把异面状态混入列表
        await loadStates()
      } else {
        states.value = [...states.value, created].sort(
          (a, b) => a.sortOrder - b.sortOrder || a.id - b.id,
        )
      }
      ElMessage.success(`处置状态「${created.name}（${created.code}）」已新增`)
      markCreateClean()
      createDialog.value = false
    } catch (error) {
      createError.value = errorText(error)
    }
    return
  }
  const res = createDispositionStateLocal(states.value, payload, {
    nextId: Math.max(0, ...states.value.map((s) => s.id)) + 1,
  })
  if (!res.ok || !res.value) {
    createError.value = `${pageErrorText(res)}`
    return
  }
  states.value = [...states.value, res.value].sort(
    (a, b) => a.sortOrder - b.sortOrder || a.id - b.id,
  )
  ElMessage.success(`处置状态「${res.value.name}（${res.value.code}）」已新增`)
  markCreateClean()
  createDialog.value = false
}

const editDialog = ref(false)
const editError = ref('')
const editTarget = ref<DispositionStateDto | null>(null)
const editForm = reactive({
  name: '',
  billingAction: '',
  destinationRequired: false,
  sortOrder: 0,
  enabled: true,
})

// 深挖二十六轮：编辑处置状态弹窗脏守卫（editTarget/editError 不入快照）
const {
  markClean: markEditClean,
  onClosed: onEditClosed,
  beforeClose: editBeforeClose,
  saving: editSaving,
  runSaving: runEditSaving,
  requestClose: requestCloseEdit,
} = useDirtyFormDialog(() => (editDialog.value ? { ...editForm } : null), {
  leave: 'wms-disposition-state-edit-dirty-leave-dialog',
  close: 'wms-disposition-state-edit-dirty-close-dialog',
})

function openStateEdit(row: DispositionStateDto) {
  editTarget.value = row
  Object.assign(editForm, {
    name: row.name,
    billingAction: row.billingAction ?? '',
    destinationRequired: row.destinationRequired,
    sortOrder: row.sortOrder,
    enabled: row.enabled,
  })
  editError.value = ''
  editDialog.value = true
  markEditClean()
}

// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitStateEdit() {
  await runEditSaving(async () => {
    await submitStateEditInner()
  })
}
async function submitStateEditInner() {
  const target = editTarget.value
  if (!target) return
  editError.value = ''
  const patch = {
    name: editForm.name,
    billingAction: editForm.billingAction,
    destinationRequired: editForm.destinationRequired,
    sortOrder: editForm.sortOrder,
    enabled: editForm.enabled,
  }
  if (realMode) {
    try {
      const saved = await updateDispositionState(getApiClient(), target.id, patch)
      states.value = states.value.map((s) => (s.id === saved.id ? saved : s))
      ElMessage.success(`处置状态「${saved.name}（${saved.code}）」已保存`)
      markEditClean()
      editDialog.value = false
    } catch (error) {
      editError.value = errorText(error)
    }
    return
  }
  const res = updateDispositionStateLocal(states.value, target.id, patch)
  if (!res.ok || !res.value) {
    editError.value = `${pageErrorText(res)}`
    return
  }
  states.value = states.value.map((s) =>
    s.id === res.value?.id ? (res.value as DispositionStateDto) : s,
  )
  ElMessage.success(`处置状态「${res.value.name}（${res.value.code}）」已保存`)
  markEditClean()
  editDialog.value = false
}

async function toggleStateEnabled(row: DispositionStateDto, next: boolean) {
  if (realMode) {
    try {
      const saved = await updateDispositionState(getApiClient(), row.id, { enabled: next })
      states.value = states.value.map((s) => (s.id === saved.id ? saved : s))
      statesError.value = ''
    } catch (error) {
      statesError.value = `处置状态启停失败：${errorText(error)}`
    }
    return
  }
  const res = updateDispositionStateLocal(states.value, row.id, { enabled: next })
  if (!res.ok || !res.value) {
    statesError.value = `${pageErrorText(res)}`
    return
  }
  states.value = states.value.map((s) =>
    s.id === res.value?.id ? (res.value as DispositionStateDto) : s,
  )
}

// ---------------------------------------------------------------------------
// 次品弃置单：申请行（次品库存行）与目录
// ---------------------------------------------------------------------------

/** mock 演示补充次品行（与 MOCK_ADJUSTABLE_ROWS 同客户同仓，承接申请演示） */
const MOCK_EXTRA_DEFECTIVE_ROW: AdjustableInventoryRow = {
  id: 4,
  customerId: 11,
  customerCode: '5PAE001',
  warehouseId: 21,
  productId: 32,
  sku: 'MUSETESTSKU02-BIG',
  locationId: 102,
  locationCode: 'MUSEKW02',
  batchNo: '2026-12-05',
  quality: 'DEFECTIVE',
  qtyTotal: 3,
  qtyAvailable: 3,
  qtyLocked: 0,
  hasTransactions: true,
}

const mockRows = ref<AdjustableInventoryRow[]>([
  ...MOCK_ADJUSTABLE_ROWS.map((r) => ({ ...r })),
  { ...MOCK_EXTRA_DEFECTIVE_ROW },
])
const realRows = ref<LocationStockRecord[]>([])
const defectiveRows = computed(() =>
  (realMode ? realRows.value : mockRows.value).filter(
    (r) => r.quality === 'DEFECTIVE' && r.qtyAvailable > 0,
  ),
)

const customerDirectory = ref<Map<number, string>>(new Map())
const skuDirectory = ref<Map<number, string>>(new Map())
const locationDirectory = ref<Map<number, string>>(new Map())

function mockDirectories() {
  customerDirectory.value = new Map([[11, '5PAE001']])
  skuDirectory.value = new Map([
    [31, 'MUSETESTSKU01'],
    [32, 'MUSETESTSKU02-BIG'],
  ])
  locationDirectory.value = new Map([
    [101, 'MUSEKW01'],
    [102, 'MUSEKW02'],
  ])
}

const stockError = ref('')
/** 深挖二十二轮：客户/产品/库位目录失败独立收集落次品库存错误区，刷新失败保留旧目录 */
const directoryErrors = ref<Record<string, string>>({})
const directoryError = computed(() => Object.values(directoryErrors.value).join('；'))
function setDirectoryError(key: string, message: string | null) {
  const next = { ...directoryErrors.value }
  if (message) next[key] = message
  else delete next[key]
  directoryErrors.value = next
}
const locationEntries = ref<LocationDirectoryEntryDto[]>([])
async function loadDisposalSupport() {
  const isCurrentLoadDisposalSupport = loadDisposalSupportSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const warehouseId = currentWarehouseId.value
  if (warehouseId === undefined) return
  const client = getApiClient()
  // 深挖十九轮：次品库存行加载失败明示（此前 catch null 呈空表，
  // 与「无次品库存」不可区分）
  const [customers, products, locations, page] = await Promise.all([
    listWmsCustomers(client).catch((error: unknown) => {
      setDirectoryError('customers', `客户目录加载失败：${errorText(error)}`)
      return null
    }),
    listWmsProducts(client, warehouseId).catch((error: unknown) => {
      setDirectoryError('products', `产品目录加载失败：${errorText(error)}`)
      return null
    }),
    listWmsLocations(client, warehouseId).catch((error: unknown) => {
      setDirectoryError('locations', `库位目录加载失败：${errorText(error)}`)
      return null
    }),
    // 深挖三十轮：库存行选择器逐页拉全（固定 200 丢 total 会误判无次品行）
    (async () => {
      const items: Awaited<ReturnType<typeof listWmsLocationStock>>['items'] = []
      let total = Number.POSITIVE_INFINITY
      for (let pageNo = 0; items.length < total; pageNo += 1) {
        const page = await listWmsLocationStock(client, {
          warehouseId,
          page: pageNo,
          size: 200,
        })
        total = page.total
        items.push(...page.items)
        if (page.items.length === 0) break
      }
      return { items, total }
    })().catch((error) => {
      stockError.value = `次品库存行加载失败（空表不代表无次品）：${errorText(error)}`
      return null
    }),
  ])
  if (!isCurrentLoadDisposalSupport()) return
  if (page) stockError.value = ''
  if (customers) {
    customerDirectory.value = customerCodeDirectory(customers)
    setDirectoryError('customers', null)
  }
  if (products) {
    skuDirectory.value = productSkuDirectory(products)
    setDirectoryError('products', null)
  }
  if (locations) {
    locationDirectory.value = locationCodeDirectory(locations)
    locationEntries.value = locations
    setDirectoryError('locations', null)
  }
  const locationById = new Map((locations ?? locationEntries.value).map((e) => [e.id, e] as const))
  // 库存面失败保留旧行（错误已明示），不以空表冒充无次品
  if (page) {
    realRows.value = page.items.map((dto) =>
      locationStockFromDto(dto, {
        customerCodeById: customerDirectory.value,
        skuByProductId: skuDirectory.value,
        locationById,
      }),
    )
  }
}

function rowLabel(row: LocationStockRecord | AdjustableInventoryRow): string {
  const batch = row.batchNo ? ` · 批次 ${row.batchNo}` : ''
  return `${row.sku} · ${row.locationCode}${batch} · 次品可用 ${row.qtyAvailable}`
}

// ---------------------------------------------------------------------------
// 次品弃置单：申请
// ---------------------------------------------------------------------------

const applyForm = reactive({
  inventoryId: undefined as number | undefined,
  qty: 1,
  destination: '',
  remark: '',
  confirmed: false,
})
const applyError = ref('')
const applyResult = ref('')

async function submitApplication() {
  applyError.value = ''
  applyResult.value = ''
  if (applyForm.inventoryId === undefined) {
    applyError.value = '请选择次品库存行后申请'
    return
  }
  const payload = {
    inventoryId: applyForm.inventoryId,
    qty: applyForm.qty,
    destination: applyForm.destination,
    remark: applyForm.remark.trim() || null,
    confirmed: applyForm.confirmed,
  }
  if (realMode) {
    try {
      const dto = await requestDefectiveDisposal(getApiClient(), payload)
      applyResult.value =
        dto.status === 'PENDING_APPROVAL'
          ? `弃置申请已提交：${dto.docNo}（待审批，弃置去向：${dto.destination}）`
          : `已回既有弃置单：${dto.docNo}（${DEFECTIVE_DISPOSAL_STATUS_LABELS[dto.status]}）`
      ElMessage.success('弃置申请已提交，进入待审批')
      applyForm.confirmed = false
      await loadDisposals()
    } catch (error) {
      applyError.value = errorText(error)
    }
    return
  }
  const nextId = Math.max(0, ...mockDisposals.value.map((d) => d.id)) + 1
  const res = requestDefectiveDisposalLocal(mockRows.value, mockDisposals.value, payload, {
    nextId,
    docNo: `DSP${String(nextId).padStart(8, '0')}`,
    operator,
    nowIso: new Date().toISOString(),
  })
  if (!res.ok || !res.value) {
    applyError.value = `${pageErrorText(res)}`
    return
  }
  if (!mockDisposals.value.some((d) => d.id === res.value?.id)) {
    mockDisposals.value = [res.value, ...mockDisposals.value]
  }
  applyResult.value = `弃置申请已提交：${res.value.docNo}（待审批，弃置去向：${res.value.destination}）`
  ElMessage.success('弃置申请已提交，进入待审批')
  applyForm.confirmed = false
}

// ---------------------------------------------------------------------------
// 次品弃置单：队列 / 详情 / 审批
// ---------------------------------------------------------------------------

const mockDisposals = ref<DefectiveDisposalDto[]>(MOCK_DEFECTIVE_DISPOSALS.map((d) => ({ ...d })))
const realDisposals = ref<DefectiveDisposalRecord[]>([])
const queueStatus = ref<DefectiveDisposalStatus | ''>('')
const queueError = ref('')

const mockDisposalRecords = computed<DefectiveDisposalRecord[]>(() =>
  mockDisposals.value.map((dto) =>
    defectiveDisposalFromDto(dto, {
      customerCodeById: customerDirectory.value,
      skuByProductId: skuDirectory.value,
      locationCodeById: locationDirectory.value,
    }),
  ),
)
const disposalRecords = computed(() =>
  realMode
    ? realDisposals.value
    : mockDisposalRecords.value.filter((d) => !queueStatus.value || d.status === queueStatus.value),
)

async function loadDisposals() {
  const isCurrentLoadDisposals = loadDisposalsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) {
    // mock 模式状态筛选为本地计算（disposalRecords），查询按钮只清错误区
    queueError.value = ''
    return
  }
  const warehouseId = warehouseIdOrError((t) => (queueError.value = t))
  if (warehouseId === null) return
  try {
    const dtos = await listDefectiveDisposals(
      getApiClient(),
      warehouseId,
      queueStatus.value || undefined,
    )
    if (!isCurrentLoadDisposals()) return
    realDisposals.value = dtos.map((dto) =>
      defectiveDisposalFromDto(dto, {
        customerCodeById: customerDirectory.value,
        skuByProductId: skuDirectory.value,
        locationCodeById: locationDirectory.value,
      }),
    )
    queueError.value = ''
  } catch (error) {
    if (!isCurrentLoadDisposals()) return
    queueError.value = `弃置单列表加载失败：${errorText(error)}`
  }
}

const detailDrawer = ref(false)
const detail = ref<DefectiveDisposalRecord | null>(null)
const detailError = ref('')

async function openDetail(row: DefectiveDisposalRecord) {
  const isCurrentOpenDetail = openDetailSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  detailError.value = ''
  detail.value = row
  detailDrawer.value = true
  if (realMode) {
    try {
      const dto = await getDefectiveDisposal(getApiClient(), row.id)
      detail.value = defectiveDisposalFromDto(dto, {
        customerCodeById: customerDirectory.value,
        skuByProductId: skuDirectory.value,
        locationCodeById: locationDirectory.value,
      })
    } catch (error) {
      if (!isCurrentOpenDetail()) return
      detailError.value = errorText(error)
    }
  }
  if (!isCurrentOpenDetail()) return
}

async function decideDisposal(row: DefectiveDisposalRecord, decision: 'approve' | 'reject') {
  queueError.value = ''
  if (realMode) {
    try {
      const dto =
        decision === 'approve'
          ? await approveDefectiveDisposal(getApiClient(), row.id)
          : await rejectDefectiveDisposal(getApiClient(), row.id)
      ElMessage.success(
        decision === 'approve'
          ? `弃置单 ${dto.docNo} 已执行（费用单 ${dto.feeDocNo ?? '—'}）`
          : `弃置单 ${dto.docNo} 已驳回（库存不动）`,
      )
      await loadDisposals()
      await loadDisposalSupport()
      if (detail.value?.id === row.id) {
        detail.value = defectiveDisposalFromDto(dto, {
          customerCodeById: customerDirectory.value,
          skuByProductId: skuDirectory.value,
          locationCodeById: locationDirectory.value,
        })
      }
    } catch (error) {
      queueError.value = errorText(error)
    }
    return
  }
  if (decision === 'approve') {
    const res = approveDefectiveDisposalLocal(mockDisposals.value, mockRows.value, row.id, {
      approver: '仓库主管B',
      feeDocNo: `TR#${new Date().toISOString().slice(0, 10).replaceAll('-', '')}${String(row.id).padStart(4, '0')}`,
      nowIso: new Date().toISOString(),
    })
    if (!res.ok || !res.value) {
      queueError.value = `${pageErrorText(res)}`
      return
    }
    mockDisposals.value = mockDisposals.value.map((d) =>
      d.id === res.value?.disposal.id ? (res.value?.disposal as DefectiveDisposalDto) : d,
    )
    mockRows.value = mockRows.value.map((r) =>
      r.id === res.value?.row.id ? (res.value?.row as AdjustableInventoryRow) : r,
    )
    ElMessage.success(
      `弃置单 ${res.value.disposal.docNo} 已执行（费用单 ${res.value.disposal.feeDocNo}）`,
    )
    if (detail.value?.id === row.id) {
      detail.value = mockDisposalRecords.value.find((d) => d.id === row.id) ?? detail.value
    }
    return
  }
  const res = rejectDefectiveDisposalLocal(mockDisposals.value, row.id, { approver: '仓库主管B' })
  if (!res.ok || !res.value) {
    queueError.value = `${pageErrorText(res)}`
    return
  }
  mockDisposals.value = mockDisposals.value.map((d) =>
    d.id === res.value?.id ? (res.value as DefectiveDisposalDto) : d,
  )
  ElMessage.success(`弃置单 ${res.value.docNo} 已驳回（库存不动）`)
  if (detail.value?.id === row.id) {
    detail.value = mockDisposalRecords.value.find((d) => d.id === row.id) ?? detail.value
  }
}

onMounted(() => {
  if (realMode) {
    void loadStates()
    void (async () => {
      await loadDisposalSupport()
      await loadDisposals()
    })()
  } else {
    mockDirectories()
  }
})

/** 壳层切仓 → 以新仓装配 ID 重载目录/库存行与弃置队列（real；mock 语义不变） */
watch(
  () => session.currentWarehouseCode,
  () => {
    if (!realMode) return
    void (async () => {
      await loadDisposalSupport()
      await loadDisposals()
    })()
  },
)
</script>

<template>
  <div>
    <h2 class="page-title">次品处理（{{ session.currentWarehouseCode }}）</h2>
    <el-alert
      v-if="stockError || directoryError"
      type="error"
      :closable="false"
      :title="[stockError, directoryError].filter(Boolean).join('；')"
      data-testid="wms-disposition-stock-error"
      style="margin-bottom: 12px"
    />
    <el-tabs v-model="activeTab" data-testid="wms-disposition-tabs">
      <el-tab-pane label="次品弃置单" name="disposals" data-testid="wms-disposition-tab-disposals">
        <h3 class="section-title">发起弃置申请（库存次品行）</h3>
        <el-form inline class="filter-form">
          <el-form-item label="次品库存行">
            <el-select
              v-model="applyForm.inventoryId"
              data-testid="wms-disposition-apply-row-select"
              placeholder="选择次品库存行"
              style="width: 340px"
            >
              <el-option
                v-for="row in defectiveRows"
                :key="row.id"
                :label="rowLabel(row)"
                :value="row.id"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="弃置数量">
            <el-input-number
              v-model="applyForm.qty"
              data-testid="wms-disposition-apply-qty-input"
              :min="1"
              style="width: 130px"
            />
          </el-form-item>
          <el-form-item label="弃置去向">
            <el-input
              v-model="applyForm.destination"
              data-testid="wms-disposition-apply-destination-input"
              placeholder="必填（弃置必有落点）"
              style="width: 220px"
            />
          </el-form-item>
          <el-form-item label="备注">
            <el-input
              v-model="applyForm.remark"
              data-testid="wms-disposition-apply-remark-input"
              placeholder="可选"
              style="width: 180px"
            />
          </el-form-item>
          <el-form-item label="二次确认">
            <el-checkbox
              v-model="applyForm.confirmed"
              data-testid="wms-disposition-apply-confirm-checkbox"
            >
              已核对次品行、数量与去向，确认提交审批
            </el-checkbox>
          </el-form-item>
          <el-form-item>
            <el-button
              type="primary"
              data-testid="wms-disposition-apply-submit"
              @click="submitApplication"
            >
              提交弃置申请
            </el-button>
          </el-form-item>
        </el-form>
        <el-alert
          v-if="applyError"
          type="error"
          :closable="false"
          :title="applyError"
          data-testid="wms-disposition-apply-error"
          class="load-error"
        />
        <p v-if="applyResult" class="result-panel" data-testid="wms-disposition-apply-result">
          {{ applyResult }}
        </p>
        <p class="note">
          弃置为不可逆操作：未二次确认提交回 DESTRUCTION_APPROVAL_REQUIRED；仅次品行可申请，
          数量不得超次品可用量；同行已有待审批申请时回既有单不重复建。审批执行时复核可用量，
          不足则弃置单保持待审批（不推进、不吞量）。
        </p>

        <h3 class="section-title">弃置单队列</h3>
        <el-form inline class="filter-form">
          <el-form-item label="状态">
            <el-select
              v-model="queueStatus"
              data-testid="wms-disposition-queue-status-select"
              placeholder="全部状态"
              clearable
              style="width: 160px"
            >
              <el-option label="待审批" value="PENDING_APPROVAL" />
              <el-option label="已执行" value="EXECUTED" />
              <el-option label="已驳回" value="REJECTED" />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-button
              type="primary"
              data-testid="wms-disposition-queue-query"
              @click="loadDisposals"
            >
              查询
            </el-button>
          </el-form-item>
        </el-form>
        <el-alert
          v-if="queueError"
          type="error"
          :closable="false"
          :title="queueError"
          data-testid="wms-disposition-queue-error"
          class="load-error"
        />
        <el-table :data="disposalRecords" border data-testid="wms-disposition-queue-table">
          <el-table-column prop="docNo" label="弃置单号" width="140" />
          <el-table-column prop="sku" label="SKU" min-width="150" />
          <el-table-column prop="customerCode" label="客户" width="100" />
          <el-table-column prop="locationCode" label="库位" width="110" />
          <el-table-column prop="qty" label="数量" width="70" />
          <el-table-column prop="destination" label="弃置去向" min-width="160" />
          <el-table-column prop="operator" label="申请人" width="120" />
          <el-table-column label="申请时间" width="170">
            <template #default="{ row }">{{ fmt(row.requestedAt) }}</template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <el-tag
                :type="
                  row.status === 'EXECUTED'
                    ? 'success'
                    : row.status === 'REJECTED'
                      ? 'danger'
                      : 'warning'
                "
              >
                {{
                  DEFECTIVE_DISPOSAL_STATUS_LABELS[row.status as DefectiveDisposalStatus] ??
                  row.status
                }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="弃置费用单" width="170">
            <template #default="{ row }">{{ row.feeDocNo ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="操作" width="210">
            <template #default="{ row }">
              <el-button
                size="small"
                :data-testid="`wms-disposition-row-detail-${row.docNo}`"
                @click="openDetail(row)"
              >
                详情
              </el-button>
              <template v-if="row.status === 'PENDING_APPROVAL'">
                <el-button
                  size="small"
                  type="primary"
                  :data-testid="`wms-disposition-row-approve-${row.docNo}`"
                  @click="decideDisposal(row, 'approve')"
                >
                  审批执行
                </el-button>
                <el-button
                  size="small"
                  :data-testid="`wms-disposition-row-reject-${row.docNo}`"
                  @click="decideDisposal(row, 'reject')"
                >
                  驳回
                </el-button>
              </template>
            </template>
          </el-table-column>
        </el-table>
        <p class="note">
          待审批列表即弃置队列（异常必有落点）：审批执行同事务出仓并生成弃置费用单、单号回填本表；
          驳回后库存不动。
        </p>
      </el-tab-pane>

      <el-tab-pane label="处置状态配置" name="states" data-testid="wms-disposition-tab-states">
        <div class="toolbar">
          <el-button
            type="primary"
            data-testid="wms-disposition-states-create"
            @click="openStateCreate"
          >
            新增处置状态
          </el-button>
          <el-select
            v-model="stateScopeFilter"
            data-testid="wms-disposition-states-scope-filter"
            placeholder="全部适用面"
            clearable
            style="width: 170px; margin-left: 12px"
            @change="onStateScopeFilterChange"
          >
            <el-option
              v-for="opt in SCOPE_OPTIONS"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
        </div>
        <el-alert
          v-if="statesError"
          type="error"
          :closable="false"
          :title="statesError"
          data-testid="wms-disposition-states-error"
          class="load-error"
        />
        <el-table :data="visibleStates" border data-testid="wms-disposition-states-table">
          <el-table-column prop="sortOrder" label="排序" width="70" />
          <el-table-column prop="code" label="状态代码" width="170" />
          <el-table-column prop="name" label="状态名称" min-width="130" />
          <el-table-column label="适用面" width="110">
            <template #default="{ row }">
              {{ DISPOSITION_SCOPE_LABELS[row.scope as DispositionScope] ?? row.scope }}
            </template>
          </el-table-column>
          <el-table-column label="落点动作" width="150">
            <template #default="{ row }">
              {{
                DISPOSITION_ACTION_TYPE_LABELS[row.actionType as DispositionActionType] ??
                row.actionType
              }}
            </template>
          </el-table-column>
          <el-table-column label="适用部分" width="100">
            <template #default="{ row }">
              {{
                DISPOSITION_TARGET_PART_LABELS[row.targetPart as DispositionTargetPart] ??
                row.targetPart
              }}
            </template>
          </el-table-column>
          <el-table-column label="计费动作标识" width="150">
            <template #default="{ row }">{{ row.billingAction ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="去向必填" width="90">
            <template #default="{ row }">{{ row.destinationRequired ? '是' : '否' }}</template>
          </el-table-column>
          <el-table-column label="来源" width="80">
            <template #default="{ row }">{{ row.builtIn ? '内置' : '自定义' }}</template>
          </el-table-column>
          <el-table-column label="启用" width="80">
            <template #default="{ row }">
              <el-switch
                :model-value="row.enabled"
                :data-testid="`wms-disposition-states-row-enabled-${row.code}`"
                @change="(next: boolean) => toggleStateEnabled(row, next)"
              />
            </template>
          </el-table-column>
          <el-table-column label="操作" width="90">
            <template #default="{ row }">
              <el-button
                link
                type="primary"
                :data-testid="`wms-disposition-states-row-edit-${row.code}`"
                @click="openStateEdit(row)"
              >
                编辑
              </el-button>
            </template>
          </el-table-column>
        </el-table>
        <p class="note">
          状态代码（大写蛇形）、落点动作、适用部分与适用面建后不可变；名称、计费动作标识、去向必填、排序与
          启停可编辑。两面子集互不串扰：退货面状态只用于退件次品核查处置、异常件面状态只用于
          异常件处理页确认处置；建态适配——移除异常恢复（RESTORE）仅异常件面、正品上架
          （PUTAWAY_POSITIVE）仅退货面、异常件面适用部分固定次品部分，不适配提交即原文拦截。
          计费动作标识与费用项 DISPOSITION_QTY 的 dispositionAction 对应，处置事实
          按标识发出、价格表按标识计价（异常件面内置四态计费标识为空，与数据化前零计费等价）。
        </p>
      </el-tab-pane>
    </el-tabs>

    <!-- 弃置单详情 -->
    <el-drawer
      v-model="detailDrawer"
      title="弃置单详情"
      size="520px"
      data-testid="wms-disposition-detail-drawer"
    >
      <el-alert
        v-if="detailError"
        type="error"
        :closable="false"
        :title="detailError"
        data-testid="wms-disposition-detail-error"
        class="load-error"
      />
      <el-descriptions v-if="detail" :column="1" border data-testid="wms-disposition-detail">
        <el-descriptions-item label="弃置单号">{{ detail.docNo }}</el-descriptions-item>
        <el-descriptions-item label="状态">
          {{ DEFECTIVE_DISPOSAL_STATUS_LABELS[detail.status] ?? detail.status }}
        </el-descriptions-item>
        <el-descriptions-item label="SKU">{{ detail.sku }}</el-descriptions-item>
        <el-descriptions-item label="客户">{{ detail.customerCode }}</el-descriptions-item>
        <el-descriptions-item label="库位">{{ detail.locationCode }}</el-descriptions-item>
        <el-descriptions-item label="库存行 ID">{{ detail.inventoryId }}</el-descriptions-item>
        <el-descriptions-item label="弃置数量">{{ detail.qty }}</el-descriptions-item>
        <el-descriptions-item label="弃置去向">{{ detail.destination }}</el-descriptions-item>
        <el-descriptions-item label="备注">{{ detail.remark ?? '—' }}</el-descriptions-item>
        <el-descriptions-item label="申请人">{{ detail.operator }}</el-descriptions-item>
        <el-descriptions-item label="申请时间">{{ fmt(detail.requestedAt) }}</el-descriptions-item>
        <el-descriptions-item label="审批人">{{ detail.approver ?? '—' }}</el-descriptions-item>
        <el-descriptions-item label="执行时间">{{ fmt(detail.executedAt) }}</el-descriptions-item>
        <el-descriptions-item label="弃置费用单">{{ detail.feeDocNo ?? '—' }}</el-descriptions-item>
      </el-descriptions>
      <div v-if="detail && detail.status === 'PENDING_APPROVAL'" class="drawer-actions">
        <el-button
          type="primary"
          data-testid="wms-disposition-detail-approve"
          @click="decideDisposal(detail, 'approve')"
        >
          审批执行
        </el-button>
        <el-button
          data-testid="wms-disposition-detail-reject"
          @click="decideDisposal(detail, 'reject')"
        >
          驳回
        </el-button>
      </div>
    </el-drawer>

    <!-- 新增处置状态 -->
    <el-dialog
      v-model="createDialog"
      title="新增处置状态"
      width="560px"
      data-testid="wms-disposition-state-create-dialog"
      :before-close="createBeforeClose"
      @closed="onCreateClosed"
    >
      <el-form :model="createForm" label-width="110px">
        <el-form-item label="状态代码">
          <el-input
            v-model="createForm.code"
            data-testid="wms-disposition-state-create-code-input"
            placeholder="大写蛇形，如 DEFECTIVE_STOCK"
          />
        </el-form-item>
        <el-form-item label="状态名称">
          <el-input
            v-model="createForm.name"
            data-testid="wms-disposition-state-create-name-input"
          />
        </el-form-item>
        <el-form-item label="适用面">
          <el-select
            v-model="createForm.scope"
            data-testid="wms-disposition-state-create-scope-select"
            @change="onCreateScopeChange"
          >
            <el-option
              v-for="opt in SCOPE_OPTIONS"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
          <p class="note" style="margin: 4px 0 0">
            建后不可变；异常件面无正/次品清点分流，适用部分固定次品部分。
          </p>
        </el-form-item>
        <el-form-item label="落点动作">
          <el-select
            v-model="createForm.actionType"
            data-testid="wms-disposition-state-create-action-select"
          >
            <el-option
              v-for="opt in ACTION_OPTIONS"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
          <p class="note" style="margin: 4px 0 0">
            适配矩阵：移除异常恢复仅异常件面、正品上架仅退货面，不适配提交即原文拦截。
          </p>
        </el-form-item>
        <el-form-item label="适用部分">
          <el-select
            v-model="createForm.targetPart"
            data-testid="wms-disposition-state-create-target-select"
            :disabled="createForm.scope === 'EXCEPTION_PARCEL'"
          >
            <el-option
              v-for="opt in TARGET_OPTIONS"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="计费动作标识">
          <el-input
            v-model="createForm.billingAction"
            data-testid="wms-disposition-state-create-billing-input"
            placeholder="可空；如 DISPOSED_QTY"
          />
        </el-form-item>
        <el-form-item label="去向必填">
          <el-switch
            v-model="createForm.destinationRequired"
            data-testid="wms-disposition-state-create-destination-switch"
          />
        </el-form-item>
        <el-form-item label="排序">
          <el-input-number
            v-model="createForm.sortOrder"
            data-testid="wms-disposition-state-create-sort-input"
            :min="0"
          />
        </el-form-item>
      </el-form>
      <el-alert
        v-if="createError"
        type="error"
        :closable="false"
        :title="createError"
        data-testid="wms-disposition-state-create-error"
      />
      <template #footer>
        <el-button
          data-testid="wms-disposition-state-create-cancel"
          @click="requestCloseCreate(() => (createDialog = false))"
        >
          取消
        </el-button>
        <el-button
          type="primary"
          data-testid="wms-disposition-state-create-confirm"
          :loading="createSaving"
          :disabled="createSaving"
          @click="submitStateCreate"
        >
          新增
        </el-button>
      </template>
    </el-dialog>

    <!-- 编辑处置状态 -->
    <el-dialog
      v-model="editDialog"
      title="编辑处置状态"
      width="560px"
      data-testid="wms-disposition-state-edit-dialog"
      :before-close="editBeforeClose"
      @closed="onEditClosed"
    >
      <el-form v-if="editTarget" :model="editForm" label-width="110px">
        <el-form-item label="状态代码">
          <span data-testid="wms-disposition-state-edit-code"
            >{{ editTarget.code }}（建后不可变）</span
          >
        </el-form-item>
        <el-form-item label="落点动作">
          <span>{{ DISPOSITION_ACTION_TYPE_LABELS[editTarget.actionType] }}（建后不可变）</span>
        </el-form-item>
        <el-form-item label="适用部分">
          <span>{{ DISPOSITION_TARGET_PART_LABELS[editTarget.targetPart] }}（建后不可变）</span>
        </el-form-item>
        <el-form-item label="适用面">
          <span data-testid="wms-disposition-state-edit-scope"
            >{{ DISPOSITION_SCOPE_LABELS[editTarget.scope] }}（建后不可变）</span
          >
        </el-form-item>
        <el-form-item label="状态名称">
          <el-input v-model="editForm.name" data-testid="wms-disposition-state-edit-name-input" />
        </el-form-item>
        <el-form-item label="计费动作标识">
          <el-input
            v-model="editForm.billingAction"
            data-testid="wms-disposition-state-edit-billing-input"
            placeholder="可空置（清空即移除标识）"
          />
        </el-form-item>
        <el-form-item label="去向必填">
          <el-switch
            v-model="editForm.destinationRequired"
            data-testid="wms-disposition-state-edit-destination-switch"
          />
        </el-form-item>
        <el-form-item label="排序">
          <el-input-number
            v-model="editForm.sortOrder"
            data-testid="wms-disposition-state-edit-sort-input"
            :min="0"
          />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch
            v-model="editForm.enabled"
            data-testid="wms-disposition-state-edit-enabled-switch"
          />
        </el-form-item>
      </el-form>
      <el-alert
        v-if="editError"
        type="error"
        :closable="false"
        :title="editError"
        data-testid="wms-disposition-state-edit-error"
      />
      <template #footer>
        <el-button
          data-testid="wms-disposition-state-edit-cancel"
          @click="requestCloseEdit(() => (editDialog = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="wms-disposition-state-edit-confirm"
          :loading="editSaving"
          :disabled="editSaving"
          @click="submitStateEdit"
        >
          保存
        </el-button>
      </template>
    </el-dialog>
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
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-top: 10px;
}
.filter-form {
  margin-bottom: 4px;
}
.load-error {
  margin-bottom: 12px;
}
.result-panel {
  border: 1px solid var(--fs-border);
  border-left: 4px solid var(--fs-success);
  background: var(--fs-surface-muted, #f5f7fa);
  padding: 10px 14px;
  margin-bottom: 12px;
}
.toolbar {
  margin-bottom: 12px;
}
.drawer-actions {
  margin-top: 16px;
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
