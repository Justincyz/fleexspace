import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { resetSharedLocalAnnouncementStore } from '@fleex/shared'
import AnnouncementsView from '../views/AnnouncementsView.vue'
import { mountPage } from './helpers'

// 公告仓单例（深挖三十轮）跨用例隔离：每例回种子态
beforeEach(() => resetSharedLocalAnnouncementStore())

afterEach(() => {
  document.body.innerHTML = ''
  vi.restoreAllMocks()
})

/**
 * OMP 公告设置页 · mock 模式（P0010 / 规格 §10.4，契约 OMP v1.0.22）：
 * 本地规则与后端 AnnouncementService 同语义——种子三态呈现与动作面
 * （已发布无编辑入口、已废弃无动作、全页无删除入口）、状态/名称筛选、
 * 新建落草稿、名称 BV 原文、附件草稿上传/失败重试/移除/追溯下载、
 * 发布落已发布、
 * 废弃二次确认文案（客户不可见 + 记录保留）与废弃后终态、详情抽屉。
 * real 模式见 announcements-real-api.test.ts。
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

function maybeTestId(id: string): HTMLElement | null {
  return document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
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

async function setAttachmentFiles(files: File[]) {
  const input = byTestId('omp-announcements-attachment-file-input') as HTMLInputElement
  Object.defineProperty(input, 'files', { configurable: true, value: files })
  input.dispatchEvent(new Event('change', { bubbles: true }))
  await settle()
}

function stubBrowserDownload() {
  const createObjectURL = vi.fn(() => 'blob:announcement-attachment')
  const revokeObjectURL = vi.fn()
  Object.defineProperty(URL, 'createObjectURL', { configurable: true, value: createObjectURL })
  Object.defineProperty(URL, 'revokeObjectURL', { configurable: true, value: revokeObjectURL })
  const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined)
  return { createObjectURL, click }
}

async function pickSelectOption(selectTestId: string, optionText: string) {
  const select = byTestId(selectTestId)
  const input = select.querySelector('input')
  const popperId = input?.getAttribute('aria-controls')
  select.click()
  await settle()
  const scope = popperId ? document.getElementById(popperId) : document.body
  const item = [
    ...(scope ?? document.body).querySelectorAll<HTMLElement>('.el-select-dropdown__item'),
  ].find((o) => o.textContent?.includes(optionText))
  if (!item) throw new Error(`下拉未出现选项：${optionText}`)
  item.click()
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

describe('OMP 公告设置页 · mock 模式', () => {
  it('种子三态呈现：状态标签/受众/永久展示与页面口径注记', async () => {
    const wrapper = await mountPage(AnnouncementsView)
    expect(wrapper.text()).toContain('不设删除')
    const rows = tableRows()
    expect(rows).toHaveLength(5)
    expect(
      rows.some((r) => r.includes('2026 年春节假期仓库作业安排') && r.includes('已发布')),
    ).toBe(true)
    expect(rows.some((r) => r.includes('指定客户（1 家）'))).toBe(true)
    expect(rows.some((r) => r.includes('旺季尾程时效提示（草稿）') && r.includes('草稿'))).toBe(
      true,
    )
    expect(rows.some((r) => r.includes('旧版包装规范通知') && r.includes('已废弃'))).toBe(true)
  })

  it('动作面：已发布无编辑入口、已废弃无动作、全页无删除入口', async () => {
    await mountPage(AnnouncementsView)
    // 已发布（id=1）：只有详情 + 废弃，无编辑/发布
    expect(maybeTestId('omp-announcements-row-detail-1')).toBeTruthy()
    expect(maybeTestId('omp-announcements-row-edit-1')).toBeNull()
    expect(maybeTestId('omp-announcements-row-publish-1')).toBeNull()
    expect(maybeTestId('omp-announcements-row-discard-1')).toBeTruthy()
    // 草稿（id=4）：详情 + 编辑 + 发布 + 废弃齐
    expect(maybeTestId('omp-announcements-row-edit-4')).toBeTruthy()
    expect(maybeTestId('omp-announcements-row-publish-4')).toBeTruthy()
    // 已废弃（id=5）：仅详情
    expect(maybeTestId('omp-announcements-row-edit-5')).toBeNull()
    expect(maybeTestId('omp-announcements-row-publish-5')).toBeNull()
    expect(maybeTestId('omp-announcements-row-discard-5')).toBeNull()
    // 全页不存在任何删除动作
    const buttons = [...document.body.querySelectorAll('button')].map((b) => b.textContent?.trim())
    expect(buttons).not.toContain('删除')
  })

  it('筛选：状态选已发布收为 3 行；名称含「入库」收为 1 行', async () => {
    await mountPage(AnnouncementsView)
    await pickSelectOption('omp-announcements-status-select', '已发布')
    byTestId('omp-announcements-query').click()
    await settle()
    expect(tableRows()).toHaveLength(3)
    byTestId('omp-announcements-reset').click()
    await settle()
    expect(tableRows()).toHaveLength(5)
    await setInputValue('omp-announcements-keyword-input', '入库')
    byTestId('omp-announcements-query').click()
    await settle()
    const rows = tableRows()
    expect(rows).toHaveLength(1)
    expect(rows[0]).toContain('入库预约通道升级通知')
  })

  it('新建：填名称/正文保存落草稿行；名称为空回 BV 原文落弹窗', async () => {
    await mountPage(AnnouncementsView)
    byTestId('omp-announcements-create').click()
    await settleLong()
    byTestId('omp-announcements-dialog-confirm').click()
    await settle()
    expect(byTestId('omp-announcements-dialog-error').textContent).toContain('公告名称不能为空')
    await setInputValue('omp-announcements-title-input', '端午假期安排')
    await setInputValue('omp-announcements-content-input', '<p>端午放假一天</p>')
    byTestId('omp-announcements-dialog-confirm').click()
    await settle()
    const rows = tableRows()
    expect(rows.some((r) => r.includes('端午假期安排') && r.includes('草稿'))).toBe(true)
  })

  it('附件草稿流：先保存草稿再上传，失败可重试，成功可下载/移除', async () => {
    await mountPage(AnnouncementsView)
    byTestId('omp-announcements-create').click()
    await settleLong()
    expect(byTestId('omp-announcements-attachment-draft-note').textContent).toContain(
      '先保存为草稿',
    )
    expect((byTestId('omp-announcements-attachment-upload') as HTMLButtonElement).disabled).toBe(
      true,
    )
    await setInputValue('omp-announcements-title-input', '带附件公告')
    await setInputValue('omp-announcements-content-input', '<p>见附件</p>')
    byTestId('omp-announcements-dialog-confirm').click()
    await settle()
    expect((byTestId('omp-announcements-attachment-upload') as HTMLButtonElement).disabled).toBe(
      false,
    )

    await setAttachmentFiles([
      new File(['%PDF-1.4'], '工具.exe', { type: 'application/octet-stream' }),
    ])
    expect(byTestId('omp-announcements-dialog-error').textContent).toContain(
      '附件扩展名不支持: exe',
    )
    expect(byTestId('omp-announcements-attachment-retry-1')).toBeTruthy()
    expect(byTestId('omp-announcements-attachment-progress-1')).toBeTruthy()
    byTestId('omp-announcements-attachment-pending-remove-1').click()
    await settle()

    await setAttachmentFiles([
      new File(['%PDF-1.4\nattachment'], '说明.pdf', { type: 'application/pdf' }),
    ])
    const list = byTestId('omp-announcements-attachment-list')
    expect(list.textContent).toContain('说明.pdf')
    expect(list.textContent).toContain('可下载')
    expect(list.textContent).toContain('未扫描')
    const download = stubBrowserDownload()
    byTestId('omp-announcements-attachment-download-403').click()
    await settle()
    expect(download.createObjectURL).toHaveBeenCalled()
    expect(download.click).toHaveBeenCalled()
    byTestId('omp-announcements-attachment-remove-403').click()
    await settle()
    expect(maybeTestId('omp-announcements-attachment-item-403')).toBeNull()
  })

  it('草稿种子附件：READY 可下载、LEGACY 明示不可用且可移除', async () => {
    await mountPage(AnnouncementsView)
    byTestId('omp-announcements-row-edit-4').click()
    await settleLong()
    expect(byTestId('omp-announcements-attachment-item-401').textContent).toContain('可下载')
    expect(byTestId('omp-announcements-attachment-unavailable-402').textContent).toContain(
      '不可下载',
    )
    expect(byTestId('omp-announcements-attachment-item-402').textContent).toContain(
      '存量附件不可用',
    )
    byTestId('omp-announcements-attachment-remove-402').click()
    await settle()
    expect(maybeTestId('omp-announcements-attachment-item-402')).toBeNull()
  })

  it('发布与废弃：草稿发布落已发布；废弃确认文案点明不可见 + 记录保留，确认后终态', async () => {
    await mountPage(AnnouncementsView)
    byTestId('omp-announcements-row-publish-4').click()
    await settleLong()
    bodyButton('确认发布').click()
    await settle()
    let rows = tableRows()
    expect(rows.some((r) => r.includes('旺季尾程时效提示（草稿）') && r.includes('已发布'))).toBe(
      true,
    )
    expect(maybeTestId('omp-announcements-row-edit-4')).toBeNull()
    byTestId('omp-announcements-row-discard-4').click()
    await settleLong()
    const box = [...document.body.querySelectorAll('.el-message-box')].find((b) =>
      b.textContent?.includes('废弃后客户'),
    )
    expect(box?.textContent).toContain('废弃后客户在 OMS 不再可见')
    expect(box?.textContent).toContain('公告记录保留在系统中可查')
    bodyButton('确认废弃').click()
    await settle()
    rows = tableRows()
    expect(rows.some((r) => r.includes('旺季尾程时效提示（草稿）') && r.includes('已废弃'))).toBe(
      true,
    )
    expect(maybeTestId('omp-announcements-row-discard-4')).toBeNull()
  })

  it('详情抽屉：正文、指定客户名称、附件追溯下载与存量不可用呈现', async () => {
    await mountPage(AnnouncementsView)
    byTestId('omp-announcements-row-detail-2').click()
    await settleLong()
    const drawer = byTestId('omp-announcements-detail-drawer')
    expect(drawer.textContent).toContain('入库预约通道升级通知')
    expect(drawer.textContent).toContain('5PAE001')
    byTestId('omp-announcements-row-detail-1').click()
    await settle()
    expect(drawer.textContent).toContain('春节假期作业安排.pdf')
    expect(drawer.textContent).toContain('存量附件不可用')
    expect(byTestId('omp-announcements-detail-attachment-unavailable-102')).toBeTruthy()
    expect(byTestId('omp-announcements-detail-attachment-note').textContent).toContain(
      '不可新增或移除附件',
    )
    const download = stubBrowserDownload()
    byTestId('omp-announcements-detail-attachment-download-101').click()
    await settle()
    expect(download.createObjectURL).toHaveBeenCalled()
    expect(download.click).toHaveBeenCalled()
  })
})
