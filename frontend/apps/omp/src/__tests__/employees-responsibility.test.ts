import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { getMockResponsibilityState, resetMockResponsibilityState } from '@fleex/shared'
import EmployeesView from '../views/EmployeesView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * P0011 员工责任面 mock 模式：上级列/绑定数/下属数/兜底标记、未设上级与按上级
 * 筛选、上级选择器环路回错、停用预览两步（转交/拦截/去扩范围）、紧急停用
 * 真空待办出清、兜底指定。判定走 shared 责任引擎（与后端同语义）。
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

function seedAdminSession() {
  seedSession({
    profile: {
      account: 'admin',
      displayName: '平台管理员',
      email: '',
      phone: '',
      roleName: '超级管理员',
      accountType: 'employee',
    },
  })
}

beforeEach(() => {
  resetMockResponsibilityState()
  seedAdminSession()
})

afterEach(() => {
  document.body.innerHTML = ''
})

describe('P0011 员工面 mock 呈现与筛选', () => {
  it('上级列/绑定客户数/直属下属数/兜底标记呈现', async () => {
    const wrapper = await mountPage(EmployeesView)
    await settle()
    const text = wrapper.text()
    expect(text).toContain('兜底责任管理员')
    expect(text).toContain('平台管理员（admin）')
    const table = byTestId('omp-employees-table').textContent ?? ''
    // omp.ops 上级 admin、绑定 1、下属 1（museteststaff）
    expect(table).toContain('omp.ops')
    expect(table).toContain('未设上级') // admin 顶层
    expect(table).toContain('兜底')
  })

  it('未设上级筛选仅剩 admin；按上级筛选仅剩直属下属', async () => {
    const wrapper = await mountPage(EmployeesView)
    await settle()
    byTestId('omp-employees-without-superior').click()
    byTestId('omp-employees-search').click()
    await settle()
    expect(wrapper.find('[data-testid="omp-employees-pagination"]').text()).toContain('1')
    byTestId('omp-employees-reset').click()
    await settle()
    await chooseSelectOption('omp-employees-superior-filter', '平台管理员（admin）')
    byTestId('omp-employees-search').click()
    await settle()
    const table = byTestId('omp-employees-table').textContent ?? ''
    expect(table).toContain('omp.ops')
    expect(table).toContain('musetestwms')
    expect(wrapper.find('[data-testid="omp-employees-pagination"]').text()).toContain('2')
  })

  it('兜底指定：改指定 musetestwms 后标记迁移', async () => {
    await mountPage(EmployeesView)
    await settle()
    await chooseSelectOption('omp-employees-fallback-select', '仓库员工（musetestwms）')
    byTestId('omp-employees-fallback-save').click()
    await settle()
    expect(getMockResponsibilityState().fallbackEmployeeId).toBe(3)
    expect(document.body.textContent).toContain('仓库员工（musetestwms）')
  })
})

describe('P0011 上级选择器', () => {
  it('编辑员工改上级生效；指派下属成环回错原文且不落值', async () => {
    // museteststaff 已停用不在候选；挂载前启用再验成环
    getMockResponsibilityState().employees.find((e) => e.id === 4)!.status = 'ENABLED'
    await mountPage(EmployeesView)
    await settle()
    byTestId('omp-employees-row-edit-omp.ops').click()
    await settle()
    await chooseSelectOption('omp-employees-superior-select', '已停用员工（museteststaff）')
    byTestId('omp-employees-dialog-confirm').click()
    await settle()
    expect(byTestId('omp-employees-dialog-error').textContent).toContain('不可将下属设为上级')
    expect(getMockResponsibilityState().employees.find((e) => e.id === 2)?.superiorEmployeeId).toBe(
      1,
    )
    // 改指 musetestwms 合法生效
    await chooseSelectOption('omp-employees-superior-select', '仓库员工（musetestwms）')
    byTestId('omp-employees-dialog-confirm').click()
    await settle()
    expect(getMockResponsibilityState().employees.find((e) => e.id === 2)?.superiorEmployeeId).toBe(
      3,
    )
  })
})

