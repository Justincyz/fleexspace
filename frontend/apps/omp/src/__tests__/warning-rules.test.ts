import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { MOCK_WARNING_WEBHOOK_TARGET } from '@fleex/shared'
import WarningRulesView from '../views/WarningRulesView.vue'
import { mountPage } from './helpers'

/**
 * OMP 预警设置页 · mock 模式（P0009 / 规格 §10.3 / 契约 OMP v1.0.16）：
 * 种子规则呈现（提醒方式/条件摘要/webhook 掩码回显）、新建/编辑弹窗本地
 * 同源校验原文、编辑留空 = 不改与切系统提示清空地址、启停、测试推送本地
 * 模拟口径、删除确认。real 模式见 warning-rules-real-api.test.ts。
 */

afterEach(() => {
  document.body.innerHTML = ''
})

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

async function setInputValue(testId: string, value: string) {
  const host = byTestId(testId)
  const input = (host.tagName === 'INPUT' ? host : host.querySelector('input')) as HTMLInputElement
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  await settle()
}

async function checkCondition(code: string) {
  byTestId(`omp-warning-rules-cond-${code}`).click()
  await settle()
}

async function chooseRemindType(label: string) {
  const radio = [...document.body.querySelectorAll<HTMLElement>('.el-radio')].find((el) =>
    el.textContent?.includes(label),
  )
  if (!radio) throw new Error(`未找到单选项：${label}`)
  radio.click()
  await settle()
}

function bodyButton(text: string): HTMLButtonElement {
  const box = document.body.querySelector('.el-message-box')
  const scope = box ?? document.body
  const btn = [...scope.querySelectorAll('button')].find((b) => b.textContent?.trim() === text)
  if (!btn) throw new Error(`未找到按钮：${text}`)
  return btn as HTMLButtonElement
}

async function settleLong() {
  await settle()
  await new Promise((resolve) => setTimeout(resolve, 200))
  await settle()
}

