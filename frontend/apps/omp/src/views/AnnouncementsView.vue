<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  ANNOUNCEMENT_STATUS_LABELS,
  ApiError,
  announcementAttachmentExtension,
  announcementFromDto,
  announcementSavePayload,
  createAnnouncementLocal,
  createOmpAnnouncement,
  discardAnnouncementLocal,
  discardOmpAnnouncement,
  formatAttachmentSize,
  formatDateTimeInTimeZone,
  getApiClient,
  getOmpAnnouncement,
  isRealApiMode,
  listOmpAnnouncements,
  listOmpCustomers,
  listOmpAnnouncementsLocal,
  MOCK_ANNOUNCEMENT_CUSTOMERS,
  MOCK_ANNOUNCEMENTS,
  publishAnnouncementLocal,
  publishOmpAnnouncement,
  updateAnnouncementLocal,
  updateOmpAnnouncement,
  type AnnouncementAttachmentMeta,
  type AnnouncementAudienceCode,
  type AnnouncementRecord,
  type AnnouncementStatusCode,
} from '@fleex/shared'
import { session } from '../session'

/**
 * 公告设置（系统设置 · P0010 / 规格 §10.4，契约 OMP v1.0.22；后端 §67）：
 * 权限树六节点（搜索/详情/新建/编辑/发布/废弃）一一对应的运营发布面。
 * 状态机三态：草稿可编辑/可发布/可废弃，已发布仅可废弃（编辑入口不渲染，
 * 改内容走废弃 + 新建，服务端 409 拦截原文兜底透传），已废弃为终态无动作；
 * **任何状态无删除入口**——公告不设物理删除，废弃即终态、记录保留可查。
 * 仅立即发布（发布时间 = 发布动作时刻，无定时字段）。受众全部/指定客户：
 * 指定客户走客户选择面（real 客户主数据目录、mock 本地目录同形）。
 * 附件为元数据面：文件名/大小录入，扩展名由文件名派生，规格校验呈现
 * （白名单/单个 ≤10MB/≤10 个）以后端回执原文为最终判定；文件本体上传
 * 与存储不在本面包范围，页面如实注记。校验与状态拦截文案：real 走
 * ApiError 透传、mock 走与 AnnouncementService 同源的本地规则同文，
 * 错误一律 `[code] message` 原样呈现。
 */
const realMode = isRealApiMode()
const warehouseTz =
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode)?.timeZone || 'UTC'
const fmtTime = (iso: string | null) => (iso ? formatDateTimeInTimeZone(iso, warehouseTz) : '—')

function errorText(error: unknown): string {
  return error instanceof ApiError ? `[${error.code}] ${error.message}` : String(error)
}

// ---------------------------------------------------------------------------
// 客户目录（指定客户选择面 + 目标集名称回显）
// ---------------------------------------------------------------------------

interface CustomerOption {
  id: number
  code: string
  name: string
}

const customerOptions = ref<CustomerOption[]>(
  realMode ? [] : MOCK_ANNOUNCEMENT_CUSTOMERS.map((c) => ({ ...c })),
)
const customerLabel = (id: number): string => {
  const hit = customerOptions.value.find((c) => c.id === id)
  return hit ? `${hit.code} ${hit.name}` : `客户 #${id}`
}

async function loadCustomers() {
  if (!realMode) return
  try {
    const list = await listOmpCustomers(getApiClient())
    customerOptions.value = list.map((c) => ({ id: c.id, code: c.code, name: c.name }))
  } catch (error) {
    pageError.value = errorText(error)
  }
}

// ---------------------------------------------------------------------------
// 列表与筛选（状态 / 名称 / 创建时间窗）
// ---------------------------------------------------------------------------

