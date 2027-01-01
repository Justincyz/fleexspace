<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import {
  createDirtyTracker,
  formatDashboardValue,
  type DashboardConfig,
  type DashboardConfigItem,
  type DashboardFieldCatalog,
  type DashboardFieldDef,
  type DashboardValues,
  pageErrorText,
} from '@fleex/shared'
import { useDirtyDialogClose, useDirtyLeaveGuard, useRequestSeq } from '@fleex/ui-shell'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadSeq = useRequestSeq()

/**
 * B5 看板自定义勾选 UI（D0017 / P0017 规格 §9.2，backend/README §91）：
 * 字段目录后端全量备齐（47 字段按适用端过滤），前端按 key 一一映射
 * 渲染卡片；客户/账号在 UI 勾选显隐、排序、调可配参数，保存后按
 * 配置取值呈现。公式口径随字段定义明示（卡片注 + 勾选表公式列）；
 * 人效 NOT_COLLECTED 明示「未采集」不臆造。real/mock 由父页注入
 * 三面函数（fields/config/save/values），本组件不自维护字段集。
 */
const props = defineProps<{
  /** testid 前缀：omp / oms / wms */
  prefix: string
  /** 范围说明（全租户 / 本客户 / 当前仓库） */
  scopeLabel: string
  /** 归属键变化（切仓/切账号）时重拉 */
  ownerKey: string
  fetchFields: () => Promise<DashboardFieldCatalog>
  fetchConfig: () => Promise<DashboardConfig>
  saveConfig: (items: DashboardConfigItem[]) => Promise<DashboardConfig>
  fetchValues: () => Promise<DashboardValues>
}>()

const fields = ref<DashboardFieldDef[]>([])
const config = ref<DashboardConfig | null>(null)
const values = ref<DashboardValues | null>(null)
const error = ref('')
const customizeOpen = ref(false)
const draft = ref<DashboardConfigItem[]>([])
const saving = ref(false)
/** 深挖三十轮：目录/配置加载成功才允许自定义，防空目录保存覆盖服务端配置（移植 OMP 守卫） */
const loaded = ref(false)

// 深挖二十二轮：自定义勾选脏守卫——基线为 openCustomize 展开归一后的
// draft（全字段补行/sortOrder 重编/params 默认合并），归一本身不算修改；
// draft 行序即呈现序，数组顺序敏感（上移/下移致脏）
const customizeDirtyTracker = createDirtyTracker<unknown>(null)
const isCustomizeDirty = () => customizeDirtyTracker.isDirty(draft.value)
useDirtyLeaveGuard(
  () => customizeOpen.value && isCustomizeDirty(),
  `${props.prefix}-dashboard-customize-dirty-leave-dialog`,
)
// 深挖二十四轮：关闭路（X/ESC/遮罩/取消）与离开守卫共用裸判定，保存中不关
const { beforeClose: customizeBeforeClose, requestClose: requestCloseCustomize } =
  useDirtyDialogClose(isCustomizeDirty, `${props.prefix}-dashboard-customize-dirty-close-dialog`, {
    busy: () => saving.value,
  })

const fieldByKey = computed(() => new Map(fields.value.map((f) => [f.key, f])))
const categories = computed(() => {
  const seen = new Map<string, string>()
  for (const f of fields.value) seen.set(f.category, f.categoryLabel)
  return [...seen.entries()].map(([code, label]) => ({ code, label }))
})

function errorText(e: unknown): string {
  return pageErrorText(e)
}

async function load() {
  const isCurrentLoad = loadSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  error.value = ''
  loaded.value = false
  // 深挖三十轮：三路分面赋值——values 失败不拖死 fields/config，
  // fields/config 任一失败则 loaded 不立（自定义禁用，防空保存覆盖）
  const errors: string[] = []
  const [catalog, cfg, vals] = await Promise.all([
    props.fetchFields().catch((e: unknown) => {
      errors.push(`字段目录加载失败：${errorText(e)}`)
      return null
    }),
    props.fetchConfig().catch((e: unknown) => {
      errors.push(`看板配置加载失败：${errorText(e)}`)
      return null
    }),
    props.fetchValues().catch((e: unknown) => {
      errors.push(`看板取值加载失败：${errorText(e)}`)
      return null
    }),
  ])
  if (!isCurrentLoad()) return
  if (catalog) fields.value = catalog.fields
  if (cfg) config.value = cfg
  if (vals) values.value = vals
  loaded.value = catalog !== null && cfg !== null
  error.value = errors.join('；')
}

