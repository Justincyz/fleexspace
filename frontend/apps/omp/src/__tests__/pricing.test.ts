import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import PricingView from '../views/PricingView.vue'
import LogisticsView from '../views/LogisticsView.vue'
import FreightSetupView from '../views/FreightSetupView.vue'
import { mountPage } from './helpers'

afterEach(() => {
  document.body.innerHTML = ''
})

function bodyButton(text: string): HTMLButtonElement {
  const btn = Array.from(document.body.querySelectorAll('button')).find(
    (b) => b.textContent?.trim() === text,
  )
  if (!btn) throw new Error(`未找到按钮：${text}`)
  return btn as HTMLButtonElement
}

async function settle() {
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 100))
  await nextTick()
}

describe('OMP 报价设置（第 2 波 #15）', () => {
  it('方案列表渲染应收/应付方案，类型筛选含应付成本方案', async () => {
    const wrapper = await mountPage(PricingView, { tab: 'plans' })
    const text = wrapper.text()
    expect(text).toContain('QS26112100')
    expect(text).toContain('QS26112400')
    expect(text).toContain('QS26112101')
    expect(text).toContain('应付')
  })

  it('计费项列表：JDT-订单处理费显示渠道清单而非全部渠道', async () => {
    const wrapper = await mountPage(PricingView, { tab: 'fees' })
    const text = wrapper.text()
    expect(text).toContain('JDT-订单处理费')
    expect(text).toContain('MUSETEST-JDT-USPS')
    expect(text).toContain('出库处理费（鲸达通口径）')
    expect(text).toContain('全部渠道')
  })

  it('F14：新建费用项清空适用渠道保存被拦截并提示后端原文「适用渠道不能为空」', async () => {
    const wrapper = await mountPage(PricingView, { tab: 'fees' })
    bodyButton('新建费用项').click()
    await settle()
    // 名称填好，单独把「全部渠道」取消且不选任何渠道 → 适用渠道为空
    const nameInput = document.body.querySelector<HTMLInputElement>(
      '.el-dialog .el-form-item input',
    )
    if (!nameInput) throw new Error('未找到名称输入框')
    nameInput.value = '测试费用项'
    nameInput.dispatchEvent(new Event('input', { bubbles: true }))
    const checkbox = document.body.querySelector<HTMLInputElement>('.el-dialog .el-checkbox input')
    if (!checkbox) throw new Error('未找到全部渠道勾选框')
    checkbox.click()
    await settle()
    bodyButton('保存').click()
    await settle()
    const message = document.body.querySelector('.el-message')?.textContent ?? ''
    expect(message).toContain('适用渠道不能为空')
    expect(message).toContain('ALL_CHANNELS')
    // 弹窗保持打开（未落库）
    expect(document.body.querySelector('.el-dialog')).not.toBeNull()
    expect(wrapper.text()).not.toContain('测试费用项')
  })

  it('物流费页签：模板变更过的物流费呈未同步并有一键同步入口（TC-WP08-009）', async () => {
    const wrapper = await mountPage(PricingView, { tab: 'freight' })
    const text = wrapper.text()
    expect(text).toContain('模板已变更未同步')
    expect(text).toContain('一键同步')
    expect(text).toContain('公式型')
    expect(text).toContain('首续重')
  })
})

async function pickDialogSelectOption(selectTestId: string, text: string) {
  const select = document.body.querySelector(`[data-testid="${selectTestId}"]`)
  if (!select) throw new Error(`未找到下拉 ${selectTestId}`)
  select.dispatchEvent(new MouseEvent('mousedown', { bubbles: true }))
  select.dispatchEvent(new MouseEvent('click', { bubbles: true }))
  await settle()
  const dropdownId = select.getAttribute('aria-controls')
  const scope: ParentNode = dropdownId
    ? (document.getElementById(dropdownId) ?? document.body)
    : document.body
  const item = [...scope.querySelectorAll('.el-select-dropdown__item')].find((el) =>
    el.textContent?.includes(text),
  )
  if (!item) throw new Error(`下拉 ${selectTestId} 未找到选项「${text}」`)
  ;(item as HTMLElement).dispatchEvent(new MouseEvent('click', { bubbles: true }))
  await settle()
}

