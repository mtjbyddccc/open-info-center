/**
 * core/sqlFile · 本地 .sql 文件的打开 / 保存
 *
 * 工作台的「打开 / 保存 / 另存为」要落在真实磁盘上，按运行环境走两条路径：
 *
 *  - **Electron**：走 preload 暴露的 `openSql / saveSql` 原生对话框。
 *    独立窗口是 sandbox + contextIsolation，渲染层没有 fs、拖进来的 File 也没有 path，
 *    只有主进程能拿到「保存到哪个文件」，也才能做到「再次 Ctrl+S 静默写回」。
 *  - **浏览器**（网页端 / 开发态）：优先用 File System Access API
 *    （`showSaveFilePicker` 返回的句柄可反复写，同样能静默写回）；
 *    不支持时退化为隐藏 `<input type="file">` + `a[download]`（每次保存都会重新下载）。
 *
 * 编码口径与 SSMS 用户习惯对齐：UTF-8(BOM) / UTF-16 按 BOM 识别；
 * 无 BOM 先严格按 UTF-8 解，失败再用 GBK 兜底 —— 内网不少历史脚本是 GBK 编码，
 * 直接当 UTF-8 读会把中文变成乱码/问号。
 */

export interface OpenedSqlFile {
  /** 文件名（不含目录），用于标签页标题 */
  name: string
  /** 磁盘绝对路径；浏览器选择 / 沙箱拖拽拿不到时为 null（只影响「能否静默写回」） */
  path: string | null
  content: string
  /** 解码时用的源编码（utf-8 / utf-8-bom / utf-16le / gbk …），仅用于提示 */
  encoding: string
}

/** File System Access API 的写句柄（只需用到这两个方法，避免引 DOM lib 之外的类型） */
interface SqlFileWritable {
  write(data: string): Promise<void>
  close(): Promise<void>
}

export interface SqlFileHandle {
  name: string
  createWritable: () => Promise<SqlFileWritable>
}

export interface SaveSqlResult {
  canceled: boolean
  name?: string
  /** Electron 下是绝对路径；浏览器为 null */
  path?: string | null
  /** 浏览器 File System Access 句柄；有它才能静默写回（只存内存，不落盘） */
  handle?: SqlFileHandle | null
}

interface SavePickerWindow {
  showSaveFilePicker?: (opts?: {
    suggestedName?: string
    types?: { description: string; accept: Record<string, string[]> }[]
  }) => Promise<SqlFileHandle>
}

/** 工作台只接受 SQL / 纯文本脚本 */
const SQL_FILE_EXT = /\.(sql|txt)$/i

export function isSqlFileName(name: string): boolean {
  return SQL_FILE_EXT.test(name)
}

/** 统一解码本地脚本字节（Electron 侧读盘 / 浏览器侧拖拽、选择器共用同一口径） */
export function decodeSqlBytes(buf: ArrayBuffer): { content: string; encoding: string } {
  const bytes = new Uint8Array(buf)
  if (bytes.length >= 3 && bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf) {
    return { content: new TextDecoder('utf-8').decode(bytes.subarray(3)), encoding: 'utf-8-bom' }
  }
  if (bytes.length >= 2 && bytes[0] === 0xff && bytes[1] === 0xfe) {
    return { content: new TextDecoder('utf-16le').decode(bytes.subarray(2)), encoding: 'utf-16le' }
  }
  if (bytes.length >= 2 && bytes[0] === 0xfe && bytes[1] === 0xff) {
    return { content: new TextDecoder('utf-16be').decode(bytes.subarray(2)), encoding: 'utf-16be' }
  }
  try {
    return { content: new TextDecoder('utf-8', { fatal: true }).decode(bytes), encoding: 'utf-8' }
  } catch {
    try {
      return { content: new TextDecoder('gbk').decode(bytes), encoding: 'gbk' }
    } catch {
      return { content: new TextDecoder('utf-8').decode(bytes), encoding: 'utf-8' }
    }
  }
}

/**
 * 读取拖拽 / 浏览器选择器拿到的 File。
 *
 * <p>Electron 老版本会给 File 挂一个非标准 `path`，取到就保留（保存时可静默写回）；
 * 沙箱 / 浏览器里没有，就只能退化为「首次保存弹框、之后按句柄写」。
 */
export async function readDroppedSqlFile(file: File): Promise<OpenedSqlFile> {
  const decoded = decodeSqlBytes(await file.arrayBuffer())
  const p = (file as File & { path?: string }).path
  return {
    name: file.name,
    path: typeof p === 'string' && p ? p : null,
    content: decoded.content,
    encoding: decoded.encoding,
  }
}

