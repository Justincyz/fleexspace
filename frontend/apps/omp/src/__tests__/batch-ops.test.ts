import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { resetIntegrationMockState } from '@fleex/shared'
import IntegrationView from '../views/IntegrationView.vue'
import { mountPage, seedSession } from './helpers'

afterEach(() => { document.body.innerHTML = '' })
beforeEach(() => {
  resetIntegrationMockState()
  seedSession({ profile: { account: 'admin', displayName: '管理员', email: '', phone: '', roleName: '管理员', accountType: 'employee' } })
})
async function settle() { await flushPromises(); await nextTick(); await new Promise((r) => setTimeout(r, 60)); await flushPromises() }
function byTestId(id: string): HTMLElement {
  const el = document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
  if (!el) throw new Error(`未找到元素：${id}`)
  return el
}
async function clickTab(label: string) {
  const tab = [...document.body.querySelectorAll<HTMLElement>('.el-tabs__item')].find((el) => el.textContent?.trim() === label)
  if (!tab) throw new Error(`未找到页签：${label}`)
  tab.click(); await settle()
}
function checkRow(tableTestId: string, rowIndex: number) {
  const table = byTestId(tableTestId)
  const boxes = table.querySelectorAll<HTMLElement>('.el-table__body-wrapper .el-checkbox')
  boxes[rowIndex].click()
}

describe('OMP 批量操作面（backend §111，契约 OMP v1.0.44）', () => {
  it('订单池勾选批量放行：逐单结果呈现，部分失败不回滚成功单', async () => {
    await mountPage(IntegrationView)
    await clickTab('订单池')
    expect((byTestId('omp-integration-pool-batch-release') as HTMLButtonElement).disabled).toBe(true)
    checkRow('omp-integration-pool-table', 0)
    checkRow('omp-integration-pool-table', 1)
    await settle()
    expect(byTestId('omp-integration-pool-batch-count').textContent).toContain('2')
    byTestId('omp-integration-pool-batch-release').click()
    await settle()
    const result = byTestId('omp-integration-batch-result').textContent ?? ''
    expect(result).toContain('成功 1')
    expect(result).toContain('失败 1')
    expect(result).toContain('SKU 待审核挂起')
    expect(document.body.textContent).toContain('OB202612130001')
  })

  it('异常队列勾选批量出清（说明弹窗）与消息勾选批量重放', async () => {
    await mountPage(IntegrationView)
    await clickTab('接口异常')
    checkRow('omp-integration-exception-table', 0)
    await settle()
    byTestId('omp-integration-exception-batch-resolve').click()
    await settle()
    byTestId('omp-integration-exception-batch-confirm').click()
    await settle()
    expect(byTestId('omp-integration-batch-result').textContent).toContain('成功 1')
    byTestId('omp-integration-batch-result-close').click()
    await settle()
    await clickTab('回传消息')
    checkRow('omp-integration-message-table', 3)
    await settle()
    byTestId('omp-integration-message-batch-replay').click()
    await settle()
    expect(byTestId('omp-integration-batch-result').textContent).toContain('成功 1')
  })
})
