<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  closeOmsTicket,
  createMockTicket,
  createOmsTicket,
  getApiClient,
  getOmsTicket,
  isRealApiMode,
  isWorkTicketTerminal,
  listOmsBusinessWarehouses,
  listOmsTickets,
  MOCK_WORK_TICKETS,
  pageErrorText,
  queryMockTickets,
  replyMockTicket,
  replyOmsTicket,
  transitionMockTicket,
  workTicketCategoryLabel,
  workTicketPriorityLabel,
  workTicketStatusLabel,
  WORK_TICKET_CATEGORY_OPTIONS,
  WORK_TICKET_PRIORITY_OPTIONS,
  WORK_TICKET_STATUS_OPTIONS,
  downloadOmsTicketAttachment,
  getOmsTicketAttachmentSummary,
  listMockTicketAttachments,
  mockTicketAttachmentSummary,
  ticketAttachmentSummaryText,
  listOmsTicketAttachments,
  rateMockTicket,
  rateOmsTicket,
  saveBlobAsDownload,
  uploadMockTicketAttachment,
  uploadOmsTicketAttachment,
  workTicketAttachmentStatusLabel,
  type WorkTicketAttachment,
  type WorkTicketAttachmentSummary,
  type MockWorkTicket,
  type WorkTicketCategory,
  type WorkTicketDetailDto,
  type WorkTicketDto,
  type WorkTicketPriority,
  type WorkTicketStatus,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session } from '../session'
import { useMenuGate } from '../menu-gate'

/**
 * 工单（OMS 客户面，深挖三十六轮，契约 OMS v1.0.42，backend §156）：
 * 菜单 oms.warehouse-service.workorders（OMS-2.8）落真页。建单
 * account 定归属客户（不自报 customerId）、可绑仓库/关联单号；列表
 * 状态筛选 + 服务端分页；详情含回复线程，客户回复 WAITING_CUSTOMER
 * 自动转处理中；仅 RESOLVED 可确认关闭，终态不可回复。mock 本地集
 * 同语义（queryMockTickets/createMockTicket/replyMockTicket）。
 */
const canAccess = useMenuGate('oms.warehouse-service.workorders')
const realMode = isRealApiMode()
const account = computed(() => session.result?.profile.account ?? '')
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const loadSeq = useRequestSeq()
const detailSeq = useRequestSeq()

const filter = reactive({ status: '' as WorkTicketStatus | '' })
const page = ref(1)
const pageSize = ref(10)
const total = ref(0)
const rows = ref<WorkTicketDto[]>([])
const error = ref('')
const busy = ref(false)

const warehouseOptions = ref<Array<{ value: number; label: string }>>([])

async function loadWarehouses() {
  if (!realMode) {
    warehouseOptions.value = (session.result?.warehouses ?? [])
      .filter((w) => w.id !== undefined)
      .map((w) => ({ value: w.id as number, label: `${w.name}（${w.code}）` }))
    return
  }
  try {
    const list = await listOmsBusinessWarehouses(getApiClient())
    warehouseOptions.value = list.map((w) => ({ value: w.id, label: `${w.name}（${w.code}）` }))
  } catch (e) {
    error.value = `仓库目录加载失败：${pageErrorText(e)}`
  }
}

async function load() {
  const isCurrent = loadSeq.begin()
  if (!realMode) {
    const pageDto = queryMockTickets(
      { status: filter.status || undefined, customerCode: customerCode.value },
      page.value - 1,
      pageSize.value,
    )
    rows.value = pageDto.items
    total.value = pageDto.total
    error.value = ''
    return
  }
  if (!account.value) {
    error.value = '会话上下文缺失：无登录账号，无法加载工单'
    return
  }
  try {
    const pageDto = await listOmsTickets(getApiClient(), account.value, {
      status: filter.status || undefined,
      page: page.value - 1,
      size: pageSize.value,
    })
    if (!isCurrent()) return
    rows.value = pageDto.items
    total.value = pageDto.total
    error.value = ''
  } catch (e) {
    if (!isCurrent()) return
    error.value = `工单列表回读失败：${pageErrorText(e)}`
  }
}
function query() {
  page.value = 1
  void load()
}

