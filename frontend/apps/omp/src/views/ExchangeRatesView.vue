<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { confirmBox } from '../confirm'
import {
  classifyAuditLogLocal,
  deleteExchangeRateLocal,
  deleteOmpExchangeRate,
  filterAuditLogsLocal,
  formatDateTimeInTimeZone,
  getApiClient,
  isRealApiMode,
  listOmpExchangeRateOperationLogs,
  listOmpExchangeRates,
  MOCK_EXCHANGE_RATE_LOGS,
  MOCK_EXCHANGE_RATES,
  saveOmpExchangeRate,
  searchExchangeRatesLocal,
  upsertExchangeRateLocal,
  type AuditLogCategory,
  type AuditLogRecord,
  type ExchangeRateDto,
  type ExchangeRateRecord,
  pageErrorText,
} from '@fleex/shared'
import { useDirtyFormDialog, useRequestSeq } from '@fleex/ui-shell'
import { session } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRatesSeq = useRequestSeq()
const loadLogsSeq = useRequestSeq()

/**
 * 汇率管理（系统设置 · TC-WP01-014 汇率腿，契约 OMP v1.0.20；后端 §62）：
 * 列表 + keyword 搜索（按币种代码包含匹配、不分大小写）/ 维护表单 /
 * 删除确认 / 操作日志抽屉。后端服务层口径：新增与编辑同为 upsert——
 * 同币对再次维护即原地更新（列表恒 1 条、updatedAt 刷新），本页新建与
 * 编辑共用同一维护弹窗与同一保存路径，不另设分面。删除为物理删除，
 * 确认框明示且删除动作记入操作日志（审计 EXCHANGE_RATE_DELETED）；
 * 操作日志抽屉复用审计回读形状（固定 targetType=ExchangeRate 的后端面）。
 * 定位如实注记：汇率仅为 OMP 自维护参考表，不接任何计费路径（计费无
 * 跨币种换算）。校验以后端回执原文为准（real 走 ApiError 透传、mock 走
 * 与 SystemSettingService 同源的本地规则同文），错误一律 `[code] message`
 * 原样呈现。mock 模式页面本地状态自洽（种子见 shared masterdata.ts）。
 */
const realMode = isRealApiMode()
const warehouseTz =
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode)?.timeZone || 'UTC'
const fmtTime = (iso: string) => (iso ? formatDateTimeInTimeZone(iso, warehouseTz) : '—')

function errorText(error: unknown): string {
  return pageErrorText(error)
}

function dtoToRecord(dto: ExchangeRateDto): ExchangeRateRecord {
  return {
    id: dto.id,
    fromCurrency: dto.fromCurrency,
    toCurrency: dto.toCurrency,
    rate: dto.rate,
    createdAtIso: dto.createdAt ?? '',
    updatedAtIso: dto.updatedAt ?? '',
  }
}

// ---------------------------------------------------------------------------
// 列表与搜索
// ---------------------------------------------------------------------------

const keywordInput = ref('')
const appliedKeyword = ref('')
const serverRows = ref<ExchangeRateRecord[]>([])
const mockRows = ref<ExchangeRateRecord[]>(
  realMode ? [] : MOCK_EXCHANGE_RATES.map((r) => ({ ...r })),
)
const pageError = ref('')

const rows = computed<ExchangeRateRecord[]>(() =>
  realMode
    ? serverRows.value
    : searchExchangeRatesLocal(mockRows.value, appliedKeyword.value || undefined),
)

async function loadRates() {
  const isCurrentLoadRates = loadRatesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) return
  try {
    const list = await listOmpExchangeRates(
      getApiClient(),
      appliedKeyword.value.trim() || undefined,
    )
    if (!isCurrentLoadRates()) return
    serverRows.value = list.map(dtoToRecord)
  } catch (error) {
    if (!isCurrentLoadRates()) return
    pageError.value = errorText(error)
  }
}

function applySearch() {
  appliedKeyword.value = keywordInput.value
  void loadRates()
}

onMounted(loadRates)

