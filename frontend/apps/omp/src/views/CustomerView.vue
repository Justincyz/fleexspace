<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  ApiError,
  canCustomerTransition,
  customerFromDto,
  filterCustomers,
  formatMoney,
  generateCustomerCode,
  getApiClient,
  isRealApiMode,
  MOCK_CUSTOMERS,
  MOCK_WAREHOUSE_RECORDS,
  pageOmpCustomers,
  type CustomerRecord,
  type CustomerStatus,
} from '@fleex/shared'

/**
 * 客户管理（联调轮）：real 模式列表走服务端分页 GET /api/omp/customers?page=&size=
 * （契约 v1.0.4 分页变体，联调登记项销项）：page 0 起、分页控件接服务端 total；
 * 参数非法 400 等加载失败落页内错误区（omp-customer-error）明示（错误码 + 后端文案）。
 * 工具栏筛选在 real 模式只作用于当前页（服务端筛选未在契约内，不自创参数）；
 * 新建/编辑/状态流转等写动作仍为本地口径（作用于当前页行集，写端点接入留下轮）。
 * mock 模式：分页控件对本地全量做本地分页，行为口径与 real 一致。
 */
const realMode = isRealApiMode()
const customers = ref<CustomerRecord[]>(
  realMode ? [] : MOCK_CUSTOMERS.map((c) => ({ ...c, balances: { ...c.balances } })),
)

// --- 分页（real 服务端分页 / mock 本地分页，控件共用） ---------------------------
const currentPage = ref(1)
const pageSize = ref(20)
const serverTotal = ref(0)
const loadError = ref('')

async function loadRealPage() {
  try {
    const page = await pageOmpCustomers(getApiClient(), currentPage.value - 1, pageSize.value)
    customers.value = page.items.map((dto) => customerFromDto(dto))
    serverTotal.value = page.total
    loadError.value = ''
  } catch (error) {
    const message = error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
    loadError.value = `客户列表加载失败：${message}`
    ElMessage.error(loadError.value)
  }
}

onMounted(() => {
  if (realMode) void loadRealPage()
})

watch([currentPage, pageSize], () => {
  if (realMode) void loadRealPage()
})
const warehouseOptions = MOCK_WAREHOUSE_RECORDS.map((w) => ({ code: w.code, name: w.name }))

// --- 多维筛选 ---------------------------------------------------------------
const filters = reactive<{ keyword: string; status: CustomerStatus | ''; warehouseCode: string }>({
  keyword: '',
  status: '',
  warehouseCode: '',
})
const filtered = computed(() => filterCustomers(customers.value, filters))

/** 表格行集：mock 对筛选结果本地分页切片；real 模式服务端已分页，筛选只作用于当前页行集 */
const pagedRows = computed(() =>
  realMode
    ? filtered.value
    : filtered.value.slice(
        (currentPage.value - 1) * pageSize.value,
        currentPage.value * pageSize.value,
      ),
)
/** 分页控件 total：real 接服务端 total；mock 为本地筛选后总数 */
const paginationTotal = computed(() => (realMode ? serverTotal.value : filtered.value.length))

watch(
  () => [filters.keyword, filters.status, filters.warehouseCode],
  () => {
    currentPage.value = 1
  },
)

function statusTagType(status: CustomerStatus): 'success' | 'info' | 'warning' {
  if (status === '可用') return 'success'
  if (status === '停用') return 'info'
  return 'warning'
}

function balanceText(row: CustomerRecord): string {
  const entries = Object.entries(row.balances)
  if (!entries.length) return '-'
  return entries.map(([currency, amount]) => `${currency} ${formatMoney(amount)}`).join(' / ')
}

// --- 状态与监管动作 -----------------------------------------------------------
function changeStatus(row: CustomerRecord, to: CustomerStatus) {
  if (!canCustomerTransition(row.status, to)) {
    return ElMessage.error(`客户状态不可从「${row.status}」直接变更为「${to}」`)
  }
  row.status = to
  ElMessage.success(`客户 ${row.code} 已变更为「${to}」`)
}

/** SSO 跳转（§8.3）：停用客户被拦截；成功跳转会挤掉此前的 SSO 会话（会话互斥） */
function jumpToOms(row: CustomerRecord) {
  if (row.status === '停用') {
    return ElMessage.error('客户已停用，跳转 OMS 登录被拦截')
  }
  ElMessage.success(`已通过 SSO 跳转到 ${row.code} 的 OMS（免密登录；此前 SSO 会话将被挤下线）`)
}