// --- 建单 ---
const createVisible = ref(false)
const createForm = reactive({
  warehouseId: undefined as number | undefined,
  category: 'GENERAL' as WorkTicketCategory,
  priority: 'NORMAL' as WorkTicketPriority,
  title: '',
  description: '',
  relatedDocNo: '',
})
async function submitCreate() {
  if (busy.value) return
  if (!createForm.title.trim()) {
    error.value = '工单标题不能为空'
    return
  }
  busy.value = true
  try {
    const payload = {
      warehouseId: createForm.warehouseId,
      category: createForm.category,
      priority: createForm.priority,
      title: createForm.title.trim(),
      description: createForm.description.trim() || undefined,
      relatedDocNo: createForm.relatedDocNo.trim() || undefined,
    }
    if (realMode) {
      await createOmsTicket(getApiClient(), account.value, payload)
    } else {
      const warehouseCode =
        (session.result?.warehouses ?? []).find((w) => w.id === createForm.warehouseId)?.code ??
        null
      createMockTicket(payload, {
        customerCode: customerCode.value,
        warehouseCode,
        source: 'OMS',
      })
    }
    createVisible.value = false
    createForm.title = ''
    createForm.description = ''
    createForm.relatedDocNo = ''
    error.value = ''
    ElMessage.success('工单已提交，运营处理后在此回复')
    await load()
  } catch (e) {
    error.value = `工单提交失败：${pageErrorText(e)}`
  } finally {
    busy.value = false
  }
}

// --- 详情/回复/关闭 ---
const detailVisible = ref(false)
const detail = ref<WorkTicketDetailDto | null>(null)
const replyContent = ref('')
async function openDetail(row: WorkTicketDto) {
  const isCurrent = detailSeq.begin()
  detailVisible.value = true
  void loadAttachments(row.id)
  replyContent.value = ''
  ratingScore.value = 0
  ratingComment.value = ''
  if (!realMode) {
    const found = MOCK_WORK_TICKETS.find((t) => t.id === row.id) as MockWorkTicket | undefined
    detail.value = found ? { ticket: found, replies: found.replies } : null
    return
  }
  try {
    const dto = await getOmsTicket(getApiClient(), account.value, row.id)
    if (!isCurrent()) return
    detail.value = dto
    error.value = ''
  } catch (e) {
    if (!isCurrent()) return
    error.value = `工单详情回读失败：${pageErrorText(e)}`
  }
}

// --- 工单附件（深挖三十七轮）：仅 READY 可下载、QUARANTINED 明示不可下、
// 终态禁上传、越界/隔离 404 原文透传；mock 本地集同语义 ---
const attachments = ref<WorkTicketAttachment[]>([])
// 深挖三十八轮：附件容量汇总呈现（count/总量/上限/剩余，后端 summary 字段不臆造）
const attachmentSummary = ref<WorkTicketAttachmentSummary | null>(null)
const attachmentError = ref('')
const attachmentBusy = ref(false)
const attachmentFileInput = ref<HTMLInputElement | null>(null)
async function loadAttachments(ticketId: number) {
  attachmentError.value = ''
  attachments.value = []
  attachmentSummary.value = null
  try {
    attachments.value = realMode
      ? await listOmsTicketAttachments(getApiClient(), account.value, ticketId)
      : listMockTicketAttachments(ticketId)
    attachmentSummary.value = realMode
      ? await getOmsTicketAttachmentSummary(getApiClient(), account.value, ticketId)
      : mockTicketAttachmentSummary(ticketId)
  } catch (e) {
    attachmentError.value = `工单附件回读失败：${pageErrorText(e)}`
  }
}
async function onAttachmentFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file || !detail.value || attachmentBusy.value) return
  if (file.size > 10 * 1024 * 1024) {
    attachmentError.value = '工单附件超过 10MB 上限'
    return
  }
  attachmentBusy.value = true
  try {
    if (realMode) {
      await uploadOmsTicketAttachment(getApiClient(), account.value, detail.value.ticket.id, file)
    } else {
      uploadMockTicketAttachment(detail.value.ticket.id, file, 'OMS', account.value)
    }
    attachmentError.value = ''
    ElMessage.success('附件已上传')
    await loadAttachments(detail.value.ticket.id)
  } catch (e) {
    attachmentError.value = `附件上传失败：${pageErrorText(e)}`
  } finally {
    attachmentBusy.value = false
  }
}
async function downloadAttachment(att: WorkTicketAttachment) {
  if (!detail.value || !att.downloadable) return
  try {
    if (realMode) {
      saveBlobAsDownload(await downloadOmsTicketAttachment(getApiClient(), account.value, detail.value.ticket.id, att.id))
    } else {
      attachmentError.value = '演示模式附件无文件体，真实环境经鉴权代理下载'
    }
  } catch (e) {
    attachmentError.value = `附件下载失败：${pageErrorText(e)}`
  }
}

