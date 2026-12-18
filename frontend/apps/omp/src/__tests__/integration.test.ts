import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { resetIntegrationMockState } from '@fleex/shared'
import IntegrationView from '../views/IntegrationView.vue'
import { mountPage, seedSession } from './helpers'

afterEach(() => {
  document.body.innerHTML = ''
})

beforeEach(() => {
  resetIntegrationMockState()
  seedSession({
    profile: {
      account: 'admin',
      displayName: '管理员',
      email: '',
      phone: '',
      roleName: '管理员',
      accountType: 'employee',
    },
  })
})

/**
 * OMP 对接管理页 · mock 模式（对接一期 D0015/P0015，契约 OMP v1.0.32，
 * 菜单 omp.tools.push-records / OMP-11.7）：连接种子呈现与状态标签、
 * 审核开通凭证回执明文仅弹窗一次（关闭后页面不残留）、订单池/预报池状态
 * 呈现与放行、预报池运营拒绝、接口异常出清、回传死信重放。real 模式同形状走契约端点。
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

function bodyButton(text: string): HTMLButtonElement {
  const box = document.body.querySelector('.el-message-box')
  const scope = box ?? document.body
  const button = [...scope.querySelectorAll<HTMLButtonElement>('button')].find(
    (b) => b.textContent?.trim() === text,
  )
  if (!button) throw new Error(`未找到按钮：${text}`)
  return button
}

async function clickTab(label: string) {
  const tab = [...document.body.querySelectorAll<HTMLElement>('.el-tabs__item')].find(
    (el) => el.textContent?.trim() === label,
  )
  if (!tab) throw new Error(`未找到页签：${label}`)
  tab.click()
  await settle()
}

describe('OMP 对接管理页 · mock 模式', () => {
  it('连接列表呈现种子三连接与状态标签，列表不含 secret', async () => {
    const wrapper = await mountPage(IntegrationView)
    const text = wrapper.text()
    expect(text).toContain('LINGXING-ERP')
    expect(text).toContain('已开通')
    expect(text).toContain('待审核')
    expect(text).toContain('已暂停')
    expect(text).toContain('ak_mock_lingxing_001')
    expect(text).toContain('未签发')
    expect(text).not.toContain('sk_mock')
  })

  it('审核开通：确认后凭证回执弹窗明文一次，关闭后页面不残留 secret', async () => {
    await mountPage(IntegrationView)
    byTestId('omp-integration-connection-approve-2').click()
    await settle()
    bodyButton('确定').click()
    await settle()
    const secret = byTestId('omp-integration-credential-secret').textContent?.trim() ?? ''
    expect(secret).toBeTruthy()
    expect(byTestId('omp-integration-credential-app-key').textContent).toContain('ak_mock')
    byTestId('omp-integration-credential-close').click()
    await settle()
    expect(document.body.textContent).not.toContain(secret)
  })

  it('订单池页签：四状态呈现，待放行放行转出库，挂起待审放行被拒明示', async () => {
    await mountPage(IntegrationView)
    await clickTab('订单池')
    const text = document.body.textContent ?? ''
    expect(text).toContain('待放行')
    expect(text).toContain('挂起待审')
    expect(text).toContain('放行受阻')
    expect(text).toContain('已放行')
    byTestId('omp-integration-pool-release-1').click()
    await settle()
    expect(document.body.textContent).toContain('OB202612130001')
    byTestId('omp-integration-pool-release-2').click()
    await settle()
    expect(byTestId('omp-integration-error').textContent).toContain('SKU 待审核挂起，不可放行')
  })

  it('订单池拒绝：原因必填弹窗、运营/摄入拒绝区分、已放行与终态按钮禁用', async () => {
    await mountPage(IntegrationView)
    await clickTab('订单池')
    // 摄入侧拒绝种子呈现分类标签；已放行（4）与已拒绝终态（5）拒绝按钮禁用
    expect(document.body.textContent).toContain('摄入拒绝')
    expect((byTestId('omp-integration-pool-reject-4') as HTMLButtonElement).disabled).toBe(true)
    expect((byTestId('omp-integration-pool-reject-5') as HTMLButtonElement).disabled).toBe(true)
    expect((byTestId('omp-integration-pool-reject-1') as HTMLButtonElement).disabled).toBe(false)
    // 空原因确认被拦，弹窗不关闭、错误原文呈现
    byTestId('omp-integration-pool-reject-1').click()
    await settle()
    byTestId('omp-integration-pool-reject-confirm').click()
    await settle()
    expect(byTestId('omp-integration-pool-reject-error').textContent).toContain('拒绝原因不能为空')
    const host = byTestId('omp-integration-pool-reject-reason-input')
    const textarea = (
      host.tagName === 'TEXTAREA' ? host : host.querySelector('textarea')
    ) as HTMLTextAreaElement
    textarea.value = '客户确认取消该单'
    textarea.dispatchEvent(new Event('input', { bubbles: true }))
    await settle()
    byTestId('omp-integration-pool-reject-confirm').click()
    await settle()
    const text = document.body.textContent ?? ''
    expect(text).toContain('已拒绝')
    expect(text).toContain('运营拒绝')
    expect(text).toContain('运营拒绝: 客户确认取消该单')
    // 拒绝后终态：该行拒绝按钮转禁用、放行入口消失
    expect((byTestId('omp-integration-pool-reject-1') as HTMLButtonElement).disabled).toBe(true)
    expect(document.body.querySelector('[data-testid="omp-integration-pool-release-1"]')).toBeNull()
  })

  it('预报池页签：入/退类型与状态呈现，入库放行回填核心单号，挂起待审放行被拒明示', async () => {
    await mountPage(IntegrationView)
    await clickTab('预报池')
    const text = document.body.textContent ?? ''
    expect(text).toContain('入库预报')
    expect(text).toContain('退件预报')
    expect(text).toContain('待放行')
    expect(text).toContain('挂起待审')
    expect(text).toContain('摄入拒绝')
    byTestId('omp-integration-forecast-detail-3').click()
    await settle()
    expect(document.body.textContent).toContain('LX-RETURN-3001')
    byTestId('omp-integration-forecast-release-1').click()
    await settle()
    expect(document.body.textContent).toContain('IB202612140001')
    byTestId('omp-integration-forecast-release-2').click()
    await settle()
    expect(byTestId('omp-integration-error').textContent).toContain('SKU 待审核挂起，不可放行')
  })

  it('预报池拒绝：原因必填弹窗、运营/摄入拒绝区分、已放行与终态按钮禁用', async () => {
    await mountPage(IntegrationView)
    await clickTab('预报池')
    expect((byTestId('omp-integration-forecast-reject-4') as HTMLButtonElement).disabled).toBe(true)
    expect((byTestId('omp-integration-forecast-reject-5') as HTMLButtonElement).disabled).toBe(true)
    expect((byTestId('omp-integration-forecast-reject-3') as HTMLButtonElement).disabled).toBe(
      false,
    )
    byTestId('omp-integration-forecast-reject-3').click()
    await settle()
    byTestId('omp-integration-forecast-reject-confirm').click()
    await settle()
    expect(byTestId('omp-integration-forecast-reject-error').textContent).toContain(
      '拒绝原因不能为空',
    )
    const host = byTestId('omp-integration-forecast-reject-reason-input')
    const textarea = (
      host.tagName === 'TEXTAREA' ? host : host.querySelector('textarea')
    ) as HTMLTextAreaElement
    textarea.value = '退件已改走其他仓'
    textarea.dispatchEvent(new Event('input', { bubbles: true }))
    await settle()
    byTestId('omp-integration-forecast-reject-confirm').click()
    await settle()
    const text = document.body.textContent ?? ''
    expect(text).toContain('运营拒绝: 退件已改走其他仓')
    expect((byTestId('omp-integration-forecast-reject-3') as HTMLButtonElement).disabled).toBe(true)
    expect(
      document.body.querySelector('[data-testid="omp-integration-forecast-release-3"]'),
    ).toBeNull()
  })

  it('接口异常页签：待处理队列出清留痕', async () => {
    await mountPage(IntegrationView)
    await clickTab('接口异常')
    expect(document.body.textContent).toContain('SKU 待审核')
    byTestId('omp-integration-exception-resolve-1').click()
    await settle()
    const host = byTestId('omp-integration-resolve-input')
    const textarea = (
      host.tagName === 'TEXTAREA' ? host : host.querySelector('textarea')
    ) as HTMLTextAreaElement
    textarea.value = 'SKU 已审核通过'
    textarea.dispatchEvent(new Event('input', { bubbles: true }))
    await settle()
    byTestId('omp-integration-resolve-confirm').click()
    await settle()
    // 默认筛选待处理，出清后该行离开队列
    expect(
      document.body.querySelector('[data-testid="omp-integration-exception-resolve-1"]'),
    ).toBeNull()
  })

  it('回传消息页签：死信重放回待发送，手动冲刷呈现结果', async () => {
    await mountPage(IntegrationView)
    await clickTab('回传消息')
    expect(document.body.textContent).toContain('死信')
    expect(document.body.textContent).toContain('等待回调地址')
    byTestId('omp-integration-message-replay-4').click()
    await settle()
    expect(document.body.textContent).toContain('待发送')
    byTestId('omp-integration-message-dispatch').click()
    await settle()
    expect(byTestId('omp-integration-message-dispatch-result').textContent).toContain('送达 1')
  })
  it('池单详情呈现 platformFulfillmentRef（backend §115）：平台单有引用、ERP 单 —', async () => {
    await mountPage(IntegrationView)
    await clickTab('订单池')
    byTestId('omp-integration-pool-detail-6').click()
    await settle()
    expect(byTestId('omp-integration-pool-fulfillment-ref').textContent).toContain(
      'gid://shopify/FulfillmentOrder/1006',
    )
  })

})
