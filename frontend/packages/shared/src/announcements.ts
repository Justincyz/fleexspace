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
 * - 附件为独立子资源（D0014，契约 OMP/OMS v1.0.26、backend/README §76）：
 *   先保存草稿，再逐个上传文件体；扩展名白名单
 *   zip/rar/xlsx/docx/pdf/png/jpeg/jpg/mp4、实际字节单个 ≤10MB、每条
 *   ≤10 个，文件头与容器校验防改名伪装。已发布不可增删；存量元数据行
 *   LEGACY_UNAVAILABLE 明示不可用、不伪造下载入口；下载一律经后端鉴权
 *   代理（mock 以本地附件引擎同语义保存字节）。保存公告不再发送附件
 *   元数据，旧双写已退役。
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

export type AnnouncementAttachmentStatus =
  'READY' | 'QUARANTINED' | 'REMOVED' | 'LEGACY_UNAVAILABLE'
export type AnnouncementAttachmentScanStatus = 'PASSED' | 'INFECTED' | 'NOT_SCANNED'

/** 公告附件子资源页面形（OMP AnnouncementAttachment / OMS 子集同形；OMS 不下发 scanStatus） */
export interface AnnouncementAttachment {
  id: number
  fileName: string
  /** 扩展名（服务端规范化小写），白名单见 ANNOUNCEMENT_ATTACHMENT_EXTENSIONS */
  extension: string
  /** 服务端文件头探测内容类型；存量元数据行为 null */
  contentType: string | null
  /** 实际字节数 */
  sizeBytes: number
  status: AnnouncementAttachmentStatus
  /** OMP 追溯面扫描结论；OMS 客户面不下发时为 null */
  scanStatus: AnnouncementAttachmentScanStatus | null
  /** 仅 READY 为 true；页面不得仅凭状态自行伪造下载入口 */
  downloadable: boolean
}

/**
 * 编辑器附件追加（D-89-01）：上传在途合并后两路 pending 回同一
 * attachment，按 id 去重只呈现一行；不同 id 正常追加。
 */
export function appendAnnouncementAttachment(
  list: AnnouncementAttachment[],
  attachment: AnnouncementAttachment,
): AnnouncementAttachment[] {
  return list.some((item) => item.id === attachment.id) ? list : [...list, attachment]
}

/** 旧名称兼容别名；新代码统一使用 AnnouncementAttachment。 */
export type AnnouncementAttachmentMeta = AnnouncementAttachment

/** 上传文件最小形状（浏览器 File 天然满足；单测可构造同形对象） */
export interface AnnouncementAttachmentUploadFile {
  name: string
  size: number
  type?: string
  arrayBuffer?: () => Promise<ArrayBuffer>
}

export interface AnnouncementAttachmentUploadProgress {
  loaded: number
  total: number
  /** 0–100 整数百分比；total 未知时按已传字节与文件大小估算后钳制 */
  percent: number
}

export interface AnnouncementAttachmentDownload {
  fileName: string
  contentType: string
  sizeBytes: number
  blob: Blob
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
  attachments: AnnouncementAttachment[]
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
  attachments: AnnouncementAttachment[]
  publishedAtIso: string
}

