import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import TasksView from '../views/TasksView.vue'
import { mountPage, seedSession } from './helpers'

/** WMS 工作站页接线二：OMP 任务中心 real 列表回读 + 详情文件下载 */
function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}
const ok = <T>(data: T) => ({ code: '0', message: 'ok', data })
async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 80))
  await flushPromises()
}

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
  seedSession({ profile: { account: 'omp-admin' } as never })
})
afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMP 任务中心 real 模式', { timeout: 30000 }, () => {
  it('任务列表回读服务端，下载经详情 fileContent 落盘', async () => {
    const calls: string[] = []
    const task = {
      id: 5,
      type: 'BILL_EXPORT',
      status: 'SUCCESS',
      dataSource: '账单导出 BL-REAL-1',
      docCount: 1,
      successCount: 1,
      failureCount: 0,
      failureReason: null,
      fileName: 'bill-real.xlsx',
      fileContent: null,
      createdAt: '2026-12-22T01:00:00Z',
    }
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        calls.push(url)
        if (url.endsWith('/api/omp/tasks/5'))
          return jsonResponse(ok({ ...task, fileContent: 'aGVsbG8=' }))
        if (url.includes('/api/omp/tasks')) return jsonResponse(ok([task]))
        return jsonResponse(ok(null))
      }),
    )
    const createObjectURL = vi.fn(() => 'blob:mock')
    vi.stubGlobal('URL', { ...URL, createObjectURL, revokeObjectURL: vi.fn() })
    const wrapper = await mountPage(TasksView)
    await settle()
    expect(wrapper.text()).toContain('BL-REAL-1')
    expect(wrapper.text()).toContain('bill-real.xlsx')
    expect(wrapper.text()).not.toContain('BL#26112500')
    const download = document.body.querySelector<HTMLElement>(
      '[data-testid="omp-tasks-row-download-5"]',
    )
    download?.click()
    await settle()
    expect(calls.some((u) => u.endsWith('/api/omp/tasks/5'))).toBe(true)
    expect(createObjectURL).toHaveBeenCalled()
    wrapper.unmount()
  })
})
