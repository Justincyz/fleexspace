import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { MOCK_EXCEPTION_PARCELS, type ExceptionParcelRecord } from '@fleex/shared'
import ExceptionParcelsView from '../views/ExceptionParcelsView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * OMS 异常件只读页 · mock 模式（OMS 异常件只读页接线包 2026-12-10，契约
 * OMS v1.0.16，后端 §60）：本地规则按当前演示客户定界——本客户件呈现、
 * 无主件/他客户件不出现；筛选四件本地同语义；详情抽屉呈单据本体 + 物理
 * 落点 + 处置留痕，关闭去向解析内置态名；页面无任何写动作。
 * 状态名解析接线包（2026-12-10，契约 OMS v1.0.17，后端 §61）追加：关闭
 * 去向改经本地配置集 MOCK_OMS_DISPOSITION_STATES 解析——演示自定义态
 * EXC_HOLD 以临时演示件钉页面级解析（用后即撤、共享种子本体不变）。
 */

/** 演示件：以本地配置集演示自定义态 EXC_HOLD 关闭的异常件（仅本文件测试内临时入种子） */
const DEMO_CUSTOM_PARCEL: ExceptionParcelRecord = {
  id: 'mock-ex-9',
  docNo: 'EX2612070009',
  warehouseCode: 'MUSEZIYING',
  customerCode: '5PAE001',
  trackingNo: 'MUSETEST-TRK-209',
  sku: 'MUSETESTSKU01',
  qty: 1,
  type: 'DAMAGED',
  sourceDocNo: 'IB2612060009',
  locationCode: 'Virtual_Location',
  status: 'CLOSED',
  dispositionCode: 'EXC_HOLD',
  dispositionDestination: null,
  defectiveLocationCode: null,
  convertedClaimDocNo: null,
  remark: '客户要求先暂存、待确认后再处置',
  closedAtIso: '2026-12-07T06:00:00Z',
  registeredAtIso: '2026-12-07T05:00:00Z',
  actions: [
    {
      id: 'mock-ex-9-a1',
      action: 'REGISTER',
      fromStatus: null,
      toStatus: 'PENDING',
      detail: '落点 MUSEKW01，件数 1',
      remark: null,
      createdBy: '仓库操作员A',
      createdAtIso: '2026-12-07T05:00:00Z',
    },
    {
      id: 'mock-ex-9-a2',
      action: 'CONFIRM_DISPOSITION',
      fromStatus: 'PENDING',
      toStatus: 'CLOSED',
      detail: 'dispositionCode=EXC_HOLD',
      remark: '客户要求先暂存、待确认后再处置',
      createdBy: '仓库主管B',
      createdAtIso: '2026-12-07T06:00:00Z',
    },
  ],
}

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

function byTestId(id: string): HTMLElement {
  const el = document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
  if (!el) throw new Error(`未找到元素：${id}`)
  return el
}

function maybeTestId(id: string): HTMLElement | null {
  return document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
}

function setInputValue(input: HTMLInputElement, value: string) {
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
}

async function pickSelectOption(selectTestId: string, optionText: string) {
  const select = byTestId(selectTestId)
  const input = select.querySelector('input')
  const popperId = input?.getAttribute('aria-controls')
  select.click()
  await settle()
  const scope = popperId ? document.getElementById(popperId) : document.body
  const item = [
    ...(scope ?? document.body).querySelectorAll<HTMLElement>('.el-select-dropdown__item'),
  ].find((o) => o.textContent?.includes(optionText))
  if (!item) throw new Error(`下拉未出现选项：${optionText}`)
  item.click()
  await settle()
}

/** 时间窗（daterange）：逐格键入起止日 + 回车确认（本页仅一个 daterange） */
async function setCreatedRange(start: string, end: string) {
  const picker = document.body.querySelector<HTMLElement>('.el-date-editor--daterange')
  if (!picker) throw new Error('未找到创建时间窗选择器')
  picker.click()
  await settle()
  const inputs = picker.querySelectorAll('input')
  setInputValue(inputs[0] as HTMLInputElement, start)
  setInputValue(inputs[1] as HTMLInputElement, end)
  ;(inputs[1] as HTMLInputElement).dispatchEvent(
    new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }),
  )
  await settle()
}

function tableRowTexts(): string[] {
  return [
    ...document.body.querySelectorAll<HTMLElement>(
      '[data-testid="oms-exception-parcels-table"] tbody tr',
    ),
  ].map((r) => r.textContent ?? '')
}

afterEach(() => {
  document.body.innerHTML = ''
})

