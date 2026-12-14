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
  /** 上报给服务端的客户端协议版本（默认 1.0.0，低于服务端最低版本会被拒登） */
  readonly VITE_CLIENT_VERSION: string
}

interface ImportMeta {
  readonly env: ImportMetaEnv
}

/** preload 暴露的具名 IPC 桥（见 electron/preload.js） */
interface InfocenterBridge {
  appInfo: () => Promise<{ version: string; platform: string }>
  openExternal: (url: string) => Promise<boolean>
  /** 退出客户端（强制升级弹窗用） */
  quit: () => Promise<boolean>
  /** 打开本地 SQL 文件（系统选择器）；path 用于后续静默写回 */
  openSql: () => Promise<{
    canceled: boolean
    files: { path: string; name: string; content: string; encoding?: string }[]
    error?: string
  }>
  /** 保存 SQL 文本：带 path 且非另存为 → 静默写回；否则弹保存对话框 */
  saveSql: (payload: {
    content: string
    defaultName?: string
    path?: string | null
    saveAs?: boolean
  }) => Promise<{ canceled: boolean; path?: string; name?: string }>
  isElectron: boolean
}

interface Window {
  infocenter?: InfocenterBridge
}