async function resetPassword(row: CustomerRecord) {
  try {
    await ElMessageBox.confirm(
      `确认重置客户 ${row.code} 管理员（${row.adminAccount}）的密码？重置后须走强制改密流程。`,
      '重置密码',
      { type: 'warning' },
    )
  } catch {
    return // 取消：不重置、不改状态（confirm 取消路 reject 须吞掉，模式同 PricingView）
  }
  ElMessage.success(`客户 ${row.code} 管理员密码已重置（Mock）`)
}

// --- 新建 / 编辑 ---------------------------------------------------------------
const dialogVisible = ref(false)
const editingCode = ref<string | null>(null)
const form = reactive<CustomerRecord>({
  code: '',
  name: '',
  company: '',
  country: 'CN',
  adminAccount: '',
  usableWarehouses: [],
  productReviewExempt: false,
  status: '待激活',
  balances: { USD: '0.0000' },
  creditLimit: '0.0000',
  creditExpiry: null,
  warningBalance: '0.0000',
  orderLimitAmount: '0.0000',
  frozenAmount: '0.0000',
})

function openCreate() {
  editingCode.value = null
  Object.assign(form, {
    code: generateCustomerCode(customers.value.map((c) => c.code)),
    name: '',
    company: '',
    country: 'CN',
    adminAccount: '',
    usableWarehouses: [],
    productReviewExempt: false,
    status: '待激活',
    balances: { USD: '0.0000' },
    creditLimit: '0.0000',
    creditExpiry: null,
    warningBalance: '0.0000',
    orderLimitAmount: '0.0000',
    frozenAmount: '0.0000',
  })
  dialogVisible.value = true
}

function openEdit(row: CustomerRecord) {
  editingCode.value = row.code
  Object.assign(form, { ...row, balances: { ...row.balances } })
  dialogVisible.value = true
}

function saveCustomer() {
  if (!form.name.trim()) return ElMessage.error('客户名称不能为空')
  if (!form.adminAccount.trim()) return ElMessage.error('管理员账号不能为空')
  if (editingCode.value === null) {
    customers.value.push({ ...form, balances: { ...form.balances } })
    ElMessage.success(`客户 ${form.code} 已创建（系统已自动生成 1 对 API Key，见 OMS API 信息页）`)
  } else {
    const original = customers.value.find((c) => c.code === editingCode.value)
    if (original) Object.assign(original, { ...form, balances: { ...form.balances } })
    ElMessage.success('客户已保存')
  }
  dialogVisible.value = false
}
</script>