const statusFilter = ref<AnnouncementStatusCode | ''>('')
const keywordInput = ref('')
const createdFrom = ref('')
const createdTo = ref('')
const applied = reactive<{ status: AnnouncementStatusCode | ''; keyword: string }>({
  status: '',
  keyword: '',
})
const serverRows = ref<AnnouncementRecord[]>([])
const mockRows = ref<AnnouncementRecord[]>(
  realMode
    ? []
    : MOCK_ANNOUNCEMENTS.map((r) => ({ ...r, attachments: r.attachments.map((a) => ({ ...a })) })),
)
const pageError = ref('')

/** el-date-picker 本地时刻字符串 → ISO Instant（后端 createdFrom/To 为 date-time） */
function toIso(value: string): string | undefined {
  if (!value) return undefined
  const parsed = new Date(value.replace(' ', 'T'))
  return Number.isNaN(parsed.getTime()) ? undefined : parsed.toISOString()
}

const rows = computed<AnnouncementRecord[]>(() => {
  if (realMode) return serverRows.value
  const result = listOmpAnnouncementsLocal(mockRows.value, {
    status: applied.status || undefined,
    keyword: applied.keyword || undefined,
    createdFromIso: toIso(createdFrom.value),
    createdToIso: toIso(createdTo.value),
  })
  return result.ok && result.value ? result.value : []
})

async function loadList() {
  if (!realMode) {
    // mock 时间窗非法由本地规则在查询动作时回示（见 applySearch），此处仅呈现
    return
  }
  try {
    const list = await listOmpAnnouncements(getApiClient(), {
      status: applied.status || undefined,
      keyword: applied.keyword.trim() || undefined,
      createdFrom: toIso(createdFrom.value),
      createdTo: toIso(createdTo.value),
    })
    serverRows.value = list.map(announcementFromDto)
  } catch (error) {
    pageError.value = errorText(error)
  }
}

function applySearch() {
  applied.status = statusFilter.value
  applied.keyword = keywordInput.value
  pageError.value = ''
  if (!realMode) {
    const probe = listOmpAnnouncementsLocal(mockRows.value, {
      createdFromIso: toIso(createdFrom.value),
      createdToIso: toIso(createdTo.value),
    })
    if (!probe.ok) {
      pageError.value = `[${probe.code}] ${probe.message}`
      return
    }
  }
  void loadList()
}

function resetFilters() {
  statusFilter.value = ''
  keywordInput.value = ''
  createdFrom.value = ''
  createdTo.value = ''
  applySearch()
}

onMounted(() => {
  void loadCustomers()
  void loadList()
})

// ---------------------------------------------------------------------------
// 详情抽屉
// ---------------------------------------------------------------------------

const detailVisible = ref(false)
const detailRow = ref<AnnouncementRecord | null>(null)
const detailError = ref('')

async function openDetail(row: AnnouncementRecord) {
  detailError.value = ''
  detailRow.value = row
  detailVisible.value = true
  if (!realMode) return
  try {
    detailRow.value = announcementFromDto(await getOmpAnnouncement(getApiClient(), row.id))
  } catch (error) {
    detailError.value = errorText(error)
  }
}

// ---------------------------------------------------------------------------
// 新建 / 编辑弹窗（编辑仅草稿：已发布行不渲染编辑入口、已废弃行无任何动作）
// ---------------------------------------------------------------------------

interface AttachmentFormRow {
  fileName: string
  sizeBytes: number | null
}

const dialogVisible = ref(false)
const dialogError = ref('')
const editingRow = ref<AnnouncementRecord | null>(null)
const form = reactive<{
  title: string
  contentHtml: string
  audience: AnnouncementAudienceCode
  targetCustomerIds: number[]
  permanent: boolean
  attachments: AttachmentFormRow[]
}>({
  title: '',
  contentHtml: '',
  audience: 'ALL',
  targetCustomerIds: [],
  permanent: false,
  attachments: [],
})

function openCreate() {
  editingRow.value = null
  form.title = ''
  form.contentHtml = ''
  form.audience = 'ALL'
  form.targetCustomerIds = []
  form.permanent = false
  form.attachments = []
  dialogError.value = ''
  dialogVisible.value = true
}

