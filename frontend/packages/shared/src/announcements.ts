/**
 * 公告模块领域口径（P0010 已批准并入规格 §10.4，backend/README §67；
 * 契约 OMP v1.0.22 发布面 6 操作 / OMS v1.0.22 展示面 3 操作）：
 *
 * - 状态机三态：草稿 DRAFT --发布--> 已发布 PUBLISHED --废弃--> 已废弃
 *   DISCARDED；草稿可直接废弃；已发布不可直接编辑（改内容走废弃 + 新建，
 *   服务端 409 拦截）；已废弃为终态；**不设物理删除**（两端均无删除面）。
 *   仅立即发布：发布时间 = 发布动作时刻，不做定时。
 * - 受众：全部客户 ALL / 指定客户 SPECIFIC（目标集为客户主数据数字 ID，
 *   SPECIFIC 时非空、ALL 时恒空集）；客户内全账号同见、不做角色过滤。
 * - OMS 展示：公告区 = 本客户可见的已发布公告（发布时间倒序，永久展示者
 *   常驻于此）；弹窗待确认集 = 可见集 − 本账号已确认集（ack 按账号维度
 *   落痕、幂等，确认后不再弹窗；ack 不是已读回执，一期不做已读回执）。
 * - 附件只落元数据（文件名 / 扩展名 / 大小）：扩展名白名单
 *   zip/rar/xlsx/docx/pdf/png/jpeg/jpg/mp4、单个 ≤10MB、每条 ≤10 个；
 *   文件本体上传与存储不在本面包范围。
 * - 本地规则（mock 模式）与后端 AnnouncementService 逐条同源：校验顺序、
 *   错误码与明示文案照原文（见各函数注释），页面以 `[code] message`
 *   呈现，与 real 模式 ApiError 透传同形。
 */
import { MOCK_CUSTOMERS } from './masterdata'

// ---------------------------------------------------------------------------
// 记录形状（与后端 AnnouncementView / OmsAnnouncementView 逐字对齐的页面形）
// ---------------------------------------------------------------------------

export type AnnouncementStatusCode = 'DRAFT' | 'PUBLISHED' | 'DISCARDED'
export type AnnouncementAudienceCode = 'ALL' | 'SPECIFIC'

export interface AnnouncementAttachmentMeta {
  fileName: string
  /** 扩展名（小写比对），白名单见 ANNOUNCEMENT_ATTACHMENT_EXTENSIONS */
  extension: string
  sizeBytes: number
}

/** OMP 发布面回读记录（AnnouncementView 页面形，时刻为 ISO 字符串） */
export interface AnnouncementRecord {
  id: number
  title: string
  contentHtml: string
  /** 推送系统，固定 OMS（不可改） */
  pushSystem: string
  audience: AnnouncementAudienceCode
  targetCustomerIds: number[]
  permanent: boolean
  attachments: AnnouncementAttachmentMeta[]
  status: AnnouncementStatusCode
  publishedAtIso: string | null
  createdBy: string
  createdAtIso: string
  updatedAtIso: string
}

/** OMS 展示面回读记录（OmsAnnouncementView 页面形：只出展示字段） */
export interface OmsAnnouncementRecord {
  id: number
  title: string
  contentHtml: string
  permanent: boolean
  attachments: AnnouncementAttachmentMeta[]
  publishedAtIso: string
}

/** 保存入参（SaveAnnouncementRequest 页面形；附件 sizeBytes 可空 = 页面未录入大小，后端按 0 落） */
export interface AnnouncementSaveInput {
  title: string
  contentHtml: string
  audience: AnnouncementAudienceCode
  targetCustomerIds: number[]
  permanent: boolean
  attachments: AnnouncementAttachmentMeta[]
}

export const ANNOUNCEMENT_STATUS_LABELS: Record<AnnouncementStatusCode, string> = {
  DRAFT: '草稿',
  PUBLISHED: '已发布',
  DISCARDED: '已废弃',
}

// ---------------------------------------------------------------------------
// 附件规格（批次Y §五实测，与后端 AnnouncementService 常量逐字一致）
// ---------------------------------------------------------------------------

