<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  confirmInterception,
  MOCK_CUSTOMERS,
  MOCK_INTERCEPTIONS,
  MOCK_OUTBOUND_ORDERS,
  MOCK_RETURN_TO_STOCK,
  rejectInterception,
  wmsInterceptionQueue,
  type InterceptionRequestRecord,
  type OutboundOrderRecord,
  type ReturnToStockRecord,
  confirmWmsInterception,
  customerCodeDirectory,
  getApiClient,
  getWmsReturnToStock,
  interceptionFromDto,
  interceptionStatusLabel,
  isRealApiMode,
  listWmsCustomers,
  listWmsInterceptionQueue,
  listWmsLocations,
  listWmsOutboundOrders,
  locationCodeDirectory,
  pageErrorText,
  rejectWmsInterception,
  returnToStockFromDto,
  wmsQueueRowFromDto,
} from '@fleex/shared'
import { useDirtyFormDialog, useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadQueueSeq = useRequestSeq()

/** §107 接线一：real 截单队列/确认/拒绝/回库单走服务端；
 * backend §142 截单单新终态 CANCELLED（异常处置收口）经已处置表呈现，
 * 不回落待处理队列。 */
const realMode = isRealApiMode()

/**
 * WMS 截单处理队列（第 4 波）：OMS 发起的截单申请 FIFO 呈现（后端队列同序），
 * 确认截单在一个动作内闭环（回库上架单呈现：回架库位 = 原锁定库位），
 * 拒绝必填原因；停用客户标记列与待处理列表同口径。
 */
const orders = ref<OutboundOrderRecord[]>(
  realMode
    ? []
    : MOCK_OUTBOUND_ORDERS.map((o) => ({
        ...o,
        lines: o.lines.map((l) => ({ ...l })),
        parcels: o.parcels.map((p) => ({ ...p })),
      })),
)
const requests = ref<InterceptionRequestRecord[]>(
  realMode ? [] : MOCK_INTERCEPTIONS.map((r) => ({ ...r })),
)
const returns = ref<ReturnToStockRecord[]>(
  realMode ? [] : MOCK_RETURN_TO_STOCK.map((r) => ({ ...r })),
)
const loadError = ref('')
/** 深挖三十轮：客户/库位目录失败独立收集，主队列照常赋值、旧目录保留 */
const directoryErrors = ref<Record<string, string>>({})
const directoryError = computed(() => Object.values(directoryErrors.value).join('；'))
function setDirectoryError(key: string, message: string | null) {
  const next = { ...directoryErrors.value }
  if (message) next[key] = message
  else delete next[key]
  directoryErrors.value = next
}
const disabledCodes = ref<Set<string>>(new Set())
const locationDirectory = ref<Map<number, string>>(new Map())
const customerDirectoryRef = ref<Map<number, string>>(new Map())
const outboundCodeByIdRef = ref<Map<number, string>>(new Map())
/** 本会话确认/拒绝回读的终态单（队列面只回待处理，终态靠回读留痕呈现） */
const sessionDisposed = ref<InterceptionRequestRecord[]>([])
async function loadQueue() {
  const isCurrentLoadQueue = loadQueueSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const warehouseId = sessionContext().warehouseId
  if (warehouseId === undefined) {
    loadError.value = '会话上下文缺失：无当前仓 warehouseId，无法加载截单队列'
    return
  }
  const client = getApiClient()
  const mainErrors: string[] = []
  const [queue, outboundRows, customers, locations] = await Promise.all([
    listWmsInterceptionQueue(client, warehouseId).catch((error: unknown) => {
      mainErrors.push(`截单队列加载失败：${pageErrorText(error)}`)
      return null
    }),
    listWmsOutboundOrders(client, warehouseId).catch((error: unknown) => {
      mainErrors.push(`出库单加载失败：${pageErrorText(error)}`)
      return null
    }),
    listWmsCustomers(client).catch((error: unknown) => {
      setDirectoryError('customers', `客户目录加载失败：${pageErrorText(error)}`)
      return null
    }),
    listWmsLocations(client, warehouseId).catch((error: unknown) => {
      setDirectoryError('locations', `库位目录加载失败：${pageErrorText(error)}`)
      return null
    }),
  ])
  if (!isCurrentLoadQueue()) return
  if (customers) {
    customerDirectoryRef.value = customerCodeDirectory(customers)
    setDirectoryError('customers', null)
  }
  if (locations) {
    locationDirectory.value = locationCodeDirectory(locations)
    setDirectoryError('locations', null)
  }
  const customerDirectory = customerDirectoryRef.value
  if (outboundRows) {
    outboundCodeByIdRef.value = new Map(outboundRows.map((r) => [r.order.id, r.order.docNo]))
    orders.value = outboundRows.map((r) =>
      wmsQueueRowFromDto(r, {
        warehouseCode: session.currentWarehouseCode,
        customerCodeById: customerDirectory,
      }),
    )
    disabledCodes.value = new Set(
      outboundRows.filter((r) => r.customerDisabled).map((r) => r.order.docNo),
    )
  }
  if (queue) {
    requests.value = queue.map((dto) =>
      interceptionFromDto(dto, {
        outboundCodeById: outboundCodeByIdRef.value,
        customerCodeById: customerDirectory,
        warehouseCode: session.currentWarehouseCode,
      }),
    )
  }
  loadError.value = mainErrors.join('；')
}
onMounted(() => {
  if (realMode) void loadQueue()
})
watch(
  () => session.currentWarehouseCode,
  () => {
    if (realMode) {
      returns.value = []
      void loadQueue()
    }
  },
)
const queue = computed(() => wmsInterceptionQueue(requests.value))
/** 已处置截单单（COMPLETED/REJECTED/CANCELLED 终态呈现，backend §142） */
const disposed = computed(() => {
  const seen = new Set<string>()
  return [
    ...sessionDisposed.value,
    ...requests.value.filter((r) => r.status !== 'REQUESTED'),
  ].filter((r) => !seen.has(r.id) && seen.add(r.id))
})
function rememberDisposed(dto: Parameters<typeof interceptionFromDto>[0]) {
  const rec = interceptionFromDto(dto, {
    outboundCodeById: outboundCodeByIdRef.value,
    customerCodeById: customerDirectoryRef.value,
    warehouseCode: session.currentWarehouseCode,
  })
  sessionDisposed.value = [rec, ...sessionDisposed.value.filter((r) => r.id !== rec.id)]
}
const disabledByOrder = computed(() => {
  const map = new Map<string, boolean>()
  for (const o of orders.value) {
    map.set(
      o.code,
      realMode
        ? disabledCodes.value.has(o.code)
        : MOCK_CUSTOMERS.find((c) => c.code === o.customerCode)?.status === '停用',
    )
  }
  return map
})
const stageLabel = (s: string) =>
  ({ PRE_WAVE: '波次前', IN_WAVE: '波次内', PICKED: '已拣货', PACKED: '已打包' })[s] ?? s
function rtsLinesText(row: ReturnToStockRecord): string {
  return row.lines.map((l) => `${l.sku} ×${l.qty} → ${l.locationCode}`).join('；')
}

function replaceOrder(next: OutboundOrderRecord) {
  const idx = orders.value.findIndex((o) => o.code === next.code)
  if (idx >= 0) orders.value[idx] = next
}
function replaceRequest(next: InterceptionRequestRecord) {
  const idx = requests.value.findIndex((r) => r.id === next.id)
  if (idx >= 0) requests.value[idx] = next
}

async function doConfirm(req: InterceptionRequestRecord) {
  if (realMode) {
    let dto
    try {
      dto = await confirmWmsInterception(getApiClient(), Number(req.id))
    } catch (error) {
      loadError.value = `截单确认失败：${pageErrorText(error)}`
      return
    }
    // 深挖三十轮：确认成功先记终态+报成功；回库单回读/队列刷新失败单独明示，
    // 不误报「截单确认失败」
    rememberDisposed(dto)
    ElMessage.success(
      dto.completionMode === 'DIRECT_CANCEL'
        ? '截单确认完成：直接取消（无回库单）'
        : '截单确认完成：回库单已落服务端',
    )
    let rtsError = ''
    if (dto.returnToStockDocNo) {
      try {
        const rts = await getWmsReturnToStock(getApiClient(), Number(req.id))
        returns.value.unshift(
          returnToStockFromDto(rts, {
            outboundCode: req.outboundCode,
            locationCodeById: locationDirectory.value,
          }),
        )
      } catch (error) {
        rtsError = `截单已确认、回库单回读失败请刷新：${pageErrorText(error)}`
      }
    }
    await loadQueue()
    if (rtsError) {
      loadError.value = loadError.value ? `${rtsError}；${loadError.value}` : rtsError
    } else if (loadError.value) {
      loadError.value = `截单已确认、队列刷新失败请手动刷新（${loadError.value}）`
    }
    return
  }
  const order = orders.value.find((o) => o.code === req.outboundCode)
  if (!order) return
  const res = confirmInterception(order, req)
  replaceRequest(res.request)
  replaceOrder(res.order)
  if (res.returnToStock) returns.value.push(res.returnToStock)
  ElMessage.success(
    res.request.completionMode === 'DIRECT_CANCEL'
      ? '截单确认完成：波次前直接取消（无回库单）'
      : '截单确认完成：已生成回库上架单，锁定释放、订单取消',
  )
}

const rejectDialog = reactive({ visible: false, requestId: '', reason: '' })
// 深挖二十六轮：拒绝截单弹窗脏守卫（visible/requestId 不入快照）
const {
  markClean: markRejectClean,
  onClosed: onRejectClosed,
  beforeClose: rejectBeforeClose,
  saving: rejectSaving,
  runSaving: runRejectSaving,
  requestClose: requestCloseReject,
} = useDirtyFormDialog(() => (rejectDialog.visible ? { reason: rejectDialog.reason } : null), {
  leave: 'wms-interception-reject-dirty-leave-dialog',
  close: 'wms-interception-reject-dirty-close-dialog',
})
function openReject(req: InterceptionRequestRecord) {
  rejectDialog.requestId = req.id
  rejectDialog.reason = ''
  rejectDialog.visible = true
  markRejectClean()
}
// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitReject() {
  await runRejectSaving(async () => {
    await submitRejectInner()
  })
}
async function submitRejectInner() {
  const req = requests.value.find((r) => r.id === rejectDialog.requestId)
  if (realMode) {
    if (!req) return
    if (!rejectDialog.reason.trim()) return ElMessage.error('拒绝原因必填')
    try {
      const dto = await rejectWmsInterception(
        getApiClient(),
        Number(req.id),
        rejectDialog.reason.trim(),
      )
      rememberDisposed(dto)
      markRejectClean()
      rejectDialog.visible = false
      ElMessage.success('截单已拒绝并落服务端')
      await loadQueue()
      if (loadError.value) {
        loadError.value = `截单已拒绝、队列刷新失败请手动刷新（${loadError.value}）`
      }
    } catch (error) {
      loadError.value = `截单拒绝失败：${pageErrorText(error)}`
    }
    return
  }
  const order = orders.value.find((o) => o.code === req?.outboundCode)
  if (!req || !order) return
  const res = rejectInterception(order, req, rejectDialog.reason.trim())
  if (!res.ok) return ElMessage.error(res.message)
  replaceRequest(res.request)
  replaceOrder(res.order)
  markRejectClean()
  rejectDialog.visible = false
  ElMessage.success(res.message)
}
</script>

