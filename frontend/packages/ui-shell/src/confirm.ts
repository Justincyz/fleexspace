import { ElMessageBox, type ElMessageBoxOptions } from 'element-plus'
import { tagMessageBox } from '@fleex/shared'

/**
 * 命令式确认框统一入口（盘点 A14；A22 抽共享壳，三端共用一份）：
 * 与 ElMessageBox.confirm 同签名同语义（确认 resolve、取消/关闭
 * reject，调用方 try/catch 口径不变），多一个必填 testId——框同步
 * 渲染后立即打标（框本体 testId、按钮 testId-confirm/-cancel），
 * 自动化按 testid 定位，不再走 `.el-message-box` + 按钮文案。
 * 新增确认框一律走本入口并给 testId（命名 `<端>-<页面>-<动作>-dialog`）。
 */
export function confirmBox(
  message: string,
  title: string,
  options: ElMessageBoxOptions & { testId: string },
): Promise<string> {
  const { testId, ...rest } = options
  const promise = ElMessageBox.confirm(message, title, rest)
  tagMessageBox(testId)
  return promise
}
