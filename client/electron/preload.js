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

  /**
   * 监听企微扫码登录回调
   * 主进程收到 infocenter://login?ticket=xxx 后推给渲染进程
   * 返回取消订阅函数
   */
  onLoginTicket: (cb) => {
    const handler = (_e, payload) => cb(payload)
    ipcRenderer.on('protocol:login', handler)
    return () => ipcRenderer.removeListener('protocol:login', handler)
  },

  /** 是否运行在 Electron 内（渲染进程据此决定用真 IPC 还是浏览器 mock） */
  isElectron: true,
})
