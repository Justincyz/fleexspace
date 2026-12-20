import { describe, expect, it, vi } from 'vitest'
import {
  ackOmsAnnouncement,
  announcementFromDto,
  announcementSavePayload,
  createApiClient,
  createOmpAnnouncement,
  discardOmpAnnouncement,
  downloadOmpAnnouncementAttachment,
  downloadOmsAnnouncementAttachment,
  listOmpAnnouncements,
  listOmsAnnouncementPopupPending,
  listOmsAnnouncements,
  omsAnnouncementFromDto,
  publishOmpAnnouncement,
  removeOmpAnnouncementAttachment,
  updateOmpAnnouncement,
  uploadOmpAnnouncementAttachment,
  type AnnouncementDto,
  type FetchFn,
  type OmsAnnouncementDto,
} from '../api'
import {
  ackOmsAnnouncementLocal,
  buildStoredZipBytes,
  createAnnouncementLocal,
  createLocalAnnouncementAttachmentStore,
  discardAnnouncementLocal,
  downloadOmpAnnouncementAttachmentLocal,
  downloadOmsAnnouncementAttachmentLocal,
  listOmpAnnouncementsLocal,
  listOmsAnnouncementPopupPendingLocal,
  listOmsAnnouncementsLocal,
  MOCK_ANNOUNCEMENTS,
  publishAnnouncementLocal,
  removeAnnouncementAttachmentLocal,
  updateAnnouncementLocal,
  uploadAnnouncementAttachmentLocal,
  validateAnnouncementAttachmentBytes,
  type AnnouncementRecord,
  type AnnouncementSaveInput,
} from '../announcements'

/**
 * 公告模块面单测（公告前端接线包 + D0014 附件前端面，契约 OMP/OMS
 * v1.0.26，后端 AnnouncementService / backend §67/§76）：
 * - real 端点路径/参数/载荷逐字（OMP 搜索/详情/新建/编辑/发布/废弃/
 *   附件上传/移除/追溯下载，OMS 公告区/待确认集/确认/附件下载）；
 * - 保存载荷不再携带附件元数据（双写退役）；DTO 附件全字段映射；
 * - mock 本地规则与后端逐条同源——保存校验、状态机、附件文件头/容器/
 *   数量/状态/下载字节、发布复检、OMS 受众定界与弹窗确认。
 */

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function ok<T>(data: T) {
  return { code: '0', message: 'ok', data }
}

const ANNOUNCEMENT_DTO: AnnouncementDto = {
  id: 42,
  title: '系统维护通知',
  contentHtml: '<p>周日凌晨维护</p>',
  pushSystem: 'OMS',
  audience: 'SPECIFIC',
  targetCustomerIds: [3, 1],
  permanent: true,
  attachments: [
    {
      id: 7,
      fileName: '说明.pdf',
      extension: 'pdf',
      contentType: 'application/pdf',
      sizeBytes: 1024,
      status: 'READY',
      scanStatus: 'NOT_SCANNED',
      downloadable: true,
    },
    {
      id: 8,
      fileName: '历史说明.pdf',
      extension: 'pdf',
      contentType: null,
      sizeBytes: 2048,
      status: 'LEGACY_UNAVAILABLE',
      scanStatus: 'NOT_SCANNED',
      downloadable: false,
    },
  ],
  status: 'PUBLISHED',
  publishedAt: '2026-12-09T02:00:00Z',
  createdBy: 'omp-operator',
  createdAt: '2026-12-08T02:00:00Z',
  updatedAt: '2026-12-09T02:00:00Z',
}

const OMS_DTO: OmsAnnouncementDto = {
  id: 42,
  title: '系统维护通知',
  contentHtml: '<p>周日凌晨维护</p>',
  permanent: true,
  attachments: [
    {
      id: 7,
      fileName: '说明.pdf',
      extension: 'pdf',
      contentType: 'application/pdf',
      sizeBytes: 1024,
      status: 'READY',
      downloadable: true,
    },
  ],
  publishedAt: '2026-12-09T02:00:00Z',
}

function stubClient(responses: Response[]) {
  const fetchFn = vi.fn<FetchFn>(async () => {
    const next = responses.shift()
    if (!next) throw new Error('未预置响应')
    return next
  })
  const client = createApiClient({ baseUrl: 'http://api.test', fetchFn })
  return { client, fetchFn }
}

