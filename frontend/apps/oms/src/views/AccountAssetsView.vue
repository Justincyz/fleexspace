<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import {
  BALANCE_FLOW_TYPE_LABELS,
  CURRENCY_OPTIONS,
  MOCK_BALANCE_FLOWS,
  sharedMockBillingState,
  MOCK_CUSTOMER_BALANCES,
  accountCards,
  billFromDto,
  formatMoney,
  getApiClient,
  getOmsBalance,
  isRealApiMode,
  listOmsBalanceFlows,
  listOmsBalanceWarnings,
  listOmsBills,
  moneyToMicro,
  sumMoney,
  pageBalanceFlowsLocal,
  pageErrorText,
  verifyFlowChain,
  type BalanceFlowRecord,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadCardsSeq = useRequestSeq()
const loadFlowsSeq = useRequestSeq()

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
const realMode = isRealApiMode()

/**
 * 五格卡 real 供数（深挖二十八轮接线）：余额走 GET /billing/balance
 * （customerId+currency），授信/可下单/预警走 GET /billing/balance-warning
 * 同币种行（账号定界；无行授信按 0、预警未配置不冒充 0），待核销走
 * GET /billing/bills 已对账同币种未核销部分。币种下拉保留 USD/EUR
 * 作查询口径（见页内明示），不由回读改写选项集。customerId 缺失
 * 明示错误、不回落 mock 卡/流水。
 */
interface CardsView {
  balance: string
  // 深挖三十轮分面：预警/账单面失败时对应格呈未知（null），不冒充 0、不灭五格卡
  creditLimit: string | null
  orderableAmount: string | null
  warningBalance: string | null
  pendingWriteOffAmount: string | null
  isWarning: boolean
}
const realCards = ref<CardsView | null>(null)
const cardsError = ref('')
const cards = computed<CardsView | null>(() => {
  if (realMode) return realCards.value
  // mock 同账单例（深挖三十轮）：待核销随账单页确认同仓变化
  return balance.value ? accountCards(balance.value, sharedMockBillingState().bills) : null
})

async function loadCards() {
  const isCurrentLoadCards = loadCardsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) return
  const customerId = sessionContext().customerId
  const account = session.result?.profile.account ?? ''
  if (customerId === undefined) {
    realCards.value = null
    cardsError.value = '会话上下文缺失：会话装配无 customerId（请重新登录），无法加载账户资产'
    return
  }
  // 深挖三十轮：三面分面——余额为主面（失败才灭卡），预警/账单失败
  // 独立明示且对应格呈未知，其余格照常赋值
  const client = getApiClient()
  const facetErrors: string[] = []
  const [balanceAmount, warnings, billDtos] = await Promise.all([
    getOmsBalance(client, customerId, currency.value).catch((error: unknown) => {
      facetErrors.push(`账户余额加载失败：${pageErrorText(error)}`)
      return null
    }),
    listOmsBalanceWarnings(client, account).catch((error: unknown) => {
      facetErrors.push(`余额预警加载失败：${pageErrorText(error)}`)
      return null
    }),
    listOmsBills(client, customerId).catch((error: unknown) => {
      facetErrors.push(`账单加载失败：${pageErrorText(error)}`)
      return null
    }),
  ])
  if (!isCurrentLoadCards()) return
  if (balanceAmount === null) {
    realCards.value = null
    cardsError.value = facetErrors.join('；')
    return
  }
  const row = warnings?.find((w) => w.currency === currency.value)
  const creditLimit = warnings ? (row?.creditLimit ?? '0.000000') : null
  const orderableAmount = warnings
    ? (row?.orderableAmount ?? sumMoney([balanceAmount, creditLimit ?? '0']))
    : null
  const warningBalance = row ? row.warningBalance : null
  const bills = (billDtos ?? []).map((dto) =>
    billFromDto(dto, { customerCodeById: new Map([[dto.customerId, customerCode.value]]) }),
  )
  const pending = bills
    .filter((b) => b.currency === currency.value && b.status === 'RECONCILED')
    .map((b) => sumMoney([b.totalAmount, `-${b.writtenOffAmount}`]))
  realCards.value = {
    balance: balanceAmount,
    creditLimit,
    orderableAmount,
    warningBalance,
    pendingWriteOffAmount: billDtos ? sumMoney(pending.length > 0 ? pending : ['0']) : null,
    isWarning:
      warningBalance !== null &&
      orderableAmount !== null &&
      moneyToMicro(orderableAmount) < moneyToMicro(warningBalance),
  }
  cardsError.value = facetErrors.join('；')
}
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
  const isCurrentLoadFlows = loadFlowsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  flowsError.value = ''
  try {
    const customerId = sessionContext().customerId
    if (realMode && customerId === undefined) {
      flows.value = []
      flowsTotal.value = 0
      flowsError.value = '会话上下文缺失：会话装配无 customerId（请重新登录），无法加载业务流水'
      return
    }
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
    if (!isCurrentLoadFlows()) return
  } catch (error) {
    if (!isCurrentLoadFlows()) return
    flowsError.value = `业务流水加载失败：${pageErrorText(error)}`
    flows.value = []
    flowsTotal.value = 0
  }
}

