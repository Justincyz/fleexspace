<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  filterWarningMessagesLocal,
  formatDateTimeInTimeZone,
  getApiClient,
  getWarningMessage,
  handleWarningMessage,
  handleWarningMessageLocal,
  isRealApiMode,
  listOmpCustomers,
  listOmpEmployeeCandidates,
  listOmpWarehouses,
  listWarningMessages,
  listWarningRules,
  MOCK_WARNING_CUSTOMERS,
  MOCK_WARNING_HANDLERS,
  MOCK_WARNING_QUEUE_MESSAGES,
  MOCK_WARNING_RULES,
  MOCK_WARNING_WAREHOUSES,
  unhandleWarningMessage,
  unhandleWarningMessageLocal,
  WARNING_CONDITIONS,
  WARNING_DOC_TYPE_LABELS,
  WARNING_MESSAGE_STATUS_LABELS,
  WARNING_PUSH_STATUS_LABELS,
  WARNING_PUSH_STATUS_OPTIONS,
  warningPushStatusTagType,
  warningConditionLabel,
  warningMessageToRecord,
  type WarningMessageDto,
  type WarningMessageFilter,
  type WarningMessageStatus,
  type WarningPushStatus,
  type WarningQueueRecord,
  pageErrorText,
  settleFaces,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadDirectoriesSeq = useRequestSeq()
const loadMessagesSeq = useRequestSeq()
const openDetailSeq = useRequestSeq()

/**
 * 预警消息队列（P0009 入规格 §10.3、契约 OMP v1.0.16；前端预警包 2026-12-08）：
 * 规则命中消息的处理队列——与既有「预警消息」页（预警事件只读面）并存：
 * 本页是可处理队列（标记已处理 / 回退 + 处理人/时间留痕），事件页保持只读。
 * 筛选面与契约一致（类型 / 状态 / 处理人 / 仓库 / 客户 / 规则 / 单据号 /
 * 预警时间窗 [from, to)），状态以页签切换（全部 / 待处理 / 已处理）。
 * 「异常必有落点」：每行单据号、仓库、客户明示；详情含作业时间戳组与推送
 * 状态/失败原文（pushError 后端原文直显、不吞不改写）。波次单消息
 * （docType=WAVE_ORDER，契约 OMP v1.0.17）跨客户、无单一客户落点：
 * 客户列以占位 + 「波次跨客户」注记呈现，属正常形态、非数据缺失。
 * mock 模式以 shared 本地同源函数供数（筛选/处理闭环与服务端逐条一致）。
 */
const realMode = isRealApiMode()
const router = useRouter()

const warehouseTz =
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode)?.timeZone || 'UTC'
const fmtTime = (iso: string | null) => (iso ? formatDateTimeInTimeZone(iso, warehouseTz) : '—')

type StatusTab = 'ALL' | WarningMessageStatus
const activeTab = ref<StatusTab>('PENDING')

const filterInput = reactive<{
  warningType: string
  pushStatus: WarningPushStatus | ''
  handlerId: number | null
  warehouseId: number | null
  customerId: number | null
  ruleId: number | null
  docNo: string
  warnedFrom: string
  warnedTo: string
}>({
  warningType: '',
  pushStatus: '',
  handlerId: null,
  warehouseId: null,
  customerId: null,
  ruleId: null,
  docNo: '',
  warnedFrom: '',
  warnedTo: '',
})
const applied = reactive({ ...filterInput })

// 目录（real：目录端点；mock：演示目录与种子落点 ID 集对齐）
const ruleOptions = ref<{ id: number; name: string }[]>(
  realMode ? [] : MOCK_WARNING_RULES.map((r) => ({ id: r.id, name: r.name })),
)
const warehouseOptions = ref<{ id: number; code: string; name: string }[]>(
  realMode ? [] : MOCK_WARNING_WAREHOUSES.map((w) => ({ ...w })),
)
const customerOptions = ref<{ id: number; code: string; name: string }[]>(
  realMode ? [] : MOCK_WARNING_CUSTOMERS.map((c) => ({ ...c })),
)
const handlerOptions = ref<{ id: number; name: string }[]>(
  realMode ? [] : MOCK_WARNING_HANDLERS.map((h) => ({ ...h })),
)

const ruleNameById = computed(() => new Map(ruleOptions.value.map((r) => [r.id, r.name] as const)))
const warehouseCodeById = computed(
  () => new Map(warehouseOptions.value.map((w) => [w.id, w.code] as const)),
)
const customerCodeById = computed(
  () => new Map(customerOptions.value.map((c) => [c.id, c.code] as const)),
)

