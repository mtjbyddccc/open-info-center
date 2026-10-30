/**
 * electron/main.js · Electron 主进程
 *
 * 职责（对应 doc/开发文档.md §5.1 进程结构）：
 *  - 创建主窗口，开启 contextIsolation（渲染进程不可直接访问 Node）
 *  - 通过 preload 暴露具名 IPC 通道白名单
 *  - 拦截自定义协议 infocenter://login?ticket=... （企微扫码回调）
 *  - 单实例锁（避免多开导致会话混乱）
 *
 * 安全基线（见 doc/开发文档.md §9）：
 *  - nodeIntegration: false + contextIsolation: true + sandbox
 *  - 禁止任意 navigate、禁止新窗口
 *  - 只读凭证永远不落盘，只在主进程内存（本阶段为 mock，尚未接入）
 */
const { app, BrowserWindow, shell, ipcMain } = require('electron')
const path = require('node:path')

const isDev = !app.isPackaged
const DEV_URL = 'http://localhost:5173'
const PROTOCOL = 'infocenter'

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

/** 注册自定义协议（企微扫码登录回调 infocenter://login?ticket=xxx） */
if (process.defaultApp) {
  if (process.argv.length >= 2) {
    app.setAsDefaultProtocolClient(PROTOCOL, process.execPath, [path.resolve(process.argv[1])])
  }
} else {
  app.setAsDefaultProtocolClient(PROTOCOL)
}

/** 从命令行参数里取自定义协议 URL（Windows 通过第二实例传参） */
function findProtocolArg(argv) {
  return argv.find((a) => a.startsWith(`${PROTOCOL}://`))
}

/** 把 infocenter://login?ticket=xxx 转成渲染进程可路由的 hash */
function handleProtocolUrl(url, win) {
  if (!url || !win) return
  try {
    const u = new URL(url)
    const ticket = u.searchParams.get('ticket') || ''
    // 交给渲染进程处理换票（真实实现：换 JWT + 只读凭证）
    win.webContents.send('protocol:login', { ticket })
    win.show()
    win.focus()
  } catch (e) {
    console.error('[protocol] 解析失败', url, e)
  }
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

  // 处理启动时带进来的协议参数（Windows 首启）
  handleProtocolUrl(findProtocolArg(process.argv), mainWindow)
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

app.on('open-url', (event, url) => {
  event.preventDefault()
  handleProtocolUrl(url, mainWindow)
})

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
