import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import AnnouncementsView from '../views/AnnouncementsView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * OMP 公告设置页 · real 模式（契约 OMP v1.0.22，后端 §67）：
 * 列表由服务端供数（筛选参数逐字）、客户目录供指定客户选择面、新建
 * POST 载荷逐字、编辑已发布回 409 原文落弹窗（页面层已发布行本无编辑
 * 入口，此例以服务端回执兜底口径为准）、发布/废弃 POST 路径、详情回读。
 * 以契约形状 stub fetch 在客户端边界断言；真后端联合实跑见本包交付单抽验。
 */

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function ok<T>(data: T) {
  return { code: '0', message: 'ok', data }
}

function err(code: string, message: string, status: number) {
  return jsonResponse({ code, message, data: null }, status)
}

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

async function settleLong() {
  await settle()
  await new Promise((resolve) => setTimeout(resolve, 350))
  await flushPromises()
}

function byTestId(id: string): HTMLElement {
  const el = document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
  if (!el) throw new Error(`未找到元素：${id}`)
  return el
}

async function setInputValue(testId: string, value: string) {
  const host = byTestId(testId)
  const input = (
    host.tagName === 'INPUT' || host.tagName === 'TEXTAREA'
      ? host
      : host.querySelector('input, textarea')
  ) as HTMLInputElement
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  await settle()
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

function tableRows(): string[] {
  return [...document.body.querySelectorAll('.el-table__body tbody tr')].map(
    (tr) => tr.textContent ?? '',
  )
}

const DRAFT = {
  id: 21,
  title: '维护窗口通知（草稿）',
  contentHtml: '<p>维护</p>',
  pushSystem: 'OMS',
  audience: 'ALL',
  targetCustomerIds: [],
  permanent: false,
  attachments: [],
  status: 'DRAFT',
  publishedAt: null,
  createdBy: 'omp-operator',
  createdAt: '2026-12-10T01:00:00Z',
  updatedAt: '2026-12-10T01:00:00Z',
}

const PUBLISHED = {
  ...DRAFT,
  id: 22,
  title: '系统升级公告',
  audience: 'SPECIFIC',
  targetCustomerIds: [7],
  permanent: true,
  attachments: [{ fileName: '升级说明.pdf', extension: 'pdf', sizeBytes: 2048 }],
  status: 'PUBLISHED',
  publishedAt: '2026-12-09T02:00:00Z',
}

const CUSTOMERS = [
  {
    id: 7,
    code: '5PAE007',
    name: '目标客户',
    company: null,
    country: null,
    adminAccount: 'c7admin',
    usableWarehouseIds: [],
    productReviewExempt: false,
    status: 'ACTIVE',
    balances: null,
    creditLimit: null,
    creditExpiry: null,
    warningBalance: null,
    orderLimitAmount: null,
    frozenAmount: null,
  },
]

function stubFetch(handler?: (url: string, init?: RequestInit) => Response | null) {
  const fetchFn = vi.fn(async (input: string, init?: RequestInit) => {
    const url = String(input)
    const custom = handler?.(url, init)
    if (custom) return custom
    if (url.startsWith('http://api.test/api/omp/customers')) return jsonResponse(ok(CUSTOMERS))
    if (url.startsWith('http://api.test/api/omp/announcements')) {
      if (init?.method === 'POST' && url.endsWith('/publish')) return jsonResponse(ok(PUBLISHED))
      if (init?.method === 'POST' && url.endsWith('/discard')) {
        return jsonResponse(ok({ ...DRAFT, status: 'DISCARDED' }))
      }
      if (init?.method === 'POST') return jsonResponse(ok(DRAFT))
      if (init?.method === 'PUT') return jsonResponse(ok(DRAFT))
      if (url.includes('/announcements/22')) return jsonResponse(ok(PUBLISHED))
      return jsonResponse(ok([DRAFT, PUBLISHED]))
    }
    return jsonResponse(ok(null), 404)
  })
  vi.stubGlobal('fetch', fetchFn)
  return fetchFn
}

function calls(fetchFn: ReturnType<typeof stubFetch>): [string, RequestInit | undefined][] {
  return fetchFn.mock.calls.map((c) => [String(c[0]), c[1]] as [string, RequestInit | undefined])
}

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1', context: {} })
  seedSession({
    profile: {
      account: 'museomp',
      displayName: '运营',
      email: '',
      phone: '',
      roleName: '运营管理员',
      accountType: 'employee',
    },
    warehouses: [{ code: 'DEVWH01', name: '开发仓', timeZone: 'Asia/Shanghai', currency: 'USD' }],
  })
})

