<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  getApiClient,
  getOmsRelabelWorkRecord,
  getOmsRelabelWorkRecordLocal,
  isRealApiMode,
  listOmsRelabelWorkRecords,
  listOmsRelabelWorkRecordsLocal,
  MOCK_RELABEL_WORK_RECORDS,
  relabelWorkStatusLabel,
  type RelabelWorkRecordDto,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadSeq = useRequestSeq()
const openDetailSeq = useRequestSeq()

/**
 * 换标服务（OMS 只读可见面；换标工作记录落点包 2026-12-10，契约 OMS
 * v1.0.21，后端 §66）：客户只看本客户退件的换标作业进度——状态、计划/
 * 实际件数与换标目标 FNSKU。建单与作业推进在 WMS 换标服务面完成，本面
 * 无任何写入口（后端写方法回 405）。real 模式范围由 account 归属客户在
 * 服务端定死；mock 模式以本地规则按演示客户定界（他人记录不出现、详情
 * 未命中回不存在文案，不泄露存在性）。
 */
const realMode = isRealApiMode()
const account = computed(() => session.result?.profile.account ?? '')
/** mock 定界客户 id（演示客户一 = 7，与 shared 换标页种子口径一致） */
const mockCustomerId = computed(() => 7)

const records = ref<RelabelWorkRecordDto[]>(
  realMode ? [] : MOCK_RELABEL_WORK_RECORDS.map((r) => ({ ...r })),
)
const pageError = ref('')
const detail = ref<RelabelWorkRecordDto | null>(null)
const detailError = ref('')

function errorText(error: unknown): string {
  return pageErrorText(error)
}

async function load() {
  const isCurrentLoad = loadSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) {
    records.value = listOmsRelabelWorkRecordsLocal(records.value, mockCustomerId.value)
    return
  }
  try {
    records.value = await listOmsRelabelWorkRecords(getApiClient(), account.value)
    if (!isCurrentLoad()) return
  } catch (error) {
    if (!isCurrentLoad()) return
    pageError.value = errorText(error)
  }
}

onMounted(load)

async function openDetail(row: RelabelWorkRecordDto) {
  const isCurrentOpenDetail = openDetailSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  detailError.value = ''
  detail.value = null
  if (realMode) {
    try {
      detail.value = await getOmsRelabelWorkRecord(getApiClient(), account.value, row.id)
    } catch (error) {
      if (!isCurrentOpenDetail()) return
      detailError.value = errorText(error)
    }
    return
  }
  if (!isCurrentOpenDetail()) return
  const found = getOmsRelabelWorkRecordLocal(records.value, mockCustomerId.value, row.id)
  if (!found) detailError.value = `[NOT_FOUND] 换标作业记录不存在: ${row.id}`
  else detail.value = found
}
</script>

<template>
  <section class="relabel-page">
    <header class="page-head">
      <h2>换标服务</h2>
      <p class="hint">
        本客户退件的换标作业进度（只读）：换标由仓库作业完成，实际换标件数
        以作业完成录入为准，相关费用按作业记录计。
      </p>
    </header>

    <p v-if="pageError" class="error" data-testid="oms-relabel-page-error">{{ pageError }}</p>

    <el-table :data="records" data-testid="oms-relabel-table">
      <el-table-column prop="docNo" label="任务号" min-width="130" />
      <el-table-column prop="returnOrderId" label="退件单 ID" width="100" />
      <el-table-column label="新 FNSKU" min-width="120">
        <template #default="{ row }">{{ row.newFnsku ?? '—' }}</template>
      </el-table-column>
      <el-table-column prop="plannedQty" label="计划件数" width="90" />
      <el-table-column prop="completedQty" label="实际件数" width="90" />
      <el-table-column label="状态" width="90">
        <template #default="{ row }">{{ relabelWorkStatusLabel(row.status) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="100">
        <template #default="{ row }">
          <el-button
            size="small"
            :data-testid="`oms-relabel-detail-btn-${row.id}`"
            @click="openDetail(row)"
          >
            详情
          </el-button>
        </template>
      </el-table-column>
    </el-table>

    <p v-if="detailError" class="error" data-testid="oms-relabel-detail-error">{{ detailError }}</p>

    <el-descriptions
      v-if="detail"
      :column="2"
      border
      class="detail"
      data-testid="oms-relabel-detail"
    >
      <el-descriptions-item label="任务号">{{ detail.docNo }}</el-descriptions-item>
      <el-descriptions-item label="状态">
        {{ relabelWorkStatusLabel(detail.status) }}
      </el-descriptions-item>
      <el-descriptions-item label="退件单 ID">{{ detail.returnOrderId }}</el-descriptions-item>
      <el-descriptions-item label="退件行 ID">{{ detail.returnLineId }}</el-descriptions-item>
      <el-descriptions-item label="新 FNSKU">{{ detail.newFnsku ?? '—' }}</el-descriptions-item>
      <el-descriptions-item label="新 FNSKU 条码">
        {{ detail.newFnskuBarcode ?? '—' }}
      </el-descriptions-item>
      <el-descriptions-item label="计划件数">{{ detail.plannedQty }}</el-descriptions-item>
      <el-descriptions-item label="实际件数">{{ detail.completedQty }}</el-descriptions-item>
    </el-descriptions>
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
.detail {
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

/* OMS 客户自助：费用/余额数字等宽、时间线与状态呈现 */
.tl-step{font-weight:600;color:var(--fs-navy-900)}
.tl-arrow{color:var(--fs-navy-300)}
.anomaly-text{color:var(--fs-exception);font-weight:700}
.secret{font-variant-numeric:tabular-nums;word-break:break-all}
.codes{font-variant-numeric:tabular-nums}
.full-width{width:100%}
</style>
