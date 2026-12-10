import { describe, expect, it } from 'vitest'
import {
  approveDefectiveDisposalLocal,
  createDispositionStateLocal,
  dispositionStateNameOf,
  MOCK_DEFECTIVE_DISPOSALS,
  MOCK_DISPOSITION_STATES,
  MOCK_OMS_DISPOSITION_STATES,
  processDefectiveLocal,
  rejectDefectiveDisposalLocal,
  requestDefectiveDisposalLocal,
  requestDestructionGateLocal,
  resolveDispositionStateLocal,
  updateDispositionStateLocal,
  type DisposalStockRow,
} from '../disposition'
import type { DefectiveDisposalDto, DispositionStateDto } from '../api'

/**
 * 处置簇本地规则（mock 模式）单测：守卫顺序、错误码与明示文案与后端
 * DispositionStateService / ReturnService.processDefectivePart /
 * DefectiveDisposalService / InventoryService.disposeDefective 逐条同源
 * （backend/README §42，D0010）。
 */

const states = (): DispositionStateDto[] => MOCK_DISPOSITION_STATES.map((s) => ({ ...s }))

const ROWS: DisposalStockRow[] = [
  {
    id: 2,
    customerId: 11,
    warehouseId: 21,
    productId: 31,
    locationId: 102,
    quality: 'DEFECTIVE',
    qtyTotal: 1,
    qtyAvailable: 1,
  },
  {
    id: 4,
    customerId: 11,
    warehouseId: 21,
    productId: 32,
    locationId: 102,
    quality: 'DEFECTIVE',
    qtyTotal: 3,
    qtyAvailable: 3,
  },
  {
    id: 1,
    customerId: 11,
    warehouseId: 21,
    productId: 31,
    locationId: 101,
    quality: 'POSITIVE',
    qtyTotal: 7,
    qtyAvailable: 7,
  },
]