function openEdit(row: AnnouncementRecord) {
  editingRow.value = row
  form.title = row.title
  form.contentHtml = row.contentHtml
  form.audience = row.audience
  form.targetCustomerIds = [...row.targetCustomerIds]
  form.permanent = row.permanent
  form.attachments = row.attachments.map((att) => ({
    fileName: att.fileName,
    sizeBytes: att.sizeBytes,
  }))
  dialogError.value = ''
  dialogVisible.value = true
}

function addAttachmentRow() {
  form.attachments = [...form.attachments, { fileName: '', sizeBytes: null }]
}

function removeAttachmentRow(index: number) {
  form.attachments = form.attachments.filter((_, i) => i !== index)
}

function formAttachments(): AnnouncementAttachmentMeta[] {
  return form.attachments.map((att) => ({
    fileName: att.fileName,
    extension: announcementAttachmentExtension(att.fileName),
    sizeBytes: att.sizeBytes ?? 0,
  }))
}

let mockNextId = Math.max(0, ...MOCK_ANNOUNCEMENTS.map((r) => r.id)) + 1

async function saveAnnouncement() {
  dialogError.value = ''
  const input = {
    title: form.title,
    contentHtml: form.contentHtml,
    audience: form.audience,
    targetCustomerIds: form.audience === 'SPECIFIC' ? [...form.targetCustomerIds] : [],
    permanent: form.permanent,
    attachments: formAttachments(),
  }
  try {
    if (realMode) {
      // 校验一律以后端回执原文为准：空名称/空正文照常下发，由后端 BV 文案回示
      if (editingRow.value) {
        await updateOmpAnnouncement(
          getApiClient(),
          editingRow.value.id,
          announcementSavePayload(input),
        )
        ElMessage.success('公告已保存')
      } else {
        await createOmpAnnouncement(getApiClient(), announcementSavePayload(input))
        ElMessage.success('公告已新建（草稿）')
      }
      await loadList()
    } else {
      const nowIso = new Date().toISOString()
      const result = editingRow.value
        ? updateAnnouncementLocal(mockRows.value, editingRow.value.id, input, { nowIso })
        : createAnnouncementLocal(mockRows.value, input, {
            nextId: mockNextId,
            nowIso,
            operator: 'omp-operator',
          })
      if (!result.ok || !result.value) {
        dialogError.value = `[${result.code}] ${result.message}`
        return
      }
      mockRows.value = result.value.rows
      if (!editingRow.value) mockNextId += 1
      ElMessage.success(editingRow.value ? '公告已保存' : '公告已新建（草稿）')
    }
    dialogVisible.value = false
  } catch (error) {
    dialogError.value = errorText(error)
  }
}

// ---------------------------------------------------------------------------
// 发布 / 废弃（废弃二次确认明示：客户不可见、记录保留；无删除动作）
// ---------------------------------------------------------------------------

async function publishRow(row: AnnouncementRecord) {
  pageError.value = ''
  try {
    if (realMode) {
      await publishOmpAnnouncement(getApiClient(), row.id)
      await loadList()
    } else {
      const result = publishAnnouncementLocal(mockRows.value, row.id, {
        nowIso: new Date().toISOString(),
      })
      if (!result.ok || !result.value) {
        pageError.value = `[${result.code}] ${result.message}`
        return
      }
      mockRows.value = result.value.rows
    }
    ElMessage.success('公告已发布')
  } catch (error) {
    pageError.value = errorText(error)
  }
}

