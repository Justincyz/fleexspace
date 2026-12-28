<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  customerCodeDirectory,
  getApiClient,
  handleWarning,
  isRealApiMode,
  listOmpCustomers,
  listWarnings,
  MOCK_WARNING_MESSAGES,
  markWarningHandled,
  unhandledWarningCount,
  warningEventToRecord,
  type WarningMessageRecord,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadSeq = useRequestSeq()

/**
 * 预警消息：余额预警/方案到期等事件的真实落点（领星该列表恒 0 为套餐机器人缺陷，
 * 复刻按 WP-07 口径落 OMP 预警消息，TC-WP07-023）。
 * 联调轮：real 模式对接契约 v1.0.2 起的预警端点——
 * GET /api/omp/warnings（customerId / warningType / handled 组合筛选）+
 * POST /api/omp/warnings/{id}/handle；客户代码经客户列表目录（id→code）回填。
 * mock 模式行为与种子口径不变（筛选在本地等价执行）。
 */
const realMode = isRealApiMode()
const warnings = ref<WarningMessageRecord[]>(realMode ? [] : structuredClone(MOCK_WARNING_MESSAGES))
const unhandled = computed(() => unhandledWarningCount(warnings.value))
const loadError = ref('')
/** 深挖二十二轮：客户目录失败独立收集落既有错误区，刷新失败保留旧目录 */
const directoryErrors = ref<Record<string, string>>({})
const directoryError = computed(() => Object.values(directoryErrors.value).join('；'))
function setDirectoryError(key: string, message: string | null) {
  const next = { ...directoryErrors.value }
  if (message) next[key] = message
  else delete next[key]
  directoryErrors.value = next
}

const customerDirectory = ref<Map<number, string>>(new Map())

const filters = reactive<{ customer: string; warningType: string; handled: '' | 'true' | 'false' }>(
  {
    customer: '',
    warningType: '',
    handled: '',
  },
)

/** 客户筛选输入：数值 ID 直用；客户代码经目录解析为 ID；无法解析时不带客户条件 */
function resolveCustomerId(): number | undefined {
  const raw = filters.customer.trim()
  if (!raw) return undefined
  if (/^\d+$/.test(raw)) return Number(raw)
  for (const [id, code] of customerDirectory.value) {
    if (code === raw) return id
  }
  return undefined
}

async function load() {
  const isCurrentLoad = loadSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) {
    const customer = filters.customer.trim()
    warnings.value = structuredClone(MOCK_WARNING_MESSAGES).filter(
      (w) =>
        (!filters.warningType || w.warningType === filters.warningType) &&
        (filters.handled === '' || w.handled === (filters.handled === 'true')) &&
        (!customer || w.customerCode === customer || String(w.id) === customer),
    )
    return
  }
  loadError.value = ''
  const client = getApiClient()
  try {
    let mainError: unknown = null
    const [dtos, customers] = await Promise.all([
      listWarnings(client, {
        customerId: resolveCustomerId(),
        warningType: filters.warningType || undefined,
        handled: filters.handled === '' ? undefined : filters.handled === 'true',
      }).catch((error: unknown) => {
        mainError = error
        return null
      }),
      listOmpCustomers(client).catch((error: unknown) => {
        setDirectoryError('customers', `客户目录加载失败：${pageErrorText(error)}`)
        return null
      }),
    ])
    if (!isCurrentLoad()) return
    if (customers) {
      customerDirectory.value = customerCodeDirectory(customers)
      setDirectoryError('customers', null)
    }
    if (!dtos) throw mainError
    warnings.value = dtos.map((dto) => warningEventToRecord(dto, customerDirectory.value))
  } catch (error) {
    if (!isCurrentLoad()) return
    loadError.value = pageErrorText(error)
    ElMessage.error(loadError.value)
  }
}

async function handle(id: number) {
  if (!realMode) {
    warnings.value = markWarningHandled(warnings.value, id)
    return
  }
  try {
    const dto = await handleWarning(getApiClient(), id)
    const next = warningEventToRecord(dto, customerDirectory.value)
    warnings.value = warnings.value.map((w) => (w.id === id ? next : w))
  } catch (error) {
    const message = pageErrorText(error)
    ElMessage.error(message)
  }
}

onMounted(() => {
  if (realMode) void load()
})
</script>

<template>
  <div>
    <h2>
      预警消息
      <el-badge :value="unhandled" :hidden="unhandled === 0" type="danger" />
    </h2>
    <div class="toolbar">
      <el-input
        v-model="filters.customer"
        placeholder="客户代码 / ID"
        clearable
        class="filter-customer"
        data-testid="omp-warnings-customer-filter"
      />
      <el-select
        v-model="filters.warningType"
        placeholder="预警类型"
        clearable
        class="filter-select"
        data-testid="omp-warnings-type-select"
      >
        <el-option label="余额预警" value="BALANCE" />
        <el-option label="方案到期" value="PLAN_EXPIRED" />
      </el-select>
      <el-select
        v-model="filters.handled"
        placeholder="处理状态"
        clearable
        class="filter-select"
        data-testid="omp-warnings-handled-select"
      >
        <el-option label="未处理" value="false" />
        <el-option label="已处理" value="true" />
      </el-select>
      <el-button type="primary" data-testid="omp-warnings-filter-apply" @click="load"
        >查询</el-button
      >
    </div>
    <el-alert
      v-if="loadError || directoryError"
      :title="[loadError, directoryError].filter(Boolean).join('；')"
      type="error"
      :closable="false"
      class="load-error"
      data-testid="omp-warnings-error"
    />
    <el-table :data="warnings" border data-testid="omp-warnings-table" empty-text="暂无符合条件的数据">
      <el-table-column prop="warningType" label="类型" width="140" / empty-text="暂无符合条件的数据">
      <el-table-column prop="customerCode" label="客户" width="110" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ row.customerCode ?? '—' }}</template>
      </el-table-column>
      <el-table-column prop="message" label="消息" min-width="380" / empty-text="暂无符合条件的数据">
      <el-table-column prop="createdAtIso" label="时间" min-width="180" / empty-text="暂无符合条件的数据">
      <el-table-column label="状态" width="100" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          <el-tag :type="row.handled ? 'info' : 'danger'">
            {{ row.handled ? '已处理' : '未处理' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="110" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          <el-button
            size="small"
            :disabled="row.handled"
            :data-testid="`omp-warnings-row-handle-${row.id}`"
            @click="handle(row.id)"
            >标记处理</el-button
          >
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<style scoped>
.toolbar {
  display: flex;
  gap: 8px;
  margin-bottom: 12px;
}
.filter-customer {
  width: 200px;
}
.filter-select {
  width: 150px;
}
.load-error {
  margin-bottom: 12px;
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
