-- =============================================================================
-- InfoCenter · Phase 1 · 001 用户与权限域
-- 元数据库：MySQL 8.0 / InnoDB / utf8mb4
-- 说明：不建物理外键，引用完整性由应用层在事务内保证（索引必须建）
-- =============================================================================

SET NAMES utf8mb4;
SET FOREIGN_KEY_CHECKS = 0;

-- -----------------------------------------------------------------------------
-- 1. sys_user 用户（账号体系挂在企微上，无独立密码）
--    dept_id / dept_name 是纯属性：仅用于展示与审计，不参与任何权限计算
--    center_name 为纯属性：不参与角色权限计算，但作为敏感表跨中心判定维度（V12）
--    ⚠️ 真实环境 sys_user 映射旧共享表（含 center_name 等列）；本脚本用于全新建库
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_user` (
  `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `wecom_userid`  VARCHAR(64)     NOT NULL                COMMENT '企微 UserID，登录匹配键',
  `name`          VARCHAR(64)     NOT NULL                COMMENT '姓名（企微同步）',
  `dept_id`       VARCHAR(64)     DEFAULT NULL            COMMENT '企微部门 ID（纯属性：仅用于展示与审计，不参与权限计算）',
  `dept_name`     VARCHAR(128)    DEFAULT NULL            COMMENT '部门名称（纯属性：仅用于展示与审计，不参与权限计算）',
  `center_name`   VARCHAR(100)    DEFAULT NULL            COMMENT '所属中心名（纯属性；敏感表跨中心判定维度：与 sec_table_level.center_name 比对，V12）',
  `email`         VARCHAR(128)    DEFAULT NULL            COMMENT '邮箱',
  `mobile`        VARCHAR(32)     DEFAULT NULL            COMMENT '手机号（PII，展示需脱敏）',
  `avatar_url`    VARCHAR(512)    DEFAULT NULL            COMMENT '头像',
  `status`        VARCHAR(16)     NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/DISABLED/LEFT',
  `last_login_at` DATETIME(3)     DEFAULT NULL            COMMENT '最近登录时间',
  `created_at`    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `updated_at`    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_wecom_userid` (`wecom_userid`),
  KEY `idx_dept` (`dept_id`),
  KEY `idx_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户';

-- -----------------------------------------------------------------------------
-- 2. sys_role 角色
--    Phase 1 权限点字典表已砍：功能权限按 role_code 枚举在代码里（见文档 01 域 §2）
--    角色可叠加：一个人同时是 USER + AUDITOR 就有提交权和审批权
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_role` (
  `id`          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `role_code`   VARCHAR(32)  NOT NULL                       COMMENT 'USER/AUDITOR/ADMIN/自定义',
  `role_name`   VARCHAR(64)  NOT NULL                       COMMENT '显示名',
  `role_type`   VARCHAR(16)  NOT NULL DEFAULT 'CUSTOM'      COMMENT 'SYSTEM/CUSTOM',
  `is_locked`   BOOLEAN      NOT NULL DEFAULT 0             COMMENT '1=系统角色，不可删除',
  `description` VARCHAR(255) DEFAULT NULL,
  `created_at`  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `updated_at`  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_role_code` (`role_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='角色';

-- -----------------------------------------------------------------------------
-- 3. sys_user_role 用户角色
--    权限跟随人走：角色直接配到人身上，不做部门继承
--    source Phase 1 恒为 MANUAL；保留字段是为将来若恢复部门级授权时无需改表
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_user_role` (
  `id`         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `user_id`    BIGINT UNSIGNED NOT NULL                      COMMENT '→ sys_user.id',
  `role_id`    BIGINT UNSIGNED NOT NULL                      COMMENT '→ sys_role.id',
  `source`     VARCHAR(16)  NOT NULL DEFAULT 'MANUAL'        COMMENT '角色来源，Phase 1 恒为 MANUAL（不继承部门）',
  `created_by` BIGINT UNSIGNED DEFAULT NULL,
  `created_at` DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_role` (`user_id`, `role_id`),
  KEY `idx_role` (`role_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户角色';

-- -----------------------------------------------------------------------------
-- 4. sys_user_ds_grant 用户授权（人 × 库 × 表）—— 第一道闸门
--    table_name = '*' 表示该库全部表；具体表名行优先于 '*' 行
--    两条行都命中且取值冲突时取更严者（任一为 0 则该能力为 0）
--    联动：can_submit=1 自动开 can_query；can_query=0 联动关 can_submit
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_user_ds_grant` (
  `id`         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `user_id`    BIGINT UNSIGNED NOT NULL                      COMMENT '→ sys_user.id',
  `ds_id`      BIGINT UNSIGNED NOT NULL                      COMMENT '→ ds_datasource.id',
  `table_name` VARCHAR(128) NOT NULL DEFAULT '*'            COMMENT '表名；* 表示该库全部表',
  `can_query`  BOOLEAN      NOT NULL DEFAULT 0               COMMENT '1=可查询（下发只读凭证）',
  `can_submit` BOOLEAN      NOT NULL DEFAULT 0               COMMENT '1=可提单（提交变更工单/导出申请）',
  `granted_by` BIGINT UNSIGNED DEFAULT NULL                  COMMENT '授权人',
  `granted_at` DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '首次授权时间',
  `updated_at` DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_ds_table` (`user_id`, `ds_id`, `table_name`),
  KEY `idx_ds_table` (`ds_id`, `table_name`),
  KEY `idx_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户授权（人×库×表）';

SET FOREIGN_KEY_CHECKS = 1;
