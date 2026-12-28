<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  AUDIT_LOG_CATEGORY_OPTIONS,
  auditLogCategoryLabel,
  classifyAuditLogLocal,
  filterAuditLogsLocal,
  formatDateTimeInTimeZone,
  getApiClient,
  isRealApiMode,
  listOmpAuditLogs,
  MOCK_AUDIT_LOGS,
  type AuditLogCategory,
  type AuditLogRecord,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadSeq = useRequestSeq()

/**
 * 审计日志查询（账号簇前端接线包 2026-12-08，契约 OMP v1.0.12 新增面
 * GET /api/omp/audit-logs；TC-WP01-015 / TC-WP09-008 同一缺口；审计查询面
 * backend §112 / 契约 OMP v1.0.45 增分类/操作者类型/关键词筛选）：
 * 按分类/操作者类型/关键词/对象类型/对象 ID/动作/操作者/时间窗筛选，
 * id 降序服务端分页（page 0 起、size 1~200，非法由后端 400 明示、本页
 * 原文呈现不钳制）。分类列中文标签 + 枚举码同列，detail 以后端脱敏后
 * 原文呈现。keyword 语义 backend §145 收窄：只搜动作/对象/操作者，不搜
 * detail 原文。审计日志只增不改，本页无任何写入口。
 * 菜单挂载口径沿 OpsView 先例：OMP 菜单骨架为实测权威枚举，不新增菜单
 * 节点；本页经任务中心（omp.tools.tasks → 目录 OMP-11.1）页内入口进入，
 * 路由 /tools/audit-logs 显式注册，menu-catalog 增页内入口条目
 * omp.tools.audit-logs → OMP-11.1（见 shared menu-catalog 注记）。
 * mock 模式以 MOCK_AUDIT_LOGS + 与服务端同语义的本地筛选供数。
 */
const realMode = isRealApiMode()
const warehouseTz =
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode)?.timeZone || 'UTC'
const fmtTime = (iso: string) => (iso ? formatDateTimeInTimeZone(iso, warehouseTz) : '—')

const filters = reactive({
  category: '' as AuditLogCategory | '',
  actorType: '',
  keyword: '',
  targetType: '',
  targetId: '',
  action: '',
  actorAccount: '',
  from: '',
  to: '',
})

const actorTypeOptions = [
  { value: 'EMPLOYEE', label: '员工（EMPLOYEE）' },
  { value: 'OMS_ACCOUNT', label: '客户账号（OMS_ACCOUNT）' },
  { value: 'SYSTEM', label: '系统（SYSTEM）' },
]
const rows = ref<AuditLogRecord[]>([])
const currentPage = ref(1)
const pageSize = ref(20)
const total = ref(0)
const loadError = ref('')

/** el-date-picker 本地时刻字符串 → ISO Instant（后端 from/to 为 date-time） */
function toIso(value: string): string | undefined {
  if (!value) return undefined
  const parsed = new Date(value.replace(' ', 'T'))
  return Number.isNaN(parsed.getTime()) ? undefined : parsed.toISOString()
}

async function load() {
  const isCurrentLoad = loadSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  loadError.value = ''
  try {
    if (realMode) {
      const page = await listOmpAuditLogs(getApiClient(), {
        category: filters.category || undefined,
        actorType: filters.actorType || undefined,
        keyword: filters.keyword.trim() || undefined,
        targetType: filters.targetType.trim() || undefined,
        targetId: filters.targetId.trim() || undefined,
        action: filters.action.trim() || undefined,
        actorAccount: filters.actorAccount.trim() || undefined,
        from: toIso(filters.from),
        to: toIso(filters.to),
        page: currentPage.value - 1,
        size: pageSize.value,
      })
      rows.value = page.items.map((dto) => ({
        id: dto.id,
        actorType: dto.actorType,
        actorAccount: dto.actorAccount,
        category: dto.category ?? classifyAuditLogLocal(dto.action, dto.targetType),
        action: dto.action,
        targetType: dto.targetType,
        targetId: dto.targetId,
        detail: dto.detail,
        createdAtIso: dto.createdAt ?? '',
      }))
      total.value = page.total
    } else {
      const result = filterAuditLogsLocal(
        MOCK_AUDIT_LOGS,
        {
          category: filters.category || undefined,
          actorType: filters.actorType || undefined,
          keyword: filters.keyword.trim() || undefined,
          targetType: filters.targetType.trim() || undefined,
          targetId: filters.targetId.trim() || undefined,
          action: filters.action.trim() || undefined,
          actorAccount: filters.actorAccount.trim() || undefined,
          fromIso: toIso(filters.from),
          toIso: toIso(filters.to),
        },
        currentPage.value - 1,
        pageSize.value,
      )
      rows.value = result.items
      total.value = result.total
    }
    if (!isCurrentLoad()) return
  } catch (error) {
    if (!isCurrentLoad()) return
    const text = pageErrorText(error)
    loadError.value = `审计日志加载失败：${text}`
    ElMessage.error(loadError.value)
  }
}

