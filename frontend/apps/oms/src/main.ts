import { createApp } from 'vue'
import { installElementPlus } from '@fleex/ui-shell'
import '@fleex/ui-shell/element-plus-styles'
import './styles/tokens.css'
import App from './App.vue'
import { router } from './router'

// A22 按需引入：只注册三端模板在用组件 + 对应样式（见 ui-shell 清单），
// 替代全量 ElementPlus 插件与全量 CSS；locale 经 App.vue ElConfigProvider 注入。
const app = createApp(App)
installElementPlus(app)
app.use(router).mount('#app')
