import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import IntegrationView from '../views/IntegrationView.vue'
import ProfileView from '../views/ProfileView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 深挖十七轮·前端：五态/错误呈现与 mock/real 一致性。
 * ① 对接页整页加载一面失败不拖死其余面（目录 500 时连接列表仍呈现、错误落区）；
 * ② 个人中心空字段明示「—」不呈空白。
 */
afterEach(() => {
  document.body.innerHTML = ''
  resetApiConfig()
  vi.unstubAllGlobals()
})

beforeEach(() => {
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

const CONNECTION = {
  id: 7,
  customerId: 11,
  sourceSystemCode: 'DEEP17-ERP',
  adapterId: null,
  role: 'SOURCE',
  authType: 'API_KEY',
  environment: 'PRODUCTION',
  status: 'ACTIVE',
  settlementMode: 'PLATFORM',
  appKey: 'ak_deep17',
  callbackUrl: null,
  directRelease: false,
  warehouseIds: [],
  capabilityJson: null,
  approvedBy: 'admin',
  approvedAt: '2026-12-24T00:00:00Z',
  remark: null,
  createdAt: '2026-12-24T00:00:00Z',
  updatedAt: '2026-12-24T00:00:00Z',
}

describe('深挖十七轮·OMP', () => {
  it('对接页目录加载失败：错误落区且连接列表仍呈现', async () => {
    configureApi({ mode: 'real', baseUrl: '' })
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        const body = (data: unknown) => ({ code: '0', message: 'ok', data })
        const json = (payload: unknown, status = 200) =>
          new Response(JSON.stringify(payload), {
            status,
            headers: { 'Content-Type': 'application/json' },
          })
        if (url.includes('/api/omp/customers') || url.includes('/api/omp/warehouses')) {
          return json({ code: 'INTERNAL', message: '目录服务不可用' }, 500)
        }
        if (url.includes('/api/omp/integration/connections')) return json(body([CONNECTION]))
        return json(body([]))
      }),
    )
    const wrapper = await mountPage(IntegrationView)
    await settle()
    expect(wrapper.text()).toContain('DEEP17-ERP')
    expect(document.body.querySelector('[data-testid="omp-integration-error"]')?.textContent).toContain(
      '目录服务不可用',
    )
  })

  it('个人中心空字段明示「—」', async () => {
    const wrapper = await mountPage(ProfileView)
    const card = wrapper.find('[data-testid="omp-profile-card"]')
    expect(card.exists()).toBe(true)
    expect(card.text()).toContain('admin')
    expect(card.text()).toContain('—')
  })
})
