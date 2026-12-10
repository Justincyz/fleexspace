import { describe, expect, it, vi } from 'vitest'
import {
  ackOmsAnnouncement,
  announcementFromDto,
  announcementSavePayload,
  createApiClient,
  createOmpAnnouncement,
  discardOmpAnnouncement,
  listOmpAnnouncements,
  listOmsAnnouncementPopupPending,
  listOmsAnnouncements,
  omsAnnouncementFromDto,
  publishOmpAnnouncement,
  updateOmpAnnouncement,
  type AnnouncementDto,
  type FetchFn,
  type OmsAnnouncementDto,
} from '../api'
import {
  ackOmsAnnouncementLocal,
  createAnnouncementLocal,
  discardAnnouncementLocal,
  listOmpAnnouncementsLocal,
  listOmsAnnouncementPopupPendingLocal,
  listOmsAnnouncementsLocal,
  MOCK_ANNOUNCEMENTS,
  publishAnnouncementLocal,
  updateAnnouncementLocal,
  type AnnouncementRecord,
  type AnnouncementSaveInput,
} from '../announcements'

/**
 * 公告模块面单测（公告前端接线包 2026-12-10，契约 OMP v1.0.22 / OMS
 * v1.0.22，后端 AnnouncementService / backend §67）：
 * - real 九端点路径/参数/载荷逐字（OMP 搜索/详情/新建/编辑/发布/废弃、
 *   OMS 公告区/待确认集/确认回写 account 下发）；
 * - DTO → 页面记录映射（状态/受众收口、展示字段子集）；
 * - mock 本地规则与后端逐条同源——保存校验（名称/正文 BV、指定客户
 *   空集、附件个数/文件名/扩展名/大小四拦）、状态机全腿（草稿编辑、
 *   已发布编辑 409 原文、发布落时刻、重复发布、废弃终态双拦、无删除面）、
 *   列表筛选与时间窗拦截、OMS 受众定界与弹窗确认（幂等/不可见 404）。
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
  attachments: [{ fileName: '说明.pdf', extension: 'pdf', sizeBytes: 1024 }],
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
  attachments: [{ fileName: '说明.pdf', extension: 'pdf', sizeBytes: 1024 }],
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

  it('OMP 新建：POST 载荷逐字（受众/目标集/附件元数据）', async () => {
    const { client, fetchFn } = stubClient([jsonResponse(ok(ANNOUNCEMENT_DTO))])
    const payload = announcementSavePayload({
      title: '系统维护通知',
      contentHtml: '<p>周日凌晨维护</p>',
      audience: 'SPECIFIC',
      targetCustomerIds: [3, 1],
      permanent: true,
      attachments: [{ fileName: '说明.pdf', extension: 'pdf', sizeBytes: 1024 }],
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
      attachments: [{ fileName: '说明.pdf', extension: 'pdf', sizeBytes: 1024 }],
    })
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
      attachments: [],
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

  it('DTO 映射：OMP 全字段收口、OMS 只出展示字段', () => {
    const record = announcementFromDto(ANNOUNCEMENT_DTO)
    expect(record.status).toBe('PUBLISHED')
    expect(record.audience).toBe('SPECIFIC')
    expect(record.targetCustomerIds).toEqual([3, 1])
    expect(record.publishedAtIso).toBe('2026-12-09T02:00:00Z')
    const oms = omsAnnouncementFromDto(OMS_DTO)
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
    attachments: [],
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

  it('附件四拦：个数/文件名/扩展名/大小原文', () => {
    const rows = freshRows()
    const ctx = { nextId: 9, nowIso: NOW, operator: 'omp-operator' }
    const tooMany = createAnnouncementLocal(
      rows,
      baseInput({
        attachments: Array.from({ length: 11 }, (_, i) => ({
          fileName: `f${i}.pdf`,
          extension: 'pdf',
          sizeBytes: 1,
        })),
      }),
      ctx,
    )
    expect(tooMany.message).toBe('附件最多 10 个，当前: 11')
    const noName = createAnnouncementLocal(
      rows,
      baseInput({ attachments: [{ fileName: ' ', extension: 'pdf', sizeBytes: 1 }] }),
      ctx,
    )
    expect(noName.message).toBe('附件文件名不能为空')
    const badExt = createAnnouncementLocal(
      rows,
      baseInput({ attachments: [{ fileName: 'a.exe', extension: 'exe', sizeBytes: 1 }] }),
      ctx,
    )
    expect(badExt.message).toBe('附件扩展名不支持: exe')
    const tooBig = createAnnouncementLocal(
      rows,
      baseInput({
        attachments: [{ fileName: 'a.pdf', extension: 'pdf', sizeBytes: 10 * 1024 * 1024 + 1 }],
      }),
      ctx,
    )
    expect(tooBig.message).toBe('附件大小超过上限 10MB: a.pdf')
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
    const published = publishAnnouncementLocal(rows, 4, { nowIso: NOW })
    expect(published.value?.saved.status).toBe('PUBLISHED')
    expect(published.value?.saved.publishedAtIso).toBe(NOW)
    rows = published.value!.rows
    const editPublished = updateAnnouncementLocal(rows, 4, baseInput(), { nowIso: NOW })
    expect(editPublished).toMatchObject({
      ok: false,
      code: 'ILLEGAL_STATE_TRANSITION',
      message: '已发布公告不可直接编辑，请废弃后新建: 4',
    })
    const republish = publishAnnouncementLocal(rows, 4, { nowIso: NOW })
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
