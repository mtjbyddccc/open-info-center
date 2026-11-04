-- =============================================================================
-- InfoCenter · Phase 1 · 002 数据源域
-- =============================================================================

SET NAMES utf8mb4;

-- -----------------------------------------------------------------------------
-- 5. ds_datasource 数据源（含分级 tier —— 审批判定的第一维）
--    Phase 1 只把「必须按库差异化」的参数放这里；其余参数见代码常量表（文档 06 域 §1.6）
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `ds_datasource` (
  `id`                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `ds_code`            VARCHAR(32)  NOT NULL                  COMMENT '业务编码，如 prod-order-db',
  `ds_name`            VARCHAR(128) NOT NULL                  COMMENT '显示名',
  `db_type`            VARCHAR(16)  NOT NULL DEFAULT 'MYSQL'   COMMENT 'MYSQL/SQLSERVER',
  `host`               VARCHAR(255) NOT NULL                  COMMENT '主机地址或 IP',
  `port`               INT          NOT NULL                  COMMENT 'MySQL 3306 / SQL Server 1433',
  `db_name`            VARCHAR(128) NOT NULL                  COMMENT '库名（SQL Server 为 database）',
  `schema_name`        VARCHAR(128) DEFAULT NULL              COMMENT 'SQL Server schema；MySQL 恒 NULL',
  `tier`               VARCHAR(8)   NOT NULL DEFAULT 'L2'     COMMENT 'L1 核心生产 / L2 一般业务 / L3 开发测试',
  `status`             VARCHAR(16)  NOT NULL DEFAULT 'ENABLED' COMMENT 'ENABLED/DISABLED',
  `export_row_threshold` INT        NOT NULL DEFAULT 10000    COMMENT '导出超此行数走 EXPORT 工单审批',
  `is_stmt_whitelist_enabled` BOOLEAN NOT NULL DEFAULT 1      COMMENT '1=启用语句放行名单；0=全部语句每次都审批',
  `ro_ip_whitelist`    VARCHAR(512) DEFAULT NULL              COMMENT '只读凭证来源 IP 白名单，逗号分隔或 CIDR',
  `connect_timeout_sec` INT         NOT NULL DEFAULT 10,
  `max_connections`    INT          NOT NULL DEFAULT 10,
  `remark`             VARCHAR(255) DEFAULT NULL,
  `created_by`         BIGINT UNSIGNED DEFAULT NULL,
  `created_at`         DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `updated_by`         BIGINT UNSIGNED DEFAULT NULL,
  `updated_at`         DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  `deleted_at`         DATETIME(3)  DEFAULT NULL              COMMENT '软删除',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ds_code` (`ds_code`),
  KEY `idx_tier_status` (`tier`, `status`),
  KEY `idx_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='数据源';

-- -----------------------------------------------------------------------------
-- 6. ds_credential 数据源凭证（账号分离）
--     RO_READONLY → 下发客户端（仅内存）
--     RW_EXEC     → 仅服务端，工单执行用，绝不下发
--     RW_ADMIN    → 仅服务端，视图代理/收敛/审计采集用，绝不下发
--     密文：AES-256-GCM；secret_iv 为 12 字节 GCM IV
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `ds_credential` (
  `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `ds_id`           BIGINT UNSIGNED NOT NULL                   COMMENT '→ ds_datasource.id',
  `cred_type`       VARCHAR(16)  NOT NULL                      COMMENT 'RO_READONLY/RW_EXEC/RW_ADMIN',
  `username`        VARCHAR(128) NOT NULL                      COMMENT '数据库账号名',
  `secret_cipher`   VARBINARY(512) NOT NULL                    COMMENT 'AES-256-GCM 密文',
  `secret_iv`       BINARY(12)   NOT NULL                      COMMENT 'GCM IV',
  `secret_key_id`   VARCHAR(64)  NOT NULL                      COMMENT '密钥版本标识，支持轮换',
  `status`          VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE'    COMMENT 'ACTIVE/ROTATING/DISABLED',
  `last_rotated_at` DATETIME(3)  DEFAULT NULL,
  `rotate_by`       BIGINT UNSIGNED DEFAULT NULL,
  `created_at`      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `updated_at`      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  KEY `idx_ds_type` (`ds_id`, `cred_type`),
  KEY `idx_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='数据源凭证';

-- -----------------------------------------------------------------------------
-- 7. ds_auditor 数据源审核人（审批候选池）
--     提单人从中勾选，勾选人数 ≥ 矩阵给的 min_approvers 才允许提交
--     min_approvers=1 且候选池只有一人 → 单人审批；≥2 → 多人会签
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `ds_auditor` (
  `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `ds_id`        BIGINT UNSIGNED NOT NULL                     COMMENT '→ ds_datasource.id',
  `user_id`      BIGINT UNSIGNED NOT NULL                     COMMENT '→ sys_user.id',
  `auditor_kind` VARCHAR(16)  NOT NULL DEFAULT 'AUDITOR'      COMMENT 'AUDITOR 审核人 / OWNER 数据 Owner（L1 要求含 Owner）',
  `is_active`    BOOLEAN      NOT NULL DEFAULT 1              COMMENT '0=停用，不再作为可选审核人',
  `created_by`   BIGINT UNSIGNED DEFAULT NULL,
  `created_at`   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `updated_at`   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ds_user` (`ds_id`, `user_id`),
  KEY `idx_user` (`user_id`, `is_active`),
  KEY `idx_ds_active` (`ds_id`, `is_active`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='数据源审核人';
