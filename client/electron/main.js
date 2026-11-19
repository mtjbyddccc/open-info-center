/**
 * electron/main.js · Electron 主进程
 *
 * 职责（对应 doc/开发文档.md §5.1 进程结构）：
 *  - 创建主窗口，开启 contextIsolation（渲染进程不可直接访问 Node）
 *  - 通过 preload 暴露具名 IPC 通道白名单
 *  - 单实例锁（避免多开导致会话混乱）
 *
 * 安全基线（见 doc/开发文档.md §9）：
 *  - nodeIntegration: false + contextIsolation: true + sandbox
 *  - 禁止任意 navigate、禁止新窗口
 *  - 令牌只存渲染进程内存，落盘不发生
 *
 * 注：原 infocenter:// 自定义协议（企微扫码登录回跳）已于 2026-11-12 移除 ——
 * 登录改为内网统一账号密码，不再需要浏览器回跳客户端。
 */
const { app, BrowserWindow, shell, ipcMain } = require('electron')
const path = require('node:path')

const isDev = !app.isPackaged
const DEV_URL = 'http://localhost:5173'

/** 单实例：第二次启动直接聚焦已有窗口 */
const gotLock = app.requestSingleInstanceLock()
if (!gotLock) {
  app.quit()
} else {
  app.on('second-instance', () => {
    const win = BrowserWindow.getAllWindows()[0]
    if (win) {
      if (win.isMinimized()) win.restore()
      win.focus()
    }
  })
}

let mainWindow = null

function createWindow() {
  mainWindow = new BrowserWindow({
    width: 1360,
    height: 860,
    minWidth: 1100,
    minHeight: 700,
    show: false,
    backgroundColor: '#f4f6f8',
    title: 'InfoCenter · 数据库审计客户端',
    autoHideMenuBar: true,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      // ⭐ 安全三件套：不可省
      nodeIntegration: false,
      contextIsolation: true,
      sandbox: true,
      webSecurity: true,
      spellcheck: false,
    },
  })

  mainWindow.once('ready-to-show', () => mainWindow.show())

  const distIndex = path.join(__dirname, '..', 'dist', 'index.html')

  if (isDev) {
    // 未打包：优先连 vite dev server（热更新）；
    // 若 dev server 没起（直接 electron . 验证生产形态），回退加载 dist
    mainWindow.loadURL(DEV_URL).catch(() => {
      console.log('[main] dev server 不可用，回退加载 dist/index.html')
      mainWindow.loadFile(distIndex)
    })
    mainWindow.webContents.openDevTools({ mode: 'detach' })
  } else {
    // 打包后：加载 vite 打出的 dist/index.html
    mainWindow.loadFile(distIndex)
  }

  // 外链一律用系统浏览器打开，不在客户端内导航（防钓鱼）
  mainWindow.webContents.setWindowOpenHandler(({ url }) => {
    if (/^https?:\/\//.test(url)) shell.openExternal(url)
    return { action: 'deny' }
  })

  // 禁止导航到非预期页面（防被劫持）
  mainWindow.webContents.on('will-navigate', (event, url) => {
    const okDev = isDev && url.startsWith(DEV_URL)
    const okProd = !isDev && url.startsWith('file://')
    if (!okDev && !okProd) {
      event.preventDefault()
      if (/^https?:\/\//.test(url)) shell.openExternal(url)
    }
  })

  mainWindow.on('closed', () => {
    mainWindow = null
  })
}

/* ============================================================
   IPC 通道白名单（渲染进程只允许调这些）
   真实实现时，这里接：QueryEngine / SqlGuard / LocalStore / CredentialVault / ApiClient
============================================================ */

/** 应用信息 */
ipcMain.handle('app:info', () => ({
  version: app.getVersion(),
  platform: process.platform,
  isDev,
  electron: process.versions.electron,
  chrome: process.versions.chrome,
}))

/** 打开外链 */
ipcMain.handle('shell:openExternal', async (_e, url) => {
  if (typeof url === 'string' && /^https?:\/\//.test(url)) {
    await shell.openExternal(url)
    return true
  }
  return false
})

/**
 * 退出客户端。
 *
 * 专供「强制升级」弹窗 —— 版本过低时用户唯一的选择就是升级或退出，
 * 用 window.close() 在部分环境不可靠（渲染进程不一定能自己关窗）。
 */
ipcMain.handle('app:quit', () => {
  setImmediate(() => app.quit())
  return true
})

/**
 * TODO(直连查询)：sql:execute
 * 真实实现必须在主进程内先过 SqlGuard 再执行，且只用只读账号：
 *   1. node-sql-parser 解析 → 白名单 SELECT/SHOW/EXPLAIN/DESC/USE
 *   2. SET SESSION transaction_read_only=1
 *   3. 超时 kill + 流式取数
 * 当前阶段客户端壳子用 mock 数据，通道占位不开放。
 */
// ipcMain.handle('sql:execute', async (_e, payload) => { ... })

/* ============================================================
   生命周期
============================================================ */

app.whenReady().then(() => {
  createWindow()

  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) createWindow()
  })
})

app.on('window-all-closed', () => {
  // Windows 上关窗口即退出
  if (process.platform !== 'darwin') app.quit()
})
