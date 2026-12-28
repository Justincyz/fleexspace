<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  MOCK_PDA_WAREHOUSES,
  cleanupBindTokensLocal,
  cleanupOmpPdaBindTokens,
  sharedLocalPdaDeviceStore,
  disableOmpPdaDevice,
  enableOmpPdaDevice,
  encodeQrMatrix,
  getApiClient,
  isRealApiMode,
  issueOmpPdaBindToken,
  listBindTokensLocal,
  listOmpPdaBindTokens,
  listOmpPdaDevices,
  listOmpWarehouses,
  listPdaDevicesLocal,
  pageErrorText,
  pdaBindTokenStatusLabel,
  revokeBindTokenLocal,
  revokeOmpPdaBindToken,
  type PdaBindTokenCleanupResult,
  type PdaBindTokenMeta,
  type PdaBindTokenResult,
  type PdaBindTokenStatus,
  type PdaDeviceRecord,
  type WarehouseDto,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { confirmBox } from '../confirm'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadDevicesSeq = useRequestSeq()

/**
 * OMP PDA 设备管理页（backend §128，契约 OMP v1.0.52）：绑定令牌签发
 * （明文仅回一次、弹窗二维码 + 明文兜底、24h 一次性过期）、设备列表
 * （仓库/启停筛选、分页、不回凭证哈希）、停用/启用（停用即全扫码端点
 * 403）。无新增菜单节点，经任务中心页内入口进入（同 OpsView 口径，
 * PDA 权限节点未登记不臆造、服务端逐接口拦截）；mock 本地引擎同语义。
 */
const realMode = isRealApiMode()
// mock PDA 仓单例（深挖三十轮）：停用/启用/签发登记离页再进不回种子
const store = sharedLocalPdaDeviceStore()
const realWarehouses = ref<WarehouseDto[]>([])
const warehouseOptions = computed(() =>
  realMode
    ? realWarehouses.value.map((w) => ({ id: w.id, label: `${w.code} ${w.name}` }))
    : // 仓库 id 显式带在种子仓记录上，不靠对象顺序硬编码
      MOCK_PDA_WAREHOUSES.map((w) => ({ id: w.id, label: `${w.code} ${w.name}` })),
)
const warehouseLabel = (id: number) =>
  warehouseOptions.value.find((w) => w.id === id)?.label ?? `仓库 ${id}`

const filterWarehouseId = ref<number | undefined>(undefined)
const filterEnabled = ref<boolean | undefined>(undefined)
const devices = ref<PdaDeviceRecord[]>([])
const total = ref(0)
const currentPage = ref(1)
const pageSize = ref(20)
const error = ref('')
/** 深挖二十八轮：仓库目录错误独立区，loadDevices 清主错误时不连带清掉 */
const directoryError = ref('')

async function loadDevices() {
  const isCurrentLoadDevices = loadDevicesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  error.value = ''
  const filter = { warehouseId: filterWarehouseId.value, enabled: filterEnabled.value }
  try {
    const page = realMode
      ? await listOmpPdaDevices(getApiClient(), filter, currentPage.value - 1, pageSize.value)
      : listPdaDevicesLocal(store, filter, currentPage.value - 1, pageSize.value)
    if (!isCurrentLoadDevices()) return
    devices.value = page.items
    total.value = page.total
  } catch (e) {
    if (!isCurrentLoadDevices()) return
    error.value = `设备列表加载失败：${pageErrorText(e)}`
    devices.value = []
    total.value = 0
  }
}

function applyFilters() {
  currentPage.value = 1
  void loadDevices()
}

const issueWarehouseId = ref<number | undefined>(undefined)
const issuing = ref(false)
const issued = ref<PdaBindTokenResult | null>(null)
const tokenDialogVisible = ref(false)

/** 二维码 SVG 路径（静区 4 模块，byte 模式 EC-M，shared/qr.ts） */
const qrPath = computed(() => {
  if (!issued.value) return ''
  const matrix = encodeQrMatrix(issued.value.bindToken)
  let path = ''
  matrix.forEach((row, y) => {
    row.forEach((dark, x) => {
      if (dark) path += `M${x + 4} ${y + 4}h1v1h-1z`
    })
  })
  return path
})
const qrViewBox = computed(() => {
  if (!issued.value) return '0 0 41 41'
  const size = encodeQrMatrix(issued.value.bindToken).length + 8
  return `0 0 ${size} ${size}`
})

