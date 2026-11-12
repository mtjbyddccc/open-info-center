/// <reference types="vite/client" />

declare module '*.vue' {
  import type { DefineComponent } from 'vue'
  const component: DefineComponent<{}, {}, any>
  export default component
}

/** 客户端环境变量（取值见 .env.example） */
interface ImportMetaEnv {
  /** 服务端 API 前缀，如 http://127.0.0.1:8080/api/v1 */
  readonly VITE_API_BASE_URL: string
  /** 是否走本地 mock 数据（阶段 2 接真实服务端后置 false） */
  readonly VITE_USE_MOCK: string
}

interface ImportMeta {
  readonly env: ImportMetaEnv
}
