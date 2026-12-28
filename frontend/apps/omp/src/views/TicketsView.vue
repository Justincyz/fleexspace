<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  assignMockTicket,
  assignOmpTicket,
  createMockTicket,
  createOmpTicket,
  getApiClient,
  getOmpTicket,
  isRealApiMode,
  isWorkTicketTerminal,
  listOmpCustomers,
  listOmpTickets,
  listOmpWarehouses,
  MOCK_WORK_TICKETS,
  pageErrorText,
  queryMockTickets,
  replyMockTicket,
  replyOmpTicket,
  transitionMockTicket,
  transitionOmpTicket,
  workTicketCategoryLabel,
  workTicketPriorityLabel,
  workTicketStatusLabel,
  WORK_TICKET_CATEGORY_OPTIONS,
  WORK_TICKET_PRIORITY_OPTIONS,
  WORK_TICKET_STATUS_OPTIONS,
  WORK_TICKET_TRANSITIONS,
  downloadOmpTicketAttachment,
  getOmpTicketAttachmentSummary,
  listMockTicketAttachments,
  mockTicketAttachmentSummary,
  ticketAttachmentSummaryText,
  listOmpTicketAttachments,
  saveBlobAsDownload,
  uploadMockTicketAttachment,
  uploadOmpTicketAttachment,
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
 * 工单监管（OMP 面，深挖三十六轮，契约 OMP v1.0.61，backend §156）：
 * 全局订单工单页签（只读监管）之外的工作面——状态/客户/仓库/单号·
 * 标题·关联单号筛选 + 服务端分页、代建（须真实客户）、详情回复线程、
 * 分派、回复（OPEN 自动转处理中）、状态流转（只呈现合法目标，解决
 * 须结论，终态不可回复/分派/流转）。mock 本地集同语义。
 */
const canAccess = useMenuGate('omp.global-orders.workorders')
const realMode = isRealApiMode()
const operator = computed(() => session.result?.profile.account ?? '')
const loadSeq = useRequestSeq()
const detailSeq = useRequestSeq()

const filter = reactive({
  status: '' as WorkTicketStatus | '',
  customer: '',
  warehouse: '',
  keyword: '',
})
const page = ref(1)
const pageSize = ref(10)
const total = ref(0)
const rows = ref<WorkTicketDto[]>([])
const error = ref('')
const busy = ref(false)

interface DirectoryOption {
  value: string
  label: string
}
const customerOptions = ref<DirectoryOption[]>([])
const warehouseOptions = ref<DirectoryOption[]>([])
const customerCodeById = ref(new Map<number, string>())
const warehouseCodeById = ref(new Map<number, string>())

async function loadDirectories() {
  if (!realMode) {
    customerOptions.value = [...new Set(MOCK_WORK_TICKETS.map((t) => t.customerCode))].map(
      (code) => ({ value: code, label: code }),
    )
    warehouseOptions.value = [
      ...new Set(MOCK_WORK_TICKETS.map((t) => t.warehouseCode).filter(Boolean) as string[]),
    ].map((code) => ({ value: code, label: code }))
    return
  }
  const [customers, warehouses] = await Promise.all([
    listOmpCustomers(getApiClient()).catch((e: unknown) => {
      error.value = `客户目录加载失败：${pageErrorText(e)}`
      return null
    }),
    listOmpWarehouses(getApiClient()).catch((e: unknown) => {
      error.value = `仓库目录加载失败：${pageErrorText(e)}`
      return null
    }),
  ])
  if (customers) {
    customerCodeById.value = new Map(customers.map((c) => [c.id, c.code]))
    customerOptions.value = customers.map((c) => ({
      value: String(c.id),
      label: `${c.name}（${c.code}）`,
    }))
  }
  if (warehouses) {
    warehouseCodeById.value = new Map(warehouses.map((w) => [w.id, w.code]))
    warehouseOptions.value = warehouses.map((w) => ({
      value: String(w.id),
      label: `${w.name}（${w.code}）`,
    }))
  }
}
function customerLabel(row: WorkTicketDto): string {
  const mock = row as MockWorkTicket
  return mock.customerCode ?? customerCodeById.value.get(row.customerId) ?? String(row.customerId)
}
function warehouseLabel(row: WorkTicketDto): string {
  const mock = row as MockWorkTicket
  if (mock.warehouseCode) return mock.warehouseCode
  if (row.warehouseId === null) return '—'
  return warehouseCodeById.value.get(row.warehouseId) ?? String(row.warehouseId)
}

