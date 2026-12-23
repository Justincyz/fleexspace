import { describe, expect, it, vi } from 'vitest'
import {
  asyncTaskFromDto,
  completeWmsPicking,
  confirmWmsOutboundAbnormal,
  createWmsWaveRule,
  generateWmsRuleWave,
  getApiClient,
  getOmpTask,
  getWmsWave,
  inspectWmsOutbound,
  listOmpTasks,
  listWmsPickList,
  markWmsWaveAbnormal,
  packWmsOutbound,
  pickLineFromDto,
  removeWmsParcel,
  removeWmsWaveAbnormal,
  reviewScanWmsOutbound,
  waveFromDto,
  weighWmsOutbound,
} from '../index'

function stubFetch(data: unknown, calls: Array<{ url: string; method: string; body?: string }>) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      calls.push({ url, method: init?.method ?? 'GET', body: init?.body as string })
      return new Response(JSON.stringify({ code: '0', message: 'ok', data }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      })
    }),
  )
}

describe('WMS 工作站页接线二 real 端点', () => {
  it('波次/拣货/复核/称重打包/任务中心逐字路径与载荷', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    stubFetch({}, calls)
    try {
      const client = getApiClient()
      await createWmsWaveRule(client, {
        name: '规则波次-20单',
        warehouseId: 21,
        maxOrdersPerWave: 20,
        allowPartialWave: true,
      })
      await generateWmsRuleWave(client, 61)
      await getWmsWave(client, 62)
      await listWmsPickList(client, 62, 'SUMMARY')
      await completeWmsPicking(client, 62)
      await markWmsWaveAbnormal(client, 91)
      await removeWmsWaveAbnormal(client, 91)
      await confirmWmsOutboundAbnormal(client, 91, '破损')
      await reviewScanWmsOutbound(client, 91, 'BAR1', 'MANUAL')
      await inspectWmsOutbound(client, 91)
      await weighWmsOutbound(client, 91, 1.25)
      await packWmsOutbound(client, 91, [
        { weightKg: 0.5, lengthCm: 10, widthCm: 8, heightCm: 5 },
      ])
      await removeWmsParcel(client, 91, 2)
      await listOmpTasks(client)
      await getOmpTask(client, 5)
      expect(calls.map((c) => `${c.method} ${c.url}`)).toEqual([
        'POST /api/wms/wave-rules',
        'POST /api/wms/wave-rules/61/generate',
        'GET /api/wms/waves/62',
        'GET /api/wms/waves/62/pick-list?viewType=SUMMARY',
        'POST /api/wms/waves/62/complete-picking',
        'POST /api/wms/waves/mark-abnormal?orderId=91',
        'POST /api/wms/waves/remove-abnormal?orderId=91',
        'POST /api/wms/outbound-orders/91/confirm-abnormal?reason=%E7%A0%B4%E6%8D%9F',
        'POST /api/wms/outbound-orders/91/review-scan',
        'POST /api/wms/outbound-orders/91/inspect',
        'POST /api/wms/outbound-orders/91/weigh',
        'POST /api/wms/outbound-orders/91/pack',
        'POST /api/wms/outbound-orders/91/parcels/2/remove',
        'GET /api/omp/tasks',
        'GET /api/omp/tasks/5',
      ])
      expect(JSON.parse(calls[0].body ?? '{}')).toEqual({
        name: '规则波次-20单',
        warehouseId: 21,
        maxOrdersPerWave: 20,
        allowPartialWave: true,
      })
      expect(JSON.parse(calls[8].body ?? '{}')).toEqual({ code: 'BAR1', channel: 'MANUAL' })
      expect(JSON.parse(calls[10].body ?? '{}')).toEqual({ actualWeightKg: 1.25 })
      expect(JSON.parse(calls[11].body ?? '[]')).toEqual([
        { weightKg: 0.5, lengthCm: 10, widthCm: 8, heightCm: 5 },
      ])
    } finally {
      vi.unstubAllGlobals()
    }
  })

  it('波次/拣货行/任务 DTO 映射保留服务端 id 与目录回填', () => {
    const wave = waveFromDto(
      {
        id: 62,
        docNo: 'WV-REAL-1',
        warehouseId: 21,
        type: 'RULE',
        ruleName: '规则波次-20单',
        status: 'OPEN',
      },
      { warehouseCode: 'MUSEZIYING', orderCodes: ['OB-REAL-1'] },
    )
    expect(wave).toMatchObject({
      id: 62,
      code: 'WV-REAL-1',
      warehouseCode: 'MUSEZIYING',
      ruleName: '规则波次-20单',
      orderCodes: ['OB-REAL-1'],
      status: 'picking',
      picker: null,
    })
    expect(
      waveFromDto(
        { id: 63, docNo: 'WV-2', warehouseId: 21, type: 'MANUAL', ruleName: null, status: 'PICKING_DONE' },
        { warehouseCode: 'MUSEZIYING', orderCodes: [] },
      ).status,
    ).toBe('picking_done')
    const line = pickLineFromDto(
      {
        id: 1,
        waveId: 62,
        viewType: 'SUMMARY',
        outboundOrderId: null,
        productId: 71,
        sku: 'REAL-SKU',
        locationId: 31,
        qty: 3,
      },
      {
        orderCodeById: new Map([[91, 'OB-REAL-1']]),
        locationCodeById: new Map([[31, 'REAL-A01']]),
        waveOrderCodes: ['OB-REAL-1'],
      },
    )
    expect(line).toEqual({
      sku: 'REAL-SKU',
      locationCode: 'REAL-A01',
      qty: 3,
      orderCodes: ['OB-REAL-1'],
    })
    const task = asyncTaskFromDto({
      id: 5,
      type: 'BILL_EXPORT',
      status: 'SUCCESS',
      dataSource: '账单导出 BL-1',
      docCount: 1,
      successCount: 1,
      failureCount: 0,
      failureReason: null,
      fileName: 'bill.xlsx',
      fileContent: 'aGVsbG8=',
      createdAt: '2026-12-22T01:00:00Z',
    })
    expect(task).toMatchObject({ id: 5, fileName: 'bill.xlsx', createdAtIso: '2026-12-22T01:00:00Z' })
    expect(task.fileContent).toBe('aGVsbG8=')
  })
})
