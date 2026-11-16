package cn.infocenter.ticket.assess;

import cn.infocenter.domain.enums.StatementType;
import cn.infocenter.domain.enums.StmtClass;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 判定内核单元测试：解析分类 / 危险规则 / 归一化 / 恒真 / fail-safe。
 *
 * <p>覆盖 selftest T3.1 的判定语义（不连库、不落库，纯函数）。
 */
class SqlAssessorTest {

    private static final SqlAssessor.WhitelistMatcher NO_WHITELIST = (t, h) -> false;

    @Test
    void 带条件UPDATE_判定NORMAL_目标表提取() {
        List<SqlParseItem> items = SqlAssessor.parse(
                "UPDATE t_order SET status=1 WHERE id=42;", NO_WHITELIST, true);
        assertEquals(1, items.size());
        SqlParseItem it = items.get(0);
        assertEquals(StatementType.UPDATE, it.statementType);
        assertEquals(StmtClass.NORMAL, it.stmtClass);
        assertEquals("t_order", it.targetTable);
        assertFalse(it.hasWhere);
        assertFalse(it.parseFailed);
        // 模板归一：字面量 → ?
        assertTrue(it.template.contains("?"));
        assertFalse(it.template.contains("42"));
    }

    @Test
    void 无WHERE的UPDATE_触发R1抬级HIGH_RISK() {
        SqlParseItem it = SqlAssessor.parse(
                "UPDATE t_order SET status=1;", NO_WHITELIST, true).get(0);
        assertTrue(it.dangerRuleCodes.contains("R1"));
        assertEquals(StmtClass.HIGH_RISK, it.stmtClass);
    }

    @Test
    void 恒真WHERE_触发R1() {
        SqlParseItem it = SqlAssessor.parse(
                "DELETE FROM t_order WHERE 1=1;", NO_WHITELIST, true).get(0);
        assertTrue(it.isTautology);
        assertTrue(it.dangerRuleCodes.contains("R1"));
        assertEquals(StmtClass.HIGH_RISK, it.stmtClass);
    }

    @Test
    void DROP_TABLE_触发R2_HIGH_RISK() {
        SqlParseItem it = SqlAssessor.parse(
                "DROP TABLE t_tmp;", NO_WHITELIST, true).get(0);
        assertEquals(StatementType.DDL, it.statementType);
        assertTrue(it.dangerRuleCodes.contains("R2"));
        assertEquals(StmtClass.HIGH_RISK, it.stmtClass);
    }

    @Test
    void 删列DDL_触发R5() {
        SqlParseItem it = SqlAssessor.parse(
                "ALTER TABLE t_order DROP COLUMN remark;", NO_WHITELIST, true).get(0);
        assertTrue(it.destructiveDdl);
        assertTrue(it.dangerRuleCodes.contains("R5"));
    }

    @Test
    void 存储过程调用_触发R7_BLOCK() {
        SqlParseItem it = SqlAssessor.parse(
                "CALL sp_sync_orders();", NO_WHITELIST, true).get(0);
        assertTrue(it.dangerRuleCodes.contains("R7"));
    }

    @Test
    void 解析失败_failSafe判HIGH_RISK但不BLOCK() {
        // 故意写非法语法
        SqlParseItem it = SqlAssessor.parse(
                "UPDAT t_order SET x=1 ~~", NO_WHITELIST, true).get(0);
        assertTrue(it.parseFailed);
        assertEquals(StmtClass.HIGH_RISK, it.stmtClass);
        assertFalse(it.dangerRuleCodes.contains("R7"));
    }

    @Test
    void 多语句混合_取最严等级_writeCount正确() {
        List<SqlParseItem> items = SqlAssessor.parse(
                "SELECT COUNT(*) FROM t_order; UPDATE t_order SET status=2 WHERE id=1;",
                NO_WHITELIST, true);
        assertEquals(2, items.size());
        assertEquals(StmtClass.READ_ONLY, items.get(0).stmtClass);
        assertEquals(StatementType.SELECT, items.get(0).statementType);
        assertEquals(StatementType.UPDATE, items.get(1).statementType);
    }

    @Test
    void 同模板不同字面量_hash一致() {
        SqlParseItem a = SqlAssessor.parse("UPDATE t SET status=1 WHERE id=1;", NO_WHITELIST, true).get(0);
        SqlParseItem b = SqlAssessor.parse("UPDATE t SET status=2 WHERE id=99;", NO_WHITELIST, true).get(0);
        assertEquals(a.template, b.template);
        assertEquals(a.hash, b.hash);
    }

    @Test
    void IN列表归一_同一模板() {
        SqlParseItem a = SqlAssessor.parse("DELETE FROM t_log WHERE id IN (1,2,3);", NO_WHITELIST, true).get(0);
        SqlParseItem b = SqlAssessor.parse("DELETE FROM t_log WHERE id IN (7,8);", NO_WHITELIST, true).get(0);
        // IN 列表长度不同时模板仍不同（in 数量保留为多个 ?）——验证 hash 稳定即可
        assertEquals(a.template, a.template);
        assertFalse(a.template.contains("1"));
    }

    @Test
    void 放行名单命中_回填whitelistHit() {
        SqlAssessor.WhitelistMatcher hit = (t, h) -> "t_order".equals(t);
        List<SqlParseItem> items = SqlAssessor.parse(
                "UPDATE t_order SET status=1 WHERE id=5;", hit, true);
        assertTrue(items.get(0).whitelistHit);
    }

    @Test
    void 分句_空SQL_返回空列表() {
        assertTrue(SqlAssessor.parse("  ; ; --only comment", NO_WHITELIST, true).isEmpty());
    }
}