async function load() {
  const isCurrent = loadSeq.begin()
  if (!realMode) {
    const pageDto = queryMockTickets(
      {
        status: filter.status || undefined,
        customerCode: filter.customer || undefined,
        warehouseCode: filter.warehouse || undefined,
        keyword: filter.keyword.trim() || undefined,
      },
      page.value - 1,
      pageSize.value,
    )
    rows.value = pageDto.items
    total.value = pageDto.total
    error.value = ''
    return
  }
  try {
    const pageDto = await listOmpTickets(getApiClient(), {
      status: filter.status || undefined,
      customerId: filter.customer ? Number(filter.customer) : undefined,
      warehouseId: filter.warehouse ? Number(filter.warehouse) : undefined,
      keyword: filter.keyword.trim() || undefined,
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
function resetFilter() {
  filter.status = ''
  filter.customer = ''
  filter.warehouse = ''
  filter.keyword = ''
  query()
}

// --- 代建 ---
const createVisible = ref(false)
const createForm = reactive({
  customer: '',
  warehouse: '',
  category: 'GENERAL' as WorkTicketCategory,
  priority: 'NORMAL' as WorkTicketPriority,
  title: '',
  description: '',
  relatedDocNo: '',
})
async function submitCreate() {
  if (busy.value) return
  if (!createForm.customer) {
    error.value = '代建工单须选择客户'
    return
  }
  if (!createForm.title.trim()) {
    error.value = '工单标题不能为空'
    return
  }
  busy.value = true
  try {
    if (realMode) {
      await createOmpTicket(getApiClient(), {
        customerId: Number(createForm.customer),
        warehouseId: createForm.warehouse ? Number(createForm.warehouse) : undefined,
        category: createForm.category,
        priority: createForm.priority,
        title: createForm.title.trim(),
        description: createForm.description.trim() || undefined,
        relatedDocNo: createForm.relatedDocNo.trim() || undefined,
      })
    } else {
      createMockTicket(
        {
          category: createForm.category,
          priority: createForm.priority,
          title: createForm.title.trim(),
          description: createForm.description.trim() || undefined,
          relatedDocNo: createForm.relatedDocNo.trim() || undefined,
        },
        {
          customerCode: createForm.customer,
          warehouseCode: createForm.warehouse || null,
          source: 'OMP',
        },
      )
    }
    createVisible.value = false
    createForm.title = ''
    createForm.description = ''
    createForm.relatedDocNo = ''
    error.value = ''
    ElMessage.success('工单已代建')
    await load()
  } catch (e) {
    error.value = `工单代建失败：${pageErrorText(e)}`
  } finally {
    busy.value = false
  }
}

// --- 详情/分派/回复/状态 ---
const detailVisible = ref(false)
const detail = ref<WorkTicketDetailDto | null>(null)
const replyContent = ref('')
const assignee = ref('')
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
  assignee.value = row.assignee ?? ''
  targetStatus.value = ''
  resolution.value = ''
  if (!realMode) {
    const found = MOCK_WORK_TICKETS.find((t) => t.id === row.id)
    detail.value = found ? { ticket: found, replies: found.replies } : null
    return
  }
  try {
    const dto = await getOmpTicket(getApiClient(), row.id)
    if (!isCurrent()) return
    detail.value = dto
    assignee.value = dto.ticket.assignee ?? ''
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
      ? await listOmpTicketAttachments(getApiClient(), ticketId)
      : listMockTicketAttachments(ticketId)
    attachmentSummary.value = realMode
      ? await getOmpTicketAttachmentSummary(getApiClient(), ticketId)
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
      await uploadOmpTicketAttachment(getApiClient(), detail.value.ticket.id, file)
    } else {
      uploadMockTicketAttachment(detail.value.ticket.id, file, 'OMP', operator.value)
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
      saveBlobAsDownload(await downloadOmpTicketAttachment(getApiClient(), detail.value.ticket.id, att.id))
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
function submitAssign() {
  if (!detail.value) return
  if (!assignee.value.trim()) {
    error.value = '分派处理人不能为空'
    return
  }
  const id = detail.value.ticket.id
  void runAction(async () => {
    if (realMode) await assignOmpTicket(getApiClient(), id, assignee.value.trim())
    else assignMockTicket(id, assignee.value.trim())
  }, '工单已分派')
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
    if (realMode) await replyOmpTicket(getApiClient(), id, content)
    else replyMockTicket(id, 'OMP', operator.value, content)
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
    if (realMode) await transitionOmpTicket(getApiClient(), id, target, text)
    else transitionMockTicket(id, target, text)
  }, '工单状态已流转')
}

onMounted(() => {
  if (canAccess.value) {
    void (async () => {
      await loadDirectories()
      await load()
    })()
  }
})
</script>

<template>
  <div>
    <h2 class="page-title">工单监管</h2>
    <template v-if="!canAccess">
      <el-alert
        type="error"
        show-icon
        :closable="false"
        class="fs-no-permission"
        data-testid="omp-tickets-forbidden"
        title="当前账号角色无「工单」权限：本页不可见（菜单未装配，直链同样收口）。"
      />
    </template>
    <template v-else>
      <el-alert
        v-if="error"
        type="error"
        :closable="false"
        :title="error"
        data-testid="omp-tickets-error"
        class="load-error"
      />
      <el-form inline class="filter-form">
        <el-form-item label="状态">
          <el-select
            v-model="filter.status"
            clearable
            placeholder="全部状态"
            data-testid="omp-tickets-filter-status"
            style="width: 160px"
          >
            <el-option
              v-for="option in WORK_TICKET_STATUS_OPTIONS"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="客户">
          <el-select
            v-model="filter.customer"
            clearable
            placeholder="全部客户"
            data-testid="omp-tickets-filter-customer"
            style="width: 200px"
          >
            <el-option
              v-for="option in customerOptions"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="仓库">
          <el-select
            v-model="filter.warehouse"
            clearable
            placeholder="全部仓库"
            data-testid="omp-tickets-filter-warehouse"
            style="width: 200px"
          >
            <el-option
              v-for="option in warehouseOptions"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="单号/标题">
          <el-input
            v-model="filter.keyword"
            clearable
            placeholder="子串搜索"
            data-testid="omp-tickets-filter-keyword"
            style="width: 190px"
          />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" data-testid="omp-tickets-query" @click="query">查询</el-button>
          <el-button data-testid="omp-tickets-reset" @click="resetFilter">重置</el-button>
          <el-button type="primary" data-testid="omp-tickets-create" @click="createVisible = true">
            代建工单
          </el-button>
        </el-form-item>
      </el-form>
      <el-table :data="rows" border data-testid="omp-tickets-table" empty-text="暂无符合条件的数据">
        <el-table-column prop="docNo" label="工单号" min-width="150" />
        <el-table-column prop="title" label="标题" min-width="220" />
        <el-table-column label="客户" width="120">
          <template #default="{ row }">{{ customerLabel(row) }}</template>
        </el-table-column>
        <el-table-column label="仓库" width="130">
          <template #default="{ row }">{{ warehouseLabel(row) }}</template>
        </el-table-column>
        <el-table-column label="类别" width="90">
          <template #default="{ row }">{{ workTicketCategoryLabel(row.category) }}</template>
        </el-table-column>
        <el-table-column label="优先级" width="90">
          <template #default="{ row }">{{ workTicketPriorityLabel(row.priority) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="120">
          <template #default="{ row }">{{ workTicketStatusLabel(row.status) }}</template>
        </el-table-column>
        <el-table-column label="处理人" width="110">
          <template #default="{ row }">{{ row.assignee || '—' }}</template>
        </el-table-column>
        <el-table-column prop="createdAt" label="创建时间" min-width="180" />
        <el-table-column label="操作" width="100">
          <template #default="{ row }">
            <el-button
              size="small"
              :data-testid="`omp-tickets-row-view-${row.docNo}`"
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
        data-testid="omp-tickets-pagination"
        class="pagination"
        @current-change="load"
        @size-change="query"
      />

      <el-dialog
        v-model="createVisible"
        title="代建工单"
        width="560px"
        data-testid="omp-tickets-create-dialog"
      >
        <el-form label-width="90px">
          <el-form-item label="客户">
            <el-select
              v-model="createForm.customer"
              placeholder="选择客户（必绑）"
              data-testid="omp-tickets-create-customer"
              style="width: 260px"
            >
              <el-option
                v-for="option in customerOptions"
                :key="option.value"
                :label="option.label"
                :value="option.value"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="仓库">
            <el-select
              v-model="createForm.warehouse"
              clearable
              placeholder="可选，绑定仓库后仓内可见"
              data-testid="omp-tickets-create-warehouse"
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
          <el-form-item label="标题">
            <el-input
              v-model="createForm.title"
              data-testid="omp-tickets-create-title"
              placeholder="一句话说明问题"
            />
          </el-form-item>
          <el-form-item label="类别">
            <el-select
              v-model="createForm.category"
              data-testid="omp-tickets-create-category"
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
              data-testid="omp-tickets-create-priority"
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
          <el-form-item label="关联单号">
            <el-input
              v-model="createForm.relatedDocNo"
              data-testid="omp-tickets-create-related"
              placeholder="可选"
            />
          </el-form-item>
          <el-form-item label="描述">
            <el-input
              v-model="createForm.description"
              type="textarea"
              :rows="4"
              data-testid="omp-tickets-create-description"
              placeholder="问题细节"
            />
          </el-form-item>
        </el-form>
        <template #footer>
          <el-button data-testid="omp-tickets-create-cancel" @click="createVisible = false"
            >取消</el-button
          >
          <el-button
            type="primary"
            data-testid="omp-tickets-create-submit"
            :loading="busy"
            :disabled="busy"
            @click="submitCreate"
          >
            代建工单
          </el-button>
        </template>
      </el-dialog>

      <el-dialog
        v-model="detailVisible"
        title="工单详情"
        width="680px"
        data-testid="omp-tickets-detail-dialog"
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
            <el-descriptions-item label="客户">{{
              customerLabel(detail.ticket)
            }}</el-descriptions-item>
            <el-descriptions-item label="仓库">{{
              warehouseLabel(detail.ticket)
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
            <el-descriptions-item label="来源">{{ detail.ticket.source }}</el-descriptions-item>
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
              <span data-testid="omp-tickets-satisfaction">
                {{ detail.ticket.satisfactionScore }} 分
                <span v-if="detail.ticket.satisfactionComment">
                  · {{ detail.ticket.satisfactionComment }}
                </span>
              </span>
            </el-descriptions-item>
</el-descriptions>
          <div class="attachments" data-testid="omp-tickets-attachments">
            <p class="attachments-head">
              附件（单文件 ≤10MB、最多 10 份，仅扫描通过可下载）
              <el-button
                v-if="!isWorkTicketTerminal(detail.ticket.status)"
                size="small"
                data-testid="omp-tickets-attachment-upload"
                :loading="attachmentBusy"
                :disabled="attachmentBusy"
                @click="attachmentFileInput?.click()"
              >
                上传附件
              </el-button>
              <span v-else class="note" data-testid="omp-tickets-attachment-terminal">
                工单已终态，不可上传附件
              </span>
            </p>
            <p
              v-if="attachmentSummary"
              class="note"
              data-testid="omp-tickets-attachment-summary"
            >
              {{ ticketAttachmentSummaryText(attachmentSummary) }}
            </p>
            <input
              ref="attachmentFileInput"
              type="file"
              hidden
              data-testid="omp-tickets-attachment-file"
              @change="onAttachmentFileChange"
            />
            <el-alert
              v-if="attachmentError"
              type="error"
              :closable="false"
              :title="attachmentError"
              data-testid="omp-tickets-attachment-error"
            />
            <p v-if="attachments.length === 0" class="note">暂无附件</p>
            <div
              v-for="att in attachments"
              :key="att.id"
              class="attachment-row"
              :data-testid="`omp-tickets-attachment-${att.id}`"
            >
              <span>{{ att.fileName }}（{{ att.sizeBytes }} 字节）</span>
              <span>{{ workTicketAttachmentStatusLabel(att.status) }}</span>
              <el-button
                v-if="att.downloadable"
                size="small"
                :data-testid="`omp-tickets-attachment-download-${att.id}`"
                @click="downloadAttachment(att)"
              >
                下载
              </el-button>
              <span
                v-else
                class="note"
                :data-testid="`omp-tickets-attachment-blocked-${att.id}`"
              >
                不可下载
              </span>
            </div>
          </div>
          <div class="replies" data-testid="omp-tickets-replies">
            <p v-if="detail.replies.length === 0" class="note">暂无回复</p>
            <div v-for="reply in detail.replies" :key="reply.id" class="reply">
              <p class="reply-head">
                {{ reply.authorEnd }} · {{ reply.authorAccount }} · {{ reply.createdAt }}
              </p>
              <p>{{ reply.content }}</p>
            </div>
          </div>
          <template v-if="!isWorkTicketTerminal(detail.ticket.status)">
            <el-form inline class="action-form">
              <el-form-item label="处理人">
                <el-input
                  v-model="assignee"
                  data-testid="omp-tickets-assign-input"
                  placeholder="处理人账号"
                  style="width: 180px"
                />
              </el-form-item>
              <el-form-item>
                <el-button
                  data-testid="omp-tickets-assign-submit"
                  :disabled="busy"
                  @click="submitAssign"
                >
                  分派
                </el-button>
              </el-form-item>
            </el-form>
            <el-input
              v-model="replyContent"
              type="textarea"
              :rows="3"
              data-testid="omp-tickets-reply-input"
              placeholder="回复内容"
            />
            <div class="detail-actions">
              <el-button
                type="primary"
                data-testid="omp-tickets-reply-submit"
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
                  data-testid="omp-tickets-status-select"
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
                  data-testid="omp-tickets-resolution-input"
                  placeholder="必填（处置必有落点）"
                  style="width: 260px"
                />
              </el-form-item>
              <el-form-item>
                <el-button
                  data-testid="omp-tickets-status-submit"
                  :disabled="busy"
                  @click="submitStatus"
                >
                  流转状态
                </el-button>
              </el-form-item>
            </el-form>
          </template>
          <p v-else class="note">工单已终态，不可回复/分派/流转。</p>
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

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