describe('P0011 停用预览两步 mock', () => {
  it('预览呈现绑定清单/在途/解析链，确认整批转交至上级并汇总', async () => {
    await mountPage(EmployeesView)
    await settle()
    byTestId('omp-employees-row-disable-omp.ops').click()
    await settle()
    const dialog = byTestId('omp-employees-disable-preview-dialog')
    expect(dialog.textContent).toContain('绑定客户 1 个')
    expect(dialog.textContent).toContain('在途单据 3 张')
    expect(dialog.textContent).toContain('直接上级 admin')
    expect(dialog.textContent).toContain('5PAE001')
    const confirm = byTestId('omp-employees-disable-preview-confirm') as HTMLButtonElement
    expect(confirm.disabled).toBe(false)
    confirm.click()
    await settle()
    const result = byTestId('omp-employees-disable-result')
    expect(result.textContent).toContain('停用已执行')
    expect(result.textContent).toContain('转交客户数')
    const state = getMockResponsibilityState()
    expect(state.bindings.find((b) => b.customerId === 1)?.employeeId).toBe(1)
    expect(state.employees.find((e) => e.id === 2)?.status).toBe('DISABLED')
  })

  it('唯一可见拦截：确认禁用、拦截清单可见、去扩数据范围入口在位', async () => {
    const state = getMockResponsibilityState()
    // omp.ops 成为 OMP 仓 MUSEZIYING 唯一可见者
    state.employees.find((e) => e.id === 1)!.ompVisibleWarehouseIds = [2, 3]
    state.employees.find((e) => e.id === 3)!.ompVisibleWarehouseIds = [2, 3]
    await mountPage(EmployeesView)
    await settle()
    byTestId('omp-employees-row-disable-omp.ops').click()
    await settle()
    const dialog = byTestId('omp-employees-disable-preview-dialog')
    expect(dialog.textContent).toContain('唯一可见人拦截')
    expect(dialog.textContent).toContain('SOLE_VISIBLE_OMP_WAREHOUSE')
    const confirm = byTestId('omp-employees-disable-preview-confirm') as HTMLButtonElement
    expect(confirm.disabled).toBe(true)
    expect(byTestId('omp-employees-disable-preview-expand-scope')).toBeTruthy()
    // 状态未变更、未转交
    expect(state.employees.find((e) => e.id === 2)?.status).toBe('ENABLED')
    expect(state.bindings.find((b) => b.customerId === 1)?.employeeId).toBe(2)
  })

  it('紧急停用：原因+二次确认后执行，真空待办落队列并可出清', async () => {
    const state = getMockResponsibilityState()
    state.employees.find((e) => e.id === 1)!.ompVisibleWarehouseIds = [2, 3]
    state.employees.find((e) => e.id === 3)!.ompVisibleWarehouseIds = [2, 3]
    await mountPage(EmployeesView)
    await settle()
    byTestId('omp-employees-row-emergency-omp.ops').click()
    await settle()
    const reasonHost = byTestId('omp-employees-emergency-reason-input')
    const textarea = (
      reasonHost.tagName === 'TEXTAREA' ? reasonHost : reasonHost.querySelector('textarea')
    ) as HTMLTextAreaElement
    textarea.value = '账号疑似被盗'
    textarea.dispatchEvent(new Event('input', { bubbles: true }))
    await settle()
    // 未勾二次确认先拦截
    byTestId('omp-employees-emergency-confirm').click()
    await settle()
    expect(byTestId('omp-employees-emergency-error').textContent).toContain('二次确认')
    byTestId('omp-employees-emergency-second-confirm').click()
    await settle()
    byTestId('omp-employees-emergency-confirm').click()
    await settle()
    expect(byTestId('omp-employees-disable-result').textContent).toContain('真空待办数')
    expect(state.employees.find((e) => e.id === 2)?.status).toBe('DISABLED')
    expect(state.todos.length).toBeGreaterThanOrEqual(1)
    byTestId('omp-employees-disable-preview-cancel').click()
    await settle()
    const todoTable = byTestId('omp-employees-vacuum-todos-table')
    expect(todoTable.textContent).toContain('待出清')
    byTestId(`omp-employees-vacuum-todo-resolve-${state.todos[0].id}`).click()
    await settle()
    expect(state.todos[0].status).toBe('RESOLVED')
  })
})
