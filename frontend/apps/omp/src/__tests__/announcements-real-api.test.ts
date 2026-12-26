import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import AnnouncementsView from '../views/AnnouncementsView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * OMP 公告设置页 · real 模式（契约 OMP v1.0.26，后端 §67/§76）：
 * 列表由服务端供数、客户目录、新建 POST 不带附件元数据、草稿附件
 * XHR 上传进度/失败重试/移除/下载、发布/废弃、详情追溯下载。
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

async function setAttachmentFiles(files: File[]) {
  const input = byTestId('omp-announcements-attachment-file-input') as HTMLInputElement
  Object.defineProperty(input, 'files', { configurable: true, value: files })
  input.dispatchEvent(new Event('change', { bubbles: true }))
  await settle()
}

function stubBrowserDownload() {
  const createObjectURL = vi.fn(() => 'blob:announcement-attachment')
  Object.defineProperty(URL, 'createObjectURL', { configurable: true, value: createObjectURL })
  Object.defineProperty(URL, 'revokeObjectURL', { configurable: true, value: vi.fn() })
  const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined)
  return { createObjectURL, click }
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
  // 深挖二十八轮：发布确认框残留 DOM，按钮在全部 message-box 中倒序找
  const boxes = [...document.body.querySelectorAll('.el-message-box')].reverse()
  const scope = boxes.find((b) => [...b.querySelectorAll('button')].some((x) => x.textContent?.trim() === text)) ?? document.body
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
  attachments: [
    {
      id: 31,
      fileName: '草稿说明.pdf',
      extension: 'pdf',
      contentType: 'application/pdf',
      sizeBytes: 1024,
      status: 'READY',
      scanStatus: 'NOT_SCANNED',
      downloadable: true,
    },
  ],
  status: 'DRAFT',
  publishedAt: null,
  createdBy: 'omp-admin',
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
  attachments: [
    {
      id: 32,
      fileName: '升级说明.pdf',
      extension: 'pdf',
      contentType: 'application/pdf',
      sizeBytes: 2048,
      status: 'READY',
      scanStatus: 'NOT_SCANNED',
      downloadable: true,
    },
    {
      id: 33,
      fileName: '历史升级说明.pdf',
      extension: 'pdf',
      contentType: null,
      sizeBytes: 4096,
      status: 'LEGACY_UNAVAILABLE',
      scanStatus: 'NOT_SCANNED',
      downloadable: false,
    },
  ],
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
      if (url.includes('/attachment-capacity')) {
        return jsonResponse(
          ok({
            tenantId: 1,
            usedBytes: 1024,
            limitBytes: 2147483648,
            warnBytes: 1717986919,
            usageRatio: 1024 / 2147483648,
            level: 'NORMAL',
            uploadBlocked: false,
            alertRaised: false,
          }),
        )
      }
      if (init?.method === 'DELETE' && url.includes('/attachments/')) {
        return jsonResponse(
          ok({
            id: 34,
            fileName: '说明.pdf',
            extension: 'pdf',
            contentType: 'application/pdf',
            sizeBytes: 18,
            status: 'REMOVED',
            scanStatus: 'NOT_SCANNED',
            downloadable: false,
          }),
        )
      }
      if (init?.method === 'GET' && url.endsWith('/download')) {
        return new Response('%PDF-1.4\nbody', {
          status: 200,
          headers: {
            'Content-Type': 'application/pdf',
            'Content-Disposition': "attachment; filename*=UTF-8''%E8%AF%B4%E6%98%8E.pdf",
          },
        })
      }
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
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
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
  vi.restoreAllMocks()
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

  it('新建后附件流：POST 无附件字段，XHR 上传失败重试、移除与下载', async () => {
    const fetchFn = stubFetch()
    const xhrInstances: Array<Record<string, unknown>> = []
    let uploadAttempt = 0
    class FakeXMLHttpRequest {
      upload: { onprogress: ((event: ProgressEvent) => void) | null } = { onprogress: null }
      status = 0
      responseText = ''
      onload: (() => void) | null = null
      onerror: (() => void) | null = null
      onabort: (() => void) | null = null
      method = ''
      url = ''
      headers: Record<string, string> = {}
      body: unknown = null
      constructor() {
        xhrInstances.push(this as unknown as Record<string, unknown>)
      }
      open(method: string, url: string) {
        this.method = method
        this.url = url
      }
      setRequestHeader(name: string, value: string) {
        this.headers[name] = value
      }
      send(body: unknown) {
        this.body = body
        uploadAttempt += 1
        this.upload.onprogress?.({
          lengthComputable: true,
          loaded: 5,
          total: 10,
        } as ProgressEvent)
        if (uploadAttempt === 1) {
          this.status = 400
          this.responseText = JSON.stringify({
            code: 'VALIDATION_FAILED',
            message: '附件内容与扩展名不一致（疑似改名伪装）: pdf',
            data: null,
          })
        } else {
          this.status = 200
          this.responseText = JSON.stringify(
            ok({
              id: 34,
              fileName: '说明.pdf',
              extension: 'pdf',
              contentType: 'application/pdf',
              sizeBytes: 18,
              status: 'READY',
              scanStatus: 'NOT_SCANNED',
              downloadable: true,
            }),
          )
        }
        this.onload?.()
      }
    }
    vi.stubGlobal('XMLHttpRequest', FakeXMLHttpRequest)
    await mountPage(AnnouncementsView)
    await settle()
    byTestId('omp-announcements-create').click()
    await settleLong()
    await setInputValue('omp-announcements-title-input', '新公告')
    await setInputValue('omp-announcements-content-input', '<p>正文</p>')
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
    })
    expect(JSON.parse(String(post![1]?.body))).not.toHaveProperty('attachments')

    await setAttachmentFiles([
      new File(['%PDF-1.4\nattachment'], '说明.pdf', { type: 'application/pdf' }),
    ])
    expect(byTestId('omp-announcements-dialog-error').textContent).toContain(
      '附件内容与扩展名不一致',
    )
    expect(byTestId('omp-announcements-attachment-progress-1').getAttribute('aria-valuenow')).toBe(
      '50',
    )
    byTestId('omp-announcements-attachment-retry-1').click()
    await settle()
    expect(xhrInstances).toHaveLength(2)
    expect(xhrInstances[1]).toMatchObject({
      method: 'POST',
      url: 'http://api.test/api/omp/announcements/21/attachments',
    })
    expect((xhrInstances[1]?.body as FormData).get('file')).toBeInstanceOf(File)
    expect(byTestId('omp-announcements-attachment-item-34').textContent).toContain('未扫描')

    const download = stubBrowserDownload()
    byTestId('omp-announcements-attachment-download-34').click()
    await settle()
    expect(calls(fetchFn).map(([u]) => u)).toContain(
      'http://api.test/api/omp/announcements/21/attachments/34/download',
    )
    expect(download.createObjectURL).toHaveBeenCalled()
    byTestId('omp-announcements-attachment-remove-34').click()
    await settle()
    expect(
      calls(fetchFn).some(
        ([u, init]) =>
          u === 'http://api.test/api/omp/announcements/21/attachments/34' &&
          init?.method === 'DELETE',
      ),
    ).toBe(true)
    expect(
      document.body.querySelector('[data-testid="omp-announcements-attachment-item-34"]'),
    ).toBeNull()
  })

  it('发布/废弃：POST 路径逐字，废弃先过二次确认', async () => {
    const fetchFn = stubFetch()
    await mountPage(AnnouncementsView)
    await settle()
    byTestId('omp-announcements-row-publish-21').click()
    await settleLong()
    bodyButton('确认发布').click()
    await settle()
    byTestId('omp-announcements-row-discard-21').click()
    await settleLong()
    bodyButton('确认废弃').click()
    await settle()
    const urls = calls(fetchFn).map(([u]) => u)
    expect(urls).toContain('http://api.test/api/omp/announcements/21/publish')
    expect(urls).toContain('http://api.test/api/omp/announcements/21/discard')
  })

  it('详情：回读单条、追溯下载 READY、存量附件明示不可用', async () => {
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
    expect(drawer.textContent).toContain('存量附件不可用')
    expect(byTestId('omp-announcements-detail-attachment-unavailable-33')).toBeTruthy()
    const download = stubBrowserDownload()
    byTestId('omp-announcements-detail-attachment-download-32').click()
    await settle()
    expect(calls(fetchFn).map(([u]) => u)).toContain(
      'http://api.test/api/omp/announcements/22/attachments/32/download',
    )
    expect(download.click).toHaveBeenCalled()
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