// ---------------------------------------------------------------------------
// 维护弹窗（新建 / 编辑同口径 upsert）
// ---------------------------------------------------------------------------

const dialogVisible = ref(false)
const dialogError = ref('')
const editingRow = ref<ExchangeRateRecord | null>(null)
const form = reactive<{ fromCurrency: string; toCurrency: string; rate: number | null }>({
  fromCurrency: '',
  toCurrency: '',
  rate: null,
})
// 深挖二十六轮：维护汇率弹窗脏守卫（tracker+离开+关闭路；saving 时不关）
const {
  markClean: markRateClean,
  onClosed: onRateClosed,
  beforeClose: rateBeforeClose,
  saving: rateSaving,
  runSaving: runRateSaving,
  requestClose: requestCloseRate,
} = useDirtyFormDialog(
  () => (dialogVisible.value ? { ...form } : null),
  {
    leave: 'omp-exchange-rates-dirty-leave-dialog',
    close: 'omp-exchange-rates-dirty-close-dialog',
  },
  { busy: () => saving.value },
)

function openCreate() {
  editingRow.value = null
  form.fromCurrency = ''
  form.toCurrency = ''
  form.rate = null
  dialogError.value = ''
  dialogVisible.value = true
  markRateClean()
}

function openEdit(row: ExchangeRateRecord) {
  editingRow.value = row
  form.fromCurrency = row.fromCurrency
  form.toCurrency = row.toCurrency
  form.rate = row.rate
  dialogError.value = ''
  dialogVisible.value = true
  markRateClean()
}

// mock 本地自增 id / 日志 id（种子最大值之后续编）
let mockNextId = Math.max(0, ...MOCK_EXCHANGE_RATES.map((r) => r.id)) + 1
let mockNextLogId = Math.max(0, ...MOCK_EXCHANGE_RATE_LOGS.map((l) => l.id)) + 1
const mockLogs = ref<AuditLogRecord[]>(
  realMode ? [] : MOCK_EXCHANGE_RATE_LOGS.map((l) => ({ ...l })),
)

const saving = ref(false)
// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveRate(...args: Parameters<typeof saveRateInner>) {
  await runRateSaving(async () => {
    await saveRateInner(...args)
  })
}
async function saveRateInner() {
  if (saving.value) return
  saving.value = true
  dialogError.value = ''
  // 币种代码规范化（去空白 + 大写）后提交：与后端币对等值口径对齐
  const input = {
    fromCurrency: form.fromCurrency.trim().toUpperCase(),
    toCurrency: form.toCurrency.trim().toUpperCase(),
    rate: form.rate,
  }
  try {
    if (realMode) {
      // 校验一律以后端回执原文为准：rate 为空也照常下发，由后端 BV 文案回示
      await saveOmpExchangeRate(getApiClient(), {
        ...input,
        rate: input.rate as number,
      })
      await loadRates()
      ElMessage.success('汇率已保存')
    } else {
      const result = upsertExchangeRateLocal(mockRows.value, input, {
        nextId: mockNextId,
        nextLogId: mockNextLogId,
        nowIso: new Date().toISOString(),
        actor: session.result?.profile.account ?? 'omp-admin',
      })
      if (!result.ok || !result.value) {
        dialogError.value = `${pageErrorText(result)}`
        return
      }
      mockRows.value = result.value.rows
      mockLogs.value = [...mockLogs.value, result.value.outcome.log]
      if (result.value.outcome.created) mockNextId += 1
      mockNextLogId += 1
      ElMessage.success(
        result.value.outcome.created ? '汇率已新建' : '汇率已更新（同币对原地更新）',
      )
    }
    markRateClean()
    dialogVisible.value = false
  } catch (error) {
    dialogError.value = errorText(error)
  } finally {
    saving.value = false
  }
}

// ---------------------------------------------------------------------------
// 删除（物理删除 + 审计留痕）
// ---------------------------------------------------------------------------

