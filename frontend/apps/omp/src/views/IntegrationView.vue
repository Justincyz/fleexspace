<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  abandonIntegrationMessageLocal,
  abandonOmpIntegrationMessage,
  activateOmpIntegrationConnection,
  ApiError,
  approveIntegrationConnectionLocal,
  approveOmpIntegrationConnection,
  changeIntegrationConnectionStatusLocal,
  createIntegrationConnectionLocal,
  createOmpIntegrationConnection,
  disableOmpIntegrationConnection,
  dispatchIntegrationLocal,
  dispatchOmpIntegration,
  formatDateTimeInTimeZone,
  getApiClient,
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
  integrationLabel,
  integrationMessageFromDto,
  integrationMockState,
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
  listOmpOrderPool,
  listOmpWarehouses,
  listOrderPoolLocal,
  MOCK_INTEGRATION_CUSTOMERS,
  MOCK_INTEGRATION_WAREHOUSES,
  ORDER_POOL_STATUS_LABELS,
  orderPoolDetailLocal,
  orderPoolEntryFromDto,
  orderPoolRejectKindLabel,
  rejectOmpOrderPool,
  rejectOrderPoolLocal,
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
} from '@fleex/shared'
import { session } from '../session'

/**
 * 对接管理（工具 · 接口推送记录 OMP-11.7 既有菜单节点落真页；对接一期，
 * 决策 D0015 / 补丁 P0015 / 架构设计 §4.1 运维面，契约 OMP v1.0.28）：
 * 连接（登记待审核→运营审核开通签发凭证，secret 明文仅回执弹窗出现
 * 一次、列表永不回显；暂停/恢复/停用/轮换；直通规则/回调地址/仓库
 * 范围维护）/ 配对中心（仓库/渠道/SKU 三件套）/ 订单池（待放行/挂起
 * 待审/放行受阻放行与运营拒绝——原因必填弹窗、终态与已放行拒绝按钮
 * 禁用、holdReason 运营拒绝/摄入拒绝分类呈现）/ 接口异常队列（出清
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
const operator = computed(() => session.result?.profile.account ?? 'admin')

function errorText(error: unknown): string {
  return error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
}

const activeTab = ref('connections')
const pageError = ref('')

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
  if (!realMode) return
  const client = getApiClient()
  const [customerList, warehouseList] = await Promise.all([
    listOmpCustomers(client),
    listOmpWarehouses(client),
  ])
  customers.value = customerList.map((c) => ({ id: c.id, code: c.code, name: c.name }))
  warehouses.value = warehouseList.map((w) => ({ id: w.id, code: w.code, name: w.name }))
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
  if (!realMode) {
    connections.value = integrationMockState().connections.map((c) => ({ ...c }))
    return
  }
  const list = await listOmpIntegrationConnections(getApiClient())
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
}

async function submitCreate() {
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
    createDialogVisible.value = false
    ElMessage.success('连接已登记，待运营审核开通')
  } catch (error) {
    createError.value = errorText(error)
  }
}

async function approveConnection(row: IntegrationConnection) {
  pageError.value = ''
  try {
    await ElMessageBox.confirm(
      `审核开通连接「${row.sourceSystemCode}」并签发凭证？Secret 明文仅在回执中出现一次。`,
      '审核开通',
      { type: 'warning' },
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
    await ElMessageBox.confirm(
      `轮换连接「${row.sourceSystemCode}」的凭证？旧 Secret 立即失效，须通知对方更新。`,
      '轮换凭证',
      { type: 'warning' },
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
      await ElMessageBox.confirm(
        `停用连接「${row.sourceSystemCode}」？停用为终态，凭证立即失效，存量单据仍可查。`,
        '停用连接',
        { type: 'warning' },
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

function openSettings(row: IntegrationConnection) {
  settingsError.value = ''
  settingsTarget.value = row
  settingsForm.directRelease = row.directRelease
  settingsForm.callbackUrl = row.callbackUrl ?? ''
  settingsForm.warehouseIds = [...row.warehouseIds]
  settingsDialogVisible.value = true
}

async function submitSettings() {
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
  if (!pairingTarget.value) return
  try {
    pairings.value = realMode
      ? await listOmpIntegrationPairings(getApiClient(), pairingTarget.value.id)
      : listIntegrationPairingsLocal(pairingTarget.value.id).map((p) => ({ ...p }))
  } catch (error) {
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
  const status = poolStatusFilter.value || undefined
  poolRows.value = realMode
    ? (await listOmpOrderPool(getApiClient(), status)).map(orderPoolEntryFromDto)
    : listOrderPoolLocal(status).map((e) => ({ ...e }))
}

async function openPoolDetail(row: OrderPoolEntry) {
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
  } catch (error) {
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

function openPoolReject(row: OrderPoolEntry) {
  poolRejectTarget.value = row
  poolRejectForm.reason = ''
  poolRejectError.value = ''
  poolRejectDialogVisible.value = true
}

async function submitPoolReject() {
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
    poolRejectDialogVisible.value = false
    ElMessage.success(`订单池单 ${entry.docNo} 已运营拒绝（终态不可逆）`)
  } catch (error) {
    // 校验/状态冲突原文呈现，弹窗不关闭以便修正原因或核对状态
    poolRejectError.value = errorText(error)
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

async function loadExceptions() {
  const status = exceptionStatusFilter.value || undefined
  exceptionRows.value = realMode
    ? (await listOmpIntegrationExceptions(getApiClient(), status)).map(integrationExceptionFromDto)
    : listIntegrationExceptionsLocal(status).map((e) => ({ ...e }))
}

function openResolve(row: IntegrationExceptionRecord) {
  resolveTarget.value = row
  resolveForm.resolution = ''
  resolveError.value = ''
  resolveDialogVisible.value = true
}

async function submitResolve() {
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
    resolveDialogVisible.value = false
    await loadExceptions()
    ElMessage.success('接口异常已出清')
  } catch (error) {
    resolveError.value = errorText(error)
  }
}

// ---------------------------------------------------------------------------
// 回传消息记录
// ---------------------------------------------------------------------------

const messageRows = ref<IntegrationMessage[]>([])
const dispatchResult = ref('')

async function loadMessages() {
  messageRows.value = realMode
    ? (await listOmpIntegrationMessages(getApiClient())).map(integrationMessageFromDto)
    : listIntegrationMessagesLocal().map((m) => ({ ...m }))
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
    await ElMessageBox.confirm('确认放弃该回传消息？放弃为出清动作，记录留痕不删除。', '放弃消息', {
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

async function loadAll() {
  pageError.value = ''
  try {
    await loadDirectories()
    await Promise.all([loadConnections(), loadPool(), loadExceptions(), loadMessages()])
  } catch (error) {
    pageError.value = errorText(error)
  }
}

onMounted(loadAll)
</script>

<template>
  <div class="integration-page">
    <div class="page-head">
      <h2>对接管理</h2>
      <span class="page-note">
        ERP 推单通用管道运维面：连接审核开通、配对、订单池放行、接口异常与回传消息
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
          <el-button data-testid="omp-integration-connection-refresh" @click="loadConnections">
            刷新
          </el-button>
        </div>
        <el-table :data="visibleConnections" data-testid="omp-integration-connection-table">
          <el-table-column prop="sourceSystemCode" label="来源系统" min-width="140" />
          <el-table-column label="客户" min-width="160">
            <template #default="{ row }">{{ customerLabel(row.customerId) }}</template>
          </el-table-column>
          <el-table-column label="环境" width="90">
            <template #default="{ row }">
              {{ integrationLabel(INTEGRATION_ENVIRONMENT_LABELS, row.environment) }}
            </template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              {{ integrationLabel(INTEGRATION_CONNECTION_STATUS_LABELS, row.status) }}
            </template>
          </el-table-column>
          <el-table-column label="AppKey" min-width="170">
            <template #default="{ row }">{{ row.appKey ?? '未签发' }}</template>
          </el-table-column>
          <el-table-column label="仓库范围" min-width="140">
            <template #default="{ row }">
              {{ row.warehouseIds.map((id: number) => warehouseLabel(id)).join('、') }}
            </template>
          </el-table-column>
          <el-table-column label="直通" width="80">
            <template #default="{ row }">{{ row.directRelease ? '是' : '否' }}</template>
          </el-table-column>
          <el-table-column label="回调地址" min-width="180">
            <template #default="{ row }">{{ row.callbackUrl ?? '未配置（走状态回查）' }}</template>
          </el-table-column>
          <el-table-column label="开通人/时间" min-width="170">
            <template #default="{ row }">
              {{ row.approvedBy ?? '—' }} / {{ fmtTime(row.approvedAtIso) }}
            </template>
          </el-table-column>
          <el-table-column label="操作" min-width="360" fixed="right">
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

      <!-- 订单池 -->
      <el-tab-pane label="订单池" name="pool">
        <div class="toolbar">
          <el-select
            v-model="poolStatusFilter"
            clearable
            placeholder="全部状态"
            data-testid="omp-integration-pool-status-select"
            @change="loadPool"
          >
            <el-option
              v-for="(label, value) in ORDER_POOL_STATUS_LABELS"
              :key="value"
              :label="label"
              :value="value"
            />
          </el-select>
          <el-button data-testid="omp-integration-pool-refresh" @click="loadPool">刷新</el-button>
        </div>
        <el-table :data="poolRows" data-testid="omp-integration-pool-table">
          <el-table-column prop="docNo" label="池单号" min-width="150" />
          <el-table-column prop="externalOrderNo" label="外部单号" min-width="150" />
          <el-table-column prop="businessIdentityKey" label="业务身份键" min-width="180" />
          <el-table-column label="客户" min-width="150">
            <template #default="{ row }">{{ customerLabel(row.customerId) }}</template>
          </el-table-column>
          <el-table-column label="仓库" width="110">
            <template #default="{ row }">{{ warehouseLabel(row.warehouseId) }}</template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              {{ integrationLabel(ORDER_POOL_STATUS_LABELS, row.status) }}
            </template>
          </el-table-column>
          <el-table-column label="挂起/受阻/拒绝原因" min-width="240">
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
          <el-table-column label="出库单号" min-width="140">
            <template #default="{ row }">{{ row.outboundDocNo ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="创建时间" min-width="160">
            <template #default="{ row }">{{ fmtTime(row.createdAtIso) }}</template>
          </el-table-column>
          <el-table-column label="操作" min-width="200" fixed="right">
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

      <!-- 接口异常 -->
      <el-tab-pane label="接口异常" name="exceptions">
        <div class="toolbar">
          <el-select
            v-model="exceptionStatusFilter"
            clearable
            placeholder="全部状态"
            data-testid="omp-integration-exception-status-select"
            @change="loadExceptions"
          >
            <el-option
              v-for="(label, value) in INTEGRATION_EXCEPTION_STATUS_LABELS"
              :key="value"
              :label="label"
              :value="value"
            />
          </el-select>
          <el-button data-testid="omp-integration-exception-refresh" @click="loadExceptions">
            刷新
          </el-button>
        </div>
        <el-table :data="exceptionRows" data-testid="omp-integration-exception-table">
          <el-table-column label="类型" width="120">
            <template #default="{ row }">
              {{ integrationLabel(INTEGRATION_EXCEPTION_TYPE_LABELS, row.type) }}
            </template>
          </el-table-column>
          <el-table-column prop="reason" label="原因" min-width="320" />
          <el-table-column label="连接" width="90">
            <template #default="{ row }">#{{ row.connectionId }}</template>
          </el-table-column>
          <el-table-column label="池单" width="90">
            <template #default="{ row }">{{
              row.poolEntryId ? `#${row.poolEntryId}` : '—'
            }}</template>
          </el-table-column>
          <el-table-column label="责任人" width="110">
            <template #default="{ row }">{{ row.ownerAccount ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="状态" width="90">
            <template #default="{ row }">
              {{ integrationLabel(INTEGRATION_EXCEPTION_STATUS_LABELS, row.status) }}
            </template>
          </el-table-column>
          <el-table-column label="出清说明" min-width="180">
            <template #default="{ row }">{{ row.resolution ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="创建时间" min-width="160">
            <template #default="{ row }">{{ fmtTime(row.createdAtIso) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="100" fixed="right">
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
          <el-button data-testid="omp-integration-message-refresh" @click="loadMessages">
            刷新
          </el-button>
          <span v-if="dispatchResult" data-testid="omp-integration-message-dispatch-result">
            {{ dispatchResult }}
          </span>
        </div>
        <el-table :data="messageRows" data-testid="omp-integration-message-table">
          <el-table-column label="方向" width="100">
            <template #default="{ row }">
              {{ integrationLabel(INTEGRATION_MESSAGE_DIRECTION_LABELS, row.direction) }}
            </template>
          </el-table-column>
          <el-table-column prop="messageType" label="消息类型" min-width="160" />
          <el-table-column label="外部引用" min-width="150">
            <template #default="{ row }">{{ row.externalRef ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="状态" width="130">
            <template #default="{ row }">
              {{ integrationLabel(INTEGRATION_MESSAGE_STATUS_LABELS, row.status) }}
            </template>
          </el-table-column>
          <el-table-column prop="attempts" label="尝试次数" width="100" />
          <el-table-column label="最近错误" min-width="220">
            <template #default="{ row }">{{ row.lastError ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="责任人" width="110">
            <template #default="{ row }">{{ row.ownerAccount ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="创建时间" min-width="160">
            <template #default="{ row }">{{ fmtTime(row.createdAtIso) }}</template>
          </el-table-column>
          <el-table-column label="操作" min-width="160" fixed="right">
            <template #default="{ row }">
              <el-button
                v-if="row.direction === 'OUTBOUND' && row.status !== 'SENT'"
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
        <el-button data-testid="omp-integration-create-cancel" @click="createDialogVisible = false">
          取消
        </el-button>
        <el-button
          type="primary"
          data-testid="omp-integration-create-confirm"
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
          @click="settingsDialogVisible = false"
        >
          取消
        </el-button>
        <el-button
          type="primary"
          data-testid="omp-integration-settings-confirm"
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
      <el-table :data="pairings" data-testid="omp-integration-pairing-table">
        <el-table-column label="类型" width="90">
          <template #default="{ row }">
            {{ integrationLabel(INTEGRATION_PAIRING_TYPE_LABELS, row.pairingType) }}
          </template>
        </el-table-column>
        <el-table-column prop="externalCode" label="对方标识" min-width="160" />
        <el-table-column label="我方编码" min-width="160">
          <template #default="{ row }">{{ row.internalCode ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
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
      <el-table :data="poolDetailLines" data-testid="omp-integration-pool-lines-table">
        <el-table-column prop="externalSku" label="对方 SKU" min-width="160" />
        <el-table-column label="系统 SKU" min-width="160">
          <template #default="{ row }">{{ row.systemSku ?? '—' }}</template>
        </el-table-column>
        <el-table-column prop="qty" label="数量" width="80" />
        <el-table-column prop="skuStatus" label="SKU 解析状态" min-width="140" />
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
          @click="poolRejectDialogVisible = false"
        >
          取消
        </el-button>
        <el-button
          type="danger"
          data-testid="omp-integration-pool-reject-confirm"
          @click="submitPoolReject"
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
          @click="resolveDialogVisible = false"
        >
          取消
        </el-button>
        <el-button
          type="primary"
          data-testid="omp-integration-resolve-confirm"
          @click="submitResolve"
        >
          确认出清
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
.resolve-reason {
  margin: 0 0 12px;
}
</style>
