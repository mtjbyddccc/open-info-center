/**
 * electron/preload.js · 上下文隔离桥
 *
 * 只暴露**具名方法**，不暴露 ipcRenderer 本身 —— 渲染进程无法调任意通道。
 * 这是"通道白名单化"的落地点（doc/开发文档.md §5.1）。
 */
const { contextBridge, ipcRenderer } = require('electron')

contextBridge.exposeInMainWorld('infocenter', {
  /** 应用信息（版本 / 平台） */
  appInfo: () => ipcRenderer.invoke('app:info'),

  /** 用系统浏览器打开外链 */
  openExternal: (url) => ipcRenderer.invoke('shell:openExternal', url),

  /** 退出客户端（强制升级弹窗用） */
  quit: () => ipcRenderer.invoke('app:quit'),

  /** 打开本地 SQL 文件（系统文件选择器，可多选，返回内容 + 绝对路径） */
  openSql: () => ipcRenderer.invoke('file:openSql'),

  /** 保存 SQL 文本；带 path 且非另存为时静默写回，否则弹保存对话框 */
  saveSql: (payload) => ipcRenderer.invoke('file:saveSql', payload),

  /** 是否运行在 Electron 内（渲染进程据此决定用真 IPC 还是浏览器 mock） */
  isElectron: true,
})