// --- 满意度评价（深挖三十七轮）：RESOLVED/CLOSED 后一次 1~5 分定版 ---
const ratingScore = ref(0)
const ratingComment = ref('')
async function submitRating() {
  if (!detail.value || busy.value) return
  if (!Number.isInteger(ratingScore.value) || ratingScore.value < 1 || ratingScore.value > 5) {
    error.value = '请选择 1~5 分满意度评分'
    return
  }
  busy.value = true
  try {
    if (realMode) {
      await rateOmsTicket(
        getApiClient(),
        account.value,
        detail.value.ticket.id,
        ratingScore.value,
        ratingComment.value.trim() || undefined,
      )
    } else {
      rateMockTicket(
        detail.value.ticket.id,
        account.value,
        ratingScore.value,
        ratingComment.value.trim() || undefined,
      )
    }
    error.value = ''
    ElMessage.success('评价已提交，评分定版不可改')
    await refreshDetail()
    await load()
  } catch (e) {
    error.value = `评价失败：${pageErrorText(e)}`
  } finally {
    busy.value = false
  }
}
async function refreshDetail() {
  if (detail.value) await openDetail(detail.value.ticket)
}
async function submitReply() {
  if (!detail.value || busy.value) return
  if (!replyContent.value.trim()) {
    error.value = '回复内容不能为空'
    return
  }
  busy.value = true
  try {
    if (realMode) {
      await replyOmsTicket(
        getApiClient(),
        account.value,
        detail.value.ticket.id,
        replyContent.value,
      )
    } else {
      replyMockTicket(detail.value.ticket.id, 'OMS', account.value, replyContent.value)
    }
    replyContent.value = ''
    error.value = ''
    ElMessage.success('回复已发送')
    await refreshDetail()
    await load()
  } catch (e) {
    error.value = `回复失败：${pageErrorText(e)}`
  } finally {
    busy.value = false
  }
}
async function submitClose() {
  if (!detail.value || busy.value) return
  busy.value = true
  try {
    if (realMode) {
      await closeOmsTicket(getApiClient(), account.value, detail.value.ticket.id)
    } else {
      transitionMockTicket(detail.value.ticket.id, 'CLOSED')
    }
    error.value = ''
    ElMessage.success('工单已关闭')
    await refreshDetail()
    await load()
  } catch (e) {
    error.value = `关闭失败：${pageErrorText(e)}`
  } finally {
    busy.value = false
  }
}

onMounted(() => {
  if (canAccess.value) {
    void loadWarehouses()
    void load()
  }
})
</script>