async function removeRate(row: ExchangeRateRecord) {
  try {
    await confirmBox(
      `删除汇率 ${row.fromCurrency} → ${row.toCurrency}（${row.rate}）？删除为物理删除，` +
        '删除后列表不再呈现；删除动作将记入操作日志（审计留痕）。',
      '删除汇率',
      { testId: 'omp-exchange-rates-delete-dialog', type: 'warning' },
    )
  } catch {
    return
  }
  pageError.value = ''
  try {
    if (realMode) {
      await deleteOmpExchangeRate(getApiClient(), row.id)
      await loadRates()
    } else {
      const result = deleteExchangeRateLocal(mockRows.value, row.id, {
        nextLogId: mockNextLogId,
        nowIso: new Date().toISOString(),
        actor: session.result?.profile.account ?? 'omp-admin',
      })
      if (!result.ok || !result.value) {
        pageError.value = `${pageErrorText(result)}`
        return
      }
      mockRows.value = result.value.rows
      mockLogs.value = [...mockLogs.value, result.value.outcome.log]
      mockNextLogId += 1
    }
    ElMessage.success('汇率已删除')
  } catch (error) {
    pageError.value = errorText(error)
  }
}

// ---------------------------------------------------------------------------
// 操作日志抽屉（复用审计回读形状；targetType 由后端固定 ExchangeRate）
// ---------------------------------------------------------------------------

const logsVisible = ref(false)
const logFilters = reactive({ action: '', actorAccount: '', from: '', to: '' })
const logRows = ref<AuditLogRecord[]>([])
const logPage = ref(1)
const logSize = ref(20)
const logTotal = ref(0)
const logError = ref('')

/** el-date-picker 本地时刻字符串 → ISO Instant（后端 from/to 为 date-time） */
function toIso(value: string): string | undefined {
  if (!value) return undefined
  const parsed = new Date(value.replace(' ', 'T'))
  return Number.isNaN(parsed.getTime()) ? undefined : parsed.toISOString()
}

function dtoToLogRecord(dto: {
  id: number
  actorType: string
  actorAccount: string | null
  category?: AuditLogCategory
  action: string
  targetType: string | null
  targetId: string | null
  detail: string | null
  createdAt?: string
}): AuditLogRecord {
  return {
    id: dto.id,
    actorType: dto.actorType,
    actorAccount: dto.actorAccount,
    category: dto.category ?? classifyAuditLogLocal(dto.action, dto.targetType),
    action: dto.action,
    targetType: dto.targetType,
    targetId: dto.targetId,
    detail: dto.detail,
    createdAtIso: dto.createdAt ?? '',
  }
}

async function loadLogs() {
  const isCurrentLoadLogs = loadLogsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  logError.value = ''
  try {
    if (realMode) {
      const page = await listOmpExchangeRateOperationLogs(getApiClient(), {
        action: logFilters.action.trim() || undefined,
        actorAccount: logFilters.actorAccount.trim() || undefined,
        from: toIso(logFilters.from),
        to: toIso(logFilters.to),
        page: logPage.value - 1,
        size: logSize.value,
      })
      logRows.value = page.items.map(dtoToLogRecord)
      logTotal.value = page.total
    } else {
      const result = filterAuditLogsLocal(
        mockLogs.value,
        {
          targetType: 'ExchangeRate',
          action: logFilters.action.trim() || undefined,
          actorAccount: logFilters.actorAccount.trim() || undefined,
          fromIso: toIso(logFilters.from),
          toIso: toIso(logFilters.to),
        },
        logPage.value - 1,
        logSize.value,
      )
      logRows.value = result.items
      logTotal.value = result.total
    }
    if (!isCurrentLoadLogs()) return
  } catch (error) {
    if (!isCurrentLoadLogs()) return
    logError.value = `操作日志加载失败：${errorText(error)}`
  }
}

function openLogs() {
  logsVisible.value = true
  logPage.value = 1
  void loadLogs()
}

function applyLogFilters() {
  logPage.value = 1
  void loadLogs()
}

function resetLogFilters() {
  Object.assign(logFilters, { action: '', actorAccount: '', from: '', to: '' })
  applyLogFilters()
}
</script>