describe('OMS 异常件只读页 · mock 模式（客户定界/筛选/详情留痕）', { timeout: 30000 }, () => {
  it('客户定界：本客户 3 件降序呈现，无主件 EX2612070002 不出现', async () => {
    seedSession({ customerCode: '5PAE001' })
    await mountPage(ExceptionParcelsView)
    await settle()
    const rows = tableRowTexts()
    expect(rows.length).toBe(3)
    expect(rows[0]).toContain('EX2612070001')
    expect(rows[1]).toContain('EX2612070003')
    expect(rows[2]).toContain('EX2612070004')
    expect(rows.join('')).not.toContain('EX2612070002')
    expect(rows[0]).toContain('MUSEKW01')
    expect(
      byTestId('oms-exception-parcels-pagination').querySelector('.el-pagination__total')
        ?.textContent ?? '',
    ).toContain('3')
  })

  it('他客户登录：定界为空，呈暂无异常件', async () => {
    seedSession({ customerCode: '5PAE002' })
    await mountPage(ExceptionParcelsView)
    await settle()
    expect(tableRowTexts().length).toBe(0)
    expect(document.body.textContent).toContain('暂无异常件')
  })

  it('状态筛选：销毁待审批只命中 EX2612070003；重置恢复全量', async () => {
    seedSession({ customerCode: '5PAE001' })
    await mountPage(ExceptionParcelsView)
    await settle()
    await pickSelectOption('oms-exception-parcels-filter-status', '销毁待审批')
    byTestId('oms-exception-parcels-query').click()
    await settle()
    const rows = tableRowTexts()
    expect(rows.length).toBe(1)
    expect(rows[0]).toContain('EX2612070003')
    byTestId('oms-exception-parcels-reset').click()
    await settle()
    expect(tableRowTexts().length).toBe(3)
  })

  it('类型筛选 + 时间窗按日：缺货命中已关闭件；未来日窗为空', async () => {
    seedSession({ customerCode: '5PAE001' })
    await mountPage(ExceptionParcelsView)
    await settle()
    await pickSelectOption('oms-exception-parcels-filter-type', '缺货')
    byTestId('oms-exception-parcels-query').click()
    await settle()
    const rows = tableRowTexts()
    expect(rows.length).toBe(1)
    expect(rows[0]).toContain('EX2612070004')
    byTestId('oms-exception-parcels-reset').click()
    await settle()
    await setCreatedRange('2027-01-01', '2027-01-31')
    byTestId('oms-exception-parcels-query').click()
    await settle()
    expect(tableRowTexts().length).toBe(0)
    expect(document.body.textContent).toContain('暂无异常件')
  })

  it('详情抽屉：单据本体 + 物理落点 + 处置留痕（登记动作与备注原文）', async () => {
    seedSession({ customerCode: '5PAE001' })
    await mountPage(ExceptionParcelsView)
    await settle()
    byTestId('oms-exception-parcels-row-detail-EX2612070001').click()
    await settle()
    const drawer = byTestId('oms-exception-parcels-detail-drawer')
    expect(drawer.textContent).toContain('MUSEKW01')
    expect(drawer.textContent).toContain('MUSETEST-TRK-201')
    expect(drawer.textContent).toContain('收货清点发现外箱破损、内件挤压')
    const actions = byTestId('oms-exception-parcels-detail-actions-table')
    expect(actions.textContent).toContain('登记')
    expect(actions.textContent).toContain('仓库操作员A')
    // 只读钉：抽屉内除自带关闭叉外无任何写动作按钮
    const writeButtons = [...drawer.querySelectorAll('button')].filter(
      (b) => !b.classList.contains('el-drawer__close-btn'),
    )
    expect(writeButtons.length).toBe(0)
    expect(maybeTestId('oms-exception-parcels-detail-error')).toBeNull()
  })

  it('已关闭件详情：关闭去向解析内置态名（退回）+ 关闭时间呈现', async () => {
    seedSession({ customerCode: '5PAE001' })
    await mountPage(ExceptionParcelsView)
    await settle()
    byTestId('oms-exception-parcels-row-detail-EX2612070004').click()
    await settle()
    const drawer = byTestId('oms-exception-parcels-detail-drawer')
    expect(drawer.textContent).toContain('退回（EXC_RETURNED）')
    expect(drawer.textContent).toContain('确认处置')
    expect(drawer.textContent).toContain('仓库主管B')
  })

  it('自定义态名称解析：演示自定义态 EXC_HOLD 经本地配置集解析（列表 + 详情抽屉）', async () => {
    MOCK_EXCEPTION_PARCELS.push(DEMO_CUSTOM_PARCEL)
    try {
      seedSession({ customerCode: '5PAE001' })
      await mountPage(ExceptionParcelsView)
      await settle()
      const rows = tableRowTexts()
      expect(rows.length).toBe(4)
      expect(rows[0]).toContain('EX2612070009')
      expect(rows[0]).toContain('暂存待确认（EXC_HOLD）')
      byTestId('oms-exception-parcels-row-detail-EX2612070009').click()
      await settle()
      const drawer = byTestId('oms-exception-parcels-detail-drawer')
      expect(drawer.textContent).toContain('暂存待确认（EXC_HOLD）')
      expect(drawer.textContent).toContain('确认处置')
    } finally {
      const idx = MOCK_EXCEPTION_PARCELS.indexOf(DEMO_CUSTOM_PARCEL)
      if (idx >= 0) MOCK_EXCEPTION_PARCELS.splice(idx, 1)
    }
  })
})