/** 保存入参（SaveAnnouncementRequest 页面形；附件走独立子资源，保存不携带附件元数据） */
export interface AnnouncementSaveInput {
  title: string
  contentHtml: string
  audience: AnnouncementAudienceCode
  targetCustomerIds: number[]
  permanent: boolean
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

export const ANNOUNCEMENT_ATTACHMENT_STATUS_LABELS: Record<AnnouncementAttachmentStatus, string> = {
  READY: '可下载',
  QUARANTINED: '已隔离',
  REMOVED: '已移除',
  LEGACY_UNAVAILABLE: '存量附件不可用',
}

export const ANNOUNCEMENT_ATTACHMENT_SCAN_LABELS: Record<AnnouncementAttachmentScanStatus, string> =
  {
    PASSED: '扫描通过',
    INFECTED: '扫描命中',
    NOT_SCANNED: '未扫描',
  }

/** 扩展名 → 服务端探测内容类型（与 AttachmentContentValidator.contentTypeOf 同表） */
export function announcementAttachmentContentType(extension: string): string {
  switch (extension.toLowerCase()) {
    case 'zip':
      return 'application/zip'
    case 'rar':
      return 'application/vnd.rar'
    case 'xlsx':
      return 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
    case 'docx':
      return 'application/vnd.openxmlformats-officedocument.wordprocessingml.document'
    case 'pdf':
      return 'application/pdf'
    case 'png':
      return 'image/png'
    case 'jpeg':
    case 'jpg':
      return 'image/jpeg'
    case 'mp4':
      return 'video/mp4'
    default:
      return 'application/octet-stream'
  }
}

export function cloneAnnouncementAttachment(
  attachment: AnnouncementAttachment,
): AnnouncementAttachment {
  return { ...attachment }
}

export function cloneAnnouncementRecord(row: AnnouncementRecord): AnnouncementRecord {
  return {
    ...row,
    targetCustomerIds: [...row.targetCustomerIds],
    attachments: row.attachments.map(cloneAnnouncementAttachment),
  }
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
// 附件内容校验（mock 与后端 AttachmentContentValidator 同序同文）：
// 文件名规范化/双扩展名 → 数量（上传函数）→ 实际字节上限 → 空文件 →
// 文件头签名 → zip/xlsx/docx 容器与加密条目。扩展名只是第一道门，
// mock 不采信 File.type，real 仍以后端回执为最终判定。
// ---------------------------------------------------------------------------

const ANNOUNCEMENT_ATTACHMENT_DANGEROUS_INNER_EXTENSIONS = new Set([
  'exe',
  'dll',
  'com',
  'bat',
  'cmd',
  'sh',
  'ps1',
  'msi',
  'jar',
  'class',
  'js',
  'vbs',
  'scr',
  'html',
  'htm',
  'svg',
  'php',
  'jsp',
  'asp',
  'aspx',
])

export interface AnnouncementAttachmentFileNameCheck {
  fileName: string
  extension: string
}

export function checkAnnouncementAttachmentFileName(
  rawFileName: string,
): AnnouncementLocalResult<AnnouncementAttachmentFileNameCheck> {
  if (!rawFileName || !rawFileName.trim())
    return announcementFail('VALIDATION_FAILED', '附件文件名不能为空')
  const normalized = rawFileName.replace(/\\/g, '/')
  const fileName = normalized.slice(normalized.lastIndexOf('/') + 1).trim()
  if (
    !fileName ||
    fileName.length > 256 ||
    [...fileName].some((char) => char.charCodeAt(0) < 0x20 || char.charCodeAt(0) === 0x7f)
  ) {
    return announcementFail('VALIDATION_FAILED', `附件文件名非法: ${rawFileName}`)
  }
  const dot = fileName.lastIndexOf('.')
  if (dot <= 0 || dot === fileName.length - 1)
    return announcementFail('VALIDATION_FAILED', `附件文件名缺少扩展名: ${fileName}`)
  const extension = fileName.slice(dot + 1).toLowerCase()
  if (!ANNOUNCEMENT_ATTACHMENT_EXTENSIONS.has(extension))
    return announcementFail('VALIDATION_FAILED', `附件扩展名不支持: ${extension}`)
  const stem = fileName.slice(0, dot)
  const innerDot = stem.lastIndexOf('.')
  if (innerDot > 0) {
    const inner = stem.slice(innerDot + 1).toLowerCase()
    if (ANNOUNCEMENT_ATTACHMENT_DANGEROUS_INNER_EXTENSIONS.has(inner)) {
      return announcementFail('VALIDATION_FAILED', `附件文件名疑似双扩展名伪装: ${fileName}`)
    }
  }
  return announcementOk({ fileName, extension })
}

function announcementBytesStartWith(bytes: Uint8Array, signature: number[]): boolean {
  return (
    bytes.length >= signature.length && signature.every((value, index) => bytes[index] === value)
  )
}

function announcementAttachmentSignatureMatches(extension: string, bytes: Uint8Array): boolean {
  switch (extension) {
    case 'zip':
    case 'xlsx':
    case 'docx':
      return (
        announcementBytesStartWith(bytes, [0x50, 0x4b, 0x03, 0x04]) ||
        announcementBytesStartWith(bytes, [0x50, 0x4b, 0x05, 0x06]) ||
        announcementBytesStartWith(bytes, [0x50, 0x4b, 0x07, 0x08])
      )
    case 'rar':
      return announcementBytesStartWith(bytes, [0x52, 0x61, 0x72, 0x21, 0x1a, 0x07])
    case 'pdf':
      return announcementBytesStartWith(bytes, [0x25, 0x50, 0x44, 0x46, 0x2d])
    case 'png':
      return announcementBytesStartWith(bytes, [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a])
    case 'jpeg':
    case 'jpg':
      return announcementBytesStartWith(bytes, [0xff, 0xd8, 0xff])
    case 'mp4':
      return (
        bytes.length >= 8 &&
        bytes[4] === 0x66 &&
        bytes[5] === 0x74 &&
        bytes[6] === 0x79 &&
        bytes[7] === 0x70
      )
    default:
      return false
  }
}

function validateAnnouncementZipContainer(
  extension: string,
  bytes: Uint8Array,
): AnnouncementLocalResult<true> {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
  const u16 = (offset: number) => view.getUint16(offset, true)
  const u32 = (offset: number) => view.getUint32(offset, true)
  let eocd = -1
  const min = Math.max(0, bytes.length - 22 - 0xffff)
  for (let offset = bytes.length - 22; offset >= min; offset -= 1) {
    if (u32(offset) === 0x06054b50 && offset + 22 + u16(offset + 20) === bytes.length) {
      eocd = offset
      break
    }
  }
  if (eocd < 0)
    return announcementFail('VALIDATION_FAILED', `附件压缩容器损坏或不可读: ${extension}`)
  const entries = u16(eocd + 10)
  let position = u32(eocd + 16)
  let hasContentTypes = false
  let hasOfficeDir = false
  const decoder = new TextDecoder()
  for (let index = 0; index < Math.min(entries, 1024); index += 1) {
    if (position + 46 > bytes.length || u32(position) !== 0x02014b50) {
      return announcementFail('VALIDATION_FAILED', `附件压缩容器损坏或不可读: ${extension}`)
    }
    const flags = u16(position + 8)
    if ((flags & 0x0001) !== 0) {
      return announcementFail(
        'VALIDATION_FAILED',
        `加密压缩包无法完整扫描，首发不支持: ${extension}`,
      )
    }
    const nameLength = u16(position + 28)
    const extraLength = u16(position + 30)
    const commentLength = u16(position + 32)
    if (position + 46 + nameLength > bytes.length) {
      return announcementFail('VALIDATION_FAILED', `附件压缩容器损坏或不可读: ${extension}`)
    }
    const entryName = decoder.decode(bytes.slice(position + 46, position + 46 + nameLength))
    if (entryName === '[Content_Types].xml') hasContentTypes = true
    if (extension === 'xlsx' && entryName.startsWith('xl/')) hasOfficeDir = true
    if (extension === 'docx' && entryName.startsWith('word/')) hasOfficeDir = true
    position += 46 + nameLength + extraLength + commentLength
  }
  if ((extension === 'xlsx' || extension === 'docx') && !(hasContentTypes && hasOfficeDir)) {
    return announcementFail(
      'VALIDATION_FAILED',
      `附件内容与扩展名不一致（非 Office Open XML 容器）: ${extension}`,
    )
  }
  return announcementOk(true)
}

export interface ValidatedAnnouncementAttachmentFile extends AnnouncementAttachmentFileNameCheck {
  contentType: string
  sizeBytes: number
  bytes: Uint8Array
}

/** 校验已读入的实际字节；调用方先做文件名与数量检查时可复用同一判定。 */
export function validateAnnouncementAttachmentBytes(
  checkedName: AnnouncementAttachmentFileNameCheck,
  bytes: Uint8Array,
): AnnouncementLocalResult<ValidatedAnnouncementAttachmentFile> {
  if (bytes.length > ANNOUNCEMENT_ATTACHMENT_MAX_BYTES) {
    return announcementFail('VALIDATION_FAILED', `附件大小超过上限 10MB: ${checkedName.fileName}`)
  }
  if (bytes.length <= 0) return announcementFail('VALIDATION_FAILED', '附件文件为空')
  if (!announcementAttachmentSignatureMatches(checkedName.extension, bytes)) {
    return announcementFail(
      'VALIDATION_FAILED',
      `附件内容与扩展名不一致（疑似改名伪装）: ${checkedName.extension}`,
    )
  }
  if (['zip', 'xlsx', 'docx'].includes(checkedName.extension)) {
    const container = validateAnnouncementZipContainer(checkedName.extension, bytes)
    if (!container.ok) return announcementFail(container.code, container.message)
  }
  return announcementOk({
    ...checkedName,
    contentType: announcementAttachmentContentType(checkedName.extension),
    sizeBytes: bytes.length,
    bytes,
  })
}

/** 读取并校验一个待上传文件（不检查公告状态与已有数量）。 */
export async function readAnnouncementAttachmentFileBytes(
  file: AnnouncementAttachmentUploadFile,
): Promise<Uint8Array> {
  if (typeof file.arrayBuffer === 'function') {
    return new Uint8Array(await file.arrayBuffer())
  }
  // 旧浏览器/jsdom File 无 arrayBuffer 时走 FileReader，不改变校验口径。
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve(new Uint8Array(reader.result as ArrayBuffer))
    reader.onerror = () => reject(reader.error ?? new Error('附件文件读取失败'))
    reader.readAsArrayBuffer(file as unknown as Blob)
  })
}