describe('处置状态新增（DispositionStateService.create 同源）', () => {
  it('退货面内置三态与后端懒种子逐字一致（代码/动作/部分/计费标识/去向/排序）', () => {
    const seed = states().filter((s) => s.scope === 'RETURN_LINE')
    expect(
      seed.map((s) => [
        s.code,
        s.actionType,
        s.targetPart,
        s.billingAction,
        s.destinationRequired,
        s.sortOrder,
      ]),
    ).toEqual([
      ['BRAND_NEW', 'PUTAWAY_POSITIVE', 'GOOD', null, false, 1],
      ['REPAIR_RETURN', 'RETURN_TO_MERCHANT', 'DEFECTIVE', 'REPAIR_QTY', true, 2],
      ['DISPOSE', 'DISPOSE', 'DEFECTIVE', 'DISPOSED_QTY', true, 3],
    ])
    expect(seed.every((s) => s.builtIn && s.enabled)).toBe(true)
  })

  it('异常件面内置四态与后端懒种子逐字一致（零计费口径：计费标识全空、去向全非必填）', () => {
    const seed = states().filter((s) => s.scope === 'EXCEPTION_PARCEL')
    expect(
      seed.map((s) => [
        s.code,
        s.actionType,
        s.targetPart,
        s.billingAction,
        s.destinationRequired,
        s.sortOrder,
      ]),
    ).toEqual([
      ['EXC_TO_DEFECTIVE', 'PUTAWAY_DEFECTIVE', 'DEFECTIVE', null, false, 11],
      ['EXC_RETURNED', 'RETURN_TO_MERCHANT', 'DEFECTIVE', null, false, 12],
      ['EXC_DISPOSE', 'DISPOSE', 'DEFECTIVE', null, false, 13],
      ['EXC_RESTORED', 'RESTORE', 'DEFECTIVE', null, false, 14],
    ])
    expect(seed.every((s) => s.builtIn && s.enabled)).toBe(true)
  })

  it('面/动作适配矩阵：RESTORE 落退货面 / PUTAWAY_POSITIVE 落异常件面 / 异常件面 GOOD 部分 → 逐项原文拦截', () => {
    const base = {
      code: 'CUSTOM_X',
      name: '自定义态',
      destinationRequired: false,
      sortOrder: 20,
    }
    expect(
      createDispositionStateLocal(
        states(),
        {
          ...base,
          actionType: 'RESTORE',
          targetPart: 'DEFECTIVE',
          scope: 'RETURN_LINE',
        },
        { nextId: 9 },
      ).message,
    ).toBe('移除异常恢复（RESTORE）仅适用于异常件处置面，退货面不可选用')
    expect(
      createDispositionStateLocal(
        states(),
        {
          ...base,
          actionType: 'PUTAWAY_POSITIVE',
          targetPart: 'DEFECTIVE',
          scope: 'EXCEPTION_PARCEL',
        },
        { nextId: 9 },
      ).message,
    ).toBe('正品上架（PUTAWAY_POSITIVE）仅适用于退货处置面，异常件面不可选用')
    expect(
      createDispositionStateLocal(
        states(),
        {
          ...base,
          actionType: 'PUTAWAY_DEFECTIVE',
          targetPart: 'GOOD',
          scope: 'EXCEPTION_PARCEL',
        },
        { nextId: 9 },
      ).message,
    ).toBe('异常件面无正/次品清点分流，适用部分固定为次品部分（DEFECTIVE）')
  })

  it('异常件面合法新增：scope 落库、RESTORE 动作可用；缺省 scope 归退货面', () => {
    const exc = createDispositionStateLocal(
      states(),
      {
        code: 'EXC_HOLD',
        name: '暂存待客户确认',
        actionType: 'RESTORE',
        targetPart: 'DEFECTIVE',
        scope: 'EXCEPTION_PARCEL',
        destinationRequired: true,
        sortOrder: 20,
      },
      { nextId: 9 },
    )
    expect(exc.ok).toBe(true)
    expect(exc.value?.scope).toBe('EXCEPTION_PARCEL')
    const dflt = createDispositionStateLocal(
      states(),
      {
        code: 'GRADE_C',
        name: 'C 级分级',
        actionType: 'PUTAWAY_DEFECTIVE',
        targetPart: 'DEFECTIVE',
        destinationRequired: false,
        sortOrder: 21,
      },
      { nextId: 10 },
    )
    expect(dflt.ok).toBe(true)
    expect(dflt.value?.scope).toBe('RETURN_LINE')
  })

  it('code 非大写蛇形 → 原文拦截（先于其余校验）', () => {
    const res = createDispositionStateLocal(
      states(),
      {
        code: 'grade-b',
        name: '次品分级',
        actionType: 'PUTAWAY_DEFECTIVE',
        targetPart: 'DEFECTIVE',
        destinationRequired: false,
        sortOrder: 4,
      },
      { nextId: 9 },
    )
    expect(res.ok).toBe(false)
    expect(res.code).toBe('VALIDATION_FAILED')
    expect(res.message).toBe('处置状态代码须为大写蛇形（字母开头、字母/数字/下划线）: grade-b')
  })

  it('名称为空 / 动作与部分缺失 / 代码重复 → 逐项原文拦截', () => {
    const base = {
      code: 'GRADE_B',
      name: '次品分级',
      actionType: 'PUTAWAY_DEFECTIVE' as const,
      targetPart: 'DEFECTIVE' as const,
      destinationRequired: false,
      sortOrder: 4,
    }
    expect(
      createDispositionStateLocal(states(), { ...base, name: ' ' }, { nextId: 9 }).message,
    ).toBe('处置状态名称不可为空')
    expect(
      createDispositionStateLocal(states(), { ...base, actionType: null }, { nextId: 9 }).message,
    ).toBe('处置状态必须指定落点动作与适用部分')
    expect(
      createDispositionStateLocal(states(), { ...base, code: 'DISPOSE' }, { nextId: 9 }).message,
    ).toBe('处置状态代码已存在: DISPOSE')
  })

  it('合法新增：builtIn=false、enabled=true、计费标识空白归 null', () => {
    const res = createDispositionStateLocal(
      states(),
      {
        code: 'GRADE_B_STOCK',
        name: 'B 级次品入库',
        actionType: 'PUTAWAY_DEFECTIVE',
        targetPart: 'DEFECTIVE',
        billingAction: ' ',
        destinationRequired: false,
        sortOrder: 4,
      },
      { nextId: 9 },
    )
    expect(res.ok).toBe(true)
    expect(res.value).toMatchObject({
      id: 9,
      code: 'GRADE_B_STOCK',
      billingAction: null,
      builtIn: false,
      enabled: true,
    })
  })
})

