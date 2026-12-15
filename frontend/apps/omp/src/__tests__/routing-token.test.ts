import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import {
  resetIntegrationMockState,
  resetPlatformMockState,
  resetWarehouseRoutingMockState,
} from '@fleex/shared'
import GlobalOrdersView from '../views/GlobalOrdersView.vue'
import IntegrationView from '../views/IntegrationView.vue'
import LogisticsView from '../views/LogisticsView.vue'
import { mountPage, seedSession } from './helpers'

afterEach(() => {
  document.body.innerHTML = ''
})

beforeEach(() => {
  resetIntegrationMockState()
  resetPlatformMockState()
  resetWarehouseRoutingMockState()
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

async function setInput(id: string, value: string) {
  const host = byTestId(id)
  const input = (
    host.tagName === 'INPUT' || host.tagName === 'TEXTAREA'
      ? host
      : host.querySelector('input,textarea')
  ) as HTMLInputElement
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  await settle()
}

describe('OMP 物流优选选仓面 · mock（D0018）', () => {
  it('选仓配置回读种子 + zone 表呈现 + 整表导入替换', async () => {
    const wrapper = await mountPage(LogisticsView, { tab: 'routing' })
    await settle()
    expect(wrapper.text()).toContain('多仓选仓（第一阶段只做美国）')
    expect(byTestId('omp-routing-zone-table').textContent).toContain('90000')
    await setInput('omp-routing-zone-import-input', '10000,19999,8\n20000,29999,7')
    byTestId('omp-routing-zone-import').click()
    await settle()
    const table = byTestId('omp-routing-zone-table').textContent ?? ''
    expect(table).toContain('10000')
    expect(table).not.toContain('90000')
    byTestId('omp-routing-save').click()
    await settle()
    expect(document.body.querySelector('[data-testid="omp-routing-error"]')).toBeNull()
  })
})

describe('OMP 平台 token 录入面 · mock（backend §96）', () => {
  it('authMethod 呈现；坏 token 校验失败原文落弹窗，好 token 接入即授权', async () => {
    await mountPage(IntegrationView)
    const tab = [...document.body.querySelectorAll<HTMLElement>('.el-tabs__item')].find(
      (el) => el.textContent?.trim() === '平台连接',
    )
    tab?.click()
    await settle()
    expect(byTestId('omp-platform-auth-method-1').textContent).toContain('OAuth 授权')
    byTestId('omp-platform-token-2').click()
    await settle()
    await setInput('omp-platform-token-input', 'invalid-token')
    byTestId('omp-platform-token-submit').click()
    await settle()
    expect(byTestId('omp-platform-token-error').textContent).toContain('校验失败')
    await setInput('omp-platform-token-input', 'shpat_demo_token_value')
    await setInput('omp-platform-token-secret-input', 'shpss_demo_secret')
    byTestId('omp-platform-token-submit').click()
    await settle()
    expect(byTestId('omp-platform-status-2').textContent).toContain('已授权')
    expect(byTestId('omp-platform-auth-method-2').textContent).toContain('Custom app token')
    expect(byTestId('omp-platform-auth-method-2').textContent).toContain('webhook secret')
    expect(document.body.textContent).not.toContain('shpat_demo_token_value')
  })
})

describe('OMP 出库选仓留痕呈现（D0018）', () => {
  it('出库详情呈现选仓承运商/zone/留痕', async () => {
    await mountPage(GlobalOrdersView, { tab: 'outbound' })
    await settle()
    byTestId('omp-global-orders-row-view-OBS2612060003').click()
    await settle()
    const trace = byTestId('omp-global-orders-routing-trace').textContent ?? ''
    expect(trace).toContain('UPS')
    expect(trace).toContain('zone 2')
    expect(trace).toContain('选中 DEVWH01')
  })
})
