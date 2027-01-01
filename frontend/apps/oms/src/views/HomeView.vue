<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import {
  ApiError,
  balanceWarningState,
  sharedLocalAnnouncementStore,
  announcementAttachmentSummaryText,
  getOmsAnnouncementAttachmentSummary,
  mockAnnouncementAttachmentSummary,
  type AnnouncementAttachmentSummary,
  downloadOmsAnnouncementAttachment,
  downloadOmsAnnouncementAttachmentLocal,
  balanceWarningStateForRows,
  dateInTimeZone,
  defaultHomeRange,
  formatAttachmentSize,
  formatDateTimeInTimeZone,
  resolveDisplayTimeZone,
  formatMoney,
  getApiClient,
  dashboardConfigLocal,
  dashboardFieldsLocal,
  dashboardValuesLocal,
  getOmsDashboardConfig,
  getOmsDashboardFields,
  getOmsDashboardValues,
  getOmsHomeRange,
  saveDashboardConfigLocal,
  saveOmsDashboardConfig,
  getOmsStockSummary,
  isRealApiMode,
  listOmsAnnouncements,
  listOmsAnnouncementsLocal,
  listOmsBalanceWarnings,
  listOmsOutboundExceptions,
  mockAnnouncementCustomerId,
  MOCK_CUSTOMERS,
  MOCK_OUTBOUND_EXCEPTIONS,
  omsAnnouncementFromDto,
  omsDashboard,
  omsHomeRangeLocal,
  saveBlobAsDownload,
  type AnnouncementAttachment,
  type BalanceWarningRow,
  type BalanceWarningState,
  type HomeFeeCaliber,
  type HomeRangeSummary,
  type OmsAnnouncementRecord,
  type OmsStockSummary,
  sanitizeAnnouncementHtml,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import DashboardBoard from '../components/DashboardBoard.vue'
import { session, sessionContext } from '../session'
import { announcementGate } from '../dialogGate'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadDashboardSeq = useRequestSeq()
const loadRangeSeq = useRequestSeq()
const loadAnnouncementsSeq = useRequestSeq()

/**
 * OMS 首页仪表盘（第 4 波 #27；D-50-01 修复 real 供数）：
 * 资产卡（余额/可下单）、库存卡（OMS 口径：在库含锁定 + 在途，与 WMS 口径差明示）、
 * 异常订单卡（入口至异常队列）、余额预警红标 + 弹窗（可下单金额 < 预警余额
 * 触发，OMS 实时比对，规格 §9.2 / TC-WP07-023 页面腿）。
 * - mock：本地演示口径（omsDashboard + balanceWarningState 同判定）；
 * - real：逐币种余额/授信/可下单/预警阈值走契约 OMS v1.0.24
 *   GET /api/oms/billing/balance-warning?account=（账号定界，backend
 *   README §74），任一币种可下单 < 预警余额即红标/弹窗（文案带触发
 *   币种与阈值原文，判定收口 balanceWarningStateForRows）；库存卡走
 *   GET /api/oms/report/stock 新字段（在库含锁定/在途/OMS 口径合计/
 *   approvedProductCount 已审核在册数 = 可用 SKU，契约 OMS v1.0.27，
 *   WP-10 盘点 #1）；
 *   异常计数走 GET /api/oms/outbound-orders/exceptions（customerId 取
 *   /me 装配下发的所属客户数值 ID）。供数失败错误原文落
 *   oms-home-dashboard-error，不回落演示数据（frontend/README §54
 *   呈现面 + 本包 real 触发接线收尾 D-50-01）。
 * 公告区（P0010 / 规格 §10.4，契约 OMS v1.0.22；后端 §67）：本客户可见的
 * 已发布公告（发布时间倒序），永久展示者带「常驻」标记常驻于此；可见性
 * 由服务端按账号归属客户定界（real）/ 本地规则同语义（mock），草稿、
 * 已废弃与受众外公告不呈现。字段只用 OmsAnnouncementView 展示字段。
 * 新公告的登录弹窗在壳层呈现（进应用拉待确认集、确认后不再弹）。
 * 区间单量/费用卡（D0016，盘点 #6/#7，backend/README §82）：本客户
 * 自定义区间默认近 7 日、单量双值、费用逐币种默认已产生，已结算切换
 * 入口保留；real 首拉省略起止由服务端定界并回填选择器。
 */
const router = useRouter()
const realMode = isRealApiMode()
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const customer = computed(() => MOCK_CUSTOMERS.find((c) => c.code === customerCode.value))
const warehouse = computed(() =>
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode),
)
const warehouseTz = computed(() => resolveDisplayTimeZone(warehouse.value?.timeZone))
const nowInWarehouseTz = computed(() =>
  warehouse.value
    ? formatDateTimeInTimeZone(new Date().toISOString(), warehouseTz.value.timeZone)
    : '-',
)
const dash = computed(() => omsDashboard(customerCode.value, MOCK_OUTBOUND_EXCEPTIONS))

