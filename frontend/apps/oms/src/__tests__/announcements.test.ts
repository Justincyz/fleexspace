import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { elementPlusOptions } from '../element-plus'
import { createMemoryHistory, createRouter } from 'vue-router'
import {
  configureApi,
  MOCK_CUSTOMERS,
  resetApiConfig,
  resetSharedLocalAnnouncementStore,
} from '@fleex/shared'
import HomeView from '../views/HomeView.vue'
import ShellView from '../views/ShellView.vue'
import { mountPage, seedSession } from './helpers'

afterEach(() => {
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
  resetApiConfig()
  document.body.innerHTML = ''
})

/**
 * OMS 公告展示面（P0010 / D0014，契约 OMS v1.0.26；后端 §67/§76）：
 * - 首页公告区（mock）：本客户（5PAE001）可见集 = 全员公告 + 定向己方，
 *   定向他方/草稿/已废弃不呈现；永久展示带「常驻」标记；
 * - 登录弹窗（mock）：壳层挂载拉待确认集聚合呈现，逐条确认后移出、
 *   全部确认弹窗关闭；「稍后」仅关闭不落确认（待确认集仍在）；
 * - 附件 downloadable 才出下载入口，存量行明示不可用；real 下载带
 *   account 且错误信封原文呈现，确认回写 POST /{id}/ack 带 account。
 */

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

function stubBrowserDownload() {
  const createObjectURL = vi.fn(() => 'blob:announcement-attachment')
  Object.defineProperty(URL, 'createObjectURL', { configurable: true, value: createObjectURL })
  Object.defineProperty(URL, 'revokeObjectURL', { configurable: true, value: vi.fn() })
  const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined)
  return { createObjectURL, click }
}

function maybeTestId(id: string): HTMLElement | null {
  return document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
}

async function mountShell() {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/', component: { template: '<div>home-stub</div>' } }],
  })
  const wrapper = mount(ShellView, {
    global: { plugins: [[ElementPlus, elementPlusOptions], router] },
    attachTo: document.body,
  })
  await router.push('/')
  await router.isReady()
  await settleLong()
  return wrapper
}

describe('OMS 首页公告区 · mock 模式', () => {
  beforeEach(() => {
    resetSharedLocalAnnouncementStore()
    seedSession({ account: 'musetest', customerCode: '5PAE001' })
  })

  it('可见集呈现：全员 + 定向己方 + 常驻标记；定向他方/草稿/已废弃不呈现', async () => {
    await mountPage(HomeView)
    await settle()
    const area = byTestId('oms-home-announcements')
    expect(area.textContent).toContain('2026 年春节假期仓库作业安排')
    expect(area.textContent).toContain('常驻')
    expect(area.textContent).toContain('入库预约通道升级通知')
    expect(area.textContent).not.toContain('尾程渠道价格调整说明')
    expect(area.textContent).not.toContain('旺季尾程时效提示（草稿）')
    expect(area.textContent).not.toContain('旧版包装规范通知')
    expect(maybeTestId('oms-home-announcement-item-1')).toBeTruthy()
    expect(maybeTestId('oms-home-announcement-item-2')).toBeTruthy()
    expect(maybeTestId('oms-home-announcement-item-3')).toBeNull()
    expect(byTestId('oms-home-announcement-attachment-unavailable-102').textContent).toContain(
      '存量附件不可用',
    )
    const download = stubBrowserDownload()
    byTestId('oms-home-announcement-attachment-download-101').click()
    await settle()
    expect(download.createObjectURL).toHaveBeenCalled()
    expect(download.click).toHaveBeenCalled()
  })
})

