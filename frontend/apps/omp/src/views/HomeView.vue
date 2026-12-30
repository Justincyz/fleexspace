<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  isForbiddenError,
  dateInTimeZone,
  defaultHomeRange,
  formatDateTimeInTimeZone,
  formatMoney,
  getApiClient,
  dashboardConfigLocal,
  dashboardFieldsLocal,
  dashboardValuesLocal,
  getOmpDashboardConfig,
  getOmpDashboardFields,
  getOmpDashboardValues,
  getOmpHomeRange,
  getOmpHomeSummary,
  saveDashboardConfigLocal,
  saveOmpDashboardConfig,
  isRealApiMode,
  ompHomeRangeLocal,
  ompHomeSummaryLocal,
  resolveDisplayTimeZone,
  type HomeFeeCaliber,
  type HomeRangeSummary,
  type OmpHomeSummary,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import DashboardBoard from '../components/DashboardBoard.vue'
import { session } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRangeSeq = useRequestSeq()

/**
 * OMP 首页看板（WP-10 盘点 #2/#3/#4，backend/README §81）：四卡真实数 +
 * 库存两值（可用 SKU = 有可用库存的 SKU 数、在库总数不含在途，口径名
 * 随响应呈现、与 OMS 同名不同义分开命名）。范围 = 全租户（OMP 无仓库
 * 切换壳，卡上标注）；real 走 GET /api/omp/home/summary（契约 OMP
 * v1.0.30），供数失败错误原文落 omp-home-summary-error、数值呈现 '—'
 * 不回落演示数据；mock 走本地引擎同语义同口径。
 * 区间单量/费用卡（D0016，盘点 #6/#7，backend/README §82）：自定义
 * 区间默认近 7 日、单量出/入库双值、费用逐币种单列且默认已产生，
 * 已结算切换入口保留；real 首拉省略起止由服务端定界并回填选择器。
 */
const realMode = isRealApiMode()
const warehouse = computed(() =>
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode),
)
const customer = computed(() =>
  session.result?.customers.find((c) => c.code === session.currentCustomerCode),
)
const warehouseTz = computed(() => resolveDisplayTimeZone(warehouse.value?.timeZone))
const nowInWarehouseTz = computed(() =>
  warehouse.value
    ? formatDateTimeInTimeZone(new Date().toISOString(), warehouseTz.value.timeZone)
    : '-',
)

const realSummary = ref<OmpHomeSummary | null>(null)
const summaryError = ref('')
/** 首页数据面无权限（B16② 403）：整页明示无权限，不以供数错误呈现 */
const forbidden = ref(false)
const summary = computed<OmpHomeSummary | null>(() =>
  realMode ? realSummary.value : ompHomeSummaryLocal(),
)

const initialRange = defaultHomeRange(
  dateInTimeZone(new Date().toISOString(), Intl.DateTimeFormat().resolvedOptions().timeZone),
)
const rangeValue = ref<[string, string]>([initialRange.from, initialRange.to])
const feeCaliber = ref<HomeFeeCaliber>('INCURRED')
const realRange = ref<HomeRangeSummary | null>(null)
const mockRange = ref<HomeRangeSummary>(
  ompHomeRangeLocal({ ...initialRange, feeCaliber: feeCaliber.value }),
)
const rangeError = ref('')
const rangeSummary = computed<HomeRangeSummary | null>(() =>
  realMode ? realRange.value : mockRange.value,
)

async function loadRange(initial = false) {
  const isCurrentLoadRange = loadRangeSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  // 深挖二十八轮：forbidden 每次 load 重置，权限恢复后重查不残留横幅
  forbidden.value = false
  rangeError.value = ''
  try {
    if (realMode) {
      realRange.value = await getOmpHomeRange(
        getApiClient(),
        initial
          ? { feeCaliber: feeCaliber.value }
          : { from: rangeValue.value[0], to: rangeValue.value[1], feeCaliber: feeCaliber.value },
      )
      rangeValue.value = [realRange.value.from, realRange.value.to]
    } else {
      mockRange.value = ompHomeRangeLocal({
        from: rangeValue.value[0],
        to: rangeValue.value[1],
        feeCaliber: feeCaliber.value,
      })
    }
    if (!isCurrentLoadRange()) return
  } catch (error) {
    if (!isCurrentLoadRange()) return
    if (isForbiddenError(error)) forbidden.value = true
    rangeError.value = pageErrorText(error)
  }
}

