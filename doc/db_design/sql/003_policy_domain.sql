-- =============================================================================
-- InfoCenter · Phase 1 · 003 审批策略域
--   Phase 1 只保留「审批策略矩阵」一张表。
--   高危规则集（R1~R8）Phase 1 内置于代码常量，判定内核接口不变，
--   后续要可视化配置时再迁成 rule_stmt_rule 表（字段一一对应，见文档 03 域 §3）。
-- =============================================================================

SET NAMES utf8mb4;

-- -----------------------------------------------------------------------------
-- 8. policy_approval_matrix 审批策略矩阵
--     「库分级 × 语句类别 → 需要几个人审批」的落地表，改策略不动代码
--     stmt_class   : READ_ONLY 只读 / NORMAL 普通 / HIGH_RISK 高危
--     min_approvers: 0=免审批（服务端直接执行） 1=单人审批 ≥2=多人会签（全部通过）
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `policy_approval_matrix` (
  `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `ds_tier`         VARCHAR(8)   NOT NULL              COMMENT 'L1/L2/L3',
  `stmt_class`      VARCHAR(16)  NOT NULL              COMMENT 'READ_ONLY/NORMAL/HIGH_RISK',
  `min_approvers`   TINYINT      NOT NULL DEFAULT 1    COMMENT '所需审批人数：0=免审批 1=单人 ≥2=多人会签',
  `require_owner`   BOOLEAN      NOT NULL DEFAULT 0    COMMENT '1=必须含一名数据 Owner 审批',
  `notify_auditors` BOOLEAN      NOT NULL DEFAULT 1    COMMENT '1=提单后企微通知审核人',
  `enabled`         BOOLEAN      NOT NULL DEFAULT 1,
  `updated_by`      BIGINT UNSIGNED DEFAULT NULL,
  `updated_at`      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_tier_class` (`ds_tier`, `stmt_class`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='审批策略矩阵';