function calledUrl(fetchFn: ReturnType<typeof vi.fn<FetchFn>>, index = 0): string {
  const call = fetchFn.mock.calls[index]
  if (!call) throw new Error('未发出请求')
  return String(call[0])
}

function calledInit(fetchFn: ReturnType<typeof vi.fn<FetchFn>>, index = 0): RequestInit {
  const call = fetchFn.mock.calls[index]
  if (!call) throw new Error('未发出请求')
  return (call[1] ?? {}) as RequestInit
}

describe('公告 real 端点', () => {
  it('OMP 搜索：状态/名称/创建时间窗参数逐字', async () => {
    const { client, fetchFn } = stubClient([jsonResponse(ok([ANNOUNCEMENT_DTO]))])
    const rows = await listOmpAnnouncements(client, {
      status: 'PUBLISHED',
      keyword: '维护',
      createdFrom: '2026-12-01T00:00:00.000Z',
      createdTo: '2026-12-10T00:00:00.000Z',
    })
    expect(rows).toHaveLength(1)
    expect(calledUrl(fetchFn)).toBe(
      'http://api.test/api/omp/announcements?status=PUBLISHED&keyword=%E7%BB%B4%E6%8A%A4&createdFrom=2026-12-01T00%3A00%3A00.000Z&createdTo=2026-12-10T00%3A00%3A00.000Z',
    )
  })

  it('OMP 新建：POST 载荷逐字且不携带附件元数据（双写退役）', async () => {
    const { client, fetchFn } = stubClient([jsonResponse(ok(ANNOUNCEMENT_DTO))])
    const payload = announcementSavePayload({
      title: '系统维护通知',
      contentHtml: '<p>周日凌晨维护</p>',
      audience: 'SPECIFIC',
      targetCustomerIds: [3, 1],
      permanent: true,
    })
    await createOmpAnnouncement(client, payload)
    expect(calledUrl(fetchFn)).toBe('http://api.test/api/omp/announcements')
    expect(calledInit(fetchFn).method).toBe('POST')
    expect(JSON.parse(String(calledInit(fetchFn).body))).toEqual({
      title: '系统维护通知',
      contentHtml: '<p>周日凌晨维护</p>',
      audience: 'SPECIFIC',
      targetCustomerIds: [3, 1],
      permanent: true,
    })
    expect(JSON.parse(String(calledInit(fetchFn).body))).not.toHaveProperty('attachments')
  })

  it('OMP 编辑/发布/废弃：PUT 与 POST 路径逐字', async () => {
    const { client, fetchFn } = stubClient([
      jsonResponse(ok(ANNOUNCEMENT_DTO)),
      jsonResponse(ok(ANNOUNCEMENT_DTO)),
      jsonResponse(ok(ANNOUNCEMENT_DTO)),
    ])
    await updateOmpAnnouncement(client, 42, {
      title: 't',
      contentHtml: 'c',
      audience: 'ALL',
      targetCustomerIds: [],
      permanent: false,
    })
    await publishOmpAnnouncement(client, 42)
    await discardOmpAnnouncement(client, 42)
    expect(calledUrl(fetchFn, 0)).toBe('http://api.test/api/omp/announcements/42')
    expect(calledInit(fetchFn, 0).method).toBe('PUT')
    expect(calledUrl(fetchFn, 1)).toBe('http://api.test/api/omp/announcements/42/publish')
    expect(calledInit(fetchFn, 1).method).toBe('POST')
    expect(calledUrl(fetchFn, 2)).toBe('http://api.test/api/omp/announcements/42/discard')
    expect(calledInit(fetchFn, 2).method).toBe('POST')
  })

  it('OMS 三面：公告区/待确认集/确认回写均带 account', async () => {
    const { client, fetchFn } = stubClient([
      jsonResponse(ok([OMS_DTO])),
      jsonResponse(ok([OMS_DTO])),
      jsonResponse(
        ok({ announcementId: 42, account: 'musetest', confirmedAt: '2026-12-10T02:00:00Z' }),
      ),
    ])
    await listOmsAnnouncements(client, 'musetest')
    await listOmsAnnouncementPopupPending(client, 'musetest')
    const ack = await ackOmsAnnouncement(client, 'musetest', 42)
    expect(calledUrl(fetchFn, 0)).toBe('http://api.test/api/oms/announcements?account=musetest')
    expect(calledUrl(fetchFn, 1)).toBe(
      'http://api.test/api/oms/announcements/popup-pending?account=musetest',
    )
    expect(calledUrl(fetchFn, 2)).toBe(
      'http://api.test/api/oms/announcements/42/ack?account=musetest',
    )
    expect(calledInit(fetchFn, 2).method).toBe('POST')
    expect(ack.confirmedAt).toBe('2026-12-10T02:00:00Z')
  })

  it('附件端点：multipart 上传/移除/OMP 与 OMS blob 下载逐字', async () => {
    const attachmentDto = ANNOUNCEMENT_DTO.attachments[0]
    const { client, fetchFn } = stubClient([
      jsonResponse(ok(attachmentDto)),
      jsonResponse(ok({ ...attachmentDto, status: 'REMOVED', downloadable: false })),
      new Response('%PDF-1.4\nbody', {
        status: 200,
        headers: {
          'Content-Type': 'application/pdf',
          'Content-Disposition': "attachment; filename*=UTF-8''%E8%AF%B4%E6%98%8E.pdf",
        },
      }),
      new Response('xlsx-bytes', {
        status: 200,
        headers: {
          'Content-Type': 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
          'Content-Disposition': 'attachment; filename="price.xlsx"',
        },
      }),
    ])
    const progress: number[] = []
    const file = new File(['%PDF-1.4\nbody'], '说明.pdf', { type: 'application/pdf' })
    const uploaded = await uploadOmpAnnouncementAttachment(client, 42, file, (p) =>
      progress.push(p.percent),
    )
    expect(uploaded).toEqual(attachmentDto)
    expect(calledUrl(fetchFn, 0)).toBe('http://api.test/api/omp/announcements/42/attachments')
    expect(calledInit(fetchFn, 0).method).toBe('POST')
    const formData = calledInit(fetchFn, 0).body as FormData
    expect(formData.get('file')).toBeInstanceOf(File)
    expect((formData.get('file') as File).name).toBe('说明.pdf')
    expect(calledInit(fetchFn, 0).headers).not.toHaveProperty('Content-Type')
    expect(progress).toEqual([0, 100])

    const removed = await removeOmpAnnouncementAttachment(client, 42, 7)
    expect(removed.status).toBe('REMOVED')
    expect(calledUrl(fetchFn, 1)).toBe('http://api.test/api/omp/announcements/42/attachments/7')
    expect(calledInit(fetchFn, 1).method).toBe('DELETE')

    const ompDownload = await downloadOmpAnnouncementAttachment(client, 42, 7)
    expect(calledUrl(fetchFn, 2)).toBe(
      'http://api.test/api/omp/announcements/42/attachments/7/download',
    )
    expect(ompDownload.fileName).toBe('说明.pdf')
    expect(ompDownload.contentType).toBe('application/pdf')
    expect(await ompDownload.blob.text()).toContain('%PDF-1.4')

    const omsDownload = await downloadOmsAnnouncementAttachment(client, 'musetest', 42, 7)
    expect(calledUrl(fetchFn, 3)).toBe(
      'http://api.test/api/oms/announcements/42/attachments/7/download?account=musetest',
    )
    expect(omsDownload.fileName).toBe('price.xlsx')
    expect(await omsDownload.blob.text()).toBe('xlsx-bytes')
  })

  it('DTO 映射：OMP 全字段收口、OMS 只出展示字段', () => {
    const record = announcementFromDto(ANNOUNCEMENT_DTO)
    expect(record.status).toBe('PUBLISHED')
    expect(record.audience).toBe('SPECIFIC')
    expect(record.targetCustomerIds).toEqual([3, 1])
    expect(record.publishedAtIso).toBe('2026-12-09T02:00:00Z')
    expect(record.attachments[0]).toMatchObject({
      id: 7,
      contentType: 'application/pdf',
      status: 'READY',
      scanStatus: 'NOT_SCANNED',
      downloadable: true,
    })
    expect(record.attachments[1]).toMatchObject({
      status: 'LEGACY_UNAVAILABLE',
      downloadable: false,
    })
    const oms = omsAnnouncementFromDto(OMS_DTO)
    expect(oms.attachments[0]).toMatchObject({ id: 7, scanStatus: null, downloadable: true })
    expect(Object.keys(oms).sort()).toEqual([
      'attachments',
      'contentHtml',
      'id',
      'permanent',
      'publishedAtIso',
      'title',
    ])
  })
})