describe('OMP 预警设置页 · mock 模式', () => {
  it('种子四规则呈现：方式/条件摘要/webhook 掩码 + 长度、停用规则开关关闭', async () => {
    const wrapper = await mountPage(WarningRulesView)
    const text = wrapper.text()
    expect(text).toContain('入库超时与差异预警')
    expect(text).toContain('出库超时群推送')
    expect(text).toContain('中转滞留预警')
    expect(text).toContain('波次拣货超时预警')
    expect(text).toContain('波次单拣货超时（>2 小时）')
    expect(text).toContain('系统提示')
    expect(text).toContain('外部群聊推送（企业微信）')
    expect(text).toContain('入库上架超时（>24 小时）、入库差异异常')
    expect(text).toContain(`********（长度 ${MOCK_WARNING_WEBHOOK_TARGET.length}）`)
    expect(text).toContain('系统内提示')
    const enabledSwitch = byTestId('omp-warning-rules-row-enabled-3')
    expect(enabledSwitch.classList.contains('is-checked')).toBe(false)
    expect(byTestId('omp-warning-rules-row-enabled-1').classList.contains('is-checked')).toBe(true)
    // 明文地址永不出现在页面上
    expect(document.body.textContent).not.toContain('mock-key-0001')
  })

  it('新建系统提示规则：勾选事件型条件保存后入列表', async () => {
    const wrapper = await mountPage(WarningRulesView)
    byTestId('omp-warning-rules-create').click()
    await settle()
    await setInputValue('omp-warning-rules-name-input', '破损异常提示')
    await checkCondition('INBOUND_DAMAGE')
    byTestId('omp-warning-rules-dialog-confirm').click()
    await settle()
    expect(wrapper.text()).toContain('破损异常提示')
    expect(wrapper.text()).toContain('入库破损异常')
    expect(maybeTestId('omp-warning-rules-dialog-error')).toBeNull()
  })

  it('新建校验原文：无条件 / 阈值缺失 / webhook 未填地址逐条明示', async () => {
    await mountPage(WarningRulesView)
    byTestId('omp-warning-rules-create').click()
    await settle()
    await setInputValue('omp-warning-rules-name-input', '校验规则')
    byTestId('omp-warning-rules-dialog-confirm').click()
    await settle()
    expect(byTestId('omp-warning-rules-dialog-error').textContent).toContain('推送条件不能为空')

    await checkCondition('INBOUND_PUTAWAY_TIMEOUT')
    byTestId('omp-warning-rules-dialog-confirm').click()
    await settle()
    expect(byTestId('omp-warning-rules-dialog-error').textContent).toContain(
      '条件「入库上架超时」须填写大于 0 的超时小时阈值',
    )

    await setInputValue('omp-warning-rules-cond-hours-INBOUND_PUTAWAY_TIMEOUT', '12')
    await chooseRemindType('外部群聊推送')
    byTestId('omp-warning-rules-dialog-confirm').click()
    await settle()
    expect(byTestId('omp-warning-rules-dialog-error').textContent).toContain(
      '外部群聊推送须填写 webhook 地址',
    )

    await setInputValue(
      'omp-warning-rules-target-input',
      'https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=new-key',
    )
    byTestId('omp-warning-rules-dialog-confirm').click()
    await settle()
    expect(document.body.textContent).toContain('校验规则')
    expect(document.body.textContent).not.toContain('new-key')
  })

  it('编辑：地址留空 = 不改（掩码长度不变）；切系统提示保存后地址清空', async () => {
    const wrapper = await mountPage(WarningRulesView)
    byTestId('omp-warning-rules-row-edit-2').click()
    await settle()
    const state = byTestId('omp-warning-rules-target-state')
    expect(state.textContent).toContain('已设置 ********')
    expect(state.textContent).toContain('留空 = 不修改现有地址')
    await setInputValue('omp-warning-rules-name-input', '出库超时群推送·改')
    byTestId('omp-warning-rules-dialog-confirm').click()
    await settle()
    expect(wrapper.text()).toContain('出库超时群推送·改')
    expect(wrapper.text()).toContain(`********（长度 ${MOCK_WARNING_WEBHOOK_TARGET.length}）`)

    byTestId('omp-warning-rules-row-edit-2').click()
    await settle()
    await chooseRemindType('系统提示')
    byTestId('omp-warning-rules-dialog-confirm').click()
    await settle()
    expect(wrapper.text()).toContain('系统内提示')
    expect(wrapper.text()).not.toContain('********')
  })

  it('启停开关：停用规则开启后开关置开', async () => {
    await mountPage(WarningRulesView)
    const sw = byTestId('omp-warning-rules-row-enabled-3')
    expect(sw.classList.contains('is-checked')).toBe(false)
    sw.click()
    await settle()
    expect(byTestId('omp-warning-rules-row-enabled-3').classList.contains('is-checked')).toBe(true)
  })

  it('测试推送：系统提示生成测试消息结果明示；webhook 本地模拟成功', async () => {
    await mountPage(WarningRulesView)
    byTestId('omp-warning-rules-row-test-1').click()
    await settle()
    const result = byTestId('omp-warning-rules-test-result')
    expect(result.textContent).toContain('测试消息已入预警队列')
    expect(result.textContent).toContain('消息 #9001')
    byTestId('omp-warning-rules-row-test-2').click()
    await settle()
    expect(byTestId('omp-warning-rules-test-result').textContent).toContain('测试推送成功')
  })

  it('删除取消路：点取消规则保留', async () => {
    const wrapper = await mountPage(WarningRulesView)
    byTestId('omp-warning-rules-row-delete-3').click()
    await settle()
    bodyButton('Cancel').click()
    await settleLong()
    expect(wrapper.text()).toContain('中转滞留预警')
  })

  it('删除确认路：点确认行消失', async () => {
    const wrapper = await mountPage(WarningRulesView)
    byTestId('omp-warning-rules-row-delete-3').click()
    await settle()
    bodyButton('OK').click()
    await settleLong()
    expect(wrapper.text()).not.toContain('中转滞留预警')
  })
})
