import { createApp } from 'vue'
import { createPinia } from 'pinia'
import App from './App.vue'
import router from './router'
import { initTheme } from './composables/useTheme'

/* 全局样式（沿用原型设计体系） */
import './styles/base.css'
import './styles/layout.css'
import './styles/workbench.css'
import './styles/ticket.css'
import './styles/grant.css'
import './styles/rollback.css'
import './styles/theme.css'

// 挂载前先定主题，避免刷新时先闪一下浅色
initTheme()

createApp(App).use(createPinia()).use(router).mount('#app')
