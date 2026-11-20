/**
 * useColumnHints · 按需拉取「表 → 列」，供 SQL 编辑器做补全
 *
 * 为什么不一次性拉全库字段：336 张表要发 336 次请求，纯属自杀。
 * 编辑器解析出当前 SQL 用到了哪些表（`tables-detected` 事件）后，这里只补那几个。
 *
 * 三条硬约束：
 *  1. **失败静默** —— 补全只是锦上添花，取列失败绝不能打断用户写 SQL；
 *  2. **同一张表只请求一次** —— 输入是连续的，同一表名会被反复上报；
 *  3. **切数据源要清缓存** —— 不同库里同名表的列完全不同。
 */
import { ref } from 'vue'
import dsHttp from '@/api/ds'

export function useColumnHints() {
  /** 表名 → 列名（未拉到的表不在表里） */
  const columns = ref<Record<string, string[]>>({})
  /** 正在请求中的表，防止同一张表被并发请求多次 */
  const pending = new Set<string>()

  function reset() {
    columns.value = {}
    pending.clear()
  }

  /**
   * 确保这些表的列已知。
   *
   * @param dsId  当前数据源 id（null = 还没选库，直接跳过）
   * @param names 编辑器上报的表名
   */
  async function ensure(dsId: number | null | undefined, names: string[]) {
    if (dsId == null || !names.length) return
    for (const raw of names) {
      const name = (raw || '').trim()
      if (!name || pending.has(name) || columns.value[name]) continue
      pending.add(name)
      try {
        const cols = await dsHttp.listColumns(dsId, name)
        columns.value = { ...columns.value, [name]: cols.map((c) => c.column) }
      } catch {
        // 表名可能是别名/临时表/权限外对象 —— 静默跳过，下次输入会再试
      } finally {
        pending.delete(name)
      }
    }
  }

  return { columns, ensure, reset }
}
