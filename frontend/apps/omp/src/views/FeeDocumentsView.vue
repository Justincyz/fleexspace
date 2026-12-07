<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  ADJUSTMENT_WARNING,
  FEE_DOCUMENT_STATUS_LABELS,
  MOCK_CUSTOMERS,
  MOCK_FEE_DOCUMENTS,
  MOCK_FEE_ITEMS,
  applyFeeDocumentAdjustment,
  canAdjustFeeDocument,
  canRecalculateFeeDocument,
  feeDocumentCostTotal,
  feeDocumentReceivableTotal,
  formatMoney,
  profitOf,
  profitRateOf,
  recalculateFeeDocument,
  type FeeDocumentRecord,
} from '@fleex/shared'

/** #34 业务费用列表 + 费用单详情（费用详情/成本详情双页签、手动调整入口、重新计费） */
const docs = ref<FeeDocumentRecord[]>(structuredClone(MOCK_FEE_DOCUMENTS))
const customerFilter = ref('')
const statusFilter = ref('')

const filtered = computed(() =>
  docs.value.filter(
    (d) =>
      (!customerFilter.value || d.customerCode === customerFilter.value) &&
      (!statusFilter.value || d.status === statusFilter.value),
  ),
)

const detail = ref<FeeDocumentRecord | null>(null)
const detailVisible = ref(false)
const detailTab = ref('receivable')
function openDetail(doc: FeeDocumentRecord) {
  detail.value = doc
  detailTab.value = 'receivable'
  detailVisible.value = true
}

const receivableLines = computed(
  () => detail.value?.lines.filter((l) => l.side === 'RECEIVABLE') ?? [],
)
const costLines = computed(() => detail.value?.lines.filter((l) => l.side === 'COST') ?? [])

// ---- 手动调整（增值服务勾选 + 人工增减行；调整后不可重新计费须明示并二次确认） ----
const adjustVisible = ref(false)
const adjustForm = reactive({ feeItemId: '', qty: 1, name: '', amount: '' })
const valueAddedItems = MOCK_FEE_ITEMS.filter((f) => f.category === '增值服务' && f.enabled)

function openAdjust(doc: FeeDocumentRecord) {
  if (!canAdjustFeeDocument(doc)) return ElMessage.error('仅已计费费用单可手动调整')
  detail.value = doc
  adjustForm.feeItemId = ''
  adjustForm.qty = 1
  adjustForm.name = ''
  adjustForm.amount = ''
  adjustVisible.value = true
}

async function submitAdjust() {
  const doc = detail.value
  if (!doc) return
  try {
    await ElMessageBox.confirm(ADJUSTMENT_WARNING, '手动调整确认', { type: 'warning' })
  } catch {
    return // 取消即中止，不落调整
  }
  try {
    const next = applyFeeDocumentAdjustment(doc, {
      feeItemId: adjustForm.feeItemId || undefined,
      qty: adjustForm.qty,
      name: adjustForm.name || undefined,
      amount: adjustForm.amount || undefined,
    })
    docs.value = docs.value.map((d) => (d.docNo === next.docNo ? next : d))
    detail.value = next
    adjustVisible.value = false
    ElMessage.success(`已调整：${ADJUSTMENT_WARNING}`)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  }
}

// ---- 重新计费（经任务中心异步执行，失败原因原文透传） ----
function runRecalculate(doc: FeeDocumentRecord) {
  if (!canRecalculateFeeDocument(doc)) {
    return ElMessage.error(doc.adjusted ? ADJUSTMENT_WARNING : '已出账/仓租费用单不可重新计费')
  }
  const task = recalculateFeeDocument(doc, new Date().toISOString())
  if (task.status === 'FAILED') {
    ElMessage.error(`重新计费失败：${task.failureReason ?? ''}（任务 #${task.id} 已落任务中心）`)
  } else {
    ElMessage.success(`重新计费任务 #${task.id} 已完成（任务中心可查）`)
  }
}
</script>

