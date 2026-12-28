import { describe, expect, it, vi } from 'vitest'
import {
  createApiClient,
  createMockTicket,
  downloadOmpTicketAttachment,
  downloadOmsTicketAttachment,
  downloadWmsTicketAttachment,
  listMockTicketAttachments,
  listOmpTicketAttachments,
  listOmsTicketAttachments,
  listWmsTicketAttachments,
  MOCK_TICKET_ATTACHMENTS,
  rateMockTicket,
  rateOmsTicket,
  transitionMockTicket,
  uploadMockTicketAttachment,
  uploadOmpTicketAttachment,
  uploadOmsTicketAttachment,
  uploadWmsTicketAttachment,
  workTicketAttachmentFromDto,
  workTicketAttachmentStatusLabel,
  type FetchFn,
} from '../index'

/**
 * 深挖三十七轮前端：工单附件三端面（契约 OMP v1.0.62/OMS v1.0.43/
 * WMS v1.0.34，backend §157）+ OMS 满意度一次评价。仅 READY 可下载、
 * QUARANTINED 明示不可下（DTO 误报 true 也不放行）、终态禁上传、
 * 越界 404 原文透传；mock 本地集同语义。
 */

function okResponse(data: unknown): Response {
  return new Response(JSON.stringify({ code: '0', message: 'ok', data }), {
    status: 200,
    headers: { 'Content-Type': 'application/json' },
  })
}

const ATT_DTO = {
  id: 71,
  ticketId: 9001,
  fileName: 'photo.png',
  extension: 'png',
  contentType: 'image/png',
  sizeBytes: 1234,
  status: 'READY',
  scanStatus: 'PASSED',
  downloadable: true,
  uploadedBy: 'devcust',
  uploadedEnd: 'OMS',
}

function recordingClient(handler: (url: string, init?: RequestInit) => Response) {
  const calls: Array<{ url: string; method: string }> = []
  const fetchFn: FetchFn = vi.fn(async (input: string, init?: RequestInit) => {
    calls.push({ url: String(input), method: init?.method ?? 'GET' })
    return handler(String(input), init)
  }) as unknown as FetchFn
  return {
    client: createApiClient({ baseUrl: 'http://api.test', tenantId: '7', fetchFn }),
    calls,
  }
}

describe('工单附件 DTO 映射', () => {
  it('READY 可下载；QUARANTINED 即使 downloadable=true 也不放行且明示隔离', () => {
    expect(workTicketAttachmentFromDto(ATT_DTO).downloadable).toBe(true)
    const quarantined = workTicketAttachmentFromDto({
      ...ATT_DTO,
      status: 'QUARANTINED',
      scanStatus: 'INFECTED',
      downloadable: true,
    })
    expect(quarantined.downloadable).toBe(false)
    expect(workTicketAttachmentStatusLabel('QUARANTINED')).toContain('不可下载')
    expect(workTicketAttachmentStatusLabel('READY')).toBe('可下载')
  })
})

