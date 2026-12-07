<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  MOCK_CUSTOMER_BALANCES,
  MOCK_RECHARGES,
  RECHARGE_STATUS_LABELS,
  approveRecharge,
  correctRecharge,
  formatMoney,
  rejectRecharge,
  type RechargeRecord,
} from '@fleex/shared'

/** 充值审核：待审更正（OCR 误读）→ 通过入账 / 驳回不入账（终态、无流水、余额不动） */
const recharges = ref<RechargeRecord[]>(structuredClone(MOCK_RECHARGES))
const pending = computed(() => recharges.value.filter((r) => r.status === 'PENDING'))
const processed = computed(() => recharges.value.filter((r) => r.status !== 'PENDING'))

function replace(next: RechargeRecord) {
  recharges.value = recharges.value.map((r) => (r.id === next.id ? next : r))
}

const correctVisible = ref(false)
const correctForm = reactive({ amount: '', serialNo: '' })
const active = ref<RechargeRecord | null>(null)
function openCorrect(r: RechargeRecord) {
  active.value = r
  correctForm.amount = r.amount
  correctForm.serialNo = r.serialNo ?? ''
  correctVisible.value = true
}
function runCorrect() {
  if (!active.value) return
  try {
    replace(
      correctRecharge(active.value, {
        amount: correctForm.amount,
        serialNo: correctForm.serialNo || null,
      }),
    )
    correctVisible.value = false
    ElMessage.success('已更正（审核前可改金额/流水号）')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  }
}

function runApprove(r: RechargeRecord) {
  try {
    const tail =
      MOCK_CUSTOMER_BALANCES.find(
        (b) => b.customerCode === r.customerCode && b.currency === r.currency,
      )?.balance ?? '0.000000'
    const { recharge, flow } = approveRecharge(r, tail, 'omp.admin')
    replace(recharge)
    ElMessage.success(`已入账：流水 ${flow.refDocNo}，入账后余额 ${formatMoney(flow.balanceAfter)}`)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  }
}

const rejectVisible = ref(false)
const rejectNote = ref('')
function openReject(r: RechargeRecord) {
  active.value = r
  rejectNote.value = ''
  rejectVisible.value = true
}
function runReject() {
  if (!active.value) return
  try {
    replace(rejectRecharge(active.value, rejectNote.value))
    rejectVisible.value = false
    ElMessage.success('已驳回：不入账、无流水')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  }
}
</script>

<template>
  <div>
    <h2>充值审核</h2>
    <h3>待审核</h3>
    <el-table :data="pending" border data-testid="omp-recharge-audit-pending-table">
      <el-table-column prop="docNo" label="充值单号" min-width="140" />
      <el-table-column prop="customerCode" label="客户" width="100" />
      <el-table-column label="币种" width="80">
        <template #default="{ row }">{{ row.currency }}</template>
      </el-table-column>
      <el-table-column label="金额" width="120" align="right">
        <template #default="{ row }">{{ formatMoney(row.amount) }}</template>
      </el-table-column>
      <el-table-column prop="serialNo" label="流水号" min-width="200" />
      <el-table-column prop="createdAtIso" label="提交时间" min-width="180" />
      <el-table-column label="操作" width="240" fixed="right">
        <template #default="{ row }">
          <el-button
            size="small"
            :data-testid="`omp-recharge-audit-row-correct-${row.docNo}`"
            @click="openCorrect(row)"
            >更正</el-button
          >
          <el-button
            size="small"
            type="primary"
            :data-testid="`omp-recharge-audit-row-approve-${row.docNo}`"
            @click="runApprove(row)"
            >通过入账</el-button
          >
          <el-button
            size="small"
            type="danger"
            :data-testid="`omp-recharge-audit-row-reject-${row.docNo}`"
            @click="openReject(row)"
            >驳回</el-button
          >
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-if="pending.length === 0" description="暂无待审核充值" />

    <h3 style="margin-top: 24px">已处理</h3>
    <el-table :data="processed" border data-testid="omp-recharge-audit-processed-table">
      <el-table-column prop="docNo" label="充值单号" min-width="140" />
      <el-table-column prop="customerCode" label="客户" width="100" />
      <el-table-column label="金额" width="120" align="right">
        <template #default="{ row }">{{ formatMoney(row.amount) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          <el-tag :type="row.status === 'APPROVED' ? 'success' : 'danger'">
            {{ RECHARGE_STATUS_LABELS[row.status as keyof typeof RECHARGE_STATUS_LABELS] }}
          </el-tag>
          <span v-if="row.status === 'REJECTED'">（未入账）</span>
        </template>
      </el-table-column>
      <el-table-column prop="auditedBy" label="审核人" width="120" />
      <el-table-column prop="auditNote" label="审核备注" min-width="200" />
    </el-table>

    <el-dialog
      v-model="correctVisible"
      title="审核前更正"
      width="460px"
      data-testid="omp-recharge-audit-correct-dialog"
    >
      <el-form label-width="80px">
        <el-form-item label="金额">
          <el-input v-model="correctForm.amount" data-testid="omp-recharge-audit-amount-input" />
        </el-form-item>
        <el-form-item label="流水号">
          <el-input v-model="correctForm.serialNo" data-testid="omp-recharge-audit-serial-input" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-recharge-audit-correct-dialog-cancel"
          @click="correctVisible = false"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="omp-recharge-audit-correct-dialog-confirm"
          @click="runCorrect"
          >保存更正</el-button
        >
      </template>
    </el-dialog>

    <el-dialog
      v-model="rejectVisible"
      title="驳回充值"
      width="420px"
      data-testid="omp-recharge-audit-reject-dialog"
    >
      <el-input
        v-model="rejectNote"
        placeholder="驳回原因（如 凭证不清晰）"
        data-testid="omp-recharge-audit-reject-note-input"
      />
      <template #footer>
        <el-button
          data-testid="omp-recharge-audit-reject-dialog-cancel"
          @click="rejectVisible = false"
          >取消</el-button
        >
        <el-button
          type="danger"
          data-testid="omp-recharge-audit-reject-dialog-confirm"
          @click="runReject"
          >确认驳回</el-button
        >
      </template>
    </el-dialog>
  </div>
</template>
