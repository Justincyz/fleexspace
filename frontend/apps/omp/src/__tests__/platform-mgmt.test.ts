import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { resetIntegrationMockState, resetPlatformMockState } from '@fleex/shared'
import IntegrationView from '../views/IntegrationView.vue'
import { mountPage, seedSession } from './helpers'

afterEach(() => {
  document.body.innerHTML = ''
})

beforeEach(() => {
  resetIntegrationMockState()
  resetPlatformMockState()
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
 * OMP 平台连接管理面 · mock 模式（D0017 B2，契约 OMP v1.0.37 平台
 * 14 操作）：种子连接状态呈现、登记待授权、授权发起跳转 URL 弹窗、
 * 映射维护、同步记录、手动拉单。real 同形状走契约端点（shared 单测钉）。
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

async function clickTab(label: string) {
  const tab = [...document.body.querySelectorAll<HTMLElement>('.el-tabs__item')].find(
    (el) => el.textContent?.trim() === label,
  )
  if (!tab) throw new Error(`未找到页签：${label}`)
  tab.click()
  await settle()
}

describe('OMP 平台连接管理面 · mock 模式', () => {
  it('平台连接页签呈现种子两店与状态标签，拉单与同步记录可用', async () => {
    const wrapper = await mountPage(IntegrationView)
    await clickTab('平台连接')
    const text = wrapper.text()
    expect(text).toContain('demo.myshopify.com')
    expect(text).toContain('已授权')
    expect(text).toContain('tiktok-demo-shop')
    expect(text).toContain('待授权')
    expect(byTestId('omp-platform-status-1').textContent).toContain('已授权')
    byTestId('omp-platform-pull-1').click()
    await settle()
    byTestId('omp-platform-runs-1').click()
    await settle()
    expect(byTestId('omp-platform-runs-table').textContent).toContain('拉单')
    expect(byTestId('omp-platform-runs-table').textContent).toContain('成功')
  })

  it('授权发起弹窗呈现跳转 URL；映射弹窗呈现种子映射', async () => {
    await mountPage(IntegrationView)
    await clickTab('平台连接')
    byTestId('omp-platform-authorize-2').click()
    await settle()
    expect(byTestId('omp-platform-auth-url').textContent).toContain(
      'https://tiktok-demo-shop/admin/oauth/authorize?state=',
    )
    expect(byTestId('omp-platform-status-2').textContent).toContain('授权中')
    byTestId('omp-platform-auth-close').click()
    await settle()
    byTestId('omp-platform-mappings-1').click()
    await settle()
    expect(byTestId('omp-platform-sku-mapping-table').textContent).toContain('SHOP-SKU-001')
    expect(byTestId('omp-platform-location-mapping-table').textContent).toContain(
      'gid://shopify/Location/1',
    )
  })

  it('登记平台连接弹窗可打开且平台选项含排期七平台', async () => {
    await mountPage(IntegrationView)
    await clickTab('平台连接')
    byTestId('omp-platform-create').click()
    await settle()
    expect(byTestId('omp-platform-create-dialog')).toBeTruthy()
    byTestId('omp-platform-create-platform-select').click()
    await settle()
    const options = [...document.body.querySelectorAll('.el-select-dropdown__item')].map((el) =>
      el.textContent?.trim(),
    )
    expect(options.slice(options.indexOf('Shopify'), options.indexOf('Shopify') + 7)).toEqual([
      'Shopify',
      'TikTok Shop',
      'eBay',
      'Amazon',
      'Walmart',
      'Temu',
      'Shopline',
    ])
  })
})

describe('OMP 平台连接健康呈现 · mock 模式（backend §110）', () => {
  it('健康列/到期/处置指引呈现，手动巡检回计数摘要', async () => {
    await mountPage(IntegrationView)
    await clickTab('平台连接')
    // 种子 Shopify token 到期 2026-12-16T02:00Z，巡检口径下临期或已过期均带处置指引
    expect(byTestId('omp-platform-health-1').textContent).toMatch(/令牌临期|健康/)
    expect(byTestId('omp-platform-health-expiry-1').textContent).toContain('access')
    expect(byTestId('omp-platform-health-action-1').textContent).toBeTruthy()
    expect(byTestId('omp-platform-health-2').textContent).toContain('待授权')
    expect(byTestId('omp-platform-health-action-2').textContent).toContain('发起授权或录入 token')
    byTestId('omp-platform-health-patrol').click()
    await settle()
    expect(byTestId('omp-platform-health-patrol-result').textContent).toContain('巡检 2 个连接')
  })
})
