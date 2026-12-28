<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { confirmBox } from '../confirm'
import {
  abandonIntegrationMessageLocal,
  batchReleaseOrderPoolLocal,
  batchReplayIntegrationMessagesLocal,
  batchResolveIntegrationExceptionsLocal,
  abandonOmpIntegrationMessage,
  batchReleaseOmpOrderPool,
  batchReplayOmpIntegrationMessages,
  batchResolveOmpIntegrationExceptions,
  activateOmpIntegrationConnection,
  approveIntegrationConnectionLocal,
  approveOmpIntegrationConnection,
  changeIntegrationConnectionStatusLocal,
  createIntegrationConnectionLocal,
  createOmpIntegrationConnection,
  disableOmpIntegrationConnection,
  dispatchIntegrationLocal,
  dispatchOmpIntegration,
  FORECAST_POOL_STATUS_LABELS,
  FORECAST_TYPE_LABELS,
  forecastPoolDetailLocal,
  forecastPoolEntryFromDto,
  forecastPoolRejectKindLabel,
  formatDateTimeInTimeZone,
  getApiClient,
  getOmpForecastPoolDetail,
  getOmpOrderPoolDetail,
  INTEGRATION_CONNECTION_STATUS_LABELS,
  INTEGRATION_ENVIRONMENT_LABELS,
  INTEGRATION_EXCEPTION_STATUS_LABELS,
  INTEGRATION_EXCEPTION_TYPE_LABELS,
  INTEGRATION_MESSAGE_DIRECTION_LABELS,
  INTEGRATION_MESSAGE_STATUS_LABELS,
  INTEGRATION_PAIRING_STATUS_LABELS,
  INTEGRATION_PAIRING_TYPE_LABELS,
  integrationConnectionFromDto,
  integrationCredentialFromDto,
  integrationExceptionFromDto,
  integrationClaimState,
  integrationLabel,
  integrationMessageFromDto,
  integrationMockState,
  isForecastPoolRejectable,
  isOrderPoolRejectable,
  isRealApiMode,
  listIntegrationExceptionsLocal,
  listIntegrationMessagesLocal,
  listIntegrationPairingsLocal,
  listOmpCustomers,
  listOmpIntegrationConnections,
  listOmpIntegrationExceptions,
  listOmpIntegrationMessages,
  listOmpIntegrationPairings,
  listForecastPoolLocal,
  listOmpForecastPool,
  listOmpOrderPool,
  listOmpWarehouses,
  listOrderPoolLocal,
  MOCK_INTEGRATION_CUSTOMERS,
  MOCK_INTEGRATION_WAREHOUSES,
  ORDER_POOL_STATUS_LABELS,
  orderPoolDetailLocal,
  orderPoolEntryFromDto,
  orderPoolRejectKindLabel,
  rejectForecastPoolLocal,
  rejectOmpForecastPool,
  rejectOmpOrderPool,
  rejectOrderPoolLocal,
  releaseForecastPoolLocal,
  releaseOmpForecastPool,
  releaseOmpOrderPool,
  releaseOrderPoolLocal,
  replayIntegrationMessageLocal,
  replayOmpIntegrationMessage,
  resolveIntegrationExceptionLocal,
  resolveOmpIntegrationException,
  rotateIntegrationSecretLocal,
  rotateOmpIntegrationSecret,
  suspendOmpIntegrationConnection,
  updateIntegrationConnectionLocal,
  updateOmpIntegrationConnection,
  upsertIntegrationPairingLocal,
  upsertOmpIntegrationPairing,
  type ForecastPoolEntry,
  type ForecastPoolLine,
  type ForecastPoolStatus,
  type ForecastType,
  type IntegrationConnection,
  type IntegrationConnectionStatus,
  type IntegrationCredentialReceipt,
  type IntegrationEnvironment,
  type IntegrationExceptionRecord,
  type IntegrationExceptionStatus,
  type IntegrationMessage,
  type IntegrationPairing,
  type IntegrationPairingType,
  type OrderPoolEntry,
  type OrderPoolLine,
  type OrderPoolStatus,
  type IntegrationBatchResult,
  beginOmpPlatformAuthorization,
  connectOmpPlatformCustomToken,
  connectPlatformCustomTokenLocal,
  PLATFORM_AUTH_METHOD_LABELS,
  beginPlatformAuthorizationLocal,
  changePlatformSyncSettingsLocal,
  confirmOmpPlatformShipment,
  confirmPlatformShipmentLocal,
  createOmpPlatformConnection,
  createPlatformConnectionLocal,
  disconnectOmpPlatformConnection,
  disconnectPlatformConnectionLocal,
  listOmpPlatformConnections,
  listOmpPlatformHealth,
  patrolOmpPlatformHealth,
  listPlatformHealthLocal,
  patrolPlatformHealthLocal,
  platformConnectionHealthFromDto,
  platformExpiryCountdownLabel,
  PLATFORM_HEALTH_LABELS,
  PLATFORM_HEALTH_TAG_TYPES,
  listOmpPlatformLocationMappings,
  listOmpPlatformSkuMappings,
  listOmpPlatformSyncRuns,
  listPlatformConnectionsLocal,
  listPlatformLocationMappingsLocal,
  listPlatformSkuMappingsLocal,
  listPlatformSyncRunsLocal,
  PLATFORM_CODES,
  PLATFORM_CODE_LABELS,
  PLATFORM_CONNECTION_STATUS_LABELS,
  PLATFORM_INVENTORY_MODE_LABELS,
  PLATFORM_MAPPING_STATUS_LABELS,
  PLATFORM_SYNC_RUN_STATUS_LABELS,
  PLATFORM_SYNC_RUN_TYPE_LABELS,
  PLATFORM_THRESHOLD_ACTION_LABELS,
  platformAuthorizationStartFromDto,
  platformConnectionFromDto,
  platformRegistrationProfile,
  platformLocationMappingFromDto,
  platformSkuMappingFromDto,
  platformSyncRunFromDto,
  pullOmpPlatformOrders,
  pullPlatformOrdersLocal,
  pushOmpPlatformInventory,
  pushPlatformInventoryLocal,
  updateOmpPlatformSyncSettings,
  upsertOmpPlatformLocationMapping,
  upsertOmpPlatformSkuMapping,
  upsertPlatformLocationMappingLocal,
  upsertPlatformSkuMappingLocal,
  type PlatformAuthorizationStart,
  type PlatformConnection,
  type PlatformConnectionHealth,
  type PlatformConnectionStatus,
  type PlatformPatrolResult,
  type PlatformInventoryMode,
  type PlatformLocationMapping,
  type PlatformSkuMapping,
  type PlatformSyncRun,
  type PlatformThresholdAction,
  pageErrorText,
  createDirtyTracker,
  settleFaces,
} from '@fleex/shared'
import {
  useDirtyDialogClose,
  useDirtyFormDialog,
  useDirtyLeaveGuard,
  useRequestSeq,
} from '@fleex/ui-shell'
import { session } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadDirectoriesSeq = useRequestSeq()
const loadConnectionsSeq = useRequestSeq()
const loadPairingsSeq = useRequestSeq()
const loadPoolSeq = useRequestSeq()
const openPoolDetailSeq = useRequestSeq()
const loadForecastPoolSeq = useRequestSeq()
const openForecastDetailSeq = useRequestSeq()
const loadExceptionsSeq = useRequestSeq()
const loadMessagesSeq = useRequestSeq()
const loadPlatformConnectionsSeq = useRequestSeq()
const loadPlatformHealthSeq = useRequestSeq()
const loadPlatformRunsSeq = useRequestSeq()
const loadAllSeq = useRequestSeq()

/**
 * 对接管理（工具 · 接口推送记录 OMP-11.7 既有菜单节点落真页；对接一期，
 * 决策 D0015 / 补丁 P0015 / 架构设计 §4.1 运维面，契约 OMP v1.0.28）：
 * 连接（登记待审核→运营审核开通签发凭证，secret 明文仅回执弹窗出现
 * 一次、列表永不回显；暂停/恢复/停用/轮换；直通规则/回调地址/仓库
 * 范围维护）/ 配对中心（仓库/渠道/SKU 三件套）/ 订单池（待放行/挂起
 * 待审/放行受阻放行与运营拒绝——原因必填弹窗、终态与已放行拒绝按钮
 * 禁用、holdReason 运营拒绝/摄入拒绝分类呈现）/ 预报池（盘点 A2：
 * 入库/退件预报同池、类型与状态双筛选、类型专属字段呈现、放行回填
 * 核心单据号、运营拒绝同订单池口径）/ 接口异常队列（双落点呈现、出清
 * 留痕）/ 回传消息记录
 * （死信重放/放弃 + 手动冲刷）。校验以后端回执原文为准（real 走
 * ApiError 透传、mock 走 shared 本地引擎同文），错误一律
 * `[code] message` 原样呈现。mock 模式本地状态自洽（种子见 shared
 * integration.ts）。
 */
const realMode = isRealApiMode()
const warehouseTz =
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode)?.timeZone || 'UTC'
const fmtTime = (iso: string | null) => (iso ? formatDateTimeInTimeZone(iso, warehouseTz) : '—')
const operator = computed(() => session.result?.profile.account ?? 'omp-admin')

function errorText(error: unknown): string {
  return pageErrorText(error)
}

const activeTab = ref('connections')
const pageError = ref('')
const mappingsLoadSeq = useRequestSeq()
/** 手动刷新/筛选入口收口（深挖十九轮：裸 load 拒绝未捕获、错误不落区） */
async function manualRefresh(load: () => Promise<void>) {
  pageError.value = ''
  try {
    await load()
  } catch (error) {
    pageError.value = errorText(error)
  }
}

// ---------------------------------------------------------------------------
// 目录（客户/仓库：real 拉列表，mock 用种子目录）
// ---------------------------------------------------------------------------

interface DirectoryOption {
  id: number
  code: string
  name: string
}
const customers = ref<DirectoryOption[]>(realMode ? [] : [...MOCK_INTEGRATION_CUSTOMERS])
const warehouses = ref<DirectoryOption[]>(realMode ? [] : [...MOCK_INTEGRATION_WAREHOUSES])
const customerLabel = (id: number) => {
  const found = customers.value.find((c) => c.id === id)
  return found ? `${found.code} ${found.name}` : `#${id}`
}
const warehouseLabel = (id: number | null) => {
  if (id === null) return '—'
  const found = warehouses.value.find((w) => w.id === id)
  return found ? found.code : `#${id}`
}

async function loadDirectories() {
  const isCurrentLoadDirectories = loadDirectoriesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) return
  const client = getApiClient()
  // 深挖三十一轮：客户/仓库目录分面，一面失败另一面照常+错误明示
  const {
    values: [customerList, warehouseList],
    errors,
  } = await settleFaces([listOmpCustomers(client), listOmpWarehouses(client)], [null, null])
  if (!isCurrentLoadDirectories()) return
  if (customerList)
    customers.value = customerList.map((c) => ({ id: c.id, code: c.code, name: c.name }))
  if (warehouseList)
    warehouses.value = warehouseList.map((w) => ({ id: w.id, code: w.code, name: w.name }))
  if (errors.length)
    pageError.value = `目录加载失败：${errors.map((e) => pageErrorText(e)).join('；')}`
}

// ---------------------------------------------------------------------------
// 连接
// ---------------------------------------------------------------------------

const connections = ref<IntegrationConnection[]>(
  realMode ? [] : integrationMockState().connections.map((c) => ({ ...c })),
)
const connectionStatusFilter = ref<IntegrationConnectionStatus | ''>('')
const visibleConnections = computed(() =>
  connectionStatusFilter.value
    ? connections.value.filter((c) => c.status === connectionStatusFilter.value)
    : connections.value,
)

async function loadConnections() {
  const isCurrentLoadConnections = loadConnectionsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) {
    connections.value = integrationMockState().connections.map((c) => ({ ...c }))
    return
  }
  const list = await listOmpIntegrationConnections(getApiClient())
  if (!isCurrentLoadConnections()) return
  connections.value = list.map(integrationConnectionFromDto)
}

function upsertConnectionRow(conn: IntegrationConnection) {
  const index = connections.value.findIndex((c) => c.id === conn.id)
  if (index >= 0) connections.value.splice(index, 1, { ...conn })
  else connections.value = [{ ...conn }, ...connections.value]
}

// 凭证回执（明文仅此弹窗出现一次，关闭即弃，不落页面状态之外）
const credentialReceipt = ref<IntegrationCredentialReceipt | null>(null)
const credentialDialogVisible = ref(false)

function showCredential(receipt: IntegrationCredentialReceipt) {
  credentialReceipt.value = receipt
  credentialDialogVisible.value = true
  upsertConnectionRow(receipt.connection)
}

function closeCredentialDialog() {
  credentialDialogVisible.value = false
  credentialReceipt.value = null
}

// 登记连接
const createDialogVisible = ref(false)
const createError = ref('')
const createForm = reactive({
  customerId: undefined as number | undefined,
  sourceSystemCode: '',
  environment: 'PRODUCTION' as IntegrationEnvironment,
  warehouseIds: [] as number[],
  directRelease: false,
  callbackUrl: '',
  remark: '',
})

// 深挖二十二轮：登记连接脏守卫——warehouseIds 勾选集快照内排序
// 防换序假脏；与登记平台连接各一条独立守卫
const integrationCreateDirtyTracker = createDirtyTracker<unknown>(null)
function createSnapshot() {
  return { ...createForm, warehouseIds: [...createForm.warehouseIds].sort((a, b) => a - b) }
}
const isCreateDirty = () => integrationCreateDirtyTracker.isDirty(createSnapshot())
useDirtyLeaveGuard(
  () => createDialogVisible.value && isCreateDirty(),
  'omp-integration-create-dirty-leave-dialog',
)
// 深挖二十四轮：关闭路（X/ESC/遮罩/取消）与离开守卫共用裸判定
const {
  beforeClose: createBeforeClose,
  saving: createSaving,
  runSaving: runCreateSaving,
  requestClose: requestCloseCreate,
} = useDirtyDialogClose(isCreateDirty, 'omp-integration-create-dirty-close-dialog')