// ---------------------------------------------------------------------------
// 本地规则（mock 与后端同源）
// ---------------------------------------------------------------------------

const NOW = '2026-12-10T06:00:00.000Z'

function baseInput(patch: Partial<AnnouncementSaveInput> = {}): AnnouncementSaveInput {
  return {
    title: '新公告',
    contentHtml: '<p>正文</p>',
    audience: 'ALL',
    targetCustomerIds: [],
    permanent: false,
    ...patch,
  }
}

function freshRows(): AnnouncementRecord[] {
  return MOCK_ANNOUNCEMENTS.map((r) => ({
    ...r,
    attachments: r.attachments.map((a) => ({ ...a })),
  }))
}

describe('公告本地规则 · 保存校验', () => {
  it('名称/正文为空回 BV 原文（名称先行）', () => {
    const rows = freshRows()
    const noTitle = createAnnouncementLocal(rows, baseInput({ title: ' ' }), {
      nextId: 9,
      nowIso: NOW,
      operator: 'omp-operator',
    })
    expect(noTitle).toMatchObject({
      ok: false,
      code: 'VALIDATION_FAILED',
      message: '公告名称不能为空',
    })
    const noBody = createAnnouncementLocal(rows, baseInput({ contentHtml: '' }), {
      nextId: 9,
      nowIso: NOW,
      operator: 'omp-operator',
    })
    expect(noBody.message).toBe('公告正文不能为空')
  })

  it('指定客户空集回 400 原文；ALL 时目标集恒清空', () => {
    const rows = freshRows()
    const empty = createAnnouncementLocal(rows, baseInput({ audience: 'SPECIFIC' }), {
      nextId: 9,
      nowIso: NOW,
      operator: 'omp-operator',
    })
    expect(empty).toMatchObject({ ok: false, message: '指定客户时目标客户集不能为空' })
    const all = createAnnouncementLocal(rows, baseInput({ targetCustomerIds: [1, 2] }), {
      nextId: 9,
      nowIso: NOW,
      operator: 'omp-operator',
    })
    expect(all.ok).toBe(true)
    expect(all.value?.saved.targetCustomerIds).toEqual([])
    expect(all.value?.saved.status).toBe('DRAFT')
    expect(all.value?.saved.pushSystem).toBe('OMS')
  })

  it('保存不带附件：新建附件为空，编辑草稿保留既有附件子资源', () => {
    const rows = freshRows()
    const created = createAnnouncementLocal(rows, baseInput(), {
      nextId: 9,
      nowIso: NOW,
      operator: 'omp-operator',
    })
    expect(created.value?.saved.attachments).toEqual([])
    const edited = updateAnnouncementLocal(rows, 4, baseInput({ title: '改标题' }), {
      nowIso: NOW,
    })
    expect(edited.value?.saved.attachments.map((att) => att.id)).toEqual([401, 402])
  })
})

