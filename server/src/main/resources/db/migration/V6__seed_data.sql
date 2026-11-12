-- =============================================================================
-- InfoCenter · Phase 1 · 006 种子数据
--   执行顺序：001 → 002 → 003 → 004 → 005 → 006
--   幂等：全部使用 INSERT ... ON DUPLICATE KEY UPDATE，重复执行不报错、不产生警告、
--         且会刷新为最新值
-- =============================================================================

SET NAMES utf8mb4;

-- -----------------------------------------------------------------------------
-- A. 内置角色（3 个）
--    Phase 1 无权限点字典表：功能权限按 role_code 在代码里枚举（见文档 01 域 §2）
-- -----------------------------------------------------------------------------
INSERT INTO `sys_role`
  (`id`,`role_code`,`role_name`,`role_type`,`is_locked`,`description`) VALUES
  (1,'USER',   '普通用户','SYSTEM',1,'可查询授权库、导出、提交工单'),
  (2,'AUDITOR','审核人',  'SYSTEM',1,'在普通用户基础上可审批工单与查看审计'),
  (3,'ADMIN',  '管理员',  'SYSTEM',1,'全部功能，含数据源/审核人/授权配置') AS new
ON DUPLICATE KEY UPDATE
  `role_name`=new.role_name, `role_type`=new.role_type,
  `is_locked`=new.is_locked, `description`=new.description;

-- -----------------------------------------------------------------------------
-- B. 演示用户（已停用）
--    sys_user 为沿用旧系统的共享表（2162 个真实用户），本项目不再插入演示用户，
--    也不允许 ON DUPLICATE KEY UPDATE 改写共享表数据。
--    自测所需的用户角色 / 授权 / 审核人数据，请按 selftest/README.md §3
--    用真实登录名（sys_user.username）手工配置。
-- -----------------------------------------------------------------------------
-- INSERT INTO `sys_user` ... 已移除（共享表不可写演示数据）
-- INSERT INTO `sys_user_role` ... 已移除（避免角色误挂到真实用户）
-- INSERT INTO `ds_auditor` ... 已移除（避免候选池误指向真实用户）
-- INSERT INTO `sys_user_ds_grant` ... 已移除（同上）

-- A2. 角色分配示例（按需启用：把 <登录名> 换成 sys_user.username 中的真实值）
-- INSERT INTO `sys_user_role` (`user_id`,`role_id`,`source`)
--   SELECT u.id, 3, 'MANUAL' FROM sys_user u WHERE u.username='admin';   -- ADMIN
--   SELECT u.id, 1, 'MANUAL' FROM sys_user u WHERE u.username='george';  -- USER

-- -----------------------------------------------------------------------------
-- C. 演示数据源（4 个，覆盖 MySQL / SQL Server 与 L1 / L2 / L3）
-- -----------------------------------------------------------------------------
INSERT INTO `ds_datasource`
  (`id`,`ds_code`,`ds_name`,`db_type`,`host`,`port`,`db_name`,`schema_name`,`tier`,`status`,
   `export_row_threshold`,`is_stmt_whitelist_enabled`,`ro_ip_whitelist`,`remark`) VALUES
  (1,'prod-order-db',  '订单生产库',  'MYSQL',     '10.20.1.11',3306,'order_center',NULL,'L1','ENABLED',10000,1,'10.20.0.0/16,192.168.3.0/24','核心生产库'),
  (2,'biz-crm-db',     'CRM 业务库',  'MYSQL',     '10.20.2.31',3306,'crm',         NULL,'L2','ENABLED',10000,1,'10.20.0.0/16','一般业务库'),
  (3,'dev-sandbox-db', '开发沙箱库',  'MYSQL',     '10.20.9.12',3306,'sandbox',     NULL,'L3','ENABLED',50000,1,'10.20.0.0/16','开发测试库，普通语句免审批'),
  (4,'ms-report-db',   '报表库',      'SQLSERVER', '10.20.3.44',1433,'report',      'dbo','L1','ENABLED',10000,1,'10.20.0.0/16','SQL Server 核心库') AS new
ON DUPLICATE KEY UPDATE
  `ds_name`=new.ds_name, `db_type`=new.db_type, `host`=new.host,
  `port`=new.port, `db_name`=new.db_name, `schema_name`=new.schema_name,
  `tier`=new.tier, `status`=new.status,
  `export_row_threshold`=new.export_row_threshold,
  `is_stmt_whitelist_enabled`=new.is_stmt_whitelist_enabled,
  `ro_ip_whitelist`=new.ro_ip_whitelist, `remark`=new.remark;

-- -----------------------------------------------------------------------------
-- D. 数据源审核人（审批候选池）—— 已清空
--    提单人从中勾选；候选池依赖 ds_id × user_id，user 体系已切换为真实登录名，
--    按需手工配置（参考 selftest/README.md §3）。
-- -----------------------------------------------------------------------------
-- INSERT INTO `ds_auditor` ... 已移除

-- -----------------------------------------------------------------------------
-- E. 用户授权（人 × 库 × 表）—— 已清空
--    table_name='*' 表示整库；具体表行优先于 '*' 行，冲突取更严者。
--    自测数据按 selftest/README.md §3 用真实登录名手工配置。
-- -----------------------------------------------------------------------------
-- INSERT INTO `sys_user_ds_grant` ... 已移除

-- -----------------------------------------------------------------------------
-- F. 审批策略矩阵（9 行）—— 「库分级 × 语句类别 → 需要几个人审批」
--    min_approvers：0=免审批 1=单人审批 ≥2=多人会签
--    require_owner：L1 库要求审批人里至少含 1 名数据 Owner
-- -----------------------------------------------------------------------------
INSERT INTO `policy_approval_matrix`
  (`id`,`ds_tier`,`stmt_class`,`min_approvers`,`require_owner`,`notify_auditors`) VALUES
  (1,'L1','READ_ONLY',  0,0,1),
  (2,'L1','NORMAL',     2,1,1),
  (3,'L1','HIGH_RISK',  2,1,1),
  (4,'L2','READ_ONLY',  0,0,1),
  (5,'L2','NORMAL',     1,0,1),
  (6,'L2','HIGH_RISK',  2,0,1),
  (7,'L3','READ_ONLY',  0,0,1),
  (8,'L3','NORMAL',     0,0,1),   -- L3 普通语句：服务端直接执行，免人工审批
  (9,'L3','HIGH_RISK',  1,0,1) AS new
ON DUPLICATE KEY UPDATE
  `min_approvers`=new.min_approvers, `require_owner`=new.require_owner,
  `notify_auditors`=new.notify_auditors;
