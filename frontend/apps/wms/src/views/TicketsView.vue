<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  getApiClient,
  getWmsTicket,
  isRealApiMode,
  isWorkTicketTerminal,
  listWmsTickets,
  MOCK_WORK_TICKETS,
  pageErrorText,
  queryMockTickets,
  replyMockTicket,
  replyWmsTicket,
  transitionMockTicket,
  transitionWmsTicket,
  workTicketCategoryLabel,
  workTicketPriorityLabel,
  workTicketStatusLabel,
  WORK_TICKET_STATUS_OPTIONS,
  WORK_TICKET_TRANSITIONS,
  downloadWmsTicketAttachment,
  getWmsTicketAttachmentSummary,
  listMockTicketAttachments,
  mockTicketAttachmentSummary,
  ticketAttachmentSummaryText,
  listWmsTicketAttachments,
  saveBlobAsDownload,
  uploadMockTicketAttachment,
  uploadWmsTicketAttachment,
  workTicketAttachmentStatusLabel,
  type WorkTicketAttachment,
  type WorkTicketAttachmentSummary,
  type WorkTicketDetailDto,
  type WorkTicketDto,
  type WorkTicketStatus,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
import { useMenuGate } from '../menu-gate'

/**
 * 工单（WMS 本仓面，深挖三十六轮，契约 WMS v1.0.33，backend §156）：
 * 菜单 wms.workorders（WMS-7.1）落真页。只见绑定本仓的工单
 * （warehouseId 必带、他仓 404）；状态筛选 + 服务端分页；详情回复
 * 线程；仓内回复 OPEN 自动转处理中；状态流转只呈现合法目标，解决
 * 须结论，终态不可回复/流转。mock 本地集按当前仓代码同语义。
 */
const canAccess = useMenuGate('wms.workorders')
const realMode = isRealApiMode()
const operator = computed(() => session.result?.profile.account ?? '')
const currentWarehouseId = computed<number | undefined>(() => sessionContext().warehouseId)
const loadSeq = useRequestSeq()
const detailSeq = useRequestSeq()

const filter = reactive({ status: '' as WorkTicketStatus | '' })
const page = ref(1)
const pageSize = ref(10)
const total = ref(0)
const rows = ref<WorkTicketDto[]>([])
const error = ref('')
const busy = ref(false)