// ---------------------------------------------------------------------------
// 仪表盘供数（real：契约端点；mock：本地演示口径）与余额预警呈现
// ---------------------------------------------------------------------------

/** real 逐币种预警读面行（未回读前 null，资产卡呈现 '—' 不拿演示值冒充） */
const realWarningRows = ref<BalanceWarningRow[] | null>(null)
const realStock = ref<OmsStockSummary | null>(null)
const realExceptionCount = ref<number | null>(null)
const dashboardError = ref('')

const openExceptionCount = computed(() =>
  realMode ? (realExceptionCount.value ?? '—') : dash.value.openExceptionCount,
)

/**
 * 余额预警状态：mock 以本地客户预警余额同判定触发；real 以逐币种回读
 * 阈值 + 可下单喂 balanceWarningStateForRows（任一币种触发即红标/弹窗）。
 */
const warning = computed<BalanceWarningState>(() =>
  realMode
    ? balanceWarningStateForRows(realWarningRows.value ?? [])
    : balanceWarningState(dash.value.orderable, customer.value?.warningBalance ?? null),
)
const warningDialogVisible = ref(false)

async function loadDashboard() {
  const isCurrentLoadDashboard = loadDashboardSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) return
  const account = session.result?.profile.account ?? ''
  const customerId = sessionContext().customerId
  if (!account || customerId === undefined) {
    dashboardError.value = '会话装配缺账号或所属客户 ID，无法加载首页资产数据'
    return
  }
  const client = getApiClient()
  // 三路供数互不拖累：一路失败错误原文落区、其余照常呈现，不回落演示数据
  const [warnings, stock, exceptions] = await Promise.allSettled([
    listOmsBalanceWarnings(client, account),
    getOmsStockSummary(client, account),
    listOmsOutboundExceptions(client, customerId),
  ])
  if (!isCurrentLoadDashboard()) return
  if (warnings.status === 'fulfilled') realWarningRows.value = warnings.value
  if (stock.status === 'fulfilled') realStock.value = stock.value
  if (exceptions.status === 'fulfilled') realExceptionCount.value = exceptions.value.length
  const failed = [warnings, stock, exceptions].find((r) => r.status === 'rejected')
  if (failed?.status === 'rejected') {
    const error: unknown = failed.reason
    dashboardError.value = pageErrorText(error)
  }
}

// ---------------------------------------------------------------------------
// 区间单量/费用卡（D0016；real 账号定界，mock 本客户本地引擎）
// ---------------------------------------------------------------------------

