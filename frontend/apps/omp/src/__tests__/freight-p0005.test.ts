import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import FreightSetupView from '../views/FreightSetupView.vue'
import PricingView from '../views/PricingView.vue'
import { mountPage } from './helpers'

afterEach(() => {
  document.body.innerHTML = ''
})

async function settle() {
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 220))
  await nextTick()
}

function byTestId(id: string): HTMLElement {
  const el = document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
  if (!el) throw new Error(`未找到元素：${id}`)
  return el
}

/** 打开某个 el-select 并点选指定文案的选项（Element Plus 下拉传送到 body） */
async function pickSelectOption(selectTestId: string, optionText: string) {
  byTestId(selectTestId).click()
  await settle()
  const item = Array.from(document.body.querySelectorAll('.el-select-dropdown__item')).find((o) =>
    o.textContent?.includes(optionText),
  )
  if (!item) throw new Error(`未找到下拉选项：${optionText}`)
  ;(item as HTMLElement).click()
  await settle()
}

/** 给带 testid 的 el-input / el-input-number 内部原生输入框赋值（testid 可能落在组件根或原生元素本体） */
async function setInnerInput(testId: string, value: string) {
  const host = byTestId(testId)
  const input =
    host instanceof HTMLInputElement || host instanceof HTMLTextAreaElement
      ? host
      : host.querySelector<HTMLInputElement | HTMLTextAreaElement>('input, textarea')
  if (!input) throw new Error(`未找到输入框：${testId}`)
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  await settle()
}

async function switchSchemeToP0005() {
  await pickSelectOption('omp-freight-setup-zone-scheme-select', 'P0005三方式示例分区')
  // 方案切换后 el-table 整表重渲染，jsdom 下需更长节拍才稳定
  await settle()
}

describe('OMP 运费设置 · 分区行三方式编辑器（P0005）', () => {
  it(
    '三方式行渲染：前缀行带长者优先提示、清单行显示已录个数与编辑入口',
    { timeout: 20000 },
    async () => {
      const wrapper = await mountPage(FreightSetupView, { tab: 'zones' })
      await switchSchemeToP0005()
      const text = wrapper.text()
      expect(text).toContain('前缀长者优先')
      expect(text).toContain('已录 2 个邮编')
      expect(text).toContain('编辑清单')
      // 命中优先级说明文案（清单精确 > 前缀 > 区间 > 无范围行）
      expect(text).toContain('清单精确 > 前缀（长者优先）> 区间（窄者优先）> 无邮编范围行')
    },
  )

  it('清单批量导入整体替换：导入新值后旧值不再出现（其余行不动）', { timeout: 20000 }, async () => {
    const wrapper = await mountPage(FreightSetupView, { tab: 'zones' })
    await switchSchemeToP0005()
    byTestId('omp-freight-setup-zone-row-list-edit-3').click()
    await settle()
    await setInnerInput('omp-freight-setup-zone-list-input', '70701,70702')
    byTestId('omp-freight-setup-zone-list-dialog-confirm').click()
    await settle()
    const text = wrapper.text()
    expect(text).toContain('已录 2 个邮编')
    expect(text).toContain('70701')
    expect(text).not.toContain('60601')
  })

  it('前缀清空 → 保存报警「前缀为空」（与后端保存报警同口径）', { timeout: 20000 }, async () => {
    const wrapper = await mountPage(FreightSetupView, { tab: 'zones' })
    await switchSchemeToP0005()
    await setInnerInput('omp-freight-setup-zone-row-prefix-2', '')
    expect(wrapper.text()).toContain('前缀为空')
  })

  it(
    '分区行增删（盘点 A17）：添加行可填分区/国家/邮编段，删除行即时移除',
    { timeout: 20000 },
    async () => {
      const wrapper = await mountPage(FreightSetupView, { tab: 'zones' })
      await switchSchemeToP0005()
      const rowsBefore = document.body.querySelectorAll(
        '[data-testid^="omp-freight-setup-zone-row-delete-"]',
      ).length
      byTestId('omp-freight-setup-zone-row-add').click()
      await settle()
      const newIndex = rowsBefore
      // 新行默认区间方式：分区/国家/段起止均可填
      await setInnerInput(`omp-freight-setup-zone-row-zone-${newIndex}`, 'Z9')
      await setInnerInput(`omp-freight-setup-zone-row-country-${newIndex}`, 'US')
      await setInnerInput(`omp-freight-setup-zone-row-from-${newIndex}`, '10000')
      await setInnerInput(`omp-freight-setup-zone-row-to-${newIndex}`, '19999')
      // 分区为行内输入值（非文本节点），按输入框值断言新行已落编辑态
      const zoneHost = byTestId(`omp-freight-setup-zone-row-zone-${newIndex}`)
      const zoneInput =
        zoneHost instanceof HTMLInputElement ? zoneHost : zoneHost.querySelector('input')
      expect(zoneInput?.value).toBe('Z9')
      // 删除新行：行数回落、Z9 不再呈现
      byTestId(`omp-freight-setup-zone-row-delete-${newIndex}`).click()
      await settle()
      expect(
        document.body.querySelectorAll('[data-testid^="omp-freight-setup-zone-row-delete-"]'),
      ).toHaveLength(rowsBefore)
      expect(wrapper.text()).not.toContain('Z9')
      expect(
        document.body.querySelector(`[data-testid="omp-freight-setup-zone-row-zone-${newIndex}"]`),
      ).toBeNull()
    },
  )
})

