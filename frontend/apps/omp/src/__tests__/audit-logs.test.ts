import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import AuditLogsView from '../views/AuditLogsView.vue'
import { mountPage } from './helpers'

/**
 * 账号簇接线包 · OMP 审计日志页 mock 模式（种子与服务端 pageLogs 同语义本地筛选）：
 * 全量呈现、按动作/操作者筛选收窄、重置恢复。real 模式见 audit-logs-real-api.test.ts。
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
})