describe('工单附件三端 real 路径', () => {
  it('OMS 上传/清单/下载带 account；评分 POST 一次定版', async () => {
    const { client, calls } = recordingClient((url, init) => {
      if (url.includes('/download')) {
        return new Response('bytes', {
          status: 200,
          headers: { 'Content-Disposition': "attachment; filename*=UTF-8''photo.png" },
        })
      }
      if (url.includes('/rating')) return okResponse({ id: 9001, satisfactionScore: 5 })
      return okResponse(init?.method === 'GET' && url.includes('/attachments?') ? [ATT_DTO] : ATT_DTO)
    })
    const file = new File(['0123456789'], 'photo.png', { type: 'image/png' })
    const uploaded = await uploadOmsTicketAttachment(client, 'devcust', 9001, file as never)
    expect(uploaded.downloadable).toBe(true)
    const rows = await listOmsTicketAttachments(client, 'devcust', 9001)
    expect(rows).toHaveLength(1)
    const download = await downloadOmsTicketAttachment(client, 'devcust', 9001, 71)
    expect(download.fileName).toBe('photo.png')
    const rated = await rateOmsTicket(client, 'devcust', 9001, 5, '处理很快')
    expect(rated.satisfactionScore).toBe(5)
    expect(calls.map((c) => `${c.method} ${c.url}`)).toEqual([
      'POST http://api.test/api/oms/tickets/9001/attachments?account=devcust',
      'GET http://api.test/api/oms/tickets/9001/attachments?account=devcust',
      'GET http://api.test/api/oms/tickets/9001/attachments/71/download?account=devcust',
      'POST http://api.test/api/oms/tickets/9001/rating?account=devcust',
    ])
  })

  it('OMP/WMS 上传/清单/下载路径（WMS 带 warehouseId，他仓 404 透传）', async () => {
    const { client, calls } = recordingClient((url, init) =>
      okResponse(init?.method === 'GET' ? [ATT_DTO] : ATT_DTO),
    )
    const file = new File(['0123456789'], 'a.pdf', { type: 'application/pdf' })
    await uploadOmpTicketAttachment(client, 9001, file as never)
    await listOmpTicketAttachments(client, 9001)
    await uploadWmsTicketAttachment(client, 3, 9001, file as never)
    await listWmsTicketAttachments(client, 3, 9001)
    expect(calls.map((c) => c.url)).toEqual([
      'http://api.test/api/omp/tickets/9001/attachments',
      'http://api.test/api/omp/tickets/9001/attachments',
      'http://api.test/api/wms/tickets/9001/attachments?warehouseId=3',
      'http://api.test/api/wms/tickets/9001/attachments?warehouseId=3',
    ])

    const notFound = recordingClient(
      () =>
        new Response(JSON.stringify({ code: 'NOT_FOUND', message: '工单不存在' }), {
          status: 404,
          headers: { 'Content-Type': 'application/json' },
        }),
    )
    await expect(downloadOmpTicketAttachment(notFound.client, 9001, 71)).rejects.toThrow()
    await expect(downloadWmsTicketAttachment(notFound.client, 3, 9001, 71)).rejects.toThrow()
  })
})

describe('工单附件/满意度 mock 同语义', () => {
  it('非终态可上传落清单；终态禁上传；超 10MB 拒绝', () => {
    const ticket = createMockTicket(
      { title: '三十七轮附件 mock', category: 'GENERAL', priority: 'NORMAL' },
      { customerCode: '5PAE001', warehouseCode: null, source: 'OMS' },
    )
    const att = uploadMockTicketAttachment(
      ticket.id,
      { name: 'evidence.png', size: 100, type: 'image/png' },
      'OMS',
      'devcust',
    )
    expect(att.status).toBe('READY')
    expect(listMockTicketAttachments(ticket.id)).toHaveLength(1)
    expect(() =>
      uploadMockTicketAttachment(
        ticket.id,
        { name: 'big.zip', size: 10 * 1024 * 1024 + 1 },
        'OMS',
        'devcust',
      ),
    ).toThrow('10MB')
    transitionMockTicket(ticket.id, 'CANCELLED')
    expect(() =>
      uploadMockTicketAttachment(ticket.id, { name: 'x.png', size: 1 }, 'OMS', 'devcust'),
    ).toThrow('终态')
    // 清理本例附件，避免污染其他用例的全局集断言
    const idx = MOCK_TICKET_ATTACHMENTS.findIndex((a) => a.id === att.id)
    MOCK_TICKET_ATTACHMENTS.splice(idx, 1)
  })

  it('满意度：未解决拒绝、解决后一次定版、重复评价拒绝、分数越界拒绝', () => {
    const ticket = createMockTicket(
      { title: '三十七轮评分 mock', category: 'GENERAL', priority: 'NORMAL' },
      { customerCode: '5PAE001', warehouseCode: null, source: 'OMS' },
    )
    expect(() => rateMockTicket(ticket.id, 'devcust', 5)).toThrow('尚未解决')
    transitionMockTicket(ticket.id, 'IN_PROGRESS')
    transitionMockTicket(ticket.id, 'RESOLVED', '已处理')
    expect(() => rateMockTicket(ticket.id, 'devcust', 6)).toThrow('1~5')
    const rated = rateMockTicket(ticket.id, 'devcust', 4, '不错')
    expect(rated.satisfactionScore).toBe(4)
    expect(rated.satisfactionComment).toBe('不错')
    expect(() => rateMockTicket(ticket.id, 'devcust', 5)).toThrow('定版')
  })
})
