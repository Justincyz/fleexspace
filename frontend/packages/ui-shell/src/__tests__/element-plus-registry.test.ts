import { readdirSync, readFileSync, statSync } from 'node:fs'
import { join } from 'node:path'
import { describe, expect, it } from 'vitest'
import { elementPlusComponents, vendorChunks } from '../index'

/**
 * A22 按需引入完备性钉：三端模板实际用到的每个 `<el-*>` 标签都必须
 * 在 ui-shell 注册清单内（漏注册 = 页面空组件，构建不报错、运行才
 * 暴露，故机械扫描源码钉死）；样式导入与注册清单同集。
 */
function vueFiles(dir: string): string[] {
  return readdirSync(dir).flatMap((name) => {
    const path = join(dir, name)
    if (statSync(path).isDirectory()) return vueFiles(path)
    return name.endsWith('.vue') ? [path] : []
  })
}

function kebab(componentName: string): string {
  return componentName
    .replace(/^El/, 'el-')
    .replace(/([a-z0-9])([A-Z])/g, '$1-$2')
    .toLowerCase()
}

describe('Element Plus 按需注册完备性（A22）', () => {
  it('三端模板 el-* 标签集 ⊆ 注册清单，样式导入同集', () => {
    const appsDir = join(process.cwd(), '..', '..', 'apps')
    const used = new Set<string>()
    for (const app of ['omp', 'oms', 'wms']) {
      for (const file of vueFiles(join(appsDir, app, 'src'))) {
        for (const match of readFileSync(file, 'utf8').matchAll(/<(el-[a-z-]+)/g)) {
          used.add(match[1]!)
        }
      }
    }
    const registered = new Set(
      elementPlusComponents.map((c) => kebab((c as { name?: string }).name ?? '')),
    )
    expect([...used].filter((tag) => !registered.has(tag))).toEqual([])

    const styles = readFileSync(join(process.cwd(), 'src', 'element-plus-styles.ts'), 'utf8')
    for (const tag of registered) {
      expect(styles).toContain(`components/${tag.slice(3)}/style/css`)
    }
    // 命令式服务样式（ElMessage / ElMessageBox 非模板标签）
    expect(styles).toContain('components/message/style/css')
    expect(styles).toContain('components/message-box/style/css')
  })

  it('vendorChunks：element-plus / vue 生态拆包，其余留应用 chunk', () => {
    expect(vendorChunks('/x/node_modules/element-plus/es/index.mjs')).toBe('vendor-element-plus')
    expect(vendorChunks('/x/node_modules/vue/dist/vue.esm.js')).toBe('vendor-vue')
    expect(vendorChunks('/x/node_modules/vue-router/dist/index.mjs')).toBe('vendor-vue')
    expect(vendorChunks('/x/apps/omp/src/views/HomeView.vue')).toBeUndefined()
  })
})