describe('OMP 费用项 · dispositionAction（处置簇接线包 2026-12-08，D0010）', () => {
  it('列表回显：退件次品弃置费呈 DISPOSITION_QTY 与计费动作标识 DISPOSED_QTY', async () => {
    const wrapper = await mountPage(PricingView, { tab: 'fees' })
    const text = wrapper.text()
    expect(text).toContain('退件次品弃置费')
    expect(text).toContain('DISPOSITION_QTY')
    expect(text).toContain('DISPOSED_QTY')
  })

  it('编辑面：选 DISPOSITION_QTY 才出现动作标识输入；缺失保存回后端原文拦截，填齐后落库回显', async () => {
    const wrapper = await mountPage(PricingView, { tab: 'fees' })
    bodyButton('新建费用项').click()
    await settle()
    // 未选 DISPOSITION_QTY 时无动作标识输入
    expect(
      document.body.querySelector('[data-testid="omp-pricing-fee-disposition-action-input"]'),
    ).toBeNull()
    const nameInput = document.body.querySelector<HTMLInputElement>(
      '.el-dialog .el-form-item input',
    )
    if (!nameInput) throw new Error('未找到名称输入框')
    nameInput.value = '退件返修处理费'
    nameInput.dispatchEvent(new Event('input', { bubbles: true }))
    await pickDialogSelectOption(
      'omp-pricing-fee-billing-variable-select',
      '按处置状态件数（DISPOSITION_QTY）',
    )
    const actionInput = document.body.querySelector<HTMLInputElement>(
      '[data-testid="omp-pricing-fee-disposition-action-input"]',
    )
    if (!actionInput) throw new Error('DISPOSITION_QTY 下未出现计费动作标识输入')
    bodyButton('保存').click()
    await settle()
    const message = document.body.querySelector('.el-message')?.textContent ?? ''
    expect(message).toContain(
      '费用项「退件返修处理费」按处置状态计费（DISPOSITION_QTY）必须指定计费动作标识 dispositionAction',
    )
    expect(document.body.querySelector('.el-dialog')).not.toBeNull()
    actionInput.value = 'REPAIR_QTY'
    actionInput.dispatchEvent(new Event('input', { bubbles: true }))
    await settle()
    bodyButton('保存').click()
    await settle()
    expect(wrapper.text()).toContain('退件返修处理费')
    expect(wrapper.text()).toContain('REPAIR_QTY')
  })
})

describe('OMP 费用项 · 条件编辑面（条件编辑面对齐包 2026-12-09，后端 Field/算子/值模型）', () => {
  async function openCreateDialog(wrapper: Awaited<ReturnType<typeof mountPage>>) {
    bodyButton('新建费用项').click()
    await settle()
    const nameInput = document.body.querySelector<HTMLInputElement>(
      '.el-dialog .el-form-item input',
    )
    if (!nameInput) throw new Error('未找到名称输入框')
    return { wrapper, nameInput }
  }

  function setName(input: HTMLInputElement, value: string) {
    input.value = value
    input.dispatchEvent(new Event('input', { bubbles: true }))
  }

  it('★ TC-WP07-011：条件选「柜号 CONTAINER_NO」→ 保存被死规则后端原文拦截', async () => {
    const wrapper = await mountPage(PricingView, { tab: 'fees' })
    const { nameInput } = await openCreateDialog(wrapper)
    setName(nameInput, '柜号条件费')
    await wrapper.find('[data-testid="omp-pricing-fee-rule-0-condition-add"]').trigger('click')
    await settle()
    await pickDialogSelectOption('omp-pricing-fee-rule-0-condition-field-0', '柜号（CONTAINER_NO）')
    await wrapper
      .find('[data-testid="omp-pricing-fee-rule-0-condition-value-0"]')
      .setValue('MSKU1234567')
    await settle()
    bodyButton('保存').click()
    await settle()
    const message = document.body.querySelector('.el-message')?.textContent ?? ''
    expect(message).toContain('CONTAINER_NO')
    expect(message).toContain('死规则')
    expect(document.body.querySelector('.el-dialog')).not.toBeNull()
    expect(wrapper.text()).not.toContain('柜号条件费')
  })

  it('条件三段组装落库：渠道代码 EQ 条件保存后列表呈条件摘要与分档', async () => {
    const wrapper = await mountPage(PricingView, { tab: 'fees' })
    const { nameInput } = await openCreateDialog(wrapper)
    setName(nameInput, '渠道条件费')
    await wrapper.find('[data-testid="omp-pricing-fee-rule-0-condition-add"]').trigger('click')
    await settle()
    await pickDialogSelectOption(
      'omp-pricing-fee-rule-0-condition-field-0',
      '物流渠道代码（CHANNEL_CODE）',
    )
    await wrapper
      .find('[data-testid="omp-pricing-fee-rule-0-condition-value-0"]')
      .setValue('MUSETEST-JDT-USPS')
    await settle()
    bodyButton('保存').click()
    await settle()
    expect(wrapper.text()).toContain('渠道条件费')
    expect(wrapper.text()).toContain('物流渠道代码 等于 MUSETEST-JDT-USPS')
  })

  it('编辑回读（mock）：整柜卸货费的回读规则逐字段呈现于编辑面（条件两段 + 分档）', async () => {
    const wrapper = await mountPage(PricingView, { tab: 'fees' })
    const row = wrapper.findAll('tr').find((tr) => tr.text().includes('整柜卸货费'))
    if (!row) throw new Error('未找到整柜卸货费行')
    await row.find('button').trigger('click')
    await settle()
    // 两条条件行齐备（ARRIVAL_TYPE + CONTAINER_NO），值原文呈现
    const value0 = document.body.querySelector<HTMLInputElement>(
      '[data-testid="omp-pricing-fee-rule-0-condition-value-0"]',
    )
    const value1 = document.body.querySelector<HTMLInputElement>(
      '[data-testid="omp-pricing-fee-rule-0-condition-value-1"]',
    )
    expect(value0?.value).toBe('FCL_40HQ')
    expect(value1?.value).toBe('MSKU1234567')
    const price = document.body.querySelector<HTMLInputElement>(
      '[data-testid="omp-pricing-fee-rule-0-tier-price-0"] input',
    )
    expect(price?.value).toBe('150')
  })
})

