import { describe, expect, it } from 'vitest'
import {
  getOmpAttachmentCapacity,
  patrolOmpAttachmentCapacity,
  type ApiClient,
  type AttachmentCapacityDto,
} from '../api'
import {
  attachmentCapacityLocal,
  formatCapacitySize,
  patrolAttachmentCapacityLocal,
  type AnnouncementRecord,
} from '../announcements'

/**
 * 附件卷租户容量水位（backend §114，契约 OMP v1.0.47，D0014）：
 * 已用 = READY + QUARANTINED 合计（REMOVED/LEGACY 不计）；阈值默认
 * 2GiB、告警水位 80%；等级 NORMAL/WARN/EXCEEDED，超限 uploadBlocked；
 * 巡检达水位落告警且 24h 去重（mock 同语义）。
 */

function rowWith(attachments: AnnouncementRecord['attachments']): AnnouncementRecord {
  return {
    id: 1,
    title: '容量测试',
    contentHtml: '<p>x</p>',
    pushSystem: 'OMS',
    audience: 'ALL',
    targetCustomerIds: [],
    permanent: false,
    attachments,
    status: 'DRAFT',
    publishedAtIso: null,
    createdBy: 'tester',
    createdAtIso: '2026-12-18T00:00:00Z',
    updatedAtIso: '2026-12-18T00:00:00Z',
  }
}

function att(
  id: number,
  sizeBytes: number,
  status: AnnouncementRecord['attachments'][number]['status'],
) {
  return {
    id,
    fileName: `f${id}.pdf`,
    extension: 'pdf',
    contentType: 'application/pdf',
    sizeBytes,
    status,
    scanStatus: 'PASSED' as const,
    downloadable: status === 'READY',
  }
}

describe('附件容量水位 mock 口径（backend §114）', () => {
  it('已用只计 READY+QUARANTINED，等级三档与 uploadBlocked 同后端', () => {
    const rows = [
      rowWith([
        att(1, 60, 'READY'),
        att(2, 25, 'QUARANTINED'),
        att(3, 999, 'REMOVED'),
        att(4, 999, 'LEGACY_UNAVAILABLE'),
      ]),
    ]
    const warn = attachmentCapacityLocal(rows, { limitBytes: 100 })
    expect(warn.usedBytes).toBe(85)
    expect(warn.limitBytes).toBe(100)
    expect(warn.warnBytes).toBe(80)
    expect(warn.usageRatio).toBeCloseTo(0.85)
    expect(warn.level).toBe('WARN')
    expect(warn.uploadBlocked).toBe(false)

    const normal = attachmentCapacityLocal([rowWith([att(1, 10, 'READY')])], { limitBytes: 100 })
    expect(normal.level).toBe('NORMAL')

    const exceeded = attachmentCapacityLocal([rowWith([att(1, 100, 'READY')])], {
      limitBytes: 100,
    })
    expect(exceeded.level).toBe('EXCEEDED')
    expect(exceeded.uploadBlocked).toBe(true)

    const defaults = attachmentCapacityLocal([])
    expect(defaults.limitBytes).toBe(2 * 1024 * 1024 * 1024)
    expect(defaults.level).toBe('NORMAL')
  })

  it('巡检达水位落告警、24h 内二次去重，未达水位不落', () => {
    const rows = [rowWith([att(1, 85, 'READY')])]
    const now = new Date('2026-12-18T08:40:00Z')
    const first = patrolAttachmentCapacityLocal(rows, { limitBytes: 100, now })
    expect(first.level).toBe('WARN')
    expect(first.alertRaised).toBe(true)
    const second = patrolAttachmentCapacityLocal(rows, {
      limitBytes: 100,
      now: new Date(now.getTime() + 3600000),
      lastAlertAtIso: now.toISOString(),
    })
    expect(second.alertRaised).toBe(false)
    const afterWindow = patrolAttachmentCapacityLocal(rows, {
      limitBytes: 100,
      now: new Date(now.getTime() + 25 * 3600000),
      lastAlertAtIso: now.toISOString(),
    })
    expect(afterWindow.alertRaised).toBe(true)
    const normal = patrolAttachmentCapacityLocal([rowWith([att(1, 10, 'READY')])], {
      limitBytes: 100,
      now,
    })
    expect(normal.alertRaised).toBe(false)
  })

  it('容量字节呈现含 GB 档', () => {
    expect(formatCapacitySize(512)).toBe('512 B')
    expect(formatCapacitySize(1536)).toBe('1.5 KB')
    expect(formatCapacitySize(5 * 1024 * 1024)).toBe('5.0 MB')
    expect(formatCapacitySize(2 * 1024 * 1024 * 1024)).toBe('2.0 GB')
  })

  it('real 容量两端点 URL 逐字', async () => {
    const dto: AttachmentCapacityDto = {
      tenantId: 1,
      usedBytes: 85,
      limitBytes: 100,
      warnBytes: 80,
      usageRatio: 0.85,
      level: 'WARN',
      uploadBlocked: false,
    }
    const calls: unknown[][] = []
    const client = {
      get: async (...args: unknown[]) => {
        calls.push(['get', ...args])
        return dto
      },
      post: async (...args: unknown[]) => {
        calls.push(['post', ...args])
        return {
          tenantId: 1,
          usedBytes: 85,
          limitBytes: 100,
          usageRatio: 0.85,
          level: 'WARN',
          alertRaised: true,
        }
      },
    } as unknown as ApiClient
    const status = await getOmpAttachmentCapacity(client)
    const patrol = await patrolOmpAttachmentCapacity(client)
    expect(calls).toEqual([
      ['get', '/api/omp/announcements/attachment-capacity'],
      ['post', '/api/omp/announcements/attachment-capacity/patrol', {}],
    ])
    expect(status.level).toBe('WARN')
    expect(patrol.alertRaised).toBe(true)
  })
})