describe('公告本地附件引擎', () => {
  function uploadFile(name: string, bytes: Uint8Array) {
    return {
      name,
      size: bytes.length,
      arrayBuffer: async () => bytes.slice().buffer,
    }
  }

  it('草稿上传/进度/下载字节/移除；已发布不可增删', async () => {
    let rows = freshRows()
    const store = createLocalAnnouncementAttachmentStore(rows)
    const progress: number[] = []
    const pdf = new TextEncoder().encode('%PDF-1.4\nhello attachment\n%%EOF')
    const uploaded = await uploadAnnouncementAttachmentLocal(
      rows,
      store,
      4,
      uploadFile('说明.pdf', pdf),
      (p) => progress.push(p.percent),
    )
    expect(uploaded.ok).toBe(true)
    expect(uploaded.value?.attachment).toMatchObject({
      fileName: '说明.pdf',
      extension: 'pdf',
      contentType: 'application/pdf',
      sizeBytes: pdf.length,
      status: 'READY',
      scanStatus: 'NOT_SCANNED',
      downloadable: true,
    })
    expect(progress).toEqual([0, 100])
    rows = uploaded.value!.rows
    const attachmentId = uploaded.value!.attachment.id
    const downloaded = downloadOmpAnnouncementAttachmentLocal(rows, store, 4, attachmentId)
    expect(downloaded.ok).toBe(true)
    expect(await downloaded.value!.blob.text()).toContain('hello attachment')

    const removed = removeAnnouncementAttachmentLocal(rows, store, 4, attachmentId)
    expect(removed.value?.attachment.status).toBe('REMOVED')
    rows = removed.value!.rows
    expect(rows.find((row) => row.id === 4)?.attachments.map((att) => att.id)).toEqual([401, 402])
    expect(downloadOmpAnnouncementAttachmentLocal(rows, store, 4, attachmentId)).toMatchObject({
      ok: false,
      code: 'NOT_FOUND',
    })

    const publishedUpload = await uploadAnnouncementAttachmentLocal(
      rows,
      store,
      1,
      uploadFile('说明.pdf', pdf),
    )
    expect(publishedUpload).toMatchObject({
      ok: false,
      code: 'ILLEGAL_STATE_TRANSITION',
      message: '只有草稿公告可上传附件，当前: PUBLISHED',
    })
    expect(removeAnnouncementAttachmentLocal(rows, store, 1, 101).message).toBe(
      '只有草稿公告可移除附件，当前: PUBLISHED',
    )
  })

  it('内容校验：扩展名/双扩展名/改名伪装/空文件/OOXML/加密 zip/超限', async () => {
    const rows = freshRows()
    const store = createLocalAnnouncementAttachmentStore(rows)
    const pdf = new TextEncoder().encode('%PDF-1.4\nbody')
    expect(
      (await uploadAnnouncementAttachmentLocal(rows, store, 4, uploadFile('工具.exe', pdf)))
        .message,
    ).toBe('附件扩展名不支持: exe')
    expect(
      (await uploadAnnouncementAttachmentLocal(rows, store, 4, uploadFile('a.exe.pdf', pdf)))
        .message,
    ).toBe('附件文件名疑似双扩展名伪装: a.exe.pdf')
    expect(
      (
        await uploadAnnouncementAttachmentLocal(
          rows,
          store,
          4,
          uploadFile('说明.pdf', new TextEncoder().encode('not pdf')),
        )
      ).message,
    ).toBe('附件内容与扩展名不一致（疑似改名伪装）: pdf')
    expect(
      (
        await uploadAnnouncementAttachmentLocal(
          rows,
          store,
          4,
          uploadFile('说明.pdf', new Uint8Array()),
        )
      ).message,
    ).toBe('附件文件为空')

    const plainZip = buildStoredZipBytes([{ name: 'readme.txt', content: 'hello' }])
    expect(
      (await uploadAnnouncementAttachmentLocal(rows, store, 4, uploadFile('价目表.xlsx', plainZip)))
        .message,
    ).toBe('附件内容与扩展名不一致（非 Office Open XML 容器）: xlsx')
    const xlsx = buildStoredZipBytes([
      { name: '[Content_Types].xml', content: '<Types/>' },
      { name: 'xl/workbook.xml', content: '<workbook/>' },
    ])
    const uploadedXlsx = await uploadAnnouncementAttachmentLocal(
      rows,
      store,
      4,
      uploadFile('价目表.xlsx', xlsx),
    )
    expect(uploadedXlsx.ok).toBe(true)
    expect(uploadedXlsx.value?.attachment.contentType).toContain('spreadsheetml.sheet')

    const encryptedZip = plainZip.slice()
    const central = encryptedZip.findIndex(
      (byte, index) =>
        byte === 0x50 &&
        encryptedZip[index + 1] === 0x4b &&
        encryptedZip[index + 2] === 0x01 &&
        encryptedZip[index + 3] === 0x02,
    )
    encryptedZip[central + 8] = 1
    expect(
      (
        await uploadAnnouncementAttachmentLocal(
          rows,
          store,
          4,
          uploadFile('附件.zip', encryptedZip),
        )
      ).message,
    ).toBe('加密压缩包无法完整扫描，首发不支持: zip')

    const tooBig = validateAnnouncementAttachmentBytes(
      { fileName: 'a.pdf', extension: 'pdf' },
      new Uint8Array(10 * 1024 * 1024 + 1),
    )
    expect(tooBig.message).toBe('附件大小超过上限 10MB: a.pdf')
  })

  it('数量上限与发布复检：隔离/缺体拦截，存量行不阻塞', async () => {
    const rows = freshRows()
    const store = createLocalAnnouncementAttachmentStore(rows)
    const draft = rows.find((row) => row.id === 4)!
    draft.attachments = Array.from({ length: 10 }, (_, index) => ({
      id: 1000 + index,
      fileName: `f${index}.pdf`,
      extension: 'pdf',
      contentType: 'application/pdf',
      sizeBytes: 10,
      status: 'READY' as const,
      scanStatus: 'NOT_SCANNED' as const,
      downloadable: true,
    }))
    const pdf = new TextEncoder().encode('%PDF-1.4\nbody')
    expect(
      (await uploadAnnouncementAttachmentLocal(rows, store, 4, uploadFile('x.pdf', pdf))).message,
    ).toBe('附件最多 10 个')

    const legacyOnly = freshRows()
    legacyOnly.find((row) => row.id === 4)!.attachments = legacyOnly
      .find((row) => row.id === 4)!
      .attachments.filter((att) => att.status === 'LEGACY_UNAVAILABLE')
    expect(
      publishAnnouncementLocal(legacyOnly, 4, {
        nowIso: NOW,
        attachmentBodies: store.bodies,
      }).ok,
    ).toBe(true)

    const missingBody = freshRows()
    expect(
      publishAnnouncementLocal(missingBody, 4, {
        nowIso: NOW,
        attachmentBodies: new Map(),
      }).message,
    ).toBe('附件文件体缺失，不可发布: 旺季时效说明.pdf')

    const quarantined = freshRows()
    quarantined.find((row) => row.id === 4)!.attachments[0] = {
      ...quarantined.find((row) => row.id === 4)!.attachments[0],
      status: 'QUARANTINED',
      scanStatus: 'INFECTED',
      downloadable: false,
    }
    expect(
      publishAnnouncementLocal(quarantined, 4, {
        nowIso: NOW,
        attachmentBodies: store.bodies,
      }).message,
    ).toBe('附件扫描未通过，不可发布: 旺季时效说明.pdf')
  })

  it('OMS 下载复检：可见 READY 可下，存量/受众外/废弃统一 404，OMP 可追溯', async () => {
    let rows = freshRows()
    const store = createLocalAnnouncementAttachmentStore(rows)
    const visible = downloadOmsAnnouncementAttachmentLocal(rows, store, 3, 1, 101)
    expect(visible.ok).toBe(true)
    expect(await visible.value!.blob.text()).toContain('%PDF-1.4')
    expect(downloadOmsAnnouncementAttachmentLocal(rows, store, 3, 1, 102)).toMatchObject({
      ok: false,
      code: 'NOT_FOUND',
      message: '附件不存在: 102',
    })
    expect(downloadOmsAnnouncementAttachmentLocal(rows, store, 1, 3, 301).message).toBe(
      '公告不存在: 3',
    )
    const discarded = discardAnnouncementLocal(rows, 1, { nowIso: NOW })
    rows = discarded.value!.rows
    expect(downloadOmsAnnouncementAttachmentLocal(rows, store, 1, 1, 101).message).toBe(
      '公告不存在: 1',
    )
    expect(downloadOmpAnnouncementAttachmentLocal(rows, store, 1, 101).ok).toBe(true)
  })
})