export async function validateAnnouncementAttachmentFile(
  file: AnnouncementAttachmentUploadFile,
): Promise<AnnouncementLocalResult<ValidatedAnnouncementAttachmentFile>> {
  const checkedName = checkAnnouncementAttachmentFileName(file.name)
  if (!checkedName.ok || !checkedName.value)
    return announcementFail(checkedName.code, checkedName.message)
  // 深挖二十八轮：读前以声明大小预检——此前全量读入内存后才判 10MB，
  // 选 2GB 文件先卡死/OOM 才报错；实际字节校验保留防伪报大小。
  if (file.size > ANNOUNCEMENT_ATTACHMENT_MAX_BYTES) {
    return announcementFail(
      'VALIDATION_FAILED',
      `附件大小超过上限 10MB: ${checkedName.value.fileName}`,
    )
  }
  if (file.size <= 0) return announcementFail('VALIDATION_FAILED', '附件文件为空')
  const bytes = await readAnnouncementAttachmentFileBytes(file)
  return validateAnnouncementAttachmentBytes(checkedName.value, bytes)
}

/**
 * 生成无压缩 stored zip 字节。仅供 mock 种子与单测构造真实 OOXML 容器，
 * 不承担通用压缩职责；条目名与内容均按 UTF-8 落盘且 CRC 正确。
 */
export function buildStoredZipBytes(entries: Array<{ name: string; content: string }>): Uint8Array {
  const encoder = new TextEncoder()
  const crcTable = Array.from({ length: 256 }, (_, index) => {
    let value = index
    for (let bit = 0; bit < 8; bit += 1)
      value = value & 1 ? 0xedb88320 ^ (value >>> 1) : value >>> 1
    return value >>> 0
  })
  const crc32 = (bytes: Uint8Array) => {
    let crc = 0xffffffff
    for (const byte of bytes) crc = crcTable[(crc ^ byte) & 0xff] ^ (crc >>> 8)
    return (crc ^ 0xffffffff) >>> 0
  }
  const localParts: Uint8Array[] = []
  const centralParts: Uint8Array[] = []
  let localOffset = 0
  for (const entry of entries) {
    const name = encoder.encode(entry.name)
    const content = encoder.encode(entry.content)
    const crc = crc32(content)
    const local = new Uint8Array(30 + name.length + content.length)
    const localView = new DataView(local.buffer)
    localView.setUint32(0, 0x04034b50, true)
    localView.setUint16(4, 20, true)
    localView.setUint16(8, 0, true)
    localView.setUint32(14, crc, true)
    localView.setUint32(18, content.length, true)
    localView.setUint32(22, content.length, true)
    localView.setUint16(26, name.length, true)
    local.set(name, 30)
    local.set(content, 30 + name.length)
    localParts.push(local)

    const central = new Uint8Array(46 + name.length)
    const centralView = new DataView(central.buffer)
    centralView.setUint32(0, 0x02014b50, true)
    centralView.setUint16(4, 20, true)
    centralView.setUint16(6, 20, true)
    centralView.setUint16(10, 0, true)
    centralView.setUint32(16, crc, true)
    centralView.setUint32(20, content.length, true)
    centralView.setUint32(24, content.length, true)
    centralView.setUint16(28, name.length, true)
    centralView.setUint32(42, localOffset, true)
    central.set(name, 46)
    centralParts.push(central)
    localOffset += local.length
  }
  const centralSize = centralParts.reduce((sum, part) => sum + part.length, 0)
  const end = new Uint8Array(22)
  const endView = new DataView(end.buffer)
  endView.setUint32(0, 0x06054b50, true)
  endView.setUint16(8, entries.length, true)
  endView.setUint16(10, entries.length, true)
  endView.setUint32(12, centralSize, true)
  endView.setUint32(16, localOffset, true)
  const all = new Uint8Array(localOffset + centralSize + end.length)
  let offset = 0
  for (const part of [...localParts, ...centralParts, end]) {
    all.set(part, offset)
    offset += part.length
  }
  return all
}