export const ANNOUNCEMENT_ATTACHMENT_EXTENSIONS: ReadonlySet<string> = new Set([
  'zip',
  'rar',
  'xlsx',
  'docx',
  'pdf',
  'png',
  'jpeg',
  'jpg',
  'mp4',
])
/** 单个附件大小上限：10MB */
export const ANNOUNCEMENT_ATTACHMENT_MAX_BYTES = 10 * 1024 * 1024
/** 每条公告附件个数上限 */
export const ANNOUNCEMENT_ATTACHMENT_MAX_COUNT = 10

/** 文件名 → 扩展名（最后一个点之后，小写；无扩展名回空串）——页面录入附件时由文件名派生 */
export function announcementAttachmentExtension(fileName: string): string {
  const name = fileName.trim()
  const dot = name.lastIndexOf('.')
  if (dot < 0 || dot === name.length - 1) return ''
  return name.slice(dot + 1).toLowerCase()
}

/** 字节数 → 页面呈现（B / KB / MB，保留一位小数；与后端 10MB 口径同源） */
export function formatAttachmentSize(sizeBytes: number): string {
  if (sizeBytes < 1024) return `${sizeBytes} B`
  if (sizeBytes < 1024 * 1024) return `${(sizeBytes / 1024).toFixed(1)} KB`
  return `${(sizeBytes / (1024 * 1024)).toFixed(1)} MB`
}

// ---------------------------------------------------------------------------
// 本地规则结果（与 ExchangeRateLocalResult / WarningLocalResult 同形）
// ---------------------------------------------------------------------------

export interface AnnouncementLocalResult<T> {
  ok: boolean
  code: string
  message: string
  value?: T
}

function announcementFail<T>(code: string, message: string): AnnouncementLocalResult<T> {
  return { ok: false, code, message }
}

function announcementOk<T>(value: T): AnnouncementLocalResult<T> {
  return { ok: true, code: '0', message: 'ok', value }
}

// ---------------------------------------------------------------------------
// 保存校验（与后端 AnnouncementService.validate + 控制器 BV 同序同文）
// 顺序：名称 BV → 正文 BV → 受众目标集 → 附件个数 → 附件逐个（名/扩展名/大小）
// ---------------------------------------------------------------------------

function validateAnnouncementSaveLocal(
  input: AnnouncementSaveInput,
): AnnouncementLocalResult<{ audience: AnnouncementAudienceCode; targetCustomerIds: number[] }> {
  if (!input.title || !input.title.trim())
    return announcementFail('VALIDATION_FAILED', '公告名称不能为空')
  if (!input.contentHtml || !input.contentHtml.trim())
    return announcementFail('VALIDATION_FAILED', '公告正文不能为空')
  const audience = input.audience ?? 'ALL'
  let targets = [...(input.targetCustomerIds ?? [])]
  if (audience === 'SPECIFIC' && targets.length === 0)
    return announcementFail('VALIDATION_FAILED', '指定客户时目标客户集不能为空')
  if (audience === 'ALL') targets = []
  const attachments = input.attachments ?? []
  if (attachments.length > ANNOUNCEMENT_ATTACHMENT_MAX_COUNT)
    return announcementFail(
      'VALIDATION_FAILED',
      `附件最多 ${ANNOUNCEMENT_ATTACHMENT_MAX_COUNT} 个，当前: ${attachments.length}`,
    )
  for (const att of attachments) {
    if (!att.fileName || !att.fileName.trim())
      return announcementFail('VALIDATION_FAILED', '附件文件名不能为空')
    const ext = (att.extension ?? '').toLowerCase()
    if (!ANNOUNCEMENT_ATTACHMENT_EXTENSIONS.has(ext))
      return announcementFail('VALIDATION_FAILED', `附件扩展名不支持: ${att.extension}`)
    if (att.sizeBytes < 0)
      return announcementFail('VALIDATION_FAILED', `附件大小非法: ${att.fileName}`)
    if (att.sizeBytes > ANNOUNCEMENT_ATTACHMENT_MAX_BYTES)
      return announcementFail('VALIDATION_FAILED', `附件大小超过上限 10MB: ${att.fileName}`)
  }
  return announcementOk({ audience, targetCustomerIds: targets })
}

// ---------------------------------------------------------------------------
// OMP 发布面本地规则（mock 模式；状态机与文案照 AnnouncementService 原文）
// ---------------------------------------------------------------------------

export interface OmpAnnouncementListFilter {
  status?: AnnouncementStatusCode
  keyword?: string
  /** 创建时间窗下界（含），ISO date-time */
  createdFromIso?: string
  /** 创建时间窗上界（含），ISO date-time */
  createdToIso?: string
}