<template>
  <div>
    <h2 class="page-title">截单处理队列</h2>
    <el-alert
      v-if="loadError || directoryError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      data-testid="wms-interception-error"
      :title="[loadError, directoryError].filter(Boolean).join('；')"
    />
    <p class="note">
      OMS 发起、WMS 处置，FIFO 顺序呈现；确认截单即生成回库上架单（回架库位 = 原锁定库位、
      已打包包裹回架移除），无冻结的「处理中」终态（批次 B 领星死锁缺陷的修正口径）。
    </p>
    <el-table :data="queue" border data-testid="wms-interception-table">
      <el-table-column prop="id" label="申请号" width="150" />
      <el-table-column prop="outboundCode" label="出库单号" width="160" />
      <el-table-column label="阶段快照" width="110">
        <template #default="{ row }">{{ stageLabel(row.stage) }}</template>
      </el-table-column>
      <el-table-column prop="createdAtIso" label="申请时间（FIFO）" width="200" />
      <el-table-column label="客户标记" width="130">
        <template #default="{ row }">
          <el-tag v-if="disabledByOrder.get(row.outboundCode)" type="danger">客户已停用</el-tag>
          <span v-else>-</span>
        </template>
      </el-table-column>
      <el-table-column label="处置" width="190">
        <template #default="{ row }">
          <el-button
            size="small"
            type="primary"
            :data-testid="`wms-interception-row-confirm-${row.id}`"
            @click="doConfirm(row)"
            >确认截单</el-button
          >
          <el-button
            size="small"
            type="danger"
            :data-testid="`wms-interception-row-reject-${row.id}`"
            @click="openReject(row)"
            >拒绝</el-button
          >
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-if="queue.length === 0" description="暂无待处理截单申请" />

    <h3 class="section-title">已处置截单单</h3>
    <el-table :data="disposed" border data-testid="wms-interception-disposed-table">
      <el-table-column prop="id" label="申请号" width="150" />
      <el-table-column prop="outboundCode" label="出库单号" width="160" />
      <el-table-column label="阶段快照" width="110">
        <template #default="{ row }">{{ stageLabel(row.stage) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="220">
        <template #default="{ row }">{{ interceptionStatusLabel(row.status) }}</template>
      </el-table-column>
      <el-table-column prop="rejectReason" label="拒绝原因" min-width="160" />
    </el-table>
    <el-empty v-if="disposed.length === 0" description="暂无已处置截单单" />

    <h3 class="section-title">回库上架单（截单确认产物）</h3>
    <el-table :data="returns" border data-testid="wms-interception-returns-table">
      <el-table-column prop="code" label="回库单号" width="150" />
      <el-table-column prop="outboundCode" label="来源出库单" width="160" />
      <el-table-column label="回架明细（SKU × 数量 → 库位）" min-width="300">
        <template #default="{ row }">{{ rtsLinesText(row) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">{{
          row.status === 'COMPLETED' ? '已回架' : row.status
        }}</template>
      </el-table-column>
    </el-table>
    <el-empty v-if="returns.length === 0" description="暂无回库上架单" />

    <el-dialog
      v-model="rejectDialog.visible"
      title="拒绝截单"
      width="420px"
      data-testid="wms-interception-reject-dialog"
      :before-close="rejectBeforeClose"
      @closed="onRejectClosed"
    >
      <el-form label-width="80px">
        <el-form-item label="拒绝原因">
          <el-input
            v-model="rejectDialog.reason"
            placeholder="必填，OMS 可见"
            data-testid="wms-interception-reject-reason-input"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="wms-interception-dialog-cancel"
          @click="requestCloseReject(() => (rejectDialog.visible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="wms-interception-dialog-confirm"
          :loading="rejectSaving"
          :disabled="rejectSaving"
          @click="submitReject"
          >提交拒绝</el-button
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
