<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  ApiError,
  balanceWarningState,
  createLocalAnnouncementAttachmentStore,
  downloadOmsAnnouncementAttachment,
  downloadOmsAnnouncementAttachmentLocal,
  balanceWarningStateForRows,
  formatAttachmentSize,
  formatDateTimeInTimeZone,
  resolveDisplayTimeZone,
  formatMoney,
  getApiClient,
  getOmsStockSummary,
  isRealApiMode,
  listOmsAnnouncements,
  listOmsAnnouncementsLocal,
  listOmsBalanceWarnings,
  listOmsOutboundExceptions,
  mockAnnouncementCustomerId,
  MOCK_ANNOUNCEMENTS,
  MOCK_CUSTOMERS,
  MOCK_OUTBOUND_EXCEPTIONS,
  omsAnnouncementFromDto,
  omsDashboard,
  saveBlobAsDownload,
  resolveApiConfig,
  type AnnouncementAttachment,
  type BalanceWarningRow,
  type BalanceWarningState,
  type OmsAnnouncementRecord,
  type OmsStockSummary,
} from '@fleex/shared'
import { session } from '../session'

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
  if (!realMode) return
  const account = session.result?.profile.account ?? ''
  const customerId = session.result?.profile.customerId ?? resolveApiConfig().context.customerId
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
  if (warnings.status === 'fulfilled') realWarningRows.value = warnings.value
  if (stock.status === 'fulfilled') realStock.value = stock.value
  if (exceptions.status === 'fulfilled') realExceptionCount.value = exceptions.value.length
  const failed = [warnings, stock, exceptions].find((r) => r.status === 'rejected')
  if (failed?.status === 'rejected') {
    const error: unknown = failed.reason
    dashboardError.value =
      error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
  }
}

// ---------------------------------------------------------------------------
// 公告区（首页常驻呈现；与登录弹窗共用 OMS 公告回读面）
// ---------------------------------------------------------------------------

const announcements = ref<OmsAnnouncementRecord[]>([])
const announcementsError = ref('')
const announcementAttachmentError = ref('')
const mockAttachmentStore = createLocalAnnouncementAttachmentStore()
const fmtPublished = (iso: string) =>
  iso && warehouse.value ? formatDateTimeInTimeZone(iso, warehouse.value.timeZone) : iso || '—'

async function loadAnnouncements() {
  try {
    if (realMode) {
      const account = session.result?.profile.account ?? ''
      const list = await listOmsAnnouncements(getApiClient(), account)
      announcements.value = list.map(omsAnnouncementFromDto)
    } else {
      const customerId = mockAnnouncementCustomerId(customerCode.value)
      announcements.value =
        customerId == null ? [] : listOmsAnnouncementsLocal(MOCK_ANNOUNCEMENTS, customerId)
    }
  } catch (error) {
    announcementsError.value =
      error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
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
              MOCK_ANNOUNCEMENTS,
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
    announcementAttachmentError.value =
      error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
  }
}

onMounted(async () => {
  void loadAnnouncements()
  await loadDashboard()
  // 预警弹窗：进入首页时触发即弹（确认后关闭、红标保留，TC-WP07-023）
  if (warning.value.triggered) warningDialogVisible.value = true
})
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
        <div class="announcement-content" v-html="item.contentHtml" />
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
  color: #8492a6;
  font-size: 13px;
  margin-top: 12px;
}
.announcements {
  margin-top: 16px;
}
.announcements-sub {
  color: #8492a6;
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
  color: #8492a6;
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
  color: #606266;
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
</style>
