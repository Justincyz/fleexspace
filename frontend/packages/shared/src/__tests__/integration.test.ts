import { beforeEach, describe, expect, it } from 'vitest'
import {
  abandonIntegrationMessageLocal,
  approveIntegrationConnectionLocal,
  changeIntegrationConnectionStatusLocal,
  createIntegrationConnectionLocal,
  dispatchIntegrationLocal,
  integrationMockState,
  listIntegrationExceptionsLocal,
  listIntegrationMessagesLocal,
  forecastPoolRejectKindLabel,
  listForecastPoolLocal,
  listOrderPoolLocal,
  orderPoolRejectKindLabel,
  rejectForecastPoolLocal,
  rejectOrderPoolLocal,
  releaseForecastPoolLocal,
  releaseOrderPoolLocal,
  replayIntegrationMessageLocal,
  resetIntegrationMockState,
  resolveIntegrationExceptionLocal,
  rotateIntegrationSecretLocal,
  updateIntegrationConnectionLocal,
  upsertIntegrationPairingLocal,
  listIntegrationPairingsLocal,
  batchReleaseOrderPoolLocal,
  batchResolveIntegrationExceptionsLocal,
  batchReplayIntegrationMessagesLocal,
} from '../integration'
import {
  forecastPoolEntryFromDto,
  getOmpForecastPoolDetail,
  listOmpForecastPool,
  rejectOmpForecastPool,
  releaseOmpForecastPool,
  type ApiClient,
  type ForecastPoolEntryDto,
  batchReleaseOmpOrderPool,
  batchResolveOmpIntegrationExceptions,
  batchReplayOmpIntegrationMessages,
} from '../api'

/**
 * 对接管理 mock 引擎（对接一期 D0015/P0015，契约 OMP v1.0.32）：
 * 与后端 IntegrationConnectionService / OrderPoolService /
 * IntegrationSupportService / IntegrationOutboxService 同语义——
 * 登记待审核不发凭证、审核开通明文仅回执一次且不落连接状态、
 * 状态流转守卫、订单池/预报池放行复检与运营拒绝、异常出清、死信重放/放弃。
 */