async function load() {
  const isCurrent = loadSeq.begin()
  if (!realMode) {
    const pageDto = queryMockTickets(
      {
        status: filter.status || undefined,
        warehouseCode: session.currentWarehouseCode,
      },
      page.value - 1,
      pageSize.value,
    )
    rows.value = pageDto.items
    total.value = pageDto.total
    error.value = ''
    return
  }
  const warehouseId = currentWarehouseId.value
  if (warehouseId === undefined) {
    error.value = '会话上下文缺失：无当前仓库 id，无法加载本仓工单'
    return
  }
  try {
    const pageDto = await listWmsTickets(getApiClient(), warehouseId, {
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
    error.value = `本仓工单列表回读失败：${pageErrorText(e)}`
  }
}
function query() {
  page.value = 1
  void load()
}

const detailVisible = ref(false)
const detail = ref<WorkTicketDetailDto | null>(null)
const replyContent = ref('')
const targetStatus = ref<WorkTicketStatus | ''>('')
const resolution = ref('')
const transitionOptions = computed(() =>
  detail.value
    ? WORK_TICKET_TRANSITIONS[detail.value.ticket.status].map((value) => ({
        value,
        label: workTicketStatusLabel(value),
      }))
    : [],
)
async function openDetail(row: WorkTicketDto) {
  const isCurrent = detailSeq.begin()
  detailVisible.value = true
  void loadAttachments(row.id)
  replyContent.value = ''
  targetStatus.value = ''
  resolution.value = ''
  if (!realMode) {
    const found = MOCK_WORK_TICKETS.find((t) => t.id === row.id)
    detail.value = found ? { ticket: found, replies: found.replies } : null
    return
  }
  const warehouseId = currentWarehouseId.value
  if (warehouseId === undefined) {
    error.value = '会话上下文缺失：无当前仓库 id，无法加载工单详情'
    return
  }
  try {
    const dto = await getWmsTicket(getApiClient(), warehouseId, row.id)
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
      ? await listWmsTicketAttachments(getApiClient(), currentWarehouseId.value as number, ticketId)
      : listMockTicketAttachments(ticketId)
    attachmentSummary.value = realMode
      ? await getWmsTicketAttachmentSummary(getApiClient(), currentWarehouseId.value as number, ticketId)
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
      await uploadWmsTicketAttachment(getApiClient(), currentWarehouseId.value as number, detail.value.ticket.id, file)
    } else {
      uploadMockTicketAttachment(detail.value.ticket.id, file, 'WMS', operator.value)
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
      saveBlobAsDownload(await downloadWmsTicketAttachment(getApiClient(), currentWarehouseId.value as number, detail.value.ticket.id, att.id))
    } else {
      attachmentError.value = '演示模式附件无文件体，真实环境经鉴权代理下载'
    }
  } catch (e) {
    attachmentError.value = `附件下载失败：${pageErrorText(e)}`
  }
}
async function refreshDetail() {
  if (detail.value) await openDetail(detail.value.ticket)
}
async function runAction(action: () => Promise<void>, success: string) {
  if (busy.value) return
  busy.value = true
  try {
    await action()
    error.value = ''
    ElMessage.success(success)
    await refreshDetail()
    await load()
  } catch (e) {
    error.value = pageErrorText(e)
  } finally {
    busy.value = false
  }
}
function submitReply() {
  if (!detail.value) return
  if (!replyContent.value.trim()) {
    error.value = '回复内容不能为空'
    return
  }
  const id = detail.value.ticket.id
  const content = replyContent.value
  void runAction(async () => {
    if (realMode) {
      const warehouseId = currentWarehouseId.value
      if (warehouseId === undefined) throw new Error('会话上下文缺失：无当前仓库 id')
      await replyWmsTicket(getApiClient(), warehouseId, id, content)
    } else {
      replyMockTicket(id, 'WMS', operator.value, content)
    }
    replyContent.value = ''
  }, '回复已发送')
}
function submitStatus() {
  if (!detail.value) return
  if (!targetStatus.value) {
    error.value = '请选择目标状态'
    return
  }
  if (targetStatus.value === 'RESOLVED' && !resolution.value.trim()) {
    error.value = '解决工单须填写结论（处置必有落点）'
    return
  }
  const id = detail.value.ticket.id
  const target = targetStatus.value
  const text = resolution.value.trim() || undefined
  void runAction(async () => {
    if (realMode) {
      const warehouseId = currentWarehouseId.value
      if (warehouseId === undefined) throw new Error('会话上下文缺失：无当前仓库 id')
      await transitionWmsTicket(getApiClient(), warehouseId, id, target, text)
    } else {
      transitionMockTicket(id, target, text)
    }
  }, '工单状态已流转')
}

onMounted(() => {
  if (canAccess.value) void load()
})
watch(
  () => session.currentWarehouseCode,
  () => {
    if (realMode && canAccess.value) void load()
  },
)
</script>

<template>
  <div>
    <h2 class="page-title">工单（{{ session.currentWarehouseCode }}）</h2>
    <template v-if="!canAccess">
      <el-alert
        type="warning"
        show-icon
        :closable="false"
        data-testid="wms-tickets-forbidden"
        title="当前账号角色无「工单」权限：本页不可见（菜单未装配，直链同样收口）。"
      />
    </template>
    <template v-else>
      <el-alert
        v-if="error"
        type="error"
        :closable="false"
        :title="error"
        data-testid="wms-tickets-error"
        class="load-error"
      />
      <el-form inline class="filter-form">
        <el-form-item label="状态">
          <el-select
            v-model="filter.status"
            clearable
            placeholder="全部状态"
            data-testid="wms-tickets-filter-status"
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
          <el-button type="primary" data-testid="wms-tickets-query" @click="query">查询</el-button>
        </el-form-item>
      </el-form>
      <el-table :data="rows" border data-testid="wms-tickets-table">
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
        <el-table-column label="处理人" width="110">
          <template #default="{ row }">{{ row.assignee || '—' }}</template>
        </el-table-column>
        <el-table-column prop="createdAt" label="创建时间" min-width="180" />
        <el-table-column label="操作" width="100">
          <template #default="{ row }">
            <el-button
              size="small"
              :data-testid="`wms-tickets-row-view-${row.docNo}`"
              @click="openDetail(row)"
              >详情</el-button
            >
          </template>
        </el-table-column>
      </el-table>
      <el-empty v-if="rows.length === 0" description="暂无本仓工单（筛选无命中）" />
      <el-pagination
        v-model:current-page="page"
        v-model:page-size="pageSize"
        :total="total"
        :page-sizes="[10, 20, 50]"
        layout="total, sizes, prev, pager, next"
        data-testid="wms-tickets-pagination"
        class="pagination"
        @current-change="load"
        @size-change="query"
      />

      <el-dialog
        v-model="detailVisible"
        title="工单详情"
        width="680px"
        data-testid="wms-tickets-detail-dialog"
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
                      <el-descriptions-item
              v-if="detail.ticket.satisfactionScore != null"
              label="满意度"
              :span="2"
            >
              <span data-testid="wms-tickets-satisfaction">
                {{ detail.ticket.satisfactionScore }} 分
                <span v-if="detail.ticket.satisfactionComment">
                  · {{ detail.ticket.satisfactionComment }}
                </span>
              </span>
            </el-descriptions-item>
</el-descriptions>
          <div class="attachments" data-testid="wms-tickets-attachments">
            <p class="attachments-head">
              附件（单文件 ≤10MB、最多 10 份，仅扫描通过可下载）
              <el-button
                v-if="!isWorkTicketTerminal(detail.ticket.status)"
                size="small"
                data-testid="wms-tickets-attachment-upload"
                :loading="attachmentBusy"
                :disabled="attachmentBusy"
                @click="attachmentFileInput?.click()"
              >
                上传附件
              </el-button>
              <span v-else class="note" data-testid="wms-tickets-attachment-terminal">
                工单已终态，不可上传附件
              </span>
            </p>
            <p
              v-if="attachmentSummary"
              class="note"
              data-testid="wms-tickets-attachment-summary"
            >
              {{ ticketAttachmentSummaryText(attachmentSummary) }}
            </p>
            <input
              ref="attachmentFileInput"
              type="file"
              hidden
              data-testid="wms-tickets-attachment-file"
              @change="onAttachmentFileChange"
            />
            <el-alert
              v-if="attachmentError"
              type="error"
              :closable="false"
              :title="attachmentError"
              data-testid="wms-tickets-attachment-error"
            />
            <p v-if="attachments.length === 0" class="note">暂无附件</p>
            <div
              v-for="att in attachments"
              :key="att.id"
              class="attachment-row"
              :data-testid="`wms-tickets-attachment-${att.id}`"
            >
              <span>{{ att.fileName }}（{{ att.sizeBytes }} 字节）</span>
              <span>{{ workTicketAttachmentStatusLabel(att.status) }}</span>
              <el-button
                v-if="att.downloadable"
                size="small"
                :data-testid="`wms-tickets-attachment-download-${att.id}`"
                @click="downloadAttachment(att)"
              >
                下载
              </el-button>
              <span
                v-else
                class="note"
                :data-testid="`wms-tickets-attachment-blocked-${att.id}`"
              >
                不可下载
              </span>
            </div>
          </div>
          <div class="replies" data-testid="wms-tickets-replies">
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
              data-testid="wms-tickets-reply-input"
              placeholder="回复内容"
            />
            <div class="detail-actions">
              <el-button
                type="primary"
                data-testid="wms-tickets-reply-submit"
                :loading="busy"
                :disabled="busy"
                @click="submitReply"
              >
                发送回复
              </el-button>
            </div>
            <el-form inline class="action-form">
              <el-form-item label="流转至">
                <el-select
                  v-model="targetStatus"
                  placeholder="合法目标状态"
                  data-testid="wms-tickets-status-select"
                  style="width: 180px"
                >
                  <el-option
                    v-for="option in transitionOptions"
                    :key="option.value"
                    :label="option.label"
                    :value="option.value"
                  />
                </el-select>
              </el-form-item>
              <el-form-item v-if="targetStatus === 'RESOLVED'" label="解决结论">
                <el-input
                  v-model="resolution"
                  data-testid="wms-tickets-resolution-input"
                  placeholder="必填（处置必有落点）"
                  style="width: 260px"
                />
              </el-form-item>
              <el-form-item>
                <el-button
                  data-testid="wms-tickets-status-submit"
                  :disabled="busy"
                  @click="submitStatus"
                >
                  流转状态
                </el-button>
              </el-form-item>
            </el-form>
          </template>
          <p v-else class="note">工单已终态，不可回复/流转。</p>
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
  margin: 10px 0;
  display: flex;
  gap: 8px;
}
.action-form {
  margin-top: 10px;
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
