import { createApp } from 'vue'
import ElementPlus from 'element-plus'
import 'element-plus/dist/index.css'
import App from './App.vue'
import { elementPlusOptions } from './element-plus'
import { router } from './router'

createApp(App).use(ElementPlus, elementPlusOptions).use(router).mount('#app')
