import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import ArrivalScanView from '../views/ArrivalScanView.vue'
import DestroyView from '../views/DestroyView.vue'
import PutawayView from '../views/PutawayView.vue'
import ReceivingView from '../views/ReceivingView.vue'
import { mountPage, seedSession } from './helpers'

afterEach(() => {
  document.body.innerHTML = ''
})

async function clickRow(wrapper: Awaited<ReturnType<typeof mountPage>>, text: string) {
  const row = wrapper.findAll('tr').find((r) => r.text().includes(text))
  if (!row) throw new Error(`未找到行: ${text}`)
  await row.trigger('click')
  await nextTick()
}

describe('WMS 入库链（第 3 波）', () => {
  it('到仓扫描：跟踪号命中入库单；全部未命中给认领单创建入口', async () => {
    seedSession()
    const wrapper = await mountPage(ArrivalScanView)
    const input = wrapper.find('input')
    await input.setValue('MUSETEST-TRK-001')
    const scanBtn = wrapper.findAll('button').find((b) => b.text() === '扫码枪通道')
    await scanBtn?.trigger('click')
    await nextTick()
    expect(wrapper.text()).toContain('IB2612060001')
    await input.setValue('UNKNOWN-999')
    const manualBtn = wrapper.findAll('button').find((b) => b.text() === '手工录入通道')
    await manualBtn?.trigger('click')
    await nextTick()
    expect(wrapper.text()).toContain('创建认领单')
    // 认领单表：失效日期单字段呈现（IC2612010RS → 2026-12-30）
    expect(wrapper.text()).toContain('IC2612010RS')
    expect(wrapper.text()).toContain('2026-12-30')
  })

  it('收货：含新品未维护产品的入库单显式拦截提示（新品维护门）', async () => {
    seedSession()
    const wrapper = await mountPage(ReceivingView)
    await clickRow(wrapper, 'IB2612060001')
    expect(wrapper.text()).toContain('新品维护门')
    expect(wrapper.text()).toContain('MUSETESTSKU03-LONG')
  })

  it('收货：少收提交后差异进入补收队列（页面呈现）', async () => {
    seedSession()
    const wrapper = await mountPage(ReceivingView)
    await clickRow(wrapper, 'IB2612060002')
    const btn = wrapper.findAll('button').find((b) => b.text() === '提交收货')
    await btn?.trigger('click')
    await nextTick()
    expect(wrapper.text()).toContain('少收差异与补收队列')
    expect(wrapper.text()).toContain('待补收（队列中）')
  })

  it('上架：部分上架单呈现「不生成费用单」口径提示', async () => {
    seedSession()
    const wrapper = await mountPage(PutawayView)
    await clickRow(wrapper, 'PO2612060001')
    expect(wrapper.text()).toContain('部分上架不生成费用单')
  })

  it('销毁：未二次确认提交被 DESTRUCTION_APPROVAL_REQUIRED 拦截', async () => {
    seedSession()
    const wrapper = await mountPage(DestroyView)
    const skuInput = wrapper.findAll('input')[0]
    await skuInput.setValue('MUSETESTSKU01')
    const btn = wrapper.findAll('button').find((b) => b.text() === '提交销毁申请')
    await btn?.trigger('click')
    await nextTick()
    expect(document.body.textContent).toContain('DESTRUCTION_APPROVAL_REQUIRED')
    // 待审批留痕行在表内（审批人/时间列存在）
    expect(wrapper.text()).toContain('DEST-261206-001')
    expect(wrapper.text()).toContain('待审批')
  })
})
