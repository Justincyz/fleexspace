import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import AuditLogsView from '../views/AuditLogsView.vue'
import { mountPage } from './helpers'

/**
 * 账号簇接线包 · OMP 审计日志页 mock 模式（种子与服务端 pageLogs 同语义本地筛选）：
 * 全量呈现、按动作/操作者筛选收窄、重置恢复。审计查询面（backend §112，
 * 契约 OMP v1.0.45）另覆盖分类/操作者类型/关键词筛选与分类呈现。
 * real 模式见 audit-logs-real-api.test.ts。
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

async function setInputValue(testId: string, value: string) {
  const host = byTestId(testId)
  const input = (host.tagName === 'INPUT' ? host : host.querySelector('input')) as HTMLInputElement
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  await settle()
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

describe('OMP 审计日志（mock）', () => {
  it('呈现种子留痕：三类操作者与角色/费用单/认领对象同列', async () => {
    const wrapper = await mountPage(AuditLogsView)
    const text = wrapper.text()
    expect(text).toContain('OMS_ROLE_CREATED')
    expect(text).toContain('FEE_DOCUMENT_ADJUSTED')
    expect(text).toContain('CLAIM_EXPIRED')
    expect(text).toContain('musetest')
    expect(text).toContain('（系统）')
    expect(text).toContain('IC2612010RS')
  })

  it('按动作筛选收窄到单行，重置后恢复全量', async () => {
    const wrapper = await mountPage(AuditLogsView)
    await setInputValue('omp-audit-logs-action-input', 'OMS_ROLE_CREATED')
    byTestId('omp-audit-logs-query').click()
    await settle()
    const rows = wrapper.findAll('[data-testid="omp-audit-logs-table"] tbody tr')
    expect(rows.length).toBe(1)
    expect(wrapper.text()).toContain('新建客户内角色')
    expect(wrapper.text()).not.toContain('FEE_DOCUMENT_ADJUSTED')
    byTestId('omp-audit-logs-reset').click()
    await settle()
    expect(wrapper.text()).toContain('FEE_DOCUMENT_ADJUSTED')
  })

  it('按分类/操作者类型/关键词筛选，分类列呈现且重置恢复', async () => {
    const wrapper = await mountPage(AuditLogsView)
    expect(wrapper.text()).toContain('批量操作')
    expect(wrapper.text()).toContain('连接管理')
    expect(wrapper.text()).toContain('配置变更')
    await chooseSelectOption('omp-audit-logs-category-select', '批量操作（BATCH）')
    await chooseSelectOption('omp-audit-logs-actor-type-select', '员工（EMPLOYEE）')
    await setInputValue('omp-audit-logs-keyword-input', 'batch_released')
    byTestId('omp-audit-logs-query').click()
    await settle()
    const rows = wrapper.findAll('[data-testid="omp-audit-logs-table"] tbody tr')
    expect(rows.length).toBe(1)
    expect(wrapper.text()).toContain('INTEGRATION_ORDER_POOL_BATCH_RELEASED')
    expect(wrapper.text()).not.toContain('PLATFORM_CONNECTION_CUSTOM_TOKEN_CONNECTED')
    byTestId('omp-audit-logs-reset').click()
    await settle()
    expect(wrapper.text()).toContain('PLATFORM_CONNECTION_CUSTOM_TOKEN_CONNECTED')
  })
})
