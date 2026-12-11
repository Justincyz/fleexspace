import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import EmployeesView from '../views/EmployeesView.vue'
import RolesView from '../views/RolesView.vue'
import { mountPage } from './helpers'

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

async function setInputValue(testId: string, value: string) {
  const host = byTestId(testId)
  const input = (host.tagName === 'INPUT' ? host : host.querySelector('input')) as HTMLInputElement
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  await settle()
}

async function chooseSelectOption(testId: string, label: string) {
  byTestId(testId).click()
  await settle()
  const item = [...document.body.querySelectorAll<HTMLElement>('.el-select-dropdown__item')].find(
    (el) => el.textContent?.trim() === label,
  )
  if (!item) throw new Error(`未找到下拉选项：${label}`)
  item.click()
  await settle()
}

describe('OMP 员工账号（第 1 波 #7）', () => {
  it('渲染员工行，WMS/OMP 可见仓分列展示（三维数据范围 F10）', async () => {
    const wrapper = await mountPage(EmployeesView)
    const text = wrapper.text()
    expect(text).toContain('museteststaff')
    expect(text).toContain('WMS 可见仓')
    expect(text).toContain('OMP 可见仓')
    expect(text).toContain('可见客户')
    expect(text).toContain('MUSEDAILI')
  })

  it('新建员工弹窗打开且含三维范围字段', async () => {
    const wrapper = await mountPage(EmployeesView)
    const createButton = wrapper.findAll('button').find((b) => b.text() === '新建员工')
    await createButton?.trigger('click')
    const dialogText = document.body.querySelector('.el-dialog')?.textContent ?? ''
    expect(dialogText).toContain('WMS 可见仓')
    expect(dialogText).toContain('OMP 可见仓')
    expect(dialogText).toContain('可见客户')
  })
})

describe('OMP 角色管理（第 1 波 #7）', () => {
  it('渲染角色列表与 OMP/WMS 双权限树', async () => {
    const wrapper = await mountPage(RolesView)
    const text = wrapper.text()
    expect(text).toContain('MUSETEST角色')
    expect(text).toContain('OMP 权限树')
    expect(text).toContain('WMS 权限树')
    // 权限树骨架节点（菜单级）
    expect(text).toContain('客户管理')
    expect(text).toContain('一件代发')
    expect(text).toContain('拣货')
    // 管理员角色为全树授予
    expect(text).toContain('OMP 全部 · WMS 全部')
  })
})

describe('OMP 员工账号 mock 筛选（与服务端同语义，§25）', () => {
  it('keyword 本地过滤：muse 仅剩两名 musetest 员工', async () => {
    const wrapper = await mountPage(EmployeesView)
    await setInputValue('omp-employees-keyword-input', 'muse')
    byTestId('omp-employees-search').click()
    await settle()
    const text = wrapper.text()
    expect(text).toContain('musetestwms')
    expect(text).toContain('museteststaff')
    // omp.ops 行已被过滤（其账号仅作为 museteststaff 的上级列出现，P0011）
    const tableText = byTestId('omp-employees-table').textContent ?? ''
    expect(tableText).not.toContain('运营专员omp.ops')
    expect(wrapper.find('[data-testid="omp-employees-pagination"]').text()).toContain('2')
  })

  it('status 本地过滤：停用仅剩已停用员工，重置恢复全量', async () => {
    const wrapper = await mountPage(EmployeesView)
    await chooseSelectOption('omp-employees-status-filter', '停用')
    byTestId('omp-employees-search').click()
    await settle()
    let text = wrapper.text()
    expect(text).toContain('museteststaff')
    expect(text).not.toContain('musetestwms')
    byTestId('omp-employees-reset').click()
    await settle()
    text = wrapper.text()
    expect(text).toContain('musetestwms')
    expect(text).toContain('omp.ops')
  })

  it('分页组件在位且 total 为过滤后总数', async () => {
    const wrapper = await mountPage(EmployeesView)
    const pagination = wrapper.find('[data-testid="omp-employees-pagination"]')
    expect(pagination.exists()).toBe(true)
    expect(pagination.find('.el-pagination__total').text()).toContain('4')
  })
})
