<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  createOmpSourcePlatform,
  createSourcePlatformLocal,
  getApiClient,
  isRealApiMode,
  listOmpSourcePlatforms,
  MOCK_SOURCE_PLATFORMS,
  sourcePlatformFromDto,
  type SourcePlatformRecord,
  type SourceTypeCode,
  pageErrorText,
  settleFaces,
} from '@fleex/shared'
import { useDirtyFormDialog, useRequestSeq } from '@fleex/ui-shell'

/**
 * 来源平台维护（主数据簇接线包 2026-12-09，契约 OMP v1.0.13，TC-WP01-016 /
 * TC-WP02-010 来源段）：平台与 ERP 共用 SourcePlatform 一个维度（sourceType
 * 区分），是运营侧维护的全局维度（服务层审计主体 EMPLOYEE），店铺本体在
 * OMS 客户面引用其代码。real 模式接真：列表按 PLATFORM / ERP 分面读取后
 * 合并呈现、新建 POST（代码租户内唯一，撞码 409 原文）。来源维度无更新/
 * 删除动作（后端服务层仅 create/list），本页如实只提供查看与新建、不臆造
 * 编辑/删除入口。本页无独立菜单节点，经任务中心页内入口进入。
 */
const realMode = isRealApiMode()
const sources = ref<SourcePlatformRecord[]>(
  realMode ? [] : MOCK_SOURCE_PLATFORMS.map((s) => ({ ...s })),
)
const loadError = ref('')
const loadSeq = useRequestSeq()
const typeFilter = ref<SourceTypeCode | ''>('')

const filtered = computed(() =>
  typeFilter.value ? sources.value.filter((s) => s.sourceType === typeFilter.value) : sources.value,
)

async function loadRealSources() {
  try {
    const client = getApiClient()
    const isCurrent = loadSeq.begin()
    // 深挖三十一轮：平台/ERP 两面分面，一面失败另一面照常呈现
    const {
      values: [platforms, erps],
      errors,
    } = await settleFaces(
      [listOmpSourcePlatforms(client, 'PLATFORM'), listOmpSourcePlatforms(client, 'ERP')],
      [null, null],
    )
    if (!isCurrent()) return
    sources.value = [...(platforms ?? []), ...(erps ?? [])].map((dto) => sourcePlatformFromDto(dto))
    loadError.value = errors.length
      ? `来源列表加载失败：${errors.map((e) => pageErrorText(e)).join('；')}`
      : ''
  } catch (error) {
    const text = pageErrorText(error)
    loadError.value = `来源列表加载失败：${text}`
  }
}

onMounted(() => {
  if (realMode) void loadRealSources()
})

function errorText(error: unknown): string {
  return pageErrorText(error)
}

// --- 新建 ----------------------------------------------------------------------
const dialogVisible = ref(false)
const form = reactive({
  code: '',
  name: '',
  sourceType: 'PLATFORM' as SourceTypeCode,
  adapterId: '',
  authorizable: true,
})
// 深挖二十六轮：新建来源弹窗脏守卫（tracker+离开+关闭路）
const {
  markClean: markSourceClean,
  onClosed: onSourceClosed,
  beforeClose: sourceBeforeClose,
  saving: sourceSaving,
  runSaving: runSourceSaving,
  requestClose: requestCloseSource,
} = useDirtyFormDialog(() => (dialogVisible.value ? { ...form } : null), {
  leave: 'omp-source-platforms-dirty-leave-dialog',
  close: 'omp-source-platforms-dirty-close-dialog',
})

