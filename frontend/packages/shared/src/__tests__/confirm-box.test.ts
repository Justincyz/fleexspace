// @vitest-environment jsdom
import { afterEach, describe, expect, it } from 'vitest'
import { tagMessageBox } from '../confirm-box'

/**
 * 盘点 A14：命令式确认框 testid 打标。EP 同步渲染 .el-message-box，
 * tagMessageBox 对 body 内最后一个框打标（框本体 + 确认/取消按钮）。
 */
function fakeBox(primaryFirst = false): HTMLElement {
  const box = document.createElement('div')
  box.className = 'el-message-box'
  const btns = document.createElement('div')
  btns.className = 'el-message-box__btns'
  const cancel = document.createElement('button')
  cancel.textContent = '取消'
  const confirm = document.createElement('button')
  confirm.className = 'el-button el-button--primary'
  confirm.textContent = '确定'
  if (primaryFirst) btns.append(confirm, cancel)
  else btns.append(cancel, confirm)
  box.append(btns)
  document.body.append(box)
  return box
}

afterEach(() => {
  document.body.innerHTML = ''
})

describe('tagMessageBox（盘点 A14）', () => {
  it('框本体与确认/取消按钮打 testid（确认按 primary 类识别）', () => {
    const box = fakeBox()
    expect(tagMessageBox('omp-pricing-discard-plan-dialog')).toBe(true)
    expect(box.getAttribute('data-testid')).toBe('omp-pricing-discard-plan-dialog')
    expect(
      box.querySelector('[data-testid="omp-pricing-discard-plan-dialog-confirm"]')?.textContent,
    ).toBe('确定')
    expect(
      box.querySelector('[data-testid="omp-pricing-discard-plan-dialog-cancel"]')?.textContent,
    ).toBe('取消')
  })

  it('多框并存只打最后一个（本次调用刚创建的框），旧框标记不动', () => {
    const old = fakeBox()
    old.setAttribute('data-testid', 'old-dialog')
    const fresh = fakeBox()
    expect(tagMessageBox('new-dialog')).toBe(true)
    expect(old.getAttribute('data-testid')).toBe('old-dialog')
    expect(fresh.getAttribute('data-testid')).toBe('new-dialog')
  })

  it('无框时返回 false 不抛错（不阻断业务确认流）', () => {
    expect(tagMessageBox('x-dialog')).toBe(false)
  })
})