const pageError = ref('')
const mockMessages = ref<WarningMessageDto[]>(
  realMode ? [] : MOCK_WARNING_QUEUE_MESSAGES.map((m) => ({ ...m })),
)
const realRecords = ref<WarningQueueRecord[]>([])

function toRecord(dto: WarningMessageDto): WarningQueueRecord {
  return warningMessageToRecord(dto, {
    ruleNameById: ruleNameById.value,
    warehouseCodeById: warehouseCodeById.value,
    customerCodeById: customerCodeById.value,
  })
}

function buildFilter(): WarningMessageFilter {
  return {
    warningType: applied.warningType || undefined,
    pushStatus: applied.pushStatus || undefined,
    status: activeTab.value === 'ALL' ? undefined : activeTab.value,
    handlerId: applied.handlerId ?? undefined,
    warehouseId: applied.warehouseId ?? undefined,
    customerId: applied.customerId ?? undefined,
    ruleId: applied.ruleId ?? undefined,
    docNo: applied.docNo.trim() || undefined,
    warnedFrom: applied.warnedFrom || undefined,
    warnedTo: applied.warnedTo || undefined,
  }
}

const mockRecords = computed(() =>
  filterWarningMessagesLocal(mockMessages.value, buildFilter()).map(toRecord),
)
// 深挖五十八轮：后端列表端点暂无 pushStatus 参数，real 模式按已下发
// pushStatus 前端同源过滤（mock 走 filterWarningMessagesLocal 同口径）
const records = computed(() =>
  realMode
    ? realRecords.value.filter(
        (r) => !applied.pushStatus || r.pushStatus === applied.pushStatus,
      )
    : mockRecords.value,
)

function errorText(error: unknown): string {
  return pageErrorText(error)
}

async function loadDirectories() {
  const isCurrentLoadDirectories = loadDirectoriesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) return
  const client = getApiClient()
  // 深挖三十一轮：规则/仓库/客户/处理人四目录分面，单面失败不灭其余
  const {
    values: [rules, warehouses, customers, employees],
    errors,
  } = await settleFaces(
    [
      listWarningRules(client),
      listOmpWarehouses(client),
      listOmpCustomers(client),
      // 处理人候选走候选专用端点全量下发（盘点 A8，不受列表 size=200 截断）
      listOmpEmployeeCandidates(client),
    ],
    [null, null, null, null],
  )
  if (!isCurrentLoadDirectories()) return
  if (rules) ruleOptions.value = rules.map((r) => ({ id: r.id, name: r.name }))
  if (warehouses)
    warehouseOptions.value = warehouses.map((w) => ({ id: w.id, code: w.code, name: w.name }))
  if (customers)
    customerOptions.value = customers.map((c) => ({ id: c.id, code: c.code, name: c.name }))
  if (employees) handlerOptions.value = employees.map((e) => ({ id: e.id, name: e.name }))
  if (errors.length)
    pageError.value = `目录加载失败：${errors.map((e) => pageErrorText(e)).join('；')}`
}

async function loadMessages() {
  const isCurrentLoadMessages = loadMessagesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) return
  try {
    const list = await listWarningMessages(getApiClient(), buildFilter())
    if (!isCurrentLoadMessages()) return
    realRecords.value = list.map(toRecord)
  } catch (error) {
    if (!isCurrentLoadMessages()) return
    pageError.value = errorText(error)
  }
}

onMounted(async () => {
  try {
    await loadDirectories()
  } catch (error) {
    pageError.value = errorText(error)
  }
  await loadMessages()
})

function applyFilters() {
  Object.assign(applied, filterInput)
  void loadMessages()
}

function resetFilters() {
  Object.assign(filterInput, {
    warningType: '',
    pushStatus: '',
    handlerId: null,
    warehouseId: null,
    customerId: null,
    ruleId: null,
    docNo: '',
    warnedFrom: '',
    warnedTo: '',
  })
  applyFilters()
}

function onTabChange() {
  void loadMessages()
}

// ---------------------------------------------------------------------------
// 详情与处理闭环
// ---------------------------------------------------------------------------

const detailVisible = ref(false)
const detailError = ref('')
const detail = ref<WarningQueueRecord | null>(null)

