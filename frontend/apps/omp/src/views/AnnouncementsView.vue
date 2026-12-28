<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { onBeforeRouteLeave } from 'vue-router'
import { ElMessage } from 'element-plus'
import { confirmBox } from '../confirm'
import {
  ANNOUNCEMENT_ATTACHMENT_SCAN_LABELS,
  ANNOUNCEMENT_ATTACHMENT_STATUS_LABELS,
  ANNOUNCEMENT_STATUS_LABELS,
  ApiError,
  ATTACHMENT_CAPACITY_LEVEL_LABELS,
  ATTACHMENT_CAPACITY_LEVEL_TAG_TYPES,
  announcementAttachmentFromDto,
  announcementAttachmentSummaryText,
  getOmpAnnouncementAttachmentSummary,
  mockAnnouncementAttachmentSummary,
  type AnnouncementAttachmentSummary,
  attachmentCapacityErrorHint,
  attachmentCapacityLocal,
  sharedLocalRechargeVoucherStore,
  rechargeVoucherBytesLocal,
  announcementFromDto,
  announcementSavePayload,
  cloneAnnouncementRecord,
  createAnnouncementLocal,
  sharedLocalAnnouncementStore,
  createOmpAnnouncement,
  appendAnnouncementAttachment,
  createDirtyTracker,
  dirtyLeaveMessage,
  guardBeforeUnload,
  discardAnnouncementLocal,
  discardOmpAnnouncement,
  downloadOmpAnnouncementAttachment,
  downloadOmpAnnouncementAttachmentLocal,
  formatAttachmentSize,
  formatCapacitySize,
  getOmpAttachmentCapacity,
  formatDateTimeInTimeZone,
  getApiClient,
  getOmpAnnouncement,
  isRealApiMode,
  listOmpAnnouncements,
  listOmpCustomers,
  listOmpAnnouncementsLocal,
  MOCK_ANNOUNCEMENT_CUSTOMERS,
  patrolAttachmentCapacityLocal,
  patrolOmpAttachmentCapacity,
  publishAnnouncementLocal,
  publishOmpAnnouncement,
  removeAnnouncementAttachmentLocal,
  removeOmpAnnouncementAttachment,
  saveBlobAsDownload,
  updateAnnouncementLocal,
  updateOmpAnnouncement,
  uploadAnnouncementAttachmentLocal,
  uploadOmpAnnouncementAttachment,
  type AnnouncementAttachment,
  type AnnouncementAudienceCode,
  type AttachmentCapacityStatus,
  type AnnouncementRecord,
  type AnnouncementStatusCode,
  sanitizeAnnouncementHtml,
  pageErrorText,
} from '@fleex/shared'
import { useDirtyDialogClose, useRequestSeq } from '@fleex/ui-shell'
import { session } from '../session'
import { useMenuGate } from '../menu-gate'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadCustomersSeq = useRequestSeq()
const loadListSeq = useRequestSeq()
const loadCapacitySeq = useRequestSeq()
const openDetailSeq = useRequestSeq()

/** 高危按钮门（D0019 B16④）：发布/废弃无公告设置节点不呈现 */
const canHighRisk = useMenuGate('omp.system.announcements')

/**
 * 公告设置（系统设置 · P0010 / 规格 §10.4，契约 OMP v1.0.26；后端 §67/§76）：
 * 权限树六节点（搜索/详情/新建/编辑/发布/废弃）一一对应的运营发布面。
 * 状态机三态：草稿可编辑/可发布/可废弃，已发布仅可废弃（编辑入口不渲染，
 * 改内容走废弃 + 新建，服务端 409 拦截原文兜底透传），已废弃为终态无动作；
 * **任何状态无删除入口**——公告不设物理删除，废弃即终态、记录保留可查。
 * 仅立即发布（发布时间 = 发布动作时刻，无定时字段）。受众全部/指定客户：
 * 指定客户走客户选择面（real 客户主数据目录、mock 本地目录同形）。
 * 附件为独立子资源（D0014 / 契约 v1.0.26）：新建先保存草稿，再逐个
 * 选择文件上传（进度/失败重试/草稿移除），保存公告不再发送附件元数据；
 * 已发布/已废弃不可增删，仅在详情追溯下载，存量 LEGACY 行明示不可用。
 * 校验与状态拦截文案：real 走
 * ApiError 透传、mock 走与 AnnouncementService 同源的本地规则同文，
 * 错误一律 `[code] message` 原样呈现。
 */