describe('OMS 登录弹窗 · mock 模式', () => {
  beforeEach(() => {
    resetSharedLocalAnnouncementStore()
    seedSession({ account: 'musetest', customerCode: '5PAE001' })
  })

  it('待确认集聚合呈现，逐条确认移出、全部确认后弹窗关闭', async () => {
    await mountShell()
    const popup = byTestId('oms-announcement-popup')
    expect(popup.textContent).toContain('入库预约通道升级通知')
    expect(popup.textContent).toContain('2026 年春节假期仓库作业安排')
    expect(byTestId('oms-announcement-popup-attachment-unavailable-102')).toBeTruthy()
    const download = stubBrowserDownload()
    byTestId('oms-announcement-popup-attachment-download-101').click()
    await settle()
    expect(download.click).toHaveBeenCalled()
    byTestId('oms-announcement-popup-ack-2').click()
    await settle()
    expect(maybeTestId('oms-announcement-popup-item-2')).toBeNull()
    expect(maybeTestId('oms-announcement-popup-item-1')).toBeTruthy()
    byTestId('oms-announcement-popup-ack-1').click()
    await settle()
    // 全部确认后弹窗关闭（dialog 卸载/隐藏）
    expect(document.body.querySelector('.el-dialog')?.textContent ?? '').not.toContain(
      '入库预约通道升级通知',
    )
  })

  it('「稍后」仅关闭本次弹窗、不落确认（待确认条目仍在弹窗 DOM 语义外保留）', async () => {
    await mountShell()
    byTestId('oms-announcement-popup-close').click()
    await settle()
    // 关闭 = 弹窗 overlay 隐藏（display:none）；未落确认的条目仍在弹窗内
    // （下次进应用会再弹），ack 按钮不曾触发——条目节点保留即其证。
    const popup = byTestId('oms-announcement-popup')
    const overlay = popup.closest('.el-overlay') as HTMLElement | null
    expect(overlay?.style.display).toBe('none')
    expect(maybeTestId('oms-announcement-popup-item-1')).toBeTruthy()
    expect(maybeTestId('oms-announcement-popup-item-2')).toBeTruthy()
  })

  it('与首页余额预警弹窗串行：公告未处置完预警不弹，确认完才弹（E2E 偶发竞态）', async () => {
    const seed = MOCK_CUSTOMERS.find((c) => c.code === '5PAE001')!
    const original = seed.warningBalance
    seed.warningBalance = '999999'
    try {
      const router = createRouter({
        history: createMemoryHistory(),
        routes: [{ path: '/', component: HomeView }],
      })
      mount(ShellView, {
        global: { plugins: [[ElementPlus, elementPlusOptions], router] },
        attachTo: document.body,
      })
      await router.push('/')
      await router.isReady()
      await settleLong()
      // 公告弹窗在场时，预警弹窗不得同时打开抢 overlay
      expect(byTestId('oms-announcement-popup')).toBeTruthy()
      const warnOverlay = maybeTestId('oms-home-balance-warning-dialog')?.closest(
        '.el-overlay',
      ) as HTMLElement | null
      // 未打开过的 el-dialog 懒渲染无 overlay，或 overlay display:none
      expect(warnOverlay == null || warnOverlay.style.display === 'none').toBe(true)
      byTestId('oms-announcement-popup-ack-2').click()
      await settle()
      byTestId('oms-announcement-popup-ack-1').click()
      await settleLong()
      // 公告处置完，预警弹窗随即呈现
      const warnOverlayAfter = maybeTestId('oms-home-balance-warning-dialog')?.closest(
        '.el-overlay',
      ) as HTMLElement | null
      expect(warnOverlayAfter).toBeTruthy()
      expect(warnOverlayAfter?.style.display).not.toBe('none')
    } finally {
      seed.warningBalance = original
    }
  })
})

// ---------------------------------------------------------------------------
// real 模式
// ---------------------------------------------------------------------------

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function ok<T>(data: T) {
  return { code: '0', message: 'ok', data }
}

const OMS_VIEW = {
  id: 31,
  title: '服务端公告',
  contentHtml: '<p>服务端正文</p>',
  permanent: true,
  attachments: [
    {
      id: 41,
      fileName: '附件.pdf',
      extension: 'pdf',
      contentType: 'application/pdf',
      sizeBytes: 1024,
      status: 'READY',
      downloadable: true,
    },
    {
      id: 42,
      fileName: '已失效附件.pdf',
      extension: 'pdf',
      contentType: 'application/pdf',
      sizeBytes: 1024,
      status: 'READY',
      downloadable: true,
    },
    {
      id: 43,
      fileName: '历史附件.pdf',
      extension: 'pdf',
      contentType: null,
      sizeBytes: 2048,
      status: 'LEGACY_UNAVAILABLE',
      downloadable: false,
    },
  ],
  publishedAt: '2026-12-10T01:00:00Z',
}

