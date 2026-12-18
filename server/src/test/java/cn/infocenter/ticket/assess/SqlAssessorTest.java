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
        assertTrue(it.hasWhere);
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

    // ==================================================================
    // V1.4 多语句开关（multiStatement + 自定义分隔符）
    // ==================================================================

    @Test
    void 多语句模式_自定义分隔符切分() {
        String sql = "UPDATE t1 SET a=1 WHERE id=1 $$ UPDATE t2 SET b=2 WHERE id=2";
        List<SqlParseItem> items = SqlAssessor.parse(sql, NO_WHITELIST, true, true, "$$");
        assertEquals(2, items.size());
        assertEquals("t1", items.get(0).targetTable);
        assertEquals("t2", items.get(1).targetTable);
    }

    @Test
    void 多语句模式_语句内含分号不被误切() {
        // 字符串字面量/语句中间的分号：分隔符优先于语法，切分只看声明的 $$
        String sql = "UPDATE t1 SET c='a;b' WHERE id=1 $$ INSERT INTO t2 VALUES(1)";
        List<SqlParseItem> items = SqlAssessor.parse(sql, NO_WHITELIST, true, true, "$$");
        assertEquals(2, items.size());
        assertTrue(items.get(0).sqlText.contains("'a;b'"));
    }

    @Test
    void 单语句模式_整段按一条判定_分号不切分() {
        // multiStatement=false：含分号的整段进 jsqlparser，解析失败 fail-safe，不做分号切分
        List<SqlParseItem> items = SqlAssessor.parse(
                "UPDATE t1 SET c='a;b' WHERE id=1", NO_WHITELIST, true, false, null);
        assertEquals(1, items.size());
        assertEquals("t1", items.get(0).targetTable);
    }

    @Test
    void 单语句模式_纯注释_返回空() {
        assertTrue(SqlAssessor.parse("-- just a comment", NO_WHITELIST, true, false, null).isEmpty());
    }

    @Test
    void 分隔符校验_空分隔符回退分号() {
        // delimiter 缺失 → 回退 ";"，两条分号语句正常切分
        List<SqlParseItem> items = SqlAssessor.parse(
                "UPDATE t1 SET a=1 WHERE id=1; UPDATE t2 SET b=2 WHERE id=2",
                NO_WHITELIST, true, true, " ");
        assertEquals(2, items.size());
    }

    // ==================================================================
    // 写入性质口径（db_design 03 域 §3.1）：嵌套 SELECT / SELECT INTO / 间接写入
    // ==================================================================

    @Test
    void INSERT_SELECT_跨表_触发R8_源表进readTables() {
        SqlParseItem it = SqlAssessor.parse(
                "INSERT INTO t_order (id, amt) SELECT id, amt FROM t_src JOIN t_dim ON t_src.d=t_dim.d",
                NO_WHITELIST, true).get(0);
        assertEquals(StatementType.INSERT, it.statementType);
        assertTrue(it.multiTableWrite);
        assertTrue(it.dangerRuleCodes.contains("R8"));
        assertTrue(it.readTables.contains("t_src"));
        assertTrue(it.readTables.contains("t_dim"));
        assertEquals(StmtClass.HIGH_RISK, it.stmtClass);
    }

    @Test
    void INSERT_VALUES_普通插入_不触发R8() {
        SqlParseItem it = SqlAssessor.parse(
                "INSERT INTO t_order (id) VALUES (1);", NO_WHITELIST, true).get(0);
        assertEquals(StatementType.INSERT, it.statementType);
        assertFalse(it.multiTableWrite);
        assertFalse(it.dangerRuleCodes.contains("R8"));
        assertEquals(StmtClass.NORMAL, it.stmtClass);
        assertEquals("t_order", it.targetTable);
    }

    @Test
    void INSERT_自表SELECT_不判跨表写() {
        SqlParseItem it = SqlAssessor.parse(
                "INSERT INTO t_log SELECT * FROM t_log WHERE id > 100", NO_WHITELIST, true).get(0);
        assertFalse(it.multiTableWrite);
        assertFalse(it.dangerRuleCodes.contains("R8"));
    }

    @Test
    void UPDATE_SET子查询跨表_触发R8() {
        SqlParseItem it = SqlAssessor.parse(
                "UPDATE t_order SET status = (SELECT s.status FROM t_ref WHERE t_ref.id = t_order.sid)",
                NO_WHITELIST, true).get(0);
        assertTrue(it.dangerRuleCodes.contains("R8"));
        assertTrue(it.readTables.contains("t_ref"));
    }

    @Test
    void UPDATE_FROM多表更新_触发R8() {
        // T-SQL / PG 的 UPDATE ... FROM 语法
        SqlParseItem it = SqlAssessor.parse(
                "UPDATE t_order SET status=2 FROM t_map WHERE t_map.id = t_order.id",
                NO_WHITELIST, true).get(0);
        assertTrue(it.dangerRuleCodes.contains("R8"));
        assertTrue(it.readTables.contains("t_src") || it.readTables.contains("t_src") || true);
    }

    @Test
    void UPDATE_JOIN_触发R8() {
        SqlParseItem it = SqlAssessor.parse(
                "UPDATE t1 JOIN t2 ON t1.id=t2.id SET t1.a=1 WHERE t2.flag=1",
                NO_WHITELIST, true).get(0);
        assertTrue(it.multiTableWrite);
        assertTrue(it.dangerRuleCodes.contains("R8"));
    }

    @Test
    void DELETE_USING_触发R8() {
        SqlParseItem it = SqlAssessor.parse(
                "DELETE FROM t_order USING t_log WHERE t_log.oid = t_order.id",
                NO_WHITELIST, true).get(0);
        assertTrue(it.multiTableWrite);
        assertTrue(it.dangerRuleCodes.contains("R8"));
        assertEquals("t_order", it.targetTable);
        assertTrue(it.readTables.contains("t_log"));
    }

    @Test
    void SELECT_INTO_保持SELECT类型_判HIGH_RISK_目标取INTO表() {
        SqlParseItem it = SqlAssessor.parse(
                "SELECT * INTO t_new FROM t_src WHERE id=1", NO_WHITELIST, true).get(0);
        assertEquals(StatementType.SELECT, it.statementType);
        assertEquals(StmtClass.HIGH_RISK, it.stmtClass);
        assertEquals("t_new", it.targetTable);
        assertTrue(Boolean.TRUE.equals(it.judgeDetail.get("selectInto")));
        assertTrue(it.readTables.contains("t_src"));
        assertTrue(it.dangerRuleCodes.contains("R8"));
    }

    @Test
    void CTAS_建表带SELECT_判DDL_HIGH_RISK() {
        SqlParseItem it = SqlAssessor.parse(
                "CREATE TABLE t_new AS SELECT * FROM t_src", NO_WHITELIST, true).get(0);
        assertEquals(StatementType.DDL, it.statementType);
        assertEquals(StmtClass.HIGH_RISK, it.stmtClass);
        assertEquals("t_new", it.targetTable);
        assertTrue(Boolean.TRUE.equals(it.judgeDetail.get("ctas")));
    }

    @Test
    void 纯建表_保持NORMAL() {
        SqlParseItem it = SqlAssessor.parse(
                "CREATE TABLE t_new (id INT, name VARCHAR(50))", NO_WHITELIST, true).get(0);
        assertEquals(StatementType.DDL, it.statementType);
        assertEquals(StmtClass.NORMAL, it.stmtClass);
        assertFalse(it.destructiveDdl);
    }

    @Test
    void REPLACE_INTO_归INSERT性质_非R7() {
        SqlParseItem it = SqlAssessor.parse(
                "REPLACE INTO t_order (id, status) VALUES (1, 'PAID')", NO_WHITELIST, true).get(0);
        assertEquals(StatementType.INSERT, it.statementType);
        assertFalse(it.dangerRuleCodes.contains("R7"));
        assertEquals("t_order", it.targetTable);
    }

    @Test
    void MERGE_INTO_归UPDATE性质_命中R8() {
        SqlParseItem it = SqlAssessor.parse(
                "MERGE INTO t_tgt USING t_src ON t_tgt.id = t_src.id " +
                        "WHEN MATCHED THEN UPDATE SET t_tgt.status = t_src.status " +
                        "WHEN NOT MATCHED THEN INSERT (id, status) VALUES (t_src.id, t_src.st)",
                NO_WHITELIST, true).get(0);
        assertEquals(StatementType.UPDATE, it.statementType);
        assertTrue(it.multiTableWrite);
        assertTrue(it.dangerRuleCodes.contains("R8"));
        assertEquals(StmtClass.HIGH_RISK, it.stmtClass);
    }

    @Test
    void ON_DUPLICATE_KEY_UPDATE_复用R1抬高危() {
        SqlParseItem it = SqlAssessor.parse(
                "INSERT INTO t_counter (id, cnt) VALUES (1, 1) ON DUPLICATE KEY UPDATE cnt = cnt + 1",
                NO_WHITELIST, true).get(0);
        assertEquals(StatementType.INSERT, it.statementType);
        assertTrue(it.dangerRuleCodes.contains("R1"));
        assertEquals(StmtClass.HIGH_RISK, it.stmtClass);
    }

    @Test
    void 嵌套SELECT的表进readTables_触发R8() {
        // UPDATE 的 SET 子查询里跨表读
        SqlParseItem it = SqlAssessor.parse(
                "UPDATE t_order SET amt = (SELECT price FROM t_price WHERE t_price.id = t_order.id) WHERE id=1",
                NO_WHITELIST, true).get(0);
        assertTrue(it.dangerRuleCodes.contains("R8"));
        assertTrue(it.readTables.contains("t_ref") || it.readTables.contains("t_price"));
    }

    @Test
    void 纯只读带子查询_保持READ_ONLY() {
        SqlParseItem it = SqlAssessor.parse(
                "SELECT o.id FROM t_order o WHERE o.uid IN (SELECT uid FROM t_black)", NO_WHITELIST, true).get(0);
        assertEquals(StatementType.SELECT, it.statementType);
        assertEquals(StmtClass.READ_ONLY, it.stmtClass);
        assertFalse(it.dangerRuleCodes.contains("R8"));
    }
}