describe('OMP 费用项 · 五标量编辑面（标量字段编辑面补齐包 2026-12-10）', () => {
  function scalarInput(testid: string): HTMLInputElement {
    const input = document.body.querySelector<HTMLInputElement>(`[data-testid="${testid}"] input`)
    if (!input) throw new Error(`未找到标量输入 ${testid}`)
    return input
  }

  function setScalar(testid: string, value: string) {
    const input = scalarInput(testid)
    input.value = value
    input.dispatchEvent(new Event('input', { bubbles: true }))
    input.dispatchEvent(new Event('change', { bubbles: true }))
  }

  async function openEditForRow(wrapper: Awaited<ReturnType<typeof mountPage>>, name: string) {
    const row = wrapper.findAll('tr').find((tr) => tr.text().includes(name))
    if (!row) throw new Error(`未找到费用项行：${name}`)
    await row.find('button').trigger('click')
    await settle()
  }

  it('新建面五控件齐备：可空四字段空态占位明示可空语义、freeQty 默认 0', async () => {
    await mountPage(PricingView, { tab: 'fees' })
    bodyButton('新建费用项').click()
    await settle()
    expect(scalarInput('omp-pricing-fee-free-qty-input').value).toBe('0')
    expect(scalarInput('omp-pricing-fee-dim-divisor-input').value).toBe('')
    expect(scalarInput('omp-pricing-fee-dim-divisor-input').placeholder).toContain('5000')
    expect(scalarInput('omp-pricing-fee-box-weight-limit-input').value).toBe('')
    expect(scalarInput('omp-pricing-fee-box-weight-limit-input').placeholder).toContain('未设置')
    expect(scalarInput('omp-pricing-fee-min-charge-input').value).toBe('')
    expect(scalarInput('omp-pricing-fee-min-charge-input').placeholder).toContain('不设下限')
    expect(scalarInput('omp-pricing-fee-max-charge-input').value).toBe('')
    expect(scalarInput('omp-pricing-fee-max-charge-input').placeholder).toContain('不设上限')
  })

  it('UI 编辑路径往返保真：新建填五值保存 → 再编辑逐项回读一致', async () => {
    const wrapper = await mountPage(PricingView, { tab: 'fees' })
    bodyButton('新建费用项').click()
    await settle()
    const nameInput = document.body.querySelector<HTMLInputElement>(
      '.el-dialog .el-form-item input',
    )
    if (!nameInput) throw new Error('未找到名称输入框')
    nameInput.value = '标量往返费'
    nameInput.dispatchEvent(new Event('input', { bubbles: true }))
    setScalar('omp-pricing-fee-free-qty-input', '2')
    setScalar('omp-pricing-fee-dim-divisor-input', '6000')
    setScalar('omp-pricing-fee-box-weight-limit-input', '50')
    setScalar('omp-pricing-fee-min-charge-input', '1.5')
    setScalar('omp-pricing-fee-max-charge-input', '99')
    await settle()
    bodyButton('保存').click()
    await settle()
    expect(wrapper.text()).toContain('标量往返费')
    await openEditForRow(wrapper, '标量往返费')
    expect(scalarInput('omp-pricing-fee-free-qty-input').value).toBe('2')
    expect(scalarInput('omp-pricing-fee-dim-divisor-input').value).toBe('6000')
    expect(scalarInput('omp-pricing-fee-box-weight-limit-input').value).toBe('50')
    expect(scalarInput('omp-pricing-fee-min-charge-input').value).toBe('1.5')
    expect(scalarInput('omp-pricing-fee-max-charge-input').value).toBe('99')
  })

  it('清空语义：可空字段清空保存后回读为空（null）；freeQty 清空归 0（后端缺省口径）', async () => {
    const wrapper = await mountPage(PricingView, { tab: 'fees' })
    bodyButton('新建费用项').click()
    await settle()
    const nameInput = document.body.querySelector<HTMLInputElement>(
      '.el-dialog .el-form-item input',
    )
    if (!nameInput) throw new Error('未找到名称输入框')
    nameInput.value = '标量清空费'
    nameInput.dispatchEvent(new Event('input', { bubbles: true }))
    setScalar('omp-pricing-fee-free-qty-input', '3')
    setScalar('omp-pricing-fee-min-charge-input', '1.5')
    setScalar('omp-pricing-fee-dim-divisor-input', '6000')
    await settle()
    bodyButton('保存').click()
    await settle()
    expect(wrapper.text()).toContain('标量清空费')
    await openEditForRow(wrapper, '标量清空费')
    setScalar('omp-pricing-fee-free-qty-input', '')
    setScalar('omp-pricing-fee-min-charge-input', '')
    setScalar('omp-pricing-fee-dim-divisor-input', '')
    await settle()
    bodyButton('保存').click()
    await settle()
    await openEditForRow(wrapper, '标量清空费')
    expect(scalarInput('omp-pricing-fee-free-qty-input').value).toBe('0')
    expect(scalarInput('omp-pricing-fee-min-charge-input').value).toBe('')
    expect(scalarInput('omp-pricing-fee-dim-divisor-input').value).toBe('')
  })
})