/** 列表筛选（与后端 listForOmp 同语义：时间窗双闭、名称包含不分大小写、创建时间倒序） */
export function listOmpAnnouncementsLocal(
  rows: AnnouncementRecord[],
  filter: OmpAnnouncementListFilter = {},
): AnnouncementLocalResult<AnnouncementRecord[]> {
  if (filter.createdFromIso && filter.createdToIso && filter.createdFromIso > filter.createdToIso) {
    return announcementFail('VALIDATION_FAILED', '创建时间窗非法：from 不得晚于 to')
  }
  const kw = filter.keyword?.trim().toLowerCase()
  const list = rows
    .filter((row) => !filter.status || row.status === filter.status)
    .filter((row) => !kw || row.title.toLowerCase().includes(kw))
    .filter((row) => !filter.createdFromIso || row.createdAtIso >= filter.createdFromIso)
    .filter((row) => !filter.createdToIso || row.createdAtIso <= filter.createdToIso)
    .sort((a, b) => b.createdAtIso.localeCompare(a.createdAtIso) || b.id - a.id)
  return announcementOk(list)
}

/** 新建（落草稿）：校验后落 DRAFT，pushSystem 固定 OMS、创建人落操作者标识 */
export function createAnnouncementLocal(
  rows: AnnouncementRecord[],
  input: AnnouncementSaveInput,
  ctx: { nextId: number; nowIso: string; operator: string },
): AnnouncementLocalResult<{ rows: AnnouncementRecord[]; saved: AnnouncementRecord }> {
  const validated = validateAnnouncementSaveLocal(input)
  if (!validated.ok || !validated.value) return announcementFail(validated.code, validated.message)
  const saved: AnnouncementRecord = {
    id: ctx.nextId,
    title: input.title,
    contentHtml: input.contentHtml,
    pushSystem: 'OMS',
    audience: validated.value.audience,
    targetCustomerIds: validated.value.targetCustomerIds,
    permanent: input.permanent,
    attachments: (input.attachments ?? []).map((att) => ({ ...att })),
    status: 'DRAFT',
    publishedAtIso: null,
    createdBy: ctx.operator,
    createdAtIso: ctx.nowIso,
    updatedAtIso: ctx.nowIso,
  }
  return announcementOk({ rows: [...rows, saved], saved })
}

/** 编辑（仅草稿）：已发布 / 已废弃拦截原文照后端；校验在状态拦截之后（后端同序） */
export function updateAnnouncementLocal(
  rows: AnnouncementRecord[],
  id: number,
  input: AnnouncementSaveInput,
  ctx: { nowIso: string },
): AnnouncementLocalResult<{ rows: AnnouncementRecord[]; saved: AnnouncementRecord }> {
  const existing = rows.find((row) => row.id === id)
  if (!existing) return announcementFail('NOT_FOUND', `公告不存在: ${id}`)
  if (existing.status === 'PUBLISHED')
    return announcementFail(
      'ILLEGAL_STATE_TRANSITION',
      `已发布公告不可直接编辑，请废弃后新建: ${id}`,
    )
  if (existing.status === 'DISCARDED')
    return announcementFail('ILLEGAL_STATE_TRANSITION', `已废弃公告为终态，不可编辑: ${id}`)
  const validated = validateAnnouncementSaveLocal(input)
  if (!validated.ok || !validated.value) return announcementFail(validated.code, validated.message)
  const saved: AnnouncementRecord = {
    ...existing,
    title: input.title,
    contentHtml: input.contentHtml,
    audience: validated.value.audience,
    targetCustomerIds: validated.value.targetCustomerIds,
    permanent: input.permanent,
    attachments: (input.attachments ?? []).map((att) => ({ ...att })),
    updatedAtIso: ctx.nowIso,
  }
  return announcementOk({
    rows: rows.map((row) => (row.id === id ? saved : row)),
    saved,
  })
}