async function issueToken() {
  if (issueWarehouseId.value === undefined || issuing.value) return
  issuing.value = true
  error.value = ''
  try {
    issued.value = realMode
      ? await issueOmpPdaBindToken(getApiClient(), issueWarehouseId.value)
      : store.issueBindToken(issueWarehouseId.value)
    tokenDialogVisible.value = true
    void loadTokens()
  } catch (e) {
    error.value = `绑定令牌签发失败：${pageErrorText(e)}`
  } finally {
    issuing.value = false
  }
}

function closeTokenDialog() {
  // 明文仅呈现一次：关弹窗即清内存，不留页面可再查
  tokenDialogVisible.value = false
  issued.value = null
}

async function copyToken() {
  if (!issued.value) return
  try {
    await navigator.clipboard.writeText(issued.value.bindToken)
    ElMessage.success('绑定令牌已复制')
  } catch {
    ElMessage.warning('复制失败，请手工抄录明文')
  }
}

async function toggleEnabled(row: PdaDeviceRecord) {
  const action = row.enabled ? '停用' : '启用'
  try {
    await confirmBox(
      row.enabled
        ? `停用设备「${row.deviceSerial}」？停用后该设备全部扫码端点返回 403，重新启用可恢复。`
        : `启用设备「${row.deviceSerial}」？启用后该设备可继续扫码作业。`,
      `${action} PDA 设备`,
      { type: 'warning', testId: 'omp-pda-devices-toggle-dialog' },
    )
  } catch {
    return
  }
  error.value = ''
  try {
    const updated = realMode
      ? row.enabled
        ? await disableOmpPdaDevice(getApiClient(), row.id)
        : await enableOmpPdaDevice(getApiClient(), row.id)
      : store.setEnabled(row.id, !row.enabled)
    const index = devices.value.findIndex((d) => d.id === row.id)
    // 新对象回写触发表格重渲染（mock 引擎同引用原地改不经响应式代理）
    if (index >= 0) devices.value[index] = { ...updated }
    ElMessage.success(`设备已${action}`)
  } catch (e) {
    error.value = `设备${action}失败：${pageErrorText(e)}`
  }
}

// --- 绑定令牌列表/撤销（深挖三十八轮）-----------------------------------
const tokenStatus = ref<PdaBindTokenStatus>('ACTIVE')
const tokens = ref<PdaBindTokenMeta[]>([])
const tokenTotal = ref(0)
const tokenPage = ref(1)
const tokenPageSize = ref(20)
const tokenError = ref('')
const loadTokensSeq = useRequestSeq()

async function loadTokens() {
  const isCurrent = loadTokensSeq.begin()
  tokenError.value = ''
  const filter = { warehouseId: filterWarehouseId.value, status: tokenStatus.value }
  try {
    const page = realMode
      ? await listOmpPdaBindTokens(getApiClient(), filter, tokenPage.value - 1, tokenPageSize.value)
      : listBindTokensLocal(store, filter, tokenPage.value - 1, tokenPageSize.value)
    if (!isCurrent()) return
    tokens.value = page.items
    tokenTotal.value = page.total
  } catch (e) {
    if (!isCurrent()) return
    tokenError.value = `绑定令牌列表加载失败：${pageErrorText(e)}`
    tokens.value = []
    tokenTotal.value = 0
  }
}

function applyTokenFilters() {
  tokenPage.value = 1
  void loadTokens()
}

async function revokeToken(row: PdaBindTokenMeta) {
  try {
    await confirmBox(
      `撤销绑定令牌 #${row.id}（${warehouseLabel(row.warehouseId)}）？撤销后该令牌立即失效，PDA 扫码绑定将被拒绝；已撤销重复操作幂等。`,
      '撤销绑定令牌',
      { type: 'warning', testId: 'omp-pda-devices-token-revoke-dialog' },
    )
  } catch {
    return
  }
  tokenError.value = ''
  try {
    if (realMode) await revokeOmpPdaBindToken(getApiClient(), row.id)
    else revokeBindTokenLocal(store, row.id, 'ops01')
    ElMessage.success('绑定令牌已撤销')
    await loadTokens()
  } catch (e) {
    tokenError.value = `绑定令牌撤销失败：${pageErrorText(e)}`
  }
}