const initialRange = defaultHomeRange(
  dateInTimeZone(new Date().toISOString(), Intl.DateTimeFormat().resolvedOptions().timeZone),
)
const rangeValue = ref<[string, string]>([initialRange.from, initialRange.to])
const feeCaliber = ref<HomeFeeCaliber>('INCURRED')
const realRange = ref<HomeRangeSummary | null>(null)
const mockRange = ref<HomeRangeSummary>(
  omsHomeRangeLocal(customerCode.value, { ...initialRange, feeCaliber: feeCaliber.value }),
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
      const account = session.result?.profile.account ?? ''
      if (!account) {
        rangeError.value = '会话装配缺账号，无法加载首页区间汇总'
        return
      }
      realRange.value = await getOmsHomeRange(
        getApiClient(),
        account,
        initial
          ? { feeCaliber: feeCaliber.value }
          : { from: rangeValue.value[0], to: rangeValue.value[1], feeCaliber: feeCaliber.value },
      )
      rangeValue.value = [realRange.value.from, realRange.value.to]
    } else {
      mockRange.value = omsHomeRangeLocal(customerCode.value, {
        from: rangeValue.value[0],
        to: rangeValue.value[1],
        feeCaliber: feeCaliber.value,
      })
    }
    if (!isCurrentLoadRange()) return
  } catch (error) {
    if (!isCurrentLoadRange()) return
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

// ---------------------------------------------------------------------------
// 公告区（首页常驻呈现；与登录弹窗共用 OMS 公告回读面）
// ---------------------------------------------------------------------------

const announcements = ref<OmsAnnouncementRecord[]>([])
const announcementsError = ref('')
const announcementAttachmentError = ref('')
// 深挖三十九轮：公告附件 summary 容量呈现（契约 OMS v1.0.45，account 定界）
const announcementAttachmentSummaries = ref<Record<number, AnnouncementAttachmentSummary>>({})
// mock 公告仓单例（深挖三十轮）：与壳层弹窗同仓；跨 SPA 不可见为 mock 限制
const mockAnnouncementStore = sharedLocalAnnouncementStore()
const mockAttachmentStore = mockAnnouncementStore.attachments
const fmtPublished = (iso: string) =>
  iso && warehouse.value ? formatDateTimeInTimeZone(iso, warehouse.value.timeZone) : iso || '—'

async function loadAnnouncements() {
  const isCurrentLoadAnnouncements = loadAnnouncementsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  try {
    if (realMode) {
      const account = session.result?.profile.account ?? ''
      const list = await listOmsAnnouncements(getApiClient(), account)
      announcements.value = list.map(omsAnnouncementFromDto)
    } else {
      const customerId = mockAnnouncementCustomerId(customerCode.value)
      announcements.value =
        customerId == null ? [] : listOmsAnnouncementsLocal(mockAnnouncementStore.rows, customerId)
    }
    if (!isCurrentLoadAnnouncements()) return
    // 附件容量汇总：仅有附件的公告回读（real 定界同下载，失败原文落附件错误区）
    const summaries: Record<number, AnnouncementAttachmentSummary> = {}
    for (const item of announcements.value) {
      if (!item.attachments.length) continue
      summaries[item.id] = realMode
        ? await getOmsAnnouncementAttachmentSummary(
            getApiClient(),
            session.result?.profile.account ?? '',
            item.id,
          )
        : mockAnnouncementAttachmentSummary(item.attachments)
    }
    if (!isCurrentLoadAnnouncements()) return
    announcementAttachmentSummaries.value = summaries
  } catch (error) {
    if (!isCurrentLoadAnnouncements()) return
    announcementsError.value = pageErrorText(error)
  }
}

async function downloadAnnouncementAttachment(
  item: OmsAnnouncementRecord,
  attachment: AnnouncementAttachment,
) {
  if (!attachment.downloadable) return
  announcementAttachmentError.value = ''
  try {
    let download
    if (realMode) {
      const account = session.result?.profile.account ?? ''
      download = await downloadOmsAnnouncementAttachment(
        getApiClient(),
        account,
        item.id,
        attachment.id,
      )
    } else {
      const customerId = mockAnnouncementCustomerId(customerCode.value)
      const result =
        customerId == null
          ? { ok: false, code: 'NOT_FOUND', message: `公告不存在: ${item.id}` }
          : downloadOmsAnnouncementAttachmentLocal(
              mockAnnouncementStore.rows,
              mockAttachmentStore,
              customerId,
              item.id,
              attachment.id,
            )
      if (!result.ok || !result.value) throw new ApiError(result.code, result.message, 0)
      download = result.value
    }
    saveBlobAsDownload(download)
  } catch (error) {
    announcementAttachmentError.value = pageErrorText(error)
  }
}

// B5 自定义看板（D0017）：配置按客户账号保存；real 走契约 OMS v1.0.31 三面，mock 本地引擎同语义
const boardAccount = computed(() => session.result?.profile.account ?? customerCode.value)
const boardFetchFields = () =>
  realMode
    ? getOmsDashboardFields(getApiClient(), boardAccount.value)
    : Promise.resolve(dashboardFieldsLocal('OMS'))
const boardFetchConfig = () =>
  realMode
    ? getOmsDashboardConfig(getApiClient(), boardAccount.value)
    : Promise.resolve(dashboardConfigLocal('OMS', boardAccount.value))
const boardSaveConfig = (items: Parameters<typeof saveOmsDashboardConfig>[2]) =>
  realMode
    ? saveOmsDashboardConfig(getApiClient(), boardAccount.value, items)
    : Promise.resolve(saveDashboardConfigLocal('OMS', boardAccount.value, items))
const boardFetchValues = () =>
  realMode
    ? getOmsDashboardValues(getApiClient(), boardAccount.value)
    : Promise.resolve(
        dashboardValuesLocal('OMS', boardAccount.value, { customerCode: customerCode.value }),
      )

onMounted(async () => {
  void loadRange(true)
  void loadAnnouncements()
  await loadDashboard()
})

// 预警弹窗：进入首页时触发即弹（确认后关闭、红标保留，TC-WP07-023），
// 但须等公告登录弹窗处置完（串行闸，防双弹窗 overlay 互抢竞态）；
// 只弹一次，确认关闭后不因 watch 重触发再弹。
let warningDialogShown = false
watch(
  [() => warning.value.triggered, announcementGate],
  ([triggered, gate]) => {
    if (triggered && gate === 'done' && !warningDialogShown) {
      warningDialogShown = true
      warningDialogVisible.value = true
    }
  },
  { immediate: true },
)
</script>

<template>
  <div>
    <h2 class="page-title">OMS 首页</h2>
    <el-alert
      v-if="warning.triggered"
      type="error"
      :closable="false"
      class="warning"
      :title="warning.text ?? ''"
      data-testid="oms-home-balance-warning"
    />
    <el-dialog
      v-if="warning.triggered"
      v-model="warningDialogVisible"
      title="余额预警"
      width="480px"
      :close-on-click-modal="false"
      data-testid="oms-home-balance-warning-dialog"
    >
      <p>{{ warning.text }}。</p>
      <template #footer>
        <el-button
          type="primary"
          data-testid="oms-home-balance-warning-confirm"
          @click="warningDialogVisible = false"
        >
          知道了
        </el-button>
      </template>
    </el-dialog>
    <el-alert
      v-if="dashboardError"
      type="error"
      show-icon
      class="warning"
      :title="dashboardError"
      data-testid="oms-home-dashboard-error"
    />
    <el-row :gutter="16">
      <el-col :span="8">
        <el-card header="账号资产" data-testid="oms-home-asset-card">
          <template v-if="realMode">
            <template v-if="realWarningRows?.length">
              <p v-for="row in realWarningRows" :key="row.currency">
                可用余额：{{ formatMoney(row.balance) }} {{ row.currency }} · 可下单金额：{{
                  formatMoney(row.orderableAmount)
                }}
                {{ row.currency }}（余额 + 授信 {{ formatMoney(row.creditLimit) }}）
              </p>
            </template>
            <p v-else>可用余额：— · 可下单金额：—</p>
          </template>
          <template v-else>
            <p>可用余额：{{ formatMoney(dash.balance) }} {{ dash.currency }}</p>
            <p>可下单金额：{{ formatMoney(dash.orderable) }}（余额 + 授信，授信按币种）</p>
          </template>
          <p>
            当前仓库：{{ warehouse?.name }}（{{ warehouse?.code }}）·
            {{ warehouseTz.configured ? '当地时间' : '当前时间（时区未配置，按 UTC 显示）' }}
            {{ nowInWarehouseTz }}
          </p>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card header="库存概览（OMS 口径）" data-testid="oms-home-stock-card">
          <template v-if="!realMode">
            <p data-testid="oms-home-stock-total">
              在库总数：{{ dash.stockTotalOmsCaliber }}（OMS 口径 = 在库
              {{ dash.stockInWarehouse }} + 在途）
            </p>
            <p data-testid="oms-home-stock-in-transit">在途：{{ dash.stockInTransit }}</p>
            <p data-testid="oms-home-stock-available-sku">
              可用 SKU：{{ dash.availableSkuOmsCaliber }}（在册已审核产品数，含系统自动生成产品）
            </p>
          </template>
          <template v-else>
            <p data-testid="oms-home-stock-total">
              在库总数：{{ realStock?.stockTotalOmsCaliber ?? '—' }}（OMS 口径 = 在库
              {{ realStock?.stockInWarehouse ?? '—' }} + 在途）
            </p>
            <p data-testid="oms-home-stock-in-transit">
              在途：{{ realStock?.stockInTransit ?? '—' }}
            </p>
            <p data-testid="oms-home-stock-available-sku">
              可用 SKU：{{
                realStock?.approvedProductCount ?? '—'
              }}（在册已审核产品数，含系统自动生成产品）
            </p>
          </template>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card header="异常订单" data-testid="oms-home-exceptions-card">
          <p data-testid="oms-home-exceptions-count">待处置异常：{{ openExceptionCount }} 单</p>
          <el-button
            type="primary"
            data-testid="oms-home-exceptions-button"
            @click="router.push('/service/exceptions')"
          >
            前往异常队列处置
          </el-button>
        </el-card>
      </el-col>
    </el-row>
    <el-card class="range-card" data-testid="oms-home-range-card">
      <template #header>区间单量与费用（本客户）</template>
      <div class="range-controls">
        <div data-testid="oms-home-range-picker">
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
          data-testid="oms-home-range-fee-caliber-select"
        >
          <el-option label="已产生" value="INCURRED" />
          <el-option label="已结算（已出账）" value="SETTLED" />
        </el-select>
        <el-button type="primary" data-testid="oms-home-range-query" @click="loadRange()">
          查询
        </el-button>
        <el-button data-testid="oms-home-range-reset" @click="resetRange">近 7 日</el-button>
      </div>
      <el-alert
        v-if="rangeError"
        type="error"
        show-icon
        class="warning"
        :title="rangeError"
        data-testid="oms-home-range-error"
      />
      <div class="range-values">
        <p data-testid="oms-home-range-inbound-count">
          入库单量：{{ rangeSummary?.inboundOrderCount ?? '—' }} 单
        </p>
        <p data-testid="oms-home-range-outbound-count">
          出库单量：{{ rangeSummary?.outboundOrderCount ?? '—' }} 单
        </p>
        <div data-testid="oms-home-range-fees">
          <p class="range-fee-title">
            {{ rangeSummary?.feeCaliberLabel ?? '已产生费用' }}（逐币种单列，不折算）
          </p>
          <p
            v-for="row in rangeSummary?.feesByCurrency ?? []"
            :key="row.currency"
            :data-testid="`oms-home-range-fee-${row.currency}`"
          >
            {{ formatMoney(row.amount) }} {{ row.currency }}（{{ row.documentCount }} 笔）
          </p>
          <p
            v-if="rangeSummary && !rangeSummary.feesByCurrency.length"
            class="note"
            data-testid="oms-home-range-fees-empty"
          >
            暂无费用
          </p>
        </div>
      </div>
      <p class="note">
        单量按创建时间；费用按业务日期。当前按服务端日期归日，仓库当地时间后台留痕。
      </p>
    </el-card>
    <DashboardBoard
      prefix="oms"
      scope-label="本客户"
      :owner-key="boardAccount"
      :fetch-fields="boardFetchFields"
      :fetch-config="boardFetchConfig"
      :save-config="boardSaveConfig"
      :fetch-values="boardFetchValues"
    />
    <p class="note" data-testid="oms-home-stock-caliber-note">
      口径注：OMS 在库总数含在途（批次 G 证据），与 WMS 在库口径不同；可用 SKU 按在册已审核产品数
      （批次 S 证据，仓库权限只收窄数据、不收窄产品主数据口径）。
    </p>
    <el-card class="announcements" data-testid="oms-home-announcements">
      <template #header>
        <span>公告</span>
        <span class="announcements-sub">运营方发布 · 永久展示公告常驻本区</span>
      </template>
      <el-alert
        v-if="announcementsError"
        :title="announcementsError"
        type="error"
        show-icon
        data-testid="oms-home-announcements-error"
      />
      <el-alert
        v-if="announcementAttachmentError"
        :title="announcementAttachmentError"
        type="error"
        show-icon
        data-testid="oms-home-announcement-attachment-error"
      />
      <p v-if="!announcementsError && !announcements.length" class="note">暂无公告。</p>
      <div
        v-for="item in announcements"
        :key="item.id"
        class="announcement-item"
        :data-testid="`oms-home-announcement-item-${item.id}`"
      >
        <div class="announcement-head">
          <span class="announcement-title">{{ item.title }}</span>
          <el-tag v-if="item.permanent" size="small" type="success">常驻</el-tag>
          <span class="announcement-time">{{ fmtPublished(item.publishedAtIso) }}</span>
        </div>
        <!-- 公告正文为运营录入的富文本 HTML，按原文呈现（OmsAnnouncementView 展示字段） -->
        <!-- eslint-disable-next-line vue/no-v-html -- D0019 B13：正文经白名单消毒后渲染 -->
        <div class="announcement-content" v-html="sanitizeAnnouncementHtml(item.contentHtml)" />
        <p
          v-if="announcementAttachmentSummaries[item.id]"
          class="note"
          :data-testid="`oms-home-announcement-attachment-summary-${item.id}`"
        >
          {{ announcementAttachmentSummaryText(announcementAttachmentSummaries[item.id]) }}
        </p>
        <ul v-if="item.attachments.length" class="announcement-attachments">
          <li v-for="att in item.attachments" :key="att.id" class="announcement-attachment-item">
            <span>附件：{{ att.fileName }}（{{ formatAttachmentSize(att.sizeBytes) }}）</span>
            <el-button
              v-if="att.downloadable"
              size="small"
              :data-testid="`oms-home-announcement-attachment-download-${att.id}`"
              @click="downloadAnnouncementAttachment(item, att)"
            >
              下载
            </el-button>
            <span
              v-else
              class="attachment-unavailable"
              :data-testid="`oms-home-announcement-attachment-unavailable-${att.id}`"
            >
              存量附件不可用
            </span>
          </li>
        </ul>
      </div>
    </el-card>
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
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-top: 12px;
}
.range-card {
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
.announcements {
  margin-top: 16px;
}
.announcements-sub {
  color: var(--fs-text-secondary);
  font-size: 12px;
  margin-left: 10px;
}
.announcement-item {
  padding: 10px 0;
  border-bottom: 1px solid var(--el-border-color-lighter);
}
.announcement-item:last-child {
  border-bottom: none;
}
.announcement-head {
  display: flex;
  align-items: center;
  gap: 10px;
}
.announcement-title {
  font-weight: 600;
}
.announcement-time {
  color: var(--fs-text-secondary);
  font-size: 12px;
  margin-left: auto;
}
.announcement-content {
  line-height: 1.7;
  margin-top: 6px;
}
.announcement-attachments {
  margin: 6px 0 0;
  padding-left: 18px;
  color: var(--fs-text-secondary);
  font-size: 13px;
}
.announcement-attachment-item {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  padding: 3px 0;
}
.attachment-unavailable {
  color: var(--el-color-warning);
  font-size: 12px;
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

/* OMS 客户自助：费用/余额数字等宽、时间线与状态呈现 */
.tl-step{font-weight:600;color:var(--fs-navy-900)}
.tl-arrow{color:var(--fs-navy-300)}
.anomaly-text{color:var(--fs-exception);font-weight:700}
.secret{font-variant-numeric:tabular-nums;word-break:break-all}
.codes{font-variant-numeric:tabular-nums}
.full-width{width:100%}
</style>
