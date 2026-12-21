/**
 * 脏表单离开提示判定（深挖四轮·前端）：表单值与基线快照按值比较，
 * 改回原值自动恢复干净；提交成功 markClean 以新值重设基线。
 * 页面侧接线：onBeforeRouteLeave 脏时 confirmBox 确认，
 * beforeunload 脏时浏览器原生提示（guardBeforeUnload）。
 */
function stableStringify(value: unknown): string {
  if (value === null || typeof value !== 'object') return JSON.stringify(value) ?? 'undefined'
  if (Array.isArray(value)) return `[${value.map(stableStringify).join(',')}]`
  const entries = Object.entries(value as Record<string, unknown>)
    .filter(([, v]) => v !== undefined)
    .sort(([a], [b]) => a.localeCompare(b))
  return `{${entries.map(([k, v]) => `${JSON.stringify(k)}:${stableStringify(v)}`).join(',')}}`
}

export interface DirtyTracker<T> {
  isDirty(current: T): boolean
  markClean(current: T): void
}

export function createDirtyTracker<T>(initial: T): DirtyTracker<T> {
  let baseline = stableStringify(initial)
  return {
    isDirty: (current) => stableStringify(current) !== baseline,
    markClean: (current) => {
      baseline = stableStringify(current)
    },
  }
}

export function dirtyLeaveMessage(): string {
  return '表单有未保存的修改，离开后将丢失，确定离开吗？'
}

/** 注册 beforeunload：脏时触发浏览器原生离开提示；返回注销函数 */
export function guardBeforeUnload(isDirty: () => boolean): () => void {
  const handler = (event: BeforeUnloadEvent) => {
    if (!isDirty()) return
    event.preventDefault()
    event.returnValue = ''
  }
  window.addEventListener('beforeunload', handler)
  return () => window.removeEventListener('beforeunload', handler)
}