function resetRange() {
  const next = defaultHomeRange(
    dateInTimeZone(new Date().toISOString(), Intl.DateTimeFormat().resolvedOptions().timeZone),
  )
  rangeValue.value = [next.from, next.to]
  feeCaliber.value = 'INCURRED'
  void loadRange(true)
}

const todos = computed(() => {
  const items: string[] = []
  const s = summary.value
  if (!s) return items
  if (s.pendingReviewProductCount > 0) {
    items.push(`待审核产品 ${s.pendingReviewProductCount} 个（产品管理 → 产品审核）`)
  }
  if (s.customerPending > 0) {
    items.push(`待激活客户 ${s.customerPending} 个（客户管理）`)
  }
  if (s.customerDisabled > 0) {
    items.push(`已停用客户 ${s.customerDisabled} 个（在途作业不受停用冻结，见规格 §8.3）`)
  }
  return items
})

// B5 自定义看板（D0017）：real 走契约 OMP v1.0.36 三面，mock 本地引擎同语义
const boardFetchFields = () =>
  realMode ? getOmpDashboardFields(getApiClient()) : Promise.resolve(dashboardFieldsLocal('OMP'))
const boardFetchConfig = () =>
  realMode
    ? getOmpDashboardConfig(getApiClient())
    : Promise.resolve(dashboardConfigLocal('OMP', 'TENANT'))
const boardSaveConfig = (items: Parameters<typeof saveOmpDashboardConfig>[1]) =>
  realMode
    ? saveOmpDashboardConfig(getApiClient(), items)
    : Promise.resolve(saveDashboardConfigLocal('OMP', 'TENANT', items))
const boardFetchValues = () =>
  realMode
    ? getOmpDashboardValues(getApiClient())
    : Promise.resolve(dashboardValuesLocal('OMP', 'TENANT'))

onMounted(async () => {
  void loadRange(true)
  if (!realMode) return
  forbidden.value = false
  try {
    realSummary.value = await getOmpHomeSummary(getApiClient())
  } catch (error) {
    if (isForbiddenError(error)) forbidden.value = true
    summaryError.value = pageErrorText(error)
  }
})
</script>