/**
 * 绑定令牌过期件清理面（深挖四十一轮，契约 OMP v1.0.66）：保留天数
 * 默认 30（后端默认明示预填，可改 0~36500，0=终态即清）；先 dry-run
 * 预览候选，天数与预览一致且候选>0 才可真清，真清二次确认；
 * 只删终态超期件，活跃令牌永不删。
 */
const cleanupDaysInput = ref('30')
const cleanupPreview = ref<PdaBindTokenCleanupResult | null>(null)
const cleanupPreviewDays = ref<number | null>(null)
const cleanupResult = ref('')
const cleanupBusy = ref(false)
const cleanupCanRun = computed(
  () =>
    cleanupPreview.value !== null &&
    cleanupPreviewDays.value !== null &&
    Number(cleanupDaysInput.value) === cleanupPreviewDays.value &&
    cleanupPreview.value.candidates > 0,
)

async function runCleanup(dryRun: boolean) {
  if (cleanupBusy.value) return
  const days = Number(cleanupDaysInput.value)
  if (!Number.isInteger(days) || days < 0 || days > 36500) {
    ElMessage.error('绑定令牌清理保留天数须为 0~36500 的整数')
    return
  }
  if (!dryRun) {
    try {
      await confirmBox(
        `确认真清保留 ${days} 天以外的终态绑定令牌？候选 ${cleanupPreview.value?.candidates ?? 0} 枚，删除不可恢复；活跃令牌永不删。`,
        '绑定令牌清理真清确认',
        {
          type: 'warning',
          testId: 'omp-pda-devices-token-cleanup-dialog',
          confirmButtonText: '确认真清',
        },
      )
    } catch {
      return
    }
  }
  cleanupBusy.value = true
  tokenError.value = ''
  try {
    const r = realMode
      ? await cleanupOmpPdaBindTokens(getApiClient(), days, dryRun)
      : cleanupBindTokensLocal(store, days, dryRun)
    if (dryRun) {
      cleanupPreview.value = r
      cleanupPreviewDays.value = days
      cleanupResult.value = `预览（dry-run，未删除）：保留 ${r.retentionDays} 天，候选 ${r.candidates} 枚`
    } else {
      cleanupPreview.value = null
      cleanupPreviewDays.value = null
      cleanupResult.value = `真清完成：候选 ${r.candidates} 枚，已删除 ${r.deleted} 枚`
      ElMessage.success('绑定令牌过期件清理完成')
      await loadTokens()
    }
  } catch (e) {
    tokenError.value = `绑定令牌清理失败：${pageErrorText(e)}`
  } finally {
    cleanupBusy.value = false
  }
}

onMounted(async () => {
  if (realMode) {
    try {
      realWarehouses.value = await listOmpWarehouses(getApiClient())
    } catch (e) {
      directoryError.value = `仓库目录加载失败：${pageErrorText(e)}`
    }
  }
  issueWarehouseId.value = warehouseOptions.value[0]?.id
  await loadDevices()
  await loadTokens()
})
</script>

