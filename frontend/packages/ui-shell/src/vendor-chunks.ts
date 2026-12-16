/**
 * Vite/Rollup 分包口径（盘点 A22 收口）：三端 vite.config 共用——
 * Element Plus 与 Vue 生态拆独立 vendor chunk（长缓存、与业务代码
 * 分离下载），业务代码与 shared/ui-shell 留应用 chunk。原三端为
 * 单 chunk（JS 1.47–1.77 MB），分包后首屏并行加载且 vendor 可
 * 跨版本缓存。函数签名与 Rollup manualChunks 一致。
 */
export function vendorChunks(id: string): string | undefined {
  if (id.includes('node_modules/element-plus/')) return 'vendor-element-plus'
  if (
    id.includes('node_modules/vue/') ||
    id.includes('node_modules/@vue/') ||
    id.includes('node_modules/vue-router/')
  ) {
    return 'vendor-vue'
  }
  return undefined
}