/** 浏览器里用隐藏 input 选文件（Electron 走主进程原生对话框，不用它） */
function pickFilesInBrowser(): Promise<File[]> {
  return new Promise((resolve) => {
    const input = document.createElement('input')
    input.type = 'file'
    input.accept = '.sql,.txt,text/plain,application/sql'
    input.multiple = true
    input.style.position = 'fixed'
    input.style.left = '-9999px'
    document.body.appendChild(input)

    let settled = false
    const done = (files: File[]) => {
      if (settled) return
      settled = true
      input.remove()
      resolve(files)
    }
    input.addEventListener('change', () => done(Array.from(input.files || [])), { once: true })
    // 取消选择：新浏览器有 cancel 事件；老浏览器靠窗口重新获得焦点兜底，
    // 否则 Promise 永远挂着，按钮会一直停在「打开中」
    input.addEventListener('cancel', () => done([]), { once: true })
    window.addEventListener(
      'focus',
      () => {
        window.setTimeout(() => {
          if (!settled && !(input.files && input.files.length)) done([])
        }, 350)
      },
      { once: true },
    )
    input.click()
  })
}

/** 打开本地 .sql 文件（Electron 原生对话框 / 浏览器文件选择器，均支持多选） */
export async function openSqlFiles(): Promise<{ canceled: boolean; files: OpenedSqlFile[]; error?: string }> {
  const bridge = typeof window !== 'undefined' ? window.infocenter : undefined
  if (bridge && typeof bridge.openSql === 'function') {
    const r = await bridge.openSql()
    return {
      canceled: !!r?.canceled,
      files: (r?.files || []).map((f) => ({
        name: f.name,
        path: f.path || null,
        content: f.content,
        encoding: f.encoding || 'utf-8',
      })),
      error: r?.error,
    }
  }

  const picked = await pickFilesInBrowser()
  if (!picked.length) return { canceled: true, files: [] }
  const usable = picked.filter((f) => isSqlFileName(f.name))
  if (!usable.length) return { canceled: false, files: [], error: '只支持 .sql / .txt 文件' }
  const files: OpenedSqlFile[] = []
  for (const f of usable) files.push(await readDroppedSqlFile(f))
  return { canceled: false, files }
}

/** 浏览器兜底：Blob + a[download]（无法写回原文件，每次保存都是一次新下载） */
function downloadInBrowser(content: string, name: string): SaveSqlResult {
  const blob = new Blob([content], { type: 'text/plain;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = name
  a.click()
  // 立刻 revoke 会让部分 Chromium 版本取消下载，留 10 秒
  window.setTimeout(() => URL.revokeObjectURL(url), 10_000)
  return { canceled: false, name, path: null }
}

/**
 * 保存 SQL 文本。
 *
 * - Electron：`path` 有值且非另存为 → 主进程静默写回；否则弹系统保存对话框。
 * - 浏览器：已有写句柄且非另存为 → 静默写回；否则 `showSaveFilePicker`；
 *   再不行才走下载兜底。
 */
export async function saveSqlFile(opts: {
  content: string
  defaultName?: string
  path?: string | null
  handle?: SqlFileHandle | null
  saveAs?: boolean
}): Promise<SaveSqlResult> {
  const name = (opts.defaultName || 'query.sql').trim() || 'query.sql'

  const bridge = typeof window !== 'undefined' ? window.infocenter : undefined
  if (bridge && typeof bridge.saveSql === 'function') {
    const r = await bridge.saveSql({
      content: opts.content,
      defaultName: name,
      path: opts.path ?? null,
      saveAs: !!opts.saveAs,
    })
    return { canceled: !!r?.canceled, name: r?.name, path: r?.path ?? null }
  }

  // 浏览器：已关联句柄 → 直接写回（SSMS 的 Ctrl+S 语义）
  if (!opts.saveAs && opts.handle) {
    try {
      const w = await opts.handle.createWritable()
      await w.write(opts.content)
      await w.close()
      return { canceled: false, name: opts.handle.name || name, path: null, handle: opts.handle }
    } catch {
      // 句柄失效（原文件被删 / 用户撤销了权限）→ 继续走重新选择
    }
  }

  const picker = (window as unknown as SavePickerWindow).showSaveFilePicker
  if (typeof picker === 'function') {
    let handle: SqlFileHandle
    try {
      handle = await picker.call(window, {
        suggestedName: name,
        types: [{ description: 'SQL 脚本', accept: { 'text/plain': ['.sql', '.txt'] } }],
      })
    } catch (e) {
      if ((e as DOMException)?.name === 'AbortError') return { canceled: true }
      return downloadInBrowser(opts.content, name)
    }
    const w = await handle.createWritable()
    await w.write(opts.content)
    await w.close()
    return { canceled: false, name: handle.name || name, path: null, handle }
  }

  return downloadInBrowser(opts.content, name)
}

/** 建议的文件名：把标签页标题里的路径非法字符替换掉，并补 .sql 后缀 */
export function suggestSqlFileName(title: string): string {
  const base = (title || '查询').replace(/[\\/:*?"<>|]+/g, '_').trim() || '查询'
  return SQL_FILE_EXT.test(base) ? base : `${base}.sql`
}
