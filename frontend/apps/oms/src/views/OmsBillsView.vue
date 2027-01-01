<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { confirmBox } from '../confirm'
import {
  BILL_STATUS_LABELS,
  GENERIC_FEE_STATUS_LABELS,
  sharedMockBillingState,
  billFromDto,
  billWriteOffState,
  confirmBill,
  confirmOmsBill,
  formatMoney,
  genericFeeRecordFromDto,
  getApiClient,
  getMockGenericFeeState,
  isRealApiMode,
  listOmsBills,
  listOmsGenericFeeRecords,
  omsVisibleBills,
  type BillRecord,
  type GenericFeeRecord,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadGenericFeesSeq = useRequestSeq()
const loadBillsSeq = useRequestSeq()

/**
 * OMS 账单：仅 OMP 审核后可见（未对账/已废弃过滤）；确认不可逆；
 * 核销状态与金额随账单本体同步呈现（规格 §5.7 修正口径，TC-WP09-004 ★）。
 */
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const account = computed(() => session.result?.profile.account ?? '')
const realMode = isRealApiMode()

/**
 * 通用费用明细（盘点 A21，D0003）：账单总额已含通用费用，本区逐条呈现
 * 本客户未作废记录（未出账/已出账，已出账带所属账单与总额对账）。
 * real 走 GET /api/oms/billing/generic-fee-records?account=（契约 OMS
 * v1.0.30，账号定归属）；mock 走 shared 通用费用状态（与 OMP 记账面同源）。
 */
const genericFees = ref<GenericFeeRecord[]>([])
const genericFeeError = ref('')

async function loadGenericFees() {
  const isCurrentLoadGenericFees = loadGenericFeesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  genericFeeError.value = ''
  if (!realMode) {
    genericFees.value = getMockGenericFeeState().records.filter(
      (r) => r.customerCode === customerCode.value && r.status !== 'VOIDED',
    )
    return
  }
  try {
    const dtos = await listOmsGenericFeeRecords(getApiClient(), account.value)
    if (!isCurrentLoadGenericFees()) return
    genericFees.value = dtos.map((dto) =>
      genericFeeRecordFromDto(dto, {
        customerCodeById: new Map([[dto.customerId, customerCode.value]]),
      }),
    )
  } catch (e) {
    if (!isCurrentLoadGenericFees()) return
    genericFees.value = []
    genericFeeError.value = pageErrorText(e)
  }
}

/**
 * 账单本体（深挖二十八轮接线）：real 走 GET /api/oms/billing/bills
 * （customerId 必填、仅审核后可见、核销同步），确认走 POST
 * /bills/{id}/confirm?account=（不可逆、他客户 404）；real 失败落
 * 错误区且不呈 mock 账单。mock 沿本地种子与本地确认。汇集通用费用
 * 单号由通用费用区同源回填（账单实体本身不带汇集单号）。
 */
// mock 同账单例（深挖三十轮）：确认写回后账户卡同仓可见；跨 SPA 不可见为 mock 限制
const billingState = sharedMockBillingState()
const bills = ref<BillRecord[]>(realMode ? [] : billingState.bills)
const billError = ref('')

async function loadBills() {
  const isCurrentLoadBills = loadBillsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) return
  const customerId = sessionContext().customerId
  if (customerId === undefined) {
    bills.value = []
    billError.value = '会话上下文缺失：会话装配无 customerId（请重新登录），无法加载账单'
    return
  }
  try {
    const dtos = await listOmsBills(getApiClient(), customerId)
    if (!isCurrentLoadBills()) return
    bills.value = dtos.map((dto) =>
      billFromDto(dto, { customerCodeById: new Map([[dto.customerId, customerCode.value]]) }),
    )
    billError.value = ''
  } catch (e) {
    if (!isCurrentLoadBills()) return
    bills.value = []
    billError.value = `账单加载失败：${pageErrorText(e)}`
  }
}

onMounted(() => {
  void loadBills()
  void loadGenericFees()
})
const visible = computed(() =>
  omsVisibleBills(bills.value)
    .filter((b) => b.customerCode === customerCode.value)
    .map((b) => ({
      ...b,
      genericFeeDocNos:
        b.genericFeeDocNos.length > 0
          ? b.genericFeeDocNos
          : genericFees.value.filter((r) => r.billDocNo === b.docNo).map((r) => r.docNo),
    })),
)

