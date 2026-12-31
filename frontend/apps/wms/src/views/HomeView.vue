<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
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
  getWmsDashboardConfig,
  getWmsDashboardFields,
  getWmsDashboardValues,
  getWmsHomeRange,
  getWmsHomeSummary,
  saveDashboardConfigLocal,
  saveWmsDashboardConfig,
  isRealApiMode,
  resolveDisplayTimeZone,
  wmsHomeRangeLocal,
  wmsHomeSummaryLocal,
  type HomeFeeCaliber,
  type HomeRangeSummary,
  type WmsHomeSummary,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import DashboardBoard from '../components/DashboardBoard.vue'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRangeSeq = useRequestSeq()
const loadSummarySeq = useRequestSeq()

/**
 * WMS 首页 · 本仓作业概览（WP-10 盘点 #2/#3/#5，backend/README §81）：
 * 待处理队列五计数（待收货/待上架/待出库/截单待处理/换标待处理，状态
 * 集合后端单点定义）+ 库存两值（可用 SKU = 有可用库存的 SKU 数、在库
 * 总数不含在途，口径名随响应呈现），范围 = 当前仓库。real 走
 * GET /api/wms/home/summary?warehouseId=（契约 WMS v1.0.22，warehouseId
 * 取装配下发 WarehouseOption.id，缺失回落会话上下文——既有壳层
 * 口径），切仓重拉；供数失败错误原文落 wms-home-summary-error、数值
 * 呈现 '—' 不回落演示数据；mock 走本地引擎同语义同口径。原骨架/建设
 * 进度文案退役。
 * 区间单量/费用卡（D0016，盘点 #6/#7，backend/README §82）：当前仓库
 * 自定义区间默认近 7 日、单量双值、费用逐币种默认已产生，已结算切换
 * 入口保留；切仓按当前区间重拉，real 首拉省略起止由服务端定界。
 */
const realMode = isRealApiMode()
const warehouse = computed(() =>
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode),
)
const warehouseTz = computed(() => resolveDisplayTimeZone(warehouse.value?.timeZone))
const nowInWarehouseTz = computed(() =>
  warehouse.value
    ? formatDateTimeInTimeZone(new Date().toISOString(), warehouseTz.value.timeZone)
    : '-',
)
const currentWarehouseId = computed<number | undefined>(() => sessionContext().warehouseId)

const realSummary = ref<WmsHomeSummary | null>(null)
const summaryError = ref('')
/**
 * 首页数据面无权限（B16② 403）：整页明示无权限，不以供数错误呈现。
 * 深挖二十八轮：汇总/区间两面分别记账——切仓双清、各自成功清各自，
 * 一面成功不掩盖另一面 403，旧仓 403 不带到新仓。
 */
const summaryForbidden = ref(false)
const rangeForbidden = ref(false)
const forbidden = computed(() => summaryForbidden.value || rangeForbidden.value)
const summary = computed<WmsHomeSummary | null>(() =>
  realMode ? realSummary.value : wmsHomeSummaryLocal(session.currentWarehouseCode),
)

const initialRange = defaultHomeRange(
  dateInTimeZone(new Date().toISOString(), Intl.DateTimeFormat().resolvedOptions().timeZone),
)
const rangeValue = ref<[string, string]>([initialRange.from, initialRange.to])
const feeCaliber = ref<HomeFeeCaliber>('INCURRED')
const realRange = ref<HomeRangeSummary | null>(null)
const mockRange = ref<HomeRangeSummary>(
  wmsHomeRangeLocal(session.currentWarehouseCode, {
    ...initialRange,
    feeCaliber: feeCaliber.value,
  }),
)
const rangeError = ref('')
const rangeSummary = computed<HomeRangeSummary | null>(() =>
  realMode ? realRange.value : mockRange.value,
)