describe('处置状态修改与解析（update / resolve 同源）', () => {
  it('不存在 → NOT_FOUND 原文；null 字段不动、billingAction 空白清空', () => {
    expect(updateDispositionStateLocal(states(), 404, { name: 'x' }).code).toBe('NOT_FOUND')
    expect(updateDispositionStateLocal(states(), 404, { name: 'x' }).message).toBe(
      '处置状态不存在: 404',
    )
    const res = updateDispositionStateLocal(states(), 2, { billingAction: '' })
    expect(res.ok).toBe(true)
    expect(res.value?.billingAction).toBeNull()
    expect(res.value?.name).toBe('返修商家')
    const renamed = updateDispositionStateLocal(states(), 2, { name: ' 返修回商家 ', sortOrder: 5 })
    expect(renamed.value?.name).toBe('返修回商家')
    expect(renamed.value?.sortOrder).toBe(5)
  })

  it('resolve：不存在 / 已停用原文拦截', () => {
    expect(resolveDispositionStateLocal(states(), 'NOPE').message).toBe('处置状态不存在: NOPE')
    const disabled = states().map((s) => (s.code === 'DISPOSE' ? { ...s, enabled: false } : s))
    const res = resolveDispositionStateLocal(disabled, 'DISPOSE')
    expect(res.ok).toBe(false)
    expect(res.message).toBe('处置状态已停用: DISPOSE')
  })
})

describe('退件次品处置（ReturnService.processDefectivePart 同源）', () => {
  it('未选状态 → 「请选择次品处置状态」；正品部分状态不适用次品', () => {
    expect(
      processDefectiveLocal(states(), { dispositionCode: '' }, { repairDocNo: 'RPR1' }).message,
    ).toBe('请选择次品处置状态')
    expect(
      processDefectiveLocal(states(), { dispositionCode: 'BRAND_NEW' }, { repairDocNo: 'RPR1' })
        .message,
    ).toBe('处置状态不适用于次品部分: BRAND_NEW')
  })

  it('异常件面状态不串扰退货面：scope 守卫原文拦截（先于适用部分校验）', () => {
    expect(
      processDefectiveLocal(states(), { dispositionCode: 'EXC_RETURNED' }, { repairDocNo: 'RPR1' })
        .message,
    ).toBe('处置状态不适用于次品部分（非退货面状态）: EXC_RETURNED')
    expect(
      processDefectiveLocal(
        states(),
        { dispositionCode: 'EXC_TO_DEFECTIVE' },
        { repairDocNo: 'RPR1' },
      ).message,
    ).toBe('处置状态不适用于次品部分（非退货面状态）: EXC_TO_DEFECTIVE')
  })

  it('返修：去向缺失原文拦截；齐全后回 RPR 单号与去向留痕', () => {
    const missing = processDefectiveLocal(
      states(),
      { dispositionCode: 'REPAIR_RETURN' },
      { repairDocNo: 'RPR1' },
    )
    expect(missing.message).toBe('处置状态「返修商家」必须指定去向（处置必有落点）')
    const okRes = processDefectiveLocal(
      states(),
      { dispositionCode: 'REPAIR_RETURN', destination: '商家售后仓' },
      { repairDocNo: 'RPR26120801' },
    )
    expect(okRes.ok).toBe(true)
    expect(okRes.value).toEqual({
      dispositionDocNo: 'RPR26120801',
      dispositionDestination: '商家售后仓',
    })
  })

  it('次品上架（自定义态）：未指定库位原文拦截；指定后成功', () => {
    const withCustom = [
      ...states(),
      {
        id: 9,
        code: 'DEFECTIVE_STOCK',
        name: '次品上架',
        actionType: 'PUTAWAY_DEFECTIVE' as const,
        targetPart: 'DEFECTIVE' as const,
        scope: 'RETURN_LINE' as const,
        billingAction: null,
        destinationRequired: false,
        builtIn: false,
        enabled: true,
        sortOrder: 4,
      },
    ]
    expect(
      processDefectiveLocal(
        withCustom,
        { dispositionCode: 'DEFECTIVE_STOCK' },
        { repairDocNo: 'RPR1' },
      ).message,
    ).toBe('次品上架必须指定次品区库位')
    expect(
      processDefectiveLocal(
        withCustom,
        { dispositionCode: 'DEFECTIVE_STOCK', locationId: 102 },
        { repairDocNo: 'RPR1' },
      ).ok,
    ).toBe(true)
  })

  it('DISPOSE 态不可直接处置 → 400 原文指向 requestDestruction 三段链', () => {
    const res = processDefectiveLocal(
      states(),
      { dispositionCode: 'DISPOSE', destination: '销毁场' },
      { repairDocNo: 'RPR1' },
    )
    expect(res.ok).toBe(false)
    expect(res.code).toBe('VALIDATION_FAILED')
    expect(res.message).toBe('弃置须走二次确认 + 审批流程（requestDestruction），不可直接处置')
  })

  it('销毁申请二次确认闸原文（未确认拦截、确认放行）', () => {
    expect(requestDestructionGateLocal(false)).toBe(
      '销毁为不可逆操作，须二次确认后提交审批（领星一键无确认销毁为缺陷，不复刻）',
    )
    expect(requestDestructionGateLocal(true)).toBeNull()
  })
})