describe('对接管理 mock 引擎', () => {
  beforeEach(() => resetIntegrationMockState())

  it('登记连接待审核且不签发 AppKey；同客户同来源同环境重复登记拒绝', () => {
    const conn = createIntegrationConnectionLocal({
      customerId: 3,
      sourceSystemCode: 'TONGTU',
      warehouseIds: [1],
      directRelease: false,
    })
    expect(conn.status).toBe('PENDING_REVIEW')
    expect(conn.appKey).toBeNull()
    expect(() =>
      createIntegrationConnectionLocal({
        customerId: 3,
        sourceSystemCode: 'TONGTU',
        warehouseIds: [1],
        directRelease: false,
      }),
    ).toThrow('该客户在此来源系统下已有连接（同环境）: TONGTU')
    expect(() =>
      createIntegrationConnectionLocal({
        customerId: 3,
        sourceSystemCode: 'SAIHE',
        warehouseIds: [],
        directRelease: false,
      }),
    ).toThrow('连接必须声明仓库范围（至少一个仓库）')
  })

  it('审核开通签发凭证：secret 仅回执形状、连接状态不含 secret；重复开通拒绝', () => {
    const receipt = approveIntegrationConnectionLocal(2, 'admin')
    expect(receipt.connection.status).toBe('ACTIVE')
    expect(receipt.appKey).toBeTruthy()
    expect(receipt.secret).toBeTruthy()
    expect(receipt.callbackSecret).toBeTruthy()
    expect(JSON.stringify(integrationMockState().connections)).not.toContain(receipt.secret)
    expect(JSON.stringify(integrationMockState().connections)).not.toContain(receipt.callbackSecret)
    expect(() => approveIntegrationConnectionLocal(2, 'admin')).toThrow(
      '只有待审核连接可开通，当前状态: ACTIVE',
    )
  })

  it('轮换与状态流转守卫：待审核不可轮换、停用终态不可恢复', () => {
    expect(() => rotateIntegrationSecretLocal(2)).toThrow('当前状态不可轮换凭证: PENDING_REVIEW')
    const receipt = rotateIntegrationSecretLocal(1)
    expect(receipt.appKey).toBe('ak_mock_lingxing_001')
    expect(changeIntegrationConnectionStatusLocal(1, 'SUSPENDED').status).toBe('SUSPENDED')
    expect(changeIntegrationConnectionStatusLocal(1, 'ACTIVE').status).toBe('ACTIVE')
    expect(changeIntegrationConnectionStatusLocal(1, 'DISABLED').status).toBe('DISABLED')
    expect(() => changeIntegrationConnectionStatusLocal(1, 'ACTIVE')).toThrow(
      '连接状态不可由 DISABLED 转为 ACTIVE',
    )
  })

  it('连接设置更新仓库范围不能为空；配对 upsert 同键更新', () => {
    expect(() => updateIntegrationConnectionLocal(1, { warehouseIds: [] })).toThrow(
      '仓库范围不能为空',
    )
    const updated = updateIntegrationConnectionLocal(1, {
      directRelease: true,
      callbackUrl: '',
      warehouseIds: [1, 2],
    })
    expect(updated.directRelease).toBe(true)
    expect(updated.callbackUrl).toBeNull()
    upsertIntegrationPairingLocal(1, {
      pairingType: 'WAREHOUSE',
      externalCode: 'LX-WH-LA',
      internalCode: 'DEVWH01',
    })
    const pairings = listIntegrationPairingsLocal(1)
    expect(pairings.filter((p) => p.externalCode === 'LX-WH-LA')).toHaveLength(1)
    expect(pairings.find((p) => p.externalCode === 'LX-WH-LA')?.internalCode).toBe('DEVWH01')
    expect(() =>
      upsertIntegrationPairingLocal(1, { pairingType: 'SKU', externalCode: ' ' }),
    ).toThrow('配对外部编码不能为空')
  })

  it('订单池放行：待放行转出库回填单号、重复放行幂等、SKU 待审挂起拒绝', () => {
    const released = releaseOrderPoolLocal(1)
    expect(released.status).toBe('RELEASED')
    expect(released.outboundDocNo).toBeTruthy()
    expect(releaseOrderPoolLocal(1).status).toBe('RELEASED')
    expect(() => releaseOrderPoolLocal(2)).toThrow('SKU 待审核挂起，不可放行')
    expect(listOrderPoolLocal('HELD_SKU_REVIEW').map((e) => e.id)).toContain(2)
  })

  it('订单池运营拒绝：原因必填、挂起待审可拒、异常随单出清、回传入队、终态不可逆', () => {
    expect(() => rejectOrderPoolLocal(1, '  ', 'admin')).toThrow('拒绝原因不能为空')
    expect(() => rejectOrderPoolLocal(1, 'x'.repeat(513), 'admin')).toThrow(
      '拒绝原因不能超过 512 字',
    )
    const rejected = rejectOrderPoolLocal(2, '客户确认取消该单', 'admin')
    expect(rejected.status).toBe('REJECTED')
    expect(rejected.holdReason).toBe('运营拒绝: 客户确认取消该单')
    expect(orderPoolRejectKindLabel(rejected)).toBe('运营拒绝')
    // 名下 OPEN 接口异常随单出清，不留无主 OPEN 行
    const cleared = listIntegrationExceptionsLocal().find((e) => e.id === 1)
    expect(cleared?.status).toBe('RESOLVED')
    expect(cleared?.resolution).toBe('订单池运营拒绝出清: 客户确认取消该单')
    expect(cleared?.resolvedBy).toBe('admin')
    // 回传标准事件 ORDER_REJECTED 经 outbox（连接已配回调地址 → 待发送）
    const callback = listIntegrationMessagesLocal().find(
      (m) => m.messageType === 'ORDER_REJECTED' && m.poolEntryId === 2,
    )
    expect(callback?.direction).toBe('OUTBOUND')
    expect(callback?.status).toBe('PENDING')
    // 终态不可逆：重复拒绝、拒绝后放行均拒；已放行不可拒绝
    expect(() => rejectOrderPoolLocal(2, '再拒一次', 'admin')).toThrow(
      '当前状态不可拒绝: REJECTED（已放行/已出库请走截单，已拒绝/已取消为终态不可逆）',
    )
    expect(() => releaseOrderPoolLocal(2)).toThrow('当前状态不可放行: REJECTED')
    expect(() => rejectOrderPoolLocal(4, '已放行还想拒', 'admin')).toThrow(
      '当前状态不可拒绝: RELEASED（已放行/已出库请走截单，已拒绝/已取消为终态不可逆）',
    )
    // 摄入侧拒绝（无运营前缀）与运营拒绝呈现可区分；非拒绝单无分类
    const ingestion = listOrderPoolLocal('REJECTED').find((e) => e.id === 5)
    expect(ingestion?.holdReason).not.toContain('运营拒绝')
    expect(ingestion && orderPoolRejectKindLabel(ingestion)).toBe('摄入拒绝')
    const pending = listOrderPoolLocal('PENDING_RELEASE')[0]
    expect(orderPoolRejectKindLabel(pending)).toBeNull()
  })

  it('预报池列表/放行：类型与状态双过滤、入库放行回填核心单号且幂等、SKU 待审挂起拒绝', () => {
    expect(listForecastPoolLocal().map((e) => e.forecastType)).toContain('RETURN')
    expect(
      listForecastPoolLocal(undefined, 'INBOUND').every((e) => e.forecastType === 'INBOUND'),
    ).toBe(true)
    expect(listForecastPoolLocal('PENDING_RELEASE', 'RETURN').map((e) => e.id)).toEqual([3])
    const released = releaseForecastPoolLocal(1)
    expect(released.status).toBe('RELEASED')
    expect(released.documentDocNo).toBeTruthy()
    expect(releaseForecastPoolLocal(1).documentDocNo).toBe(released.documentDocNo)
    expect(() => releaseForecastPoolLocal(2)).toThrow('SKU 待审核挂起，不可放行')
    expect(listForecastPoolLocal('HELD_SKU_REVIEW').map((e) => e.id)).toContain(2)
  })

  it('预报池运营拒绝：原因必填、异常随单出清、FORECAST_REJECTED 回传、终态不可逆', () => {
    expect(() => rejectForecastPoolLocal(3, '  ', 'admin')).toThrow('拒绝原因不能为空')
    expect(() => rejectForecastPoolLocal(3, 'x'.repeat(513), 'admin')).toThrow(
      '拒绝原因不能超过 512 字',
    )
    const rejected = rejectForecastPoolLocal(2, '预报货物已改走其他仓', 'admin')
    expect(rejected.status).toBe('REJECTED')
    expect(rejected.holdReason).toBe('运营拒绝: 预报货物已改走其他仓')
    expect(forecastPoolRejectKindLabel(rejected)).toBe('运营拒绝')
    const cleared = listIntegrationExceptionsLocal().find((e) => e.forecastPoolEntryId === 2)
    expect(cleared?.status).toBe('RESOLVED')
    expect(cleared?.resolution).toBe('预报池运营拒绝出清: 预报货物已改走其他仓')
    const callback = listIntegrationMessagesLocal().find(
      (m) => m.messageType === 'FORECAST_REJECTED' && m.forecastPoolEntryId === 2,
    )
    expect(callback?.direction).toBe('OUTBOUND')
    expect(callback?.status).toBe('PENDING')
    expect(callback?.poolEntryId).toBeNull()
    expect(() => rejectForecastPoolLocal(2, '再拒一次', 'admin')).toThrow(
      '当前状态不可拒绝: REJECTED（已放行请走取消，已拒绝/已取消为终态不可逆）',
    )
    expect(() => releaseForecastPoolLocal(2)).toThrow('当前状态不可放行: REJECTED')
    expect(() => rejectForecastPoolLocal(4, '已放行还想拒', 'admin')).toThrow(
      '当前状态不可拒绝: RELEASED（已放行请走取消，已拒绝/已取消为终态不可逆）',
    )
    const ingestion = listForecastPoolLocal('REJECTED').find((e) => e.id === 5)
    expect(ingestion && forecastPoolRejectKindLabel(ingestion)).toBe('摄入拒绝')
  })

  it('预报池 real 端点形状：列表双过滤/详情/放行/拒绝 URL 与 body 逐字，DTO 映射', async () => {
    const dto: ForecastPoolEntryDto = {
      id: 9,
      docNo: 'FPOOL202612140009',
      forecastType: 'RETURN',
      connectionId: 1,
      customerId: 1,
      warehouseId: 1,
      externalForecastNo: 'LX-RETURN-3009',
      businessIdentityKey: 'RETURN:LX-RETURN-3009',
      status: 'PENDING_RELEASE',
      sourceType: 'ERP_CONNECTION',
      executionType: 'SELF_OPERATED_WAREHOUSE',
      settlementMode: 'PLATFORM_SETTLED',
      trackingNo: '9400',
      arrivalType: null,
      loadingType: null,
      returnType: 'PLATFORM',
      removalOrderNo: 'RM-9009',
      fba: true,
      documentDocNo: null,
      holdReason: null,
      releasedAt: null,
      createdAt: '2026-12-14T02:00:00Z',
      updatedAt: '2026-12-14T02:00:00Z',
    }
    const calls: unknown[][] = []
    const client = {
      get: async (...args: unknown[]) => {
        calls.push(['get', ...args])
        return args[0] === '/api/omp/integration/forecast-pool' ? [dto] : { entry: dto, lines: [] }
      },
      post: async (...args: unknown[]) => {
        calls.push(['post', ...args])
        return dto
      },
    } as unknown as ApiClient
    expect((await listOmpForecastPool(client, 'PENDING_RELEASE', 'RETURN'))[0].id).toBe(9)
    expect((await getOmpForecastPoolDetail(client, 9)).entry.docNo).toBe(dto.docNo)
    await releaseOmpForecastPool(client, 9)
    await rejectOmpForecastPool(client, 9, '退件已改走其他仓')
    expect(calls).toEqual([
      [
        'get',
        '/api/omp/integration/forecast-pool',
        { status: 'PENDING_RELEASE', forecastType: 'RETURN' },
      ],
      ['get', '/api/omp/integration/forecast-pool/9'],
      ['post', '/api/omp/integration/forecast-pool/9/release', {}],
      ['post', '/api/omp/integration/forecast-pool/9/reject', { reason: '退件已改走其他仓' }],
    ])
    const entry = forecastPoolEntryFromDto(dto)
    expect(entry.returnType).toBe('PLATFORM')
    expect(entry.fba).toBe(true)
    expect(entry.createdAtIso).toBe(dto.createdAt)
  })

  it('接口异常出清留痕且不可重复出清', () => {
    const resolved = resolveIntegrationExceptionLocal(1, 'SKU 已审核通过', 'admin')
    expect(resolved.status).toBe('RESOLVED')
    expect(resolved.resolution).toBe('SKU 已审核通过')
    expect(() => resolveIntegrationExceptionLocal(1, null, 'admin')).toThrow(
      '接口异常已出清，不可重复出清',
    )
    expect(listIntegrationExceptionsLocal('OPEN').map((e) => e.id)).not.toContain(1)
  })

  it('回传消息：死信重放回待发送清尝试、已送达不可重放/放弃、冲刷送达', () => {
    const replayed = replayIntegrationMessageLocal(4)
    expect(replayed.status).toBe('PENDING')
    expect(replayed.attempts).toBe(0)
    expect(() => replayIntegrationMessageLocal(2)).toThrow(
      '仅未发送成功的出站消息可重放，当前状态: SENT',
    )
    expect(() => abandonIntegrationMessageLocal(2)).toThrow('已发送消息不可放弃')
    const result = dispatchIntegrationLocal()
    expect(result.sent).toBe(1)
    expect(result.waiting).toBe(1)
    expect(abandonIntegrationMessageLocal(3).status).toBe('ABANDONED')
  })

  it('批量放行：逐单独立、部分失败不回滚、去重保序、逐单结果明示（backend §111）', () => {
    const r = batchReleaseOrderPoolLocal([1, 2, 1, 999])
    expect(r.total).toBe(3)
    expect(r.succeeded).toBe(1)
    expect(r.failed).toBe(2)
    expect(r.items[0]).toEqual({ id: 1, success: true, status: 'RELEASED', errorCode: null, message: null })
    expect(r.items[1].success).toBe(false)
    expect(r.items[1].message).toContain('SKU 待审核挂起')
    expect(r.items[2].success).toBe(false)
    expect(r.items[2].message).toContain('不存在')
    expect(listOrderPoolLocal().find((e) => e.id === 1)?.status).toBe('RELEASED')
  })

  it('批量出清/重放：部分失败逐条明示，空/超200/非正数整批拒绝', () => {
    const open = listIntegrationExceptionsLocal('OPEN')
    const r = batchResolveIntegrationExceptionsLocal([open[0].id, 999], '批量出清说明', 'admin')
    expect(r.succeeded).toBe(1)
    expect(r.failed).toBe(1)
    expect(r.items[0].status).toBe('RESOLVED')
    const m = batchReplayIntegrationMessagesLocal([4, 2])
    expect(m.succeeded).toBe(1)
    expect(m.items[1].message).toContain('SENT')
    expect(() => batchReleaseOrderPoolLocal([])).toThrow('ids 不能为空')
    expect(() => batchReleaseOrderPoolLocal(Array.from({ length: 201 }, (_, i) => i + 1))).toThrow('单批最多 200 条')
    expect(() => batchReplayIntegrationMessagesLocal([0])).toThrow('id 必须为正数')
    expect(() => batchResolveIntegrationExceptionsLocal([1], 'x'.repeat(513), 'admin')).toThrow('不能超过 512 字')
  })

  it('real 批量三端点逐字（契约 OMP v1.0.44）', async () => {
    const calls: unknown[] = []
    const client = {
      get: async () => { throw new Error('no get') },
      post: async (path: string, body: unknown) => { calls.push([path, body]); return { total: 1, succeeded: 1, failed: 0, items: [] } },
      put: async () => { throw new Error('no put') },
      delete: async () => { throw new Error('no delete') },
    } as unknown as ApiClient
    await batchReleaseOmpOrderPool(client, [1, 2])
    await batchResolveOmpIntegrationExceptions(client, [3], '说明')
    await batchReplayOmpIntegrationMessages(client, [4])
    expect(calls).toEqual([
      ['/api/omp/integration/order-pool/batch-release', { ids: [1, 2] }],
      ['/api/omp/integration/exceptions/batch-resolve', { ids: [3], resolution: '说明' }],
      ['/api/omp/integration/messages/batch-replay', { ids: [4] }],
    ])
  })
})