function openCreate() {
  Object.assign(form, {
    code: '',
    name: '',
    sourceType: 'PLATFORM',
    adapterId: '',
    authorizable: true,
  })
  dialogVisible.value = true
  markSourceClean()
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveCreate(...args: Parameters<typeof saveCreateInner>) {
  await runSourceSaving(async () => {
    await saveCreateInner(...args)
  })
}
async function saveCreateInner() {
  if (!form.code.trim()) return ElMessage.error('来源代码不能为空')
  if (!form.name.trim()) return ElMessage.error('来源名称不能为空')
  const input = {
    code: form.code.trim(),
    name: form.name.trim(),
    sourceType: form.sourceType,
    adapterId: form.adapterId.trim() || null,
    authorizable: form.authorizable,
  }
  if (realMode) {
    try {
      const dto = await createOmpSourcePlatform(getApiClient(), {
        code: input.code,
        name: input.name,
        sourceType: input.sourceType,
        adapterId: input.adapterId ?? undefined,
        authorizable: input.authorizable,
      })
      sources.value.push(sourcePlatformFromDto(dto))
      ElMessage.success('来源已创建')
      markSourceClean()
      dialogVisible.value = false
    } catch (error) {
      ElMessage.error(errorText(error))
    }
    return
  }
  const result = createSourcePlatformLocal(sources.value, input, `sp-${Date.now()}`)
  if (!result.ok || !result.value) return ElMessage.error(result.message)
  sources.value.push(result.value)
  ElMessage.success('来源已创建')
  markSourceClean()
  dialogVisible.value = false
}
</script>

<template>
  <div>
    <h2 class="page-title">来源平台维护</h2>
    <div class="toolbar">
      <el-select
        v-model="typeFilter"
        placeholder="全部类型"
        clearable
        class="filter-select"
        data-testid="omp-source-platforms-type-select"
      >
        <el-option label="平台" value="PLATFORM" />
        <el-option label="ERP" value="ERP" />
      </el-select>
      <el-button type="primary" data-testid="omp-source-platforms-create" @click="openCreate"
        >新建来源</el-button
      >
    </div>

    <el-alert
      v-if="loadError"
      type="error"
      :closable="false"
      :title="loadError"
      data-testid="omp-source-platforms-load-error"
      class="load-error"
    />

    <el-table :data="filtered" border data-testid="omp-source-platforms-table" empty-text="暂无符合条件的数据">
      <el-table-column prop="code" label="来源代码" min-width="160" / empty-text="暂无符合条件的数据">
      <el-table-column prop="name" label="来源名称" min-width="160" / empty-text="暂无符合条件的数据">
      <el-table-column label="类型" width="100" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ row.sourceType === 'PLATFORM' ? '平台' : 'ERP' }}</template>
      </el-table-column>
      <el-table-column label="适配器" min-width="140" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ row.adapterId ?? '-' }}</template>
      </el-table-column>
      <el-table-column label="支持授权" width="100" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ row.authorizable ? '是' : '否' }}</template>
      </el-table-column>
    </el-table>
    <p class="note">
      来源（平台/ERP）为全局维度，店铺在 OMS
      侧引用其代码建店。来源维度无更新/删除动作（后端服务层仅提供新建与列表），本页不提供编辑/删除入口。
    </p>

    <el-dialog
      v-model="dialogVisible"
      title="新建来源"
      width="480px"
      data-testid="omp-source-platforms-dialog"
      :before-close="sourceBeforeClose"
      @closed="onSourceClosed"
    >
      <el-form label-width="90px">
        <el-form-item label="来源代码">
          <el-input
            v-model="form.code"
            placeholder="租户内唯一，如 AMAZON"
            data-testid="omp-source-platforms-code-input"
          />
        </el-form-item>
        <el-form-item label="来源名称">
          <el-input v-model="form.name" data-testid="omp-source-platforms-name-input" />
        </el-form-item>
        <el-form-item label="类型">
          <el-select v-model="form.sourceType" data-testid="omp-source-platforms-form-type-select">
            <el-option label="平台" value="PLATFORM" />
            <el-option label="ERP" value="ERP" />
          </el-select>
        </el-form-item>
        <el-form-item label="适配器">
          <el-input
            v-model="form.adapterId"
            placeholder="可空"
            data-testid="omp-source-platforms-adapter-input"
          />
        </el-form-item>
        <el-form-item label="支持授权">
          <el-switch
            v-model="form.authorizable"
            data-testid="omp-source-platforms-authorizable-switch"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-source-platforms-dialog-cancel"
          @click="requestCloseSource(() => (dialogVisible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="omp-source-platforms-dialog-confirm"
          :loading="sourceSaving"
          :disabled="sourceSaving"
          @click="saveCreate"
          >创建</el-button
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
.filter-select {
  width: 140px;
}
.load-error {
  margin-bottom: 12px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-top: 10px;
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