function openCreateDialog() {
  createError.value = ''
  createForm.customerId = undefined
  createForm.sourceSystemCode = ''
  createForm.environment = 'PRODUCTION'
  createForm.warehouseIds = []
  createForm.directRelease = false
  createForm.callbackUrl = ''
  createForm.remark = ''
  createDialogVisible.value = true
  integrationCreateDirtyTracker.markClean(createSnapshot())
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitCreate(...args: Parameters<typeof submitCreateInner>) {
  await runCreateSaving(async () => {
    await submitCreateInner(...args)
  })
}
async function submitCreateInner() {
  createError.value = ''
  const payload = {
    customerId: createForm.customerId as number,
    sourceSystemCode: createForm.sourceSystemCode,
    environment: createForm.environment,
    warehouseIds: [...createForm.warehouseIds],
    directRelease: createForm.directRelease,
    callbackUrl: createForm.callbackUrl.trim() || null,
    remark: createForm.remark.trim() || null,
  }
  try {
    const conn = realMode
      ? integrationConnectionFromDto(await createOmpIntegrationConnection(getApiClient(), payload))
      : createIntegrationConnectionLocal(payload)
    upsertConnectionRow(conn)
    integrationCreateDirtyTracker.markClean(createSnapshot())
    createDialogVisible.value = false
    ElMessage.success('连接已登记，待运营审核开通')
  } catch (error) {
    createError.value = errorText(error)
  }
}

async function approveConnection(row: IntegrationConnection) {
  pageError.value = ''
  try {
    await confirmBox(
      `审核开通连接「${row.sourceSystemCode}」并签发凭证？Secret 明文仅在回执中出现一次。`,
      '审核开通',
      { testId: 'omp-integration-approve-dialog', type: 'warning' },
    )
  } catch {
    return
  }
  try {
    const receipt = realMode
      ? integrationCredentialFromDto(await approveOmpIntegrationConnection(getApiClient(), row.id))
      : approveIntegrationConnectionLocal(row.id, operator.value)
    showCredential(receipt)
  } catch (error) {
    pageError.value = errorText(error)
  }
}

async function rotateSecret(row: IntegrationConnection) {
  pageError.value = ''
  try {
    await confirmBox(
      `轮换连接「${row.sourceSystemCode}」的凭证？旧 Secret 立即失效，须通知对方更新。`,
      '轮换凭证',
      { testId: 'omp-integration-rotate-secret-dialog', type: 'warning' },
    )
  } catch {
    return
  }
  try {
    const receipt = realMode
      ? integrationCredentialFromDto(await rotateOmpIntegrationSecret(getApiClient(), row.id))
      : rotateIntegrationSecretLocal(row.id)
    showCredential(receipt)
  } catch (error) {
    pageError.value = errorText(error)
  }
}

async function changeConnectionStatus(
  row: IntegrationConnection,
  target: IntegrationConnectionStatus,
  actionLabel: string,
) {
  pageError.value = ''
  if (target === 'DISABLED') {
    try {
      await confirmBox(
        `停用连接「${row.sourceSystemCode}」？停用为终态，凭证立即失效，存量单据仍可查。`,
        '停用连接',
        { testId: 'omp-integration-disable-dialog', type: 'warning' },
      )
    } catch {
      return
    }
  }
  try {
    let conn: IntegrationConnection
    if (realMode) {
      const client = getApiClient()
      const dto =
        target === 'SUSPENDED'
          ? await suspendOmpIntegrationConnection(client, row.id)
          : target === 'ACTIVE'
            ? await activateOmpIntegrationConnection(client, row.id)
            : await disableOmpIntegrationConnection(client, row.id)
      conn = integrationConnectionFromDto(dto)
    } else {
      conn = changeIntegrationConnectionStatusLocal(row.id, target)
    }
    upsertConnectionRow(conn)
    ElMessage.success(`连接已${actionLabel}`)
  } catch (error) {
    pageError.value = errorText(error)
  }
}

// 连接设置（直通/回调/仓库范围）
const settingsDialogVisible = ref(false)
const settingsError = ref('')
const settingsTarget = ref<IntegrationConnection | null>(null)
const settingsForm = reactive({
  directRelease: false,
  callbackUrl: '',
  warehouseIds: [] as number[],
})
// 深挖二十六轮：连接设置弹窗脏守卫（warehouseIds 排序防换序假脏，排除 error/target）
const {
  markClean: markSettingsClean,
  onClosed: onSettingsClosed,
  beforeClose: settingsBeforeClose,
  saving: settingsSaving,
  runSaving: runSettingsSaving,
  requestClose: requestCloseSettings,
} = useDirtyFormDialog(
  () =>
    settingsDialogVisible.value
      ? {
          directRelease: settingsForm.directRelease,
          callbackUrl: settingsForm.callbackUrl,
          warehouseIds: [...settingsForm.warehouseIds].sort((a, b) => a - b),
        }
      : null,
  {
    leave: 'omp-integration-settings-dirty-leave-dialog',
    close: 'omp-integration-settings-dirty-close-dialog',
  },
)

function openSettings(row: IntegrationConnection) {
  settingsError.value = ''
  settingsTarget.value = row
  settingsForm.directRelease = row.directRelease
  settingsForm.callbackUrl = row.callbackUrl ?? ''
  settingsForm.warehouseIds = [...row.warehouseIds]
  settingsDialogVisible.value = true
  markSettingsClean()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitSettings(...args: Parameters<typeof submitSettingsInner>) {
  await runSettingsSaving(async () => {
    await submitSettingsInner(...args)
  })
}
async function submitSettingsInner() {
  if (!settingsTarget.value) return
  settingsError.value = ''
  const payload = {
    directRelease: settingsForm.directRelease,
    callbackUrl: settingsForm.callbackUrl.trim() || null,
    warehouseIds: [...settingsForm.warehouseIds],
  }
  try {
    const conn = realMode
      ? integrationConnectionFromDto(
          await updateOmpIntegrationConnection(getApiClient(), settingsTarget.value.id, payload),
        )
      : updateIntegrationConnectionLocal(settingsTarget.value.id, payload)
    upsertConnectionRow(conn)
    markSettingsClean()
    settingsDialogVisible.value = false
    ElMessage.success('连接设置已更新')
  } catch (error) {
    settingsError.value = errorText(error)
  }
}

// ---------------------------------------------------------------------------
// 配对中心（连接行抽屉）
// ---------------------------------------------------------------------------

const pairingDrawerVisible = ref(false)
const pairingTarget = ref<IntegrationConnection | null>(null)
const pairings = ref<IntegrationPairing[]>([])
const pairingError = ref('')
const pairingForm = reactive({
  pairingType: 'WAREHOUSE' as IntegrationPairingType,
  externalCode: '',
  internalCode: '',
})

async function openPairings(row: IntegrationConnection) {
  pairingTarget.value = row
  pairingError.value = ''
  pairingForm.pairingType = 'WAREHOUSE'
  pairingForm.externalCode = ''
  pairingForm.internalCode = ''
  pairingDrawerVisible.value = true
  await loadPairings()
}

async function loadPairings() {
  const isCurrentLoadPairings = loadPairingsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!pairingTarget.value) return
  try {
    pairings.value = realMode
      ? await listOmpIntegrationPairings(getApiClient(), pairingTarget.value.id)
      : listIntegrationPairingsLocal(pairingTarget.value.id).map((p) => ({ ...p }))
    if (!isCurrentLoadPairings()) return
  } catch (error) {
    if (!isCurrentLoadPairings()) return
    pairingError.value = errorText(error)
  }
}

async function submitPairing() {
  if (!pairingTarget.value) return
  pairingError.value = ''
  const payload = {
    pairingType: pairingForm.pairingType,
    externalCode: pairingForm.externalCode,
    internalCode: pairingForm.internalCode.trim() || null,
  }
  try {
    if (realMode) {
      await upsertOmpIntegrationPairing(getApiClient(), pairingTarget.value.id, payload)
    } else {
      upsertIntegrationPairingLocal(pairingTarget.value.id, payload)
    }
    pairingForm.externalCode = ''
    pairingForm.internalCode = ''
    await loadPairings()
    ElMessage.success('配对已保存')
  } catch (error) {
    pairingError.value = errorText(error)
  }
}

// ---------------------------------------------------------------------------
// 订单池
// ---------------------------------------------------------------------------

const poolStatusFilter = ref<OrderPoolStatus | ''>('')
const poolRows = ref<OrderPoolEntry[]>([])
const poolDetailVisible = ref(false)
const poolDetailEntry = ref<OrderPoolEntry | null>(null)
const poolDetailLines = ref<OrderPoolLine[]>([])
const poolDetailError = ref('')

async function loadPool() {
  const isCurrentLoadPool = loadPoolSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const status = poolStatusFilter.value || undefined
  poolRows.value = realMode
    ? (await listOmpOrderPool(getApiClient(), status)).map(orderPoolEntryFromDto)
    : listOrderPoolLocal(status).map((e) => ({ ...e }))
  if (!isCurrentLoadPool()) return
}

async function openPoolDetail(row: OrderPoolEntry) {
  const isCurrentOpenPoolDetail = openPoolDetailSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  poolDetailError.value = ''
  poolDetailVisible.value = true
  try {
    if (realMode) {
      const detail = await getOmpOrderPoolDetail(getApiClient(), row.id)
      poolDetailEntry.value = orderPoolEntryFromDto(detail.entry)
      poolDetailLines.value = detail.lines
    } else {
      const detail = orderPoolDetailLocal(row.id)
      poolDetailEntry.value = { ...detail.entry }
      poolDetailLines.value = detail.lines.map((l) => ({ ...l }))
    }
    if (!isCurrentOpenPoolDetail()) return
  } catch (error) {
    if (!isCurrentOpenPoolDetail()) return
    poolDetailError.value = errorText(error)
  }
}

async function releasePool(row: OrderPoolEntry) {
  pageError.value = ''
  try {
    const entry = realMode
      ? orderPoolEntryFromDto(await releaseOmpOrderPool(getApiClient(), row.id))
      : { ...releaseOrderPoolLocal(row.id) }
    const index = poolRows.value.findIndex((e) => e.id === entry.id)
    if (index >= 0) poolRows.value.splice(index, 1, entry)
    if (poolDetailEntry.value?.id === entry.id) poolDetailEntry.value = entry
    ElMessage.success(`订单池单 ${entry.docNo} 已放行转出库 ${entry.outboundDocNo ?? ''}`)
  } catch (error) {
    pageError.value = errorText(error)
    // 放行受阻后端已落挂起状态，刷新呈现真实状态与原因
    await loadPool().catch(() => undefined)
  }
}

// 运营拒绝（契约 OMP v1.0.28）：原因必填弹窗，终态不可逆
const poolRejectDialogVisible = ref(false)
const poolRejectTarget = ref<OrderPoolEntry | null>(null)
const poolRejectForm = reactive({ reason: '' })
const poolRejectError = ref('')
// 深挖二十六轮：订单池运营拒绝弹窗脏守卫（只看原因）
const {
  markClean: markPoolRejectClean,
  onClosed: onPoolRejectClosed,
  beforeClose: poolRejectBeforeClose,
  saving: poolRejectSaving,
  runSaving: runPoolRejectSaving,
  requestClose: requestClosePoolReject,
} = useDirtyFormDialog(
  () => (poolRejectDialogVisible.value ? { reason: poolRejectForm.reason } : null),
  {
    leave: 'omp-integration-pool-reject-dirty-leave-dialog',
    close: 'omp-integration-pool-reject-dirty-close-dialog',
  },
)

function openPoolReject(row: OrderPoolEntry) {
  poolRejectTarget.value = row
  poolRejectForm.reason = ''
  poolRejectError.value = ''
  poolRejectDialogVisible.value = true
  markPoolRejectClean()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitPoolReject(...args: Parameters<typeof submitPoolRejectInner>) {
  await runPoolRejectSaving(async () => {
    await submitPoolRejectInner(...args)
  })
}
async function submitPoolRejectInner() {
  if (!poolRejectTarget.value) return
  poolRejectError.value = ''
  try {
    const entry = realMode
      ? orderPoolEntryFromDto(
          await rejectOmpOrderPool(
            getApiClient(),
            poolRejectTarget.value.id,
            poolRejectForm.reason.trim(),
          ),
        )
      : {
          ...rejectOrderPoolLocal(poolRejectTarget.value.id, poolRejectForm.reason, operator.value),
        }
    const index = poolRows.value.findIndex((e) => e.id === entry.id)
    if (index >= 0) poolRows.value.splice(index, 1, entry)
    if (poolDetailEntry.value?.id === entry.id) poolDetailEntry.value = entry
    markPoolRejectClean()
    poolRejectDialogVisible.value = false
    ElMessage.success(`订单池单 ${entry.docNo} 已运营拒绝（终态不可逆）`)
  } catch (error) {
    // 校验/状态冲突原文呈现，弹窗不关闭以便修正原因或核对状态
    poolRejectError.value = errorText(error)
  }
}

// ---------------------------------------------------------------------------
// 预报池（盘点 A2，契约 OMP v1.0.32）
// ---------------------------------------------------------------------------

const forecastStatusFilter = ref<ForecastPoolStatus | ''>('')
const forecastTypeFilter = ref<ForecastType | ''>('')
const forecastRows = ref<ForecastPoolEntry[]>([])
const forecastDetailVisible = ref(false)
const forecastDetailEntry = ref<ForecastPoolEntry | null>(null)
const forecastDetailLines = ref<ForecastPoolLine[]>([])
const forecastDetailError = ref('')

async function loadForecastPool() {
  const isCurrentLoadForecastPool = loadForecastPoolSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const status = forecastStatusFilter.value || undefined
  const forecastType = forecastTypeFilter.value || undefined
  forecastRows.value = realMode
    ? (await listOmpForecastPool(getApiClient(), status, forecastType)).map(
        forecastPoolEntryFromDto,
      )
    : listForecastPoolLocal(status, forecastType).map((e) => ({ ...e }))
  if (!isCurrentLoadForecastPool()) return
}

async function openForecastDetail(row: ForecastPoolEntry) {
  const isCurrentOpenForecastDetail = openForecastDetailSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  forecastDetailError.value = ''
  forecastDetailVisible.value = true
  try {
    if (realMode) {
      const detail = await getOmpForecastPoolDetail(getApiClient(), row.id)
      forecastDetailEntry.value = forecastPoolEntryFromDto(detail.entry)
      forecastDetailLines.value = detail.lines
    } else {
      const detail = forecastPoolDetailLocal(row.id)
      forecastDetailEntry.value = { ...detail.entry }
      forecastDetailLines.value = detail.lines.map((l) => ({ ...l }))
    }
    if (!isCurrentOpenForecastDetail()) return
  } catch (error) {
    if (!isCurrentOpenForecastDetail()) return
    forecastDetailError.value = errorText(error)
  }
}

async function releaseForecast(row: ForecastPoolEntry) {
  pageError.value = ''
  try {
    const entry = realMode
      ? forecastPoolEntryFromDto(await releaseOmpForecastPool(getApiClient(), row.id))
      : { ...releaseForecastPoolLocal(row.id) }
    const index = forecastRows.value.findIndex((e) => e.id === entry.id)
    if (index >= 0) forecastRows.value.splice(index, 1, entry)
    if (forecastDetailEntry.value?.id === entry.id) forecastDetailEntry.value = entry
    ElMessage.success(`预报池单 ${entry.docNo} 已放行转核心单据 ${entry.documentDocNo ?? ''}`)
  } catch (error) {
    pageError.value = errorText(error)
    // 放行受阻后端已落挂起状态，刷新呈现真实状态与原因
    await loadForecastPool().catch(() => undefined)
  }
}

// 运营拒绝预报（契约 OMP v1.0.32）：原因必填弹窗，终态不可逆
const forecastRejectDialogVisible = ref(false)
const forecastRejectTarget = ref<ForecastPoolEntry | null>(null)
const forecastRejectForm = reactive({ reason: '' })
const forecastRejectError = ref('')
// 深挖二十六轮：预报池运营拒绝弹窗脏守卫（只看原因）
const {
  markClean: markForecastRejectClean,
  onClosed: onForecastRejectClosed,
  beforeClose: forecastRejectBeforeClose,
  saving: forecastRejectSaving,
  runSaving: runForecastRejectSaving,
  requestClose: requestCloseForecastReject,
} = useDirtyFormDialog(
  () => (forecastRejectDialogVisible.value ? { reason: forecastRejectForm.reason } : null),
  {
    leave: 'omp-integration-forecast-reject-dirty-leave-dialog',
    close: 'omp-integration-forecast-reject-dirty-close-dialog',
  },
)

function openForecastReject(row: ForecastPoolEntry) {
  forecastRejectTarget.value = row
  forecastRejectForm.reason = ''
  forecastRejectError.value = ''
  forecastRejectDialogVisible.value = true
  markForecastRejectClean()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitForecastReject(...args: Parameters<typeof submitForecastRejectInner>) {
  await runForecastRejectSaving(async () => {
    await submitForecastRejectInner(...args)
  })
}
async function submitForecastRejectInner() {
  if (!forecastRejectTarget.value) return
  forecastRejectError.value = ''
  try {
    const entry = realMode
      ? forecastPoolEntryFromDto(
          await rejectOmpForecastPool(
            getApiClient(),
            forecastRejectTarget.value.id,
            forecastRejectForm.reason.trim(),
          ),
        )
      : {
          ...rejectForecastPoolLocal(
            forecastRejectTarget.value.id,
            forecastRejectForm.reason,
            operator.value,
          ),
        }
    const index = forecastRows.value.findIndex((e) => e.id === entry.id)
    if (index >= 0) forecastRows.value.splice(index, 1, entry)
    if (forecastDetailEntry.value?.id === entry.id) forecastDetailEntry.value = entry
    markForecastRejectClean()
    forecastRejectDialogVisible.value = false
    ElMessage.success(`预报池单 ${entry.docNo} 已运营拒绝（终态不可逆）`)
  } catch (error) {
    // 校验/状态冲突原文呈现，弹窗不关闭以便修正原因或核对状态
    forecastRejectError.value = errorText(error)
  }
}

// ---------------------------------------------------------------------------
// 接口异常队列
// ---------------------------------------------------------------------------

const exceptionStatusFilter = ref<IntegrationExceptionStatus | ''>('OPEN')
const exceptionRows = ref<IntegrationExceptionRecord[]>([])
const resolveDialogVisible = ref(false)
const resolveTarget = ref<IntegrationExceptionRecord | null>(null)
const resolveForm = reactive({ resolution: '' })
const resolveError = ref('')
// 深挖二十六轮：异常出清弹窗脏守卫（只看出清说明）
const {
  markClean: markResolveClean,
  onClosed: onResolveClosed,
  beforeClose: resolveBeforeClose,
  saving: resolveSaving,
  runSaving: runResolveSaving,
  requestClose: requestCloseResolve,
} = useDirtyFormDialog(
  () => (resolveDialogVisible.value ? { resolution: resolveForm.resolution } : null),
  {
    leave: 'omp-integration-resolve-dirty-leave-dialog',
    close: 'omp-integration-resolve-dirty-close-dialog',
  },
)

async function loadExceptions() {
  const isCurrentLoadExceptions = loadExceptionsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const status = exceptionStatusFilter.value || undefined
  exceptionRows.value = realMode
    ? (await listOmpIntegrationExceptions(getApiClient(), status)).map(integrationExceptionFromDto)
    : listIntegrationExceptionsLocal(status).map((e) => ({ ...e }))
  if (!isCurrentLoadExceptions()) return
}

function openResolve(row: IntegrationExceptionRecord) {
  resolveTarget.value = row
  resolveForm.resolution = ''
  resolveError.value = ''
  resolveDialogVisible.value = true
  markResolveClean()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitResolve(...args: Parameters<typeof submitResolveInner>) {
  await runResolveSaving(async () => {
    await submitResolveInner(...args)
  })
}
async function submitResolveInner() {
  if (!resolveTarget.value) return
  resolveError.value = ''
  try {
    if (realMode) {
      await resolveOmpIntegrationException(
        getApiClient(),
        resolveTarget.value.id,
        resolveForm.resolution.trim() || null,
      )
    } else {
      resolveIntegrationExceptionLocal(
        resolveTarget.value.id,
        resolveForm.resolution.trim() || null,
        operator.value,
      )
    }
    markResolveClean()
    resolveDialogVisible.value = false
    ElMessage.success('接口异常已出清')
    // 深挖十九轮：出清已落定，刷新失败落页内错误区（此前写进已关弹窗、无成功提示）
    await manualRefresh(loadExceptions)
  } catch (error) {
    resolveError.value = errorText(error)
  }
}

// ---------------------------------------------------------------------------
// 回传消息记录
// ---------------------------------------------------------------------------

const messageRows = ref<IntegrationMessage[]>([])
const dispatchResult = ref('')
// 深挖三十三轮：认领租约过期判定基准（每次加载消息刷新，不做秒级 tick）
const claimNowMs = ref(Date.now())

async function loadMessages() {
  const isCurrentLoadMessages = loadMessagesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  claimNowMs.value = Date.now()
  messageRows.value = realMode
    ? (await listOmpIntegrationMessages(getApiClient())).map(integrationMessageFromDto)
    : listIntegrationMessagesLocal().map((m) => ({ ...m }))
  if (!isCurrentLoadMessages()) return
}

async function replayMessage(row: IntegrationMessage) {
  pageError.value = ''
  try {
    if (realMode) await replayOmpIntegrationMessage(getApiClient(), row.id)
    else replayIntegrationMessageLocal(row.id)
    await loadMessages()
    ElMessage.success('消息已重放（回待发送）')
  } catch (error) {
    pageError.value = errorText(error)
  }
}

async function abandonMessage(row: IntegrationMessage) {
  pageError.value = ''
  try {
    await confirmBox('确认放弃该回传消息？放弃为出清动作，记录留痕不删除。', '放弃消息', {
      testId: 'omp-integration-abandon-message-dialog',
      type: 'warning',
    })
  } catch {
    return
  }
  try {
    if (realMode) await abandonOmpIntegrationMessage(getApiClient(), row.id)
    else abandonIntegrationMessageLocal(row.id)
    await loadMessages()
    ElMessage.success('消息已放弃')
  } catch (error) {
    pageError.value = errorText(error)
  }
}

async function dispatchMessages() {
  pageError.value = ''
  dispatchResult.value = ''
  try {
    const result = realMode
      ? await dispatchOmpIntegration(getApiClient())
      : dispatchIntegrationLocal()
    dispatchResult.value = `冲刷完成：送达 ${result.sent}，重试 ${result.retried}，死信 ${result.deadLettered}，等待回调地址 ${result.waiting}`
    await loadMessages()
  } catch (error) {
    pageError.value = errorText(error)
  }
}

// ---------------------------------------------------------------------------
// 批量操作（backend §111，契约 OMP v1.0.44）：订单池批量放行 / 异常
// 批量出清 / 消息批量重放。勾选上限 200（后端同口径，超限整批拒绝
// 原文呈现）；逐单结果弹窗明示，部分失败不回滚成功单。
// ---------------------------------------------------------------------------

const poolSelection = ref<OrderPoolEntry[]>([])
const exceptionSelection = ref<IntegrationExceptionRecord[]>([])
const messageSelection = ref<IntegrationMessage[]>([])
const batchResultVisible = ref(false)
const batchResultTitle = ref('')
const batchResult = ref<IntegrationBatchResult | null>(null)
const batchResolveDialogVisible = ref(false)
const batchResolveForm = reactive({ resolution: '' })
const batchResolveError = ref('')
// 深挖二十六轮：批量出清弹窗脏守卫（只看出清说明；batchResult 结果弹窗不接）
const {
  markClean: markBatchResolveClean,
  onClosed: onBatchResolveClosed,
  beforeClose: batchResolveBeforeClose,
  saving: batchResolveSaving,
  runSaving: runBatchResolveSaving,
  requestClose: requestCloseBatchResolve,
} = useDirtyFormDialog(
  () => (batchResolveDialogVisible.value ? { resolution: batchResolveForm.resolution } : null),
  {
    leave: 'omp-integration-exception-batch-dirty-leave-dialog',
    close: 'omp-integration-exception-batch-dirty-close-dialog',
  },
)

function showBatchResult(title: string, result: IntegrationBatchResult) {
  batchResultTitle.value = title
  batchResult.value = result
  batchResultVisible.value = true
}

async function batchReleasePool() {
  pageError.value = ''
  try {
    const ids = poolSelection.value.map((e) => e.id)
    const result = realMode
      ? await batchReleaseOmpOrderPool(getApiClient(), ids)
      : batchReleaseOrderPoolLocal(ids)
    showBatchResult('批量放行结果', result)
    poolSelection.value = []
    await loadPool()
  } catch (error) {
    pageError.value = errorText(error)
  }
}

function openBatchResolve() {
  batchResolveForm.resolution = ''
  batchResolveError.value = ''
  batchResolveDialogVisible.value = true
  markBatchResolveClean()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitBatchResolve(...args: Parameters<typeof submitBatchResolveInner>) {
  await runBatchResolveSaving(async () => {
    await submitBatchResolveInner(...args)
  })
}
async function submitBatchResolveInner() {
  batchResolveError.value = ''
  try {
    const ids = exceptionSelection.value.map((e) => e.id)
    const resolution = batchResolveForm.resolution.trim() || null
    const result = realMode
      ? await batchResolveOmpIntegrationExceptions(getApiClient(), ids, resolution)
      : batchResolveIntegrationExceptionsLocal(ids, resolution, operator.value)
    markBatchResolveClean()
    batchResolveDialogVisible.value = false
    showBatchResult('批量出清结果', result)
    exceptionSelection.value = []
    await manualRefresh(loadExceptions)
  } catch (error) {
    batchResolveError.value = errorText(error)
  }
}

async function batchReplayMessages() {
  pageError.value = ''
  try {
    // 深挖三十二轮：SENDING 认领中不重放（防与在途尝试重复调用），勾选含之则排除并明示
    const ids = messageSelection.value.filter((m) => m.status !== 'SENDING').map((m) => m.id)
    if (ids.length === 0) {
      pageError.value = '勾选消息均为发送中（认领中），不可重放'
      return
    }
    const result = realMode
      ? await batchReplayOmpIntegrationMessages(getApiClient(), ids)
      : batchReplayIntegrationMessagesLocal(ids)
    showBatchResult('批量重放结果', result)
    messageSelection.value = []
    await loadMessages()
  } catch (error) {
    pageError.value = errorText(error)
  }
}

// ---------------------------------------------------------------------------
// 平台连接（D0017 B2，契约 OMP v1.0.37 平台 14 操作）：登记/授权发起/
// 状态/同步设置/映射维护/同步记录/手动拉单·库存回写·发货确认。
// 令牌不回显；未配置凭证后端回 PLATFORM_NOT_CONFIGURED 明示错误原文呈现。
// ---------------------------------------------------------------------------

const platformConnections = ref<PlatformConnection[]>(
  realMode ? [] : listPlatformConnectionsLocal(),
)
const platformStatusFilter = ref<PlatformConnectionStatus | ''>('')
const visiblePlatformConnections = computed(() =>
  platformStatusFilter.value
    ? platformConnections.value.filter((c) => c.status === platformStatusFilter.value)
    : platformConnections.value,
)

async function loadPlatformConnections() {
  const isCurrentLoadPlatformConnections = loadPlatformConnectionsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  platformConnections.value = realMode
    ? (await listOmpPlatformConnections(getApiClient())).map(platformConnectionFromDto)
    : listPlatformConnectionsLocal()
  if (!isCurrentLoadPlatformConnections()) return
  await loadPlatformHealth()
  if (!isCurrentLoadPlatformConnections()) return
}

// 平台连接健康（backend §110）：健康态/到期/处置指引逐连接呈现，手动巡检入口
const platformHealth = ref<PlatformConnectionHealth[]>(realMode ? [] : listPlatformHealthLocal())
const platformHealthById = computed(
  () => new Map(platformHealth.value.map((h) => [h.connectionId, h])),
)
const platformPatrolResult = ref<PlatformPatrolResult | null>(null)

async function loadPlatformHealth() {
  const isCurrentLoadPlatformHealth = loadPlatformHealthSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  platformHealth.value = realMode
    ? (await listOmpPlatformHealth(getApiClient())).map(platformConnectionHealthFromDto)
    : listPlatformHealthLocal()
  if (!isCurrentLoadPlatformHealth()) return
}

async function patrolPlatformHealth() {
  pageError.value = ''
  try {
    platformPatrolResult.value = realMode
      ? await patrolOmpPlatformHealth(getApiClient())
      : patrolPlatformHealthLocal()
    await loadPlatformConnections()
  } catch (error) {
    pageError.value = errorText(error)
  }
}

function upsertPlatformRow(conn: PlatformConnection) {
  const index = platformConnections.value.findIndex((c) => c.id === conn.id)
  if (index >= 0) platformConnections.value.splice(index, 1, { ...conn })
  else platformConnections.value = [{ ...conn }, ...platformConnections.value]
  // 深挖十七轮：健康刷新失败落页内错误区，不留未处理 reject
  void loadPlatformHealth().catch((error: unknown) => {
    pageError.value = errorText(error)
  })
}

// 登记平台连接
const platformCreateVisible = ref(false)
const platformCreateError = ref('')
const platformCreateForm = reactive({
  customerId: undefined as number | undefined,
  platformCode: 'shopify',
  shopCode: '',
  shopName: '',
  warehouseIds: [] as number[],
  directRelease: false,
  defaultChannelCode: '',
  remark: '',
})

// 深挖二十二轮：登记平台连接脏守卫（独立于登记连接守卫，
// warehouseIds 勾选集快照内排序）
const platformCreateDirtyTracker = createDirtyTracker<unknown>(null)
function platformCreateSnapshot() {
  return {
    ...platformCreateForm,
    warehouseIds: [...platformCreateForm.warehouseIds].sort((a, b) => a - b),
  }
}
const isPlatformCreateDirty = () => platformCreateDirtyTracker.isDirty(platformCreateSnapshot())
useDirtyLeaveGuard(
  () => platformCreateVisible.value && isPlatformCreateDirty(),
  'omp-platform-create-dirty-leave-dialog',
)
// 深挖二十四轮：关闭路（X/ESC/遮罩/取消）与离开守卫共用裸判定
const {
  beforeClose: platformCreateBeforeClose,
  saving: platformCreateSaving,
  runSaving: runPlatformCreateSaving,
  requestClose: requestClosePlatformCreate,
} = useDirtyDialogClose(isPlatformCreateDirty, 'omp-platform-create-dirty-close-dialog')

function openPlatformCreate() {
  platformCreateError.value = ''
  platformCreateForm.customerId = undefined
  platformCreateForm.platformCode = 'shopify'
  platformCreateForm.shopCode = ''
  platformCreateForm.shopName = ''
  platformCreateForm.warehouseIds = []
  platformCreateForm.directRelease = false
  platformCreateForm.defaultChannelCode = ''
  platformCreateForm.remark = ''
  platformCreateVisible.value = true
  platformCreateDirtyTracker.markClean(platformCreateSnapshot())
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitPlatformCreate(...args: Parameters<typeof submitPlatformCreateInner>) {
  await runPlatformCreateSaving(async () => {
    await submitPlatformCreateInner(...args)
  })
}
async function submitPlatformCreateInner() {
  platformCreateError.value = ''
  const payload = {
    customerId: platformCreateForm.customerId as number,
    platformCode: platformCreateForm.platformCode,
    shopCode: platformCreateForm.shopCode.trim(),
    shopName: platformCreateForm.shopName.trim() || null,
    warehouseIds: [...platformCreateForm.warehouseIds],
    directRelease: platformCreateForm.directRelease,
    defaultChannelCode: platformCreateForm.defaultChannelCode.trim() || null,
    remark: platformCreateForm.remark.trim() || null,
  }
  try {
    const conn = realMode
      ? platformConnectionFromDto(await createOmpPlatformConnection(getApiClient(), payload))
      : createPlatformConnectionLocal(payload)
    upsertPlatformRow(conn)
    platformCreateDirtyTracker.markClean(platformCreateSnapshot())
    platformCreateVisible.value = false
    ElMessage.success('平台连接已登记，待发起授权')
  } catch (error) {
    platformCreateError.value = errorText(error)
  }
}

// 授权发起（跳转 URL 弹窗呈现，运营在新窗口完成店铺授权）
const platformAuthVisible = ref(false)
const platformAuthStart = ref<PlatformAuthorizationStart | null>(null)
const platformAuthTarget = ref<PlatformConnection | null>(null)

async function beginPlatformAuth(row: PlatformConnection) {
  pageError.value = ''
  try {
    platformAuthStart.value = realMode
      ? platformAuthorizationStartFromDto(
          await beginOmpPlatformAuthorization(getApiClient(), row.id),
        )
      : beginPlatformAuthorizationLocal(row.id)
    platformAuthTarget.value = row
    platformAuthVisible.value = true
    await loadPlatformConnections()
  } catch (error) {
    pageError.value = errorText(error)
  }
}

// custom app token 录入（backend §96：客户店铺 token 校验通过即授权，永不回显）
const platformTokenVisible = ref(false)
const platformTokenError = ref('')
const platformTokenTarget = ref<PlatformConnection | null>(null)
const platformTokenForm = reactive({ accessToken: '', webhookSecret: '' })
// 深挖二十六轮：custom app token 录入弹窗脏守卫（platformAuth 无表单输入不接）
const {
  markClean: markPlatformTokenClean,
  onClosed: onPlatformTokenClosed,
  beforeClose: platformTokenBeforeClose,
  saving: platformTokenSaving,
  runSaving: runPlatformTokenSaving,
  requestClose: requestClosePlatformToken,
} = useDirtyFormDialog(() => (platformTokenVisible.value ? { ...platformTokenForm } : null), {
  leave: 'omp-platform-token-dirty-leave-dialog',
  close: 'omp-platform-token-dirty-close-dialog',
})

function openPlatformToken(row: PlatformConnection) {
  platformTokenError.value = ''
  platformTokenTarget.value = row
  platformTokenForm.accessToken = ''
  platformTokenForm.webhookSecret = ''
  platformTokenVisible.value = true
  markPlatformTokenClean()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitPlatformToken(...args: Parameters<typeof submitPlatformTokenInner>) {
  await runPlatformTokenSaving(async () => {
    await submitPlatformTokenInner(...args)
  })
}
async function submitPlatformTokenInner() {
  if (!platformTokenTarget.value) return
  platformTokenError.value = ''
  const payload = {
    accessToken: platformTokenForm.accessToken.trim(),
    webhookSecret: platformTokenForm.webhookSecret.trim() || null,
  }
  try {
    const conn = realMode
      ? platformConnectionFromDto(
          await connectOmpPlatformCustomToken(
            getApiClient(),
            platformTokenTarget.value.id,
            payload,
          ),
        )
      : connectPlatformCustomTokenLocal(platformTokenTarget.value.id, payload)
    upsertPlatformRow(conn)
    markPlatformTokenClean()
    platformTokenVisible.value = false
    platformTokenForm.accessToken = ''
    platformTokenForm.webhookSecret = ''
    ElMessage.success('token 校验通过，平台连接已授权')
  } catch (error) {
    // 校验失败原文呈现、弹窗不关闭（token 不落库口径与后端一致）
    platformTokenError.value = errorText(error)
  }
}

async function disconnectPlatform(row: PlatformConnection) {
  pageError.value = ''
  try {
    await confirmBox(
      `解绑平台连接「${row.platformCode} / ${row.shopCode}」？令牌将被清除、停止新同步，须重新登记才能再授权。`,
      '解绑平台连接',
      { testId: 'omp-platform-disconnect-dialog', type: 'warning' },
    )
  } catch {
    return
  }
  try {
    const conn = realMode
      ? platformConnectionFromDto(await disconnectOmpPlatformConnection(getApiClient(), row.id))
      : disconnectPlatformConnectionLocal(row.id)
    upsertPlatformRow(conn)
    ElMessage.success('平台连接已解绑')
  } catch (error) {
    pageError.value = errorText(error)
  }
}

// 同步设置
const platformSettingsVisible = ref(false)
const platformSettingsError = ref('')
const platformSettingsTarget = ref<PlatformConnection | null>(null)
const platformSettingsForm = reactive({
  inventorySyncEnabled: false,
  inventoryMode: 'RATIO' as PlatformInventoryMode,
  syncRatioPercent: 100,
  fixedQty: 0,
  thresholdQty: 0,
  thresholdAction: 'SKIP' as PlatformThresholdAction,
  defaultChannelCode: '',
})
// 深挖二十六轮：平台同步设置弹窗脏守卫（tracker+离开+关闭路）
const {
  markClean: markPlatformSettingsClean,
  onClosed: onPlatformSettingsClosed,
  beforeClose: platformSettingsBeforeClose,
  saving: platformSettingsSaving,
  runSaving: runPlatformSettingsSaving,
  requestClose: requestClosePlatformSettings,
} = useDirtyFormDialog(() => (platformSettingsVisible.value ? { ...platformSettingsForm } : null), {
  leave: 'omp-platform-settings-dirty-leave-dialog',
  close: 'omp-platform-settings-dirty-close-dialog',
})

function openPlatformSettings(row: PlatformConnection) {
  platformSettingsError.value = ''
  platformSettingsTarget.value = row
  platformSettingsForm.inventorySyncEnabled = row.inventorySyncEnabled
  platformSettingsForm.inventoryMode = row.inventoryMode
  platformSettingsForm.syncRatioPercent = row.syncRatioPercent
  platformSettingsForm.fixedQty = row.fixedQty
  platformSettingsForm.thresholdQty = row.thresholdQty
  platformSettingsForm.thresholdAction = row.thresholdAction
  platformSettingsForm.defaultChannelCode = row.defaultChannelCode ?? ''
  platformSettingsVisible.value = true
  markPlatformSettingsClean()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitPlatformSettings(...args: Parameters<typeof submitPlatformSettingsInner>) {
  await runPlatformSettingsSaving(async () => {
    await submitPlatformSettingsInner(...args)
  })
}
async function submitPlatformSettingsInner() {
  if (!platformSettingsTarget.value) return
  platformSettingsError.value = ''
  const payload = {
    inventorySyncEnabled: platformSettingsForm.inventorySyncEnabled,
    inventoryMode: platformSettingsForm.inventoryMode,
    syncRatioPercent: platformSettingsForm.syncRatioPercent,
    fixedQty: platformSettingsForm.fixedQty,
    thresholdQty: platformSettingsForm.thresholdQty,
    thresholdAction: platformSettingsForm.thresholdAction,
    defaultChannelCode: platformSettingsForm.defaultChannelCode.trim() || null,
  }
  try {
    const conn = realMode
      ? platformConnectionFromDto(
          await updateOmpPlatformSyncSettings(
            getApiClient(),
            platformSettingsTarget.value.id,
            payload,
          ),
        )
      : changePlatformSyncSettingsLocal(platformSettingsTarget.value.id, payload)
    upsertPlatformRow(conn)
    markPlatformSettingsClean()
    platformSettingsVisible.value = false
    ElMessage.success('同步设置已保存')
  } catch (error) {
    platformSettingsError.value = errorText(error)
  }
}

// 映射维护（SKU + 位置）
const platformMappingsVisible = ref(false)
const platformMappingsError = ref('')
const platformMappingsTarget = ref<PlatformConnection | null>(null)
const platformSkuMappings = ref<PlatformSkuMapping[]>([])
const platformLocationMappings = ref<PlatformLocationMapping[]>([])
const platformSkuForm = reactive({
  platformSku: '',
  platformProductId: '',
  platformVariantId: '',
  platformInventoryItemId: '',
  productId: undefined as number | undefined,
})
const platformLocationForm = reactive({
  platformLocationId: '',
  platformLocationCode: '',
  warehouseId: undefined as number | undefined,
})
// 深挖二十六轮：映射维护弹窗脏守卫。弹窗内 SKU/位置两面分别保存不关窗，
// 快照归一：表单为空或与既有映射行等值记为干净，任一面保存成功后该面
// 自动回干净、不误拦关闭，另一面未保存编辑仍判脏（排除 error/映射清单本身）。
// （守卫定义见上注）
const {
  markClean: markPlatformMappingsClean,
  onClosed: onPlatformMappingsClosed,
  beforeClose: platformMappingsBeforeClose,
  saving: platformMappingsSaving,
  runSaving: runPlatformMappingsSaving,
  requestClose: requestClosePlatformMappings,
} = useDirtyFormDialog(
  () => {
    if (!platformMappingsVisible.value) return null
    const sku = {
      platformSku: platformSkuForm.platformSku.trim(),
      platformProductId: platformSkuForm.platformProductId.trim() || null,
      platformVariantId: platformSkuForm.platformVariantId.trim() || null,
      platformInventoryItemId: platformSkuForm.platformInventoryItemId.trim() || null,
      productId: platformSkuForm.productId ?? null,
    }
    const skuEmpty =
      sku.platformSku === '' &&
      sku.platformProductId === null &&
      sku.platformVariantId === null &&
      sku.platformInventoryItemId === null &&
      sku.productId === null
    const skuSaved =
      !skuEmpty &&
      platformSkuMappings.value.some(
        (m) =>
          m.platformSku === sku.platformSku &&
          (m.platformProductId ?? null) === sku.platformProductId &&
          (m.platformVariantId ?? null) === sku.platformVariantId &&
          (m.platformInventoryItemId ?? null) === sku.platformInventoryItemId &&
          (m.productId ?? null) === sku.productId,
      )
    const location = {
      platformLocationId: platformLocationForm.platformLocationId.trim(),
      platformLocationCode: platformLocationForm.platformLocationCode.trim() || null,
      warehouseId: platformLocationForm.warehouseId ?? null,
    }
    const locationEmpty =
      location.platformLocationId === '' &&
      location.platformLocationCode === null &&
      location.warehouseId === null
    const locationSaved =
      !locationEmpty &&
      platformLocationMappings.value.some(
        (m) =>
          m.platformLocationId === location.platformLocationId &&
          (m.platformLocationCode ?? null) === location.platformLocationCode &&
          m.warehouseId === location.warehouseId,
      )
    return {
      sku: skuEmpty || skuSaved ? null : sku,
      location: locationEmpty || locationSaved ? null : location,
    }
  },
  {
    leave: 'omp-platform-mappings-dirty-leave-dialog',
    close: 'omp-platform-mappings-dirty-close-dialog',
  },
)

async function loadPlatformMappings() {
  if (!platformMappingsTarget.value) return
  const id = platformMappingsTarget.value.id
  if (realMode) {
    const client = getApiClient()
    const isCurrent = mappingsLoadSeq.begin(() => platformMappingsTarget.value?.id === id)
    // 深挖三十一轮：SKU/库位映射分面+序号（关开另一连接旧映射不串入）
    const {
      values: [sku, location],
      errors,
    } = await settleFaces(
      [listOmpPlatformSkuMappings(client, id), listOmpPlatformLocationMappings(client, id)],
      [null, null],
    )
    if (!isCurrent()) return
    if (sku) platformSkuMappings.value = sku.map(platformSkuMappingFromDto)
    if (location) platformLocationMappings.value = location.map(platformLocationMappingFromDto)
    if (errors.length)
      pageError.value = `映射加载失败：${errors.map((e) => pageErrorText(e)).join('；')}`
  } else {
    platformSkuMappings.value = listPlatformSkuMappingsLocal(id)
    platformLocationMappings.value = listPlatformLocationMappingsLocal(id)
  }
}

async function openPlatformMappings(row: PlatformConnection) {
  pageError.value = ''
  platformMappingsError.value = ''
  platformMappingsTarget.value = row
  platformSkuForm.platformSku = ''
  platformSkuForm.platformProductId = ''
  platformSkuForm.platformVariantId = ''
  platformSkuForm.platformInventoryItemId = ''
  platformSkuForm.productId = undefined
  platformLocationForm.platformLocationId = ''
  platformLocationForm.platformLocationCode = ''
  platformLocationForm.warehouseId = undefined
  try {
    await loadPlatformMappings()
    platformMappingsVisible.value = true
    markPlatformMappingsClean()
  } catch (error) {
    pageError.value = errorText(error)
  }
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitPlatformSkuMapping(...args: Parameters<typeof submitPlatformSkuMappingInner>) {
  await runPlatformMappingsSaving(async () => {
    await submitPlatformSkuMappingInner(...args)
  })
}
async function submitPlatformSkuMappingInner() {
  if (!platformMappingsTarget.value) return
  platformMappingsError.value = ''
  const payload = {
    platformSku: platformSkuForm.platformSku.trim(),
    platformProductId: platformSkuForm.platformProductId.trim() || null,
    platformVariantId: platformSkuForm.platformVariantId.trim() || null,
    platformInventoryItemId: platformSkuForm.platformInventoryItemId.trim() || null,
    productId: platformSkuForm.productId ?? null,
  }
  try {
    if (realMode) {
      await upsertOmpPlatformSkuMapping(getApiClient(), platformMappingsTarget.value.id, payload)
    } else {
      upsertPlatformSkuMappingLocal(platformMappingsTarget.value.id, payload)
    }
    await loadPlatformMappings()
    ElMessage.success('SKU 映射已保存')
  } catch (error) {
    platformMappingsError.value = errorText(error)
  }
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitPlatformLocationMapping(
  ...args: Parameters<typeof submitPlatformLocationMappingInner>
) {
  await runPlatformMappingsSaving(async () => {
    await submitPlatformLocationMappingInner(...args)
  })
}
async function submitPlatformLocationMappingInner() {
  if (!platformMappingsTarget.value) return
  platformMappingsError.value = ''
  const payload = {
    platformLocationId: platformLocationForm.platformLocationId.trim(),
    platformLocationCode: platformLocationForm.platformLocationCode.trim() || null,
    warehouseId: platformLocationForm.warehouseId as number,
  }
  try {
    if (realMode) {
      await upsertOmpPlatformLocationMapping(
        getApiClient(),
        platformMappingsTarget.value.id,
        payload,
      )
    } else {
      upsertPlatformLocationMappingLocal(platformMappingsTarget.value.id, payload)
    }
    await loadPlatformMappings()
    ElMessage.success('位置映射已保存')
  } catch (error) {
    platformMappingsError.value = errorText(error)
  }
}

// 同步记录 + 手动触发
const platformRunsVisible = ref(false)
const platformRunsTarget = ref<PlatformConnection | null>(null)
const platformSyncRuns = ref<PlatformSyncRun[]>([])

async function loadPlatformRuns() {
  const isCurrentLoadPlatformRuns = loadPlatformRunsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!platformRunsTarget.value) return
  const id = platformRunsTarget.value.id
  platformSyncRuns.value = realMode
    ? (await listOmpPlatformSyncRuns(getApiClient(), id)).map(platformSyncRunFromDto)
    : listPlatformSyncRunsLocal(id)
  if (!isCurrentLoadPlatformRuns()) return
}

async function openPlatformRuns(row: PlatformConnection) {
  pageError.value = ''
  platformRunsTarget.value = row
  try {
    await loadPlatformRuns()
    platformRunsVisible.value = true
  } catch (error) {
    pageError.value = errorText(error)
  }
}

function platformRunSummary(run: PlatformSyncRun): string {
  return `${integrationLabel(PLATFORM_SYNC_RUN_TYPE_LABELS, run.runType)} ${integrationLabel(PLATFORM_SYNC_RUN_STATUS_LABELS, run.status)}：拉取 ${run.fetched}，接受 ${run.accepted}，重复 ${run.duplicates}，挂起 ${run.held}，拒绝 ${run.rejected}，排除 ${run.excluded}${run.errorMessage ? `（${run.errorMessage}）` : ''}`
}

async function triggerPlatformSync(row: PlatformConnection, kind: 'pull' | 'push') {
  pageError.value = ''
  try {
    const run = realMode
      ? platformSyncRunFromDto(
          kind === 'pull'
            ? await pullOmpPlatformOrders(getApiClient(), row.id)
            : await pushOmpPlatformInventory(getApiClient(), row.id),
        )
      : kind === 'pull'
        ? pullPlatformOrdersLocal(row.id)
        : pushPlatformInventoryLocal(row.id)
    ElMessage.success(platformRunSummary(run))
    await loadPlatformConnections()
  } catch (error) {
    pageError.value = errorText(error)
  }
}

// 发货确认
const platformConfirmVisible = ref(false)
const platformConfirmError = ref('')
const platformConfirmTarget = ref<PlatformConnection | null>(null)
const platformConfirmForm = reactive({
  platformOrderId: '',
  platformFulfillmentRef: '',
  carrierName: '',
  trackingNo: '',
  notifyCustomer: true,
})
// 深挖二十六轮：发货确认弹窗脏守卫（tracker+离开+关闭路）
const {
  markClean: markPlatformConfirmClean,
  onClosed: onPlatformConfirmClosed,
  beforeClose: platformConfirmBeforeClose,
  saving: platformConfirmSaving,
  runSaving: runPlatformConfirmSaving,
  requestClose: requestClosePlatformConfirm,
} = useDirtyFormDialog(() => (platformConfirmVisible.value ? { ...platformConfirmForm } : null), {
  leave: 'omp-platform-confirm-dirty-leave-dialog',
  close: 'omp-platform-confirm-dirty-close-dialog',
})

function openPlatformConfirm(row: PlatformConnection) {
  platformConfirmError.value = ''
  platformConfirmTarget.value = row
  platformConfirmForm.platformOrderId = ''
  platformConfirmForm.platformFulfillmentRef = ''
  platformConfirmForm.carrierName = ''
  platformConfirmForm.trackingNo = ''
  platformConfirmForm.notifyCustomer = true
  platformConfirmVisible.value = true
  markPlatformConfirmClean()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitPlatformConfirm(...args: Parameters<typeof submitPlatformConfirmInner>) {
  await runPlatformConfirmSaving(async () => {
    await submitPlatformConfirmInner(...args)
  })
}
async function submitPlatformConfirmInner() {
  if (!platformConfirmTarget.value) return
  platformConfirmError.value = ''
  const payload = {
    platformOrderId: platformConfirmForm.platformOrderId.trim(),
    platformFulfillmentRef: platformConfirmForm.platformFulfillmentRef.trim() || null,
    carrierName: platformConfirmForm.carrierName.trim() || null,
    trackingNo: platformConfirmForm.trackingNo.trim(),
    notifyCustomer: platformConfirmForm.notifyCustomer,
  }
  try {
    const run = realMode
      ? platformSyncRunFromDto(
          await confirmOmpPlatformShipment(getApiClient(), platformConfirmTarget.value.id, payload),
        )
      : confirmPlatformShipmentLocal(platformConfirmTarget.value.id, payload)
    markPlatformConfirmClean()
    platformConfirmVisible.value = false
    ElMessage.success(platformRunSummary(run))
  } catch (error) {
    platformConfirmError.value = errorText(error)
  }
}

async function loadAll() {
  const isCurrentLoadAll = loadAllSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  pageError.value = ''
  // 深挖十七轮：各面独立加载、一面失败不拖死其余面（此前目录失败整页空白、
  // Promise.all 首错即弃其余呈现）；失败原文汇总落页内错误区。
  const results = await Promise.allSettled([
    loadDirectories(),
    loadConnections(),
    loadPool(),
    loadForecastPool(),
    loadExceptions(),
    loadMessages(),
    loadPlatformConnections(),
  ])
  if (!isCurrentLoadAll()) return
  const failures = results.filter((r): r is PromiseRejectedResult => r.status === 'rejected')
  if (failures.length) {
    pageError.value = failures.map((f) => errorText(f.reason)).join('；')
  }
}

onMounted(loadAll)
</script>

<template>
  <div class="integration-page">
    <div class="page-head">
      <h2>对接管理</h2>
      <span class="page-note">
        ERP
        推单通用管道与平台层运维面：连接审核开通、平台连接授权/映射/同步、订单池/预报池放行、接口异常与回传消息
      </span>
    </div>
    <el-alert
      v-if="pageError"
      :title="pageError"
      type="error"
      show-icon
      :closable="false"
      data-testid="omp-integration-error"
    />
    <el-tabs v-model="activeTab" data-testid="omp-integration-tabs">
      <!-- 连接 -->
      <el-tab-pane label="连接" name="connections">
        <div class="toolbar">
          <el-select
            v-model="connectionStatusFilter"
            clearable
            placeholder="全部状态"
            data-testid="omp-integration-connection-status-select"
          >
            <el-option
              v-for="(label, value) in INTEGRATION_CONNECTION_STATUS_LABELS"
              :key="value"
              :label="label"
              :value="value"
            />
          </el-select>
          <el-button
            type="primary"
            data-testid="omp-integration-connection-create"
            @click="openCreateDialog"
          >
            登记连接
          </el-button>
          <el-button
            data-testid="omp-integration-connection-refresh"
            @click="manualRefresh(loadConnections)"
          >
            刷新
          </el-button>
        </div>
        <el-table :data="visibleConnections" data-testid="omp-integration-connection-table" empty-text="暂无符合条件的数据">
          <el-table-column prop="sourceSystemCode" label="来源系统" min-width="140" / empty-text="暂无符合条件的数据">
          <el-table-column label="客户" min-width="160" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ customerLabel(row.customerId) }}</template>
          </el-table-column>
          <el-table-column label="环境" width="90" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              {{ integrationLabel(INTEGRATION_ENVIRONMENT_LABELS, row.environment) }}
            </template>
          </el-table-column>
          <el-table-column label="状态" width="100" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              {{ integrationLabel(INTEGRATION_CONNECTION_STATUS_LABELS, row.status) }}
            </template>
          </el-table-column>
          <el-table-column label="AppKey" min-width="170" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ row.appKey ?? '未签发' }}</template>
          </el-table-column>
          <el-table-column label="仓库范围" min-width="140" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              {{ row.warehouseIds.map((id: number) => warehouseLabel(id)).join('、') }}
            </template>
          </el-table-column>
          <el-table-column label="直通" width="80" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ row.directRelease ? '是' : '否' }}</template>
          </el-table-column>
          <el-table-column label="回调地址" min-width="180" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ row.callbackUrl ?? '未配置（走状态回查）' }}</template>
          </el-table-column>
          <el-table-column label="开通人/时间" min-width="170" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              {{ row.approvedBy ?? '—' }} / {{ fmtTime(row.approvedAtIso) }}
            </template>
          </el-table-column>
          <el-table-column label="操作" min-width="360" fixed="right" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-button
                v-if="row.status === 'PENDING_REVIEW'"
                link
                type="primary"
                :data-testid="`omp-integration-connection-approve-${row.id}`"
                @click="approveConnection(row)"
              >
                审核开通
              </el-button>
              <el-button
                v-if="row.status === 'ACTIVE' || row.status === 'SUSPENDED'"
                link
                type="primary"
                :data-testid="`omp-integration-connection-rotate-${row.id}`"
                @click="rotateSecret(row)"
              >
                轮换凭证
              </el-button>
              <el-button
                v-if="row.status === 'ACTIVE'"
                link
                :data-testid="`omp-integration-connection-suspend-${row.id}`"
                @click="changeConnectionStatus(row, 'SUSPENDED', '暂停')"
              >
                暂停
              </el-button>
              <el-button
                v-if="row.status === 'SUSPENDED'"
                link
                type="primary"
                :data-testid="`omp-integration-connection-activate-${row.id}`"
                @click="changeConnectionStatus(row, 'ACTIVE', '恢复')"
              >
                恢复
              </el-button>
              <el-button
                v-if="row.status !== 'DISABLED'"
                link
                type="danger"
                :data-testid="`omp-integration-connection-disable-${row.id}`"
                @click="changeConnectionStatus(row, 'DISABLED', '停用')"
              >
                停用
              </el-button>
              <el-button
                link
                :data-testid="`omp-integration-connection-settings-${row.id}`"
                @click="openSettings(row)"
              >
                设置
              </el-button>
              <el-button
                link
                :data-testid="`omp-integration-connection-pairings-${row.id}`"
                @click="openPairings(row)"
              >
                配对
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- 平台连接（D0017 B2） -->
      <el-tab-pane label="平台连接" name="platform-connections">
        <div class="toolbar">
          <el-select
            v-model="platformStatusFilter"
            clearable
            placeholder="全部状态"
            data-testid="omp-platform-status-select"
          >
            <el-option
              v-for="(label, value) in PLATFORM_CONNECTION_STATUS_LABELS"
              :key="value"
              :label="label"
              :value="value"
            />
          </el-select>
          <el-button type="primary" data-testid="omp-platform-create" @click="openPlatformCreate">
            登记平台连接
          </el-button>
          <el-button
            data-testid="omp-platform-refresh"
            @click="manualRefresh(loadPlatformConnections)"
          >
            刷新
          </el-button>
          <el-button data-testid="omp-platform-health-patrol" @click="patrolPlatformHealth">
            健康巡检
          </el-button>
          <span
            v-if="platformPatrolResult"
            class="form-note"
            data-testid="omp-platform-health-patrol-result"
          >
            巡检 {{ platformPatrolResult.scanned }} 个连接：临期
            {{ platformPatrolResult.expiringSoon }}、过期
            {{ platformPatrolResult.expired }}、新增异常
            {{ platformPatrolResult.exceptionsRaised }}、置授权过期
            {{ platformPatrolResult.markedAuthExpired }}
          </span>
        </div>
        <el-table :data="visiblePlatformConnections" data-testid="omp-platform-table" empty-text="暂无符合条件的数据">
          <el-table-column label="平台" min-width="110" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              {{ integrationLabel(PLATFORM_CODE_LABELS, row.platformCode) }}
            </template>
          </el-table-column>
          <el-table-column label="店铺" min-width="200" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <div>{{ row.shopCode }}</div>
              <div v-if="row.shopName" class="form-note">{{ row.shopName }}</div>
            </template>
          </el-table-column>
          <el-table-column label="客户" min-width="160" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ customerLabel(row.customerId) }}</template>
          </el-table-column>
          <el-table-column label="状态" min-width="110" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-tag :data-testid="`omp-platform-status-${row.id}`">
                {{ integrationLabel(PLATFORM_CONNECTION_STATUS_LABELS, row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="接入方式" min-width="150" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <span :data-testid="`omp-platform-auth-method-${row.id}`">
                {{ integrationLabel(PLATFORM_AUTH_METHOD_LABELS, row.authMethod) }}
                <template v-if="row.hasWebhookSecret">（含 webhook secret）</template>
              </span>
            </template>
          </el-table-column>
          <el-table-column label="授权到期" min-width="160" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ fmtTime(row.tokenExpiresAtIso) }}</template>
          </el-table-column>
          <el-table-column label="健康" min-width="130" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-tag
                v-if="platformHealthById.get(row.id)"
                :type="PLATFORM_HEALTH_TAG_TYPES[platformHealthById.get(row.id)!.health]"
                :data-testid="`omp-platform-health-${row.id}`"
              >
                {{
                  integrationLabel(PLATFORM_HEALTH_LABELS, platformHealthById.get(row.id)!.health)
                }}
              </el-tag>
              <span v-else>—</span>
            </template>
          </el-table-column>
          <el-table-column label="令牌到期" min-width="220" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <div :data-testid="`omp-platform-health-expiry-${row.id}`">
                <div>
                  access {{ fmtTime(row.tokenExpiresAtIso) }}（{{
                    platformExpiryCountdownLabel(
                      platformHealthById.get(row.id)?.secondsToTokenExpiry ?? null,
                    )
                  }}）
                </div>
                <div class="form-note">
                  refresh {{ fmtTime(row.refreshExpiresAtIso) }}（{{
                    platformExpiryCountdownLabel(
                      platformHealthById.get(row.id)?.secondsToRefreshExpiry ?? null,
                    )
                  }}）
                </div>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="处置指引" min-width="220" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <span :data-testid="`omp-platform-health-action-${row.id}`">
                {{ platformHealthById.get(row.id)?.action ?? '—' }}
              </span>
            </template>
          </el-table-column>
          <el-table-column label="拉单水位" min-width="160" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ fmtTime(row.orderWatermarkIso) }}</template>
          </el-table-column>
          <el-table-column label="库存回写" min-width="150" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              {{
                row.inventorySyncEnabled
                  ? `${integrationLabel(PLATFORM_INVENTORY_MODE_LABELS, row.inventoryMode)} ${row.inventoryMode === 'RATIO' ? `${row.syncRatioPercent}%` : row.fixedQty}`
                  : '未启用'
              }}
            </template>
          </el-table-column>
          <el-table-column label="操作" min-width="520" fixed="right" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-button
                size="small"
                :disabled="row.status === 'DISABLED'"
                :data-testid="`omp-platform-authorize-${row.id}`"
                @click="beginPlatformAuth(row)"
              >
                发起授权
              </el-button>
              <el-button
                size="small"
                :disabled="
                  row.status === 'DISABLED' ||
                  !platformRegistrationProfile(row.platformCode).customTokenSupported
                "
                :data-testid="`omp-platform-token-${row.id}`"
                @click="openPlatformToken(row)"
              >
                录入 token
              </el-button>
              <el-button
                size="small"
                :data-testid="`omp-platform-settings-${row.id}`"
                @click="openPlatformSettings(row)"
              >
                同步设置
              </el-button>
              <el-button
                size="small"
                :data-testid="`omp-platform-mappings-${row.id}`"
                @click="openPlatformMappings(row)"
              >
                映射
              </el-button>
              <el-button
                size="small"
                :data-testid="`omp-platform-runs-${row.id}`"
                @click="openPlatformRuns(row)"
              >
                同步记录
              </el-button>
              <el-button
                size="small"
                :disabled="row.status !== 'AUTHORIZED'"
                :data-testid="`omp-platform-pull-${row.id}`"
                @click="triggerPlatformSync(row, 'pull')"
              >
                拉单
              </el-button>
              <el-button
                size="small"
                :disabled="row.status !== 'AUTHORIZED'"
                :data-testid="`omp-platform-push-${row.id}`"
                @click="triggerPlatformSync(row, 'push')"
              >
                回写库存
              </el-button>
              <el-button
                size="small"
                :disabled="row.status !== 'AUTHORIZED'"
                :data-testid="`omp-platform-confirm-shipment-${row.id}`"
                @click="openPlatformConfirm(row)"
              >
                发货确认
              </el-button>
              <el-button
                size="small"
                type="danger"
                :disabled="row.status === 'DISABLED'"
                :data-testid="`omp-platform-disconnect-${row.id}`"
                @click="disconnectPlatform(row)"
              >
                解绑
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- 订单池 -->
      <el-tab-pane label="订单池" name="pool">
        <div class="toolbar">
          <el-select
            v-model="poolStatusFilter"
            clearable
            placeholder="全部状态"
            data-testid="omp-integration-pool-status-select"
            @change="manualRefresh(loadPool)"
          >
            <el-option
              v-for="(label, value) in ORDER_POOL_STATUS_LABELS"
              :key="value"
              :label="label"
              :value="value"
            />
          </el-select>
          <el-button data-testid="omp-integration-pool-refresh" @click="manualRefresh(loadPool)"
            >刷新</el-button
          >
          <el-button
            type="primary"
            :disabled="!poolSelection.length"
            data-testid="omp-integration-pool-batch-release"
            @click="batchReleasePool"
          >
            批量放行
          </el-button>
          <span data-testid="omp-integration-pool-batch-count"
            >已勾选 {{ poolSelection.length }} 单（上限 200）</span
          >
        </div>
        <el-table
          :data="poolRows"
          data-testid="omp-integration-pool-table"
          @selection-change="poolSelection = $event" empty-text="暂无符合条件的数据">
          <el-table-column type="selection" width="48" / empty-text="暂无符合条件的数据">
          <el-table-column prop="docNo" label="池单号" min-width="150" / empty-text="暂无符合条件的数据">
          <el-table-column prop="externalOrderNo" label="外部单号" min-width="150" / empty-text="暂无符合条件的数据">
          <el-table-column prop="businessIdentityKey" label="业务身份键" min-width="180" / empty-text="暂无符合条件的数据">
          <el-table-column label="客户" min-width="150" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ customerLabel(row.customerId) }}</template>
          </el-table-column>
          <el-table-column label="仓库" width="110" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ warehouseLabel(row.warehouseId) }}</template>
          </el-table-column>
          <el-table-column label="状态" width="100" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              {{ integrationLabel(ORDER_POOL_STATUS_LABELS, row.status) }}
            </template>
          </el-table-column>
          <el-table-column label="挂起/受阻/拒绝原因" min-width="240" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-tag
                v-if="orderPoolRejectKindLabel(row)"
                size="small"
                :type="orderPoolRejectKindLabel(row) === '运营拒绝' ? 'danger' : 'warning'"
                class="reject-kind-tag"
              >
                {{ orderPoolRejectKindLabel(row) }}
              </el-tag>
              {{ row.holdReason ?? '—' }}
            </template>
          </el-table-column>
          <el-table-column label="出库单号" min-width="140" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ row.outboundDocNo ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="创建时间" min-width="160" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ fmtTime(row.createdAtIso) }}</template>
          </el-table-column>
          <el-table-column label="操作" min-width="200" fixed="right" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-button
                link
                :data-testid="`omp-integration-pool-detail-${row.id}`"
                @click="openPoolDetail(row)"
              >
                详情
              </el-button>
              <el-button
                v-if="isOrderPoolRejectable(row.status)"
                link
                type="primary"
                :data-testid="`omp-integration-pool-release-${row.id}`"
                @click="releasePool(row)"
              >
                放行
              </el-button>
              <el-button
                link
                type="danger"
                :disabled="!isOrderPoolRejectable(row.status)"
                :data-testid="`omp-integration-pool-reject-${row.id}`"
                @click="openPoolReject(row)"
              >
                拒绝
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- 预报池 -->
      <el-tab-pane label="预报池" name="forecast-pool">
        <div class="toolbar">
          <el-select
            v-model="forecastTypeFilter"
            clearable
            placeholder="全部类型"
            data-testid="omp-integration-forecast-type-select"
            @change="manualRefresh(loadForecastPool)"
          >
            <el-option
              v-for="(label, value) in FORECAST_TYPE_LABELS"
              :key="value"
              :label="label"
              :value="value"
            />
          </el-select>
          <el-select
            v-model="forecastStatusFilter"
            clearable
            placeholder="全部状态"
            data-testid="omp-integration-forecast-status-select"
            @change="manualRefresh(loadForecastPool)"
          >
            <el-option
              v-for="(label, value) in FORECAST_POOL_STATUS_LABELS"
              :key="value"
              :label="label"
              :value="value"
            />
          </el-select>
          <el-button
            data-testid="omp-integration-forecast-refresh"
            @click="manualRefresh(loadForecastPool)"
          >
            刷新
          </el-button>
        </div>
        <el-table :data="forecastRows" data-testid="omp-integration-forecast-table" empty-text="暂无符合条件的数据">
          <el-table-column prop="docNo" label="池单号" min-width="160" / empty-text="暂无符合条件的数据">
          <el-table-column label="预报类型" width="100" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              {{ integrationLabel(FORECAST_TYPE_LABELS, row.forecastType) }}
            </template>
          </el-table-column>
          <el-table-column prop="externalForecastNo" label="外部预报号" min-width="160" / empty-text="暂无符合条件的数据">
          <el-table-column prop="businessIdentityKey" label="业务身份键" min-width="190" / empty-text="暂无符合条件的数据">
          <el-table-column label="客户" min-width="150" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ customerLabel(row.customerId) }}</template>
          </el-table-column>
          <el-table-column label="仓库" width="110" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ warehouseLabel(row.warehouseId) }}</template>
          </el-table-column>
          <el-table-column label="状态" width="100" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              {{ integrationLabel(FORECAST_POOL_STATUS_LABELS, row.status) }}
            </template>
          </el-table-column>
          <el-table-column label="挂起/受阻/拒绝原因" min-width="240" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-tag
                v-if="forecastPoolRejectKindLabel(row)"
                size="small"
                :type="forecastPoolRejectKindLabel(row) === '运营拒绝' ? 'danger' : 'warning'"
                class="reject-kind-tag"
              >
                {{ forecastPoolRejectKindLabel(row) }}
              </el-tag>
              {{ row.holdReason ?? '—' }}
            </template>
          </el-table-column>
          <el-table-column label="核心单据号" min-width="140" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ row.documentDocNo ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="创建时间" min-width="160" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ fmtTime(row.createdAtIso) }}</template>
          </el-table-column>
          <el-table-column label="操作" min-width="200" fixed="right" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-button
                link
                :data-testid="`omp-integration-forecast-detail-${row.id}`"
                @click="openForecastDetail(row)"
              >
                详情
              </el-button>
              <el-button
                v-if="isForecastPoolRejectable(row.status)"
                link
                type="primary"
                :data-testid="`omp-integration-forecast-release-${row.id}`"
                @click="releaseForecast(row)"
              >
                放行
              </el-button>
              <el-button
                link
                type="danger"
                :disabled="!isForecastPoolRejectable(row.status)"
                :data-testid="`omp-integration-forecast-reject-${row.id}`"
                @click="openForecastReject(row)"
              >
                拒绝
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- 接口异常 -->
      <el-tab-pane label="接口异常" name="exceptions">
        <div class="toolbar">
          <el-select
            v-model="exceptionStatusFilter"
            clearable
            placeholder="全部状态"
            data-testid="omp-integration-exception-status-select"
            @change="manualRefresh(loadExceptions)"
          >
            <el-option
              v-for="(label, value) in INTEGRATION_EXCEPTION_STATUS_LABELS"
              :key="value"
              :label="label"
              :value="value"
            />
          </el-select>
          <el-button
            data-testid="omp-integration-exception-refresh"
            @click="manualRefresh(loadExceptions)"
          >
            刷新
          </el-button>
          <el-button
            type="primary"
            :disabled="!exceptionSelection.length"
            data-testid="omp-integration-exception-batch-resolve"
            @click="openBatchResolve"
          >
            批量出清
          </el-button>
          <span data-testid="omp-integration-exception-batch-count"
            >已勾选 {{ exceptionSelection.length }} 条（上限 200）</span
          >
        </div>
        <el-table
          :data="exceptionRows"
          data-testid="omp-integration-exception-table"
          @selection-change="exceptionSelection = $event" empty-text="暂无符合条件的数据">
          <el-table-column type="selection" width="48" / empty-text="暂无符合条件的数据">
          <el-table-column label="类型" width="120" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              {{ integrationLabel(INTEGRATION_EXCEPTION_TYPE_LABELS, row.type) }}
            </template>
          </el-table-column>
          <el-table-column prop="reason" label="原因" min-width="320" / empty-text="暂无符合条件的数据">
          <el-table-column label="连接" width="90" empty-text="暂无符合条件的数据">
            <template #default="{ row }">#{{ row.connectionId }}</template>
          </el-table-column>
          <el-table-column label="落点池单" min-width="130" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              {{
                row.poolEntryId
                  ? `订单池 #${row.poolEntryId}`
                  : row.forecastPoolEntryId
                    ? `预报池 #${row.forecastPoolEntryId}`
                    : '—'
              }}
            </template>
          </el-table-column>
          <el-table-column label="责任人" width="110" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ row.ownerAccount ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="状态" width="90" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              {{ integrationLabel(INTEGRATION_EXCEPTION_STATUS_LABELS, row.status) }}
            </template>
          </el-table-column>
          <el-table-column label="出清说明" min-width="180" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ row.resolution ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="创建时间" min-width="160" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ fmtTime(row.createdAtIso) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="100" fixed="right" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-button
                v-if="row.status === 'OPEN'"
                link
                type="primary"
                :data-testid="`omp-integration-exception-resolve-${row.id}`"
                @click="openResolve(row)"
              >
                出清
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- 回传消息 -->
      <el-tab-pane label="回传消息" name="messages">
        <div class="toolbar">
          <el-button
            type="primary"
            data-testid="omp-integration-message-dispatch"
            @click="dispatchMessages"
          >
            手动冲刷回传
          </el-button>
          <el-button
            data-testid="omp-integration-message-refresh"
            @click="manualRefresh(loadMessages)"
          >
            刷新
          </el-button>
          <span v-if="dispatchResult" data-testid="omp-integration-message-dispatch-result">
            {{ dispatchResult }}
          </span>
          <el-button
            type="primary"
            :disabled="!messageSelection.length"
            data-testid="omp-integration-message-batch-replay"
            @click="batchReplayMessages"
          >
            批量重放
          </el-button>
          <span data-testid="omp-integration-message-batch-count"
            >已勾选 {{ messageSelection.length }} 条（上限 200）</span
          >
        </div>
        <el-table
          :data="messageRows"
          data-testid="omp-integration-message-table"
          @selection-change="messageSelection = $event" empty-text="暂无符合条件的数据">
          <el-table-column type="selection" width="48" / empty-text="暂无符合条件的数据">
          <el-table-column label="方向" width="100" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              {{ integrationLabel(INTEGRATION_MESSAGE_DIRECTION_LABELS, row.direction) }}
            </template>
          </el-table-column>
          <el-table-column prop="messageType" label="消息类型" min-width="160" / empty-text="暂无符合条件的数据">
          <el-table-column label="外部引用" min-width="150" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ row.externalRef ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="状态" width="130" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              {{ integrationLabel(INTEGRATION_MESSAGE_STATUS_LABELS, row.status) }}
            </template>
          </el-table-column>
          <el-table-column prop="attempts" label="尝试次数" width="100" / empty-text="暂无符合条件的数据">
          <el-table-column label="认领（发送中）" min-width="230" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <span :data-testid="`omp-integration-message-claimed-by-${row.id}`">
                {{
                  integrationClaimState(row, claimNowMs) === 'NONE'
                    ? '—'
                    : integrationClaimState(row, claimNowMs) === 'UNREPORTED'
                      ? '认领人未下发'
                      : `${row.claimedBy} · 认领 ${fmtTime(row.claimedAtIso)} · 租约至 ${fmtTime(row.leaseUntilIso)}${integrationClaimState(row, claimNowMs) === 'LEASE_EXPIRED' ? '（租约已过期待回收）' : ''}`
                }}
              </span>
            </template>
          </el-table-column>
          <el-table-column label="最近错误" min-width="220" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ row.lastError ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="责任人" width="110" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ row.ownerAccount ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="创建时间" min-width="160" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ fmtTime(row.createdAtIso) }}</template>
          </el-table-column>
          <el-table-column label="操作" min-width="160" fixed="right" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-button
                v-if="
                  row.direction === 'OUTBOUND' && row.status !== 'SENT' && row.status !== 'SENDING'
                "
                link
                type="primary"
                :data-testid="`omp-integration-message-replay-${row.id}`"
                @click="replayMessage(row)"
              >
                重放
              </el-button>
              <el-button
                v-if="row.status === 'DEAD_LETTER'"
                link
                type="danger"
                :data-testid="`omp-integration-message-abandon-${row.id}`"
                @click="abandonMessage(row)"
              >
                放弃
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
    </el-tabs>

    <!-- 登记连接 -->
    <el-dialog
      v-model="createDialogVisible"
      title="登记对接连接（待运营审核）"
      width="560px"
      data-testid="omp-integration-create-dialog"
      :before-close="createBeforeClose"
    >
      <el-alert
        v-if="createError"
        :title="createError"
        type="error"
        show-icon
        :closable="false"
        data-testid="omp-integration-create-error"
      />
      <el-form label-width="110px">
        <el-form-item label="客户">
          <el-select
            v-model="createForm.customerId"
            placeholder="选择客户"
            data-testid="omp-integration-create-customer-select"
          >
            <el-option
              v-for="c in customers"
              :key="c.id"
              :label="`${c.code} ${c.name}`"
              :value="c.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="来源系统编码">
          <el-input
            v-model="createForm.sourceSystemCode"
            placeholder="如 LINGXING-ERP（自由编码）"
            data-testid="omp-integration-create-source-input"
          />
        </el-form-item>
        <el-form-item label="环境">
          <el-select
            v-model="createForm.environment"
            data-testid="omp-integration-create-env-select"
          >
            <el-option
              v-for="(label, value) in INTEGRATION_ENVIRONMENT_LABELS"
              :key="value"
              :label="label"
              :value="value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="仓库范围">
          <el-select
            v-model="createForm.warehouseIds"
            multiple
            placeholder="至少选择一个仓库"
            data-testid="omp-integration-create-warehouse-select"
          >
            <el-option
              v-for="w in warehouses"
              :key="w.id"
              :label="`${w.code} ${w.name}`"
              :value="w.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="规则直通">
          <el-switch
            v-model="createForm.directRelease"
            data-testid="omp-integration-create-direct-switch"
          />
          <span class="form-note">推单进池后自动放行（不绕 SKU 审核与提交校验）</span>
        </el-form-item>
        <el-form-item label="回调地址">
          <el-input
            v-model="createForm.callbackUrl"
            placeholder="未定可空，走状态回查"
            data-testid="omp-integration-create-callback-input"
          />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="createForm.remark" data-testid="omp-integration-create-remark-input" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-integration-create-cancel"
          @click="requestCloseCreate(() => (createDialogVisible = false))"
        >
          取消
        </el-button>
        <el-button
          type="primary"
          data-testid="omp-integration-create-confirm"
          :loading="createSaving"
          :disabled="createSaving"
          @click="submitCreate"
        >
          登记
        </el-button>
      </template>
    </el-dialog>

    <!-- 凭证回执（明文仅出现一次） -->
    <el-dialog
      v-model="credentialDialogVisible"
      title="凭证回执（明文仅出现一次）"
      width="560px"
      :close-on-click-modal="false"
      data-testid="omp-integration-credential-dialog"
      @close="closeCredentialDialog"
    >
      <el-alert
        title="请立即将以下凭证交付对方系统并妥善保存。关闭后 Secret 不再显示，遗失只能轮换重发。"
        type="warning"
        show-icon
        :closable="false"
      />
      <el-descriptions v-if="credentialReceipt" :column="1" border class="credential-box">
        <el-descriptions-item label="AppKey">
          <span data-testid="omp-integration-credential-app-key">{{
            credentialReceipt.appKey
          }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="Secret">
          <span data-testid="omp-integration-credential-secret">{{
            credentialReceipt.secret
          }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="回调签名密钥">
          <span data-testid="omp-integration-credential-callback-secret">
            {{ credentialReceipt.callbackSecret }}
          </span>
        </el-descriptions-item>
      </el-descriptions>
      <template #footer>
        <el-button
          type="primary"
          data-testid="omp-integration-credential-close"
          @click="closeCredentialDialog"
        >
          已保存，关闭
        </el-button>
      </template>
    </el-dialog>

    <!-- 连接设置 -->
    <el-dialog
      v-model="settingsDialogVisible"
      title="连接设置"
      width="520px"
      data-testid="omp-integration-settings-dialog"
      :before-close="settingsBeforeClose"
      @closed="onSettingsClosed"
    >
      <el-alert
        v-if="settingsError"
        :title="settingsError"
        type="error"
        show-icon
        :closable="false"
        data-testid="omp-integration-settings-error"
      />
      <el-form label-width="110px">
        <el-form-item label="规则直通">
          <el-switch
            v-model="settingsForm.directRelease"
            data-testid="omp-integration-settings-direct-switch"
          />
        </el-form-item>
        <el-form-item label="回调地址">
          <el-input
            v-model="settingsForm.callbackUrl"
            placeholder="清空则走状态回查"
            data-testid="omp-integration-settings-callback-input"
          />
        </el-form-item>
        <el-form-item label="仓库范围">
          <el-select
            v-model="settingsForm.warehouseIds"
            multiple
            data-testid="omp-integration-settings-warehouse-select"
          >
            <el-option
              v-for="w in warehouses"
              :key="w.id"
              :label="`${w.code} ${w.name}`"
              :value="w.id"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-integration-settings-cancel"
          @click="requestCloseSettings(() => (settingsDialogVisible = false))"
        >
          取消
        </el-button>
        <el-button
          type="primary"
          data-testid="omp-integration-settings-confirm"
          :loading="settingsSaving"
          :disabled="settingsSaving"
          @click="submitSettings"
        >
          保存
        </el-button>
      </template>
    </el-dialog>

    <!-- 配对中心 -->
    <el-drawer
      v-model="pairingDrawerVisible"
      :title="`配对中心 · ${pairingTarget?.sourceSystemCode ?? ''}`"
      size="640px"
      data-testid="omp-integration-pairing-drawer"
    >
      <el-alert
        v-if="pairingError"
        :title="pairingError"
        type="error"
        show-icon
        :closable="false"
        data-testid="omp-integration-pairing-error"
      />
      <el-form inline>
        <el-form-item label="类型">
          <el-select
            v-model="pairingForm.pairingType"
            data-testid="omp-integration-pairing-type-select"
          >
            <el-option
              v-for="(label, value) in INTEGRATION_PAIRING_TYPE_LABELS"
              :key="value"
              :label="label"
              :value="value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="对方标识">
          <el-input
            v-model="pairingForm.externalCode"
            data-testid="omp-integration-pairing-external-input"
          />
        </el-form-item>
        <el-form-item label="我方编码">
          <el-input
            v-model="pairingForm.internalCode"
            data-testid="omp-integration-pairing-internal-input"
          />
        </el-form-item>
        <el-form-item>
          <el-button
            type="primary"
            data-testid="omp-integration-pairing-save"
            @click="submitPairing"
          >
            保存配对
          </el-button>
        </el-form-item>
      </el-form>
      <el-table :data="pairings" data-testid="omp-integration-pairing-table" empty-text="暂无符合条件的数据">
        <el-table-column label="类型" width="90" empty-text="暂无符合条件的数据">
          <template #default="{ row }">
            {{ integrationLabel(INTEGRATION_PAIRING_TYPE_LABELS, row.pairingType) }}
          </template>
        </el-table-column>
        <el-table-column prop="externalCode" label="对方标识" min-width="160" / empty-text="暂无符合条件的数据">
        <el-table-column label="我方编码" min-width="160" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ row.internalCode ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100" empty-text="暂无符合条件的数据">
          <template #default="{ row }">
            {{ integrationLabel(INTEGRATION_PAIRING_STATUS_LABELS, row.status) }}
          </template>
        </el-table-column>
      </el-table>
    </el-drawer>

    <!-- 订单池详情 -->
    <el-drawer
      v-model="poolDetailVisible"
      :title="`订单池详情 · ${poolDetailEntry?.docNo ?? ''}`"
      size="640px"
      data-testid="omp-integration-pool-drawer"
    >
      <el-alert
        v-if="poolDetailError"
        :title="poolDetailError"
        type="error"
        show-icon
        :closable="false"
        data-testid="omp-integration-pool-detail-error"
      />
      <el-descriptions v-if="poolDetailEntry" :column="2" border>
        <el-descriptions-item label="状态">
          {{ integrationLabel(ORDER_POOL_STATUS_LABELS, poolDetailEntry.status) }}
        </el-descriptions-item>
        <el-descriptions-item label="外部单号">{{
          poolDetailEntry.externalOrderNo
        }}</el-descriptions-item>
        <el-descriptions-item label="业务身份键">{{
          poolDetailEntry.businessIdentityKey
        }}</el-descriptions-item>
        <el-descriptions-item label="平台单号">{{
          poolDetailEntry.platformOrderNo ?? '—'
        }}</el-descriptions-item>
        <el-descriptions-item label="平台履约引用">
          <span data-testid="omp-integration-pool-fulfillment-ref">{{
            poolDetailEntry.platformFulfillmentRef ?? '—'
          }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="命中规则">
          <span data-testid="omp-integration-pool-rule-trace">{{
            poolDetailEntry.matchedRuleId === null
              ? '未命中'
              : `规则 #${poolDetailEntry.matchedRuleId}`
          }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="规则应用时间">{{
          poolDetailEntry.ruleAppliedAtIso ?? '—'
        }}</el-descriptions-item>
        <el-descriptions-item label="规则到期时间">{{
          poolDetailEntry.ruleDueAtIso ?? '—'
        }}</el-descriptions-item>
        <el-descriptions-item label="面单类型 / 自动审核">
          {{ poolDetailEntry.labelType ?? '—' }} /
          {{ poolDetailEntry.ruleAutoAudit ? '自动审核' : '人工审核' }}
        </el-descriptions-item>
        <el-descriptions-item label="渠道">{{
          poolDetailEntry.channelCode ?? '—'
        }}</el-descriptions-item>
        <el-descriptions-item label="出库单号">{{
          poolDetailEntry.outboundDocNo ?? '—'
        }}</el-descriptions-item>
        <el-descriptions-item label="挂起/受阻/拒绝原因" :span="2">
          <el-tag
            v-if="orderPoolRejectKindLabel(poolDetailEntry)"
            size="small"
            :type="orderPoolRejectKindLabel(poolDetailEntry) === '运营拒绝' ? 'danger' : 'warning'"
            class="reject-kind-tag"
          >
            {{ orderPoolRejectKindLabel(poolDetailEntry) }}
          </el-tag>
          {{ poolDetailEntry.holdReason ?? '—' }}
        </el-descriptions-item>
      </el-descriptions>
      <el-table :data="poolDetailLines" data-testid="omp-integration-pool-lines-table" empty-text="暂无符合条件的数据">
        <el-table-column prop="externalSku" label="对方 SKU" min-width="160" / empty-text="暂无符合条件的数据">
        <el-table-column label="系统 SKU" min-width="160" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ row.systemSku ?? '—' }}</template>
        </el-table-column>
        <el-table-column prop="qty" label="数量" width="80" / empty-text="暂无符合条件的数据">
        <el-table-column prop="skuStatus" label="SKU 解析状态" min-width="140" / empty-text="暂无符合条件的数据">
      </el-table>
      <div v-if="poolDetailEntry" class="drawer-actions">
        <el-button
          v-if="isOrderPoolRejectable(poolDetailEntry.status)"
          type="primary"
          data-testid="omp-integration-pool-drawer-release"
          @click="releasePool(poolDetailEntry)"
        >
          放行转出库
        </el-button>
        <el-button
          type="danger"
          :disabled="!isOrderPoolRejectable(poolDetailEntry.status)"
          data-testid="omp-integration-pool-drawer-reject"
          @click="openPoolReject(poolDetailEntry)"
        >
          运营拒绝
        </el-button>
      </div>
    </el-drawer>

    <!-- 订单池运营拒绝 -->
    <el-dialog
      v-model="poolRejectDialogVisible"
      :title="`运营拒绝 · ${poolRejectTarget?.docNo ?? ''}`"
      width="520px"
      data-testid="omp-integration-pool-reject-dialog"
      :before-close="poolRejectBeforeClose"
      @closed="onPoolRejectClosed"
    >
      <el-alert
        v-if="poolRejectError"
        :title="poolRejectError"
        type="error"
        show-icon
        :closable="false"
        data-testid="omp-integration-pool-reject-error"
      />
      <p class="resolve-reason">
        拒绝后为终态不可逆，不可再放行；名下接口异常随单出清，拒绝原因随 ORDER_REJECTED 回传对方。
      </p>
      <el-input
        v-model="poolRejectForm.reason"
        type="textarea"
        maxlength="512"
        show-word-limit
        placeholder="拒绝原因（必填，留痕并回传对方）"
        data-testid="omp-integration-pool-reject-reason-input"
      />
      <template #footer>
        <el-button
          data-testid="omp-integration-pool-reject-cancel"
          @click="requestClosePoolReject(() => (poolRejectDialogVisible = false))"
        >
          取消
        </el-button>
        <el-button
          type="danger"
          data-testid="omp-integration-pool-reject-confirm"
          :loading="poolRejectSaving"
          :disabled="poolRejectSaving"
          @click="submitPoolReject"
        >
          确认拒绝
        </el-button>
      </template>
    </el-dialog>

    <!-- 预报池详情 -->
    <el-drawer
      v-model="forecastDetailVisible"
      :title="`预报池详情 · ${forecastDetailEntry?.docNo ?? ''}`"
      size="640px"
      data-testid="omp-integration-forecast-drawer"
    >
      <el-alert
        v-if="forecastDetailError"
        :title="forecastDetailError"
        type="error"
        show-icon
        :closable="false"
        data-testid="omp-integration-forecast-detail-error"
      />
      <el-descriptions v-if="forecastDetailEntry" :column="2" border>
        <el-descriptions-item label="预报类型">
          {{ integrationLabel(FORECAST_TYPE_LABELS, forecastDetailEntry.forecastType) }}
        </el-descriptions-item>
        <el-descriptions-item label="状态">
          {{ integrationLabel(FORECAST_POOL_STATUS_LABELS, forecastDetailEntry.status) }}
        </el-descriptions-item>
        <el-descriptions-item label="外部预报号">{{
          forecastDetailEntry.externalForecastNo
        }}</el-descriptions-item>
        <el-descriptions-item label="业务身份键">{{
          forecastDetailEntry.businessIdentityKey
        }}</el-descriptions-item>
        <el-descriptions-item label="跟踪号">{{
          forecastDetailEntry.trackingNo ?? '—'
        }}</el-descriptions-item>
        <el-descriptions-item label="核心单据号">{{
          forecastDetailEntry.documentDocNo ?? '—'
        }}</el-descriptions-item>
        <template v-if="forecastDetailEntry.forecastType === 'INBOUND'">
          <el-descriptions-item label="到仓方式">{{
            forecastDetailEntry.arrivalType ?? '—'
          }}</el-descriptions-item>
          <el-descriptions-item label="装柜方式">{{
            forecastDetailEntry.loadingType ?? '—'
          }}</el-descriptions-item>
        </template>
        <template v-else>
          <el-descriptions-item label="退件类型">{{
            forecastDetailEntry.returnType ?? '—'
          }}</el-descriptions-item>
          <el-descriptions-item label="平台移除单号">{{
            forecastDetailEntry.removalOrderNo ?? '—'
          }}</el-descriptions-item>
          <el-descriptions-item label="FBA">{{
            forecastDetailEntry.fba ? '是' : '否'
          }}</el-descriptions-item>
        </template>
        <el-descriptions-item label="挂起/受阻/拒绝原因" :span="2">
          <el-tag
            v-if="forecastPoolRejectKindLabel(forecastDetailEntry)"
            size="small"
            :type="
              forecastPoolRejectKindLabel(forecastDetailEntry) === '运营拒绝' ? 'danger' : 'warning'
            "
            class="reject-kind-tag"
          >
            {{ forecastPoolRejectKindLabel(forecastDetailEntry) }}
          </el-tag>
          {{ forecastDetailEntry.holdReason ?? '—' }}
        </el-descriptions-item>
      </el-descriptions>
      <el-table :data="forecastDetailLines" data-testid="omp-integration-forecast-lines-table" empty-text="暂无符合条件的数据">
        <el-table-column prop="externalSku" label="对方 SKU" min-width="160" / empty-text="暂无符合条件的数据">
        <el-table-column label="系统 SKU" min-width="160" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ row.systemSku ?? '—' }}</template>
        </el-table-column>
        <el-table-column prop="qty" label="数量" width="80" / empty-text="暂无符合条件的数据">
        <el-table-column prop="skuStatus" label="SKU 解析状态" min-width="140" / empty-text="暂无符合条件的数据">
      </el-table>
      <div v-if="forecastDetailEntry" class="drawer-actions">
        <el-button
          v-if="isForecastPoolRejectable(forecastDetailEntry.status)"
          type="primary"
          data-testid="omp-integration-forecast-drawer-release"
          @click="releaseForecast(forecastDetailEntry)"
        >
          放行转核心单据
        </el-button>
        <el-button
          type="danger"
          :disabled="!isForecastPoolRejectable(forecastDetailEntry.status)"
          data-testid="omp-integration-forecast-drawer-reject"
          @click="openForecastReject(forecastDetailEntry)"
        >
          运营拒绝
        </el-button>
      </div>
    </el-drawer>

    <!-- 预报池运营拒绝 -->
    <el-dialog
      v-model="forecastRejectDialogVisible"
      :title="`运营拒绝预报 · ${forecastRejectTarget?.docNo ?? ''}`"
      width="520px"
      data-testid="omp-integration-forecast-reject-dialog"
      :before-close="forecastRejectBeforeClose"
      @closed="onForecastRejectClosed"
    >
      <el-alert
        v-if="forecastRejectError"
        :title="forecastRejectError"
        type="error"
        show-icon
        :closable="false"
        data-testid="omp-integration-forecast-reject-error"
      />
      <p class="resolve-reason">
        拒绝后为终态不可逆，不可再放行；名下接口异常随单出清，拒绝原因随 FORECAST_REJECTED
        回传对方。
      </p>
      <el-input
        v-model="forecastRejectForm.reason"
        type="textarea"
        maxlength="512"
        show-word-limit
        placeholder="拒绝原因（必填，留痕并回传对方）"
        data-testid="omp-integration-forecast-reject-reason-input"
      />
      <template #footer>
        <el-button
          data-testid="omp-integration-forecast-reject-cancel"
          @click="requestCloseForecastReject(() => (forecastRejectDialogVisible = false))"
        >
          取消
        </el-button>
        <el-button
          type="danger"
          data-testid="omp-integration-forecast-reject-confirm"
          :loading="forecastRejectSaving"
          :disabled="forecastRejectSaving"
          @click="submitForecastReject"
        >
          确认拒绝
        </el-button>
      </template>
    </el-dialog>

    <!-- 异常出清 -->
    <el-dialog
      v-model="resolveDialogVisible"
      title="接口异常出清"
      width="520px"
      data-testid="omp-integration-resolve-dialog"
      :before-close="resolveBeforeClose"
      @closed="onResolveClosed"
    >
      <el-alert
        v-if="resolveError"
        :title="resolveError"
        type="error"
        show-icon
        :closable="false"
        data-testid="omp-integration-resolve-error"
      />
      <p v-if="resolveTarget" class="resolve-reason">{{ resolveTarget.reason }}</p>
      <el-input
        v-model="resolveForm.resolution"
        type="textarea"
        placeholder="出清说明（留痕）"
        data-testid="omp-integration-resolve-input"
      />
      <template #footer>
        <el-button
          data-testid="omp-integration-resolve-cancel"
          @click="requestCloseResolve(() => (resolveDialogVisible = false))"
        >
          取消
        </el-button>
        <el-button
          type="primary"
          data-testid="omp-integration-resolve-confirm"
          :loading="resolveSaving"
          :disabled="resolveSaving"
          @click="submitResolve"
        >
          确认出清
        </el-button>
      </template>
    </el-dialog>

    <!-- 异常批量出清 -->
    <el-dialog
      v-model="batchResolveDialogVisible"
      title="接口异常批量出清"
      width="520px"
      data-testid="omp-integration-exception-batch-dialog"
      :before-close="batchResolveBeforeClose"
      @closed="onBatchResolveClosed"
    >
      <el-alert
        v-if="batchResolveError"
        :title="batchResolveError"
        type="error"
        show-icon
        :closable="false"
        data-testid="omp-integration-exception-batch-error"
      />
      <p class="resolve-reason">
        已勾选 {{ exceptionSelection.length }} 条，逐条独立出清，部分失败不回滚已出清。
      </p>
      <el-input
        v-model="batchResolveForm.resolution"
        type="textarea"
        placeholder="出清说明（留痕，≤512 字）"
        data-testid="omp-integration-exception-batch-input"
      />
      <template #footer>
        <el-button
          data-testid="omp-integration-exception-batch-cancel"
          @click="requestCloseBatchResolve(() => (batchResolveDialogVisible = false))"
        >
          取消
        </el-button>
        <el-button
          type="primary"
          data-testid="omp-integration-exception-batch-confirm"
          :loading="batchResolveSaving"
          :disabled="batchResolveSaving"
          @click="submitBatchResolve"
        >
          确认批量出清
        </el-button>
      </template>
    </el-dialog>

    <!-- 批量逐单结果 -->
    <el-dialog
      v-model="batchResultVisible"
      :title="batchResultTitle"
      width="640px"
      data-testid="omp-integration-batch-result-dialog"
    >
      <div v-if="batchResult" data-testid="omp-integration-batch-result">
        <p data-testid="omp-integration-batch-result-summary">
          共 {{ batchResult.total }} 条：成功 {{ batchResult.succeeded }}，失败
          {{ batchResult.failed }}（部分失败不回滚已成功单）
        </p>
        <el-table :data="batchResult.items" data-testid="omp-integration-batch-result-table" empty-text="暂无符合条件的数据">
          <el-table-column prop="id" label="ID" width="90" / empty-text="暂无符合条件的数据">
          <el-table-column label="结果" width="90" empty-text="暂无符合条件的数据">
            <template #default="{ row }">{{ row.success ? '成功' : '失败' }}</template>
          </el-table-column>
          <el-table-column label="状态/错误" min-width="320" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              {{ row.success ? row.status : `[${row.errorCode}] ${row.message}` }}
            </template>
          </el-table-column>
        </el-table>
      </div>
      <template #footer>
        <el-button
          type="primary"
          data-testid="omp-integration-batch-result-close"
          @click="batchResultVisible = false"
        >
          关闭
        </el-button>
      </template>
    </el-dialog>
    <!-- 登记平台连接 -->
    <el-dialog
      v-model="platformCreateVisible"
      title="登记平台连接（待授权）"
      width="560px"
      data-testid="omp-platform-create-dialog"
      :before-close="platformCreateBeforeClose"
    >
      <el-alert
        v-if="platformCreateError"
        :title="platformCreateError"
        type="error"
        show-icon
        :closable="false"
        data-testid="omp-platform-create-error"
      />
      <el-form label-width="110px">
        <el-form-item label="客户">
          <el-select
            v-model="platformCreateForm.customerId"
            placeholder="选择客户"
            data-testid="omp-platform-create-customer-select"
          >
            <el-option
              v-for="c in customers"
              :key="c.id"
              :label="`${c.code} ${c.name}`"
              :value="c.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="平台">
          <el-select
            v-model="platformCreateForm.platformCode"
            data-testid="omp-platform-create-platform-select"
          >
            <el-option
              v-for="code in PLATFORM_CODES"
              :key="code"
              :label="PLATFORM_CODE_LABELS[code]"
              :value="code"
            />
          </el-select>
        </el-form-item>
        <el-form-item
          :label="platformRegistrationProfile(platformCreateForm.platformCode).shopCodeLabel"
        >
          <el-input
            v-model="platformCreateForm.shopCode"
            :placeholder="platformRegistrationProfile(platformCreateForm.platformCode).shopCodeHint"
            data-testid="omp-platform-create-shop-input"
          />
          <span class="form-note" data-testid="omp-platform-create-token-matrix">
            {{
              platformRegistrationProfile(platformCreateForm.platformCode).customTokenSupported
                ? `支持录入 ${platformRegistrationProfile(platformCreateForm.platformCode).tokenLabel}`
                : '不支持录入 token，走 OAuth 授权'
            }}
          </span>
        </el-form-item>
        <el-form-item label="店铺名称">
          <el-input
            v-model="platformCreateForm.shopName"
            data-testid="omp-platform-create-shop-name-input"
          />
        </el-form-item>
        <el-form-item label="仓库范围">
          <el-select
            v-model="platformCreateForm.warehouseIds"
            multiple
            placeholder="选择仓库（空 = 不限）"
            data-testid="omp-platform-create-warehouse-select"
          >
            <el-option
              v-for="w in warehouses"
              :key="w.id"
              :label="`${w.code} ${w.name}`"
              :value="w.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="直通放行">
          <el-switch
            v-model="platformCreateForm.directRelease"
            data-testid="omp-platform-create-direct-switch"
          />
          <span class="form-note">平台订单进池后自动放行（未知 SKU 仍挂起待审）</span>
        </el-form-item>
        <el-form-item label="默认渠道">
          <el-input
            v-model="platformCreateForm.defaultChannelCode"
            data-testid="omp-platform-create-channel-input"
          />
        </el-form-item>
        <el-form-item label="备注">
          <el-input
            v-model="platformCreateForm.remark"
            data-testid="omp-platform-create-remark-input"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-platform-create-cancel"
          @click="requestClosePlatformCreate(() => (platformCreateVisible = false))"
        >
          取消
        </el-button>
        <el-button
          type="primary"
          data-testid="omp-platform-create-submit"
          :loading="platformCreateSaving"
          :disabled="platformCreateSaving"
          @click="submitPlatformCreate"
        >
          登记
        </el-button>
      </template>
    </el-dialog>

    <!-- 授权发起结果 -->
    <el-dialog
      v-model="platformAuthVisible"
      title="发起平台授权"
      width="560px"
      data-testid="omp-platform-auth-dialog"
    >
      <p v-if="platformAuthTarget">
        店铺 {{ platformAuthTarget.shopCode }}：在新窗口打开授权链接，由店铺管理员完成授权； 链接 15
        分钟内有效（至
        {{ platformAuthStart ? fmtTime(platformAuthStart.stateExpiresAtIso) : '—' }}）。
      </p>
      <div v-if="platformAuthStart" class="credential-box" data-testid="omp-platform-auth-url">
        {{ platformAuthStart.authorizeUrl }}
      </div>
      <template #footer>
        <el-button data-testid="omp-platform-auth-close" @click="platformAuthVisible = false">
          关闭
        </el-button>
        <el-button
          v-if="platformAuthStart"
          type="primary"
          tag="a"
          :href="platformAuthStart.authorizeUrl"
          target="_blank"
          rel="noopener noreferrer"
          data-testid="omp-platform-auth-open"
        >
          打开授权链接
        </el-button>
      </template>
    </el-dialog>

    <!-- 平台同步设置 -->

    <el-dialog
      v-model="platformTokenVisible"
      :title="`录入 ${platformTokenTarget ? (platformRegistrationProfile(platformTokenTarget.platformCode).tokenLabel ?? 'token') : 'token'}`"
      width="560px"
      data-testid="omp-platform-token-dialog"
      :before-close="platformTokenBeforeClose"
      @closed="onPlatformTokenClosed"
    >
      <el-alert
        v-if="platformTokenError"
        type="error"
        :closable="false"
        :title="platformTokenError"
        data-testid="omp-platform-token-error"
      />
      <p class="form-note" data-testid="omp-platform-token-hint">
        {{
          platformTokenTarget
            ? platformRegistrationProfile(platformTokenTarget.platformCode).tokenHint
            : ''
        }}
      </p>
      <el-form label-width="130px">
        <el-form-item
          :label="
            platformTokenTarget
              ? (platformRegistrationProfile(platformTokenTarget.platformCode).tokenLabel ??
                'Access token')
              : 'Access token'
          "
        >
          <el-input
            v-model="platformTokenForm.accessToken"
            type="password"
            show-password
            autocomplete="off"
            data-testid="omp-platform-token-input"
          />
        </el-form-item>
        <el-form-item label="Webhook secret">
          <el-input
            v-model="platformTokenForm.webhookSecret"
            type="password"
            show-password
            autocomplete="off"
            placeholder="可选：custom app 的 API secret key"
            data-testid="omp-platform-token-secret-input"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-platform-token-cancel"
          @click="requestClosePlatformToken(() => (platformTokenVisible = false))"
        >
          取消
        </el-button>
        <el-button
          type="primary"
          data-testid="omp-platform-token-submit"
          :loading="platformTokenSaving"
          :disabled="platformTokenSaving"
          @click="submitPlatformToken"
        >
          校验并接入
        </el-button>
      </template>
    </el-dialog>
    <el-dialog
      v-model="platformSettingsVisible"
      title="平台同步设置"
      width="560px"
      data-testid="omp-platform-settings-dialog"
      :before-close="platformSettingsBeforeClose"
      @closed="onPlatformSettingsClosed"
    >
      <el-alert
        v-if="platformSettingsError"
        :title="platformSettingsError"
        type="error"
        show-icon
        :closable="false"
        data-testid="omp-platform-settings-error"
      />
      <el-form label-width="130px">
        <el-form-item label="库存回写">
          <el-switch
            v-model="platformSettingsForm.inventorySyncEnabled"
            data-testid="omp-platform-settings-inventory-switch"
          />
        </el-form-item>
        <el-form-item label="回写方式">
          <el-select
            v-model="platformSettingsForm.inventoryMode"
            data-testid="omp-platform-settings-mode-select"
          >
            <el-option
              v-for="(label, value) in PLATFORM_INVENTORY_MODE_LABELS"
              :key="value"
              :label="label"
              :value="value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="同步比例 %">
          <el-input-number
            v-model="platformSettingsForm.syncRatioPercent"
            :min="0"
            :max="1000"
            data-testid="omp-platform-settings-ratio-input"
          />
        </el-form-item>
        <el-form-item label="固定量">
          <el-input-number
            v-model="platformSettingsForm.fixedQty"
            :min="0"
            data-testid="omp-platform-settings-fixed-input"
          />
        </el-form-item>
        <el-form-item label="临界量">
          <el-input-number
            v-model="platformSettingsForm.thresholdQty"
            :min="0"
            data-testid="omp-platform-settings-threshold-input"
          />
        </el-form-item>
        <el-form-item label="临界动作">
          <el-select
            v-model="platformSettingsForm.thresholdAction"
            data-testid="omp-platform-settings-threshold-action-select"
          >
            <el-option
              v-for="(label, value) in PLATFORM_THRESHOLD_ACTION_LABELS"
              :key="value"
              :label="label"
              :value="value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="默认渠道">
          <el-input
            v-model="platformSettingsForm.defaultChannelCode"
            data-testid="omp-platform-settings-channel-input"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-platform-settings-cancel"
          @click="requestClosePlatformSettings(() => (platformSettingsVisible = false))"
        >
          取消
        </el-button>
        <el-button
          type="primary"
          data-testid="omp-platform-settings-submit"
          :loading="platformSettingsSaving"
          :disabled="platformSettingsSaving"
          @click="submitPlatformSettings"
        >
          保存
        </el-button>
      </template>
    </el-dialog>

    <!-- 平台映射维护 -->
    <el-dialog
      v-model="platformMappingsVisible"
      title="平台映射维护"
      width="820px"
      data-testid="omp-platform-mappings-dialog"
      :before-close="platformMappingsBeforeClose"
      @closed="onPlatformMappingsClosed"
    >
      <el-alert
        v-if="platformMappingsError"
        :title="platformMappingsError"
        type="error"
        show-icon
        :closable="false"
        data-testid="omp-platform-mappings-error"
      />
      <h4>SKU 映射</h4>
      <el-table :data="platformSkuMappings" data-testid="omp-platform-sku-mapping-table" empty-text="暂无符合条件的数据">
        <el-table-column prop="platformSku" label="平台 SKU" min-width="140" / empty-text="暂无符合条件的数据">
        <el-table-column prop="systemSku" label="系统 SKU" min-width="140" / empty-text="暂无符合条件的数据">
        <el-table-column prop="productId" label="产品 ID" min-width="90" / empty-text="暂无符合条件的数据">
        <el-table-column label="状态" min-width="90" empty-text="暂无符合条件的数据">
          <template #default="{ row }">
            {{ integrationLabel(PLATFORM_MAPPING_STATUS_LABELS, row.status) }}
          </template>
        </el-table-column>
      </el-table>
      <el-form :inline="true" class="mapping-form">
        <el-form-item label="平台 SKU">
          <el-input
            v-model="platformSkuForm.platformSku"
            data-testid="omp-platform-sku-mapping-sku-input"
          />
        </el-form-item>
        <el-form-item label="产品 ID">
          <el-input-number
            v-model="platformSkuForm.productId"
            :min="1"
            data-testid="omp-platform-sku-mapping-product-input"
          />
        </el-form-item>
        <el-form-item label="Variant ID">
          <el-input
            v-model="platformSkuForm.platformVariantId"
            data-testid="omp-platform-sku-mapping-variant-input"
          />
        </el-form-item>
        <el-form-item label="InventoryItem ID">
          <el-input
            v-model="platformSkuForm.platformInventoryItemId"
            data-testid="omp-platform-sku-mapping-inventory-item-input"
          />
        </el-form-item>
        <el-button
          type="primary"
          data-testid="omp-platform-sku-mapping-submit"
          :loading="platformMappingsSaving"
          :disabled="platformMappingsSaving"
          @click="submitPlatformSkuMapping"
        >
          保存 SKU 映射
        </el-button>
      </el-form>
      <h4>位置映射（平台位置 ↔ 系统仓）</h4>
      <el-table :data="platformLocationMappings" data-testid="omp-platform-location-mapping-table" empty-text="暂无符合条件的数据">
        <el-table-column prop="platformLocationId" label="平台位置标识" min-width="220" / empty-text="暂无符合条件的数据">
        <el-table-column prop="platformLocationCode" label="位置编码" min-width="140" / empty-text="暂无符合条件的数据">
        <el-table-column label="系统仓" min-width="140" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ warehouseLabel(row.warehouseId) }}</template>
        </el-table-column>
        <el-table-column label="状态" min-width="90" empty-text="暂无符合条件的数据">
          <template #default="{ row }">
            {{ integrationLabel(PLATFORM_MAPPING_STATUS_LABELS, row.status) }}
          </template>
        </el-table-column>
      </el-table>
      <el-form :inline="true" class="mapping-form">
        <el-form-item label="平台位置标识">
          <el-input
            v-model="platformLocationForm.platformLocationId"
            data-testid="omp-platform-location-mapping-id-input"
          />
        </el-form-item>
        <el-form-item label="位置编码">
          <el-input
            v-model="platformLocationForm.platformLocationCode"
            data-testid="omp-platform-location-mapping-code-input"
          />
        </el-form-item>
        <el-form-item label="系统仓">
          <el-select
            v-model="platformLocationForm.warehouseId"
            placeholder="选择仓库"
            data-testid="omp-platform-location-mapping-warehouse-select"
          >
            <el-option
              v-for="w in warehouses"
              :key="w.id"
              :label="`${w.code} ${w.name}`"
              :value="w.id"
            />
          </el-select>
        </el-form-item>
        <el-button
          type="primary"
          data-testid="omp-platform-location-mapping-submit"
          :loading="platformMappingsSaving"
          :disabled="platformMappingsSaving"
          @click="submitPlatformLocationMapping"
        >
          保存位置映射
        </el-button>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-platform-mappings-close"
          @click="requestClosePlatformMappings(() => (platformMappingsVisible = false))"
        >
          关闭
        </el-button>
      </template>
    </el-dialog>

    <!-- 平台同步记录 -->
    <el-dialog
      v-model="platformRunsVisible"
      title="平台同步记录"
      width="900px"
      data-testid="omp-platform-runs-dialog"
    >
      <el-table :data="platformSyncRuns" data-testid="omp-platform-runs-table" empty-text="暂无符合条件的数据">
        <el-table-column label="类型" min-width="100" empty-text="暂无符合条件的数据">
          <template #default="{ row }">
            {{ integrationLabel(PLATFORM_SYNC_RUN_TYPE_LABELS, row.runType) }}
          </template>
        </el-table-column>
        <el-table-column label="状态" min-width="100" empty-text="暂无符合条件的数据">
          <template #default="{ row }">
            {{ integrationLabel(PLATFORM_SYNC_RUN_STATUS_LABELS, row.status) }}
          </template>
        </el-table-column>
        <el-table-column prop="fetched" label="拉取" min-width="70" / empty-text="暂无符合条件的数据">
        <el-table-column prop="accepted" label="接受" min-width="70" / empty-text="暂无符合条件的数据">
        <el-table-column prop="duplicates" label="重复" min-width="70" / empty-text="暂无符合条件的数据">
        <el-table-column prop="held" label="挂起" min-width="70" / empty-text="暂无符合条件的数据">
        <el-table-column prop="rejected" label="拒绝" min-width="70" / empty-text="暂无符合条件的数据">
        <el-table-column prop="excluded" label="排除" min-width="70" / empty-text="暂无符合条件的数据">
        <el-table-column label="开始时间" min-width="160" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ fmtTime(row.startedAtIso) }}</template>
        </el-table-column>
        <el-table-column prop="errorMessage" label="说明" min-width="180" / empty-text="暂无符合条件的数据">
      </el-table>
      <template #footer>
        <el-button data-testid="omp-platform-runs-refresh" @click="manualRefresh(loadPlatformRuns)"
          >刷新</el-button
        >
        <el-button data-testid="omp-platform-runs-close" @click="platformRunsVisible = false">
          关闭
        </el-button>
      </template>
    </el-dialog>

    <!-- 平台发货确认 -->
    <el-dialog
      v-model="platformConfirmVisible"
      title="平台发货确认（tracking 回传）"
      width="560px"
      data-testid="omp-platform-confirm-dialog"
      :before-close="platformConfirmBeforeClose"
      @closed="onPlatformConfirmClosed"
    >
      <el-alert
        v-if="platformConfirmError"
        :title="platformConfirmError"
        type="error"
        show-icon
        :closable="false"
        data-testid="omp-platform-confirm-error"
      />
      <el-form label-width="130px">
        <el-form-item label="平台订单号">
          <el-input
            v-model="platformConfirmForm.platformOrderId"
            data-testid="omp-platform-confirm-order-input"
          />
        </el-form-item>
        <el-form-item label="履约引用">
          <el-input
            v-model="platformConfirmForm.platformFulfillmentRef"
            data-testid="omp-platform-confirm-ref-input"
          />
        </el-form-item>
        <el-form-item label="承运商">
          <el-input
            v-model="platformConfirmForm.carrierName"
            data-testid="omp-platform-confirm-carrier-input"
          />
        </el-form-item>
        <el-form-item label="跟踪号">
          <el-input
            v-model="platformConfirmForm.trackingNo"
            data-testid="omp-platform-confirm-tracking-input"
          />
        </el-form-item>
        <el-form-item label="通知客户">
          <el-switch
            v-model="platformConfirmForm.notifyCustomer"
            data-testid="omp-platform-confirm-notify-switch"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-platform-confirm-cancel"
          @click="requestClosePlatformConfirm(() => (platformConfirmVisible = false))"
        >
          取消
        </el-button>
        <el-button
          type="primary"
          data-testid="omp-platform-confirm-submit"
          :loading="platformConfirmSaving"
          :disabled="platformConfirmSaving"
          @click="submitPlatformConfirm"
        >
          确认发货
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.page-head {
  display: flex;
  align-items: baseline;
  gap: 12px;
  margin-bottom: 12px;
}
.page-note {
  color: var(--el-text-color-secondary);
  font-size: 13px;
}
.toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}
.form-note {
  margin-left: 8px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.credential-box {
  margin-top: 12px;
  word-break: break-all;
}
.drawer-actions {
  display: flex;
  gap: 8px;
  margin-top: 16px;
}
.reject-kind-tag {
  margin-right: 6px;
}
.mapping-form {
  margin-top: 12px;
}
.resolve-reason {
  margin: 0 0 12px;
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