/** 发布（仅草稿）：publishedAt = 发布动作时刻（仅立即发布） */
export function publishAnnouncementLocal(
  rows: AnnouncementRecord[],
  id: number,
  ctx: { nowIso: string },
): AnnouncementLocalResult<{ rows: AnnouncementRecord[]; saved: AnnouncementRecord }> {
  const existing = rows.find((row) => row.id === id)
  if (!existing) return announcementFail('NOT_FOUND', `公告不存在: ${id}`)
  if (existing.status !== 'DRAFT')
    return announcementFail(
      'ILLEGAL_STATE_TRANSITION',
      `只有草稿公告可发布，当前: ${existing.status}`,
    )
  const saved: AnnouncementRecord = {
    ...existing,
    status: 'PUBLISHED',
    publishedAtIso: ctx.nowIso,
    updatedAtIso: ctx.nowIso,
  }
  return announcementOk({
    rows: rows.map((row) => (row.id === id ? saved : row)),
    saved,
  })
}

/** 废弃（草稿/已发布可废弃）：已废弃为终态，重复废弃拦截；废弃 ≠ 删除，记录保留 */
export function discardAnnouncementLocal(
  rows: AnnouncementRecord[],
  id: number,
  ctx: { nowIso: string },
): AnnouncementLocalResult<{ rows: AnnouncementRecord[]; saved: AnnouncementRecord }> {
  const existing = rows.find((row) => row.id === id)
  if (!existing) return announcementFail('NOT_FOUND', `公告不存在: ${id}`)
  if (existing.status === 'DISCARDED')
    return announcementFail('ILLEGAL_STATE_TRANSITION', `已废弃公告为终态，不可重复废弃: ${id}`)
  const saved: AnnouncementRecord = {
    ...existing,
    status: 'DISCARDED',
    updatedAtIso: ctx.nowIso,
  }
  return announcementOk({
    rows: rows.map((row) => (row.id === id ? saved : row)),
    saved,
  })
}

// ---------------------------------------------------------------------------
// OMS 展示面本地规则（mock 模式；可见性与 ack 语义照 AnnouncementService）
// ---------------------------------------------------------------------------

function announcementVisibleTo(row: AnnouncementRecord, customerId: number): boolean {
  return row.audience === 'ALL' || row.targetCustomerIds.includes(customerId)
}

function toOmsRecord(row: AnnouncementRecord): OmsAnnouncementRecord {
  return {
    id: row.id,
    title: row.title,
    contentHtml: row.contentHtml,
    permanent: row.permanent,
    attachments: row.attachments.map((att) => ({ ...att })),
    publishedAtIso: row.publishedAtIso ?? '',
  }
}

/** 公告区列表：本客户可见的已发布公告（发布时间倒序），永久展示者常驻于此 */
export function listOmsAnnouncementsLocal(
  rows: AnnouncementRecord[],
  customerId: number,
): OmsAnnouncementRecord[] {
  return rows
    .filter((row) => row.status === 'PUBLISHED' && announcementVisibleTo(row, customerId))
    .sort((a, b) => (b.publishedAtIso ?? '').localeCompare(a.publishedAtIso ?? '') || b.id - a.id)
    .map(toOmsRecord)
}

/** 弹窗待确认集：可见集 − 本账号已确认集（ackedIds 为本账号已确认公告 ID 集） */
export function listOmsAnnouncementPopupPendingLocal(
  rows: AnnouncementRecord[],
  customerId: number,
  ackedIds: ReadonlySet<number>,
): OmsAnnouncementRecord[] {
  return listOmsAnnouncementsLocal(rows, customerId).filter((row) => !ackedIds.has(row.id))
}

/**
 * 弹窗确认回写（账号维度）：公告须对本客户可见且已发布，否则 404 不泄露
 * 存在性；重复确认幂等（已确认集不变）。回写结果为新的已确认集（不改入参）。
 */
export function ackOmsAnnouncementLocal(
  rows: AnnouncementRecord[],
  customerId: number,
  ackedIds: ReadonlySet<number>,
  id: number,
): AnnouncementLocalResult<{ ackedIds: Set<number> }> {
  const target = rows.find((row) => row.id === id)
  if (!target || target.status !== 'PUBLISHED' || !announcementVisibleTo(target, customerId)) {
    return announcementFail('NOT_FOUND', `公告不存在: ${id}`)
  }
  const next = new Set(ackedIds)
  next.add(id)
  return announcementOk({ ackedIds: next })
}

// ---------------------------------------------------------------------------
// Mock 种子（演示租户口径：客户目录与 MOCK_CUSTOMERS 同序落数字 ID——
// 5PAE001→1 / 5PAE002→2 / 5PAE003→3 / 5PAE009→4 / 5PAE010→5，
// 与 real 模式 targetCustomerIds 数字 ID 形状同构）
// ---------------------------------------------------------------------------

