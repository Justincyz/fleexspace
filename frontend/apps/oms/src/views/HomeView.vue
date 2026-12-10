<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessageBox } from 'element-plus'
import {
  ApiError,
  formatAttachmentSize,
  formatDateTimeInTimeZone,
  formatMoney,
  getApiClient,
  isRealApiMode,
  listOmsAnnouncements,
  listOmsAnnouncementsLocal,
  mockAnnouncementCustomerId,
  MOCK_ANNOUNCEMENTS,
  MOCK_CUSTOMERS,
  MOCK_OUTBOUND_EXCEPTIONS,
  omsAnnouncementFromDto,
  omsDashboard,
  type OmsAnnouncementRecord,
} from '@fleex/shared'
import { session } from '../session'

/**
 * OMS 首页仪表盘（第 4 波 #27，替换第 0 波占位）：
 * 资产卡（余额/可下单）、库存卡（OMS 口径：在库含锁定 + 在途，与 WMS 口径差明示）、
 * 异常订单卡（入口至异常队列）、余额预警弹窗（可下单金额 < 预警余额触发，OMS 实时比对）。
 * 公告区（P0010 / 规格 §10.4，契约 OMS v1.0.22；后端 §67）：本客户可见的
 * 已发布公告（发布时间倒序），永久展示者带「常驻」标记常驻于此；可见性
 * 由服务端按账号归属客户定界（real）/ 本地规则同语义（mock），草稿、
 * 已废弃与受众外公告不呈现。字段只用 OmsAnnouncementView 展示字段。
 * 新公告的登录弹窗在壳层呈现（进应用拉待确认集、确认后不再弹）。
 */
const router = useRouter()
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const customer = computed(() => MOCK_CUSTOMERS.find((c) => c.code === customerCode.value))
const warehouse = computed(() =>
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode),
)
const nowInWarehouseTz = computed(() =>
  warehouse.value
    ? formatDateTimeInTimeZone(new Date().toISOString(), warehouse.value.timeZone)
    : '-',
)
const dash = computed(() => omsDashboard(customerCode.value, MOCK_OUTBOUND_EXCEPTIONS))

// ---------------------------------------------------------------------------
// 公告区（首页常驻呈现；与登录弹窗共用 OMS 公告回读面）
// ---------------------------------------------------------------------------

const realMode = isRealApiMode()
const announcements = ref<OmsAnnouncementRecord[]>([])
const announcementsError = ref('')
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

onMounted(async () => {
  void loadAnnouncements()
  if (dash.value.balanceWarning && customer.value) {
    try {
      await ElMessageBox.alert(
        `可下单金额 ${formatMoney(dash.value.orderable)} 已低于预警余额 ${formatMoney(customer.value.warningBalance)}，请及时充值。`,
        '余额预警',
        { confirmButtonText: '知道了' },
      )
    } catch {
      /* 关闭弹窗不影响页面 */
    }
  }
})
</script>

<template>
  <div>
    <h2 class="page-title">OMS 首页</h2>
    <el-alert
      v-if="dash.balanceWarning"
      type="error"
      :closable="false"
      class="warning"
      title="余额预警：可下单金额已低于预警余额（OMS 实时比对口径）"
    />
    <el-row :gutter="16">
      <el-col :span="8">
        <el-card header="账号资产">
          <p>可用余额：{{ formatMoney(dash.balance) }} {{ dash.currency }}</p>
          <p>可下单金额：{{ formatMoney(dash.orderable) }}（余额 + 授信，授信按币种）</p>
          <p>
            当前仓库：{{ warehouse?.name }}（{{ warehouse?.code }}）· 当地时间
            {{ nowInWarehouseTz }}
          </p>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card header="库存概览（OMS 口径）">
          <p>
            在库总数：{{ dash.stockTotalOmsCaliber }}（OMS 口径 = 在库 {{ dash.stockInWarehouse }} +
            在途）
          </p>
          <p>在途：{{ dash.stockInTransit }}</p>
          <p>可用 SKU：{{ dash.availableSkuOmsCaliber }}（在册已审核产品数，含系统自动生成产品）</p>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card header="异常订单">
          <p>待处置异常：{{ dash.openExceptionCount }} 单</p>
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
    <p class="note">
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
          <li v-for="att in item.attachments" :key="att.fileName">
            附件：{{ att.fileName }}（{{ formatAttachmentSize(att.sizeBytes) }}）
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
</style>