// ---------------------------------------------------------------------------
// 保存校验（与后端 AnnouncementService.validate + 控制器 BV 同序同文）
// 顺序：名称 BV → 正文 BV → 受众目标集；附件不在保存载荷内，见子资源规则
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
    .map((row) => ({
      ...cloneAnnouncementRecord(row),
      attachments: row.attachments
        .filter((att) => att.status !== 'REMOVED')
        .map(cloneAnnouncementAttachment),
    }))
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
    attachments: [],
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
    attachments: existing.attachments.map(cloneAnnouncementAttachment),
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
  ctx: { nowIso: string; attachmentBodies: ReadonlyMap<string, Blob> },
): AnnouncementLocalResult<{ rows: AnnouncementRecord[]; saved: AnnouncementRecord }> {
  const existing = rows.find((row) => row.id === id)
  if (!existing) return announcementFail('NOT_FOUND', `公告不存在: ${id}`)
  if (existing.status !== 'DRAFT')
    return announcementFail(
      'ILLEGAL_STATE_TRANSITION',
      `只有草稿公告可发布，当前: ${existing.status}`,
    )
  const attachments = existing.attachments.filter((att) => att.status !== 'REMOVED')
  if (attachments.length > ANNOUNCEMENT_ATTACHMENT_MAX_COUNT) {
    return announcementFail(
      'VALIDATION_FAILED',
      `附件最多 ${ANNOUNCEMENT_ATTACHMENT_MAX_COUNT} 个，当前: ${attachments.length}`,
    )
  }
  for (const att of attachments) {
    if (att.status === 'QUARANTINED') {
      return announcementFail('VALIDATION_FAILED', `附件扫描未通过，不可发布: ${att.fileName}`)
    }
    if (
      att.status === 'READY' &&
      !ctx.attachmentBodies.has(announcementAttachmentBodyKey(id, att.id))
    ) {
      return announcementFail('VALIDATION_FAILED', `附件文件体缺失，不可发布: ${att.fileName}`)
    }
  }
  const saved: AnnouncementRecord = {
    ...cloneAnnouncementRecord(existing),
    attachments: attachments.map(cloneAnnouncementAttachment),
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
    ...cloneAnnouncementRecord(existing),
    status: 'DISCARDED',
    updatedAtIso: ctx.nowIso,
  }
  return announcementOk({
    rows: rows.map((row) => (row.id === id ? saved : row)),
    saved,
  })
}

// ---------------------------------------------------------------------------
// 本地附件引擎（mock 同语义）：文件体只存在页面持有的 Blob Map，不进公告
// 记录形状；上传/移除/下载/发布复检与后端 AnnouncementAttachmentService
// 同状态、同错误码、同文案。扫描服务首发未配置，mock 如实落 NOT_SCANNED，
// 不伪造 PASSED；因此 mock 不产生 QUARANTINED（隔离呈现由 DTO/种子行覆盖）。
// ---------------------------------------------------------------------------

export interface LocalAnnouncementAttachmentStore {
  bodies: Map<string, Blob>
  nextAttachmentId: number
}

export function announcementAttachmentBodyKey(
  announcementId: number,
  attachmentId: number,
): string {
  return `${announcementId}:${attachmentId}`
}

const MOCK_ANNOUNCEMENT_PDF_BYTES = new TextEncoder().encode(
  '%PDF-1.4\n1 0 obj\n<< /Type /Catalog >>\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF\n',
)
const MOCK_ANNOUNCEMENT_DRAFT_PDF_BYTES = new TextEncoder().encode(
  '%PDF-1.4\n% Fleexspace mock draft attachment\n%%EOF\n',
)
const MOCK_ANNOUNCEMENT_XLSX_BYTES = buildStoredZipBytes([
  {
    name: '[Content_Types].xml',
    content:
      '<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="xml" ContentType="application/xml"/></Types>',
  },
  {
    name: 'xl/workbook.xml',
    content:
      '<?xml version="1.0" encoding="UTF-8"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheets/></workbook>',
  },
])

function mockSeedAnnouncementAttachmentBody(
  announcementId: number,
  attachment: AnnouncementAttachment,
): Blob | null {
  if (attachment.status !== 'READY') return null
  const key = announcementAttachmentBodyKey(announcementId, attachment.id)
  const bytes =
    key === '1:101'
      ? MOCK_ANNOUNCEMENT_PDF_BYTES
      : key === '3:301'
        ? MOCK_ANNOUNCEMENT_XLSX_BYTES
        : key === '4:401'
          ? MOCK_ANNOUNCEMENT_DRAFT_PDF_BYTES
          : null
  return bytes
    ? new Blob([bytes.slice().buffer], {
        type: attachment.contentType ?? announcementAttachmentContentType(attachment.extension),
      })
    : null
}

/** 为 mock 页面创建附件体仓库；只为已知种子 READY 行注入演示字节。 */
export function createLocalAnnouncementAttachmentStore(
  rows: AnnouncementRecord[] = MOCK_ANNOUNCEMENTS,
): LocalAnnouncementAttachmentStore {
  const bodies = new Map<string, Blob>()
  let maxAttachmentId = 0
  for (const row of rows) {
    for (const attachment of row.attachments) {
      maxAttachmentId = Math.max(maxAttachmentId, attachment.id)
      const body = mockSeedAnnouncementAttachmentBody(row.id, attachment)
      if (body) bodies.set(announcementAttachmentBodyKey(row.id, attachment.id), body)
    }
  }
  return { bodies, nextAttachmentId: maxAttachmentId + 1 }
}

