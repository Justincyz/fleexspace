import { onBeforeUnmount, onMounted } from 'vue'
import { onBeforeRouteLeave } from 'vue-router'
import { dirtyLeaveMessage, guardBeforeUnload } from '@fleex/shared'
import { confirmBox } from './confirm.js'

type ConfirmFn = typeof confirmBox

/**
 * 脏表单离开守卫组合式（深挖七轮·前端）：路由离开时脏则确认
 * （取消留页、确认放行），beforeunload 脏时浏览器原生提示，
 * 组件卸载自动注销。页面只提供 isDirty 判定（通常
 * dialogVisible && tracker.isDirty(form)）与确认框 testId，
 * 替代各页手写 onBeforeRouteLeave + guardBeforeUnload 样板。
 */
export function useDirtyLeaveGuard(
  isDirty: () => boolean,
  testId: string,
  confirm: ConfirmFn = confirmBox,
): void {
  let disposeUnloadGuard: (() => void) | undefined
  onMounted(() => {
    disposeUnloadGuard = guardBeforeUnload(isDirty)
  })
  onBeforeUnmount(() => disposeUnloadGuard?.())
  onBeforeRouteLeave(async () => {
    if (!isDirty()) return true
    try {
      await confirm(dirtyLeaveMessage(), '未保存修改', { type: 'warning', testId })
      return true
    } catch {
      return false
    }
  })
}