function applyFlowFilters() {
  currentPage.value = 1
  void loadFlows()
  void loadCards()
}

watch(currency, applyFlowFilters)
onMounted(() => {
  void loadFlows()
  void loadCards()
})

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
      <el-option v-for="o in CURRENCY_OPTIONS" :key="o.value" :label="o.label" :value="o.value" />
    </el-select>
    <p v-if="realMode" class="currency-note" data-testid="oms-account-currency-note">
      币种为查询口径：余额与流水按所选币种回读，授信/可下单/预警取同币种行（无行授信按
      0、预警未配置），待核销只计同币种已对账账单。
    </p>
    <el-alert
      v-if="cardsError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      :title="cardsError"
      data-testid="oms-account-cards-error"
    />

    <template v-if="cards">
      <el-row :gutter="12">
        <el-col :span="5">
          <el-card shadow="never"
            ><p>账户余额</p>
            <strong data-testid="oms-account-balance">{{
              formatMoney(cards.balance)
            }}</strong></el-card
          >
        </el-col>
        <el-col :span="5">
          <el-card shadow="never"
            ><p>授信额度</p>
            <strong data-testid="oms-account-credit-limit">{{
              cards.creditLimit === null ? '未知' : formatMoney(cards.creditLimit)
            }}</strong></el-card
          >
        </el-col>
        <el-col :span="5">
          <el-card shadow="never"
            ><p>可下单金额</p>
            <strong data-testid="oms-account-orderable">{{
              cards.orderableAmount === null ? '未知' : formatMoney(cards.orderableAmount)
            }}</strong></el-card
          >
        </el-col>
        <el-col :span="4">
          <el-card shadow="never"
            ><p>预警余额</p>
            <strong data-testid="oms-account-warning-balance">{{
              cards.warningBalance === null ? '未配置' : formatMoney(cards.warningBalance)
            }}</strong></el-card
          >
        </el-col>
        <el-col :span="5">
          <el-card shadow="never"
            ><p>待核销账单额</p>
            <strong data-testid="oms-account-pending-writeoff">{{
              cards.pendingWriteOffAmount === null
                ? '未知'
                : formatMoney(cards.pendingWriteOffAmount)
            }}</strong></el-card
          >
        </el-col>
      </el-row>
      <el-alert
        v-if="cards.isWarning"
        type="warning"
        :closable="false"
        style="margin-top: 12px"
        :title="`余额预警：可下单金额 ${cards.orderableAmount === null ? '未知' : formatMoney(cards.orderableAmount)} 已低于预警余额 ${cards.warningBalance === null ? '未配置' : formatMoney(cards.warningBalance)}，请及时充值`"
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

<style scoped>
.currency-note {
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

/* OMS 客户自助：费用/余额数字等宽、时间线与状态呈现 */
.tl-step{font-weight:600;color:var(--fs-navy-900)}
.tl-arrow{color:var(--fs-navy-300)}
.anomaly-text{color:var(--fs-exception);font-weight:700}
.secret{font-variant-numeric:tabular-nums;word-break:break-all}
.codes{font-variant-numeric:tabular-nums}
.full-width{width:100%}
</style>
