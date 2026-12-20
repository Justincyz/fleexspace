<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import {
  BALANCE_FLOW_TYPE_LABELS,
  MOCK_BALANCE_FLOWS,
  MOCK_BILLS,
  MOCK_CUSTOMER_BALANCES,
  accountCards,
  formatMoney,
  getApiClient,
  isRealApiMode,
  listOmsBalanceFlows,
  pageBalanceFlowsLocal,
  pageErrorText,
  verifyFlowChain,
  type BalanceFlowRecord,
} from '@fleex/shared'
import { session, sessionContext } from '../session'

/**
 * #36 我的账户：余额五格卡（余额/授信/可下单/预警余额/待核销账单额）+ 业务流水。
 * 流水与 OMP 同读一表、逐笔 balanceAfter 呈现（TC-WP09-013）；
 * 本页流水链以 5PAE001 演示链呈现（期初 31.600000，链尾与账户余额同源）。
 */
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const currency = ref('USD')

const balance = computed(() =>
  MOCK_CUSTOMER_BALANCES.find(
    (b) => b.customerCode === customerCode.value && b.currency === currency.value,
  ),
)
const cards = computed(() => (balance.value ? accountCards(balance.value, MOCK_BILLS) : null))
const realMode = isRealApiMode()
const flows = ref<BalanceFlowRecord[]>([])
const flowsTotal = ref(0)
const currentPage = ref(1)
const pageSize = ref(20)
const flowsError = ref('')

/**
 * 业务流水分页（backend §120，契约 OMS v1.0.35）：real 走
 * GET /api/oms/billing/flows 分页视图，mock 本地分页同语义
 * （page 0 起、size 1~200 钳制、total 为筛选后全量）。
 */
async function loadFlows() {
  flowsError.value = ''
  try {
    const customerId = sessionContext().customerId
    if (realMode && customerId !== undefined) {
      const page = await listOmsBalanceFlows(
        getApiClient(),
        customerId,
        currency.value,
        currentPage.value - 1,
        pageSize.value,
      )
      flows.value = page.items
      flowsTotal.value = page.total
    } else {
      const page = pageBalanceFlowsLocal(
        MOCK_BALANCE_FLOWS,
        customerCode.value,
        currency.value,
        currentPage.value - 1,
        pageSize.value,
      )
      flows.value = page.items
      flowsTotal.value = page.total
    }
  } catch (error) {
    flowsError.value = `业务流水加载失败：${pageErrorText(error)}`
    flows.value = []
    flowsTotal.value = 0
  }
}

function applyFlowFilters() {
  currentPage.value = 1
  void loadFlows()
}

watch(currency, applyFlowFilters)
onMounted(loadFlows)

/** mock 演示链全量（链复算口径不变，不随分页切片） */
const allFlows = computed(() =>
  MOCK_BALANCE_FLOWS.filter(
    (f) => f.customerCode === customerCode.value && f.currency === currency.value,
  ),
)
/** 演示链期初（与 shared 种子链对应客户的期初值） */
const OPENING: Record<string, string> = { '5PAE001': '31.600000', '5PAE003': '318.431500' }
const chain = computed(() =>
  verifyFlowChain(allFlows.value, OPENING[customerCode.value] ?? '0.000000'),
)
</script>

<template>
  <div>
    <h2>账户资产</h2>
    <el-select
      v-model="currency"
      style="width: 140px; margin-bottom: 12px"
      data-testid="oms-account-currency-select"
    >
      <el-option label="USD 美元" value="USD" />
      <el-option label="EUR 欧元" value="EUR" />
    </el-select>

    <template v-if="cards">
      <el-row :gutter="12">
        <el-col :span="5">
          <el-card shadow="never"
            ><p>账户余额</p>
            <strong data-testid="oms-account-balance">{{ formatMoney(cards.balance) }}</strong></el-card
          >
        </el-col>
        <el-col :span="5">
          <el-card shadow="never"
            ><p>授信额度</p>
            <strong data-testid="oms-account-credit-limit">{{ formatMoney(cards.creditLimit) }}</strong></el-card
          >
        </el-col>
        <el-col :span="5">
          <el-card shadow="never"
            ><p>可下单金额</p>
            <strong data-testid="oms-account-orderable">{{ formatMoney(cards.orderableAmount) }}</strong></el-card
          >
        </el-col>
        <el-col :span="4">
          <el-card shadow="never"
            ><p>预警余额</p>
            <strong data-testid="oms-account-warning-balance">{{ formatMoney(cards.warningBalance) }}</strong></el-card
          >
        </el-col>
        <el-col :span="5">
          <el-card shadow="never"
            ><p>待核销账单额</p>
            <strong data-testid="oms-account-pending-writeoff">{{ formatMoney(cards.pendingWriteOffAmount) }}</strong></el-card
          >
        </el-col>
      </el-row>
      <el-alert
        v-if="cards.isWarning"
        type="warning"
        :closable="false"
        style="margin-top: 12px"
        :title="`余额预警：可下单金额 ${formatMoney(cards.orderableAmount)} 已低于预警余额 ${formatMoney(cards.warningBalance)}，请及时充值`"
      />
    </template>
    <el-empty v-else description="该币种暂无账户数据" data-testid="oms-account-empty" />

    <h3 style="margin-top: 24px">业务流水</h3>
    <el-alert
      v-if="!realMode && allFlows.length > 0"
      :type="chain.ok ? 'success' : 'error'"
      :closable="false"
      style="margin-bottom: 12px"
      :title="
        chain.ok
          ? '流水链逐笔复算闭合（与 OMP 同源同序）'
          : `流水链在 #${chain.brokenFlowId} 处断裂`
      "
    />
    <el-table :data="flows" border data-testid="oms-account-table">
      <el-table-column label="类型" width="120">
        <template #default="{ row }">
          {{ BALANCE_FLOW_TYPE_LABELS[row.type as keyof typeof BALANCE_FLOW_TYPE_LABELS] }}
        </template>
      </el-table-column>
      <el-table-column label="金额" width="130" align="right">
        <template #default="{ row }">{{ formatMoney(row.amount) }}</template>
      </el-table-column>
      <el-table-column label="变动后余额" width="140" align="right">
        <template #default="{ row }">{{ formatMoney(row.balanceAfter) }}</template>
      </el-table-column>
      <el-table-column prop="refDocNo" label="关联单号" min-width="170" />
      <el-table-column prop="note" label="备注" min-width="260" />
      <el-table-column prop="createdAtIso" label="时间" min-width="180" />
    </el-table>
    <el-alert
      v-if="flowsError"
      type="error"
      :closable="false"
      style="margin-top: 12px"
      :title="flowsError"
      data-testid="oms-account-flows-error"
    />
    <el-pagination
      v-model:current-page="currentPage"
      v-model:page-size="pageSize"
      :total="flowsTotal"
      :page-sizes="[10, 20, 50, 100, 200]"
      layout="total, sizes, prev, pager, next"
      style="margin-top: 12px"
      data-testid="oms-account-flows-pagination"
      @current-change="loadFlows"
      @size-change="applyFlowFilters"
    />
  </div>
</template>