describe('公告本地规则 · 状态机', () => {
  it('全腿：草稿编辑 → 发布落时刻 → 已发布编辑 409 → 废弃 → 终态双拦', () => {
    let rows = freshRows()
    const edited = updateAnnouncementLocal(rows, 4, baseInput({ title: '旺季提示（改）' }), {
      nowIso: NOW,
    })
    expect(edited.ok).toBe(true)
    rows = edited.value!.rows
    const published = publishAnnouncementLocal(rows, 4, {
      nowIso: NOW,
      attachmentBodies: createLocalAnnouncementAttachmentStore(rows).bodies,
    })
    expect(published.value?.saved.status).toBe('PUBLISHED')
    expect(published.value?.saved.publishedAtIso).toBe(NOW)
    rows = published.value!.rows
    const editPublished = updateAnnouncementLocal(rows, 4, baseInput(), { nowIso: NOW })
    expect(editPublished).toMatchObject({
      ok: false,
      code: 'ILLEGAL_STATE_TRANSITION',
      message: '已发布公告不可直接编辑，请废弃后新建: 4',
    })
    const republish = publishAnnouncementLocal(rows, 4, {
      nowIso: NOW,
      attachmentBodies: createLocalAnnouncementAttachmentStore(rows).bodies,
    })
    expect(republish.message).toBe('只有草稿公告可发布，当前: PUBLISHED')
    const discarded = discardAnnouncementLocal(rows, 4, { nowIso: NOW })
    expect(discarded.value?.saved.status).toBe('DISCARDED')
    rows = discarded.value!.rows
    expect(discardAnnouncementLocal(rows, 4, { nowIso: NOW }).message).toBe(
      '已废弃公告为终态，不可重复废弃: 4',
    )
    expect(updateAnnouncementLocal(rows, 4, baseInput(), { nowIso: NOW }).message).toBe(
      '已废弃公告为终态，不可编辑: 4',
    )
  })

  it('列表筛选：状态/名称/时间窗双闭 + 时间窗非法拦截原文', () => {
    const rows = freshRows()
    const published = listOmpAnnouncementsLocal(rows, { status: 'PUBLISHED' })
    expect(published.value?.map((r) => r.id)).toEqual([3, 2, 1])
    const byKeyword = listOmpAnnouncementsLocal(rows, { keyword: '入库' })
    expect(byKeyword.value?.map((r) => r.id)).toEqual([2])
    const windowed = listOmpAnnouncementsLocal(rows, {
      createdFromIso: '2026-12-09T00:00:00.000Z',
      createdToIso: '2026-12-09T23:59:59.000Z',
    })
    expect(windowed.value?.map((r) => r.id)).toEqual([3, 2])
    const badWindow = listOmpAnnouncementsLocal(rows, {
      createdFromIso: '2026-12-10T00:00:00.000Z',
      createdToIso: '2026-12-09T00:00:00.000Z',
    })
    expect(badWindow).toMatchObject({ ok: false, message: '创建时间窗非法：from 不得晚于 to' })
  })
})

