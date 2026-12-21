<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  MOCK_TASKS,
  pageEntryVisible,
  TASK_TYPE_LABELS,
  tasksByStatus,
  type AsyncTaskRecord,
} from '@fleex/shared'
import { session } from '../session'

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
const tasks = ref<AsyncTaskRecord[]>(structuredClone(MOCK_TASKS))
const tab = ref<'SUCCESS' | 'FAILED'>('SUCCESS')
const success = computed(() => tasksByStatus(tasks.value, 'SUCCESS'))
const failed = computed(() => tasksByStatus(tasks.value, 'FAILED'))
const current = computed(() => (tab.value === 'SUCCESS' ? success.value : failed.value))

function download(task: AsyncTaskRecord) {
  // Mock 阶段仅呈现文件名口径；联调后经任务详情接口取 fileContent 字节下载
  ElMessage.success(`开始下载：${task.fileName ?? ''}`)
}
</script>

<template>
  <div>
    <h2>任务中心</h2>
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
    <el-table :data="current" border data-testid="omp-tasks-table">
      <el-table-column prop="id" label="任务号" width="90" />
      <el-table-column label="类型" width="150">
        <template #default="{ row }">
          {{ TASK_TYPE_LABELS[row.type as keyof typeof TASK_TYPE_LABELS] }}
        </template>
      </el-table-column>
      <el-table-column prop="dataSource" label="数据来源" min-width="240" />
      <el-table-column label="单据数" width="90">
        <template #default="{ row }">{{ row.docCount }}</template>
      </el-table-column>
      <el-table-column label="成功/失败" width="110">
        <template #default="{ row }">{{ row.successCount }} / {{ row.failureCount }}</template>
      </el-table-column>
      <el-table-column
        v-if="tab === 'FAILED'"
        prop="failureReason"
        label="失败原因"
        min-width="220"
      />
      <el-table-column v-if="tab === 'SUCCESS'" label="文件" min-width="280">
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
      <el-table-column prop="createdAtIso" label="创建时间" min-width="180" />
    </el-table>
  </div>
</template>

<style scoped>
.ops-entry {
  color: #606266;
  font-size: 14px;
  margin: 0 0 12px;
}
</style>
