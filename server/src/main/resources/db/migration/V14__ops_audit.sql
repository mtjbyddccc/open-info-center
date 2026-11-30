-- =====================================================================
-- V14 · 运维审计（ops_operation_log）+ 新权限点种子（opsaudit / governance）
--
-- 需求来源：开发文档db.md §10 运维审计、§11 口径审计（权限部分）。
--
-- 机制（详见 doc/db_design/08-运维审计与口径审计域.md）：
--   运维人员（USER 即可）在工作台「运维审计」模块发起操作报备申请
--   → biz_type='OPS' 的工单（复用 ticket / ticket_approver 状态机，
--     固定 minApprovers=1、无 requireOwner、不执行）
--   → 审核人 = 全平台持 opsaudit 权限者任勾 ≥1 人
--   → 审批通过后物化为本表一行（含审批快照），保留期暂不限制。
--   特点：操作内容主体是自然语言描述（很多没有 SQL、定位不到具体库），
--   所以 ds_id 可空、审核人不按库配候选池。
-- =====================================================================

SET NAMES utf8mb4;

-- -----------------------------------------------------------------------------
-- 1. ops_operation_log 运维操作留痕（OPS 工单审批通过后的归档视图）
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `ops_operation_log` (
  `id`                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `ticket_id`          BIGINT UNSIGNED NOT NULL                COMMENT '→ ticket.id（来源 OPS 工单，追溯链入口）',
  `ticket_no`          VARCHAR(64)     NOT NULL                COMMENT '工单号快照',
  `op_title`           VARCHAR(255)    NOT NULL                COMMENT '操作标题（如「刷新销售记录广告费」）',
  `op_desc`            TEXT            NOT NULL                COMMENT '操作描述（自然语言主体）',
  `op_sql`             MEDIUMTEXT               NULL           COMMENT '实际执行的 SQL（有则附）',
  `ds_id`              BIGINT UNSIGNED          NULL           COMMENT '目标库（可空——很多操作定位不到具体库）',
  `ds_name`            VARCHAR(128)             NULL           COMMENT '目标库名快照',
  `op_time`            DATETIME(3)              NULL           COMMENT '操作实际发生时间（可补录，缺省 = 提交时间）',
  `related_tickets`    VARCHAR(255)             NULL           COMMENT '关联工单号（可选，逗号分隔）',
  `approvers_snapshot` JSON                     NULL           COMMENT '审批快照 [{userId,userName,kind,opinion,actedAt}]',
  `user_id`            BIGINT UNSIGNED          NULL           COMMENT '申请人（服务端补全，不信任客户端）',
  `user_name`          VARCHAR(64)              NULL           COMMENT '申请人姓名快照',
  `dept_name`          VARCHAR(128)             NULL           COMMENT '申请人部门快照',
  `ip`                 VARCHAR(45)              NULL           COMMENT '申请人 IP',
  `remark`             VARCHAR(500)             NULL           COMMENT '备注',
  `created_at`         DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `updated_at`         DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),

  PRIMARY KEY (`id`),
  KEY `idx_ticket` (ticket_id),
  KEY `idx_user_time` (user_id, created_at),
  KEY `idx_ds_time` (ds_id, op_time),
  KEY `idx_time` (op_time)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '运维操作留痕（OPS 工单审批通过后的归档视图，保留期暂不限制）';

-- -----------------------------------------------------------------------------
-- 2. ticket 新增 ops_payload 列（biz_type='OPS' 时的申请内容）+ biz_type 注释补 OPS
-- -----------------------------------------------------------------------------
ALTER TABLE `ticket`
  ADD COLUMN `ops_payload` JSON DEFAULT NULL
  COMMENT 'biz_type=OPS 时的申请内容：opTitle/opDesc/opSql/dsId/opTime/relatedTickets'
  AFTER `export_payload`;

ALTER TABLE `ticket`
  MODIFY COLUMN `biz_type` VARCHAR(16) NOT NULL DEFAULT 'CHANGE'
  COMMENT 'CHANGE 变更 / EXPORT 导出审批 / OPS 运维操作报备';

-- -----------------------------------------------------------------------------
-- 3. 新权限点种子：给 ADMIN（role_code='ADMIN'）补 opsaudit / governance
--    （ADMIN 在代码里恒有全部权限点，本种子保证「角色权限配置」页展示一致；
--     自定义角色由管理员按需勾配）
-- -----------------------------------------------------------------------------
INSERT INTO `sys_role_permission` (`role_id`, `perm_code`)
SELECT r.`id`, p.`perm_code`
FROM `sys_role` r
JOIN (
  SELECT 'ADMIN' AS `role_code`, 'opsaudit' AS `perm_code`
  UNION ALL SELECT 'ADMIN', 'governance'
) p ON r.`role_code` = p.`role_code`
LEFT JOIN `sys_role_permission` existed
  ON existed.`role_id` = r.`id` AND existed.`perm_code` = p.`perm_code`
WHERE existed.`id` IS NULL;