<template>
  <div>
    <h2 class="page-title">工单</h2>
    <template v-if="!canAccess">
      <el-alert
        type="warning"
        show-icon
        :closable="false"
        data-testid="oms-tickets-forbidden"
        title="当前账号角色无「工单」权限：本页不可见（菜单未装配，直链同样收口）。"
      />
    </template>
    <template v-else>
      <el-alert
        v-if="error"
        type="error"
        :closable="false"
        :title="error"
        data-testid="oms-tickets-error"
        class="load-error"
      />
      <el-form inline class="filter-form">
        <el-form-item label="状态">
          <el-select
            v-model="filter.status"
            clearable
            placeholder="全部状态"
            data-testid="oms-tickets-filter-status"
            style="width: 170px"
          >
            <el-option
              v-for="option in WORK_TICKET_STATUS_OPTIONS"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" data-testid="oms-tickets-query" @click="query">查询</el-button>
          <el-button type="primary" data-testid="oms-tickets-create" @click="createVisible = true">
            新建工单
          </el-button>
        </el-form-item>
      </el-form>
      <el-table :data="rows" border data-testid="oms-tickets-table">
        <el-table-column prop="docNo" label="工单号" min-width="150" />
        <el-table-column prop="title" label="标题" min-width="220" />
        <el-table-column label="类别" width="90">
          <template #default="{ row }">{{ workTicketCategoryLabel(row.category) }}</template>
        </el-table-column>
        <el-table-column label="优先级" width="90">
          <template #default="{ row }">{{ workTicketPriorityLabel(row.priority) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="120">
          <template #default="{ row }">{{ workTicketStatusLabel(row.status) }}</template>
        </el-table-column>
        <el-table-column label="关联单号" min-width="150">
          <template #default="{ row }">{{ row.relatedDocNo || '—' }}</template>
        </el-table-column>
        <el-table-column prop="createdAt" label="创建时间" min-width="180" />
        <el-table-column label="操作" width="100">
          <template #default="{ row }">
            <el-button
              size="small"
              :data-testid="`oms-tickets-row-view-${row.docNo}`"
              @click="openDetail(row)"
              >详情</el-button
            >
          </template>
        </el-table-column>
      </el-table>
      <el-empty v-if="rows.length === 0" description="暂无工单（筛选无命中）" />
      <el-pagination
        v-model:current-page="page"
        v-model:page-size="pageSize"
        :total="total"
        :page-sizes="[10, 20, 50]"
        layout="total, sizes, prev, pager, next"
        data-testid="oms-tickets-pagination"
        class="pagination"
        @current-change="load"
        @size-change="query"
      />

      <el-dialog
        v-model="createVisible"
        title="新建工单"
        width="560px"
        data-testid="oms-tickets-create-dialog"
      >
        <el-form label-width="90px">
          <el-form-item label="标题">
            <el-input
              v-model="createForm.title"
              data-testid="oms-tickets-create-title"
              placeholder="一句话说明问题"
            />
          </el-form-item>
          <el-form-item label="类别">
            <el-select
              v-model="createForm.category"
              data-testid="oms-tickets-create-category"
              style="width: 200px"
            >
              <el-option
                v-for="option in WORK_TICKET_CATEGORY_OPTIONS"
                :key="option.value"
                :label="option.label"
                :value="option.value"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="优先级">
            <el-select
              v-model="createForm.priority"
              data-testid="oms-tickets-create-priority"
              style="width: 200px"
            >
              <el-option
                v-for="option in WORK_TICKET_PRIORITY_OPTIONS"
                :key="option.value"
                :label="option.label"
                :value="option.value"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="仓库">
            <el-select
              v-model="createForm.warehouseId"
              clearable
              placeholder="可选，绑定仓库后仓内可见"
              data-testid="oms-tickets-create-warehouse"
              style="width: 260px"
            >
              <el-option
                v-for="option in warehouseOptions"
                :key="option.value"
                :label="option.label"
                :value="option.value"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="关联单号">
            <el-input
              v-model="createForm.relatedDocNo"
              data-testid="oms-tickets-create-related"
              placeholder="可选，如出库单号/入库单号"
            />
          </el-form-item>
          <el-form-item label="描述">
            <el-input
              v-model="createForm.description"
              type="textarea"
              :rows="4"
              data-testid="oms-tickets-create-description"
              placeholder="问题细节、期望处理方式"
            />
          </el-form-item>
        </el-form>
        <template #footer>
          <el-button data-testid="oms-tickets-create-cancel" @click="createVisible = false"
            >取消</el-button
          >
          <el-button
            type="primary"
            data-testid="oms-tickets-create-submit"
            :loading="busy"
            :disabled="busy"
            @click="submitCreate"
          >
            提交工单
          </el-button>
        </template>
      </el-dialog>

      <el-dialog
        v-model="detailVisible"
        title="工单详情"
        width="640px"
        data-testid="oms-tickets-detail-dialog"
      >
        <template v-if="detail">
          <el-descriptions :column="2" border>
            <el-descriptions-item label="工单号">{{ detail.ticket.docNo }}</el-descriptions-item>
            <el-descriptions-item label="状态">
              {{ workTicketStatusLabel(detail.ticket.status) }}
            </el-descriptions-item>
            <el-descriptions-item label="标题" :span="2">{{
              detail.ticket.title
            }}</el-descriptions-item>
            <el-descriptions-item label="类别">
              {{ workTicketCategoryLabel(detail.ticket.category) }}
            </el-descriptions-item>
            <el-descriptions-item label="优先级">
              {{ workTicketPriorityLabel(detail.ticket.priority) }}
            </el-descriptions-item>
            <el-descriptions-item label="关联单号">
              {{ detail.ticket.relatedDocNo || '—' }}
            </el-descriptions-item>
            <el-descriptions-item label="处理人">{{
              detail.ticket.assignee || '—'
            }}</el-descriptions-item>
            <el-descriptions-item label="描述" :span="2">
              {{ detail.ticket.description || '—' }}
            </el-descriptions-item>
            <el-descriptions-item v-if="detail.ticket.resolution" label="解决结论" :span="2">
              {{ detail.ticket.resolution }}
            </el-descriptions-item>
          </el-descriptions>
          <div
            v-if="detail.ticket.status === 'RESOLVED' || detail.ticket.status === 'CLOSED'"
            class="rating"
            data-testid="oms-tickets-rating"
          >
            <template v-if="detail.ticket.satisfactionScore != null">
              <p data-testid="oms-tickets-rating-done">
                满意度评价：{{ detail.ticket.satisfactionScore }} 分
                <span v-if="detail.ticket.satisfactionComment">
                  · {{ detail.ticket.satisfactionComment }}
                </span>
                （已定版不可改）
              </p>
            </template>
            <template v-else>
              <p>满意度评价（一次评价，定版不可改）</p>
              <el-rate v-model="ratingScore" data-testid="oms-tickets-rating-score" />
              <el-input
                v-model="ratingComment"
                data-testid="oms-tickets-rating-comment"
                placeholder="评价说明（可选）"
              />
              <el-button
                type="primary"
                size="small"
                data-testid="oms-tickets-rating-submit"
                :loading="busy"
                :disabled="busy"
                @click="submitRating"
              >
                提交评价
              </el-button>
            </template>
          </div>
          <div class="attachments" data-testid="oms-tickets-attachments">
            <p class="attachments-head">
              附件（单文件 ≤10MB、最多 10 份，仅扫描通过可下载）
              <el-button
                v-if="!isWorkTicketTerminal(detail.ticket.status)"
                size="small"
                data-testid="oms-tickets-attachment-upload"
                :loading="attachmentBusy"
                :disabled="attachmentBusy"
                @click="attachmentFileInput?.click()"
              >
                上传附件
              </el-button>
              <span v-else class="note" data-testid="oms-tickets-attachment-terminal">
                工单已终态，不可上传附件
              </span>
            </p>
            <p
              v-if="attachmentSummary"
              class="note"
              data-testid="oms-tickets-attachment-summary"
            >
              {{ ticketAttachmentSummaryText(attachmentSummary) }}
            </p>
            <input
              ref="attachmentFileInput"
              type="file"
              hidden
              data-testid="oms-tickets-attachment-file"
              @change="onAttachmentFileChange"
            />
            <el-alert
              v-if="attachmentError"
              type="error"
              :closable="false"
              :title="attachmentError"
              data-testid="oms-tickets-attachment-error"
            />
            <p v-if="attachments.length === 0" class="note">暂无附件</p>
            <div
              v-for="att in attachments"
              :key="att.id"
              class="attachment-row"
              :data-testid="`oms-tickets-attachment-${att.id}`"
            >
              <span>{{ att.fileName }}（{{ att.sizeBytes }} 字节）</span>
              <span>{{ workTicketAttachmentStatusLabel(att.status) }}</span>
              <el-button
                v-if="att.downloadable"
                size="small"
                :data-testid="`oms-tickets-attachment-download-${att.id}`"
                @click="downloadAttachment(att)"
              >
                下载
              </el-button>
              <span
                v-else
                class="note"
                :data-testid="`oms-tickets-attachment-blocked-${att.id}`"
              >
                不可下载
              </span>
            </div>
          </div>
          <div class="replies" data-testid="oms-tickets-replies">
            <p v-if="detail.replies.length === 0" class="note">暂无回复</p>
            <div v-for="reply in detail.replies" :key="reply.id" class="reply">
              <p class="reply-head">
                {{ reply.authorEnd }} · {{ reply.authorAccount }} · {{ reply.createdAt }}
              </p>
              <p>{{ reply.content }}</p>
            </div>
          </div>
          <template v-if="!isWorkTicketTerminal(detail.ticket.status)">
            <el-input
              v-model="replyContent"
              type="textarea"
              :rows="3"
              data-testid="oms-tickets-reply-input"
              placeholder="回复内容"
            />
            <div class="detail-actions">
              <el-button
                type="primary"
                data-testid="oms-tickets-reply-submit"
                :loading="busy"
                :disabled="busy"
                @click="submitReply"
              >
                发送回复
              </el-button>
              <el-button
                v-if="detail.ticket.status === 'RESOLVED'"
                data-testid="oms-tickets-close"
                :loading="busy"
                :disabled="busy"
                @click="submitClose"
              >
                确认关闭
              </el-button>
            </div>
          </template>
          <p v-else class="note">工单已终态，不可回复。</p>
        </template>
      </el-dialog>
    </template>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.filter-form {
  margin-bottom: 4px;
}
.load-error {
  margin-bottom: 12px;
}
.pagination {
  margin-top: 12px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
}
.rating {
  margin: 14px 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
  font-size: 13px;
}
.attachments {
  margin: 14px 0;
}
.attachments-head {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 13px;
}
.attachment-row {
  display: flex;
  align-items: center;
  gap: 10px;
  border: 1px solid var(--fs-divider);
  border-radius: 4px;
  padding: 6px 12px;
  margin-bottom: 6px;
  font-size: 13px;
}
.rating {
  margin: 14px 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
  font-size: 13px;
}
.attachments {
  margin: 14px 0;
}
.attachments-head {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 13px;
}
.attachment-row {
  display: flex;
  align-items: center;
  gap: 10px;
  border: 1px solid #ebeef5;
  border-radius: 4px;
  padding: 6px 12px;
  margin-bottom: 6px;
  font-size: 13px;
}
.replies {
  margin: 14px 0;
}
.reply {
  border: 1px solid var(--fs-divider);
  border-radius: 4px;
  padding: 8px 12px;
  margin-bottom: 8px;
}
.reply-head {
  color: var(--fs-text-secondary);
  font-size: 12px;
  margin: 0 0 4px;
}
.detail-actions {
  margin-top: 10px;
  display: flex;
  gap: 8px;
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
