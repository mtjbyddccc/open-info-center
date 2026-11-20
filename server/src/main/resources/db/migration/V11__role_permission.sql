-- =============================================================================
-- InfoCenter · V11 · 角色权限点（自定义角色支持）
--
-- 背景：Phase 1 早期把「角色 → 功能权限点」硬编码在 `RolePerms` 代码里，
--       结果是 `sys_role` 虽然能插 CUSTOM 行，但新角色算出来的权限点是空集，
--       绑给人等于「无角色」—— 管理台也就没法提供「新增角色」。
--
-- 本迁移把「角色 × 权限点」落成数据，权限点**字典**仍由代码
-- （`ClientPerms`）作为唯一真相：新增权限点必须改代码，但「哪个角色有哪些权限点」
-- 从此可以在管理台在线配置。
--
-- 权限点取值见 `cn.infocenter.security.ClientPerms`（11 个短码）：
--   wb / export / submit / approve / audit / usermgr / role / grant / ds / auditor / cfg
-- =============================================================================

SET NAMES utf8mb4;

-- -----------------------------------------------------------------------------
-- 1. sys_role_permission 角色权限点
--    一个角色一行一个权限点；删除角色时必须先清空本表（服务端在同一事务内处理）
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `sys_role_permission` (
  `id`         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `role_id`    BIGINT UNSIGNED NOT NULL                     COMMENT '→ sys_role.id',
  `perm_code`  VARCHAR(32)  NOT NULL                        COMMENT '功能权限点短码（ClientPerms）',
  `created_by` BIGINT UNSIGNED DEFAULT NULL                 COMMENT '授权操作人 sys_user.id',
  `created_at` DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_role_perm` (`role_id`, `perm_code`),
  KEY `idx_perm_code` (`perm_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='角色权限点';

-- -----------------------------------------------------------------------------
-- 2. 内置角色权限点种子（与 RolePerms.BY_ROLE 完全一致）
--    USER    : wb / export / submit
--    AUDITOR : USER + approve / audit
--    ADMIN   : 全部 11 个
-- -----------------------------------------------------------------------------
INSERT INTO `sys_role_permission` (`role_id`, `perm_code`)
SELECT r.`id`, p.`perm_code`
FROM `sys_role` r
JOIN (
  SELECT 'USER' AS `role_code`, 'wb' AS `perm_code`
  UNION ALL SELECT 'USER', 'export'
  UNION ALL SELECT 'USER', 'submit'
  UNION ALL SELECT 'AUDITOR', 'wb'
  UNION ALL SELECT 'AUDITOR', 'export'
  UNION ALL SELECT 'AUDITOR', 'submit'
  UNION ALL SELECT 'AUDITOR', 'approve'
  UNION ALL SELECT 'AUDITOR', 'audit'
  UNION ALL SELECT 'ADMIN', 'wb'
  UNION ALL SELECT 'ADMIN', 'export'
  UNION ALL SELECT 'ADMIN', 'submit'
  UNION ALL SELECT 'ADMIN', 'approve'
  UNION ALL SELECT 'ADMIN', 'audit'
  UNION ALL SELECT 'ADMIN', 'usermgr'
  UNION ALL SELECT 'ADMIN', 'role'
  UNION ALL SELECT 'ADMIN', 'grant'
  UNION ALL SELECT 'ADMIN', 'ds'
  UNION ALL SELECT 'ADMIN', 'auditor'
  UNION ALL SELECT 'ADMIN', 'cfg'
) p ON p.`role_code` = r.`role_code`
ON DUPLICATE KEY UPDATE `perm_code` = VALUES(`perm_code`);