<template>
  <div>
    <h2 class="page-title">首页看板</h2>
    <el-alert
      v-if="summaryError && !forbidden"
      type="error"
      show-icon
      class="warning"
      :title="summaryError"
      data-testid="omp-home-summary-error"
    />
    <el-alert
      v-if="forbidden"
      type="error"
      show-icon
      class="fs-no-permission"
      title="无首页看板权限：当前账号未授予首页节点，数据面已由服务端拦截（403）。请联系管理员授予权限。"
      data-testid="omp-home-forbidden"
    />
    <p class="scope-note" data-testid="omp-home-scope-note">
      统计范围：全租户（OMP 无仓库切换壳，仓库为筛选维度）
    </p>
    <el-row :gutter="16" class="stat-row">
      <el-col :span="6">
        <el-card class="stat-card" data-testid="omp-home-customer-card">
          <div class="stat-label">客户总数</div>
          <div class="stat-value">{{ summary?.customerTotal ?? '—' }}</div>
          <div class="muted">
            可用 {{ summary?.customerActive ?? '—' }} · 待激活
            {{ summary?.customerPending ?? '—' }} · 停用 {{ summary?.customerDisabled ?? '—' }}
          </div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card class="stat-card" data-testid="omp-home-warehouse-card">
          <div class="stat-label">仓库 / 库区 / 库位</div>
          <div class="stat-value">{{ summary?.warehouseTotal ?? '—' }}</div>
          <div class="muted">
            启用仓库 {{ summary?.warehouseEnabled ?? '—' }} · 库区
            {{ summary?.zoneTotal ?? '—' }}（启用 {{ summary?.zoneEnabled ?? '—' }}）· 库位
            {{ summary?.locationTotal ?? '—' }}（启用 {{ summary?.locationEnabled ?? '—' }}）
          </div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card class="stat-card" data-testid="omp-home-pending-review-card">
          <div class="stat-label">待审核产品</div>
          <div class="stat-value" :class="{ 'is-exception': (summary?.pendingReviewProductCount ?? 0) > 0 }">{{ summary?.pendingReviewProductCount ?? '—' }}</div>
          <div class="muted">免审客户产品直接生效，不入此数</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card class="stat-card" data-testid="omp-home-employee-card">
          <div class="stat-label">员工账号</div>
          <div class="stat-value">{{ summary?.employeeTotal ?? '—' }}</div>
          <div class="muted">启用 {{ summary?.employeeEnabled ?? '—' }} · OMP/WMS 共用账号体系</div>
        </el-card>
      </el-col>
    </el-row>
    <el-row :gutter="16" class="stat-row">
      <el-col :span="12">
        <el-card class="stat-card" data-testid="omp-home-available-sku-card">
          <div class="stat-label">
            {{ summary?.availableSkuCaliber ?? '有可用库存的SKU数（全租户）' }}
          </div>
          <div class="stat-value">{{ summary?.availableSkuCount ?? '—' }}</div>
          <div class="muted">与 OMS「可用 SKU = 已审核在册产品数」同名不同义</div>
        </el-card>
      </el-col>
      <el-col :span="12">
        <el-card class="stat-card" data-testid="omp-home-stock-total-card">
          <div class="stat-label">
            {{ summary?.stockInWarehouseCaliber ?? '在库总数（不含在途，全租户）' }}
          </div>
          <div class="stat-value">{{ summary?.stockInWarehouseTotal ?? '—' }}</div>
          <div class="muted">可用 + 锁定（含次品）；与 OMS 含在途口径不同</div>
        </el-card>
      </el-col>
    </el-row>
    <el-row :gutter="16" class="stat-row">
      <el-col :span="24">
        <el-card class="stat-card" data-testid="omp-home-range-card">
          <template #header>区间单量与费用（全租户）</template>
          <div class="range-controls">
            <div data-testid="omp-home-range-picker">
              <el-date-picker
                v-model="rangeValue"
                type="daterange"
                value-format="YYYY-MM-DD"
                range-separator="至"
                start-placeholder="开始日期"
                end-placeholder="结束日期"
                :clearable="false"
              />
            </div>
            <el-select
              v-model="feeCaliber"
              class="fee-caliber-select"
              data-testid="omp-home-range-fee-caliber-select"
            >
              <el-option label="已产生" value="INCURRED" />
              <el-option label="已结算（已出账）" value="SETTLED" />
            </el-select>
            <el-button type="primary" data-testid="omp-home-range-query" @click="loadRange()">
              查询
            </el-button>
            <el-button data-testid="omp-home-range-reset" @click="resetRange">近 7 日</el-button>
          </div>
          <el-alert
            v-if="rangeError"
            type="error"
            show-icon
            class="warning"
            :title="rangeError"
            data-testid="omp-home-range-error"
          />
          <div class="range-values">
            <p data-testid="omp-home-range-inbound-count">
              入库单量：{{ rangeSummary?.inboundOrderCount ?? '—' }} 单
            </p>
            <p data-testid="omp-home-range-outbound-count">
              出库单量：{{ rangeSummary?.outboundOrderCount ?? '—' }} 单
            </p>
            <div data-testid="omp-home-range-fees">
              <p class="range-fee-title">
                {{ rangeSummary?.feeCaliberLabel ?? '已产生费用' }}（逐币种单列，不折算）
              </p>
              <p
                v-for="row in rangeSummary?.feesByCurrency ?? []"
                :key="row.currency"
                :data-testid="`omp-home-range-fee-${row.currency}`"
              >
                {{ formatMoney(row.amount) }} {{ row.currency }}（{{ row.documentCount }} 笔）
              </p>
              <p
                v-if="rangeSummary && !rangeSummary.feesByCurrency.length"
                class="muted"
                data-testid="omp-home-range-fees-empty"
              >
                暂无费用
              </p>
            </div>
          </div>
          <p class="muted">
            单量按创建时间；费用按业务日期。当前按服务端日期归日，仓库当地时间后台留痕。
          </p>
        </el-card>
      </el-col>
    </el-row>
    <DashboardBoard
      prefix="omp"
      scope-label="全租户"
      owner-key="TENANT"
      :fetch-fields="boardFetchFields"
      :fetch-config="boardFetchConfig"
      :save-config="boardSaveConfig"
      :fetch-values="boardFetchValues"
    />
    <el-row :gutter="16">
      <el-col :span="8">
        <el-card>
          <template #header>当前仓库</template>
          <p>{{ warehouse?.name }}（{{ warehouse?.code }}）</p>
          <p class="muted">
            结算币种 {{ warehouse?.currency }} · 时区
            {{ warehouseTz.configured ? warehouseTz.timeZone : '未配置' }}
          </p>
          <p class="muted">
            {{ warehouseTz.configured ? '仓库当地时间' : '当前时间（时区未配置，按 UTC 显示）' }}
            {{ nowInWarehouseTz }}
          </p>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card>
          <template #header>当前客户</template>
          <p>{{ customer?.name }}（{{ customer?.code }}）</p>
          <p class="muted">OMP 监管视角切换位（Mock）</p>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card>
          <template #header>待办</template>
          <ul v-if="todos.length" class="todo-list">
            <li v-for="item in todos" :key="item">{{ item }}</li>
          </ul>
          <p v-else class="muted">暂无待办</p>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<style scoped>