const realMode = isRealApiMode()
const warehouseTz =
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode)?.timeZone || 'UTC'
const fmtTime = (iso: string | null) => (iso ? formatDateTimeInTimeZone(iso, warehouseTz) : '—')

function errorText(error: unknown): string {
  return pageErrorText(error)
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
  const isCurrentLoadCustomers = loadCustomersSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) return
  try {
    const list = await listOmpCustomers(getApiClient())
    if (!isCurrentLoadCustomers()) return
    customerOptions.value = list.map((c) => ({ id: c.id, code: c.code, name: c.name }))
  } catch (error) {
    if (!isCurrentLoadCustomers()) return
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
// mock 公告仓单例（深挖三十轮）：行/附件体/nextId/巡检时刻同仓，
// 写回 store 后同端跨页可见；三端独立 SPA 跨端不可见为 mock 限制
const mockStore = sharedLocalAnnouncementStore()
const mockRows = ref<AnnouncementRecord[]>(realMode ? [] : mockStore.rows)
const mockAttachmentStore = mockStore.attachments
function setMockRows(rows: AnnouncementRecord[]) {
  mockRows.value = rows
  mockStore.rows = rows
}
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
  const isCurrentLoadList = loadListSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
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
    if (!isCurrentLoadList()) return
    serverRows.value = list.map(announcementFromDto)
  } catch (error) {
    if (!isCurrentLoadList()) return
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
      pageError.value = `${pageErrorText(probe)}`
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

// ---------------------------------------------------------------------------
// 附件卷容量水位（backend §114/§148，契约 OMP v1.0.47）：公告附件与
// 充值凭证共池，已用 = 两类 READY+QUARANTINED 合计 / 阈值默认 2GiB /
// 80% 告警水位；超限两类新上传均拒收；手动巡检达水位落审计告警 24h
// 去重。mock 凭证走同端跨页共享单例仓（深挖二十八轮销 §118 登记；
// 三端独立 SPA，OMS 上传跨端不可见为 mock 限制）；读水位现算不缓存。
// ---------------------------------------------------------------------------

const mockVoucherBytes = () => rechargeVoucherBytesLocal(sharedLocalRechargeVoucherStore())
const capacity = ref<AttachmentCapacityStatus | null>(
  realMode ? null : attachmentCapacityLocal(mockRows.value, { voucherBytes: mockVoucherBytes() }),
)
const capacityPatrolResult = ref('')
const capacityPatrolling = ref(false)

async function loadCapacity() {
  const isCurrentLoadCapacity = loadCapacitySeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) {
    capacity.value = attachmentCapacityLocal(mockRows.value, { voucherBytes: mockVoucherBytes() })
    return
  }
  try {
    const dto = await getOmpAttachmentCapacity(getApiClient())
    // 深挖四十轮：breakdownBytes 分项映射（公告/凭证/工单，和=usedBytes）
    capacity.value = dto.breakdownBytes
      ? {
          ...dto,
          announcementBytes: dto.breakdownBytes.announcement,
          voucherBytes: dto.breakdownBytes.voucher,
          ticketBytes: dto.breakdownBytes.ticket,
        }
      : dto
    if (!isCurrentLoadCapacity()) return
  } catch (error) {
    if (!isCurrentLoadCapacity()) return
    pageError.value = errorText(error)
  }
}

async function patrolCapacity() {
  capacityPatrolling.value = true
  try {
    if (realMode) {
      const result = await patrolOmpAttachmentCapacity(getApiClient())
      capacityPatrolResult.value =
        `巡检完成：${ATTACHMENT_CAPACITY_LEVEL_LABELS[result.level]}（${result.level}），` +
        `已用 ${formatCapacitySize(result.usedBytes)} / ${formatCapacitySize(result.limitBytes)}` +
        `（${(result.usageRatio * 100).toFixed(1)}%），` +
        (result.alertRaised ? '已落容量告警' : '未落新告警（未达水位或 24h 内已告警）')
      await loadCapacity()
    } else {
      const now = new Date()
      const result = patrolAttachmentCapacityLocal(mockRows.value, {
        now,
        lastAlertAtIso: mockStore.capacityLastAlertAtIso,
        voucherBytes: mockVoucherBytes(),
      })
      if (result.alertRaised) mockStore.capacityLastAlertAtIso = now.toISOString()
      capacityPatrolResult.value =
        `巡检完成：${ATTACHMENT_CAPACITY_LEVEL_LABELS[result.level]}（${result.level}），` +
        `已用 ${formatCapacitySize(result.usedBytes)} / ${formatCapacitySize(result.limitBytes)}` +
        `（${(result.usageRatio * 100).toFixed(1)}%），` +
        (result.alertRaised ? '已落容量告警' : '未落新告警（未达水位或 24h 内已告警）')
      capacity.value = attachmentCapacityLocal(mockRows.value, { voucherBytes: mockVoucherBytes() })
    }
  } catch (error) {
    pageError.value = errorText(error)
  } finally {
    capacityPatrolling.value = false
  }
}

