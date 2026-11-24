-- =============================================================================
-- InfoCenter · V12 敏感表分级
--   表级安全分级 L1~L4（公开 / 内部 / 秘密 / 机密）+ 运维等级预留。
--   依据《数据安全项目分级机制》：
--     安全分级 = 敏感度分级（是否含个人信息 / 敏感个人信息 / 商业机密）就高
--   判定口径：
--     有表级记录（ACTIVE）→ 以表级为主；未命中 → 按库 tier 现状运作。
--     登录人 sys_user.center_name 与记录 center_name（默认「信息管理中心」）比对：
--       本中心成员  → 变更按表级提升（L3 ≥1 审核人不强制 Owner / L4 ≥2 人含 Owner），
--                     查询导出不受限；
--       跨中心成员 → L1 放行，L2/L3/L4 查询/导出被拦截引导提工单，变更按同档提升。
--   适用范围字段：center_name（本期判定维度）/ dept_code（预留，当前为空）。
-- =============================================================================

SET NAMES utf8mb4;

-- -----------------------------------------------------------------------------
-- sec_table_level 敏感表分级
--   一张表两套等级一次录入：security_level（本期核心）+ ops_level（预留不参与判定）
--   判定依据拆为三个独立字段（NULL = 无该部分，即原文档「否」），便于后续独立迭代
--   security_level = 三分项就高，允许管理员手动上调、不允许下调（保存时校验）
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sec_table_level` (
  `id`                  BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',

  -- ── 表定位 ──────────────────────────────────────────────────────────────
  `ds_id`               BIGINT UNSIGNED          NULL COMMENT '→ ds_datasource.id；库未纳管时 NULL（仅台账，按 db_name 参与判定）',
  `db_name`             VARCHAR(128)   NOT NULL              COMMENT '库名（与 ds_datasource.db_name 对齐；ds_id 为空时的关联键）',
  `table_name`          VARCHAR(128)   NOT NULL              COMMENT '小写纯表名（判定匹配键）',
  `table_comment`       VARCHAR(255)            NULL         COMMENT '表中文名及注释',
  `system_name`         VARCHAR(64)             NULL         COMMENT '所属系统（WMS/OMS/数据中台…）',

  -- ── 安全分级（本期核心） ────────────────────────────────────────────────
  `security_level`      VARCHAR(8)     NOT NULL              COMMENT '最终安全级别：L1 公开 / L2 内部 / L3 秘密 / L4 机密（= 分项就高，可上调不可下调）',
  `has_personal_info`   VARCHAR(8)              NULL         COMMENT '是否含个人信息及类型：NULL=无，L3/L4=该部分敏感度',
  `has_sensitive_info`  VARCHAR(8)              NULL         COMMENT '是否含敏感个人信息：NULL=无，L4=机密',
  `has_trade_secret`    VARCHAR(8)              NULL         COMMENT '是否涉商业秘密：NULL=无，L2/L3/L4=该部分敏感度',
  `security_remark`     VARCHAR(255)            NULL         COMMENT '判定备注（其它依据说明）',

  -- ── 适用范围（本期依赖 center_name，dept_code 预留） ────────────────────
  `center_name`         VARCHAR(100)            NULL         COMMENT '所属中心名（与 sys_user.center_name 比对；当前均为「信息管理中心」）',
  `dept_code`           VARCHAR(50)             NULL         COMMENT '部门编码（预留：后续依赖部门编码时启用，当前为空）',

  -- ── 运维等级（预留，不参与判定） ────────────────────────────────────────
  `ops_level`           VARCHAR(8)              NULL         COMMENT '运维等级 L1~L4（预留）',
  `ops_impact`          VARCHAR(8)              NULL         COMMENT '影响程度（预留）',
  `ops_recover`         VARCHAR(8)              NULL         COMMENT '恢复难易程度（预留）',

  `status`              VARCHAR(16)    NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE 参与判定 / DISABLED 停用',
  `remark`              VARCHAR(255)            NULL         COMMENT '备注',
  `updated_by`          BIGINT UNSIGNED         NULL         COMMENT '最近更新人',
  `created_at`          DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `updated_at`          DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),

  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ds_table` (`ds_id`, `db_name`, `table_name`),
  KEY `idx_lookup` (`db_name`, `table_name`, `status`),
  KEY `idx_center` (`center_name`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='敏感表分级（表级安全分级 L1~L4 + 运维等级预留）';