async function loadRange(initial = false) {
  const isCurrentLoadRange = loadRangeSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  rangeError.value = ''
  try {
    if (realMode) {
      const warehouseId = currentWarehouseId.value
      if (warehouseId === undefined) {
        rangeError.value = '会话装配缺当前仓库 ID，无法加载首页区间汇总'
        return
      }
      realRange.value = await getWmsHomeRange(
        getApiClient(),
        warehouseId,
        initial
          ? { feeCaliber: feeCaliber.value }
          : { from: rangeValue.value[0], to: rangeValue.value[1], feeCaliber: feeCaliber.value },
      )
      rangeValue.value = [realRange.value.from, realRange.value.to]
      rangeForbidden.value = false
    } else {
      mockRange.value = wmsHomeRangeLocal(session.currentWarehouseCode, {
        from: rangeValue.value[0],
        to: rangeValue.value[1],
        feeCaliber: feeCaliber.value,
      })
    }
    if (!isCurrentLoadRange()) return
  } catch (error) {
    if (!isCurrentLoadRange()) return
    rangeForbidden.value = isForbiddenError(error)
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

async function loadSummary() {
  const isCurrentLoadSummary = loadSummarySeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) return
  const warehouseId = currentWarehouseId.value
  if (warehouseId === undefined) {
    summaryError.value = '会话装配缺当前仓库 ID，无法加载首页汇总'
    return
  }
  try {
    realSummary.value = await getWmsHomeSummary(getApiClient(), warehouseId)
    if (!isCurrentLoadSummary()) return
    summaryError.value = ''
    summaryForbidden.value = false
  } catch (error) {
    if (!isCurrentLoadSummary()) return
    summaryForbidden.value = isForbiddenError(error)
    summaryError.value = pageErrorText(error)
  }
}

// B5 自定义看板（D0017）：配置按仓库保存、切仓重拉；real 走契约 WMS v1.0.24 三面，mock 本地引擎同语义
const boardOwnerKey = computed(() => session.currentWarehouseCode)
function requireWarehouseId(): number {
  const id = currentWarehouseId.value
  if (id === undefined) throw new Error('会话装配缺当前仓库 ID，无法加载自定义看板')
  return id
}
const boardFetchFields = () =>
  realMode
    ? getWmsDashboardFields(getApiClient(), requireWarehouseId())
    : Promise.resolve(dashboardFieldsLocal('WMS'))
const boardFetchConfig = () =>
  realMode
    ? getWmsDashboardConfig(getApiClient(), requireWarehouseId())
    : Promise.resolve(dashboardConfigLocal('WMS', boardOwnerKey.value))
const boardSaveConfig = (items: Parameters<typeof saveWmsDashboardConfig>[2]) =>
  realMode
    ? saveWmsDashboardConfig(getApiClient(), requireWarehouseId(), items)
    : Promise.resolve(saveDashboardConfigLocal('WMS', boardOwnerKey.value, items))
const boardFetchValues = () =>
  realMode
    ? getWmsDashboardValues(getApiClient(), requireWarehouseId())
    : Promise.resolve(
        dashboardValuesLocal('WMS', boardOwnerKey.value, {
          warehouseCode: session.currentWarehouseCode,
        }),
      )

onMounted(() => {
  void loadSummary()
  void loadRange(true)
})
watch(
  () => session.currentWarehouseCode,
  () => {
    realSummary.value = null
    realRange.value = null
    summaryForbidden.value = false
    rangeForbidden.value = false
    summaryError.value = ''
    rangeError.value = ''
    void loadSummary()
    void loadRange()
  },
)
</script>

<template>
  <div>
    <h2 class="page-title">首页 · 本仓作业概览</h2>
    <el-alert
      v-if="summaryError && !forbidden"
      type="error"
      show-icon
      class="warning"
      :title="summaryError"
      data-testid="wms-home-summary-error"
    />
    <el-alert
      v-if="forbidden"
      type="warning"
      show-icon
      class="warning"
      title="无首页看板权限：当前账号未授予首页节点，数据面已由服务端拦截（403）。请联系管理员授予权限。"
      data-testid="wms-home-forbidden"
    />
    <el-row :gutter="16">
      <el-col :span="8">
        <el-card data-testid="wms-home-warehouse-card">
          <template #header>当前仓库</template>
          <p>{{ warehouse?.name }}（{{ warehouse?.code }}）</p>
          <p class="muted">
            作业时间按仓库时区记录展示（规格 §2.3）：{{ nowInWarehouseTz }}（{{
              warehouseTz.configured ? warehouseTz.timeZone : '时区未配置，按 UTC 显示'
            }}）
          </p>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card data-testid="wms-home-queue-card">
          <template #header>待处理队列（当前仓库）</template>
          <p data-testid="wms-home-queue-pending-receiving">
            待收货：{{ summary?.pendingReceivingCount ?? '—' }} 单
          </p>
          <p data-testid="wms-home-queue-pending-putaway">
            待上架：{{ summary?.pendingPutawayCount ?? '—' }} 单
          </p>
          <p data-testid="wms-home-queue-pending-outbound">
            待出库：{{ summary?.pendingOutboundCount ?? '—' }} 单
          </p>
          <p data-testid="wms-home-queue-pending-interception">
            截单待处理：{{ summary?.pendingInterceptionCount ?? '—' }} 单
          </p>
          <p data-testid="wms-home-queue-pending-relabel">
            换标待处理：{{ summary?.pendingRelabelCount ?? '—' }} 单
          </p>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card data-testid="wms-home-stock-card">
          <template #header>库存概览（当前仓库）</template>
          <p data-testid="wms-home-stock-available-sku">
            {{ summary?.availableSkuCaliber ?? '有可用库存的SKU数（当前仓库）' }}：{{
              summary?.availableSkuCount ?? '—'
            }}
          </p>
          <p data-testid="wms-home-stock-total">
            {{ summary?.stockInWarehouseCaliber ?? '在库总数（不含在途，当前仓库）' }}：{{
              summary?.stockInWarehouseTotal ?? '—'
            }}
          </p>
          <p class="muted">与 OMS 口径不同：OMS 可用 SKU 为已审核在册数、在库总数含在途</p>
        </el-card>
      </el-col>
    </el-row>
    <el-row :gutter="16" class="range-row">
      <el-col :span="24">
        <el-card data-testid="wms-home-range-card">
          <template #header>区间单量与费用（当前仓库）</template>
          <div class="range-controls">
            <div data-testid="wms-home-range-picker">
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
              data-testid="wms-home-range-fee-caliber-select"
            >
              <el-option label="已产生" value="INCURRED" />
              <el-option label="已结算（已出账）" value="SETTLED" />
            </el-select>
            <el-button type="primary" data-testid="wms-home-range-query" @click="loadRange()">
              查询
            </el-button>
            <el-button data-testid="wms-home-range-reset" @click="resetRange">近 7 日</el-button>
          </div>
          <el-alert
            v-if="rangeError"
            type="error"
            show-icon
            class="warning"
            :title="rangeError"
            data-testid="wms-home-range-error"
          />
          <div class="range-values">
            <p data-testid="wms-home-range-inbound-count">
              入库单量：{{ rangeSummary?.inboundOrderCount ?? '—' }} 单
            </p>
            <p data-testid="wms-home-range-outbound-count">
              出库单量：{{ rangeSummary?.outboundOrderCount ?? '—' }} 单
            </p>
            <div data-testid="wms-home-range-fees">
              <p class="range-fee-title">
                {{ rangeSummary?.feeCaliberLabel ?? '已产生费用' }}（逐币种单列，不折算）
              </p>
              <p
                v-for="row in rangeSummary?.feesByCurrency ?? []"
                :key="row.currency"
                :data-testid="`wms-home-range-fee-${row.currency}`"
              >
                {{ formatMoney(row.amount) }} {{ row.currency }}（{{ row.documentCount }} 笔）
              </p>
              <p
                v-if="rangeSummary && !rangeSummary.feesByCurrency.length"
                class="muted"
                data-testid="wms-home-range-fees-empty"
              >
                暂无费用
              </p>
            </div>
          </div>
          <p class="muted">
            单量按创建时间；费用按业务日期。当前按服务端日期归日，仓库当地时间后台留痕；通用费用无仓库归属，不计入本仓。
          </p>
        </el-card>
      </el-col>
    </el-row>
    <DashboardBoard
      prefix="wms"
      scope-label="当前仓库"
      :owner-key="boardOwnerKey"
      :fetch-fields="boardFetchFields"
      :fetch-config="boardFetchConfig"
      :save-config="boardSaveConfig"
      :fetch-values="boardFetchValues"
    />
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.warning {
  margin-bottom: 12px;
}
.muted {
  color: var(--fs-text-secondary);
  font-size: 13px;
}
.range-row {
  margin-top: 16px;
}
.range-controls {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  align-items: center;
  margin-bottom: 12px;
}
.fee-caliber-select {
  width: 180px;
}
.range-values {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 16px;
  font-size: 15px;
}
.range-fee-title {
  font-weight: 600;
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
