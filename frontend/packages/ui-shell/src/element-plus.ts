import type { App, Component } from 'vue'
import {
  ElAlert,
  ElAside,
  ElBadge,
  ElButton,
  ElCard,
  ElCheckbox,
  ElCol,
  ElConfigProvider,
  ElContainer,
  ElDatePicker,
  ElDescriptions,
  ElDescriptionsItem,
  ElDialog,
  ElDrawer,
  ElDropdown,
  ElDropdownItem,
  ElDropdownMenu,
  ElEmpty,
  ElForm,
  ElFormItem,
  ElHeader,
  ElInput,
  ElInputNumber,
  ElLink,
  ElMain,
  ElMenu,
  ElMenuItem,
  ElOption,
  ElPagination,
  ElProgress,
  ElRadio,
  ElRadioButton,
  ElRadioGroup,
  ElRate,
  ElRow,
  ElSelect,
  ElSkeleton,
  ElSubMenu,
  ElSwitch,
  ElTabPane,
  ElTable,
  ElTableColumn,
  ElTabs,
  ElTag,
  ElTimeline,
  ElTimelineItem,
  ElTree,
} from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'

/**
 * Element Plus 按需引入（盘点 A22 收口）：三端模板实际用到的组件
 * 全集（源码 `<el-*>` 机械盘点 46 个（深挖三十七轮增 ElRate 满意度评分；UI UX 模板层增 ElSkeleton 骨架） + ElConfigProvider 语言包壳）
 * 在此显式注册，替代原三端 main.ts 的全量 `app.use(ElementPlus)` +
 * 全量 CSS。新增 el-* 组件时必须同步补本清单与 element-plus-styles
 * 的样式导入，否则页面渲染为空组件——清单与模板的对应关系由
 * ui-shell 单测机械核对（扫三端模板标签集 ⊆ 注册集）。
 * 命令式服务（ElMessage / ElMessageBox）由各页面/confirm 具名导入，
 * 其样式在 element-plus-styles 一并导入。
 */
export const elementPlusComponents: Component[] = [
  ElAlert,
  ElAside,
  ElBadge,
  ElButton,
  ElCard,
  ElCheckbox,
  ElCol,
  ElConfigProvider,
  ElContainer,
  ElDatePicker,
  ElDescriptions,
  ElDescriptionsItem,
  ElDialog,
  ElDrawer,
  ElDropdown,
  ElDropdownItem,
  ElDropdownMenu,
  ElEmpty,
  ElForm,
  ElFormItem,
  ElHeader,
  ElInput,
  ElInputNumber,
  ElLink,
  ElMain,
  ElMenu,
  ElMenuItem,
  ElOption,
  ElPagination,
  ElProgress,
  ElRadio,
  ElRadioButton,
  ElRadioGroup,
  ElRate,
  ElRow,
  ElSelect,
  ElSkeleton,
  ElSubMenu,
  ElSwitch,
  ElTabPane,
  ElTable,
  ElTableColumn,
  ElTabs,
  ElTag,
  ElTimeline,
  ElTimelineItem,
  ElTree,
]

/**
 * 全局中文语言包（三端一致）：日期面板、分页、空态与 ElMessageBox
 * 默认按钮（确定/取消）统一中文。真实应用经 App.vue 的
 * ElConfigProvider 注入；组件测试以全量插件 + 本选项挂载，
 * 避免测试渲染与真实应用 locale 分叉。
 */
export const elementPlusOptions = { locale: zhCn }
export const elementPlusLocale = zhCn

/** 按需注册全部在用组件（替代全量插件安装）。 */
export function installElementPlus(app: App): void {
  for (const component of elementPlusComponents) {
    const name = (component as { name?: string }).name
    if (name) app.component(name, component)
  }
}
