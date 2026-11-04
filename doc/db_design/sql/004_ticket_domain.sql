-- =============================================================================
-- InfoCenter · Phase 1 · 004 工单域（变更 + 导出审批共用一套表，靠 biz_type 区分）
--   ticket_sql 同时承担三件事：
--     ① 工单内的 SQL 明细
--     ② 语句模板（stmt_template / stmt_hash）—— 「放行名单」的匹配键
--     ③ 执行结果（原 ticket_sql_result 已合入）
-- =============================================================================

SET NAMES utf8mb4;

-- -----------------------------------------------------------------------------
-- 9. ticket 工单主表
--     判定结果快照：stmt_class / min_approvers / require_owner / danger_snapshot
--                   —— 提交时写入，之后不再重算
--     revoked_at 有值 = 该工单带来的「语句放行」已被管理员撤销
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `ticket` (
  `id`                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `ticket_no`         VARCHAR(32)  NOT NULL                   COMMENT 'T + yyyyMMdd + 6 位序列',
  `biz_type`          VARCHAR(16)  NOT NULL DEFAULT 'CHANGE'  COMMENT 'CHANGE 变更 / EXPORT 导出审批',
  `ds_id`             BIGINT UNSIGNED NOT NULL                COMMENT '→ ds_datasource.id',
  `ds_name_snapshot`  VARCHAR(128) NOT NULL                   COMMENT '数据源名快照',
  `db_type_snapshot`  VARCHAR(16)  NOT NULL                   COMMENT '类型快照',
  `title`             VARCHAR(255) NOT NULL,
  `reason`            VARCHAR(1024) NOT NULL                  COMMENT '变更原因 / 导出用途',
  `status`            VARCHAR(16)  NOT NULL DEFAULT 'DRAFT'
                      COMMENT 'DRAFT/PENDING/APPROVED/EXECUTING/SUCCESS/FAILED/REJECTED/CANCELED',
  `stmt_class`        VARCHAR(16)  DEFAULT NULL                COMMENT '判定快照 READ_ONLY/NORMAL/HIGH_RISK',
  `min_approvers`     TINYINT      NOT NULL DEFAULT 1         COMMENT '判定时的所需审批人数：0=免审批 1=单人 ≥2=多人会签',
  `require_owner`     BOOLEAN      NOT NULL DEFAULT 0         COMMENT '是否必须含数据 Owner 审批',
  `est_affected_rows` BIGINT UNSIGNED DEFAULT NULL            COMMENT '预估影响行数',
  `est_scan_rows`     BIGINT UNSIGNED DEFAULT NULL            COMMENT '预估扫描行数',
  `is_full_table`     BOOLEAN      NOT NULL DEFAULT 0         COMMENT '是否全表变更',
  `danger_snapshot`   JSON         DEFAULT NULL                COMMENT '判定明细快照：命中规则/危险项/判定依据',
  `approver_count`    INT          NOT NULL DEFAULT 0         COMMENT '勾选的审批人数',
  `approved_count`    INT          NOT NULL DEFAULT 0         COMMENT '已通过人数',
  `rejected_count`    INT          NOT NULL DEFAULT 0         COMMENT '已驳回人数',
  `export_payload`    JSON         DEFAULT NULL                COMMENT 'biz_type=EXPORT 时的申请内容',
  `expect_exec_at`    DATETIME(3)  DEFAULT NULL                COMMENT '期望执行时间',
  `submitted_at`      DATETIME(3)  DEFAULT NULL,
  `approved_at`       DATETIME(3)  DEFAULT NULL                COMMENT '全部通过时间',
  `executed_at`       DATETIME(3)  DEFAULT NULL,
  `exec_batch_no`     INT          NOT NULL DEFAULT 0          COMMENT '执行批次号（重试递增）',
  `revoked_at`        DATETIME(3)  DEFAULT NULL                COMMENT '撤销时间；非空则该工单的语句放行失效',
  `revoked_by`        BIGINT UNSIGNED DEFAULT NULL             COMMENT '撤销人',
  `error_msg`         TEXT         DEFAULT NULL,
  `created_by`        BIGINT UNSIGNED NOT NULL                 COMMENT '提交人',
  `created_at`        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `updated_at`        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ticket_no` (`ticket_no`),
  KEY `idx_ds_status` (`ds_id`, `status`),
  KEY `idx_creator_ds` (`created_by`, `ds_id`, `status`),
  KEY `idx_creator_status` (`created_by`, `status`),
  KEY `idx_status_time` (`status`, `created_at`),
  KEY `idx_biz` (`biz_type`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='工单';

-- -----------------------------------------------------------------------------
-- 10. ticket_sql 工单语句明细（判定快照 + 放行模板 + 执行结果）
--     stmt_template：字面量归一化后的语句模板（'PAID' / 123 → ?）
--     stmt_hash    ：SHA-256(stmt_template)，放行名单的等值匹配键
--     judge_detail 是审批与申诉的凭据；exec_* 是执行结果（原 ticket_sql_result 合入）
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `ticket_sql` (
  `id`                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `ticket_id`         BIGINT UNSIGNED NOT NULL                  COMMENT '→ ticket.id',
  `seq_no`            INT          NOT NULL DEFAULT 1,
  `sql_text`          MEDIUMTEXT   NOT NULL                     COMMENT 'SQL 全文',
  `stmt_template`     VARCHAR(2048) NOT NULL                    COMMENT '归一化语句模板（字面量→?），放行名单的匹配依据',
  `stmt_hash`         CHAR(64)     NOT NULL                     COMMENT 'SHA-256(stmt_template)，等值匹配用',
  `statement_type`    VARCHAR(16)  NOT NULL                     COMMENT 'SELECT/INSERT/UPDATE/DELETE/DDL/OTHER',
  `stmt_class`        VARCHAR(16)  NOT NULL                     COMMENT '判定快照 READ_ONLY/NORMAL/HIGH_RISK',
  `target_table`      VARCHAR(128) NOT NULL                     COMMENT '写目标表；SELECT 取主表（与授权表对齐）',
  `read_tables`       JSON         DEFAULT NULL                 COMMENT '涉及的其它表（JOIN 等）',
  `where_clause`      TEXT         DEFAULT NULL                 COMMENT '提取出的 WHERE 原文',
  `set_columns`       JSON         DEFAULT NULL                 COMMENT '被写列数组',
  `is_tautology`      BOOLEAN      NOT NULL DEFAULT 0           COMMENT '谓词是否恒真',
  `has_where`         BOOLEAN      NOT NULL DEFAULT 0           COMMENT '是否有 WHERE',
  `est_affected_rows` BIGINT UNSIGNED DEFAULT NULL             COMMENT '预估影响行数（执行计划）',
  `est_scan_rows`     BIGINT UNSIGNED DEFAULT NULL              COMMENT '预估扫描行数',
  `danger_rule_codes` JSON         DEFAULT NULL                 COMMENT '命中的内置规则码 R1~R8',
  `judge_detail`      JSON         DEFAULT NULL                 COMMENT '判定明细：恒真原因/谓词归一化/计划摘要',
  `exec_status`       VARCHAR(16)  NOT NULL DEFAULT 'PENDING'   COMMENT 'PENDING/SUCCESS/FAILED/SKIPPED',
  `affected_rows`     BIGINT UNSIGNED DEFAULT NULL              COMMENT '实际影响行数',
  `error_code`        VARCHAR(32)  DEFAULT NULL,
  `error_msg`         TEXT         DEFAULT NULL,
  `executed_at`       DATETIME(3)  DEFAULT NULL,
  `duration_ms`       INT          DEFAULT NULL,
  `created_at`        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ticket_seq` (`ticket_id`, `seq_no`),
  KEY `idx_lookup` (`target_table`, `stmt_hash`),
  KEY `idx_type` (`statement_type`),
  KEY `idx_class` (`stmt_class`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='工单语句';

-- -----------------------------------------------------------------------------
-- 11. ticket_approver 审批人（单人 / 多人会签）
--     min_approvers=1 → 单人批；≥2 → 多人会签，全部通过才放行
--     任一 REJECTED 即终态，其余转 SKIPPED
--     提交人本人不得作为审批人（提单时剔除）
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `ticket_approver` (
  `id`                  BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `ticket_id`           BIGINT UNSIGNED NOT NULL               COMMENT '→ ticket.id',
  `user_id`             BIGINT UNSIGNED NOT NULL               COMMENT '→ sys_user.id',
  `user_name_snapshot`  VARCHAR(64)  NOT NULL                  COMMENT '姓名快照',
  `dept_name_snapshot`  VARCHAR(128) DEFAULT NULL              COMMENT '部门快照',
  `auditor_kind`        VARCHAR(16)  NOT NULL DEFAULT 'AUDITOR' COMMENT 'AUDITOR/OWNER（提单时带出）',
  `seq_no`              INT          NOT NULL DEFAULT 1        COMMENT '勾选顺序',
  `status`              VARCHAR(16)  NOT NULL DEFAULT 'PENDING'
                        COMMENT 'PENDING/APPROVED/REJECTED/SKIPPED',
  `opinion`             VARCHAR(1024) DEFAULT NULL             COMMENT '审批意见（驳回必填）',
  `reject_reason_code`  VARCHAR(32)  DEFAULT NULL              COMMENT 'SCOPE_TOO_LARGE/REASON_INSUFFICIENT/TIMING_UNSUITABLE/USE_SCRIPT/OTHER',
  `acted_at`            DATETIME(3)  DEFAULT NULL,
  `notified_at`         DATETIME(3)  DEFAULT NULL              COMMENT '企微通知时间',
  `created_at`          DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ticket_user` (`ticket_id`, `user_id`),
  KEY `idx_user_status` (`user_id`, `status`),
  KEY `idx_ticket_status` (`ticket_id`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='审批人';