onMounted(() => {
  void loadCustomers()
  void loadList()
  void loadCapacity()
})

// ---------------------------------------------------------------------------
// 详情抽屉
// ---------------------------------------------------------------------------

const detailVisible = ref(false)
const detailRow = ref<AnnouncementRecord | null>(null)
const detailError = ref('')
// 深挖三十九轮：公告附件 summary 容量呈现（契约 OMP v1.0.64）
const detailAttachmentSummary = ref<AnnouncementAttachmentSummary | null>(null)

async function openDetail(row: AnnouncementRecord) {
  const isCurrentOpenDetail = openDetailSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  detailError.value = ''
  detailRow.value = row
  detailAttachmentSummary.value = realMode
    ? null
    : mockAnnouncementAttachmentSummary(row.attachments)
  detailVisible.value = true
  if (!realMode) return
  try {
    detailRow.value = announcementFromDto(await getOmpAnnouncement(getApiClient(), row.id))
    if (!isCurrentOpenDetail()) return
    detailAttachmentSummary.value = await getOmpAnnouncementAttachmentSummary(
      getApiClient(),
      row.id,
    )
    if (!isCurrentOpenDetail()) return
  } catch (error) {
    if (!isCurrentOpenDetail()) return
    detailError.value = errorText(error)
  }
}

// ---------------------------------------------------------------------------
// 新建 / 编辑弹窗（编辑仅草稿：已发布行不渲染编辑入口、已废弃行无任何动作）
// ---------------------------------------------------------------------------

interface PendingAttachmentUpload {
  key: number
  file: File
  percent: number
  status: 'uploading' | 'failed'
  error: string
}

const dialogVisible = ref(false)
const dialogError = ref('')
const editingRow = ref<AnnouncementRecord | null>(null)
const editorAttachments = ref<AnnouncementAttachment[]>([])
const pendingUploads = ref<PendingAttachmentUpload[]>([])
const attachmentFileInput = ref<HTMLInputElement | null>(null)
let nextPendingUploadKey = 1
const form = reactive<{
  title: string
  contentHtml: string
  audience: AnnouncementAudienceCode
  targetCustomerIds: number[]
  permanent: boolean
}>({
  title: '',
  contentHtml: '',
  audience: 'ALL',
  targetCustomerIds: [],
  permanent: false,
})

const canManageEditorAttachments = computed(() => editingRow.value?.status === 'DRAFT')

/** 脏表单离开提示（深挖四轮）：编辑弹窗打开且表单偏离打开时基线，离开页面先确认 */
const dirtyTracker = createDirtyTracker({ ...form, targetCustomerIds: [...form.targetCustomerIds] })
const isEditorFormDirty = () =>
  dirtyTracker.isDirty({ ...form, targetCustomerIds: [...form.targetCustomerIds] })
const isEditorDirty = () => dialogVisible.value && isEditorFormDirty()
// 深挖二十四轮：关闭路（X/ESC/遮罩/取消）与离开守卫共用裸判定
const {
  beforeClose: editorBeforeClose,
  saving: editorSaving,
  runSaving: runEditorSaving,
  requestClose: requestCloseEditor,
} = useDirtyDialogClose(isEditorFormDirty, 'omp-announcements-dirty-close-dialog')
let disposeUnloadGuard: (() => void) | undefined
onMounted(() => {
  disposeUnloadGuard = guardBeforeUnload(isEditorDirty)
})
onBeforeUnmount(() => disposeUnloadGuard?.())
onBeforeRouteLeave(async () => {
  if (!isEditorDirty()) return true
  try {
    await confirmBox(dirtyLeaveMessage(), '未保存修改', {
      type: 'warning',
      testId: 'omp-announcements-dirty-leave-dialog',
    })
    return true
  } catch {
    return false
  }
})
function markEditorClean() {
  dirtyTracker.markClean({ ...form, targetCustomerIds: [...form.targetCustomerIds] })
}

