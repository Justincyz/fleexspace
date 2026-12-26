import { describe, expect, it } from 'vitest'
import {
  appendOmpFuelRateRow,
  attachOmpPlanFeeItem,
  attachOmpPlanFreight,
  bandImportPayloadFromRows,
  carrierFromDto,
  channelFromDto,
  closeWmsReturnCounting,
  countWmsReturn,
  createOmpFuelRateTable,
  createOmpLogisticsCarrier,
  createOmpLogisticsChannel,
  createOmpPricingPlan,
  detachOmpPlanFeeItem,
  freightFromDto,
  getWmsReturnOrder,
  importOmpTemplateBands,
  listOmsLogisticsChannels,
  listOmpLogisticsCarriers,
  listOmpLogisticsChannels,
  listOmpPlanFeeItems,
  listWmsReturnOrders,
  pricingPlanFromDto,
  processWmsReturnGood,
  registerWmsReturnArrival,
  returnRecordFromDto,
  saveOmpFreightTemplate,
  saveOmpZoneScheme,
  syncOmpFreightFromTemplate,
  updateOmpFreight,
  updateOmpLogisticsCarrier,
  updateOmpLogisticsChannel,
  updateOmpPlanValidity,
  updateOmpPricingPlan,
  approveOmpPricingPlan,
  discardOmpPricingPlan,
  type ApiClient,
} from '../index'

/**
 * 深挖三十四轮·shared（frontend §125 余面 + backend §154 端点）：
 * 物流商/渠道、定价两页签、运费编辑 wrapper、OMS 渠道目录、
 * WMS 退件读面五面 real 接线的端点函数与 DTO 映射。
 */
function fakeClient() {
  const calls: Array<[string, string, unknown?, unknown?]> = []
  const client = {
    get: async (path: string, query?: unknown) => {
      calls.push(['GET', path, undefined, query])
      return path.includes('return-orders') ? { items: [], total: 0, page: 0, size: 50 } : []
    },
    post: async (path: string, body?: unknown, query?: unknown) => {
      calls.push(['POST', path, body, query])
      return { id: 1 }
    },
    del: async (path: string) => {
      calls.push(['DELETE', path])
      return { id: 1 }
    },
  } as unknown as ApiClient
  return { client, calls }
}