<template>
  <div>
    <h2>业务费用</h2>
    <div style="display: flex; gap: 12px; margin-bottom: 12px">
      <el-select
        v-model="customerFilter"
        placeholder="全部客户"
        clearable
        style="width: 200px"
        data-testid="omp-fee-documents-customer-select"
      >
        <el-option
          v-for="c in MOCK_CUSTOMERS"
          :key="c.code"
          :label="`${c.code} ${c.name}`"
          :value="c.code"
        />
      </el-select>
      <el-select
        v-model="statusFilter"
        placeholder="全部状态"
        clearable
        style="width: 160px"
        data-testid="omp-fee-documents-status-select"
      >
        <el-option
          v-for="(label, code) in FEE_DOCUMENT_STATUS_LABELS"
          :key="code"
          :label="label"
          :value="code"
        />
      </el-select>
    </div>

    <el-table :data="filtered" border data-testid="omp-fee-documents-table">
      <el-table-column prop="docNo" label="费用单号" min-width="170" />
      <el-table-column prop="sourceDocNo" label="来源单号" min-width="150" />
      <el-table-column prop="customerCode" label="客户" width="100" />
      <el-table-column prop="businessDate" label="业务日期" width="110" />
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag>{{
            FEE_DOCUMENT_STATUS_LABELS[row.status as keyof typeof FEE_DOCUMENT_STATUS_LABELS]
          }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="应收金额" width="120" align="right">
        <template #default="{ row }">
          <span v-if="row.settlementAmount === null" class="unbilled">未计费</span>
          <span v-else>{{ formatMoney(feeDocumentReceivableTotal(row)) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="成本" width="110">
        <template #default="{ row }">
          <el-tag v-if="row.costStatus === 'NOT_CALCULATED'" type="warning">未计成本</el-tag>
          <span v-else>{{ formatMoney(feeDocumentCostTotal(row)) }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="billDocNo" label="账单号" min-width="130">
        <template #default="{ row }">{{ row.billDocNo ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="操作" width="240" fixed="right">
        <template #default="{ row }">
          <el-button
            size="small"
            :data-testid="`omp-fee-documents-row-view-${row.docNo}`"
            @click="openDetail(row)"
            >详情</el-button
          >
          <el-button
            size="small"
            :disabled="!canAdjustFeeDocument(row)"
            :data-testid="`omp-fee-documents-row-adjust-${row.docNo}`"
            @click="openAdjust(row)"
          >
            手动调整
          </el-button>
          <el-button
            size="small"
            :data-testid="`omp-fee-documents-row-recalculate-${row.docNo}`"
            @click="runRecalculate(row)"
            >重新计费</el-button
          >
        </template>
      </el-table-column>
    </el-table>

    <el-dialog
      v-model="detailVisible"
      title="费用单详情"
      width="760px"
      data-testid="omp-fee-documents-dialog"
    >
      <template v-if="detail">
        <p>
          {{ detail.docNo }} · {{ detail.customerCode }} · {{ detail.businessDate }} · 方案
          {{ detail.planCode ?? '无（未找到对应的方案）' }}
        </p>
        <el-tabs v-model="detailTab" data-testid="omp-fee-documents-dialog-tabs">
          <el-tab-pane
            label="费用详情"
            name="receivable"
            data-testid="omp-fee-documents-tab-receivable"
          >
            <el-table
              :data="receivableLines"
              border
              size="small"
              data-testid="omp-fee-documents-receivable-table"
            >
              <el-table-column prop="feeItemName" label="费用项" min-width="200" />
              <el-table-column prop="qty" label="数量" width="70" />
              <el-table-column label="金额" width="110" align="right">
                <template #default="{ row }">{{ formatMoney(row.amount) }}</template>
              </el-table-column>
              <el-table-column prop="calcTrace" label="计算留痕" min-width="220" />
              <el-table-column label="调整行" width="80">
                <template #default="{ row }">{{ row.adjustment ? '是' : '' }}</template>
              </el-table-column>
            </el-table>
            <p>
              应收合计 <strong>{{ formatMoney(feeDocumentReceivableTotal(detail)) }}</strong>
              <span v-if="detail.adjusted">（含手动调整，{{ ADJUSTMENT_WARNING }}）</span>
            </p>
          </el-tab-pane>
          <el-tab-pane label="成本详情" name="cost" data-testid="omp-fee-documents-tab-cost">
            <el-alert
              v-if="detail.costStatus === 'NOT_CALCULATED'"
              type="warning"
              :closable="false"
              :title="detail.costNote ?? '未计成本'"
              style="margin-bottom: 12px"
            />
            <el-table
              :data="costLines"
              border
              size="small"
              data-testid="omp-fee-documents-cost-table"
            >
              <el-table-column prop="feeItemName" label="成本项" min-width="200" />
              <el-table-column prop="qty" label="数量" width="70" />
              <el-table-column label="金额" width="110" align="right">
                <template #default="{ row }">{{ formatMoney(row.amount) }}</template>
              </el-table-column>
              <el-table-column prop="calcTrace" label="计算留痕" min-width="220" />
            </el-table>
            <p v-if="profitOf(detail) !== null">
              利润 {{ formatMoney(profitOf(detail) ?? '0') }} · 利润率 {{ profitRateOf(detail) }}
            </p>
            <p v-else>利润口径不可用（未计成本，不显示利润率）</p>
          </el-tab-pane>
        </el-tabs>
      </template>
    </el-dialog>

    <el-dialog
      v-model="adjustVisible"
      title="手动调整"
      width="520px"
      data-testid="omp-fee-documents-adjust-dialog"
    >
      <el-alert
        type="warning"
        :closable="false"
        :title="ADJUSTMENT_WARNING"
        style="margin-bottom: 12px"
      />
      <el-form label-width="110px">
        <el-form-item label="增值服务勾选">
          <el-select
            v-model="adjustForm.feeItemId"
            data-testid="omp-fee-documents-adjust-fee-item-select"
            placeholder="不勾选"
            clearable
            style="width: 260px"
          >
            <el-option v-for="f in valueAddedItems" :key="f.id" :label="f.name" :value="f.id" />
          </el-select>
          <el-input-number
            v-model="adjustForm.qty"
            :min="1"
            style="margin-left: 8px"
            data-testid="omp-fee-documents-adjust-qty-input"
          />
        </el-form-item>
        <el-form-item label="人工增减行">
          <el-input
            v-model="adjustForm.name"
            data-testid="omp-fee-documents-adjust-name-input"
            placeholder="名称（如 燃油差额补收）"
            style="width: 200px"
          />
          <el-input
            v-model="adjustForm.amount"
            data-testid="omp-fee-documents-adjust-amount-input"
            placeholder="金额（可负）"
            style="width: 130px; margin-left: 8px"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-fee-documents-adjust-dialog-cancel"
          @click="adjustVisible = false"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="omp-fee-documents-adjust-dialog-confirm"
          @click="submitAdjust"
          >确认调整</el-button
        >
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.unbilled {
  color: var(--el-color-warning);
  font-weight: 600;
}
</style>