<template>
  <div>
    <h2>PDA 设备管理</h2>
    <el-form inline>
      <el-form-item label="签发仓库">
        <el-select
          v-model="issueWarehouseId"
          style="width: 240px"
          data-testid="omp-pda-devices-issue-warehouse-select"
        >
          <el-option v-for="w in warehouseOptions" :key="w.id" :label="w.label" :value="w.id" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button
          type="primary"
          :loading="issuing"
          :disabled="issueWarehouseId === undefined"
          data-testid="omp-pda-devices-issue-button"
          @click="issueToken"
        >
          签发绑定令牌
        </el-button>
      </el-form-item>
    </el-form>
    <el-form inline>
      <el-form-item label="仓库">
        <el-select
          v-model="filterWarehouseId"
          clearable
          placeholder="全部仓库"
          style="width: 240px"
          data-testid="omp-pda-devices-warehouse-select"
          @change="applyFilters"
        >
          <el-option v-for="w in warehouseOptions" :key="w.id" :label="w.label" :value="w.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="状态">
        <el-select
          v-model="filterEnabled"
          clearable
          placeholder="全部"
          style="width: 140px"
          data-testid="omp-pda-devices-enabled-select"
          @change="applyFilters"
        >
          <el-option label="启用" :value="true" />
          <el-option label="停用" :value="false" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button data-testid="omp-pda-devices-query" @click="applyFilters">查询</el-button>
      </el-form-item>
    </el-form>
    <el-alert
      v-if="directoryError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      :title="directoryError"
      data-testid="omp-pda-devices-directory-error"
    />
    <el-alert
      v-if="error"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      :title="error"
      data-testid="omp-pda-devices-error"
    />
    <el-table :data="devices" border data-testid="omp-pda-devices-table" empty-text="暂无符合条件的数据">
      <el-table-column prop="deviceSerial" label="设备序列号" min-width="180" />
      <el-table-column label="仓库" min-width="200">
        <template #default="{ row }">{{ warehouseLabel(row.warehouseId) }}</template>
      </el-table-column>
      <el-table-column label="厂商 / 型号" min-width="160">
        <template #default="{ row }">
          {{ [row.vendor, row.model].filter(Boolean).join(' ') || '—' }}
        </template>
      </el-table-column>
      <el-table-column prop="appVersion" label="应用版本" width="110" />
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag :type="row.enabled ? 'success' : 'danger'">
            {{ row.enabled ? '启用' : '停用' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="电量" width="80">
        <template #default="{ row }">
          {{ row.batteryPercent === null ? '—' : `${row.batteryPercent}%` }}
        </template>
      </el-table-column>
      <el-table-column label="待同步" width="90">
        <template #default="{ row }">{{ row.pendingSyncCount ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="最后心跳" min-width="180">
        <template #default="{ row }">{{ row.lastHeartbeatAt ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="操作" width="110">
        <template #default="{ row }">
          <el-button
            size="small"
            :type="row.enabled ? 'danger' : 'success'"
            :data-testid="`omp-pda-devices-row-toggle-${row.id}`"
            @click="toggleEnabled(row)"
          >
            {{ row.enabled ? '停用' : '启用' }}
          </el-button>
        </template>
      </el-table-column>
    </el-table>
    <el-pagination
      v-model:current-page="currentPage"
      v-model:page-size="pageSize"
      :total="total"
      :page-sizes="[10, 20, 50, 100, 200]"
      layout="total, sizes, prev, pager, next"
      style="margin-top: 12px"
      data-testid="omp-pda-devices-pagination"
      @current-change="loadDevices"
      @size-change="applyFilters"
    />
    <h3 style="margin-top: 24px">绑定令牌</h3>
    <el-card shadow="never" style="margin-bottom: 16px" data-testid="omp-pda-devices-token-cleanup">
      <template #header>
        过期件清理（只删终态超保留期令牌，活跃永不删；先预览后真清）
      </template>
      <div style="display: flex; gap: 12px; align-items: center; flex-wrap: wrap">
        <el-input
          v-model="cleanupDaysInput"
          placeholder="保留天数（默认 30）"
          style="width: 200px"
          data-testid="omp-pda-devices-token-cleanup-days"
        />
        <el-button
          :loading="cleanupBusy"
          data-testid="omp-pda-devices-token-cleanup-dry-run"
          @click="runCleanup(true)"
        >
          预览候选（dry-run）
        </el-button>
        <el-button
          type="danger"
          :loading="cleanupBusy"
          :disabled="!cleanupCanRun"
          data-testid="omp-pda-devices-token-cleanup-run"
          @click="runCleanup(false)"
        >
          真清
        </el-button>
        <span v-if="cleanupResult" data-testid="omp-pda-devices-token-cleanup-result">
          {{ cleanupResult }}
        </span>
      </div>
    </el-card>
    <el-form inline>
      <el-form-item label="状态">
        <el-select
          v-model="tokenStatus"
          style="width: 160px"
          data-testid="omp-pda-devices-token-status-select"
          @change="applyTokenFilters"
        >
          <el-option label="有效" value="ACTIVE" />
          <el-option label="已消费" value="CONSUMED" />
          <el-option label="已撤销" value="REVOKED" />
          <el-option label="已过期" value="EXPIRED" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button data-testid="omp-pda-devices-token-query" @click="applyTokenFilters">
          查询
        </el-button>
      </el-form-item>
    </el-form>
    <el-alert
      v-if="tokenError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      :title="tokenError"
      data-testid="omp-pda-devices-token-error"
    />
    <p v-if="tokens.length === 0" data-testid="omp-pda-devices-token-empty">
      当前状态下暂无绑定令牌（明文仅签发时呈现一次，列表只呈现元数据）
    </p>
    <el-table :data="tokens" border data-testid="omp-pda-devices-token-table">
      <el-table-column prop="id" label="令牌编号" width="100" />
      <el-table-column label="仓库" min-width="200">
        <template #default="{ row }">{{ warehouseLabel(row.warehouseId) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag
            :type="row.status === 'ACTIVE' ? 'success' : row.status === 'REVOKED' ? 'danger' : 'info'"
          >
            {{ pdaBindTokenStatusLabel(row.status) }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="签发人" width="110">
        <template #default="{ row }">{{ row.issuedBy ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="签发时间" min-width="180">
        <template #default="{ row }">{{ row.createdAt ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="有效期至" min-width="180">
        <template #default="{ row }">{{ row.expiresAt }}</template>
      </el-table-column>
      <el-table-column label="消费 / 撤销" min-width="220">
        <template #default="{ row }">
          {{
            row.consumedAt
              ? `已消费 ${row.consumedAt}${row.consumedDeviceId ? `（设备 ${row.consumedDeviceId}）` : ''}`
              : row.revokedAt
                ? `已撤销 ${row.revokedAt}${row.revokedBy ? `（${row.revokedBy}）` : ''}`
                : '—'
          }}
        </template>
      </el-table-column>
      <el-table-column label="操作" width="110">
        <template #default="{ row }">
          <el-button
            v-if="row.status === 'ACTIVE'"
            size="small"
            type="danger"
            :data-testid="`omp-pda-devices-token-row-revoke-${row.id}`"
            @click="revokeToken(row)"
          >
            撤销
          </el-button>
          <span v-else>—</span>
        </template>
      </el-table-column>
    </el-table>
    <el-pagination
      v-model:current-page="tokenPage"
      v-model:page-size="tokenPageSize"
      :total="tokenTotal"
      :page-sizes="[10, 20, 50, 100, 200]"
      layout="total, sizes, prev, pager, next"
      style="margin-top: 12px"
      data-testid="omp-pda-devices-token-pagination"
      @current-change="loadTokens"
      @size-change="applyTokenFilters"
    />
    <el-dialog
      v-model="tokenDialogVisible"
      title="绑定令牌（仅呈现一次）"
      width="420px"
      data-testid="omp-pda-devices-token-dialog"
      @close="closeTokenDialog"
    >
      <div v-if="issued" style="text-align: center">
        <svg
          :viewBox="qrViewBox"
          width="260"
          height="260"
          role="img"
          aria-label="绑定令牌二维码"
          data-testid="omp-pda-devices-token-qr"
        >
          <rect width="100%" height="100%" fill="#ffffff" />
          <path :d="qrPath" fill="#000000" />
        </svg>
        <p>用 PDA 扫描端扫码绑定到「{{ warehouseLabel(issued.warehouseId) }}」</p>
        <p
          style="word-break: break-all; font-family: monospace"
          data-testid="omp-pda-devices-token-plaintext"
        >
          {{ issued.bindToken }}
        </p>
        <p data-testid="omp-pda-devices-token-expires">
          有效期至 {{ issued.expiresAt }}（24 小时、一次性，关闭后不可再查）
        </p>
        <el-button data-testid="omp-pda-devices-token-copy" @click="copyToken">
          复制明文
        </el-button>
      </div>
    </el-dialog>
  </div>
</template>
<style scoped>
/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
