<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { useDirtyFormDialog, useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
import {
  completeWmsRelabelWork,
  createRelabelWorkRecordLocal,
  createWmsRelabelWorkRecord,
  getApiClient,
  isRealApiMode,
  listWmsRelabelWorkRecords,
  listWmsRelabelWorkRecordsLocal,
  MOCK_OMS_RETURN_ORDERS,
  MOCK_RELABEL_WORK_RECORDS,
  pickRelabelWorkLocal,
  pickWmsRelabelWork,
  relabelWorkStatusLabel,
  startRelabelWorkLocal,
  startWmsRelabelWork,
  completeRelabelWorkLocal,
  type RelabelWorkRecordDto,
  type RelabelWorkStatus,
  pageErrorText,
} from '@fleex/shared'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadSeq = useRequestSeq()

/**
 * 换标服务（换标工作记录落点包 2026-12-10，契约 WMS v1.0.20，后端 §66）：
 * 退件换标作业队列——待处理 / 待拣货 / 处理中 / 已处理四页签与后端作业
 * 状态逐值对齐（UI 记录 WMS 换标服务实测页签）。建单守卫与状态机由后端
 * RelabelWorkService 定死：退件单须已结束清点、计划件数 ≤ 清点正品数、
 * 同行唯一未完成作业；完成时录实际换标件数——该件数是退件二次换标费等
 * 条件费用的计费触发量（TC-WP07-013：无作业记录不计费；0 件核销完成
 * 同样不构成计费凭证）。real 模式接 relabel-work-records 全面；mock 模式
 * 以 shared 本地规则同文案运行（建单基底 = OMS 退件页演示单集，页内种子）。
 * 装箱明细（fillBoxing 箱级记录）不在本包范围（见后端 §66 不臆造清单）。
 *
 * 仓库切换面（补齐包）：队列恒按壳层当前仓呈现——当前仓真源与壳层顶栏
 * 仓库切换器同状态（session.currentWarehouseCode，同异常件/盘点等队列页
 * 先例），切换即重载本仓队列、四状态页签计数随仓刷新（计数形态同
 * OutboundPendingView 的「标签（n）」）。当前仓数字 ID：real 以会话装配
 * 下发的 WarehouseOption.id 定仓，mock 以演示单集口径映射定仓，两者皆无
 * 时回 undefined 落会话上下文缺失错误区（A23）。
 */
const realMode = isRealApiMode()

const STATUS_TABS: { key: RelabelWorkStatus | 'ALL'; label: string }[] = [
  { key: 'ALL', label: '全部' },
  { key: 'PENDING', label: '待处理' },
  { key: 'TO_PICK', label: '待拣货' },
  { key: 'PROCESSING', label: '处理中' },
  { key: 'COMPLETED', label: '已处理' },
]
const activeTab = ref<RelabelWorkStatus | 'ALL'>('ALL')

/** mock 模式全仓工作集（页内种子起步、建单/推进就地演进；切仓只换呈现仓不清集） */
const allRecords = ref<RelabelWorkRecordDto[]>(
  realMode ? [] : MOCK_RELABEL_WORK_RECORDS.map((r) => ({ ...r })),
)
/** 当前仓队列行集（real 由服务端按仓回读、mock 由全仓工作集按仓过滤） */
const records = ref<RelabelWorkRecordDto[]>(realMode ? [] : [...allRecords.value])
const pageError = ref('')

/** 壳层当前仓（与顶栏仓库切换器同状态；标题/队列/计数均随此仓） */
const warehouseCode = computed(() => session.currentWarehouseCode)
/** mock 演示仓库代码 → 数字 ID（演示单集口径：MUSEZIYING = 1、MUSEEU01 = 2；仅 mock 用） */
const MOCK_WAREHOUSE_ID_BY_CODE: Record<string, number> = { MUSEZIYING: 1, MUSEEU01: 2 }

/**
 * 当前仓数字 ID：real 取会话装配真源（A23 sessionContext，缺失
 * undefined 报错明示）；mock 取演示映射（演示单集仓 ID 口径，
 * 与装配 id 不同源、不可混用）。
 */
const currentWarehouseId = computed<number | undefined>(() => {
  if (!realMode) {
    return warehouseCode.value ? MOCK_WAREHOUSE_ID_BY_CODE[warehouseCode.value] : undefined
  }
  return sessionContext().warehouseId
})

const visibleRecords = computed(() =>
  activeTab.value === 'ALL'
    ? records.value
    : records.value.filter((r) => r.status === activeTab.value),
)

/** 页签计数（当前仓全量按状态计，形态同 OutboundPendingView 的「标签（n）」） */
const tabCounts = computed<Record<string, number>>(() => {
  const counts: Record<string, number> = { ALL: records.value.length }
  for (const tab of STATUS_TABS.slice(1)) {
    counts[tab.key] = records.value.filter((r) => r.status === tab.key).length
  }
  return counts
})

function errorText(error: unknown): string {
  return pageErrorText(error)
}

function replaceRecord(next: RelabelWorkRecordDto) {
  const idx = records.value.findIndex((r) => r.id === next.id)
  if (idx >= 0) records.value.splice(idx, 1, next)
  else if (next.warehouseId === currentWarehouseId.value) records.value.push(next)
  if (!realMode) {
    const allIdx = allRecords.value.findIndex((r) => r.id === next.id)
    if (allIdx >= 0) allRecords.value.splice(allIdx, 1, next)
    else allRecords.value.push(next)
  }
}

async function load() {
  const isCurrentLoad = loadSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  pageError.value = ''
  if (!realMode) {
    const wid = currentWarehouseId.value ?? 1
    records.value = listWmsRelabelWorkRecordsLocal(allRecords.value, wid)
    return
  }
  const wid = currentWarehouseId.value
  if (wid === undefined) {
    pageError.value =
      '会话上下文缺失：会话装配无当前仓 warehouseId（请重新登录），无法加载换标作业队列'
    return
  }
  try {
    records.value = await listWmsRelabelWorkRecords(getApiClient(), { warehouseId: wid })
    if (!isCurrentLoad()) return
  } catch (error) {
    if (!isCurrentLoad()) return
    pageError.value = errorText(error)
  }
}

onMounted(load)

/** 壳层切仓 → 本仓队列与页签计数随仓重载（mock/real 同语义） */
watch(warehouseCode, () => {
  void load()
})

// --- 建单 -------------------------------------------------------------------

const createForm = reactive({
  returnOrderId: undefined as number | undefined,
  returnLineId: undefined as number | undefined,
  plannedQty: undefined as number | undefined,
  newFnsku: '',
  newFnskuBarcode: '',
})
const createError = ref('')
/** 深挖三十轮：新建作业 busy 守卫+成功清表单 */
const createBusy = ref(false)
function clearCreateForm() {
  createForm.returnOrderId = undefined
  createForm.returnLineId = undefined
  createForm.plannedQty = undefined
  createForm.newFnsku = ''
  createForm.newFnskuBarcode = ''
}

/** mock 建单基底客户/仓库映射（演示单集口径：5PAE001 = 客户 7、仓 MUSEZIYING = 1） */
const MOCK_CUSTOMER_ID_BY_CODE: Record<string, number> = { '5PAE001': 7, '5PAE002': 8 }

async function submitCreate() {
  if (createBusy.value) return
  createBusy.value = true
  try {
    await submitCreateInner()
  } finally {
    createBusy.value = false
  }
}

async function submitCreateInner() {
  createError.value = ''
  if (
    createForm.returnOrderId === undefined ||
    createForm.returnLineId === undefined ||
    createForm.plannedQty === undefined
  ) {
    createError.value = '退件单、退件行与计划换标件数必填'
    return
  }
  const payload = {
    returnOrderId: createForm.returnOrderId,
    returnLineId: createForm.returnLineId,
    plannedQty: createForm.plannedQty,
    newFnsku: createForm.newFnsku.trim() || null,
    newFnskuBarcode: createForm.newFnskuBarcode.trim() || null,
  }
  if (realMode) {
    try {
      const created = await createWmsRelabelWorkRecord(getApiClient(), payload)
      replaceRecord(created)
      clearCreateForm()
      ElMessage.success(`换标作业 ${created.docNo} 已建立`)
    } catch (error) {
      createError.value = errorText(error)
    }
    return
  }
  const order = MOCK_OMS_RETURN_ORDERS.find((o) => o.id === payload.returnOrderId)
  if (!order) {
    createError.value = `[NOT_FOUND] 退件单不存在: ${payload.returnOrderId}`
    return
  }
  const nextId = Math.max(0, ...allRecords.value.map((r) => r.id)) + 1
  const result = createRelabelWorkRecordLocal(allRecords.value, {
    order,
    lineId: payload.returnLineId,
    customerId: MOCK_CUSTOMER_ID_BY_CODE[order.customerCode] ?? 7,
    warehouseId: currentWarehouseId.value ?? 1,
    plannedQty: payload.plannedQty,
    newFnsku: payload.newFnsku,
    newFnskuBarcode: payload.newFnskuBarcode,
    nextId,
    docNo: `FRST${String(nextId).padStart(8, '0')}`,
    nowIso: new Date().toISOString(),
  })
  if (!result.ok || !result.record) {
    createError.value = `${pageErrorText(result)}`
    return
  }
  replaceRecord(result.record)
  clearCreateForm()
  ElMessage.success(`换标作业 ${result.record.docNo} 已建立`)
}

// --- 作业推进 ---------------------------------------------------------------

async function runTransition(id: number, action: 'start' | 'pick') {
  if (realMode) {
    try {
      const next =
        action === 'start'
          ? await startWmsRelabelWork(getApiClient(), id)
          : await pickWmsRelabelWork(getApiClient(), id)
      replaceRecord(next)
      ElMessage.success(`换标作业 ${next.docNo} 已更新`)
    } catch (error) {
      ElMessage.error(errorText(error))
    }
    return
  }
  const result =
    action === 'start'
      ? startRelabelWorkLocal(records.value, id, new Date().toISOString())
      : pickRelabelWorkLocal(records.value, id, new Date().toISOString())
  if (!result.ok || !result.record) {
    ElMessage.error(`${pageErrorText(result)}`)
    return
  }
  replaceRecord(result.record)
  ElMessage.success(`换标作业 ${result.record.docNo} 已更新`)
}

const completeDialog = reactive({
  visible: false,
  recordId: 0,
  qty: undefined as number | undefined,
})
const completeError = ref('')
// 深挖二十六轮：完成换标弹窗脏守卫（visible/recordId 不入快照，completeError 不入）
const {
  markClean: markCompleteClean,
  onClosed: onCompleteClosed,
  beforeClose: completeBeforeClose,
  saving: completeSaving,
  runSaving: runCompleteSaving,
  requestClose: requestCloseComplete,
} = useDirtyFormDialog(() => (completeDialog.visible ? { qty: completeDialog.qty } : null), {
  leave: 'wms-relabel-complete-dirty-leave-dialog',
  close: 'wms-relabel-complete-dirty-close-dialog',
})

function openComplete(row: RelabelWorkRecordDto) {
  completeDialog.visible = true
  completeDialog.recordId = row.id
  completeDialog.qty = row.plannedQty
  completeError.value = ''
  markCompleteClean()
}

// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitComplete() {
  await runCompleteSaving(async () => {
    await submitCompleteInner()
  })
}
async function submitCompleteInner() {
  completeError.value = ''
  if (completeDialog.qty === undefined) {
    completeError.value = '实际换标件数必填'
    return
  }
  const id = completeDialog.recordId
  if (realMode) {
    try {
      const next = await completeWmsRelabelWork(getApiClient(), id, completeDialog.qty)
      replaceRecord(next)
      markCompleteClean()
      completeDialog.visible = false
      ElMessage.success(`换标作业 ${next.docNo} 已完成`)
    } catch (error) {
      completeError.value = errorText(error)
    }
    return
  }
  const result = completeRelabelWorkLocal(
    records.value,
    id,
    completeDialog.qty,
    new Date().toISOString(),
  )
  if (!result.ok || !result.record) {
    completeError.value = `${pageErrorText(result)}`
    return
  }
  replaceRecord(result.record)
  markCompleteClean()
  completeDialog.visible = false
  ElMessage.success(`换标作业 ${result.record.docNo} 已完成`)
}
</script>

