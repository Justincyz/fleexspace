<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  MOCK_RECHARGES,
  RECHARGE_STATUS_LABELS,
  formatMoney,
  submitRecharge,
  type RechargeRecord,
} from '@fleex/shared'
import { session } from '../session'

/** OMS 充值：线下登记提交（币种必选、金额为正）→ 待 OMP 审核；驳回原因可见、不入账 */
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const recharges = ref<RechargeRecord[]>(structuredClone(MOCK_RECHARGES))
const mine = computed(() => recharges.value.filter((r) => r.customerCode === customerCode.value))

const form = reactive({ currency: '', amount: '', serialNo: '' })
function runSubmit() {
  try {
    const r = submitRecharge({
      customerCode: customerCode.value,
      currency: form.currency || null,
      amount: form.amount || '0',
      serialNo: form.serialNo || null,
    })
    recharges.value = [r, ...recharges.value]
    ElMessage.success('充值已提交，待 OMP 审核')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  }
}
</script>

<template>
  <div>
    <h2>充值</h2>
    <el-form inline>
      <el-form-item label="币种（必选）">
        <el-select
          v-model="form.currency"
          placeholder="请选择币种"
          style="width: 140px"
          data-testid="oms-recharge-currency-select"
        >
          <el-option label="USD" value="USD" />
          <el-option label="EUR" value="EUR" />
        </el-select>
      </el-form-item>
      <el-form-item label="金额">
        <el-input
          v-model="form.amount"
          placeholder="金额（须大于 0）"
          style="width: 150px"
          data-testid="oms-recharge-amount-input"
        />
      </el-form-item>
      <el-form-item label="流水号">
        <el-input
          v-model="form.serialNo"
          placeholder="银行流水号"
          style="width: 180px"
          data-testid="oms-recharge-serial-input"
        />
      </el-form-item>
      <el-form-item>
        <el-button type="primary" data-testid="oms-recharge-submit" @click="runSubmit"
          >提交充值</el-button
        >
      </el-form-item>
    </el-form>

    <h3>我的充值记录</h3>
    <el-table :data="mine" border data-testid="oms-recharge-table">
      <el-table-column prop="docNo" label="充值单号" min-width="140" />
      <el-table-column prop="currency" label="币种" width="80" />
      <el-table-column label="金额" width="120" align="right">
        <template #default="{ row }">{{ formatMoney(row.amount) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          <el-tag>{{
            RECHARGE_STATUS_LABELS[row.status as keyof typeof RECHARGE_STATUS_LABELS]
          }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="auditNote" label="审核备注（驳回原因）" min-width="220" />
      <el-table-column prop="createdAtIso" label="提交时间" min-width="180" />
    </el-table>
  </div>
</template>