async function runConfirm(bill: BillRecord) {
  try {
    await confirmBox('确认对账后不可撤销，确定确认？', '确认账单', {
      testId: 'oms-bill-confirm-dialog',
      type: 'warning',
    })
  } catch {
    return
  }
  try {
    if (realMode) {
      const dto = await confirmOmsBill(getApiClient(), account.value, bill.id)
      const next = billFromDto(dto, {
        customerCodeById: new Map([[dto.customerId, customerCode.value]]),
        feeDocNos: bill.feeDocNos,
        genericFeeDocNos: bill.genericFeeDocNos,
      })
      bills.value = bills.value.map((b) => (b.id === next.id ? next : b))
      billError.value = ''
    } else {
      const next = confirmBill(bill)
      bills.value = bills.value.map((b) => (b.docNo === next.docNo ? next : b))
      billingState.bills = bills.value
    }
    ElMessage.success('账单已确认（已对账）')
  } catch (e) {
    billError.value = `账单确认失败：${pageErrorText(e)}`
    ElMessage.error(pageErrorText(e))
  }
}
</script>

<template>
  <div>
    <h2>账单</h2>
    <el-alert
      v-if="billError"
      type="error"
      :closable="false"
      :title="billError"
      data-testid="oms-bill-error"
      class="load-error"
    />
    <el-table :data="visible" border data-testid="oms-bill-table">
      <el-table-column prop="docNo" label="账单号" min-width="170" />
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
      <el-table-column label="核销状态（同步）" min-width="200">
        <template #default="{ row }">
          {{ billWriteOffState(row) }} · 已核销 {{ formatMoney(row.writtenOffAmount) }}
        </template>
      </el-table-column>
      <el-table-column label="汇集费用单" min-width="200">
        <template #default="{ row }">{{ row.feeDocNos.join('、') || '—' }}</template>
      </el-table-column>
      <el-table-column label="汇集通用费用" min-width="200">
        <template #default="{ row }">{{ (row.genericFeeDocNos ?? []).join('、') || '—' }}</template>
      </el-table-column>
      <el-table-column label="操作" width="110" fixed="right">
        <template #default="{ row }">
          <el-button
            v-if="row.status === 'RECONCILING'"
            size="small"
            type="primary"
            :data-testid="`oms-bill-row-confirm-${row.docNo}`"
            @click="runConfirm(row)"
          >
            确认对账
          </el-button>
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-if="visible.length === 0" description="暂无账单（OMP 审核后可见）" />

    <h3 style="margin-top: 24px">通用费用明细</h3>
    <p class="note">头程等通用费用逐条呈现；已出账记录金额已含在所属账单总额内，未出账尚未扣款。</p>
    <el-alert
      v-if="genericFeeError"
      type="error"
      :closable="false"
      :title="genericFeeError"
      data-testid="oms-generic-fee-error"
      class="load-error"
    />
    <el-table :data="genericFees" border data-testid="oms-generic-fee-table">
      <el-table-column prop="docNo" label="单号" min-width="160" />
      <el-table-column prop="businessDate" label="业务日期" width="120" />
      <el-table-column label="金额" width="140" align="right">
        <template #default="{ row }">{{ formatMoney(row.amount) }} {{ row.currency }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag>{{
            GENERIC_FEE_STATUS_LABELS[row.status as keyof typeof GENERIC_FEE_STATUS_LABELS]
          }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="所属账单" min-width="160">
        <template #default="{ row }">{{ row.billDocNo ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="关联单据" min-width="180">
        <template #default="{ row }">{{ row.relatedDocNo ?? '—' }}</template>
      </el-table-column>
      <el-table-column prop="remark" label="备注" min-width="200" />
    </el-table>
    <el-empty v-if="genericFees.length === 0" description="暂无通用费用记录" />
  </div>
</template>

<style scoped>
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin: 4px 0 10px;
}
.load-error {
  margin-bottom: 12px;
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