describe('deep-sweep34 shared', () => {
  it('物流商/渠道端点与 kind/freightId 映射', async () => {
    const { client, calls } = fakeClient()
    await listOmpLogisticsCarriers(client)
    await createOmpLogisticsCarrier(client, {
      code: 'JDT',
      name: '鲸达通',
      kind: 'CUSTOM',
      enabled: true,
    })
    await updateOmpLogisticsCarrier(client, 3, { enabled: false })
    await listOmpLogisticsChannels(client)
    await createOmpLogisticsChannel(client, {
      code: 'ch1',
      name: '渠道1',
      carrierCode: 'JDT',
      kind: 'CARRIER',
      warehouseCodes: ['WH01'],
      freightId: 9,
      enabled: true,
    })
    await updateOmpLogisticsChannel(client, 4, { clearFreight: true, enabled: false })
    await listOmsLogisticsChannels(client, 'WH01')
    expect(calls.map((c) => `${c[0]} ${c[1]}`)).toEqual([
      'GET /api/omp/logistics/carriers',
      'POST /api/omp/logistics/carriers',
      'POST /api/omp/logistics/carriers/3',
      'GET /api/omp/logistics/channels',
      'POST /api/omp/logistics/channels',
      'POST /api/omp/logistics/channels/4',
      'GET /api/oms/logistics/channels',
    ])
    expect(calls[6][3]).toEqual({ warehouseCode: 'WH01' })
    expect(
      carrierFromDto({ id: 3, code: 'JDT', name: '鲸达通', kind: 'SYSTEM', enabled: false }),
    ).toEqual({ id: 3, code: 'JDT', name: '鲸达通', kind: '系统物流商', enabled: false })
    expect(
      channelFromDto({
        id: 4,
        code: 'ch1',
        name: '渠道1',
        carrierCode: null,
        kind: 'UPLOAD_LABEL',
        warehouseCodes: ['WH01'],
        freightId: 9,
        enabled: true,
      }),
    ).toEqual({
      id: 4,
      code: 'ch1',
      name: '渠道1',
      carrierCode: '',
      kind: '上传物流面单',
      warehouseCodes: ['WH01'],
      freightId: '9',
      enabled: true,
    })
  })

  it('定价方案本体/挂载/审核废弃端点与 DTO 映射', async () => {
    const { client, calls } = fakeClient()
    await createOmpPricingPlan(client, {
      code: 'QS1',
      name: '方案1',
      type: 'RECEIVABLE',
      customerId: 1,
      warehouseId: 2,
      currency: 'USD',
      validFrom: '2026-01-01',
      validTo: '2026-12-31',
      fuelPct: null,
    })
    await updateOmpPricingPlan(client, 5, { name: '新名', clearFuelPct: true })
    await listOmpPlanFeeItems(client, 5)
    await attachOmpPlanFeeItem(client, 5, {
      feeItemId: 7,
      adjustmentType: 'MULTIPLY',
      adjustmentValue: 1.2,
      adjustmentInput: 'PERCENT',
      confirmed: true,
    })
    await detachOmpPlanFeeItem(client, 5, 7)
    await attachOmpPlanFreight(client, 5, 9)
    await updateOmpPlanValidity(client, 5, {
      validFrom: '2026-01-01',
      validTo: '2026-06-30',
      confirmed: true,
    })
    await approveOmpPricingPlan(client, 5)
    await discardOmpPricingPlan(client, 5)
    expect(calls.map((c) => `${c[0]} ${c[1]}`)).toEqual([
      'POST /api/omp/pricing-plans',
      'POST /api/omp/pricing-plans/5',
      'GET /api/omp/pricing-plans/5/fee-items',
      'POST /api/omp/pricing-plans/5/fee-items',
      'DELETE /api/omp/pricing-plans/5/fee-items/7',
      'POST /api/omp/pricing-plans/5/freights',
      'POST /api/omp/pricing-plans/5/validity',
      'POST /api/omp/pricing-plans/5/approve',
      'POST /api/omp/pricing-plans/5/discard',
    ])
    expect(calls[8][3]).toEqual({ confirmed: true })
    const plan = pricingPlanFromDto(
      {
        id: 5,
        code: 'QS1',
        name: '方案1',
        type: 'PAYABLE',
        customerId: 1,
        warehouseId: 2,
        currency: 'EUR',
        validFrom: '2026-01-01',
        validTo: '2026-12-31',
        status: 'APPROVED',
        fuelPct: '2.5',
      },
      '5PAE001',
      'WH01',
    )
    expect(plan).toMatchObject({
      id: '5',
      type: '应付',
      customerCode: '5PAE001',
      warehouseCode: 'WH01',
      status: '已审核',
      fuelPercent: 2.5,
    })
  })

  it('运费编辑 wrapper：分区/模板/段表导入/燃油/物流费更新同步', async () => {
    const { client, calls } = fakeClient()
    await saveOmpZoneScheme(client, {
      schemeId: 2,
      name: '美国分区',
      country: 'US',
      rows: [{ zoneCode: 'Z2', zipFrom: '90000', zipTo: '96199', matchType: 'RANGE' }],
    })
    await saveOmpFreightTemplate(client, { templateId: 3, name: '模板1' })
    await importOmpTemplateBands(client, 3, {
      targetUnit: 'KG',
      overwriteConfirmed: true,
      rows: [{ rowNo: 1, endWeight: 1, priceByZone: { Z2: 10 } }],
    })
    await createOmpFuelRateTable(client, { sourceCode: 'EIA', name: '燃油表' })
    await appendOmpFuelRateRow(client, 6, {
      periodFrom: '2026-01-01',
      periodTo: '2026-01-31',
      ratePct: 12.5,
    })
    await updateOmpFreight(client, 8, { carryStep: 0.5, clearThresholds: false })
    await syncOmpFreightFromTemplate(client, 8)
    expect(calls.map((c) => `${c[0]} ${c[1]}`)).toEqual([
      'POST /api/omp/freight/zone-schemes',
      'POST /api/omp/freight/templates',
      'POST /api/omp/freight/templates/3/bands/import',
      'POST /api/omp/freight/fuel-rate-tables',
      'POST /api/omp/freight/fuel-rate-tables/6/rows',
      'POST /api/omp/freight/freights/8',
      'POST /api/omp/freight/freights/8/sync-from-template',
    ])
    // 段表行 → 导入载荷：同结束重量合并 priceByZone
    expect(
      bandImportPayloadFromRows(
        [
          { zone: 'Z2', endWeight: 1, price: 10 },
          { zone: 'Z3', endWeight: 1, price: 12 },
          { zone: 'Z2', endWeight: 2, price: 15 },
        ],
        'kg',
      ),
    ).toEqual({
      targetUnit: 'KG',
      overwriteConfirmed: true,
      rows: [
        { rowNo: 1, endWeight: 1, priceByZone: { Z2: 10, Z3: 12 } },
        { rowNo: 2, endWeight: 2, priceByZone: { Z2: 15 } },
      ],
    })
    const freight = freightFromDto({
      id: 8,
      name: '物流费1',
      channelCode: 'ch1',
      method: 'FORMULA',
      unitSystem: 'LB',
      divisor: 166,
      weightCarry: true,
      sourceTemplateId: 3,
      sourceZoneSchemeId: 2,
      volumetricTriggerMode: 'MULTIPLE_THRESHOLD',
      volumetricMultipleThreshold: '2',
      carryStep: '0.5',
      minBillingWeight: null,
    })
    expect(freight).toMatchObject({
      id: '8',
      method: '公式型',
      unit: 'lb',
      templateId: '3',
      zoneSchemeId: '2',
      volumetricTriggerMode: '倍数阈值',
      volumetricMultipleThreshold: 2,
      carryStep: 0.5,
    })
  })

  it('WMS 退件读面/动作端点与状态映射', async () => {
    const { client, calls } = fakeClient()
    await listWmsReturnOrders(client, { warehouseId: 2, status: 'COUNTING', page: 0, size: 50 })
    await getWmsReturnOrder(client, 11)
    await registerWmsReturnArrival(client, 11)
    await countWmsReturn(client, 11, { lineId: 21, goodQty: 2, defectiveQty: 1 })
    await closeWmsReturnCounting(client, 11, true)
    await processWmsReturnGood(client, 11, { lineId: 21, locationId: 31 })
    expect(calls.map((c) => `${c[0]} ${c[1]}`)).toEqual([
      'GET /api/wms/return-orders',
      'GET /api/wms/return-orders/11',
      'POST /api/wms/return-orders/11/register-arrival',
      'POST /api/wms/return-orders/11/count',
      'POST /api/wms/return-orders/11/close-counting',
      'POST /api/wms/return-orders/11/process-good',
    ])
    expect(calls[0][3]).toMatchObject({ warehouseId: 2, status: 'COUNTING' })
    expect(calls[4][3]).toEqual({ confirm: true })
    const record = returnRecordFromDto(
      {
        id: 11,
        docNo: 'RT1',
        trackingNo: 'TN1',
        customerId: 1,
        warehouseId: 2,
        status: 'COUNTED',
        arrivalStatus: 'ARRIVED',
      },
      [
        {
          id: 21,
          productId: 41,
          forecastQty: 3,
          countedGoodQty: 2,
          countedDefectiveQty: 1,
          goodProcessed: false,
          defectiveProcessed: false,
        },
      ],
    )
    expect(record).toMatchObject({ id: 11, code: 'RT1', status: 'counted' })
    expect(record.lines[0]).toMatchObject({ id: 21, qty: 3, goodQty: 2, defectiveQty: 1 })
  })
})