function openCreate() {
  editingRow.value = null
  form.title = ''
  form.contentHtml = ''
  form.audience = 'ALL'
  form.targetCustomerIds = []
  form.permanent = false
  editorAttachments.value = []
  pendingUploads.value = []
  dialogError.value = ''
  markEditorClean()
  dialogVisible.value = true
}

function openEdit(row: AnnouncementRecord) {
  editingRow.value = cloneAnnouncementRecord(row)
  form.title = row.title
  form.contentHtml = row.contentHtml
  form.audience = row.audience
  form.targetCustomerIds = [...row.targetCustomerIds]
  form.permanent = row.permanent
  editorAttachments.value = row.attachments.map((att) => ({ ...att }))
  pendingUploads.value = []
  dialogError.value = ''
  markEditorClean()
  dialogVisible.value = true
}

const attachmentUploading = computed(() =>
  pendingUploads.value.some((item) => item.status === 'uploading'),
)
function chooseAttachmentFiles() {
  // 深挖十九轮：上传中禁用再选（重选同文件会重复上传已落定附件）
  if (attachmentUploading.value) return
  attachmentFileInput.value?.click()
}

async function onAttachmentFilesSelected(event: Event) {
  const input = event.target as HTMLInputElement
  const files = [...(input.files ?? [])]
  input.value = ''
  // 多选也逐个串行上传：每个文件独立请求、独立进度与失败重试，
  // 不把多文件打包成一次 multipart（契约单文件 file）。
  for (const file of files) {
    const pending: PendingAttachmentUpload = {
      key: nextPendingUploadKey,
      file,
      percent: 0,
      status: 'uploading',
      error: '',
    }
    nextPendingUploadKey += 1
    pendingUploads.value = [...pendingUploads.value, pending]
    await uploadPendingAttachment(pending)
  }
}

function patchPendingUpload(key: number, patch: Partial<PendingAttachmentUpload>) {
  pendingUploads.value = pendingUploads.value.map((item) =>
    item.key === key ? { ...item, ...patch } : item,
  )
}

async function uploadPendingAttachment(pending: PendingAttachmentUpload) {
  const announcementId = editingRow.value?.id
  if (!announcementId || !canManageEditorAttachments.value) return
  patchPendingUpload(pending.key, { status: 'uploading', error: '', percent: 0 })
  dialogError.value = ''
  const onProgress = (progress: { percent: number }) => {
    patchPendingUpload(pending.key, { percent: progress.percent })
  }
  try {
    let attachment: AnnouncementAttachment
    if (realMode) {
      attachment = announcementAttachmentFromDto(
        await uploadOmpAnnouncementAttachment(
          getApiClient(),
          announcementId,
          pending.file,
          onProgress,
        ),
      )
      await loadList()
    } else {
      const result = await uploadAnnouncementAttachmentLocal(
        mockRows.value,
        mockAttachmentStore,
        announcementId,
        pending.file,
        onProgress,
      )
      if (!result.ok || !result.value) {
        throw new ApiError(result.code, result.message, 0)
      }
      setMockRows(result.value.rows)
      attachment = result.value.attachment
    }
    editorAttachments.value = appendAnnouncementAttachment(editorAttachments.value, attachment)
    pendingUploads.value = pendingUploads.value.filter((item) => item.key !== pending.key)
    ElMessage.success(`附件已上传：${attachment.fileName}`)
  } catch (error) {
    const hint = attachmentCapacityErrorHint(error)
    const message = hint ? `${errorText(error)}；${hint}` : errorText(error)
    patchPendingUpload(pending.key, { status: 'failed', error: message })
    dialogError.value = message
  }
}

function dismissPendingUpload(key: number) {
  pendingUploads.value = pendingUploads.value.filter((item) => item.key !== key)
}