function openCustomize() {
  if (!loaded.value) return
  // 草稿 = 目录全字段 × 当前配置（未在配置内的字段补隐藏行，可勾选加入）
  const saved = new Map((config.value?.items ?? []).map((i) => [i.key, i]))
  draft.value = fields.value
    .slice()
    .sort((a, b) => {
      const sa = saved.get(a.key)?.sortOrder ?? a.defaultSortOrder + 10000
      const sb = saved.get(b.key)?.sortOrder ?? b.defaultSortOrder + 10000
      return sa - sb
    })
    .map((f, idx) => {
      const item = saved.get(f.key)
      return {
        key: f.key,
        visible: item?.visible ?? false,
        sortOrder: idx,
        params: {
          ...(item?.params ?? {}),
          // INTEGER 参数归一为数字：目录默认值/回读值可为字符串，
          // el-input-number 渲染期会 emit Number(...) 回写 draft，
          // 不在基线前归一则打开即假脏（仿 PricingView 方案预填先例）
          ...Object.fromEntries(
            f.configurableParams.map((p) => {
              const raw = item?.params?.[p.name] ?? p.defaultValue
              return [p.name, p.type === 'INTEGER' ? Number(raw) : raw]
            }),
          ),
        },
      }
    })
  customizeOpen.value = true
  customizeDirtyTracker.markClean(draft.value)
}

function moveDraft(index: number, delta: number) {
  const next = index + delta
  if (next < 0 || next >= draft.value.length) return
  const rows = draft.value.slice()
  const [row] = rows.splice(index, 1)
  rows.splice(next, 0, row)
  draft.value = rows.map((r, i) => ({ ...r, sortOrder: i }))
}

async function saveCustomize() {
  if (!loaded.value || !config.value || !fields.value.length) {
    error.value = '看板尚未加载成功，已拦截保存（防空目录覆盖自定义配置）'
    return
  }
  saving.value = true
  error.value = ''
  try {
    config.value = await props.saveConfig(draft.value.map((r, i) => ({ ...r, sortOrder: i })))
    customizeDirtyTracker.markClean(draft.value)
    customizeOpen.value = false
    // 深挖三十轮：保存已落服务端后取值回读失败单独明示，不冒充保存失败
    try {
      values.value = await props.fetchValues()
    } catch (e) {
      error.value = `看板配置已保存、取值刷新失败请手动刷新：${errorText(e)}`
    }
  } catch (e) {
    error.value = errorText(e)
  } finally {
    saving.value = false
  }
}

onMounted(load)
watch(
  () => props.ownerKey,
  () => void load(),
)
</script>

