/**
 * core/demos.ts · 工作台示例 SQL
 *
 * 这些是**编辑器里的示例文本**，不是数据 —— 目的是让用户一眼看懂
 * 「哪种写法是只读、哪种会触发审批、哪种被判高危」。
 *
 * 里面的表名（t_order 等）只是示意，不保证目标库真实存在；
 * 真实可用表请以左侧「对象浏览」从目标库读回来的清单为准。
 */
export const DEMOS: Record<string, string> = {
  select: `-- 只读语句：判定为 READ_ONLY，不触发审批
-- 表名仅为示例，请从左侧「对象浏览」点表名生成真实可执行的查询
SELECT TOP 100 *
FROM dbo.sys_users
ORDER BY 1 DESC;`,
  update: `-- 变更语句：带 WHERE 的单表更新，判定为 NORMAL
UPDATE dbo.t_order
SET status = 'CANCELED'
WHERE order_no = 'SO202610220091';`,
  danger: `-- 高危演示：无 WHERE 的全表操作（触发 R1 规则）
DELETE FROM dbo.t_operation_log;`,
  pseudo: `-- ⚠ 伪 WHERE 演示：1=1 恒真，语义上等价于全表更新
-- 平台按 AST 判定「恒真谓词」，可写集合 = 全表
UPDATE dbo.t_order
SET status = 'CANCELED'
WHERE 1=1;`,
  single: `-- 唯一键等值：可写集合 ≤ 1 行，L1 开发测试库可免审批
UPDATE dbo.t_order
SET status = 'CANCELED'
WHERE order_no = 'SO202610220091';`,
}
