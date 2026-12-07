<script setup lang="ts">
/**
 * SqlEditor · 基于 CodeMirror 6 的 SQL 编辑器
 *
 * 相比最初的「textarea + 高亮层」实现，这里换成真正的编辑器内核，换来的是
 * **结构感知的智能补全**：关键字 + 表名 + 列名（`表.` 之后补该表的列）。
 *
 * 对外契约保持完全不变（页面无需改动）：
 *   - `v-model` 双向绑定 SQL 文本
 *   - `@run`  Ctrl/Cmd+Enter 触发执行
 *   - 暴露 `insertText` / `replaceAll` / `resetScroll` / `focus`
 *
 * 补全用的库表结构不在这里拉取（编辑器不该知道数据源 id）：
 * 自身解析 SQL 里 `FROM / JOIN / UPDATE / INTO` 后面的表名，通过 `tables-detected`
 * 事件告诉父组件，父组件按需取列后经 `tables` / `columns` 回传 —— 这里只负责渲染候选项。
 */
import { onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { Compartment, EditorState, type Extension } from '@codemirror/state'
import {
  EditorView,
  keymap,
  lineNumbers,
  highlightActiveLine,
  highlightActiveLineGutter,
  drawSelection,
  dropCursor,
  highlightSpecialChars,
  rectangularSelection,
  crosshairCursor,
  placeholder,
} from '@codemirror/view'
import { defaultKeymap, history, historyKeymap, indentWithTab, toggleComment } from '@codemirror/commands'
import {
  autocompletion,
  closeBrackets,
  closeBracketsKeymap,
  completionKeymap,
  type Completion,
  type CompletionSource,
  startCompletion,
} from '@codemirror/autocomplete'
import {
  bracketMatching,
  indentOnInput,
  syntaxHighlighting,
  HighlightStyle,
} from '@codemirror/language'
import { highlightSelectionMatches, searchKeymap } from '@codemirror/search'
import { tags } from '@lezer/highlight'
import { MSSQL, MySQL, keywordCompletionSource, sql } from '@codemirror/lang-sql'

const props = withDefaults(
  defineProps<{
    modelValue: string
    readonly?: boolean
    /** 目标库方言（决定关键字/函数补全集合） */
    dialect?: 'mysql' | 'sqlserver'
    /** 表名清单（补全用；由父组件从对象树/表接口拿） */
    tables?: string[]
    /** 表 → 列名（补全用；父组件按需拉取） */
    columns?: Record<string, string[]>
    /** 空内容时的提示语 */
    hint?: string
  }>(),
  {
    readonly: false,
    dialect: 'mysql',
    tables: () => [],
    columns: () => ({}),
    hint: '在此输入 SQL · Ctrl+Enter 执行 · Ctrl+Space 唤出补全',
  },
)

const emit = defineEmits<{
  (e: 'update:modelValue', v: string): void
  /**
   * 请求执行。
   *
   * @param mode `stmt` = 光标所在那一句，`all` = 全文，省略 = 老语义（有选中部选中、否则全文）
   *
   * <p>为什么要把 mode 传出去而不是编辑器自己算好 SQL：
   * 父组件才是「哪份 SQL 真的要发给服务端」的唯一决定方（选中残留、变更语句拦截都靠它），
   * 编辑器只负责说「用户按的是哪种执行」。
   */
  (e: 'run', mode?: 'stmt' | 'all'): void
  /** 当前 SQL 里值得补全的表名（父组件据此按需拉列） */
  (e: 'tables-detected', names: string[]): void
  /**
   * 选中的文本变了（无选区时为空串）。
   *
   * <p>父组件据此决定「执行全文还是只执行选中部分」，并把语句识别 / 等级判定
   * 也切到这段上 —— 否则会出现「选中执行的是只读语句，却按全文的变更语句拦截」。
   */
  (e: 'selection-change', text: string): void
  /** 光标位置（1 起的行 / 列），用于状态条显示 */
  (e: 'cursor-change', line: number, col: number): void
}>()

const host = ref<HTMLDivElement | null>(null)
const view = shallowRef<EditorView | null>(null)

/**
 * 点行号 = 选中整行（VSCode / DBeaver / DataGrip 的通行习惯）。
 *
 * <p><b>不实现的话就是一个坑</b>：默认点行号什么都不发生，光标还停在原来的行上 ——
 * 用户看着选中了下面那条，按执行跑的却是上面那条，还以为自己选错了。
 *
 * <p><b>必须挂在 `lineNumbers()` 的 `domEventHandlers` 上</b>：
 * `EditorView.domEventHandlers` 只监听编辑内容区，行号槽（`.cm-gutters`）
 * 是 contentDOM 的兄弟节点，挂在那里永远收不到点击。
 */
const lineNumberExt = lineNumbers({
  domEventHandlers: {
    mousedown: (v, line) => {
      const l = v.state.doc.lineAt(line.from)
      v.dispatch({ selection: { anchor: l.from, head: l.to }, scrollIntoView: true })
      v.focus()
      return true
    },
  },
})

/** 语言支持（schema 变化时要重建）与只读态各用一个 compartment 动态切换 */
const langCompartment = new Compartment()
const readonlyCompartment = new Compartment()

/* ---------------- 外观：沿用原有深色配色 ---------------- */

const editorTheme = EditorView.theme(
  {
    '&': { height: '100%', backgroundColor: 'transparent', color: '#d4d4d4' },
    '&.cm-focused': { outline: 'none' },
    '.cm-scroller': { fontFamily: 'var(--mono)', fontSize: '13px', lineHeight: '1.6' },
    '.cm-content': { padding: '10px 0', caretColor: '#7db2ff' },
    '.cm-line': { padding: '0 12px' },
    '.cm-gutters': {
      backgroundColor: '#1b1d24',
      color: '#565b66',
      border: 'none',
      borderRight: '1px solid #2c2f38',
      fontSize: '13px',
    },
    '.cm-lineNumbers .cm-gutterElement': { padding: '0 8px 0 10px' },
    '.cm-activeLineGutter': { backgroundColor: '#23262f', color: '#9aa3b2' },
    '.cm-activeLine': { backgroundColor: 'rgba(255,255,255,.035)' },
    /*
     * 选中底色。
     *
     * ⚠️ 必须写成 `&.cm-focused > .cm-scroller > .cm-selectionLayer ...` 这种结构化选择器：
     * CodeMirror 内置深色主题用的是 `.ͼ3.cm-focused > .cm-scroller > .cm-selectionLayer .cm-selectionBackground`
     * （#223333，非常淡），特异性(0,4,0) 高于普通的 `.cm-focused .cm-selectionBackground`(0,3,0) ——
     * 只写短选择器会被它压住，改多少遍都看不见效果。
     */
    '&.cm-focused > .cm-scroller > .cm-selectionLayer .cm-selectionBackground': {
      backgroundColor: 'rgba(88,152,232,.62)',
    },
    '& > .cm-scroller > .cm-selectionLayer .cm-selectionBackground': {
      backgroundColor: 'rgba(88,152,232,.45)',
    },
    '.cm-content ::selection': {
      backgroundColor: 'rgba(88,152,232,.55)',
    },
    /*
     * 选中匹配高亮（`highlightSelectionMatches()` 的产物）：把「与选区文本相同的其他位置」标出来。
     *
     * ⚠️ CodeMirror 内置样式是亮绿 `#99ff7780`，在深色蓝调主题里非常像「多选中了一行」：
     * 当多行内容完全相同时（例如两条一模一样的 insert），选中其中一行，
     * 另一行会整段变绿，用户会以为选区跑偏了。
     * 这里改成同色系的淡蓝 + 底部细线 —— 一眼能区分「选区」与「相同文本提示」。
     */
    '.cm-selectionMatch': {
      backgroundColor: 'rgba(125,178,255,.16)',
      boxShadow: 'inset 0 -1px 0 rgba(125,178,255,.5)',
      borderRadius: '2px',
    },
    '&:not(.cm-focused) .cm-selectionMatch': {
      backgroundColor: 'rgba(125,178,255,.1)',
      boxShadow: 'inset 0 -1px 0 rgba(125,178,255,.3)',
    },
    '.cm-cursor, .cm-dropCursor': { borderLeftColor: '#7db2ff', borderLeftWidth: '1.5px' },
    '.cm-placeholder': { color: '#5c6270', fontStyle: 'italic' },
    '.cm-tooltip': {
      backgroundColor: '#1b1d24',
      border: '1px solid #2c2f38',
      borderRadius: '6px',
      color: '#d4d4d4',
      boxShadow: '0 8px 24px rgba(0,0,0,.45)',
    },
    '.cm-tooltip.cm-tooltip-autocomplete > ul': {
      fontFamily: 'var(--mono)',
      fontSize: '12px',
      maxHeight: '17em',
      padding: '4px 0',
    },
    '.cm-tooltip.cm-tooltip-autocomplete > ul > li': { padding: '3px 10px', lineHeight: '1.5' },
    '.cm-tooltip.cm-tooltip-autocomplete > ul > li[aria-selected]': {
      backgroundColor: '#2c4b78',
      color: '#fff',
    },
    '.cm-completionDetail': {
      color: '#8b93a1',
      fontStyle: 'normal',
      marginLeft: '10px',
      opacity: '1',
    },
    '.cm-completionMatchedText': { textDecoration: 'none', fontWeight: '700', color: '#7db2ff' },
    '.cm-panels': { backgroundColor: '#1b1d24', color: '#d4d4d4' },
    '.cm-searchMatch': { backgroundColor: 'rgba(230,190,90,.35)' },
  },
  { dark: true },
)

const editorHighlight = syntaxHighlighting(
  HighlightStyle.define([
    { tag: tags.keyword, color: '#6cb2ff', fontWeight: '600' },
    { tag: [tags.string, tags.special(tags.string)], color: '#d99a6c' },
    { tag: tags.number, color: '#b8d7a0' },
    {
      tag: [tags.lineComment, tags.blockComment, tags.comment],
      color: '#6a737d',
      fontStyle: 'italic',
    },
    { tag: [tags.function(tags.variableName), tags.function(tags.propertyName)], color: '#e0d089' },
    { tag: [tags.typeName, tags.className], color: '#7fd1c0' },
    { tag: tags.operator, color: '#c3c9d4' },
    { tag: tags.punctuation, color: '#9aa3b2' },
    { tag: [tags.bool, tags.null], color: '#d99a6c' },
  ]),
)

/* ---------------- 补全：关键字 + 表 + 列 ---------------- */

/**
 * 表名/列名补全为什么自己实现，而不用 lang-sql 自带的 `schema` 配置：
 *
 * 实测（CM 6.10）在「光标紧跟点号」时 —— 也就是 `dbo.` / `表.` 这种最常见的输入节奏 ——
 * 官方 schema source 会直接返回 null，列名一个都补不出来；只有再敲一个字符才可能命中。
 * 写 SQL 的人恰恰是先敲点号等候选，所以这里按自己的规则解析光标前的 `a.b.c` 链，
 * 关键字补全仍交给官方的 `keywordCompletionSource`。
 */

/** `FROM t WHERE` 里的 WHERE 不能被当成别名 */
const NOT_ALIAS = new Set(
  'where group order having limit offset union join inner left right full cross on set values select from and or as fetch for top into update delete insert by asc desc'.split(
    ' ',
  ),
)

function unquote(s: string): string {
  return s.trim().replace(/^[[`"]|[]`"]$/g, '')
}

function splitPath(raw: string): string[] {
  return raw.split('.').map(unquote).filter(Boolean)
}

/** 光标前的标识符链：`parents` 是点号前的各段，`prefix` 是正在输入的段 */
function caretChain(state: EditorState, pos: number) {
  const line = state.doc.lineAt(pos)
  const before = state.sliceDoc(line.from, pos)
  const m = /([\w$#`"[\].]*)$/.exec(before)
  const raw = m ? m[1] : ''
  const segs = raw.split('.')
  const last = segs.pop() ?? ''
  return {
    parents: segs.map(unquote).filter(Boolean),
    prefix: unquote(last),
    from: pos - last.length,
  }
}

/** 字符串 / 行注释 / 块注释里不弹补全（否则在注释里写字会一直冒候选） */
function inLiteralOrComment(text: string, pos: number): boolean {
  const before = text.slice(0, pos)
  const lineText = before.slice(before.lastIndexOf('\n') + 1)
  if (/--/.test(lineText)) return true
  if (before.lastIndexOf('/*') > before.lastIndexOf('*/')) return true
  const unquoted = before.replace(/'(?:[^']|'')*'/g, "''")
  return ((unquoted.match(/'/g) || []).length & 1) === 1
}

/** `FROM/JOIN 表 别名` → { 别名: 表名 }，用于 `t.` 这种别名补列 */
function aliasMap(text: string): Record<string, string> {
  const cleaned = text
    .replace(/\/\*[\s\S]*?\*\//g, ' ')
    .replace(/--[^\n]*/g, ' ')
    .replace(/'(?:[^']|'')*'/g, "''")
  const ident = '(?:\\[[^\\]]+\\]|`[^`]+`|"[^"]+"|[\\w$#]+)'
  const re = new RegExp(
    `\\b(?:FROM|JOIN|UPDATE|INTO)\\s+(${ident}(?:\\s*\\.\\s*${ident})?)(?:\\s+(?:AS\\s+)?(${ident}))?`,
    'gi',
  )
  const out: Record<string, string> = {}
  let m: RegExpExecArray | null
  while ((m = re.exec(cleaned))) {
    const table = splitPath(m[1]).pop()
    const alias = m[2] ? unquote(m[2]) : ''
    if (table && alias && !NOT_ALIAS.has(alias.toLowerCase())) out[alias] = table
  }
  return out
}

/** 表 → 列（大小写不敏感兜底：SQL Server 大小写不敏感，用户不会卡在大小写上） */
function columnsOf(table: string): string[] | undefined {
  const cols = props.columns || {}
  if (cols[table]) return cols[table]
  const lower = table.toLowerCase()
  for (const k of Object.keys(cols)) if (k.toLowerCase() === lower) return cols[k]
  return undefined
}

/** `dbo` → `dbo.xxx` 系列表名 */
function tablesUnderSchema(schema: string): string[] {
  const lower = schema.toLowerCase() + '.'
  return (props.tables || []).filter((t) => t.toLowerCase().startsWith(lower))
}

const VALID_FOR = /^[\w$#`"[\].]*$/

const tableSchemaSource: CompletionSource = (context) => {
  const state = context.state
  const text = state.doc.toString()
  if (inLiteralOrComment(text, context.pos)) return null
  const { parents, prefix, from } = caretChain(state, context.pos)
  const aliases = aliasMap(text)

  // ① 顶层：表名（带 schema）+ 别名
  if (!parents.length) {
    if (!prefix && !context.explicit) {
      // 空格后不再无脑弹全库表（338 张表糊一脸），只在「该写列名了」的位置弹列：
      //   UPDATE t SET ▮ / WHERE ▮ / AND ▮ / ORDER BY ▮ ...
      const before = text.slice(0, context.pos)
      const columnCtx = /(?:^|[\s(,])(?:where|and|or|set|on|having|select|group\s+by|order\s+by)\s*$/i
      if (!columnCtx.test(before)) return null
      const table = detectTables(text)[0]
      const cols = table ? columnsOf(table) : undefined
      if (!cols || !cols.length) return null
      return {
        from,
        options: cols.map((c) => ({ label: c, type: 'property', detail: table })),
        validFor: VALID_FOR,
      }
    }
    const options: Completion[] = []
    for (const t of props.tables || []) options.push({ label: t, type: 'class' })
    for (const a of Object.keys(aliases)) options.push({ label: a, type: 'constant', boost: 1 })
    return options.length ? { from, options, validFor: VALID_FOR } : null
  }

  // ② `表.` / `别名.` → 该表的列
  const last = parents[parents.length - 1]
  const cols = columnsOf(aliases[last] || last)
  if (cols && cols.length) {
    return {
      from,
      options: cols.map((c) => ({ label: c, type: 'property', detail: last })),
      validFor: VALID_FOR,
    }
  }

  // ③ `dbo.` → 该 schema 下的表；插入时只补表名，schema 前缀不动
  if (parents.length === 1) {
    const names = tablesUnderSchema(last)
    if (names.length) {
      return {
        from,
        options: names.map((full) => ({
          label: full,
          apply: full.slice(full.lastIndexOf('.') + 1),
          type: 'class',
        })),
        validFor: VALID_FOR,
      }
    }
  }
  return null
}

/** SQL 语言支持 + 补全（方言变化时要整体重建，所以包成一个扩展） */
function sqlSupport(): Extension {
  const dialect = props.dialect === 'sqlserver' ? MSSQL : MySQL
  return [
    sql({ dialect }),
    autocompletion({
      activateOnTyping: true,
      maxRenderedOptions: 50,
      override: [tableSchemaSource, keywordCompletionSource(dialect, true)],
    }),
  ]
}

function readonlyExtension(): Extension {
  return [EditorState.readOnly.of(props.readonly), EditorView.editable.of(!props.readonly)]
}

/**
 * 从 SQL 文本里提取表名（FROM / JOIN / UPDATE / INTO 的目标）。
 *
 * 注释与字符串先剔掉，避免把注释里的词当表名；支持 `[dbo].[t]`、`` `db`.`t` `` 等写法，
 * 统一取最后一个片段作为表名（与 `/datasources/{id}/tables` 返回的口径一致）。
 */
function detectTables(text: string): string[] {
  const cleaned = text
    .replace(/\/\*[\s\S]*?\*\//g, ' ')
    .replace(/--[^\n]*/g, ' ')
    .replace(/'(?:[^']|'')*'/g, "''")
  const ident = '(?:\\[[^\\]]+\\]|`[^`]+`|"[^"]+"|[\\w$#]+)'
  const re = new RegExp(`\\b(?:FROM|JOIN|UPDATE|INTO)\\s+(${ident}(?:\\s*\\.\\s*${ident})?)`, 'gi')
  const out = new Set<string>()
  let m: RegExpExecArray | null
  while ((m = re.exec(cleaned))) {
    const parts = m[1].split('.').map((s) => s.trim().replace(/^[[`"]|[]`"]$/g, ''))
    const name = parts[parts.length - 1]
    if (name && name !== '*') out.add(name)
    if (out.size >= 24) break
  }
  return [...out]
}

let detectTimer: number | undefined
let lastDetected = ''

function emitDetected() {
  const names = detectTables(props.modelValue)
  const key = names.join('\u0000')
  if (key === lastDetected) return
  lastDetected = key
  emit('tables-detected', names)
}

/** 输入过程中做防抖，避免每个字符都解析一遍 */
function scheduleDetect() {
  if (detectTimer) window.clearTimeout(detectTimer)
  detectTimer = window.setTimeout(emitDetected, 320)
}

/* ---------------- 选区同步 ---------------- */

/**
 * 取当前选中文本（多选区时取主选区）。
 *
 * <p>选中即「要执行的那一段」—— 这是数据库客户端的通行语义：
 * 敲了一整篇脚本、只选中其中一句按 F5，就应该只跑那一句。
 */
function selectedText(): string {
  const ed = view.value
  if (!ed) return ''
  const r = ed.state.selection.main
  if (r.empty) return ''
  return ed.state.sliceDoc(r.from, r.to)
}

let lastSel = ''
let lastCursor = ''

/** 只在选中内容真的变了时上报，避免光标每动一下就触发父组件重算 */
function emitSelection() {
  const t = selectedText()
  if (t === lastSel) return
  lastSel = t
  emit('selection-change', t)
}

/** 上报光标行列（1 起）；只在位置真的变了时才发，避免无意义地刷新状态条 */
function emitCursor() {
  const ed = view.value
  if (!ed) return
  const pos = ed.state.selection.main.head
  const line = ed.state.doc.lineAt(pos)
  const key = `${line.number}:${pos - line.from + 1}`
  if (key === lastCursor) return
  lastCursor = key
  emit('cursor-change', line.number, pos - line.from + 1)
}

/**
 * 取光标所在的那一条语句（按 `;` 切分）。
 *
 * <p>为什么要自己扫字符而不是简单 `split(';')`：
 * 字符串字面量和注释里也可能出现分号（`'a;b'`、`-- 说明;`），
 * 直接 split 会把一条合法语句切成两半，执行时报语法错误，用户还不知道为什么。
 *
 * <p>光标落在两条语句之间的空行/分号上时，向前找不到内容就向后找第一条，
 * 最终仍找不到（整篇都是注释）就返回全文 —— 宁可多跑也不能按了没反应。
 */
function statementAt(text: string, pos: number): string {
  const spans: { from: number; to: number; text: string }[] = []
  let start = 0
  let i = 0
  let inStr = false
  let inLine = false
  let inBlock = false
  while (i < text.length) {
    const c = text[i]
    const n = text[i + 1]
    if (inLine) {
      if (c === '\n') inLine = false
    } else if (inBlock) {
      if (c === '*' && n === '/') {
        inBlock = false
        i++
      }
    } else if (inStr) {
      if (c === "'" && n === "'") i++
      else if (c === "'") inStr = false
    } else if (c === '-' && n === '-') {
      inLine = true
      i++
    } else if (c === '/' && n === '*') {
      inBlock = true
      i++
    } else if (c === "'") {
      inStr = true
    } else if (c === ';') {
      spans.push({ from: start, to: i + 1, text: text.slice(start, i + 1) })
      start = i + 1
    }
    i++
  }
  if (start < text.length) spans.push({ from: start, to: text.length, text: text.slice(start) })

  const cur = spans.find((s) => pos >= s.from && pos <= s.to && s.text.trim())
  if (cur) return cur.text.trim()
  // 光标在空白处：先往前找，再往后找
  const before = spans.filter((s) => s.to <= pos && s.text.trim()).pop()
  if (before) return before.text.trim()
  const after = spans.find((s) => s.from >= pos && s.text.trim())
  if (after) return after.text.trim()
  return text.trim()
}

/** 光标所在语句（供父组件的「只跑这一句」使用） */
function getStatementAtCursor(): string {
  const ed = view.value
  if (!ed) return props.modelValue.trim()
  return statementAt(ed.state.doc.toString(), ed.state.selection.main.head)
}

/* ---------------- 编辑器生命周期 ---------------- */

function makeState(doc: string): EditorState {
  return EditorState.create({
    doc,
    extensions: [
      lineNumberExt,
      highlightActiveLineGutter(),
      highlightSpecialChars(),
      history(),
      drawSelection(),
      dropCursor(),
      rectangularSelection(),
      crosshairCursor(),
      highlightActiveLine(),
      highlightSelectionMatches(),
      EditorState.allowMultipleSelections.of(true),
      EditorState.tabSize.of(2),
      indentOnInput(),
      bracketMatching(),
      closeBrackets(),
      // 语言支持 + 补全（关键字 / 表名 / 列名）
      langCompartment.of(sqlSupport()),
      readonlyCompartment.of(readonlyExtension()),
      placeholder(props.hint),
      editorHighlight,
      editorTheme,
      keymap.of([
        // 补全键位放最前：弹窗开着时 Enter 接受候选，否则落到 defaultKeymap 的换行
        ...completionKeymap,
        ...closeBracketsKeymap,
        // Ctrl+Shift+Enter 必须排在 Ctrl+Enter 前面：
        // CodeMirror 的 keymap 是按顺序匹配的，`Ctrl-Enter` 排在前面会把带 Shift 的组合也吃掉。
        {
          key: 'Mod-Shift-Enter',
          run: () => {
            emit('run', 'all')
            return true
          },
        },
        {
          key: 'Ctrl-Shift-Enter',
          run: () => {
            emit('run', 'all')
            return true
          },
        },
        // Ctrl+Enter：有选中跑选中（父组件处理），否则只跑光标所在那一句
        {
          key: 'Mod-Enter',
          run: () => {
            emit('run', 'stmt')
            return true
          },
        },
        // 部分输入法/系统把 Ctrl+Enter 单独上报，一并兜住
        {
          key: 'Ctrl-Enter',
          run: () => {
            emit('run', 'stmt')
            return true
          },
        },
        // F5 保持老习惯：有选中跑选中，否则跑全文（不传 mode）
        // 返回 true 时 CodeMirror 会 preventDefault，浏览器/Electron 不会把它当成刷新 ——
        // 这也是必须写在 keymap 里、而不能只靠 window 监听的原因。
        {
          key: 'F5',
          run: () => {
            emit('run')
            return true
          },
        },
        { key: 'Mod-/', run: toggleComment },
        { key: 'Ctrl-/', run: toggleComment },
        ...defaultKeymap,
        ...searchKeymap,
        ...historyKeymap,
        indentWithTab,
      ]),
      EditorView.contentAttributes.of({ spellcheck: 'false', autocapitalize: 'off' }),
      EditorView.updateListener.of((upd) => {
        // 选区变化（含光标移动、拖选、Ctrl+A）都要上报，父组件据此切换执行目标
        if (upd.selectionSet || upd.docChanged) emitSelection()
        if (upd.selectionSet || upd.docChanged) emitCursor()
        if (!upd.docChanged) return
        const v = upd.state.doc.toString()
        // 只在「用户输入」时回写；外部整篇替换由 watch 负责，避免回环
        if (v !== props.modelValue) emit('update:modelValue', v)
        scheduleDetect()
      }),
    ],
  })
}

onMounted(() => {
  if (!host.value) return
  view.value = new EditorView({ state: makeState(props.modelValue), parent: host.value })
  emitDetected()
  emitSelection()
  emitCursor()
})

onBeforeUnmount(() => {
  if (detectTimer) window.clearTimeout(detectTimer)
  view.value?.destroy()
  view.value = null
})

/** 外部整篇替换（切标签页、示例 SQL、格式化等） */
watch(
  () => props.modelValue,
  (v) => {
    const ed = view.value
    if (!ed || v === ed.state.doc.toString()) return
    // 用 setState 而不是 dispatch 正文替换：切标签页时撤销栈不能跨标签页串味
    ed.setState(makeState(v))
    ed.requestMeasure()
    // 新文档的选区是空的，必须重置缓存后再上报，否则父组件会停在「上一页的选中内容」
    lastSel = ''
    lastCursor = ''
    emitSelection()
    emitCursor()
    emitDetected()
  },
)

watch(
  () => props.readonly,
  () => {
    view.value?.dispatch({ effects: readonlyCompartment.reconfigure(readonlyExtension()) })
  },
)

watch(
  () => props.dialect,
  () => {
    view.value?.dispatch({ effects: langCompartment.reconfigure(sqlSupport()) })
  },
)

// 列是按需拉的，网络回来得比按键慢：光标若正停在点号后，数据到了就补弹一次候选
watch(
  () => props.columns,
  () => {
    const ed = view.value
    if (!ed || !ed.hasFocus) return
    const pos = ed.state.selection.main.head
    if (pos <= 0 || ed.state.doc.sliceString(pos - 1, pos) !== '.') return
    startCompletion(ed)
  },
  { deep: true },
)

/* ---------------- 对外方法（与旧实现保持一致） ---------------- */

/**
 * 在光标处插入文本（供对象树「Alt+单击表名」调用）。
 * 有选区则替换选区，插入后光标停在文本末尾并聚焦。
 */
function insertText(text: string) {
  const ed = view.value
  if (!ed) {
    emit('update:modelValue', props.modelValue + text)
    return
  }
  const r = ed.state.selection.main
  ed.dispatch({
    changes: { from: r.from, to: r.to, insert: text },
    selection: { anchor: r.from + text.length },
    scrollIntoView: true,
  })
  ed.focus()
}

/**
 * 整体替换内容（供「点击表名生成查询模板」调用）。
 *
 * @param text     新的 SQL 全文
 * @param selStart 替换后选区的起点（默认末尾）
 * @param selEnd   替换后选区的终点（默认与 selStart 相同 = 光标）
 */
function replaceAll(text: string, selStart?: number, selEnd?: number) {
  const ed = view.value
  if (!ed) {
    emit('update:modelValue', text)
    return
  }
  const clamp = (n: number) => Math.min(Math.max(0, Math.trunc(n)), text.length)
  const s = selStart == null ? text.length : clamp(selStart)
  const e = selEnd == null ? s : Math.max(s, clamp(selEnd))
  ed.dispatch({
    changes: { from: 0, to: ed.state.doc.length, insert: text },
    selection: { anchor: s, head: e },
    scrollIntoView: true,
  })
  ed.focus()
}

/** 滚回顶部（切标签页时避免停在上一页的滚动位置） */
function resetScroll() {
  const ed = view.value
  if (!ed) return
  ed.scrollDOM.scrollTop = 0
  ed.scrollDOM.scrollLeft = 0
  ed.requestMeasure()
}

/** 聚焦编辑器（切回已有标签页） */
function focus() {
  view.value?.focus()
}

/** 重新上报表名（切数据源后父组件的列缓存已清空，需要再要一次） */
function redetect() {
  lastDetected = ''
  emitDetected()
}

defineExpose({
  insertText,
  replaceAll,
  resetScroll,
  focus,
  redetect,
  getSelectedText: selectedText,
  getStatementAtCursor,
})
</script>

<template>
  <div ref="host" class="sql-editor"></div>
</template>

<style scoped>
.sql-editor {
  flex: 1;
  min-height: 0;
  min-width: 0;
  display: flex;
  overflow: hidden;
}
.sql-editor :deep(.cm-editor) {
  flex: 1;
  min-width: 0;
}
</style>