async function openDetail(row: WarningQueueRecord) {
  const isCurrentOpenDetail = openDetailSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  detailError.value = ''
  detail.value = row
  detailVisible.value = true
  if (realMode) {
    try {
      detail.value = toRecord(await getWarningMessage(getApiClient(), row.id))
    } catch (error) {
      if (!isCurrentOpenDetail()) return
      detailError.value = errorText(error)
    }
  }
  if (!isCurrentOpenDetail()) return
}

async function setHandled(row: WarningQueueRecord, handled: boolean) {
  pageError.value = ''
  detailError.value = ''
  try {
    let updated: WarningMessageDto
    if (realMode) {
      updated = handled
        ? await handleWarningMessage(getApiClient(), row.id)
        : await unhandleWarningMessage(getApiClient(), row.id)
      await loadMessages()
    } else {
      const result = handled
        ? handleWarningMessageLocal(
            mockMessages.value,
            row.id,
            {
              id: 31,
              name: session.result?.profile.displayName ?? '平台管理员',
            },
            { nowIso: new Date().toISOString() },
          )
        : unhandleWarningMessageLocal(mockMessages.value, row.id)
      if (!result.ok || !result.value) {
        const text = `${pageErrorText(result)}`
        if (detailVisible.value && detail.value?.id === row.id) detailError.value = text
        else pageError.value = text
        return
      }
      updated = result.value
      mockMessages.value = mockMessages.value.map((m) => (m.id === row.id ? updated : m))
    }
    if (detail.value?.id === row.id) detail.value = toRecord(updated)
    ElMessage.success(handled ? '已标记为已处理' : '已回退为待处理')
  } catch (error) {
    const text = errorText(error)
    if (detailVisible.value && detail.value?.id === row.id) detailError.value = text
    else pageError.value = text
  }
}

/** 作业时间戳组（后端实体字段序；空值显「—」，详情内全量呈现） */
const JOB_TIME_FIELDS: { key: keyof WarningMessageDto; label: string }[] = [
  { key: 'waveAt', label: '生成波次时间' },
  { key: 'pickedAt', label: '拣货完成时间' },
  { key: 'outboundAt', label: '出库时间' },
  { key: 'onlineAt', label: '轨迹上线时间' },
  { key: 'deliveredAt', label: '签收时间' },
  { key: 'receivedAt', label: '揽收时间' },
  { key: 'countedAt', label: '清点完成时间' },
]
</script>