function requireDraftAnnouncementLocal(
  rows: AnnouncementRecord[],
  announcementId: number,
  action: string,
): AnnouncementLocalResult<AnnouncementRecord> {
  const row = rows.find((item) => item.id === announcementId)
  if (!row) return announcementFail('NOT_FOUND', `公告不存在: ${announcementId}`)
  if (row.status !== 'DRAFT') {
    return announcementFail(
      'ILLEGAL_STATE_TRANSITION',
      `只有草稿公告可${action}，当前: ${row.status}`,
    )
  }
  return announcementOk(row)
}

/**
 * 草稿附件上传：公告/草稿 → 文件名 → 数量 → 实际字节与内容校验。
 * 成功后附件 READY + NOT_SCANNED，文件体进入本地仓库；失败不留行、不留体。
 */
export async function uploadAnnouncementAttachmentLocal(
  rows: AnnouncementRecord[],
  store: LocalAnnouncementAttachmentStore,
  announcementId: number,
  file: AnnouncementAttachmentUploadFile,
  onProgress?: (progress: AnnouncementAttachmentUploadProgress) => void,
  options: { capacityLimitBytes?: number; voucherBytes?: number } = {},
): Promise<
  AnnouncementLocalResult<{ rows: AnnouncementRecord[]; attachment: AnnouncementAttachment }>
> {
  const target = requireDraftAnnouncementLocal(rows, announcementId, '上传附件')
  if (!target.ok || !target.value) return announcementFail(target.code, target.message)
  const checkedName = checkAnnouncementAttachmentFileName(file.name)
  if (!checkedName.ok || !checkedName.value)
    return announcementFail(checkedName.code, checkedName.message)
  const existing = target.value.attachments.filter((att) => att.status !== 'REMOVED')
  if (existing.length >= ANNOUNCEMENT_ATTACHMENT_MAX_COUNT) {
    return announcementFail('VALIDATION_FAILED', `附件最多 ${ANNOUNCEMENT_ATTACHMENT_MAX_COUNT} 个`)
  }
  onProgress?.({ loaded: 0, total: file.size, percent: 0 })
  const bytes = await readAnnouncementAttachmentFileBytes(file)
  const validated = validateAnnouncementAttachmentBytes(checkedName.value, bytes)
  if (!validated.ok || !validated.value) return announcementFail(validated.code, validated.message)
  // 容量共池守卫（backend §148）：公告+凭证合并计量，超限拒收同后端原文
  const capacityLimit = options.capacityLimitBytes ?? ATTACHMENT_CAPACITY_DEFAULT_LIMIT_BYTES
  const capacityUsed =
    attachmentCapacityLocal(rows, { voucherBytes: options.voucherBytes }).usedBytes
  if (capacityUsed + validated.value.sizeBytes > capacityLimit) {
    return announcementFail(
      'VALIDATION_FAILED',
      `附件卷租户容量已达上限，拒绝新上传: usedBytes=${capacityUsed}, incomingBytes=${validated.value.sizeBytes}, limitBytes=${capacityLimit}`,
    )
  }
  const chunkSize = 256 * 1024
  for (let loaded = chunkSize; loaded < bytes.length; loaded += chunkSize) {
    onProgress?.({
      loaded,
      total: bytes.length,
      percent: Math.min(99, Math.floor((loaded / bytes.length) * 100)),
    })
    await Promise.resolve()
  }
  const attachment: AnnouncementAttachment = {
    id: store.nextAttachmentId,
    fileName: validated.value.fileName,
    extension: validated.value.extension,
    contentType: validated.value.contentType,
    sizeBytes: validated.value.sizeBytes,
    status: 'READY',
    scanStatus: 'NOT_SCANNED',
    downloadable: true,
  }
  store.nextAttachmentId += 1
  store.bodies.set(
    announcementAttachmentBodyKey(announcementId, attachment.id),
    new Blob([bytes.slice().buffer], { type: attachment.contentType ?? undefined }),
  )
  const saved = cloneAnnouncementRecord(target.value)
  saved.attachments = [
    ...existing.map(cloneAnnouncementAttachment),
    cloneAnnouncementAttachment(attachment),
  ]
  onProgress?.({ loaded: bytes.length, total: bytes.length, percent: 100 })
  return announcementOk({
    rows: rows.map((row) => (row.id === announcementId ? saved : row)),
    attachment,
  })
}

/** 草稿附件移除：呈现清单移除该行、删除文件体，回执状态 REMOVED。 */
export function removeAnnouncementAttachmentLocal(
  rows: AnnouncementRecord[],
  store: LocalAnnouncementAttachmentStore,
  announcementId: number,
  attachmentId: number,
): AnnouncementLocalResult<{ rows: AnnouncementRecord[]; attachment: AnnouncementAttachment }> {
  const target = requireDraftAnnouncementLocal(rows, announcementId, '移除附件')
  if (!target.ok || !target.value) return announcementFail(target.code, target.message)
  const existing = target.value.attachments.find(
    (att) => att.id === attachmentId && att.status !== 'REMOVED',
  )
  if (!existing) return announcementFail('NOT_FOUND', `附件不存在: ${attachmentId}`)
  const attachment: AnnouncementAttachment = {
    ...cloneAnnouncementAttachment(existing),
    status: 'REMOVED',
    downloadable: false,
  }
  store.bodies.delete(announcementAttachmentBodyKey(announcementId, attachmentId))
  const saved = cloneAnnouncementRecord(target.value)
  saved.attachments = target.value.attachments
    .filter((att) => att.id !== attachmentId && att.status !== 'REMOVED')
    .map(cloneAnnouncementAttachment)
  return announcementOk({
    rows: rows.map((row) => (row.id === announcementId ? saved : row)),
    attachment,
  })
}