async function removeEditorAttachment(attachment: AnnouncementAttachment) {
  const announcementId = editingRow.value?.id
  if (!announcementId || !canManageEditorAttachments.value) return
  dialogError.value = ''
  try {
    if (realMode) {
      await removeOmpAnnouncementAttachment(getApiClient(), announcementId, attachment.id)
      await loadList()
    } else {
      const result = removeAnnouncementAttachmentLocal(
        mockRows.value,
        mockAttachmentStore,
        announcementId,
        attachment.id,
      )
      if (!result.ok || !result.value) throw new ApiError(result.code, result.message, 0)
      setMockRows(result.value.rows)
    }
    editorAttachments.value = editorAttachments.value.filter((att) => att.id !== attachment.id)
    ElMessage.success(`附件已移除：${attachment.fileName}`)
  } catch (error) {
    dialogError.value = errorText(error)
  }
}

async function downloadAttachment(
  announcement: AnnouncementRecord,
  attachment: AnnouncementAttachment,
  errorTarget: 'dialog' | 'detail',
) {
  if (!attachment.downloadable) return
  if (errorTarget === 'dialog') dialogError.value = ''
  else detailError.value = ''
  try {
    let download
    if (realMode) {
      download = await downloadOmpAnnouncementAttachment(
        getApiClient(),
        announcement.id,
        attachment.id,
      )
    } else {
      const result = downloadOmpAnnouncementAttachmentLocal(
        mockRows.value,
        mockAttachmentStore,
        announcement.id,
        attachment.id,
      )
      if (!result.ok || !result.value) throw new ApiError(result.code, result.message, 0)
      download = result.value
    }
    saveBlobAsDownload(download)
  } catch (error) {
    if (errorTarget === 'dialog') dialogError.value = errorText(error)
    else detailError.value = errorText(error)
  }
}

function attachmentStatusTagType(
  attachment: AnnouncementAttachment,
): 'success' | 'warning' | 'info' | 'danger' {
  if (attachment.status === 'READY') return 'success'
  if (attachment.status === 'QUARANTINED') return 'danger'
  if (attachment.status === 'LEGACY_UNAVAILABLE') return 'warning'
  return 'info'
}

// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveAnnouncement(...args: Parameters<typeof saveAnnouncementInner>) {
  await runEditorSaving(async () => {
    await saveAnnouncementInner(...args)
  })
}
async function saveAnnouncementInner() {
  dialogError.value = ''
  const input = {
    title: form.title,
    contentHtml: form.contentHtml,
    audience: form.audience,
    targetCustomerIds: form.audience === 'SPECIFIC' ? [...form.targetCustomerIds] : [],
    permanent: form.permanent,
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
        markEditorClean()
        await loadList()
        dialogVisible.value = false
      } else {
        const created = announcementFromDto(
          await createOmpAnnouncement(getApiClient(), announcementSavePayload(input)),
        )
        editingRow.value = created
        editorAttachments.value = created.attachments.map((att) => ({ ...att }))
        ElMessage.success('公告已新建（草稿），可继续上传附件')
        markEditorClean()
        await loadList()
      }
    } else {
      const nowIso = new Date().toISOString()
      const result = editingRow.value
        ? updateAnnouncementLocal(mockRows.value, editingRow.value.id, input, { nowIso })
        : createAnnouncementLocal(mockRows.value, input, {
            nextId: mockStore.nextId,
            nowIso,
            operator: session.result?.profile.account ?? 'omp-admin',
          })
      if (!result.ok || !result.value) {
        dialogError.value = `${pageErrorText(result)}`
        return
      }
      const wasCreate = !editingRow.value
      setMockRows(result.value.rows)
      if (wasCreate) {
        mockStore.nextId += 1
        editingRow.value = cloneAnnouncementRecord(result.value.saved)
        editorAttachments.value = []
        ElMessage.success('公告已新建（草稿），可继续上传附件')
        markEditorClean()
      } else {
        ElMessage.success('公告已保存')
        markEditorClean()
        dialogVisible.value = false
      }
    }
  } catch (error) {
    dialogError.value = errorText(error)
  }
}

// ---------------------------------------------------------------------------
// 发布 / 废弃（废弃二次确认明示：客户不可见、记录保留；无删除动作）
// ---------------------------------------------------------------------------