describe('OMP 物流管理（第 2 波 #13）', () => {
  it('渠道列表渲染 8 个渠道与绑仓/绑物流费', async () => {
    const wrapper = await mountPage(LogisticsView, { tab: 'channels' })
    const text = wrapper.text()
    expect(text).toContain('MUSETEST-JDT-USPS')
    expect(text).toContain('无需物流服务')
    expect(text).toContain('上传物流面单')
    expect(text).toContain('MUSETEST-总方案物流费')
    expect(text).toContain('MUSEZIYING')
  })

  it('物流商页签渲染三家物流商', async () => {
    const wrapper = await mountPage(LogisticsView, { tab: 'carriers' })
    const text = wrapper.text()
    expect(text).toContain('MUSETEST-鲸达通')
    expect(text).toContain('辰狮')
    expect(text).toContain('云途')
  })
})

describe('OMP 运费设置（第 2 波 #14）', () => {
  it('燃油规则渲染固定/外挂两类与基数口径', async () => {
    const wrapper = await mountPage(FreightSetupView, { tab: 'fuel' })
    const text = wrapper.text()
    expect(text).toContain('JDT-FedEx燃油附加费')
    expect(text).toContain('外挂费率')
    expect(text).toContain('运费（含附加费）')
  })

  it('分区规则渲染鲸达通方案与哨兵段', async () => {
    const wrapper = await mountPage(FreightSetupView, { tab: 'zones' })
    expect(wrapper.text()).toContain('MUSETEST分区')
  })

  it('运费模板渲染段表（导入式，无手工加行按钮）', async () => {
    const wrapper = await mountPage(FreightSetupView, { tab: 'templates' })
    const text = wrapper.text()
    expect(text).toContain('MUSETEST物流费模板')
    expect(text).toContain('导入段表')
    // 模板为导入式：不存在手工加行/新增段按钮（断言按钮而非注记文本，避免恒真空转）
    const buttons = wrapper.findAll('button').map((b) => b.text())
    expect(buttons.some((t) => t.includes('加行') || t.includes('新增段'))).toBe(false)
  })
})
