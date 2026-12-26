import { ElMessageBox, type ElMessageBoxOptions } from 'element-plus'
import { tagMessageBox } from '@fleex/shared'

/**
 * 命令式确认框统一入口（盘点 A14；A22 抽共享壳，三端共用一份）：
 * 与 ElMessageBox.confirm 同签名同语义（确认 resolve、取消/关闭
 * reject，调用方 try/catch 口径不变），多一个必填 testId——框同步
 * 渲染后立即打标（框本体 testId、按钮 testId-confirm/-cancel），
 * 自动化按 testid 定位，不再走 `.el-message-box` + 按钮文案。
 * 新增确认框一律走本入口并给 testId（命名 `<端>-<页面>-<动作>-dialog`）。
 *
 * 防重入单例（深挖三十一轮，销 §121 登记）：同 testId 未决期间重复
 * 调用（双击删除/连点确认入口）返回同一 promise、只开一个框，防
 * 叠框与确认后动作双发；不同 testId 互不阻塞；落定（确认/取消/
 * 关闭）即清理登记可再开。注意：同 testId 不同文案的并发调用以
 * 首框为准——testId 本就应唯一标识一个确认动作。
 */
const pendingByTestId = new Map<string, Promise<string>>()

export function confirmBox(
  message: string,
  title: string,
  options: ElMessageBoxOptions & { testId: string },
): Promise<string> {
  const { testId, ...rest } = options
  const pending = pendingByTestId.get(testId)
  if (pending) return pending
  const promise = ElMessageBox.confirm(message, title, rest) as Promise<string>
  pendingByTestId.set(testId, promise)
  const clear = () => {
    if (pendingByTestId.get(testId) === promise) pendingByTestId.delete(testId)
  }
  promise.then(clear, clear)
  tagMessageBox(testId)
  return promise
}
