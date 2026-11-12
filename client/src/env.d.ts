/// <reference types="vite/client" />

declare module '*.vue' {
  import type { DefineComponent } from 'vue'
  const component: DefineComponent<{}, {}, any>
  export default component
}

/** 客户端环境变量（取值见 .env.example） */
interface ImportMetaEnv {
  /** 服务端 API 前缀（含 /api/v1），如 http://127.0.0.1:8099/api/v1 */
  readonly VITE_API_BASE_URL: string
  /** 是否走本地 mock 数据（阶段 2 接真实服务端后置 false） */
  readonly VITE_USE_MOCK: string
  /** 上报给服务端的客户端协议版本（默认 1.0.0，低于服务端最低版本会被拒登） */
  readonly VITE_CLIENT_VERSION: string
}

interface ImportMeta {
  readonly env: ImportMetaEnv
}

/** preload 暴露的具名 IPC 桥（见 electron/preload.js） */
interface InfocenterBridge {
  appInfo: () => Promise<{ version: string; platform: string }>
  openExternal: (url: string) => Promise<void>
  isElectron: boolean
}

interface Window {
  infocenter?: InfocenterBridge
}
