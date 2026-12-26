/**
 * 脏表单离开提示判定（深挖四轮·前端）：表单值与基线快照按值比较，
 * 改回原值自动恢复干净；提交成功 markClean 以新值重设基线。
 * 页面侧接线：onBeforeRouteLeave 脏时 confirmBox 确认，
 * beforeunload 脏时浏览器原生提示（guardBeforeUnload）。
 */
/**
 * 稳定序列化（深挖十九轮补边界）：Date/File/Blob/Map/Set 此前落
 * Object.entries 恒为 `{}`，任意两值恒等漏报脏；NaN/±Infinity 与
 * null 同为 "null"；BigInt/循环引用直接抛错打断路由守卫。现逐型
 * 显式编码：Date 取 ISO、File/Blob 取元数据、Map/Set 展开排序
 * （勾选集换序不假脏）、特殊数哨兵、循环引用占位不抛。
 */
function stableStringify(value: unknown, seen = new WeakSet<object>()): string {
  if (value === null) return 'null'
  if (typeof value === 'number') {
    if (Number.isNaN(value)) return '"#NaN"'
    if (!Number.isFinite(value)) return value > 0 ? '"#Infinity"' : '"#-Infinity"'
    return JSON.stringify(value)
  }
  if (typeof value === 'bigint') return `"#bigint:${value.toString()}"`
  if (typeof value !== 'object') return JSON.stringify(value) ?? 'undefined'
  // 深挖二十八轮：Invalid Date 的 toISOString 抛 RangeError，路由守卫内
  // 调用即守卫崩溃；编码哨兵与有效日期恒不等。
  if (value instanceof Date) {
    return Number.isNaN(value.getTime()) ? '"#date:invalid"' : `"#date:${value.toISOString()}"`
  }
  if (typeof Blob !== 'undefined' && value instanceof Blob) {
    const file = value as File
    return `"#blob:${file.name ?? ''}:${value.size}:${value.type}:${file.lastModified ?? ''}"`
  }
  if (seen.has(value)) return '"#cycle"'
  seen.add(value)
  try {
    if (Array.isArray(value)) {
      return `[${value.map((v) => stableStringify(v, seen)).join(',')}]`
    }
    if (value instanceof Map) {
      const entries = [...value.entries()]
        .map(([k, v]) => `${stableStringify(k, seen)}:${stableStringify(v, seen)}`)
        .sort()
      return `#map{${entries.join(',')}}`
    }
    if (value instanceof Set) {
      const items = [...value.values()].map((v) => stableStringify(v, seen)).sort()
      return `#set[${items.join(',')}]`
    }
    const entries = Object.entries(value as Record<string, unknown>)
      .filter(([, v]) => v !== undefined)
      .sort(([a], [b]) => a.localeCompare(b))
    return `{${entries
      .map(([k, v]) => `${JSON.stringify(k)}:${stableStringify(v, seen)}`)
      .join(',')}}`
  } finally {
    seen.delete(value)
  }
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

/** 弹窗关闭路文案（深挖二十四轮）：X/ESC/遮罩/取消关闭脏弹窗时确认 */
export function dirtyCloseMessage(): string {
  return '表单有未保存的修改，关闭后将丢失，确定关闭吗？'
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
