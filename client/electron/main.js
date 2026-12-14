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
const { app, BrowserWindow, dialog, shell, ipcMain } = require('electron')
const fs = require('node:fs/promises')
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

/* ============================================================
   本地 SQL 文件（工作台「打开 / 保存 / 另存为」）

   为什么必须放主进程：渲染进程是 sandbox + contextIsolation，拿不到 fs，
   拖进来的 File 也没有 path。这里只开两个很窄的口子：
     - file:openSql  系统文件选择器 + 读文本（带编码识别）
     - file:saveSql  已关联路径静默写回 / 未关联弹保存对话框
   写盘只允许 .sql / .txt（静默写回时校验），并有 20MB 上限，
   避免渲染层把这个通道当成任意文件写入口。
============================================================ */

const SQL_FILE_EXT = /\.(sql|txt)$/i
const MAX_SQL_BYTES = 20 * 1024 * 1024

/**
 * 解码 .sql 文本：BOM 优先（UTF-8/UTF-16），无 BOM 先严格 UTF-8，失败再按 GBK 兜底。
 * 内网有大量历史 GBK 脚本，直接按 UTF-8 读会把中文变成乱码/问号。
 */
function decodeSqlBuffer(buf) {
  if (buf.length >= 3 && buf[0] === 0xef && buf[1] === 0xbb && buf[2] === 0xbf) {
    return { content: buf.subarray(3).toString('utf8'), encoding: 'utf-8-bom' }
  }
  if (buf.length >= 2 && buf[0] === 0xff && buf[1] === 0xfe) {
    return { content: new TextDecoder('utf-16le').decode(buf.subarray(2)), encoding: 'utf-16le' }
  }
  if (buf.length >= 2 && buf[0] === 0xfe && buf[1] === 0xff) {
    return { content: new TextDecoder('utf-16be').decode(buf.subarray(2)), encoding: 'utf-16be' }
  }
  try {
    return { content: new TextDecoder('utf-8', { fatal: true }).decode(buf), encoding: 'utf-8' }
  } catch {
    try {
      return { content: new TextDecoder('gbk').decode(buf), encoding: 'gbk' }
    } catch {
      return { content: buf.toString('utf8'), encoding: 'utf-8' }
    }
  }
}

/** 打开本地 .sql / .txt（可多选）；返回文件内容 + 绝对路径（保存时据此静默写回） */
ipcMain.handle('file:openSql', async () => {
  const win = BrowserWindow.getFocusedWindow() || mainWindow
  const options = {
    title: '打开 SQL 文件',
    properties: ['openFile', 'multiSelections'],
    filters: [
      { name: 'SQL 脚本', extensions: ['sql', 'txt'] },
      { name: '所有文件', extensions: ['*'] },
    ],
  }
  const r = win ? await dialog.showOpenDialog(win, options) : await dialog.showOpenDialog(options)
  if (r.canceled || !r.filePaths.length) return { canceled: true, files: [] }

  const files = []
  for (const p of r.filePaths) {
    try {
      const stat = await fs.stat(p)
      if (!stat.isFile()) continue
      if (stat.size > MAX_SQL_BYTES) {
        return { canceled: false, files, error: `文件超过 20MB，未载入：${path.basename(p)}` }
      }
      const decoded = decodeSqlBuffer(await fs.readFile(p))
      files.push({ path: p, name: path.basename(p), content: decoded.content, encoding: decoded.encoding })
    } catch (e) {
      return { canceled: false, files, error: `读取失败：${path.basename(p)}（${e.message}）` }
    }
  }
  return { canceled: false, files }
})

/**
 * 保存 SQL 文本。
 * `path` 有值且不是「另存为」→ 静默写回（Ctrl+S 不重复弹框，对齐 SSMS）；
 * 写回失败（文件被删 / 目录不可写）自动退化为保存对话框。
 */
ipcMain.handle('file:saveSql', async (_e, payload) => {
  const content = typeof payload?.content === 'string' ? payload.content : null
  // 空文件也允许保存（SSMS 同样允许），只拦「根本没传内容」
  if (content == null) throw new Error('没有可保存的内容')
  if (Buffer.byteLength(content, 'utf8') > MAX_SQL_BYTES) throw new Error('内容超过 20MB，无法保存')

  const existing = typeof payload?.path === 'string' ? payload.path : ''
  const saveAs = payload?.saveAs === true
  const win = BrowserWindow.getFocusedWindow() || mainWindow

  if (!saveAs && existing && SQL_FILE_EXT.test(existing)) {
    try {
      await fs.writeFile(existing, content, 'utf8')
      return { canceled: false, path: existing, name: path.basename(existing) }
    } catch {
      // 落到下面的保存对话框，让用户重新选位置
    }
  }

  const defaultName =
    typeof payload?.defaultName === 'string' && payload.defaultName ? payload.defaultName : 'query.sql'
  const options = {
    title: saveAs ? 'SQL 另存为' : '保存 SQL 文件',
    defaultPath: existing || defaultName,
    filters: [
      { name: 'SQL 脚本', extensions: ['sql'] },
      { name: '文本文件', extensions: ['txt'] },
    ],
  }
  const r = win ? await dialog.showSaveDialog(win, options) : await dialog.showSaveDialog(options)
  if (r.canceled || !r.filePath) return { canceled: true }
  await fs.writeFile(r.filePath, content, 'utf8')
  return { canceled: false, path: r.filePath, name: path.basename(r.filePath) }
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