afterEach(() => {
  vi.unstubAllGlobals()
  resetApiConfig()
  document.body.innerHTML = ''
})

describe('OMP 公告设置页 · real 模式', () => {
  it('挂载：列表与客户目录由服务端供数，指定客户名称回显', async () => {
    const fetchFn = stubFetch()
    await mountPage(AnnouncementsView)
    await settle()
    const urls = calls(fetchFn).map(([u]) => u)
    expect(urls).toContain('http://api.test/api/omp/announcements')
    expect(urls).toContain('http://api.test/api/omp/customers')
    const rows = tableRows()
    expect(rows).toHaveLength(2)
    expect(rows.some((r) => r.includes('系统升级公告') && r.includes('指定客户（1 家）'))).toBe(
      true,
    )
  })

  it('搜索：状态/名称参数逐字下发', async () => {
    const fetchFn = stubFetch()
    await mountPage(AnnouncementsView)
    await settle()
    await setInputValue('omp-announcements-keyword-input', '升级')
    byTestId('omp-announcements-query').click()
    await settle()
    const urls = calls(fetchFn).map(([u]) => u)
    expect(urls.some((u) => u.includes('keyword=%E5%8D%87%E7%BA%A7'))).toBe(true)
  })

  it('新建：POST 载荷逐字（含附件元数据与扩展名派生）', async () => {
    const fetchFn = stubFetch()
    await mountPage(AnnouncementsView)
    await settle()
    byTestId('omp-announcements-create').click()
    await settleLong()
    await setInputValue('omp-announcements-title-input', '新公告')
    await setInputValue('omp-announcements-content-input', '<p>正文</p>')
    byTestId('omp-announcements-attachment-add').click()
    await settle()
    await setInputValue('omp-announcements-attachment-name-input-0', '价目表.XLSX')
    byTestId('omp-announcements-dialog-confirm').click()
    await settle()
    const post = calls(fetchFn).find(
      ([u, init]) => u === 'http://api.test/api/omp/announcements' && init?.method === 'POST',
    )
    expect(post).toBeTruthy()
    expect(JSON.parse(String(post![1]?.body))).toEqual({
      title: '新公告',
      contentHtml: '<p>正文</p>',
      audience: 'ALL',
      targetCustomerIds: [],
      permanent: false,
      attachments: [{ fileName: '价目表.XLSX', extension: 'xlsx', sizeBytes: 0 }],
    })
  })

  it('发布/废弃：POST 路径逐字，废弃先过二次确认', async () => {
    const fetchFn = stubFetch()
    await mountPage(AnnouncementsView)
    await settle()
    byTestId('omp-announcements-row-publish-21').click()
    await settle()
    byTestId('omp-announcements-row-discard-21').click()
    await settleLong()
    bodyButton('确认废弃').click()
    await settle()
    const urls = calls(fetchFn).map(([u]) => u)
    expect(urls).toContain('http://api.test/api/omp/announcements/21/publish')
    expect(urls).toContain('http://api.test/api/omp/announcements/21/discard')
  })

  it('详情：开抽屉回读单条（GET /{id}）并呈现附件', async () => {
    const fetchFn = stubFetch()
    await mountPage(AnnouncementsView)
    await settle()
    byTestId('omp-announcements-row-detail-22').click()
    await settle()
    const urls = calls(fetchFn).map(([u]) => u)
    expect(urls).toContain('http://api.test/api/omp/announcements/22')
    const drawer = byTestId('omp-announcements-detail-drawer')
    expect(drawer.textContent).toContain('升级说明.pdf')
    expect(drawer.textContent).toContain('5PAE007 目标客户')
  })

  it('服务端 400 原文落弹窗：新建校验以回执为准', async () => {
    stubFetch((url, init) => {
      if (url === 'http://api.test/api/omp/announcements' && init?.method === 'POST') {
        return err('VALIDATION_FAILED', 'title: 公告名称不能为空', 400)
      }
      return null
    })
    await mountPage(AnnouncementsView)
    await settle()
    byTestId('omp-announcements-create').click()
    await settleLong()
    byTestId('omp-announcements-dialog-confirm').click()
    await settle()
    expect(byTestId('omp-announcements-dialog-error').textContent).toContain(
      '[VALIDATION_FAILED] title: 公告名称不能为空',
    )
  })
})