describe('公告本地规则 · OMS 展示与确认', () => {
  it('受众定界：客户 1 见全员 + 定向己方，不见定向他方/草稿/已废弃', () => {
    const rows = freshRows()
    expect(listOmsAnnouncementsLocal(rows, 1).map((r) => r.id)).toEqual([2, 1])
    expect(listOmsAnnouncementsLocal(rows, 2).map((r) => r.id)).toEqual([3, 1])
    expect(listOmsAnnouncementsLocal(rows, 3).map((r) => r.id)).toEqual([1])
  })

  it('弹窗待确认集与确认回写：确认后移出、幂等、不可见 404 不泄露', () => {
    const rows = freshRows()
    const pending0 = listOmsAnnouncementPopupPendingLocal(rows, 1, new Set())
    expect(pending0.map((r) => r.id)).toEqual([2, 1])
    const acked = ackOmsAnnouncementLocal(rows, 1, new Set(), 2)
    expect(acked.ok).toBe(true)
    const pending1 = listOmsAnnouncementPopupPendingLocal(rows, 1, acked.value!.ackedIds)
    expect(pending1.map((r) => r.id)).toEqual([1])
    // 幂等：重复确认已确认集不变
    const ackedAgain = ackOmsAnnouncementLocal(rows, 1, acked.value!.ackedIds, 2)
    expect(ackedAgain.ok).toBe(true)
    expect(ackedAgain.value!.ackedIds).toEqual(acked.value!.ackedIds)
    // 定向他方公告（id=3 对客户 1 不可见）确认回 404 同文，不泄露存在性
    const invisible = ackOmsAnnouncementLocal(rows, 1, new Set(), 3)
    expect(invisible).toMatchObject({ ok: false, code: 'NOT_FOUND', message: '公告不存在: 3' })
    // 确认后公告区仍在（ack 只去弹窗、不动公告区）
    expect(listOmsAnnouncementsLocal(rows, 1).map((r) => r.id)).toEqual([2, 1])
  })
})

describe('D-89-01 附件追加按 id 去重', () => {
  it('并发上传两路回同一 attachment 只呈现一行，不同 id 正常追加', async () => {
    const { appendAnnouncementAttachment } = await import('../announcements')
    const att = {
      id: 901, fileName: 'a.pdf', extension: 'pdf', contentType: 'application/pdf',
      sizeBytes: 10, status: 'READY' as const, scanStatus: 'PASSED' as const, downloadable: true,
    }
    const once = appendAnnouncementAttachment([], att)
    const twice = appendAnnouncementAttachment(once, { ...att })
    expect(twice).toHaveLength(1)
    expect(appendAnnouncementAttachment(twice, { ...att, id: 902 })).toHaveLength(2)
  })
})