<template>
  <el-card class="dashboard-card" :data-testid="`${prefix}-dashboard-board`">
    <template #header>
      <div class="board-header">
        <span>自定义看板（{{ scopeLabel }}）</span>
        <span class="muted" :data-testid="`${prefix}-dashboard-customized-note`">
          {{ config?.customized ? '已按自定义勾选呈现' : '目录默认勾选，可自定义' }}
        </span>
        <el-button
          size="small"
          type="primary"
          :disabled="!loaded"
          :data-testid="`${prefix}-dashboard-customize-open`"
          @click="openCustomize"
        >
          自定义字段
        </el-button>
      </div>
    </template>
    <el-alert
      v-if="error"
      type="error"
      show-icon
      class="warning"
      :title="error"
      :data-testid="`${prefix}-dashboard-error`"
    />
    <div class="board-grid">
      <div
        v-for="row in values?.values ?? []"
        :key="row.key"
        class="board-cell"
        :data-testid="`${prefix}-dashboard-field-${row.key}`"
      >
        <div class="stat-label">
          {{ row.name }}
          <el-tag v-if="row.valueStatus === 'NOT_COLLECTED'" size="small" type="info">
            未采集
          </el-tag>
          <el-tag v-if="row.anomaly" size="small" type="danger">负值异常</el-tag>
        </div>
        <div class="stat-value">{{ formatDashboardValue(row) }}</div>
        <div class="muted formula-note">
          {{ fieldByKey.get(row.key)?.formula }}
          <span v-if="row.note">（{{ row.note }}）</span>
        </div>
      </div>
      <p
        v-if="values && !values.values.length"
        class="muted"
        :data-testid="`${prefix}-dashboard-empty`"
      >
        未勾选任何字段，点击「自定义字段」选择要看的指标
      </p>
    </div>

    <el-dialog
      v-model="customizeOpen"
      title="自定义看板字段（勾选显隐 / 排序 / 参数）"
      width="860px"
      :data-testid="`${prefix}-dashboard-customize-dialog`"
      :before-close="customizeBeforeClose"
    >
      <div v-for="cat in categories" :key="cat.code" class="cat-block">
        <div class="cat-title">{{ cat.label }}</div>
        <div
          v-for="(item, index) in draft.filter((d) => fieldByKey.get(d.key)?.category === cat.code)"
          :key="item.key"
          class="draft-row"
          :data-testid="`${prefix}-dashboard-draft-${item.key}`"
        >
          <el-checkbox
            v-model="item.visible"
            :data-testid="`${prefix}-dashboard-draft-visible-${item.key}`"
          >
            {{ fieldByKey.get(item.key)?.name }}（{{ fieldByKey.get(item.key)?.unit }}）
          </el-checkbox>
          <span
            v-for="param in fieldByKey.get(item.key)?.configurableParams ?? []"
            :key="param.name"
            class="param-cell"
          >
            <label>{{ param.label }}</label>
            <el-select
              v-if="param.type === 'ENUM'"
              v-model="item.params![param.name]"
              size="small"
              class="param-select"
              :data-testid="`${prefix}-dashboard-draft-param-${item.key}-${param.name}`"
            >
              <el-option label="已产生" value="INCURRED" />
              <el-option label="已结算（已出账）" value="SETTLED" />
            </el-select>
            <el-input-number
              v-else
              v-model="item.params![param.name] as number"
              size="small"
              :min="1"
              class="param-number"
              :data-testid="`${prefix}-dashboard-draft-param-${item.key}-${param.name}`"
            />
          </span>
          <span class="draft-actions">
            <el-button
              size="small"
              :data-testid="`${prefix}-dashboard-draft-up-${item.key}`"
              @click="moveDraft(draft.indexOf(item), -1)"
            >
              上移
            </el-button>
            <el-button
              size="small"
              :data-testid="`${prefix}-dashboard-draft-down-${item.key}`"
              @click="moveDraft(draft.indexOf(item), 1)"
            >
              下移
            </el-button>
          </span>
          <span class="muted formula-note">{{ fieldByKey.get(item.key)?.formula }}</span>
          <span v-show="false">{{ index }}</span>
        </div>
      </div>
      <template #footer>
        <el-button
          :data-testid="`${prefix}-dashboard-customize-cancel`"
          @click="requestCloseCustomize(() => (customizeOpen = false))"
        >
          取消
        </el-button>
        <el-button
          type="primary"
          :loading="saving"
          :data-testid="`${prefix}-dashboard-customize-save`"
          @click="saveCustomize"
        >
          保存勾选
        </el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<style scoped>
.dashboard-card {
  margin-bottom: 16px;
}
.board-header {
  display: flex;
  align-items: center;
  gap: 12px;
}
.board-header .muted {
  flex: 1;
}
.warning {
  margin-bottom: 12px;
}
.board-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
}
.stat-label {
  color: var(--fs-text-secondary);
  font-size: 13px;
}
.stat-value {
  font-size: 24px;
  font-weight: 600;
  margin: 6px 0 4px;
  word-break: break-all;
}
.muted {
  color: var(--fs-text-secondary);
  font-size: 13px;
}
.formula-note {
  line-height: 1.5;
}
.cat-block {
  margin-bottom: 14px;
}
.cat-title {
  font-weight: 600;
  margin-bottom: 6px;
}
.draft-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  padding: 4px 0;
  border-bottom: 1px dashed var(--fs-divider);
}
.param-cell {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
}
.param-select {
  width: 150px;
}
.param-number {
  width: 120px;
}
.draft-actions {
  display: inline-flex;
  gap: 6px;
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

/* WMS 扫码站（设计语言：大输入/大点击目标/结果大字，行高52） */
.station,.scan-row,.gate-form{font-size:15px}
.station .el-input__wrapper,.scan-row .el-input__wrapper,.gate-form .el-input__wrapper{min-height:52px;border-radius:14px!important}
.station .el-input__inner,.scan-row .el-input__inner{font-size:18px;font-weight:600;letter-spacing:.02em}
.station .el-button,.scan-row .el-button,.bottom-bar .el-button{min-height:48px;padding:0 24px;font-size:15px}
.progress{font-size:17px;font-weight:700;color:var(--fs-navy-900);font-variant-numeric:tabular-nums}
.result-panel{background:#e6f4ec;border:1px solid #bfe3cf;color:var(--fs-success);padding:14px 18px;font-weight:600}
.blocker{color:var(--fs-exception);font-weight:700}
.bottom-bar{position:sticky;bottom:0;background:rgb(255 255 255/92%);backdrop-filter:blur(var(--fs-glass-blur));padding:12px 0;z-index:5}
.line-location{font-weight:700;color:var(--fs-navy-900)}
</style>