export interface AnnouncementCustomerOption {
  id: number
  code: string
  name: string
}

/** mock 模式客户目录（OMP 指定客户选择面与 OMS 可见性定界共用） */
export const MOCK_ANNOUNCEMENT_CUSTOMERS: AnnouncementCustomerOption[] = MOCK_CUSTOMERS.map(
  (customer, index) => ({ id: index + 1, code: customer.code, name: customer.name }),
)

/** 客户代码 → mock 数字 ID（查无回 undefined，页面按不可见处理不臆造） */
export function mockAnnouncementCustomerId(customerCode: string): number | undefined {
  return MOCK_ANNOUNCEMENT_CUSTOMERS.find((c) => c.code === customerCode)?.id
}

export const MOCK_ANNOUNCEMENTS: AnnouncementRecord[] = [
  {
    id: 1,
    title: '2026 年春节假期仓库作业安排',
    contentHtml:
      '<p>春节假期期间各仓作业时间调整：除夕至初三暂停收货，初四起恢复正常上架与出库。</p><p>请提前安排入库预报与出库计划。</p>',
    pushSystem: 'OMS',
    audience: 'ALL',
    targetCustomerIds: [],
    permanent: true,
    attachments: [{ fileName: '春节假期作业安排.pdf', extension: 'pdf', sizeBytes: 245760 }],
    status: 'PUBLISHED',
    publishedAtIso: '2026-12-08T02:00:00.000Z',
    createdBy: 'omp-operator',
    createdAtIso: '2026-12-07T08:30:00.000Z',
    updatedAtIso: '2026-12-08T02:00:00.000Z',
  },
  {
    id: 2,
    title: '入库预约通道升级通知',
    contentHtml:
      '<p>入库预约通道已升级：大批量预报请提前 1 个工作日在 OMS 提交，以便仓库排班。</p>',
    pushSystem: 'OMS',
    audience: 'SPECIFIC',
    targetCustomerIds: [1],
    permanent: false,
    attachments: [],
    status: 'PUBLISHED',
    publishedAtIso: '2026-12-09T03:00:00.000Z',
    createdBy: 'omp-operator',
    createdAtIso: '2026-12-09T01:20:00.000Z',
    updatedAtIso: '2026-12-09T03:00:00.000Z',
  },
  {
    id: 3,
    title: '尾程渠道价格调整说明',
    contentHtml: '<p>本通知仅面向指定客户：尾程渠道价格自下周一起按新价目执行，详见附件。</p>',
    pushSystem: 'OMS',
    audience: 'SPECIFIC',
    targetCustomerIds: [2],
    permanent: false,
    attachments: [{ fileName: '尾程价目表-2026-12.xlsx', extension: 'xlsx', sizeBytes: 53248 }],
    status: 'PUBLISHED',
    publishedAtIso: '2026-12-09T05:00:00.000Z',
    createdBy: 'omp-operator',
    createdAtIso: '2026-12-09T04:10:00.000Z',
    updatedAtIso: '2026-12-09T05:00:00.000Z',
  },
  {
    id: 4,
    title: '旺季尾程时效提示（草稿）',
    contentHtml: '<p>旺季期间尾程派送时效预计延长 1–2 天，请提前与买家沟通。</p>',
    pushSystem: 'OMS',
    audience: 'ALL',
    targetCustomerIds: [],
    permanent: false,
    attachments: [],
    status: 'DRAFT',
    publishedAtIso: null,
    createdBy: 'omp-operator',
    createdAtIso: '2026-12-10T01:00:00.000Z',
    updatedAtIso: '2026-12-10T01:00:00.000Z',
  },
  {
    id: 5,
    title: '旧版包装规范通知',
    contentHtml: '<p>旧版包装规范已由新版替代，本公告废弃留痕。</p>',
    pushSystem: 'OMS',
    audience: 'ALL',
    targetCustomerIds: [],
    permanent: false,
    attachments: [],
    status: 'DISCARDED',
    publishedAtIso: '2026-11-20T02:00:00.000Z',
    createdBy: 'omp-operator',
    createdAtIso: '2026-11-19T06:00:00.000Z',
    updatedAtIso: '2026-12-01T02:00:00.000Z',
  },
]