async function discardRow(row: AnnouncementRecord) {
  try {
    await ElMessageBox.confirm(
      `废弃公告「${row.title}」？废弃后客户在 OMS 不再可见（公告区与弹窗均不再呈现），` +
        '但公告记录保留在系统中可查。公告不设删除，废弃即终态、不可恢复。',
      '废弃公告',
      { type: 'warning', confirmButtonText: '确认废弃', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  pageError.value = ''
  try {
    if (realMode) {
      await discardOmpAnnouncement(getApiClient(), row.id)
      await loadList()
    } else {
      const result = discardAnnouncementLocal(mockRows.value, row.id, {
        nowIso: new Date().toISOString(),
      })
      if (!result.ok || !result.value) {
        pageError.value = `[${result.code}] ${result.message}`
        return
      }
      mockRows.value = result.value.rows
    }
    ElMessage.success('公告已废弃')
  } catch (error) {
    pageError.value = errorText(error)
  }
}

function statusTagType(status: AnnouncementStatusCode): 'info' | 'success' | 'warning' {
  if (status === 'PUBLISHED') return 'success'
  if (status === 'DRAFT') return 'warning'
  return 'info'
}
</script>

<template>
  <section class="announcements">
    <header class="page-head">
      <div>
        <h2>公告设置</h2>
        <p class="hint">
          运营方向客户（OMS）的单向广播（P0010 / 规格 §10.4）：推送系统固定 OMS；公告只有 草稿 /
          已发布 / 已废弃三态，<strong>不设删除</strong>——不用了走废弃（客户不可见、记录保留）。
          已发布公告不能直接改内容，需废弃后新建。发布为立即发布，不做定时。
        </p>
      </div>
      <div class="head-actions">
        <el-button type="primary" data-testid="omp-announcements-create" @click="openCreate">
          新建公告
        </el-button>
      </div>
    </header>

    <div class="toolbar">
      <el-select
        v-model="statusFilter"
        placeholder="全部状态"
        clearable
        class="filter-select"
        data-testid="omp-announcements-status-select"
      >
        <el-option label="草稿" value="DRAFT" />
        <el-option label="已发布" value="PUBLISHED" />
        <el-option label="已废弃" value="DISCARDED" />
      </el-select>
      <el-input
        v-model="keywordInput"
        placeholder="按公告名称搜索"
        clearable
        class="filter-input"
        data-testid="omp-announcements-keyword-input"
        @keyup.enter="applySearch"
      />
      <el-date-picker
        v-model="createdFrom"
        type="datetime"
        placeholder="创建时间起"
        value-format="YYYY-MM-DD HH:mm:ss"
        data-testid="omp-announcements-from-picker"
      />
      <el-date-picker
        v-model="createdTo"
        type="datetime"
        placeholder="创建时间止"
        value-format="YYYY-MM-DD HH:mm:ss"
        data-testid="omp-announcements-to-picker"
      />
      <el-button type="primary" data-testid="omp-announcements-query" @click="applySearch">
        查询
      </el-button>
      <el-button data-testid="omp-announcements-reset" @click="resetFilters">重置</el-button>
    </div>

    <el-alert
      v-if="pageError"
      :title="pageError"
      type="error"
      show-icon
      data-testid="omp-announcements-error"
    />

    <el-table :data="rows" border data-testid="omp-announcements-table">
      <el-table-column prop="title" label="公告名称" min-width="200" />
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag :type="statusTagType(row.status)">{{
            ANNOUNCEMENT_STATUS_LABELS[row.status as AnnouncementStatusCode]
          }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="受众" min-width="140">
        <template #default="{ row }">
          {{
            row.audience === 'SPECIFIC'
              ? `指定客户（${row.targetCustomerIds.length} 家）`
              : '全部客户'
          }}
        </template>
      </el-table-column>
      <el-table-column label="永久展示" width="90">
        <template #default="{ row }">{{ row.permanent ? '是' : '否' }}</template>
      </el-table-column>
      <el-table-column label="附件" width="70">
        <template #default="{ row }">{{ row.attachments.length }}</template>
      </el-table-column>
      <el-table-column prop="createdBy" label="创建人" width="120" />
      <el-table-column label="创建时间" width="170">
        <template #default="{ row }">{{ fmtTime(row.createdAtIso) }}</template>
      </el-table-column>
      <el-table-column label="发布时间" width="170">
        <template #default="{ row }">{{ fmtTime(row.publishedAtIso) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="230" fixed="right">
        <template #default="{ row }">
          <el-button
            size="small"
            :data-testid="`omp-announcements-row-detail-${row.id}`"
            @click="openDetail(row)"
          >
            详情
          </el-button>
          <el-button
            v-if="row.status === 'DRAFT'"
            size="small"
            :data-testid="`omp-announcements-row-edit-${row.id}`"
            @click="openEdit(row)"
          >
            编辑
          </el-button>
          <el-button
            v-if="row.status === 'DRAFT'"
            size="small"
            type="primary"
            plain
            :data-testid="`omp-announcements-row-publish-${row.id}`"
            @click="publishRow(row)"
          >
            发布
          </el-button>
          <el-button
            v-if="row.status !== 'DISCARDED'"
            size="small"
            type="danger"
            plain
            :data-testid="`omp-announcements-row-discard-${row.id}`"
            @click="discardRow(row)"
          >
            废弃
          </el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-drawer
      v-model="detailVisible"
      title="公告详情"
      size="640px"
      data-testid="omp-announcements-detail-drawer"
    >
      <el-alert
        v-if="detailError"
        :title="detailError"
        type="error"
        show-icon
        class="load-error"
        data-testid="omp-announcements-detail-error"
      />
      <template v-if="detailRow">
        <el-descriptions :column="1" border>
          <el-descriptions-item label="公告名称">{{ detailRow.title }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            {{ ANNOUNCEMENT_STATUS_LABELS[detailRow.status] }}
          </el-descriptions-item>
          <el-descriptions-item label="推送系统">{{ detailRow.pushSystem }}</el-descriptions-item>
          <el-descriptions-item label="受众">
            <template v-if="detailRow.audience === 'SPECIFIC'">
              指定客户：{{
                detailRow.targetCustomerIds.map((id) => customerLabel(id)).join('、') || '—'
              }}
            </template>
            <template v-else>全部客户</template>
          </el-descriptions-item>
          <el-descriptions-item label="永久展示">
            {{ detailRow.permanent ? '是（常驻 OMS 公告区）' : '否' }}
          </el-descriptions-item>
          <el-descriptions-item label="创建人">{{ detailRow.createdBy }}</el-descriptions-item>
          <el-descriptions-item label="创建时间">
            {{ fmtTime(detailRow.createdAtIso) }}
          </el-descriptions-item>
          <el-descriptions-item label="发布时间">
            {{ fmtTime(detailRow.publishedAtIso) }}
          </el-descriptions-item>
        </el-descriptions>
        <h4 class="detail-subhead">正文</h4>
        <!-- 公告正文为运营录入的富文本 HTML，按原文呈现（与 OMS 展示面同形） -->
        <div class="announcement-content" v-html="detailRow.contentHtml" />
        <h4 class="detail-subhead">附件（元数据）</h4>
        <p v-if="!detailRow.attachments.length" class="note">无附件。</p>
        <ul v-else class="attachment-list">
          <li v-for="att in detailRow.attachments" :key="att.fileName">
            {{ att.fileName }}（{{ att.extension }}，{{ formatAttachmentSize(att.sizeBytes) }}）
          </li>
        </ul>
        <p class="note">附件仅登记元数据（文件名/扩展名/大小），文件本体上传与存储另行排包。</p>
      </template>
    </el-drawer>

    <el-dialog
      v-model="dialogVisible"
      :title="editingRow ? `编辑公告（草稿）：${editingRow.title}` : '新建公告'"
      width="680px"
      data-testid="omp-announcements-dialog"
    >
      <el-alert
        v-if="dialogError"
        :title="dialogError"
        type="error"
        show-icon
        class="load-error"
        data-testid="omp-announcements-dialog-error"
      />
      <el-form label-width="90px">
        <el-form-item label="公告名称" required>
          <el-input
            v-model="form.title"
            placeholder="公告名称（必填）"
            data-testid="omp-announcements-title-input"
          />
        </el-form-item>
        <el-form-item label="正文" required>
          <el-input
            v-model="form.contentHtml"
            type="textarea"
            :rows="6"
            placeholder="公告正文（富文本 HTML，必填）"
            data-testid="omp-announcements-content-input"
          />
        </el-form-item>
        <el-form-item label="推送受众">
          <el-radio-group v-model="form.audience" data-testid="omp-announcements-audience-radio">
            <el-radio value="ALL">全部客户</el-radio>
            <el-radio value="SPECIFIC">指定客户</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="form.audience === 'SPECIFIC'" label="指定客户">
          <el-select
            v-model="form.targetCustomerIds"
            multiple
            filterable
            placeholder="选择目标客户（可多选）"
            class="full-width"
            data-testid="omp-announcements-customer-select"
          >
            <el-option
              v-for="c in customerOptions"
              :key="c.id"
              :label="`${c.code} ${c.name}`"
              :value="c.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="永久展示">
          <el-switch v-model="form.permanent" data-testid="omp-announcements-permanent-switch" />
          <span class="field-note">开启后常驻 OMS 首页公告区（弹窗仍只出现一次）。</span>
        </el-form-item>
        <el-form-item label="附件">
          <div class="attachment-editor">
            <div v-for="(att, index) in form.attachments" :key="index" class="attachment-row">
              <el-input
                v-model="att.fileName"
                placeholder="文件名（如 价目表.xlsx）"
                class="attachment-name"
                :data-testid="`omp-announcements-attachment-name-input-${index}`"
              />
              <el-input-number
                v-model="att.sizeBytes"
                :min="0"
                :step="1024"
                controls-position="right"
                placeholder="大小（字节）"
                class="attachment-size"
                :data-testid="`omp-announcements-attachment-size-input-${index}`"
              />
              <span class="attachment-ext">
                {{
                  att.fileName
                    ? announcementAttachmentExtension(att.fileName) || '（无扩展名）'
                    : ''
                }}
              </span>
              <el-button
                size="small"
                type="danger"
                plain
                :data-testid="`omp-announcements-attachment-remove-${index}`"
                @click="removeAttachmentRow(index)"
              >
                移除
              </el-button>
            </div>
            <el-button
              size="small"
              data-testid="omp-announcements-attachment-add"
              @click="addAttachmentRow"
            >
              添加附件元数据
            </el-button>
            <p class="field-note">
              附件仅登记元数据：扩展名限 zip/rar/xlsx/docx/pdf/png/jpeg/jpg/mp4、单个 ≤10MB、 每条
              ≤10 个（保存时以后端校验原文为准）；文件本体上传不在本面范围。
            </p>
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button data-testid="omp-announcements-dialog-cancel" @click="dialogVisible = false">
          取消
        </el-button>
        <el-button
          type="primary"
          data-testid="omp-announcements-dialog-confirm"
          @click="saveAnnouncement"
        >
          保存（草稿）
        </el-button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.announcements {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.page-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px;
}
.page-head h2 {
  margin: 0 0 4px;
}
.hint {
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  line-height: 1.6;
}
.head-actions {
  display: flex;
  gap: 8px;
  flex-shrink: 0;
}
.toolbar {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}
.filter-input {
  width: 220px;
}
.filter-select {
  width: 150px;
}
.full-width {
  width: 100%;
}
.field-note {
  margin: 0 0 0 8px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.5;
}
.attachment-editor {
  display: flex;
  flex-direction: column;
  gap: 8px;
  align-items: flex-start;
  width: 100%;
}
.attachment-row {
  display: flex;
  gap: 8px;
  align-items: center;
  width: 100%;
}
.attachment-name {
  flex: 1;
}
.attachment-size {
  width: 170px;
}
.attachment-ext {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  min-width: 52px;
}
.load-error {
  margin-bottom: 12px;
}
.detail-subhead {
  margin: 16px 0 8px;
}
.announcement-content {
  border: 1px solid var(--el-border-color);
  border-radius: 4px;
  padding: 12px;
  line-height: 1.7;
}
.attachment-list {
  margin: 0;
  padding-left: 18px;
  line-height: 1.8;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin-top: 10px;
}
</style>
