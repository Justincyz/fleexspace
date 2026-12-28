<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  asyncTaskFromDto,
  getApiClient,
  getOmpTask,
  listOmpTasks,
  MOCK_TASKS,
  pageEntryVisible,
  pageErrorText,
  saveBlobAsDownload,
  TASK_TYPE_LABELS,
  tasksByStatus,
  type AsyncTaskRecord,
  isRealApiMode,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealSeq = useRequestSeq()

/** §108 接线二：real 任务列表回读，下载经详情 fileContent 落盘，mock 本地同语义 */
const realMode = isRealApiMode()

const router = useRouter()

/**
 * 页内入口键可见性（后端 §58 起随 /auth/menus 下发，mock 模式本地同语义装配）：
 * 审计日志/来源平台不是菜单节点，其入口显隐以装配下发的逐键判定为准，页面不再
 * 无条件呈现（装配缺条目时回落可见，见 shared pageEntryVisible 注释）。
 */
const auditLogsVisible = computed(() =>
  pageEntryVisible(session.result?.pageEntries, 'omp.tools.audit-logs'),
)
const sourcePlatformsVisible = computed(() =>
  pageEntryVisible(session.result?.pageEntries, 'omp.tools.source-platforms'),
)

/**
 * 任务中心（共用口径组件形态）：异步任务（账单导出/费用单重新计费）提交 → 结果下载。
 * 成功/失败两页签分列，失败恒带原因（TC-WP09-006/015）；本波落 OMP 菜单入口，
 * OMS/WMS 菜单枚举内无任务中心节点，不擅自新增菜单（菜单为规格口径）。
 */
const tasks = ref<AsyncTaskRecord[]>(realMode ? [] : structuredClone(MOCK_TASKS))
const loadError = ref('')

async function loadReal() {
  const isCurrentLoadReal = loadRealSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  try {
    const dtos = await listOmpTasks(getApiClient())
    if (!isCurrentLoadReal()) return
    tasks.value = dtos.map((d) => asyncTaskFromDto(d))
    loadError.value = ''
  } catch (error) {
    if (!isCurrentLoadReal()) return
    loadError.value = `任务列表加载失败：${pageErrorText(error)}`
  }
}
onMounted(() => {
  if (realMode) void loadReal()
})
const tab = ref<'SUCCESS' | 'FAILED'>('SUCCESS')
const success = computed(() => tasksByStatus(tasks.value, 'SUCCESS'))
const failed = computed(() => tasksByStatus(tasks.value, 'FAILED'))
const current = computed(() => (tab.value === 'SUCCESS' ? success.value : failed.value))

async function download(task: AsyncTaskRecord) {
  if (realMode) {
    try {
      const detail = asyncTaskFromDto(await getOmpTask(getApiClient(), task.id))
      if (!detail.fileContent) {
        return ElMessage.error('任务详情无文件字节，无法下载（不生成空文件冒充）')
      }
      const binary = atob(detail.fileContent)
      const bytes = new Uint8Array(binary.length)
      for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i)
      saveBlobAsDownload({
        blob: new Blob([bytes], { type: 'application/octet-stream' }),
        fileName: detail.fileName ?? task.fileName ?? `task-${task.id}`,
        contentType: 'application/octet-stream',
        sizeBytes: bytes.length,
      })
      ElMessage.success(`开始下载：${task.fileName ?? ''}`)
    } catch (error) {
      loadError.value = `任务文件下载失败：${pageErrorText(error)}`
      ElMessage.error(loadError.value)
    }
    return
  }
  ElMessage.success(`开始下载：${task.fileName ?? ''}`)
}
</script>

<template>
  <div>
    <h2>任务中心</h2>
    <el-alert
      v-if="loadError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      data-testid="omp-tasks-error"
      :title="loadError"
    />
    <p class="ops-entry">
      运维处置（认领到期手动触发 / 入库单完成取消）在独立处置页进行：
      <el-button
        type="primary"
        size="small"
        data-testid="omp-tasks-ops-entry"
        @click="router.push('/tools/ops')"
        >进入运维处置</el-button
      >
    </p>
    <p v-if="auditLogsVisible" class="ops-entry">
      审计日志（登录与关键操作留痕）在独立查询页进行：
      <el-button
        type="primary"
        size="small"
        data-testid="omp-tasks-audit-logs-entry"
        @click="router.push('/tools/audit-logs')"
        >进入审计日志</el-button
      >
    </p>
    <p v-if="sourcePlatformsVisible" class="ops-entry">
      来源平台（平台/ERP 全局维度，店铺建店引用其代码）在独立维护页进行：
      <el-button
        type="primary"
        size="small"
        data-testid="omp-tasks-source-platforms-entry"
        @click="router.push('/tools/source-platforms')"
        >进入来源平台维护</el-button
      >
    </p>
    <p class="ops-entry">
      PDA 设备管理（绑定令牌签发 / 设备启停）在独立管理页进行：
      <el-button
        type="primary"
        size="small"
        data-testid="omp-tasks-pda-devices-entry"
        @click="router.push('/tools/pda-devices')"
        >进入 PDA 设备管理</el-button
      >
    </p>
    <el-tabs v-model="tab" data-testid="omp-tasks-tabs">
      <el-tab-pane
        :label="`成功（${success.length}）`"
        name="SUCCESS"
        data-testid="omp-tasks-tab-success"
      />
      <el-tab-pane
        :label="`失败（${failed.length}）`"
        name="FAILED"
        data-testid="omp-tasks-tab-failed"
      />
    </el-tabs>
    <el-table :data="current" border data-testid="omp-tasks-table" empty-text="暂无符合条件的数据">
      <el-table-column prop="id" label="任务号" width="90" / empty-text="暂无符合条件的数据">
      <el-table-column label="类型" width="150" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          {{ TASK_TYPE_LABELS[row.type as keyof typeof TASK_TYPE_LABELS] }}
        </template>
      </el-table-column>
      <el-table-column prop="dataSource" label="数据来源" min-width="240" / empty-text="暂无符合条件的数据">
      <el-table-column label="单据数" width="90" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ row.docCount }}</template>
      </el-table-column>
      <el-table-column label="成功/失败" width="110" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ row.successCount }} / {{ row.failureCount }}</template>
      </el-table-column>
      <el-table-column
        v-if="tab === 'FAILED'"
        prop="failureReason"
        label="失败原因"
        min-width="220"
      / empty-text="暂无符合条件的数据">
      <el-table-column v-if="tab === 'SUCCESS'" label="文件" min-width="280" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          <span>{{ row.fileName ?? '—' }}</span>
          <el-button
            v-if="row.fileName"
            size="small"
            link
            type="primary"
            :data-testid="`omp-tasks-row-download-${row.id}`"
            @click="download(row)"
          >
            下载
          </el-button>
        </template>
      </el-table-column>
      <el-table-column prop="createdAtIso" label="创建时间" min-width="180" / empty-text="暂无符合条件的数据">
    </el-table>
  </div>
</template>

<style scoped>
.ops-entry {
  color: var(--fs-text-secondary);
  font-size: 14px;
  margin: 0 0 12px;
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
