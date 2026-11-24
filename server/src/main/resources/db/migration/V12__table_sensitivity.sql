-- =====================================================================
-- V12 · 敏感表分级（表级安全分级 + 运维等级预留）
--
-- 与库级 `ds_datasource.tier` 是两套体系：
--   tier        库的运维风险维度（核心生产 / 一般业务 / 开发测试）
--   security_level 表的数据敏感度维度（公开 / 内部 / 秘密 / 机密）
-- 判定优先级：有表级记录（ACTIVE）→ 以表级为准；无记录 → 按库 tier 现状。
--
-- 判定依据拆分为三个独立字段（NULL = 无该部分，即原文档「否」）：
--   has_personal_info / has_sensitive_info / has_trade_secret
-- 最终等级以 security_level 为准（= 分项就高，可手动上调不可下调），
-- 分项字段仅作追溯与后续细粒度规则迭代的输入。
-- =====================================================================

CREATE TABLE `sec_table_level` (
  `id`                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `ds_id`              BIGINT UNSIGNED          NULL COMMENT '→ ds_datasource.id；库未纳管时 NULL（仅台账，不参与判定）',
  `db_name`            VARCHAR(128)   NOT NULL COMMENT '库名（与 ds_datasource.db_name 对齐；ds_id 为空时的关联键）',
  `table_name`         VARCHAR(128)   NOT NULL COMMENT '小写纯表名（判定匹配键）',
  `table_comment`      VARCHAR(255)            NULL COMMENT '表中文名及注释',
  `system_name`        VARCHAR(64)             NULL COMMENT '所属系统（WMS/OMS/数据中台…）',

  `security_level`     VARCHAR(8)     NOT NULL COMMENT '最终安全级别：L1 公开 / L2 内部 / L3 秘密 / L4 机密（= 分项就高，可上调不可下调）',
  `has_personal_info`  VARCHAR(8)              NULL COMMENT '是否含个人信息及类型：NULL=无，L3/L4=该部分敏感度',
  `has_sensitive_info` VARCHAR(8)              NULL COMMENT '是否含敏感个人信息：NULL=无，L4=机密',
  `has_trade_secret`   VARCHAR(8)              NULL COMMENT '是否涉商业秘密：NULL=无，L2/L3/L4=该部分敏感度',
  `security_remark`    VARCHAR(255)            NULL COMMENT '判定备注（其它依据说明）',

  `center_name`        VARCHAR(100)            NULL COMMENT '所属中心名（适用范围维度：当前均为「信息管理中心」，判定按登录人 center_name 比对）',
  `dept_code`          VARCHAR(50)             NULL COMMENT '部门编码（预留：后续依赖部门编码时启用，当前为空）',

  `ops_level`          VARCHAR(8)              NULL COMMENT '运维等级 L1~L4（预留，不参与判定）',
  `ops_impact`         VARCHAR(8)              NULL COMMENT '影响程度（预留）',
  `ops_recover`        VARCHAR(8)              NULL COMMENT '恢复难易程度（预留）',

  `status`             VARCHAR(16)    NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE 参与判定 / DISABLED 停用',
  `remark`             VARCHAR(255)            NULL COMMENT '备注',
  `updated_by`         BIGINT UNSIGNED         NULL COMMENT '最近更新人',
  `created_at`         DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `updated_at`         DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),

  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ds_table` (`ds_id`, `db_name`, `table_name`),
  KEY `idx_lookup` (`db_name`, `table_name`, `status`),
  KEY `idx_center` (`center_name`, `status`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '敏感表分级（表级安全分级 L1~L4 + 运维等级预留）';
