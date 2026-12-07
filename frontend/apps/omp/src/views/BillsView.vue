<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  BILL_STATUS_LABELS,
  MOCK_BILLS,
  MOCK_CUSTOMERS,
  MOCK_FEE_DOCUMENTS,
  auditBill,
  billWriteOffState,
  billableDocuments,
  discardBill,
  exportBill,
  formatMoney,
  generateBill,
  writeOffBill,
  type BillRecord,
  type FeeDocumentRecord,
} from '@fleex/shared'

/** 应收账单：生成（汇集已计费费用单）→ 审核 → OMS 确认 → 核销；废弃回滚；导出走任务中心 */
const bills = ref<BillRecord[]>(structuredClone(MOCK_BILLS))
const docs = ref<FeeDocumentRecord[]>(structuredClone(MOCK_FEE_DOCUMENTS))

// ---- 生成账单 ----
const genForm = reactive({ customerCode: '5PAE001', docNo: 'BL-20261206-001' })
const selectedDocs = ref<FeeDocumentRecord[]>([])
const billable = computed(() => billableDocuments(docs.value, genForm.customerCode, 'USD'))
function onSelectionChange(rows: FeeDocumentRecord[]) {
  selectedDocs.value = rows
}
function runGenerate() {
  try {
    const { bill, documents } = generateBill({
      docNo: genForm.docNo,
      customerCode: genForm.customerCode,
      documents: selectedDocs.value,
      createdAtIso: new Date().toISOString(),
    })
    bills.value = [bill, ...bills.value]
    const updated = new Map(documents.map((d) => [d.docNo, d]))
    docs.value = docs.value.map((d) => updated.get(d.docNo) ?? d)
    selectedDocs.value = []
    ElMessage.success(`账单 ${bill.docNo} 已生成，所选费用单已转已出账`)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  }
}

// ---- 账单动作 ----
const writeOffVisible = ref(false)
const writeOffForm = reactive({ amount: '' })
const activeBill = ref<BillRecord | null>(null)

function replaceBill(next: BillRecord) {
  bills.value = bills.value.map((b) => (b.docNo === next.docNo ? next : b))
}

function runAudit(bill: BillRecord) {
  try {
    replaceBill(auditBill(bill))
    ElMessage.success('已审核：账单进入对账中，OMS 侧可见')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  }
}

function openWriteOff(bill: BillRecord) {
  activeBill.value = bill
  writeOffForm.amount = ''
  writeOffVisible.value = true
}
function runWriteOff() {
  const bill = activeBill.value
  if (!bill) return
  try {
    replaceBill(writeOffBill(bill, writeOffForm.amount || '0'))
    writeOffVisible.value = false
    ElMessage.success('核销已记录（核销状态与金额同步 OMS）')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  }
}

async function runDiscard(bill: BillRecord) {
  try {
    await ElMessageBox.confirm(
      '废弃后账单内费用单将回滚为已计费、调整过账等额冲回，确定废弃？',
      '废弃账单',
      { type: 'warning' },
    )
  } catch {
    return
  }
  try {
    const contained = docs.value.filter((d) => bill.feeDocNos.includes(d.docNo))
    const { bill: discarded, documents } = discardBill(bill, contained)
    replaceBill(discarded)
    const updated = new Map(documents.map((d) => [d.docNo, d]))
    docs.value = docs.value.map((d) => updated.get(d.docNo) ?? d)
    ElMessage.success('账单已废弃，费用单已回滚')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  }
}

function runExport(bill: BillRecord) {
  const task = exportBill(bill, new Date().toISOString())
  if (task.status === 'SUCCESS') {
    ElMessage.success(`导出任务 #${task.id} 已完成：${task.fileName ?? ''}（任务中心可下载）`)
  } else {
    ElMessage.error(`导出失败：${task.failureReason ?? ''}`)
  }
}

const detail = ref<BillRecord | null>(null)
const detailVisible = ref(false)
function openDetail(bill: BillRecord) {
  detail.value = bill
  detailVisible.value = true
}
</script>

