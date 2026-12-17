import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import TransshipmentView from '../views/TransshipmentView.vue'
import { session } from '../session'
import { mountPage, seedSession } from './helpers'

/**
 * 转运页面接线包 · OMS 转运单页 mock 模式测试：种子三单（部分收货/已收齐/
 * 已关单）按本客户呈现、状态本地筛选、详情留痕与计费留痕保形；建单走 shared
 * 本地规则——FBA 无附件拦截文案与后端逐字一致，OTHER 建单成功入列。
 */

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

function setInputValue(container: HTMLElement, value: string) {
  // el-input 的 testid 落在 input 本体、el-input-number 落在外层容器，两种落点都兼容
  const input = (
    container.tagName === 'INPUT' ? container : container.querySelector('input')
  ) as HTMLInputElement
  const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!
  setter.call(input, value)
  input.dispatchEvent(new Event('input', { bubbles: true }))
  input.dispatchEvent(new Event('change', { bubbles: true }))
}

async function pickSelectOption(selectTestId: string, optionText: string) {
  byTestId(selectTestId).click()
  await settle()
  // 同页多个 el-select 的下拉都会留在 body DOM 里：取最后一个匹配项（最后打开的下拉排在最后）
  const matches = Array.from(document.body.querySelectorAll('.el-select-dropdown__item')).filter(
    (o) => o.textContent?.includes(optionText),
  )
  const item = matches[matches.length - 1]
  if (!item) throw new Error(`未找到下拉选项：${optionText}`)
  ;(item as HTMLElement).click()
  await settle()
}

afterEach(() => {
  document.body.innerHTML = ''
})

describe('OMS 转运单页 · mock 模式', () => {
  it('种子三单呈现与状态筛选；详情含逐箱与计费留痕', async () => {
    seedSession()
    const wrapper = await mountPage(TransshipmentView)
    const table = () => wrapper.find('[data-testid="oms-transshipment-table"]').text()
    expect(table()).toContain('TOO2612070001')
    expect(table()).toContain('TOO2612070002')
    expect(table()).toContain('TOO2612070003')
    await pickSelectOption('oms-transshipment-status-filter', '已转运')
    expect(table()).toContain('TOO2612070003')
    expect(table()).not.toContain('TOO2612070001')
    byTestId('oms-transshipment-row-detail-TOO2612070003').click()
    await settle()
    const drawer = byTestId('oms-transshipment-detail-drawer')
    expect(drawer.textContent).toContain('箱重(kg)=1.814,27.216; 散箱出库=2箱; 实际换标件数=4')
    expect(drawer.textContent).toContain('出库')
  })

  it('建单本地规则：FBA 无附件拦截原文；OTHER 建单成功入列', async () => {
    seedSession()
    const wrapper = await mountPage(TransshipmentView)
    byTestId('oms-transshipment-create').click()
    await settle()
    await pickSelectOption('oms-transshipment-create-line-product-0', 'MUSETESTSKU01')
    setInputValue(byTestId('oms-transshipment-create-line-weights-0'), '2.5')
    await pickSelectOption('oms-transshipment-create-destination-select', 'FBA')
    byTestId('oms-transshipment-create-confirm').click()
    await settle()
    expect(byTestId('oms-transshipment-create-error').textContent).toContain(
      '转运目的地为 FBA 时必须先上传附件（装箱单/标签），无附件不可建单',
    )
    await pickSelectOption('oms-transshipment-create-destination-select', 'OTHER 其他')
    byTestId('oms-transshipment-create-confirm').click()
    await settle()
    expect(wrapper.find('[data-testid="oms-transshipment-table"]').text()).toContain('待收货')
  })

  it('建单门（mock）：本地口径不变——子账号无授权收起；目录子孙覆盖 / 菜单码直命中后出现', async () => {
    // mock 腿仍按 /me 权限集 + 本地对应表判定（real 改读装配菜单集不影响本腿）
    seedSession({ account: 'submock01' })
    session.result!.profile.accountType = 'customer_sub'
    session.result!.permissions = []
    const denied = await mountPage(TransshipmentView)
    expect(denied.find('[data-testid="oms-transshipment-create"]').exists()).toBe(false)
    expect(denied.find('[data-testid="oms-transshipment-forbidden"]').exists()).toBe(true) // D0019 B16③ 整页收起
    expect(denied.find('[data-testid="oms-transshipment-table"]').exists()).toBe(false)
    denied.unmount()

    seedSession({ account: 'submock02' })
    session.result!.profile.accountType = 'customer_sub'
    session.result!.permissions = ['OMS-3.1.5']
    const granted = await mountPage(TransshipmentView)
    expect(granted.find('[data-testid="oms-transshipment-create"]').exists()).toBe(true)
    granted.unmount()

    seedSession({ account: 'submock03' })
    session.result!.profile.accountType = 'customer_sub'
    session.result!.permissions = ['oms.transshipment']
    const direct = await mountPage(TransshipmentView)
    expect(direct.find('[data-testid="oms-transshipment-create"]').exists()).toBe(true)
  })
})
