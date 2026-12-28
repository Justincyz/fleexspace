<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  BALANCE_FLOW_TYPE_LABELS,
  CURRENCY_OPTIONS,
  MOCK_BALANCE_FLOWS,
  MOCK_CUSTOMERS,
  formatMoney,
  getApiClient,
  isRealApiMode,
  listOmpBalanceFlows,
  listOmpCustomers,
  pageBalanceFlowsLocal,
  pageErrorText,
  type BalanceFlowRecord,
  type CustomerDto,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadFlowsSeq = useRequestSeq()

/**
 * OMP 资金流水呈现页（深挖四轮·前端，§91 登记缺口销项）：后端 §120
 * 分页端点 GET /api/omp/balances/flows 此前只有 shared 端点无页面。
 * 客户 + 币种筛选、分页（page 0 起、size 1~200 钳制、total 全量），
 * 与 OMS 账户资产流水同源同序（TC-WP09-013）；real 客户目录回读、
 * mock 本地分页同语义。无新增菜单节点，经应收账单页内入口进入
 * （同 OpsView 口径，权限节点不臆造、服务端逐接口拦截）。
 */
const realMode = isRealApiMode()
const realCustomers = ref<CustomerDto[]>([])
const customerOptions = computed(() =>
  realMode
    ? realCustomers.value.map((c) => ({ id: c.id, code: c.code, label: `${c.code} ${c.name}` }))
    : MOCK_CUSTOMERS.map((c, i) => ({ id: i + 1, code: c.code, label: `${c.code} ${c.name}` })),
)
const selectedCode = ref('')
const currency = ref('USD')
const flows = ref<BalanceFlowRecord[]>([])
const flowsTotal = ref(0)
const currentPage = ref(1)
const pageSize = ref(20)
const flowsError = ref('')
/** 深挖二十八轮：目录错误独立区，loadFlows 清主错误时不连带清掉 */
const directoryError = ref('')

async function loadFlows() {
  const isCurrentLoadFlows = loadFlowsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  flowsError.value = ''
  const selected = customerOptions.value.find((c) => c.code === selectedCode.value)
  if (!selected) {
    flows.value = []
    flowsTotal.value = 0
    return
  }
  try {
    if (realMode) {
      const page = await listOmpBalanceFlows(
        getApiClient(),
        selected.id,
        currency.value,
        currentPage.value - 1,
        pageSize.value,
      )
      flows.value = page.items
      flowsTotal.value = page.total
    } else {
      const page = pageBalanceFlowsLocal(
        MOCK_BALANCE_FLOWS,
        selected.code,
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
    flowsError.value = `资金流水加载失败：${pageErrorText(error)}`
    flows.value = []
    flowsTotal.value = 0
  }
}

function applyFilters() {
  currentPage.value = 1
  void loadFlows()
}

onMounted(async () => {
  if (realMode) {
    try {
      realCustomers.value = await listOmpCustomers(getApiClient())
    } catch (error) {
      directoryError.value = `客户目录加载失败：${pageErrorText(error)}`
    }
  }
  selectedCode.value = customerOptions.value[0]?.code ?? ''
  await loadFlows()
})
</script>

<template>
  <div>
    <h2>资金流水</h2>
    <el-form inline>
      <el-form-item label="客户">
        <el-select
          v-model="selectedCode"
          style="width: 220px"
          data-testid="omp-balance-flows-customer-select"
          @change="applyFilters"
        >
          <el-option v-for="c in customerOptions" :key="c.code" :label="c.label" :value="c.code" />
        </el-select>
      </el-form-item>
      <el-form-item label="币种">
        <el-select
          v-model="currency"
          style="width: 140px"
          data-testid="omp-balance-flows-currency-select"
          @change="applyFilters"
        >
          <el-option
            v-for="o in CURRENCY_OPTIONS"
            :key="o.value"
            :label="o.label"
            :value="o.value"
          />
        </el-select>
      </el-form-item>
    </el-form>
    <el-alert
      v-if="directoryError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      :title="directoryError"
      data-testid="omp-balance-flows-directory-error"
    />
    <el-alert
      v-if="flowsError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      :title="flowsError"
      data-testid="omp-balance-flows-error"
    />
    <el-table :data="flows" border data-testid="omp-balance-flows-table" empty-text="暂无符合条件的数据">
      <el-table-column label="类型" width="120" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          {{ BALANCE_FLOW_TYPE_LABELS[row.type as keyof typeof BALANCE_FLOW_TYPE_LABELS] }}
        </template>
      </el-table-column>
      <el-table-column label="金额" width="130" align="right" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ formatMoney(row.amount) }}</template>
      </el-table-column>
      <el-table-column label="变动后余额" width="140" align="right" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ formatMoney(row.balanceAfter) }}</template>
      </el-table-column>
      <el-table-column prop="refDocNo" label="关联单号" min-width="170" / empty-text="暂无符合条件的数据">
      <el-table-column prop="note" label="备注" min-width="260" / empty-text="暂无符合条件的数据">
      <el-table-column prop="createdAtIso" label="时间" min-width="180" / empty-text="暂无符合条件的数据">
    </el-table>
    <el-pagination
      v-model:current-page="currentPage"
      v-model:page-size="pageSize"
      :total="flowsTotal"
      :page-sizes="[10, 20, 50, 100, 200]"
      layout="total, sizes, prev, pager, next"
      style="margin-top: 12px"
      data-testid="omp-balance-flows-pagination"
      @current-change="loadFlows"
      @size-change="applyFilters"
    />
  </div>
</template>
<style scoped>
/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