<template>
  <section class="exchange-rates">
    <header class="page-head">
      <div>
        <h2>汇率管理</h2>
        <p class="hint">
          运营自维护汇率参考表（系统设置 · TC-WP01-014）：仅供运营参考，
          <strong>不参与计费换算</strong>——计费按仓库结算币种单币种计价，无跨币种换算。
        </p>
      </div>
      <div class="head-actions">
        <el-button data-testid="omp-exchange-rates-logs-open" @click="openLogs">操作日志</el-button>
        <el-button type="primary" data-testid="omp-exchange-rates-create" @click="openCreate">
          维护汇率
        </el-button>
      </div>
    </header>

    <div class="toolbar">
      <el-input
        v-model="keywordInput"
        placeholder="按币种代码搜索（如 USD）"
        clearable
        class="filter-input"
        data-testid="omp-exchange-rates-keyword-input"
        @keyup.enter="applySearch"
      />
      <el-button type="primary" data-testid="omp-exchange-rates-query" @click="applySearch">
        查询
      </el-button>
    </div>

    <el-alert
      v-if="pageError"
      :title="pageError"
      type="error"
      show-icon
      data-testid="omp-exchange-rates-error"
    />

    <el-table :data="rows" border data-testid="omp-exchange-rates-table" empty-text="暂无符合条件的数据">
      <el-table-column label="币种对" min-width="180" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ row.fromCurrency }} → {{ row.toCurrency }}</template>
      </el-table-column>
      <el-table-column prop="rate" label="汇率" min-width="140" / empty-text="暂无符合条件的数据">
      <el-table-column label="创建时间" width="180" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ fmtTime(row.createdAtIso) }}</template>
      </el-table-column>
      <el-table-column label="上次更新时间" width="180" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ fmtTime(row.updatedAtIso) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="160" fixed="right" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          <el-button
            size="small"
            :data-testid="`omp-exchange-rates-row-edit-${row.id}`"
            @click="openEdit(row)"
          >
            编辑
          </el-button>
          <el-button
            size="small"
            type="danger"
            plain
            :data-testid="`omp-exchange-rates-row-delete-${row.id}`"
            @click="removeRate(row)"
          >
            删除
          </el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog
      v-model="dialogVisible"
      :title="
        editingRow ? `维护汇率 ${editingRow.fromCurrency} → ${editingRow.toCurrency}` : '维护汇率'
      "
      width="520px"
      data-testid="omp-exchange-rates-dialog"
      :before-close="rateBeforeClose"
      @closed="onRateClosed"
    >
      <el-alert
        v-if="dialogError"
        :title="dialogError"
        type="error"
        show-icon
        data-testid="omp-exchange-rates-dialog-error"
      />
      <el-form label-width="90px">
        <el-form-item label="源币种" required>
          <el-input
            v-model="form.fromCurrency"
            placeholder="如 USD"
            data-testid="omp-exchange-rates-from-input"
          />
        </el-form-item>
        <el-form-item label="目标币种" required>
          <el-input
            v-model="form.toCurrency"
            placeholder="如 CNY"
            data-testid="omp-exchange-rates-to-input"
          />
        </el-form-item>
        <el-form-item label="汇率" required>
          <el-input-number
            v-model="form.rate"
            :min="0"
            :step="0.000001"
            controls-position="right"
            class="rate-input"
            data-testid="omp-exchange-rates-rate-input"
          />
        </el-form-item>
      </el-form>
      <p class="field-note">
        同一币种对再次维护即原地更新（不新建第二条）：列表恒一条、更新时间刷新，
        维护动作记入操作日志。
      </p>
      <template #footer>
        <el-button
          data-testid="omp-exchange-rates-dialog-cancel"
          @click="requestCloseRate(() => (dialogVisible = false))"
        >
          取消
        </el-button>
        <el-button
          type="primary"
          :loading="saving || rateSaving"
          :disabled="saving || rateSaving"
          data-testid="omp-exchange-rates-dialog-confirm"
          @click="saveRate"
        >
          保存
        </el-button>
      </template>
    </el-dialog>

    <el-drawer
      v-model="logsVisible"
      title="汇率操作日志"
      size="720px"
      data-testid="omp-exchange-rates-logs-drawer"
    >
      <div class="toolbar">
        <el-input
          v-model="logFilters.action"
          placeholder="动作（如 EXCHANGE_RATE_UPDATED）"
          clearable
          class="filter-input-lg"
          data-testid="omp-exchange-rates-logs-action-input"
        />
        <el-input
          v-model="logFilters.actorAccount"
          placeholder="操作者账号"
          clearable
          class="filter-input"
          data-testid="omp-exchange-rates-logs-actor-input"
        />
        <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
        <div data-testid="omp-exchange-rates-logs-from-picker">
          <el-date-picker
            v-model="logFilters.from"
            type="datetime"
            placeholder="起始时刻"
            value-format="YYYY-MM-DD HH:mm:ss"
          />
        </div>
        <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
        <div data-testid="omp-exchange-rates-logs-to-picker">
          <el-date-picker
            v-model="logFilters.to"
            type="datetime"
            placeholder="结束时刻"
            value-format="YYYY-MM-DD HH:mm:ss"
          />
        </div>
        <el-button
          type="primary"
          data-testid="omp-exchange-rates-logs-query"
          @click="applyLogFilters"
        >
          查询
        </el-button>
        <el-button data-testid="omp-exchange-rates-logs-reset" @click="resetLogFilters">
          重置
        </el-button>
      </div>

      <el-alert
        v-if="logError"
        :title="logError"
        type="error"
        show-icon
        class="load-error"
        data-testid="omp-exchange-rates-logs-error"
        @close="logError = ''"
      />

      <el-table :data="logRows" border data-testid="omp-exchange-rates-logs-table" empty-text="暂无符合条件的数据">
        <el-table-column prop="id" label="ID" width="70" / empty-text="暂无符合条件的数据">
        <el-table-column label="时刻" width="170" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ fmtTime(row.createdAtIso) }}</template>
        </el-table-column>
        <el-table-column label="操作者" min-width="150" empty-text="暂无符合条件的数据">
          <template #default="{ row }">
            {{ row.actorAccount ?? '（系统）' }}
            <span class="actor-type">{{ row.actorType }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="action" label="动作" min-width="190" / empty-text="暂无符合条件的数据">
        <el-table-column label="对象" min-width="130" empty-text="暂无符合条件的数据">
          <template #default="{ row }">
            {{ row.targetType ?? '—' }}<span v-if="row.targetId"> · {{ row.targetId }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="detail" label="详情" min-width="160" / empty-text="暂无符合条件的数据">
      </el-table>
      <el-pagination
        v-model:current-page="logPage"
        v-model:page-size="logSize"
        :total="logTotal"
        :page-sizes="[10, 20, 50, 100, 200]"
        layout="total, sizes, prev, pager, next"
        class="pagination"
        data-testid="omp-exchange-rates-logs-pagination"
        @current-change="loadLogs"
        @size-change="applyLogFilters"
      />
      <p class="note">汇率维护与删除均落审计留痕，本抽屉仅供查询、无写入口。</p>
    </el-drawer>
  </section>
</template>

<style scoped>
.exchange-rates {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.page-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px;
}
.page-head h2 {
  margin: 0 0 4px;
}
.hint {
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}
.head-actions {
  display: flex;
  gap: 8px;
  flex-shrink: 0;
}
.toolbar {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}
.filter-input {
  width: 200px;
}
.filter-input-lg {
  width: 240px;
}
.rate-input {
  width: 220px;
}
.field-note {
  margin: 0 0 4px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.5;
}
.load-error {
  margin-bottom: 12px;
}
.pagination {
  margin-top: 12px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-top: 10px;
}
.actor-type {
  color: var(--fs-text-secondary);
  font-size: 12px;
  margin-left: 6px;
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