function stubFetch() {
  const fetchFn = vi.fn(async (input: string, init?: RequestInit) => {
    const url = String(input)
    if (url.includes('/attachments/41/download')) {
      return new Response('%PDF-1.4\nbody', {
        status: 200,
        headers: {
          'Content-Type': 'application/pdf',
          'Content-Disposition': "attachment; filename*=UTF-8''%E9%99%84%E4%BB%B6.pdf",
        },
      })
    }
    if (url.includes('/attachments/42/download')) {
      return jsonResponse({ code: 'NOT_FOUND', message: '附件不存在: 42', data: null }, 404)
    }
    if (url.includes('/api/oms/announcements/popup-pending')) return jsonResponse(ok([OMS_VIEW]))
    if (url.includes('/ack')) {
      return jsonResponse(
        ok({ announcementId: 31, account: 'musetest', confirmedAt: '2026-12-10T02:00:00Z' }),
      )
    }
    if (url.includes('/api/oms/announcements')) return jsonResponse(ok([OMS_VIEW]))
    void init
    return jsonResponse(ok(null), 404)
  })
  vi.stubGlobal('fetch', fetchFn)
  return fetchFn
}

describe('OMS 公告展示面 · real 模式', () => {
  beforeEach(() => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
    seedSession({ account: 'musetest', customerCode: '5PAE001' })
  })

  it('首页公告区由服务端供数（account 逐字下发）', async () => {
    const fetchFn = stubFetch()
    await mountPage(HomeView)
    await settle()
    const urls = fetchFn.mock.calls.map((c) => String(c[0]))
    expect(urls.some((u) => u === 'http://api.test/api/oms/announcements?account=musetest')).toBe(
      true,
    )
    const area = byTestId('oms-home-announcements')
    expect(area.textContent).toContain('服务端公告')
    expect(area.textContent).toContain('附件.pdf')
    expect(byTestId('oms-home-announcement-attachment-unavailable-43')).toBeTruthy()
    const download = stubBrowserDownload()
    byTestId('oms-home-announcement-attachment-download-41').click()
    await settle()
    expect(fetchFn.mock.calls.map((c) => String(c[0]))).toContain(
      'http://api.test/api/oms/announcements/31/attachments/41/download?account=musetest',
    )
    expect(download.click).toHaveBeenCalled()
    byTestId('oms-home-announcement-attachment-download-42').click()
    await settle()
    expect(byTestId('oms-home-announcement-attachment-error').textContent).toContain(
      '[NOT_FOUND] 附件不存在: 42',
    )
  })

  it('弹窗待确认集由服务端供数，确认回写 POST ack 带 account', async () => {
    const fetchFn = stubFetch()
    await mountShell()
    const urls = () => fetchFn.mock.calls.map((c) => String(c[0]))
    expect(
      urls().some(
        (u) => u === 'http://api.test/api/oms/announcements/popup-pending?account=musetest',
      ),
    ).toBe(true)
    byTestId('oms-announcement-popup-ack-31').click()
    await settle()
    expect(
      urls().some((u) => u === 'http://api.test/api/oms/announcements/31/ack?account=musetest'),
    ).toBe(true)
    expect(maybeTestId('oms-announcement-popup-item-31')).toBeNull()
  })

  it('弹窗附件下载带 account，存量附件无下载入口', async () => {
    const fetchFn = stubFetch()
    await mountShell()
    expect(byTestId('oms-announcement-popup-attachment-unavailable-43')).toBeTruthy()
    expect(maybeTestId('oms-announcement-popup-attachment-download-43')).toBeNull()
    const download = stubBrowserDownload()
    byTestId('oms-announcement-popup-attachment-download-41').click()
    await settle()
    expect(fetchFn.mock.calls.map((c) => String(c[0]))).toContain(
      'http://api.test/api/oms/announcements/31/attachments/41/download?account=musetest',
    )
    expect(download.click).toHaveBeenCalled()
  })
})