describe('次品弃置单（DefectiveDisposalService 同源）', () => {
  const disposals = (): DefectiveDisposalDto[] => MOCK_DEFECTIVE_DISPOSALS.map((d) => ({ ...d }))
  const ctx = {
    nextId: 9010,
    docNo: 'DSP00009010',
    operator: '仓库操作员A',
    nowIso: '2026-12-08T04:00:00Z',
  }

  it('未二次确认 → DESTRUCTION_APPROVAL_REQUIRED 原文（先于其余校验）', () => {
    const res = requestDefectiveDisposalLocal(
      ROWS,
      disposals(),
      { inventoryId: 4, qty: 0, destination: '', confirmed: false },
      ctx,
    )
    expect(res.code).toBe('DESTRUCTION_APPROVAL_REQUIRED')
    expect(res.message).toBe('弃置为不可逆操作，须二次确认后提交审批（口径同销毁，D0010）')
  })

  it('数量非正 / 去向缺失 / 行不存在 / 正品行 / 量超可用 → 逐项原文拦截', () => {
    const base = { inventoryId: 4, qty: 1, destination: '回收商', confirmed: true }
    expect(requestDefectiveDisposalLocal(ROWS, disposals(), { ...base, qty: 0 }, ctx).message).toBe(
      '弃置数量必须为正: 0',
    )
    expect(
      requestDefectiveDisposalLocal(ROWS, disposals(), { ...base, destination: ' ' }, ctx).message,
    ).toBe('弃置必须指定去向（弃置必有落点）')
    const notFound = requestDefectiveDisposalLocal(
      ROWS,
      disposals(),
      { ...base, inventoryId: 777 },
      ctx,
    )
    expect(notFound.code).toBe('NOT_FOUND')
    expect(notFound.message).toBe('库存行不存在: 777')
    expect(
      requestDefectiveDisposalLocal(ROWS, disposals(), { ...base, inventoryId: 1 }, ctx).message,
    ).toBe('仅次品库存可弃置（inventory=1）')
    const insufficient = requestDefectiveDisposalLocal(ROWS, disposals(), { ...base, qty: 9 }, ctx)
    expect(insufficient.code).toBe('INSUFFICIENT_STOCK')
    expect(insufficient.message).toBe('次品可用库存不足：可用 3，需 9')
  })

  it('同行已有待审批 → 回既有单不重复建；无待审批 → 新建 PENDING_APPROVAL 并快照行字段', () => {
    const dupe = requestDefectiveDisposalLocal(
      ROWS,
      disposals(),
      { inventoryId: 2, qty: 1, destination: '回收商', confirmed: true },
      ctx,
    )
    expect(dupe.ok).toBe(true)
    expect(dupe.value?.id).toBe(9001)
    const fresh = requestDefectiveDisposalLocal(
      ROWS,
      disposals(),
      { inventoryId: 4, qty: 2, destination: '回收商', remark: '无返修价值', confirmed: true },
      ctx,
    )
    expect(fresh.ok).toBe(true)
    expect(fresh.value).toMatchObject({
      id: 9010,
      docNo: 'DSP00009010',
      inventoryId: 4,
      customerId: 11,
      warehouseId: 21,
      productId: 32,
      locationId: 102,
      qty: 2,
      status: 'PENDING_APPROVAL',
      feeDocNo: null,
    })
  })

  it('审批执行：出仓扣账 + feeDocNo 回填；重复审批 409 原文；驳回库存不动', () => {
    const approved = approveDefectiveDisposalLocal(disposals(), ROWS, 9001, {
      approver: '仓库主管B',
      feeDocNo: 'TR#202612080001',
      nowIso: '2026-12-08T05:00:00Z',
    })
    expect(approved.ok).toBe(true)
    expect(approved.value?.disposal).toMatchObject({
      status: 'EXECUTED',
      feeDocNo: 'TR#202612080001',
      approver: '仓库主管B',
    })
    expect(approved.value?.row.qtyTotal).toBe(0)
    expect(approved.value?.row.qtyAvailable).toBe(0)
    const again = approveDefectiveDisposalLocal(
      disposals().map((d) => (d.id === 9001 ? { ...d, status: 'EXECUTED' as const } : d)),
      ROWS,
      9001,
      { approver: '仓库主管B', feeDocNo: 'TR#x', nowIso: '2026-12-08T05:00:00Z' },
    )
    expect(again.code).toBe('ILLEGAL_STATE_TRANSITION')
    expect(again.message).toBe('弃置单已处理，不可重复审批')
    const rejected = rejectDefectiveDisposalLocal(disposals(), 9001, { approver: '仓库主管B' })
    expect(rejected.ok).toBe(true)
    expect(rejected.value?.status).toBe('REJECTED')
  })

  it('审批执行时复核可用量：申请后可用被占用 → INSUFFICIENT_STOCK 且保持待审批口径', () => {
    const shrunk = ROWS.map((r) => (r.id === 2 ? { ...r, qtyAvailable: 0 } : r))
    const res = approveDefectiveDisposalLocal(disposals(), shrunk, 9001, {
      approver: '仓库主管B',
      feeDocNo: 'TR#x',
      nowIso: '2026-12-08T05:00:00Z',
    })
    expect(res.ok).toBe(false)
    expect(res.code).toBe('INSUFFICIENT_STOCK')
    expect(res.message).toBe('次品可用库存不足：可用 0，需 1')
  })
})

