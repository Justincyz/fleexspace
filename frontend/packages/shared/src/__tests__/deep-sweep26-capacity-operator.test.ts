import { describe, expect, it } from 'vitest'
import {
  MOCK_ANNOUNCEMENTS,
  attachmentCapacityErrorHint,
  attachmentCapacityLocal,
  isAttachmentCapacityExceededError,
  createLocalAnnouncementAttachmentStore,
  patrolAttachmentCapacityLocal,
  uploadAnnouncementAttachmentLocal,
  type AnnouncementRecord,
} from '../announcements'
import {
  createLocalRechargeVoucherStore,
  rechargeVoucherBytesLocal,
  uploadRechargeVoucherLocal,
  MOCK_RECHARGES,
} from '../billing'
import { MOCK_EXCHANGE_RATE_LOGS } from '../masterdata'

/**
 * 深挖二十六轮·前端（backend §148 Frontend 接）：
 * ① 容量水位 usedBytes 含充值凭证（公告+凭证共池），mock 分项呈现；
 * ② 凭证/附件容量拒收错误识别 + 出清提示（后端原文保留）；
 * ③ mock operator 对齐：omp-operator/wms-operator 退役，
 *    legacy 回落 omp-admin/wms-admin。
 */

function rowWith(sizeBytes: number): AnnouncementRecord {
  return {
    id: 1,
    title: '容量测试',
    contentHtml: '<p>x</p>',
    pushSystem: 'OMS',
    audience: 'ALL',
    targetCustomerIds: [],
    permanent: false,
    attachments: [
      {
        id: 1,
        fileName: 'f.pdf',
        extension: 'pdf',
        contentType: 'application/pdf',
        sizeBytes,
        status: 'READY',
        scanStatus: 'PASSED',
        downloadable: true,
      },
    ],
    status: 'DRAFT',
    publishedAtIso: null,
    createdBy: 'tester',
    createdAtIso: '2026-12-18T00:00:00Z',
    updatedAtIso: '2026-12-18T00:00:00Z',
  }
}

describe('容量水位含凭证（backend §148）', () => {
  it('mock 水位 usedBytes = 公告附件 + 凭证，分项可读，等级按合并值', () => {
    const status = attachmentCapacityLocal([rowWith(60)], {
      limitBytes: 100,
      voucherBytes: 25,
    })
    expect(status.announcementBytes).toBe(60)
    expect(status.voucherBytes).toBe(25)
    expect(status.usedBytes).toBe(85)
    expect(status.level).toBe('WARN')
    expect(status.uploadBlocked).toBe(false)

    const exceeded = attachmentCapacityLocal([rowWith(60)], {
      limitBytes: 100,
      voucherBytes: 40,
    })
    expect(exceeded.usedBytes).toBe(100)
    expect(exceeded.level).toBe('EXCEEDED')
    expect(exceeded.uploadBlocked).toBe(true)
  })

  it('mock 巡检同合并口径', () => {
    const patrol = patrolAttachmentCapacityLocal([rowWith(10)], {
      limitBytes: 100,
      voucherBytes: 75,
      now: new Date('2026-12-25T00:00:00Z'),
    })
    expect(patrol.usedBytes).toBe(85)
    expect(patrol.level).toBe('WARN')
    expect(patrol.alertRaised).toBe(true)
  })

  it('凭证 mock 仓库字节合计只计 READY+QUARANTINED', () => {
    const store = createLocalRechargeVoucherStore()
    const bytes = rechargeVoucherBytesLocal(store)
    expect(bytes).toBeGreaterThan(0)
    const seeded = [...store.byRecharge.values()].flat()
    expect(bytes).toBe(
      seeded
        .filter((a) => a.status === 'READY' || a.status === 'QUARANTINED')
        .reduce((sum, a) => sum + a.sizeBytes, 0),
    )
  })

  it('凭证 mock 上传超容量拒收，文案同后端', async () => {
    const store = createLocalRechargeVoucherStore()
    const pending = MOCK_RECHARGES.find((r) => r.status === 'PENDING')
    expect(pending).toBeTruthy()
    const file = new File(
      [new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a])],
      'v.png',
      {
        type: 'image/png',
      },
    )
    await expect(
      uploadRechargeVoucherLocal(store, pending!, file, undefined, {
        capacityLimitBytes: 1,
      }),
    ).rejects.toThrow('附件卷租户容量已达上限')
  })
})

describe('公告 mock 上传容量守卫', () => {
  it('超容量拒收同后端文案且不落附件', async () => {
    const draft = { ...rowWith(0), attachments: [] }
    const store = createLocalAnnouncementAttachmentStore([draft])
    const file = new File(
      [new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a])],
      'a.png',
      { type: 'image/png' },
    )
    const result = await uploadAnnouncementAttachmentLocal([draft], store, 1, file, undefined, {
      capacityLimitBytes: 1,
      voucherBytes: 0,
    })
    expect(result.ok).toBe(false)
    expect(result.message).toContain('附件卷租户容量已达上限')
  })
})

describe('容量拒收错误识别与提示', () => {
  it('后端拒收原文识别并给共池出清提示，其余错误不误报', () => {
    const err = Object.assign(
      new Error(
        '附件卷租户容量已达上限，拒绝新上传: usedBytes=100, incomingBytes=5, limitBytes=100',
      ),
      { code: 'VALIDATION_FAILED', status: 400 },
    )
    expect(isAttachmentCapacityExceededError(err)).toBe(true)
    expect(attachmentCapacityErrorHint(err)).toContain('共池')
    expect(attachmentCapacityErrorHint(err)).toContain('扩容')

    const other = Object.assign(new Error('凭证附件最多 5 个'), { code: 'VALIDATION_FAILED' })
    expect(isAttachmentCapacityExceededError(other)).toBe(false)
    expect(attachmentCapacityErrorHint(other)).toBeNull()
    expect(attachmentCapacityErrorHint(new Error('网络错误'))).toBeNull()
    expect(attachmentCapacityErrorHint(null)).toBeNull()
  })
})

describe('mock operator 对齐（omp-operator 退役）', () => {
  it('公告 mock 种子 createdBy 不再是 omp-operator', () => {
    for (const row of MOCK_ANNOUNCEMENTS) {
      expect(row.createdBy).not.toBe('omp-operator')
    }
  })

  it('汇率审计 mock 种子 actorAccount 不再是 omp-operator', () => {
    for (const row of MOCK_EXCHANGE_RATE_LOGS) {
      expect(row.actorAccount).not.toBe('omp-operator')
    }
  })
})