<template>
  <div>
    <h2 class="page-title">客户管理</h2>
    <div class="toolbar">
      <el-input
        v-model="filters.keyword"
        data-testid="omp-customer-keyword-input"
        placeholder="代码 / 名称 / 管理员账号"
        clearable
        class="filter-keyword"
      />
      <el-select
        v-model="filters.status"
        placeholder="状态"
        clearable
        class="filter-select"
        data-testid="omp-customer-status-select"
      >
        <el-option label="待激活" value="待激活" />
        <el-option label="可用" value="可用" />
        <el-option label="停用" value="停用" />
      </el-select>
      <el-select
        v-model="filters.warehouseCode"
        data-testid="omp-customer-warehouse-select"
        placeholder="可用仓库"
        clearable
        class="filter-select"
      >
        <el-option
          v-for="w in warehouseOptions"
          :key="w.code"
          :label="`${w.name}（${w.code}）`"
          :value="w.code"
        />
      </el-select>
      <el-button type="primary" data-testid="omp-customer-create" @click="openCreate"
        >新建客户</el-button
      >
    </div>

    <el-alert
      v-if="loadError"
      :title="loadError"
      type="error"
      show-icon
      class="load-error"
      data-testid="omp-customer-error"
      @close="loadError = ''"
    />

    <el-table :data="pagedRows" border data-testid="omp-customer-table">
      <el-table-column prop="code" label="客户代码" width="100" />
      <el-table-column prop="name" label="客户名称" min-width="150" />
      <el-table-column prop="adminAccount" label="管理员账号" width="130" />
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag :type="statusTagType(row.status)">{{ row.status }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="余额" min-width="150">
        <template #default="{ row }">{{ balanceText(row) }}</template>
      </el-table-column>
      <el-table-column label="授信额度" width="110">
        <template #default="{ row }">{{ formatMoney(row.creditLimit) }}</template>
      </el-table-column>
      <el-table-column label="预警余额" width="110">
        <template #default="{ row }">{{ formatMoney(row.warningBalance) }}</template>
      </el-table-column>
      <el-table-column label="限制下单" width="110">
        <template #default="{ row }">{{ formatMoney(row.orderLimitAmount) }}</template>
      </el-table-column>
      <el-table-column label="产品免审" width="90">
        <template #default="{ row }">
          <el-tag v-if="row.productReviewExempt" type="success">免审</el-tag>
          <span v-else>-</span>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="300" fixed="right">
        <template #default="{ row }">
          <el-button
            link
            type="primary"
            :data-testid="`omp-customer-row-edit-${row.code}`"
            @click="openEdit(row)"
            >编辑</el-button
          >
          <el-button
            v-if="row.status === '可用'"
            link
            type="danger"
            :data-testid="`omp-customer-row-disable-${row.code}`"
            @click="changeStatus(row, '停用')"
          >
            停用
          </el-button>
          <el-button
            v-if="row.status !== '可用'"
            link
            type="primary"
            :data-testid="`omp-customer-row-enable-${row.code}`"
            @click="changeStatus(row, '可用')"
          >
            启用
          </el-button>
          <el-button
            link
            type="primary"
            :data-testid="`omp-customer-row-jump-oms-${row.code}`"
            @click="jumpToOms(row)"
            >跳转OMS登录</el-button
          >
          <el-button
            link
            type="primary"
            :data-testid="`omp-customer-row-reset-password-${row.code}`"
            @click="resetPassword(row)"
            >重置密码</el-button
          >
        </template>
      </el-table-column>
    </el-table>
    <el-pagination
      v-model:current-page="currentPage"
      v-model:page-size="pageSize"
      :total="paginationTotal"
      :page-sizes="[10, 20, 50, 100]"
      layout="total, sizes, prev, pager, next"
      class="pagination"
      data-testid="omp-customer-pagination"
    />
    <p class="note">
      金额按内部未舍入值存储、展示 4 位小数（规格 §2.3）；停用不冻结 WMS 在途作业（§8.3）。
    </p>

    <el-dialog
      v-model="dialogVisible"
      data-testid="omp-customer-dialog"
      :title="editingCode === null ? '新建客户' : '编辑客户'"
      width="620px"
    >
      <el-form :model="form" label-width="110px">
        <el-form-item label="客户代码">
          <el-input v-model="form.code" disabled data-testid="omp-customer-code-input" />
        </el-form-item>
        <el-form-item label="客户名称">
          <el-input v-model="form.name" data-testid="omp-customer-name-input" />
        </el-form-item>
        <el-form-item label="公司">
          <el-input v-model="form.company" data-testid="omp-customer-company-input" />
        </el-form-item>
        <el-form-item label="国家">
          <el-input v-model="form.country" data-testid="omp-customer-country-input" />
        </el-form-item>
        <el-form-item label="管理员账号">
          <el-input
            v-model="form.adminAccount"
            :disabled="editingCode !== null"
            data-testid="omp-customer-admin-account-input"
          />
        </el-form-item>
        <el-form-item label="可用仓库">
          <el-select
            v-model="form.usableWarehouses"
            multiple
            class="full-width"
            data-testid="omp-customer-warehouses-select"
          >
            <el-option
              v-for="w in warehouseOptions"
              :key="w.code"
              :label="`${w.name}（${w.code}）`"
              :value="w.code"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="产品免审">
          <el-switch
            v-model="form.productReviewExempt"
            data-testid="omp-customer-review-exempt-switch"
          />
          <span class="hint">开启后该客户产品免 OMP 审核、直接生效</span>
        </el-form-item>
        <el-form-item label="授信额度">
          <el-input v-model="form.creditLimit" data-testid="omp-customer-credit-limit-input" />
        </el-form-item>
        <el-form-item label="授信到期日">
          <el-date-picker
            v-model="form.creditExpiry"
            data-testid="omp-customer-credit-expiry-picker"
            type="date"
            value-format="YYYY-MM-DD"
            placeholder="不设到期日"
          />
        </el-form-item>
        <el-form-item label="预警余额">
          <el-input
            v-model="form.warningBalance"
            data-testid="omp-customer-warning-balance-input"
          />
        </el-form-item>
        <el-form-item label="限制下单金额">
          <el-input v-model="form.orderLimitAmount" data-testid="omp-customer-order-limit-input" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button data-testid="omp-customer-dialog-cancel" @click="dialogVisible = false"
          >取消</el-button
        >
        <el-button type="primary" data-testid="omp-customer-dialog-confirm" @click="saveCustomer"
          >保存</el-button
        >
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.toolbar {
  display: flex;
  gap: 8px;
  margin-bottom: 12px;
}
.filter-keyword {
  width: 240px;
}
.filter-select {
  width: 150px;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin-top: 10px;
}
.load-error {
  margin-bottom: 12px;
}
.pagination {
  margin-top: 12px;
}
.hint {
  color: #8492a6;
  font-size: 12px;
  margin-left: 8px;
}
.full-width {
  width: 100%;
}
</style>