describe('OMS 只读面本地配置集与名称解析（契约 OMS v1.0.17，后端 §61）', () => {
  it('本地集 = 异常件面内置四态六字段投影 + 演示自定义态 EXC_HOLD，运营侧字段不出集', () => {
    expect(MOCK_OMS_DISPOSITION_STATES.map((s) => s.code)).toEqual([
      'EXC_TO_DEFECTIVE',
      'EXC_RETURNED',
      'EXC_DISPOSE',
      'EXC_RESTORED',
      'EXC_HOLD',
    ])
    for (const s of MOCK_OMS_DISPOSITION_STATES) {
      expect(Object.keys(s).sort()).toEqual(
        ['actionType', 'code', 'enabled', 'name', 'scope', 'sortOrder'].sort(),
      )
      expect(s.scope).toBe('EXCEPTION_PARCEL')
    }
    const demo = MOCK_OMS_DISPOSITION_STATES.find((s) => s.code === 'EXC_HOLD')!
    expect(demo.name).toBe('暂存待确认')
    expect(demo.enabled).toBe(true)
    // 本体种子集仍与后端懒种子逐字一致（七态），演示自定义态不入本体
    expect(MOCK_DISPOSITION_STATES.map((s) => s.code)).not.toContain('EXC_HOLD')
    expect(MOCK_DISPOSITION_STATES.length).toBe(7)
  })

  it('名称解析：内置态与自定义态同一路径；停用态不断链；未登记代码回 null', () => {
    expect(dispositionStateNameOf(MOCK_OMS_DISPOSITION_STATES, 'EXC_RETURNED')).toBe('退回')
    expect(dispositionStateNameOf(MOCK_OMS_DISPOSITION_STATES, 'EXC_HOLD')).toBe('暂存待确认')
    const withDisabled = MOCK_OMS_DISPOSITION_STATES.map((s) =>
      s.code === 'EXC_HOLD' ? { ...s, enabled: false } : s,
    )
    expect(dispositionStateNameOf(withDisabled, 'EXC_HOLD')).toBe('暂存待确认')
    expect(dispositionStateNameOf(MOCK_OMS_DISPOSITION_STATES, 'EXC_NOT_REGISTERED')).toBeNull()
    expect(dispositionStateNameOf([], 'EXC_RETURNED')).toBeNull()
  })
})