/* ui/redesign: 首页看板按 Kite 稿层级换肤（字段/文案/testid 不动，见 styles/tokens.css） */
.page-title { margin: 0 0 6px; font-size: 36px; font-weight: 800; color: var(--fs-navy-950); letter-spacing: .2px; }
.warning { margin-bottom: 14px; border-radius: var(--fs-radius-card); }
.scope-note { color: var(--fs-text-secondary); font-size: 13.5px; margin: 0 0 18px; }
.stat-row { margin-bottom: 16px; }
:deep(.el-card) {
  border: 1px solid rgb(255 255 255 / 75%);
  border-radius: var(--fs-radius-card);
  background: rgb(255 255 255 / 62%);
  backdrop-filter: blur(var(--fs-glass-blur));
  box-shadow: var(--fs-glass-shadow);
  color: var(--fs-navy-950);
}
:deep(.el-card__header) { border-bottom: none; padding: 18px 20px 4px; font-size: 17px; font-weight: 700; }
:deep(.el-card__body) { padding: 18px 20px; }
.stat-card { height: 100%; }
.stat-label { color: var(--fs-text-secondary); font-size: 14px; font-weight: 700; }
.stat-value { font-size: 34px; font-weight: 800; margin: 8px 0 4px; color: var(--fs-navy-950); }
[data-testid='omp-home-pending-review-card'] .stat-value.is-exception { color: var(--fs-exception); }
.muted { color: var(--fs-text-secondary); font-size: 13px; line-height: 1.65; }
.range-controls { display: flex; flex-wrap: wrap; gap: 12px; align-items: center; margin-bottom: 16px; }
.range-controls :deep(.el-input__wrapper),
.range-controls :deep(.el-select__wrapper) {
  border-radius: 99px; background: rgb(255 255 255 / 85%);
  box-shadow: 0 0 0 1px var(--fs-border-strong) inset;
}
.fee-caliber-select { width: 180px; }
.range-values { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 14px; font-size: 15px; }
.range-values > p, .range-values > div {
  margin: 0; padding: 16px; border-radius: 18px;
  background: rgb(255 255 255 / 66%); border: 1px solid rgb(255 255 255 / 80%);
}
.range-values > div { background: rgb(220 232 245 / 58%); }
.range-values > div p { margin: 6px 0 0; font-weight: 700; }
.range-fee-title { font-weight: 700; color: var(--fs-text-secondary); font-size: 14px; }
.todo-list { margin: 0; padding-left: 18px; font-size: 14px; line-height: 2; }

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