describe('OMP 运费设置 · 模板管线参数与附加费承载（P0005）', () => {
  it('触发模式切换显隐阈值输入；未配阈值明示回落总是取大，补配后提示消失', async () => {
    await mountPage(FreightSetupView, { tab: 'templates' })
    expect(
      document.body.querySelector(
        '[data-testid="omp-freight-setup-template-pipeline-fallback-hint"]',
      ),
    ).toBeNull()
    await pickSelectOption(
      'omp-freight-setup-template-pipeline-trigger-mode-select',
      '倍数阈值（体积重达实重倍数才取大）',
    )
    expect(
      document.body.querySelector(
        '[data-testid="omp-freight-setup-template-pipeline-multiple-threshold-input"]',
      ),
    ).not.toBeNull()
    expect(
      document.body.querySelector(
        '[data-testid="omp-freight-setup-template-pipeline-fallback-hint"]',
      ),
    ).not.toBeNull()
    await setInnerInput('omp-freight-setup-template-pipeline-multiple-threshold-input', '2')
    expect(
      document.body.querySelector(
        '[data-testid="omp-freight-setup-template-pipeline-fallback-hint"]',
      ),
    ).toBeNull()
  })

  it('附加费编辑：携带最低计费重可改并回显，弹窗明示承载口径', async () => {
    const wrapper = await mountPage(FreightSetupView, { tab: 'surcharges' })
    expect(wrapper.text()).toContain('AHS超大件附加费')
    byTestId('omp-freight-setup-surcharge-row-edit-sur-ahs-demo').click()
    await settle()
    expect(document.body.textContent).toContain('仅在本附加费命中、且在互斥裁决中胜出时')
    await setInnerInput('omp-freight-setup-surcharge-min-weight-input', '45')
    byTestId('omp-freight-setup-surcharge-dialog-confirm').click()
    await settle()
    expect(wrapper.text()).toContain('45')
  })
})

describe('OMP 报价设置 · 物流费管线配置弹窗（P0005）', () => {
  it('倍数阈值示例物流费：弹窗回显模式与阈值、无回落提示；步长已配 0.1', async () => {
    await mountPage(PricingView, { tab: 'freight' })
    byTestId('omp-pricing-freight-row-edit-fr-p0005-multiple').click()
    await settle()
    const dialog = document.body.querySelector('.el-dialog')
    expect(dialog?.textContent).toContain('P0005示例-倍数阈值物流费')
    const multiple = byTestId('omp-pricing-freight-pipeline-multiple-threshold-input')
    expect(multiple.querySelector('input')?.value).toBe('2')
    expect(
      document.body.querySelector('[data-testid="omp-pricing-freight-pipeline-fallback-hint"]'),
    ).toBeNull()
    const step = byTestId('omp-pricing-freight-pipeline-carry-step-select')
    expect(step.textContent).toContain('0.1')
  })
})