async function publishRow(row: AnnouncementRecord) {
  // 深挖二十八轮：立即发布二次确认（发布即客户可见、不可直改）
  try {
    await confirmBox(
      `确认立即发布公告「${row.title}」？发布后客户在 OMS 立即可见，已发布公告不能直接改内容（需废弃后新建）。`,
      '立即发布确认',
      {
        type: 'warning',
        testId: 'omp-announcements-publish-dialog',
        confirmButtonText: '确认发布',
      },
    )
  } catch {
    return
  }
  pageError.value = ''
  try {
    if (realMode) {
      await publishOmpAnnouncement(getApiClient(), row.id)
      await loadList()
    } else {
      const result = publishAnnouncementLocal(mockRows.value, row.id, {
        nowIso: new Date().toISOString(),
        attachmentBodies: mockAttachmentStore.bodies,
      })
      if (!result.ok || !result.value) {
        pageError.value = `${pageErrorText(result)}`
        return
      }
      setMockRows(result.value.rows)
    }
    ElMessage.success('公告已发布')
  } catch (error) {
    pageError.value = errorText(error)
  }
}

async function discardRow(row: AnnouncementRecord) {
  try {
    await confirmBox(
      `废弃公告「${row.title}」？废弃后客户在 OMS 不再可见（公告区与弹窗均不再呈现），` +
        '但公告记录保留在系统中可查。公告不设删除，废弃即终态、不可恢复。',
      '废弃公告',
      {
        testId: 'omp-announcements-discard-dialog',
        type: 'warning',
        confirmButtonText: '确认废弃',
        cancelButtonText: '取消',
      },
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
        pageError.value = `${pageErrorText(result)}`
        return
      }
      setMockRows(result.value.rows)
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

    <div v-if="capacity" class="capacity-panel" data-testid="omp-announcements-capacity">
      <span class="capacity-title">附件卷容量（公告附件 + 充值凭证 + 工单附件共池）</span>
      <el-tag
        :type="ATTACHMENT_CAPACITY_LEVEL_TAG_TYPES[capacity.level]"
        data-testid="omp-announcements-capacity-level"
      >
        {{ ATTACHMENT_CAPACITY_LEVEL_LABELS[capacity.level] }}（{{ capacity.level }}）
      </el-tag>
      <span data-testid="omp-announcements-capacity-usage">
        已用 {{ formatCapacitySize(capacity.usedBytes) }} /
        {{ formatCapacitySize(capacity.limitBytes) }}（{{
          (capacity.usageRatio * 100).toFixed(1)
        }}%），告警水位 {{ formatCapacitySize(capacity.warnBytes) }}
      </span>
      <el-progress
        class="capacity-progress"
        :percentage="
          Number.isFinite(capacity.usageRatio)
            ? Math.min(100, Math.max(0, Math.round(capacity.usageRatio * 100)))
            : 0
        "
        :status="
          capacity.level === 'EXCEEDED'
            ? 'exception'
            : capacity.level === 'WARN'
              ? 'warning'
              : 'success'
        "
        data-testid="omp-announcements-capacity-progress"
      />
      <span
        v-if="capacity.announcementBytes != null && capacity.voucherBytes != null"
        data-testid="omp-announcements-capacity-breakdown"
      >
        其中公告附件 {{ formatCapacitySize(capacity.announcementBytes) }}、充值凭证
        {{ formatCapacitySize(capacity.voucherBytes)
        }}<span v-if="capacity.ticketBytes != null" data-testid="omp-announcements-capacity-ticket">
          、工单附件 {{ formatCapacitySize(capacity.ticketBytes) }}</span
        >
      </span>
      <span v-if="capacity.uploadBlocked" data-testid="omp-announcements-capacity-blocked">
        已达容量上限，新公告附件与充值凭证上传均将被拒收；请扩容调阈值或处置存量附件/凭证
      </span>
      <el-button
        :loading="capacityPatrolling"
        data-testid="omp-announcements-capacity-patrol"
        @click="patrolCapacity"
      >
        手动巡检
      </el-button>
      <span v-if="capacityPatrolResult" data-testid="omp-announcements-capacity-patrol-result">
        {{ capacityPatrolResult }}
      </span>
    </div>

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
      <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
      <div data-testid="omp-announcements-from-picker">
        <el-date-picker
          v-model="createdFrom"
          type="datetime"
          placeholder="创建时间起"
          value-format="YYYY-MM-DD HH:mm:ss"
        />
      </div>
      <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
      <div data-testid="omp-announcements-to-picker">
        <el-date-picker
          v-model="createdTo"
          type="datetime"
          placeholder="创建时间止"
          value-format="YYYY-MM-DD HH:mm:ss"
        />
      </div>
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

    <el-table :data="rows" border data-testid="omp-announcements-table" empty-text="暂无符合条件的数据">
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
            v-if="canHighRisk && row.status === 'DRAFT'"
            size="small"
            type="primary"
            plain
            :data-testid="`omp-announcements-row-publish-${row.id}`"
            @click="publishRow(row)"
          >
            发布
          </el-button>
          <el-button
            v-if="canHighRisk && row.status !== 'DISCARDED'"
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
        <!-- eslint-disable-next-line vue/no-v-html -- D0019 B13：正文经白名单消毒后渲染 -->
        <div
          class="announcement-content"
          v-html="sanitizeAnnouncementHtml(detailRow.contentHtml)"
        />
        <h4 class="detail-subhead">附件</h4>
        <p
          v-if="detailAttachmentSummary"
          class="note"
          data-testid="omp-announcements-detail-attachment-summary"
        >
          {{ announcementAttachmentSummaryText(detailAttachmentSummary) }}
        </p>
        <div data-testid="omp-announcements-detail-attachments">
          <p v-if="!detailRow.attachments.length" class="note">无附件。</p>
          <ul v-else class="attachment-list">
            <li
              v-for="att in detailRow.attachments"
              :key="att.id"
              class="attachment-item"
              :data-testid="`omp-announcements-detail-attachment-${att.id}`"
            >
              <span class="attachment-main">
                {{ att.fileName }}（{{ att.extension }}，{{ formatAttachmentSize(att.sizeBytes) }}）
              </span>
              <el-tag size="small" :type="attachmentStatusTagType(att)">
                {{ ANNOUNCEMENT_ATTACHMENT_STATUS_LABELS[att.status] }}
              </el-tag>
              <el-tag v-if="att.scanStatus" size="small" type="info">
                {{ ANNOUNCEMENT_ATTACHMENT_SCAN_LABELS[att.scanStatus] }}
              </el-tag>
              <el-button
                v-if="att.downloadable"
                size="small"
                :data-testid="`omp-announcements-detail-attachment-download-${att.id}`"
                @click="downloadAttachment(detailRow, att, 'detail')"
              >
                追溯下载
              </el-button>
              <span
                v-else
                class="attachment-unavailable"
                :data-testid="`omp-announcements-detail-attachment-unavailable-${att.id}`"
              >
                不可下载
              </span>
            </li>
          </ul>
        </div>
        <p class="note" data-testid="omp-announcements-detail-attachment-note">
          已发布/已废弃公告不可新增或移除附件；运营侧仅可追溯下载 READY
          附件。存量附件无文件体，明示不可用。
        </p>
      </template>
    </el-drawer>

    <el-dialog
      v-model="dialogVisible"
      :title="editingRow ? `编辑公告（草稿）：${editingRow.title}` : '新建公告'"
      width="680px"
      data-testid="omp-announcements-dialog"
      :before-close="editorBeforeClose"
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
            <p
              class="field-note attachment-note"
              data-testid="omp-announcements-attachment-draft-note"
            >
              <template v-if="!editingRow">
                先保存为草稿，再逐个选择文件上传；保存公告本身不再登记附件元数据。
              </template>
              <template v-else-if="canManageEditorAttachments">
                草稿期逐个上传：扩展名限 zip/rar/xlsx/docx/pdf/png/jpeg/jpg/mp4，实际字节单个
                ≤10MB、每条 ≤10 个；发布后不可增删。
              </template>
              <template v-else>已发布/已废弃公告不可新增或移除附件。</template>
            </p>
            <div data-testid="omp-announcements-attachment-list" class="attachment-list-wrap">
              <p v-if="!editorAttachments.length && !pendingUploads.length" class="note">
                暂无附件。
              </p>
              <ul v-else class="attachment-list">
                <li
                  v-for="att in editorAttachments"
                  :key="att.id"
                  class="attachment-item"
                  :data-testid="`omp-announcements-attachment-item-${att.id}`"
                >
                  <span class="attachment-main">
                    {{ att.fileName }}（{{ att.extension }}，{{
                      formatAttachmentSize(att.sizeBytes)
                    }}）
                  </span>
                  <el-tag size="small" :type="attachmentStatusTagType(att)">
                    {{ ANNOUNCEMENT_ATTACHMENT_STATUS_LABELS[att.status] }}
                  </el-tag>
                  <el-tag v-if="att.scanStatus" size="small" type="info">
                    {{ ANNOUNCEMENT_ATTACHMENT_SCAN_LABELS[att.scanStatus] }}
                  </el-tag>
                  <el-button
                    v-if="att.downloadable && editingRow"
                    size="small"
                    :data-testid="`omp-announcements-attachment-download-${att.id}`"
                    @click="downloadAttachment(editingRow, att, 'dialog')"
                  >
                    下载
                  </el-button>
                  <span
                    v-else
                    class="attachment-unavailable"
                    :data-testid="`omp-announcements-attachment-unavailable-${att.id}`"
                  >
                    不可下载
                  </span>
                  <el-button
                    v-if="canManageEditorAttachments"
                    size="small"
                    type="danger"
                    plain
                    :data-testid="`omp-announcements-attachment-remove-${att.id}`"
                    @click="removeEditorAttachment(att)"
                  >
                    移除
                  </el-button>
                </li>
                <li
                  v-for="pending in pendingUploads"
                  :key="pending.key"
                  class="attachment-item pending-item"
                  :data-testid="`omp-announcements-attachment-pending-${pending.key}`"
                >
                  <span class="attachment-main">
                    {{ pending.file.name }}（{{ formatAttachmentSize(pending.file.size) }}）
                  </span>
                  <span
                    class="attachment-status"
                    :data-testid="`omp-announcements-attachment-status-${pending.key}`"
                    >{{ pending.status === 'failed' ? '上传失败' : '上传中' }}</span
                  >
                  <el-progress
                    class="attachment-progress"
                    :percentage="pending.percent"
                    :status="pending.status === 'failed' ? 'exception' : undefined"
                    :data-testid="`omp-announcements-attachment-progress-${pending.key}`"
                  />
                  <span
                    v-if="pending.status === 'failed'"
                    class="attachment-error"
                    :data-testid="`omp-announcements-attachment-error-${pending.key}`"
                  >
                    {{ pending.error }}
                  </span>
                  <el-button
                    v-if="pending.status === 'failed'"
                    size="small"
                    type="primary"
                    plain
                    :data-testid="`omp-announcements-attachment-retry-${pending.key}`"
                    @click="uploadPendingAttachment(pending)"
                  >
                    重试
                  </el-button>
                  <el-button
                    v-if="pending.status === 'failed'"
                    size="small"
                    :data-testid="`omp-announcements-attachment-pending-remove-${pending.key}`"
                    @click="dismissPendingUpload(pending.key)"
                  >
                    放弃
                  </el-button>
                </li>
              </ul>
            </div>
            <!-- eslint-disable-next-line vue/html-self-closing -- 原生 file input 供 QA setInputFiles，Prettier 规范为自闭合 -->
            <input
              ref="attachmentFileInput"
              type="file"
              multiple
              class="attachment-file-input"
              accept=".zip,.rar,.xlsx,.docx,.pdf,.png,.jpeg,.jpg,.mp4"
              data-testid="omp-announcements-attachment-file-input"
              @change="onAttachmentFilesSelected"
            />
            <el-button
              size="small"
              :disabled="!canManageEditorAttachments || attachmentUploading"
              :loading="attachmentUploading"
              data-testid="omp-announcements-attachment-upload"
              @click="chooseAttachmentFiles"
            >
              选择文件上传
            </el-button>
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-announcements-dialog-cancel"
          @click="requestCloseEditor(() => (dialogVisible = false))"
        >
          取消
        </el-button>
        <el-button
          type="primary"
          data-testid="omp-announcements-dialog-confirm"
          :loading="editorSaving"
          :disabled="editorSaving"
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
.capacity-panel {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  font-size: 13px;
}
.capacity-title {
  font-weight: 600;
}
.capacity-progress {
  width: 180px;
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
.attachment-note {
  margin-left: 0;
}
.attachment-list-wrap {
  width: 100%;
}
.attachment-item {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  padding: 6px 0;
}
.attachment-main {
  overflow-wrap: anywhere;
}
.attachment-unavailable,
.attachment-error {
  color: var(--el-color-warning);
  font-size: 12px;
}
.attachment-progress {
  width: 180px;
}
.attachment-file-input {
  display: none;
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
  color: var(--fs-text-secondary);
  font-size: 13px;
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