<template>
  <div>
    <h2>应收账单</h2>

    <el-card shadow="never" style="margin-bottom: 16px">
      <template #header>生成账单（勾选已计费费用单汇集，生成即转已出账）</template>
      <div style="display: flex; gap: 12px; margin-bottom: 12px">
        <el-select
          v-model="genForm.customerCode"
          style="width: 200px"
          data-testid="omp-bill-customer-select"
        >
          <el-option
            v-for="c in MOCK_CUSTOMERS"
            :key="c.code"
            :label="`${c.code} ${c.name}`"
            :value="c.code"
          />
        </el-select>
        <el-input
          v-model="genForm.docNo"
          style="width: 200px"
          placeholder="账单号"
          data-testid="omp-bill-docno-input"
        />
        <el-button type="primary" data-testid="omp-bill-generate" @click="runGenerate"
          >生成账单</el-button
        >
      </div>
      <el-table
        :data="billable"
        border
        size="small"
        data-testid="omp-bill-billable-table"
        @selection-change="onSelectionChange"
      >
        <el-table-column type="selection" width="45" />
        <el-table-column prop="docNo" label="费用单号" min-width="170" />
        <el-table-column prop="businessDate" label="业务日期" width="110" />
        <el-table-column label="结算金额" width="120" align="right">
          <template #default="{ row }">{{ formatMoney(row.settlementAmount ?? '0') }}</template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-table :data="bills" border data-testid="omp-bill-table">
      <el-table-column prop="docNo" label="账单号" min-width="170" />
      <el-table-column prop="customerCode" label="客户" width="100" />
      <el-table-column label="账期" min-width="180">
        <template #default="{ row }">{{ row.periodStart }} ~ {{ row.periodEnd }}</template>
      </el-table-column>
      <el-table-column label="总额" width="120" align="right">
        <template #default="{ row }">{{ formatMoney(row.totalAmount) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag>{{ BILL_STATUS_LABELS[row.status as keyof typeof BILL_STATUS_LABELS] }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="核销进度" min-width="170">
        <template #default="{ row }">
          {{ formatMoney(row.writtenOffAmount) }} / {{ formatMoney(row.totalAmount) }}
          <el-tag size="small" type="info">{{ billWriteOffState(row) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="300" fixed="right">
        <template #default="{ row }">
          <el-button
            size="small"
            :data-testid="`omp-bill-row-view-${row.docNo}`"
            @click="openDetail(row)"
            >详情</el-button
          >
          <el-button
            size="small"
            :disabled="row.status !== 'UNRECONCILED'"
            :data-testid="`omp-bill-row-audit-${row.docNo}`"
            @click="runAudit(row)"
          >
            审核
          </el-button>
          <el-button
            size="small"
            :disabled="row.status !== 'RECONCILED'"
            :data-testid="`omp-bill-row-writeoff-${row.docNo}`"
            @click="openWriteOff(row)"
          >
            核销
          </el-button>
          <el-button
            size="small"
            :disabled="row.status !== 'UNRECONCILED' && row.status !== 'RECONCILING'"
            :data-testid="`omp-bill-row-discard-${row.docNo}`"
            @click="runDiscard(row)"
          >
            废弃
          </el-button>
          <el-button
            size="small"
            :data-testid="`omp-bill-row-export-${row.docNo}`"
            @click="runExport(row)"
            >导出</el-button
          >
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="detailVisible" title="账单详情" width="640px" data-testid="omp-bill-dialog">
      <template v-if="detail">
        <p>
          {{ detail.docNo }} · {{ detail.customerCode }} · {{ BILL_STATUS_LABELS[detail.status] }} ·
          核销 {{ formatMoney(detail.writtenOffAmount) }} / {{ formatMoney(detail.totalAmount) }}
        </p>
        <el-timeline>
          <el-timeline-item :timestamp="detail.createdAtIso"
            >生成账单（费用单转已出账）</el-timeline-item
          >
          <el-timeline-item v-if="detail.status !== 'UNRECONCILED'" timestamp="—">
            OMP 审核（OMS 可见）
          </el-timeline-item>
          <el-timeline-item
            v-if="['RECONCILED', 'WRITTEN_OFF'].includes(detail.status)"
            timestamp="—"
          >
            OMS 确认对账（不可逆）
          </el-timeline-item>
          <el-timeline-item v-if="detail.status === 'WRITTEN_OFF'" timestamp="—">
            核销完成
          </el-timeline-item>
          <el-timeline-item v-if="detail.status === 'DISCARDED'" timestamp="—">
            已废弃（费用单已回滚）
          </el-timeline-item>
        </el-timeline>
        <p>汇集费用单：{{ detail.feeDocNos.join('、') || '（种子账单未保留明细单号）' }}</p>
      </template>
    </el-dialog>

    <el-dialog
      v-model="writeOffVisible"
      title="核销账单"
      width="420px"
      data-testid="omp-bill-writeoff-dialog"
    >
      <el-form label-width="90px">
        <el-form-item label="核销金额">
          <el-input
            v-model="writeOffForm.amount"
            placeholder="可部分核销，超额拦截"
            data-testid="omp-bill-writeoff-amount-input"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button data-testid="omp-bill-writeoff-dialog-cancel" @click="writeOffVisible = false"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="omp-bill-writeoff-dialog-confirm"
          @click="runWriteOff"
          >确认核销</el-button
        >
      </template>
    </el-dialog>
  </div>
</template>