<template>
  <section class="relabel-page">
    <header class="page-head">
      <h2>
        换标服务<template v-if="warehouseCode">（{{ warehouseCode }}）</template>
      </h2>
      <p class="hint">
        换标作业以作业记录为计费触发凭证：无已完成记录不计退件二次换标费，
        实际换标件数按完成录入计（TC-WP07-013）。
      </p>
    </header>

    <p v-if="pageError" class="error" data-testid="wms-relabel-page-error">{{ pageError }}</p>

    <el-tabs v-model="activeTab" data-testid="wms-relabel-tabs">
      <el-tab-pane
        v-for="tab in STATUS_TABS"
        :key="tab.key"
        :name="tab.key"
        :label="`${tab.label}（${tabCounts[tab.key] ?? 0}）`"
        :data-testid="`wms-relabel-tab-${tab.key.toLowerCase()}`"
      />
    </el-tabs>

    <el-table :data="visibleRecords" data-testid="wms-relabel-table">
      <el-table-column prop="docNo" label="任务号" min-width="130" />
      <el-table-column prop="returnOrderId" label="退件单 ID" width="100" />
      <el-table-column prop="returnLineId" label="退件行 ID" width="100" />
      <el-table-column prop="productId" label="产品 ID" width="90" />
      <el-table-column label="新 FNSKU" min-width="120">
        <template #default="{ row }">{{ row.newFnsku ?? '—' }}</template>
      </el-table-column>
      <el-table-column prop="plannedQty" label="计划件数" width="90" />
      <el-table-column prop="completedQty" label="实际件数" width="90" />
      <el-table-column label="状态" width="90">
        <template #default="{ row }">{{ relabelWorkStatusLabel(row.status) }}</template>
      </el-table-column>
      <el-table-column label="操作" min-width="220">
        <template #default="{ row }">
          <el-button
            v-if="row.status === 'PENDING'"
            size="small"
            type="primary"
            :data-testid="`wms-relabel-start-btn-${row.id}`"
            @click="runTransition(row.id, 'start')"
          >
            确认并开始处理
          </el-button>
          <el-button
            v-else-if="row.status === 'TO_PICK'"
            size="small"
            type="primary"
            :data-testid="`wms-relabel-pick-btn-${row.id}`"
            @click="runTransition(row.id, 'pick')"
          >
            拣货确认
          </el-button>
          <el-button
            v-else-if="row.status === 'PROCESSING'"
            size="small"
            type="primary"
            :data-testid="`wms-relabel-complete-btn-${row.id}`"
            @click="openComplete(row)"
          >
            完成换标
          </el-button>
          <span v-else>—</span>
        </template>
      </el-table-column>
    </el-table>

    <el-card class="create-card">
      <template #header>新建换标作业</template>
      <el-form label-width="110px">
        <el-form-item label="退件单 ID">
          <el-input-number
            v-model="createForm.returnOrderId"
            :min="1"
            data-testid="wms-relabel-create-order-input"
          />
        </el-form-item>
        <el-form-item label="退件行 ID">
          <el-input-number
            v-model="createForm.returnLineId"
            :min="1"
            data-testid="wms-relabel-create-line-input"
          />
        </el-form-item>
        <el-form-item label="计划换标件数">
          <el-input-number
            v-model="createForm.plannedQty"
            :min="1"
            data-testid="wms-relabel-create-qty-input"
          />
        </el-form-item>
        <el-form-item label="新 FNSKU">
          <el-input v-model="createForm.newFnsku" data-testid="wms-relabel-create-fnsku-input" />
        </el-form-item>
        <el-form-item label="新 FNSKU 条码">
          <el-input
            v-model="createForm.newFnskuBarcode"
            data-testid="wms-relabel-create-barcode-input"
          />
        </el-form-item>
        <p v-if="createError" class="error" data-testid="wms-relabel-create-error">
          {{ createError }}
        </p>
        <el-button
          type="primary"
          data-testid="wms-relabel-create-btn"
          :loading="createBusy"
          :disabled="createBusy"
          @click="submitCreate"
        >
          建立作业
        </el-button>
      </el-form>
    </el-card>

    <el-dialog
      v-model="completeDialog.visible"
      title="完成换标作业"
      width="420px"
      data-testid="wms-relabel-complete-dialog"
      :before-close="completeBeforeClose"
      @closed="onCompleteClosed"
    >
      <el-form label-width="110px">
        <el-form-item label="实际换标件数">
          <el-input-number
            v-model="completeDialog.qty"
            :min="0"
            data-testid="wms-relabel-complete-qty-input"
          />
        </el-form-item>
        <p class="hint">填 0 = 核销完成：作业关闭但不构成计费凭证，换标类费用不计。</p>
        <p v-if="completeError" class="error" data-testid="wms-relabel-complete-error">
          {{ completeError }}
        </p>
      </el-form>
      <template #footer>
        <el-button
          data-testid="wms-relabel-complete-cancel-btn"
          @click="requestCloseComplete(() => (completeDialog.visible = false))"
          >取消</el-button
        >
        <el-button
          data-testid="wms-relabel-complete-confirm-btn"
          type="primary"
          :loading="completeSaving"
          :disabled="completeSaving"
          @click="submitComplete"
        >
          确认完成
        </el-button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.relabel-page {
  padding: 16px;
}
.page-head h2 {
  margin: 0 0 4px;
}
.hint {
  color: var(--el-text-color-secondary);
  font-size: 13px;
}
.error {
  color: var(--el-color-danger);
}
.create-card {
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