function downloadAnnouncementAttachmentLocal(
  row: AnnouncementRecord | undefined,
  store: LocalAnnouncementAttachmentStore,
  announcementId: number,
  attachmentId: number,
): AnnouncementLocalResult<AnnouncementAttachmentDownload> {
  const attachment = row?.attachments.find((att) => att.id === attachmentId)
  const body = store.bodies.get(announcementAttachmentBodyKey(announcementId, attachmentId))
  if (!row || !attachment || !attachment.downloadable || attachment.status !== 'READY' || !body) {
    return announcementFail('NOT_FOUND', `附件不存在: ${attachmentId}`)
  }
  return announcementOk({
    fileName: attachment.fileName,
    contentType: attachment.contentType ?? announcementAttachmentContentType(attachment.extension),
    sizeBytes: body.size,
    blob: body,
  })
}

/** OMP 追溯下载：草稿/已发布/已废弃均可，仅 READY 且文件体存在。 */
export function downloadOmpAnnouncementAttachmentLocal(
  rows: AnnouncementRecord[],
  store: LocalAnnouncementAttachmentStore,
  announcementId: number,
  attachmentId: number,
): AnnouncementLocalResult<AnnouncementAttachmentDownload> {
  const row = rows.find((item) => item.id === announcementId)
  if (!row) return announcementFail('NOT_FOUND', `公告不存在: ${announcementId}`)
  return downloadAnnouncementAttachmentLocal(row, store, announcementId, attachmentId)
}

/** OMS 下载：每次复检已发布 + 受众可见 + READY；任一不满足统一 404。 */
export function downloadOmsAnnouncementAttachmentLocal(
  rows: AnnouncementRecord[],
  store: LocalAnnouncementAttachmentStore,
  customerId: number,
  announcementId: number,
  attachmentId: number,
): AnnouncementLocalResult<AnnouncementAttachmentDownload> {
  const row = rows.find(
    (item) =>
      item.id === announcementId &&
      item.status === 'PUBLISHED' &&
      announcementVisibleTo(item, customerId),
  )
  if (!row) return announcementFail('NOT_FOUND', `公告不存在: ${announcementId}`)
  return downloadAnnouncementAttachmentLocal(row, store, announcementId, attachmentId)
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
    attachments: row.attachments
      .filter((att) => att.status === 'READY' || att.status === 'LEGACY_UNAVAILABLE')
      .map((att) => ({ ...cloneAnnouncementAttachment(att), scanStatus: null })),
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
    attachments: [
      {
        id: 101,
        fileName: '春节假期作业安排.pdf',
        extension: 'pdf',
        contentType: 'application/pdf',
        sizeBytes: MOCK_ANNOUNCEMENT_PDF_BYTES.length,
        status: 'READY',
        scanStatus: 'NOT_SCANNED',
        downloadable: true,
      },
      {
        id: 102,
        fileName: '历史假期安排.pdf',
        extension: 'pdf',
        contentType: null,
        sizeBytes: 245760,
        status: 'LEGACY_UNAVAILABLE',
        scanStatus: 'NOT_SCANNED',
        downloadable: false,
      },
    ],
    status: 'PUBLISHED',
    publishedAtIso: '2026-12-08T02:00:00.000Z',
    createdBy: 'omp-admin',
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
    createdBy: 'omp-admin',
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
    attachments: [
      {
        id: 301,
        fileName: '尾程价目表-2026-12.xlsx',
        extension: 'xlsx',
        contentType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
        sizeBytes: MOCK_ANNOUNCEMENT_XLSX_BYTES.length,
        status: 'READY',
        scanStatus: 'NOT_SCANNED',
        downloadable: true,
      },
    ],
    status: 'PUBLISHED',
    publishedAtIso: '2026-12-09T05:00:00.000Z',
    createdBy: 'omp-admin',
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
    attachments: [
      {
        id: 401,
        fileName: '旺季时效说明.pdf',
        extension: 'pdf',
        contentType: 'application/pdf',
        sizeBytes: MOCK_ANNOUNCEMENT_DRAFT_PDF_BYTES.length,
        status: 'READY',
        scanStatus: 'NOT_SCANNED',
        downloadable: true,
      },
      {
        id: 402,
        fileName: '历史旺季说明.pdf',
        extension: 'pdf',
        contentType: null,
        sizeBytes: 53248,
        status: 'LEGACY_UNAVAILABLE',
        scanStatus: 'NOT_SCANNED',
        downloadable: false,
      },
    ],
    status: 'DRAFT',
    publishedAtIso: null,
    createdBy: 'omp-admin',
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
    createdBy: 'omp-admin',
    createdAtIso: '2026-11-19T06:00:00.000Z',
    updatedAtIso: '2026-12-01T02:00:00.000Z',
  },
]

/**
 * 公告正文消毒渲染（D0019 B13 / 规格 §10.4 第 8 条）：富文本白名单过滤后
 * 才允许 v-html 注入。白名单外标签剥壳留文本，script/style/iframe 等危险
 * 标签连内容一并删除；属性全剥，仅 a[href] 保留 http/https/mailto 并强制
 * rel="noopener noreferrer"。纯字符串实现（shared 跑 node 环境、无 DOM），
 * 不引第三方消毒库。
 */
const SANITIZE_ALLOWED_TAGS = new Set([
  'p', 'br', 'strong', 'b', 'em', 'i', 'u', 's', 'ul', 'ol', 'li',
  'blockquote', 'h3', 'h4', 'span', 'div', 'a',
])
const SANITIZE_DROP_WITH_CONTENT = new Set([
  'script', 'style', 'iframe', 'object', 'embed', 'form', 'svg', 'math',
  'template', 'noscript', 'title', 'textarea',
])

