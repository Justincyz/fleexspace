/**
 * 多面并行加载分面（深挖三十一轮·前端，销 §121「Promise.all 未分面
 * 余文件」登记）：目录/主队列/副面成对加载时一面失败只回落该面
 * fallback 并收集错误供页面独立明示，不再 Promise.all 拖死其余面
 * （主队列已加载却因目录失败整页空白/误报）。错误不吞：errors 原样
 * 返回，调用方必须落错误区（pageErrorText），禁止静默。
 */
export async function settleFaces<T extends readonly unknown[]>(
  promises: { [K in keyof T]: Promise<T[K]> },
  fallbacks: { [K in keyof T]: T[K] | null },
): Promise<{ values: { [K in keyof T]: T[K] | null }; errors: unknown[] }> {
  const settled = await Promise.allSettled(promises as Promise<unknown>[])
  const errors: unknown[] = []
  const values = settled.map((result, index) => {
    if (result.status === 'fulfilled') return result.value
    errors.push(result.reason)
    return fallbacks[index]
  })
  return { values: values as { [K in keyof T]: T[K] | null }, errors }
}
