/**
 * 命令式确认框（ElMessageBox.confirm）testid 打标（盘点 A14，销 frontend §13.1
 * 「命令式弹窗无模板节点未打标」登记）。
 *
 * ElMessageBox 由脚本动态创建、无模板节点，选项面也没有 data-testid 透传；
 * 但其渲染是同步的（render + appendChild 在 confirm() 返回前完成），故调用方
 * 在 confirm() 返回后立即对 body 内最后一个 .el-message-box 打标即可——该框
 * 必为本次调用刚创建的框。框本体打 testId，确认/取消按钮打
 * `${testId}-confirm` / `${testId}-cancel`，与模板弹窗
 * （`<页>-dialog` + `-dialog-confirm` / `-dialog-cancel`）同约定，
 * 自动化不再走 `.el-message-box` + 按钮文案定位。
 *
 * 本函数只做 DOM 打标、不依赖 element-plus（shared 不引入 EP 依赖）；
 * 三端各自的 confirm.ts 薄包装负责调 ElMessageBox.confirm 后调用本函数。
 * 找不到框（非浏览器环境等）时静默返回 false，不阻断业务确认流。
 */
export function tagMessageBox(testId: string, root: ParentNode = document): boolean {
  const boxes = root.querySelectorAll('.el-message-box')
  const box = boxes[boxes.length - 1]
  if (!box) return false
  const apply = () => {
    // 同 testId 旧框（关闭过渡未离场）先摘标记，保证任一时刻 testid 唯一，
    // 自动化不会定位到已关闭的残留框
    for (const id of [testId, `${testId}-confirm`, `${testId}-cancel`]) {
      root.querySelectorAll(`[data-testid="${id}"]`).forEach((el) => {
        if (!box.contains(el) && el !== box) el.removeAttribute('data-testid')
      })
    }
    box.setAttribute('data-testid', testId)
    const buttons = Array.from(
      box.querySelectorAll<HTMLButtonElement>('.el-message-box__btns button'),
    )
    // 确认按钮带 el-button--primary（EP 固定渲染）；无 primary 时回落最后一个按钮
    const confirmBtn =
      buttons.find((b) => b.classList.contains('el-button--primary')) ?? buttons[buttons.length - 1]
    const cancelBtn = buttons.find((b) => b !== confirmBtn)
    confirmBtn?.setAttribute('data-testid', `${testId}-confirm`)
    cancelBtn?.setAttribute('data-testid', `${testId}-cancel`)
  }
  apply()
  // 取消按钮在 EP 内部 visible 翻转后的重渲染才入 DOM（首帧只有确认按钮，
  // 组件测试实证），微任务在 Vue flush 之后对同一框元素复打一次补齐
  queueMicrotask(apply)
  return true
}