function applyFilters() {
  currentPage.value = 1
  void load()
}

function resetFilters() {
  Object.assign(filters, {
    category: '',
    actorType: '',
    keyword: '',
    targetType: '',
    targetId: '',
    action: '',
    actorAccount: '',
    from: '',
    to: '',
  })
  applyFilters()
}

onMounted(() => {
  void load()
})
</script>

<template>
  <div>
    <h2 class="page-title">审计日志</h2>
    <div class="toolbar">
      <el-select
        v-model="filters.category"
        placeholder="审计分类"
        clearable
        class="filter-input"
        data-testid="omp-audit-logs-category-select"
      >
        <el-option
          v-for="option in AUDIT_LOG_CATEGORY_OPTIONS"
          :key="option.value"
          :label="`${option.label}（${option.value}）`"
          :value="option.value"
        />
      </el-select>
      <el-select
        v-model="filters.actorType"
        placeholder="操作者类型"
        clearable
        class="filter-input-lg"
        data-testid="omp-audit-logs-actor-type-select"
      >
        <el-option
          v-for="option in actorTypeOptions"
          :key="option.value"
          :label="option.label"
          :value="option.value"
        />
      </el-select>
      <el-input
        v-model="filters.keyword"
        placeholder="关键词（动作/对象/操作者，不含详情）"
        clearable
        class="filter-input-xl"
        data-testid="omp-audit-logs-keyword-input"
      />
      <el-input
        v-model="filters.targetType"
        placeholder="对象类型（如 OMS_ROLE）"
        clearable
        class="filter-input"
        data-testid="omp-audit-logs-target-type-input"
      />
      <el-input
        v-model="filters.targetId"
        placeholder="对象 ID"
        clearable
        class="filter-input"
        data-testid="omp-audit-logs-target-id-input"
      />
      <el-input
        v-model="filters.action"
        placeholder="动作（如 OMS_ROLE_CREATED）"
        clearable
        class="filter-input-lg"
        data-testid="omp-audit-logs-action-input"
      />
      <el-input
        v-model="filters.actorAccount"
        placeholder="操作者账号"
        clearable
        class="filter-input"
        data-testid="omp-audit-logs-actor-input"
      />
      <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
      <div data-testid="omp-audit-logs-from-picker">
        <el-date-picker
          v-model="filters.from"
          type="datetime"
          placeholder="起始时刻"
          value-format="YYYY-MM-DD HH:mm:ss"
        />
      </div>
      <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
      <div data-testid="omp-audit-logs-to-picker">
        <el-date-picker
          v-model="filters.to"
          type="datetime"
          placeholder="结束时刻"
          value-format="YYYY-MM-DD HH:mm:ss"
        />
      </div>
      <el-button type="primary" data-testid="omp-audit-logs-query" @click="applyFilters"
        >查询</el-button
      >
      <el-button data-testid="omp-audit-logs-reset" @click="resetFilters">重置</el-button>
    </div>

    <el-alert
      v-if="loadError"
      :title="loadError"
      type="error"
      show-icon
      class="load-error"
      data-testid="omp-audit-logs-error"
      @close="loadError = ''"
    />

    <el-table :data="rows" border data-testid="omp-audit-logs-table" empty-text="暂无符合条件的数据">
      <el-table-column prop="id" label="ID" width="70" / empty-text="暂无符合条件的数据">
      <el-table-column label="时刻" width="170" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ fmtTime(row.createdAtIso) }}</template>
      </el-table-column>
      <el-table-column label="分类" width="150" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          <el-tag type="info">{{ auditLogCategoryLabel(row.category) }}</el-tag>
          <span class="actor-type">{{ row.category }}</span>
        </template>
      </el-table-column>
      <el-table-column label="操作者" min-width="170" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          {{ row.actorAccount ?? '（系统）' }}
          <span class="actor-type">{{ row.actorType }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="action" label="动作" min-width="190" / empty-text="暂无符合条件的数据">
      <el-table-column label="对象" min-width="180" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          {{ row.targetType ?? '—' }}<span v-if="row.targetId"> · {{ row.targetId }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="detail" label="详情" min-width="240" / empty-text="暂无符合条件的数据">
    </el-table>
    <el-pagination
      v-model:current-page="currentPage"
      v-model:page-size="pageSize"
      :total="total"
      :page-sizes="[10, 20, 50, 100, 200]"
      layout="total, sizes, prev, pager, next"
      class="pagination"
      data-testid="omp-audit-logs-pagination"
      @current-change="load"
      @size-change="applyFilters"
    />
    <p class="note">
      审计日志只增不改：登录与关键操作留痕（规格
      §12），本面仅供查询、无写入口；详情中的密码、令牌与密钥已脱敏。
    </p>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.toolbar {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 12px;
}
.filter-input {
  width: 180px;
}
.filter-input-lg {
  width: 220px;
}
.filter-input-xl {
  width: 280px;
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
