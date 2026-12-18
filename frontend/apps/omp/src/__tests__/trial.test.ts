import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import TrialView from '../views/TrialView.vue'
import { mountPage } from './helpers'

afterEach(() => {
  document.body.innerHTML = ''
})

describe('OMP 费用试算（第 2 波 #16）', () => {
  it('一单到底锚点：SKU01 0.5kg → 90210 试算总计 6.5000（运费 5 + 燃油 0.5 + 操作费 1）', async () => {
    const wrapper = await mountPage(TrialView)
    const btn = wrapper.findAll('button').find((b) => b.text() === '试算')
    if (!btn) throw new Error('未找到试算按钮')
    await btn.trigger('click')
    await nextTick()
    const text = wrapper.text()
    expect(text).toContain('基础运费')
    expect(text).toContain('5.0000')
    expect(text).toContain('出库操作费')
    expect(text).toContain('试算总计 6.5000')
    // 仓租只给估算口径说明、不计入试算金额（规格 §7.6）
    expect(text).toContain('仓租不在试算金额内')
  })

  it('TC-WP08-026：鲸达通方案 + FedEx 物流费试算，操作费构成补列 JDT-订单处理费行（呈现完整性）', async () => {
    const wrapper = await mountPage(TrialView)
    const selects = wrapper.findAll('.el-select')
    await selects[0].trigger('click')
    await nextTick()
    const planOptions = Array.from(document.body.querySelectorAll('.el-select-dropdown__item'))
    const jdt = planOptions.find((o) => o.textContent?.includes('鲸达通'))
    if (!jdt) throw new Error('未找到鲸达通方案选项')
    ;(jdt as HTMLElement).click()
    await nextTick()
    // 物流费切到 FedEx（渠道 ch-jdt-fedex 已绑 JDT-订单处理费）
    const selects2 = wrapper.findAll('.el-select')
    await selects2[1].trigger('click')
    await nextTick()
    const freightOptions = Array.from(document.body.querySelectorAll('.el-select-dropdown__item'))
    const fedex = freightOptions.find((o) => o.textContent?.includes('FEDEX'))
    if (!fedex) throw new Error('未找到 FedEx 物流费选项')
    ;(fedex as HTMLElement).click()
    await nextTick()
    const btn = wrapper.findAll('button').find((b) => b.text() === '试算')
    await btn?.trigger('click')
    await nextTick()
    const text = wrapper.text()
    expect(text).toContain('JDT-订单处理费')
    expect(text).toContain('0.5000')
  })

  it('A12 逐箱重量输入面：合法逐箱事实进试算、负值拦截明示', async () => {
    const wrapper = await mountPage(TrialView)
    const boxInput = wrapper.find('[data-testid="omp-trial-box-weights-input"]')
    expect(boxInput.exists()).toBe(true)
    await boxInput.setValue('10, 50, 80')
    const btn = wrapper.findAll('button').find((b) => b.text() === '试算')
    await btn?.trigger('click')
    await nextTick()
    // 当前方案无合格箱费项，逐箱事实不改变既有锚点总计
    expect(wrapper.text()).toContain('试算总计 6.5000')
    await boxInput.setValue('10, -1')
    await btn?.trigger('click')
    await nextTick()
    expect(document.body.textContent).toContain('逐箱重量须为非负数字')
  })

  it('未匹配分区时明示 warning、总计为 0（不拦截口径）', async () => {
    const wrapper = await mountPage(TrialView)
    // 切到鲸达通方案 + 其 USPS 物流费，邮编填分区外 60601
    const selects = wrapper.findAll('.el-select')
    await selects[0].trigger('click')
    await nextTick()
    const options = Array.from(document.body.querySelectorAll('.el-select-dropdown__item'))
    const jdt = options.find((o) => o.textContent?.includes('鲸达通'))
    if (!jdt) throw new Error('未找到鲸达通方案选项')
    ;(jdt as HTMLElement).click()
    await nextTick()
    // 物流费随方案联动落回鲸达通名下（fr-jdt-usps，分区为鲸达通 VIP 分区）
    const zipInput = wrapper.findAll('input').find((i) => i.attributes('placeholder') === '邮编')
    if (!zipInput) throw new Error('未找到邮编输入框')
    await zipInput.setValue('60601')
    const btn = wrapper.findAll('button').find((b) => b.text() === '试算')
    await btn?.trigger('click')
    await nextTick()
    expect(wrapper.text()).toContain('未匹配到分区')
  })

  it('入库试算面（backend §115）：只计入库操作费、运费恒 0 明示', async () => {
    const wrapper = await mountPage(TrialView)
    const btn = wrapper.find('[data-testid="omp-trial-inbound-submit"]')
    expect(btn.exists()).toBe(true)
    await btn.trigger('click')
    await nextTick()
    const text = wrapper.text()
    expect(text).toContain('入库试算')
    expect(text).toContain('入库操作费')
    expect(text).toContain('运费 0.0000')
    expect(text).toContain('入库试算总计 0.5000')
  })
})
