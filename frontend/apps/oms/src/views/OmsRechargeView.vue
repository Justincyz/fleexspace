<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  MOCK_RECHARGES,
  RECHARGE_STATUS_LABELS,
  createSubmitIntent,
  formatMoney,
  getApiClient,
  isRealApiMode,
  listOmsRecharges,
  submitOmsRecharge,
  submitRecharge,
  type RechargeRecord,
  pageErrorText,
} from '@fleex/shared'
import { session, sessionContext } from '../session'
import { useMenuGate } from '../menu-gate'

/**
 * OMS 充值：线下登记提交（币种必选、金额为正）→ 待 OMP 审核；驳回原因可见、不入账。
 * 幂等键前端接（backend §122，契约 OMS v1.0.36）：real 模式列表回读
 * GET /api/oms/billing/recharges，提交带 Idempotency-Key——一次提交
 * 意图一个键（createSubmitIntent）：双击/失败重试同载荷复用同键，
 * 服务端只落一单；改载荷换键；成功后清意图，同载荷再充换新键。
 * mock 本地引擎同意图生命周期（键不下发本地记录）。
 */
const realMode = isRealApiMode()
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const account = computed(() => session.result?.profile.account ?? '')
const recharges = ref<RechargeRecord[]>(realMode ? [] : structuredClone(MOCK_RECHARGES))
const mine = computed(() =>
  realMode ? recharges.value : recharges.value.filter((r) => r.customerCode === customerCode.value),
)
const listError = ref('')
const submitting = ref(false)
const intent = createSubmitIntent()

const form = reactive({ currency: '', amount: '', serialNo: '' })

async function loadReal() {
  const customerId = sessionContext().customerId
  if (customerId === undefined) return
  try {
    recharges.value = await listOmsRecharges(getApiClient(), customerId)
    listError.value = ''
  } catch (error) {
    listError.value = `充值记录加载失败：${pageErrorText(error)}`
  }
}

async function runSubmit() {
  if (submitting.value) return
  // 本地校验先行（同后端币种必选/金额为正）：校验不过不生成幂等键
  if (!form.currency) {
    ElMessage.error('币种必选')
    return
  }
  const amount = Number(form.amount)
  if (!Number.isFinite(amount) || amount <= 0) {
    ElMessage.error('充值金额须大于 0')
    return
  }
  const payload = {
    currency: form.currency,
    amount: form.amount,
    serialNo: form.serialNo || null,
    voucherRef: null,
  }
  // 意图指纹金额规范化：100.5 与 100.50 同一笔重试不换键
  const key = intent.keyFor({ ...payload, amount: amount.toFixed(4) })
  submitting.value = true
  try {
    if (realMode) {
      const customerId = sessionContext().customerId
      if (customerId === undefined) throw new Error('会话客户未装配，无法提交充值')
      const record = await submitOmsRecharge(
        getApiClient(),
        customerId,
        account.value,
        payload,
        key,
      )
      // 幂等回原单时同 id 原地更新，不重复呈现一行
      const existing = recharges.value.findIndex((r) => r.id === record.id)
      if (existing >= 0) recharges.value.splice(existing, 1, record)
      else recharges.value = [record, ...recharges.value]
    } else {
      const record = submitRecharge({
        customerCode: customerCode.value,
        currency: payload.currency,
        amount: payload.amount,
        serialNo: payload.serialNo,
      })
      recharges.value = [record, ...recharges.value]
    }
    intent.succeed()
    ElMessage.success('充值已提交，待 OMP 审核')
  } catch (error) {
    // 失败不清意图：同载荷重试复用同键，服务端幂等兜底
    ElMessage.error(pageErrorText(error))
  } finally {
    submitting.value = false
  }
}
/** 页面呈现门（D0019 B16③）：无「充值」菜单节点整页收起，直链同样收口 */
const canAccess = useMenuGate('oms.account.recharge')

onMounted(() => {
  if (realMode && canAccess.value) void loadReal()
})
</script>

<template>
  <div v-if="!canAccess">
    <h2 class="page-title">充值</h2>
    <el-alert
type="warning" show-icon :closable="false" data-testid="oms-recharge-forbidden"
      title="当前账号角色无「充值」权限：本页不可见（菜单未装配，直链同样收口）。" />
  </div>
  <div v-else>
    <h2>充值</h2>
    <el-alert
      v-if="listError"
      type="error"
      show-icon
      :closable="false"
      data-testid="oms-recharge-error"
      :title="listError"
      style="margin-bottom: 12px"
    />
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
        <el-button
          type="primary"
          data-testid="oms-recharge-submit"
          :loading="submitting"
          :disabled="submitting"
          @click="runSubmit"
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
