import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { getMockResponsibilityState, resetMockResponsibilityState } from '@fleex/shared'
import CustomerView from '../views/CustomerView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * P0011 客户负责员工面 mock 模式：负责员工列/未绑定显式、未绑定与按负责员工
 * 筛选、绑/改绑/解绑、本人不得自解绑门控。种子绑定 5PAE001→omp.ops、
 * 5PAE002→admin，其余未绑定。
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

async function chooseSelectOption(testId: string, label: string) {
  const host = byTestId(testId)
  const input = host.querySelector('input') as HTMLElement | null
  ;(input ?? host).click()
  await settle()
  await new Promise((resolve) => setTimeout(resolve, 150))
  await settle()
  const controls = input?.getAttribute('aria-controls')
  const scope = controls ? (document.getElementById(controls) ?? document.body) : document.body
  const item = [...scope.querySelectorAll<HTMLElement>('.el-select-dropdown__item')].find(
    (el) => el.textContent?.trim() === label,
  )
  if (!item) throw new Error(`未找到下拉选项：${label}`)
  item.click()
  await settle()
}

function seedSessionAs(account: string, displayName: string) {
  seedSession({
    profile: {
      account,
      displayName,
      email: '',
      phone: '',
      roleName: '',
      accountType: 'employee',
    },
  })
}

beforeEach(() => {
  resetMockResponsibilityState()
  seedSessionAs('admin', '平台管理员')
})

afterEach(() => {
  document.body.innerHTML = ''
})

describe('P0011 客户负责员工列与筛选 mock', () => {
  it('负责员工列呈现绑定与未绑定显式状态', async () => {
    const wrapper = await mountPage(CustomerView)
    await settle()
    const table = byTestId('omp-customer-table').textContent ?? ''
    expect(table).toContain('负责员工')
    expect(table).toContain('运营专员（omp.ops）')
    expect(table).toContain('未绑定')
    expect(wrapper.text()).toContain('5PAE003')
  })

  it('未绑定筛选仅剩未绑定客户；按负责员工筛选命中其名下', async () => {
    await mountPage(CustomerView)
    await settle()
    byTestId('omp-customer-unbound-only').click()
    await settle()
    let table = byTestId('omp-customer-table').textContent ?? ''
    expect(table).toContain('5PAE003')
    expect(table).not.toContain('5PAE001')
    byTestId('omp-customer-unbound-only').click()
    await settle()
    await chooseSelectOption('omp-customer-responsible-filter', '运营专员（omp.ops）')
    await settle()
    table = byTestId('omp-customer-table').textContent ?? ''
    expect(table).toContain('5PAE001')
    expect(table).not.toContain('5PAE002')
  })
})

describe('P0011 客户绑定维护 mock', () => {
  it('管理员绑定未绑定客户、改绑、解绑全链', async () => {
    await mountPage(CustomerView)
    await settle()
    byTestId('omp-customer-row-responsible-5PAE003').click()
    await settle()
    expect(byTestId('omp-customer-binding-current').textContent).toContain('未绑定')
    // 候选只列能看见该客户的启用员工：omp.ops 可见客户仅 5PAE001，不在候选
    await chooseSelectOption('omp-customer-binding-target-select', '仓库员工（musetestwms）')
    byTestId('omp-customer-binding-dialog-confirm').click()
    await settle()
    expect(getMockResponsibilityState().bindings.find((b) => b.customerId === 3)?.employeeId).toBe(
      3,
    )
    // 改绑给 admin
    byTestId('omp-customer-row-responsible-5PAE003').click()
    await settle()
    await chooseSelectOption('omp-customer-binding-target-select', '平台管理员（admin）')
    byTestId('omp-customer-binding-dialog-confirm').click()
    await settle()
    expect(getMockResponsibilityState().bindings.find((b) => b.customerId === 3)?.employeeId).toBe(
      1,
    )
    // 解绑：admin 本人是负责员工亦不得自解绑，换客户管理员 omp.ops 操作
    seedSessionAs('omp.ops', '运营专员')
    byTestId('omp-customer-row-responsible-5PAE003').click()
    await settle()
    byTestId('omp-customer-binding-unbind').click()
    await settle()
    expect(getMockResponsibilityState().bindings.find((b) => b.customerId === 3)).toBeUndefined()
  })

  it('负责员工本人不得自解绑：解绑按钮禁用且提示在位', async () => {
    seedSessionAs('omp.ops', '运营专员')
    await mountPage(CustomerView)
    await settle()
    byTestId('omp-customer-row-responsible-5PAE001').click()
    await settle()
    const dialog = byTestId('omp-customer-binding-dialog')
    expect(dialog.textContent).toContain('不得自行解绑')
    const unbind = byTestId('omp-customer-binding-unbind') as HTMLButtonElement
    expect(unbind.disabled).toBe(true)
  })

  it('无关员工无维护权限：确认禁用且提示在位', async () => {
    seedSessionAs('musetestwms', '仓库员工')
    await mountPage(CustomerView)
    await settle()
    byTestId('omp-customer-row-responsible-5PAE003').click()
    await settle()
    const dialog = byTestId('omp-customer-binding-dialog')
    expect(dialog.textContent).toContain('无维护权限')
    const confirm = byTestId('omp-customer-binding-dialog-confirm') as HTMLButtonElement
    expect(confirm.disabled).toBe(true)
  })
})