export function sanitizeAnnouncementHtml(html: string): string {
  if (!html) return ''
  let out = ''
  let dropDepth = 0
  const tagRe = /<!--[\s\S]*?-->|<\/?([a-zA-Z][a-zA-Z0-9]*)((?:[^>"']|"[^"]*"|'[^']*')*)\/?>|</g
  let last = 0
  let m: RegExpExecArray | null
  while ((m = tagRe.exec(html)) !== null) {
    if (dropDepth === 0) out += html.slice(last, m.index)
    last = tagRe.lastIndex
    if (m[1] === undefined) {
      // 注释或孤立 '<'：注释丢弃，孤立 '<' 转义
      if (m[0] === '<' && dropDepth === 0) out += '&lt;'
      continue
    }
    const tag = m[1].toLowerCase()
    const isClose = m[0].startsWith('</')
    if (SANITIZE_DROP_WITH_CONTENT.has(tag)) {
      if (isClose) dropDepth = Math.max(0, dropDepth - 1)
      else if (!m[0].endsWith('/>')) dropDepth += 1
      continue
    }
    if (dropDepth > 0 || !SANITIZE_ALLOWED_TAGS.has(tag)) continue
    if (isClose) {
      if (tag !== 'br') out += `</${tag}>`
      continue
    }
    if (tag === 'br') {
      out += '<br>'
      continue
    }
    if (tag === 'a') {
      const hrefMatch = /\bhref\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))/i.exec(m[2] ?? '')
      const href = (hrefMatch?.[1] ?? hrefMatch?.[2] ?? hrefMatch?.[3] ?? '').trim()
      if (/^(https?:|mailto:)/i.test(href)) {
        const safe = href.replace(/"/g, '&quot;')
        out += `<a href="${safe}" target="_blank" rel="noopener noreferrer">`
      } else {
        out += '<a>'
      }
      continue
    }
    out += `<${tag}>`
  }
  if (dropDepth === 0) out += html.slice(last)
  return out
}

// ---------------------------------------------------------------------------
// mock 公告仓单例（深挖三十轮，仿 §119 充值凭证仓范式）：行/附件体/
// nextId/ack/容量巡检时刻同仓——OMP 公告页写回后同端 OMS 首页/壳层
// 弹窗读同一仓，不再各页克隆种子互不可见。注意三端是三个独立 SPA，
// 模块单例跨不了端：OMP 新建公告在 OMS 仍不可见（mock 限制，real
// 口径不受影响）。ack 按账号存 ackedByAccount（子账号不互相代偿，
// 同后端账号维度落痕）。reset 供测试隔离与演示重置（回种子态）。
// ---------------------------------------------------------------------------

export interface LocalAnnouncementStore {
  rows: AnnouncementRecord[]
  attachments: LocalAnnouncementAttachmentStore
  nextId: number
  /** 账号 → 本账号已确认公告 ID 集（主/子账号各自一份，互不代偿） */
  ackedByAccount: Map<string, Set<number>>
  /** 容量巡检上次告警时刻（24h 去重，离页再进不丢） */
  capacityLastAlertAtIso: string | null
}

export function createLocalAnnouncementStore(
  rows: AnnouncementRecord[] = MOCK_ANNOUNCEMENTS,
): LocalAnnouncementStore {
  const cloned = rows.map(cloneAnnouncementRecord)
  return {
    rows: cloned,
    attachments: createLocalAnnouncementAttachmentStore(cloned),
    nextId: Math.max(0, ...cloned.map((r) => r.id)) + 1,
    ackedByAccount: new Map(),
    capacityLastAlertAtIso: null,
  }
}

let sharedAnnouncementStore: LocalAnnouncementStore | null = null

export function sharedLocalAnnouncementStore(): LocalAnnouncementStore {
  sharedAnnouncementStore ??= createLocalAnnouncementStore()
  return sharedAnnouncementStore
}

export function resetSharedLocalAnnouncementStore(): void {
  sharedAnnouncementStore = null
}

/** 本账号已确认集（无则建空集入仓，后续 ack 写回同一集语义） */
export function announcementAckedIdsForAccount(
  store: LocalAnnouncementStore,
  account: string,
): Set<number> {
  let acked = store.ackedByAccount.get(account)
  if (!acked) {
    acked = new Set()
    store.ackedByAccount.set(account, acked)
  }
  return acked
}

// ---------------------------------------------------------------------------
// 附件卷租户容量水位（backend §114，契约 OMP v1.0.47，D0014 容量口径；
// 深挖二十六轮对齐 backend §148）：公告附件与充值凭证共用同一存储卷，
// 已用 = 两类 READY + QUARANTINED sizeBytes 合计（REMOVED 文件体已删、
// LEGACY_UNAVAILABLE 无文件体均不计）；阈值默认 2GiB、告警水位 80%
// （env 可调、数值待 Justin 定，mock 同默认）；等级 NORMAL / WARN
// （≥80%）/ EXCEEDED（≥100%，uploadBlocked 超限阻新上传）。巡检达
// 水位落审计告警、24h 同租户去重（mock 以 lastAlertAtIso 同语义）。
// ---------------------------------------------------------------------------

export type AttachmentCapacityLevel = 'NORMAL' | 'WARN' | 'EXCEEDED'

export const ATTACHMENT_CAPACITY_LEVEL_LABELS: Record<AttachmentCapacityLevel, string> = {
  NORMAL: '正常',
  WARN: '告警水位',
  EXCEEDED: '已超限',
}

export const ATTACHMENT_CAPACITY_LEVEL_TAG_TYPES: Record<
  AttachmentCapacityLevel,
  'success' | 'warning' | 'danger'
> = {
  NORMAL: 'success',
  WARN: 'warning',
  EXCEEDED: 'danger',
}

/** 租户容量阈值默认 2GiB（与后端 env 默认同值） */
export const ATTACHMENT_CAPACITY_DEFAULT_LIMIT_BYTES = 2 * 1024 * 1024 * 1024
/** 告警水位默认 80%（与后端 env 默认同值） */
export const ATTACHMENT_CAPACITY_DEFAULT_WARN_RATIO = 0.8

export interface AttachmentCapacityStatus {
  usedBytes: number
  /** 分项（mock 公告+凭证；real breakdownBytes 含工单，深挖四十轮） */
  announcementBytes?: number
  voucherBytes?: number
  /** 工单附件分项（深挖四十轮 real breakdownBytes；mock 无工单仓不估算） */
  ticketBytes?: number
  limitBytes: number
  warnBytes: number
  usageRatio: number
  level: AttachmentCapacityLevel
  uploadBlocked: boolean
}

export interface AttachmentCapacityPatrolResult {
  usedBytes: number
  limitBytes: number
  usageRatio: number
  level: AttachmentCapacityLevel
  alertRaised: boolean
}

export interface AttachmentCapacityOptions {
  limitBytes?: number
  warnRatio?: number
  /** 充值凭证已用字节（READY+QUARANTINED，backend §148 共池计量） */
  voucherBytes?: number
}

function capacityLimits(options: AttachmentCapacityOptions): { limit: number; warn: number } {
  const limit = Math.max(1, options.limitBytes ?? ATTACHMENT_CAPACITY_DEFAULT_LIMIT_BYTES)
  const ratio =
    options.warnRatio == null || options.warnRatio <= 0 || options.warnRatio >= 1
      ? ATTACHMENT_CAPACITY_DEFAULT_WARN_RATIO
      : options.warnRatio
  return { limit, warn: Math.ceil(limit * ratio) }
}

function capacityLevel(used: number, limit: number, warn: number): AttachmentCapacityLevel {
  if (used >= limit) return 'EXCEEDED'
  return used >= warn ? 'WARN' : 'NORMAL'
}

/** mock 水位：公告+凭证共池（backend §148），只计 READY+QUARANTINED，等级/阻上传同后端 */
export function attachmentCapacityLocal(
  rows: AnnouncementRecord[],
  options: AttachmentCapacityOptions = {},
): AttachmentCapacityStatus {
  const { limit, warn } = capacityLimits(options)
  let announcementBytes = 0
  for (const row of rows) {
    for (const att of row.attachments) {
      if (att.status === 'READY' || att.status === 'QUARANTINED') announcementBytes += att.sizeBytes
    }
  }
  const voucherBytes = Math.max(0, options.voucherBytes ?? 0)
  const used = announcementBytes + voucherBytes
  return {
    usedBytes: used,
    announcementBytes,
    voucherBytes,
    limitBytes: limit,
    warnBytes: warn,
    usageRatio: used / limit,
    level: capacityLevel(used, limit, warn),
    uploadBlocked: used >= limit,
  }
}

/**
 * mock 公告附件已用字节（深挖三十轮改读公告仓单例行现算）：供 OMS
 * 凭证上传容量共池守卫传入 announcementBytes。同端公告页增删附件
 * 后即时反映；跨 SPA 不可见为 mock 限制（见公告仓单例注释）。
 */
export function mockAnnouncementAttachmentBytes(): number {
  return attachmentCapacityLocal(sharedLocalAnnouncementStore().rows).announcementBytes ?? 0
}

/** mock 巡检：达水位落告警，24h 内已有告警去重不重复落（同后端 audit 去重） */
export function patrolAttachmentCapacityLocal(
  rows: AnnouncementRecord[],
  options: AttachmentCapacityOptions & { now?: Date; lastAlertAtIso?: string | null } = {},
): AttachmentCapacityPatrolResult {
  const status = attachmentCapacityLocal(rows, options)
  const nowMs = (options.now ?? new Date()).getTime()
  const lastMs = options.lastAlertAtIso ? Date.parse(options.lastAlertAtIso) : null
  const alertRaised =
    status.level !== 'NORMAL' && (lastMs == null || lastMs <= nowMs - 24 * 3600000)
  return {
    usedBytes: status.usedBytes,
    limitBytes: status.limitBytes,
    usageRatio: status.usageRatio,
    level: status.level,
    alertRaised,
  }
}

/** 容量字节呈现（B / KB / MB / GB，保留一位小数） */
export function formatCapacitySize(sizeBytes: number): string {
  if (sizeBytes < 1024) return `${sizeBytes} B`
  if (sizeBytes < 1024 * 1024) return `${(sizeBytes / 1024).toFixed(1)} KB`
  if (sizeBytes < 1024 * 1024 * 1024) return `${(sizeBytes / (1024 * 1024)).toFixed(1)} MB`
  return `${(sizeBytes / (1024 * 1024 * 1024)).toFixed(1)} GB`
}

/** 容量拒收识别（backend §148）：后端 VALIDATION_FAILED + 原文「附件卷租户容量已达上限」 */
export function isAttachmentCapacityExceededError(error: unknown): boolean {
  const message =
    error instanceof Error
      ? error.message
      : error !== null &&
          typeof error === 'object' &&
          typeof (error as { message?: unknown }).message === 'string'
        ? (error as { message: string }).message
        : ''
  return message.includes('附件卷租户容量已达上限')
}

/** 容量拒收出清提示：原文由 pageErrorText 保留，本提示只补共池口径与出清路径 */
export function attachmentCapacityErrorHint(error: unknown): string | null {
  if (!isAttachmentCapacityExceededError(error)) return null
  return '公告附件与充值凭证共池计量，容量已满：请联系运营扩容调阈值，或处置存量附件/凭证后重试'
}
