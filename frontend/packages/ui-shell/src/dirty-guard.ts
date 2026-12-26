import { onBeforeUnmount, onMounted, ref, type Ref } from 'vue'
import { onBeforeRouteLeave } from 'vue-router'
import {
  createDirtyTracker,
  dirtyCloseMessage,
  dirtyLeaveMessage,
  guardBeforeUnload,
} from '@fleex/shared'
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

/** Element Plus el-dialog before-close 回调签名：调 done() 才关，done(true)/不调留窗 */
export type DirtyDialogBeforeClose = (done: (cancel?: boolean) => void) => void

export interface DirtyDialogCloseOptions {
  /** 关闭确认文案，默认 dirtyCloseMessage() */
  message?: string
  /** 保存进行中判定：busy 时不关也不弹确认，防确认丢弃与保存成功竞态 */
  busy?: () => boolean
  confirm?: ConfirmFn
}

/**
 * 脏弹窗关闭守卫（深挖二十四轮·前端）：补 useDirtyLeaveGuard 管不到的
 * 弹窗关闭路——X/ESC/遮罩走 el-dialog :before-close，取消按钮走
 * requestClose(() => visible = false)，两路共用同一 confirmDiscard。
 * 干净同步放行零延迟；脏时确认（取消留窗）；确认未决期间防重入
 * （ESC 关确认框可能同时触发底层弹窗 ESC 监听，不叠第二个确认框）。
 * 保存成功程序化置 visible=false 不触发 before-close，不误拦——
 * 保存路径不要改走 requestClose。
 */
export function useDirtyDialogClose(
  isDirty: () => boolean,
  testId: string,
  options: DirtyDialogCloseOptions = {},
): {
  beforeClose: DirtyDialogBeforeClose
  requestClose: (close: () => void) => Promise<boolean>
  saving: Ref<boolean>
  runSaving: (save: () => Promise<void>) => Promise<boolean>
} {
  const confirm = options.confirm ?? confirmBox
  let pending = false
  // 深挖三十一轮：saving busy 内置（销 §121「编辑弹窗 saving busy
  // 全量 opt-in」登记）——保存走 runSaving 即自动防重入 + saving
  // 期间关窗守卫 busy 不关（与 options.busy 或判，兼容既有外部
  // saving 面）；按钮绑 :loading="saving" :disabled="saving"。
  const saving = ref(false)
  const isBusy = () => saving.value || (options.busy?.() ?? false)
  async function runSaving(save: () => Promise<void>): Promise<boolean> {
    if (saving.value) return false
    saving.value = true
    try {
      await save()
      return true
    } finally {
      saving.value = false
    }
  }
  async function confirmDiscard(): Promise<boolean> {
    if (isBusy()) return false
    if (!isDirty()) return true
    if (pending) return false
    pending = true
    try {
      await confirm(options.message ?? dirtyCloseMessage(), '未保存修改', {
        type: 'warning',
        testId,
      })
      return true
    } catch {
      return false
    } finally {
      pending = false
    }
  }
  const beforeClose: DirtyDialogBeforeClose = (done) => {
    if (isBusy()) {
      done(true)
      return
    }
    if (!isDirty()) {
      done()
      return
    }
    if (pending) return
    void confirmDiscard().then((ok) => (ok ? done() : done(true)))
  }
  async function requestClose(close: () => void): Promise<boolean> {
    if (!(await confirmDiscard())) return false
    close()
    return true
  }
  return { beforeClose, requestClose, saving, runSaving }
}

/**
 * P1 编辑弹窗一站式脏守卫（深挖二十六轮·前端）：快照 tracker + 离开
 * 守卫 + 关闭路。snapshot 关闭时回 null、打开时回表单值（排除
 * visible/error/选项源）；打开填值后 markClean 设基线，保存成功
 * markClean，el-dialog @closed 绑 onClosed 重设基线防关后假脏。
 * 取消按钮走 requestClose(() => visible = false)，X/ESC/遮罩走
 * :before-close。testId 沿 …-dirty-leave-dialog / …-dirty-close-dialog。
 */
export function useDirtyFormDialog<T>(
  snapshot: () => T,
  testIds: { leave: string; close: string },
  options: DirtyDialogCloseOptions = {},
): {
  isDirty: () => boolean
  markClean: () => void
  onClosed: () => void
  beforeClose: DirtyDialogBeforeClose
  requestClose: (close: () => void) => Promise<boolean>
  saving: Ref<boolean>
  runSaving: (save: () => Promise<void>) => Promise<boolean>
} {
  const tracker = createDirtyTracker(snapshot())
  const isDirty = () => tracker.isDirty(snapshot())
  useDirtyLeaveGuard(isDirty, testIds.leave, options.confirm)
  const { beforeClose, requestClose, saving, runSaving } = useDirtyDialogClose(
    isDirty,
    testIds.close,
    options,
  )
  const markClean = () => tracker.markClean(snapshot())
  return { isDirty, markClean, onClosed: markClean, beforeClose, requestClose, saving, runSaving }
}