<template>
  <section class="warning-queue">
    <header class="page-head">
      <div>
        <h2>预警消息</h2>
        <p class="hint">
          规则命中消息的处理队列（规格
          §10.3）：每条消息绑定单据、仓库与客户（异常必有落点；波次单消息跨客户、客户为空属正常形态）；处理后留处理人/时间痕，回退清空。只读事件面见「预警消息（事件）」页。
        </p>
      </div>
      <div class="head-actions">
        <el-button
          data-testid="omp-warning-queue-rules-link"
          @click="router.push('/system/alert-settings')"
        >
          预警设置
        </el-button>
        <el-button
          data-testid="omp-warning-queue-events-link"
          @click="router.push('/system/alert-messages')"
        >
          预警事件（只读）
        </el-button>
      </div>
    </header>

    <el-tabs v-model="activeTab" data-testid="omp-warning-queue-tabs" @tab-change="onTabChange">
      <el-tab-pane label="全部" name="ALL" />
      <el-tab-pane label="待处理" name="PENDING" />
      <el-tab-pane label="已处理" name="HANDLED" />
    </el-tabs>

    <el-form :inline="true" class="filters">
      <el-form-item label="类型">
        <el-select
          v-model="filterInput.warningType"
          clearable
          placeholder="全部"
          style="width: 210px"
          data-testid="omp-warning-queue-type-select"
        >
          <el-option
            v-for="meta in WARNING_CONDITIONS"
            :key="meta.code"
            :label="meta.label"
            :value="meta.code"
          />
          <el-option label="测试消息" value="TEST" />
        </el-select>
      </el-form-item>
      <el-form-item label="推送状态">
        <el-select
          v-model="filterInput.pushStatus"
          clearable
          placeholder="全部"
          style="width: 140px"
          data-testid="omp-warning-queue-push-status-select"
        >
          <el-option
            v-for="opt in WARNING_PUSH_STATUS_OPTIONS"
            :key="opt.value"
            :label="opt.label"
            :value="opt.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="处理人">
        <el-select
          v-model="filterInput.handlerId"
          clearable
          placeholder="全部"
          style="width: 150px"
          data-testid="omp-warning-queue-handler-select"
        >
          <el-option v-for="h in handlerOptions" :key="h.id" :label="h.name" :value="h.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="仓库">
        <el-select
          v-model="filterInput.warehouseId"
          clearable
          placeholder="全部"
          style="width: 180px"
          data-testid="omp-warning-queue-warehouse-select"
        >
          <el-option
            v-for="w in warehouseOptions"
            :key="w.id"
            :label="`${w.code} ${w.name}`"
            :value="w.id"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="客户">
        <el-select
          v-model="filterInput.customerId"
          clearable
          placeholder="全部"
          style="width: 180px"
          data-testid="omp-warning-queue-customer-select"
        >
          <el-option
            v-for="c in customerOptions"
            :key="c.id"
            :label="`${c.code} ${c.name}`"
            :value="c.id"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="规则">
        <el-select
          v-model="filterInput.ruleId"
          clearable
          placeholder="全部"
          style="width: 190px"
          data-testid="omp-warning-queue-rule-select"
        >
          <el-option v-for="r in ruleOptions" :key="r.id" :label="r.name" :value="r.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="单据号">
        <el-input
          v-model="filterInput.docNo"
          placeholder="精确匹配"
          style="width: 170px"
          data-testid="omp-warning-queue-docno-input"
        />
      </el-form-item>
      <el-form-item label="预警时间">
        <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
        <div data-testid="omp-warning-queue-from-picker">
          <el-date-picker
            v-model="filterInput.warnedFrom"
            type="datetime"
            placeholder="起（含）"
            value-format="YYYY-MM-DDTHH:mm:ssZ"
            style="width: 200px"
          />
        </div>
        <span class="range-sep">至</span>
        <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
        <div data-testid="omp-warning-queue-to-picker">
          <el-date-picker
            v-model="filterInput.warnedTo"
            type="datetime"
            placeholder="止（不含）"
            value-format="YYYY-MM-DDTHH:mm:ssZ"
            style="width: 200px"
          />
        </div>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" data-testid="omp-warning-queue-query" @click="applyFilters">
          查询
        </el-button>
        <el-button data-testid="omp-warning-queue-reset" @click="resetFilters">重置</el-button>
      </el-form-item>
    </el-form>

    <el-alert
      v-if="pageError"
      :title="pageError"
      type="error"
      show-icon
      data-testid="omp-warning-queue-error"
    />

    <el-table :data="records" border data-testid="omp-warning-queue-table" empty-text="暂无符合条件的数据">
      <el-table-column label="预警时间" width="170">
        <template #default="{ row }">{{ fmtTime(row.warnedAt) }}</template>
      </el-table-column>
      <el-table-column label="类型" min-width="150">
        <template #default="{ row }">{{ warningConditionLabel(row.warningType) }}</template>
      </el-table-column>
      <el-table-column label="单据号" min-width="170">
        <template #default="{ row }">
          <span class="doc-no">{{ row.docNo }}</span>
          <span class="doc-type">{{ WARNING_DOC_TYPE_LABELS[row.docType] ?? row.docType }}</span>
        </template>
      </el-table-column>
      <el-table-column label="仓库" min-width="120">
        <template #default="{ row }">{{ row.warehouseCode ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="客户" min-width="120">
        <template #default="{ row }">
          <template v-if="row.docType === 'WAVE_ORDER'">
            —
            <span class="cross-customer">波次跨客户</span>
          </template>
          <template v-else>{{ row.customerCode ?? '—' }}</template>
        </template>
      </el-table-column>
      <el-table-column label="规则" min-width="150">
        <template #default="{ row }">{{ row.ruleName ?? `规则 #${row.ruleId}` }}</template>
      </el-table-column>
      <el-table-column prop="summary" label="摘要" min-width="240" show-overflow-tooltip />
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag :type="row.status === 'HANDLED' ? 'success' : 'warning'" size="small">
            {{ WARNING_MESSAGE_STATUS_LABELS[row.status] }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="推送状态" width="100">
        <template #default="{ row }">
          <el-tag :type="warningPushStatusTagType(row.pushStatus)" size="small">
            {{ WARNING_PUSH_STATUS_LABELS[row.pushStatus] }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="处理人" min-width="130">
        <template #default="{ row }">
          {{ row.handlerName ?? '—' }}
          <span v-if="row.handledAt" class="handled-at">{{ fmtTime(row.handledAt) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="210" fixed="right">
        <template #default="{ row }">
          <el-button
            size="small"
            :data-testid="`omp-warning-queue-row-detail-${row.id}`"
            @click="openDetail(row)"
          >
            详情
          </el-button>
          <el-button
            v-if="row.status === 'PENDING'"
            size="small"
            type="primary"
            :data-testid="`omp-warning-queue-row-handle-${row.id}`"
            @click="setHandled(row, true)"
          >
            标记已处理
          </el-button>
          <el-button
            v-else
            size="small"
            :data-testid="`omp-warning-queue-row-unhandle-${row.id}`"
            @click="setHandled(row, false)"
          >
            回退待处理
          </el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-drawer
      v-model="detailVisible"
      title="预警消息详情"
      size="520px"
      data-testid="omp-warning-queue-detail-drawer"
    >
      <el-alert
        v-if="detailError"
        :title="detailError"
        type="error"
        show-icon
        data-testid="omp-warning-queue-detail-error"
      />
      <div v-if="detail" data-testid="omp-warning-queue-detail">
        <el-descriptions :column="1" border>
          <el-descriptions-item label="类型">
            {{ warningConditionLabel(detail.warningType) }}
          </el-descriptions-item>
          <el-descriptions-item label="状态">
            {{ WARNING_MESSAGE_STATUS_LABELS[detail.status] }}
          </el-descriptions-item>
          <el-descriptions-item label="单据号">{{ detail.docNo }}</el-descriptions-item>
          <el-descriptions-item label="单据类型">
            {{ WARNING_DOC_TYPE_LABELS[detail.docType] ?? detail.docType }}
          </el-descriptions-item>
          <el-descriptions-item label="仓库">{{
            detail.warehouseCode ?? '—'
          }}</el-descriptions-item>
          <el-descriptions-item label="客户">
            {{
              detail.docType === 'WAVE_ORDER'
                ? '—（波次跨客户，无单一客户落点）'
                : (detail.customerCode ?? '—')
            }}
          </el-descriptions-item>
          <el-descriptions-item label="规则">
            {{ detail.ruleName ?? `规则 #${detail.ruleId}` }}
          </el-descriptions-item>
          <el-descriptions-item label="摘要">{{ detail.summary }}</el-descriptions-item>
          <el-descriptions-item label="预警时间">{{
            fmtTime(detail.warnedAt)
          }}</el-descriptions-item>
          <el-descriptions-item
            v-for="field in JOB_TIME_FIELDS"
            :key="field.key"
            :label="field.label"
          >
            {{ fmtTime(detail[field.key] as string | null) }}
          </el-descriptions-item>
          <el-descriptions-item label="推送状态">
            <el-tag :type="warningPushStatusTagType(detail.pushStatus)" size="small">
              {{ WARNING_PUSH_STATUS_LABELS[detail.pushStatus] }}
            </el-tag>
            <span v-if="detail.pushStatus === 'SENDING'" class="cross-customer">
              已认领发送中，发送完成自动转为已推送/推送失败
            </span>
          </el-descriptions-item>
          <el-descriptions-item label="推送时间">{{
            fmtTime(detail.pushedAt)
          }}</el-descriptions-item>
          <el-descriptions-item v-if="detail.pushError" label="推送失败原文">
            <span class="push-error">{{ detail.pushError }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="处理人">{{
            detail.handlerName ?? '—'
          }}</el-descriptions-item>
          <el-descriptions-item label="处理时间">{{
            fmtTime(detail.handledAt)
          }}</el-descriptions-item>
        </el-descriptions>
        <div class="detail-actions">
          <el-button
            v-if="detail.status === 'PENDING'"
            type="primary"
            data-testid="omp-warning-queue-detail-handle"
            @click="setHandled(detail, true)"
          >
            标记已处理
          </el-button>
          <el-button
            v-else
            data-testid="omp-warning-queue-detail-unhandle"
            @click="setHandled(detail, false)"
          >
            回退待处理
          </el-button>
        </div>
      </div>
    </el-drawer>
  </section>
</template>

<style scoped>
.warning-queue {
  display: flex;
  flex-direction: column;
  gap: 10px;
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
.filters {
  row-gap: 4px;
}
.range-sep {
  margin: 0 6px;
  color: var(--el-text-color-secondary);
}
.doc-no {
  font-weight: 600;
}
.doc-type {
  margin-left: 6px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.handled-at {
  display: block;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.cross-customer {
  display: block;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.push-error {
  color: var(--el-color-danger);
  word-break: break-all;
}
.detail-actions {
  margin-top: 16px;
  display: flex;
  justify-content: flex-end;
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
