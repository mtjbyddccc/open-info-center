import { createApp } from 'vue'
import { createPinia } from 'pinia'
import App from './App.vue'
import router from './router'

/* 全局样式（沿用原型设计体系） */
import './styles/base.css'
import './styles/layout.css'
import './styles/workbench.css'
import './styles/ticket.css'
import './styles/grant.css'
import './styles/rollback.css'

createApp(App).use(createPinia()).use(router).mount('#app')
