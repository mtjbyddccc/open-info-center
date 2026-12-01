-- =====================================================================
-- V17 · 审核人候选池化（平台级运维审核池 / 口径审核池）+ 口径交叉审核
--
-- 决策（2026-12-02 用户拍板）：
--   1. 运维审核不再「持 opsaudit 即可审」——管理台「审核人配置」新增平台级池，
--      显式添加才生效；opsaudit 权限保留控制模块可见性，与审核资格分离；
--   2. 口径台账新增/修改/删除一律交叉审核（biz_type='CALIBER' 工单），
--      通过后自动落库 + 触发 OM 推送，无人可免审（governance ≠ 免审）。
--
-- 平台级池复用 ds_auditor 表：约定 ds_id=0 表示平台级（不挂库），
--   uk_ds_user(ds_id, user_id) 天然兼容；auditor_kind 扩 OPSAUDIT / CALIBER。
-- 迁移同时把当前持 opsaudit 权限的用户平滑写入运维审核池，升级后行为不突变。
-- =====================================================================

SET NAMES utf8mb4;

-- -----------------------------------------------------------------------------
-- 1. auditor_kind 字段注释扩展（字面值无需改列型：VARCHAR(16) 存 OPSAUDIT/CALIBER 足够）
-- -----------------------------------------------------------------------------
ALTER TABLE `ds_auditor`
  MODIFY COLUMN `auditor_kind` VARCHAR(16) NOT NULL DEFAULT 'AUDITOR'
  COMMENT 'AUDITOR 审核人 / OWNER 数据 Owner / OPSAUDIT 运维审核（平台池 ds_id=0） / CALIBER 口径审核（平台池 ds_id=0）';

-- -----------------------------------------------------------------------------
-- 2. 平滑迁移：现有持 opsaudit 权限的在职用户 → 平台级运维审核池（ds_id=0）
--    （幂等：已存在的组合跳过；DISTINCT 去重——同一用户可能持多个绑 opsaudit 的角色，
--      INSERT..SELECT 同批内 NOT EXISTS 互不可见，必须先去重；governance 持有者
--      不自动入口径池——口径审核人须显式配置）
-- -----------------------------------------------------------------------------
INSERT INTO `ds_auditor` (`ds_id`, `user_id`, `auditor_kind`, `is_active`, `created_by`)
SELECT 0, holder.`user_id`, 'OPSAUDIT', 1, NULL
FROM (
  SELECT DISTINCT ur.`user_id`
  FROM `sys_user_role` ur
  JOIN `sys_role_permission` rp ON rp.`role_id` = ur.`role_id`
  JOIN `sys_user` u ON u.`id` = ur.`user_id`
  WHERE rp.`perm_code` = 'opsaudit'
    AND u.`deleted` = 0 AND u.`status` = 1
) holder
WHERE NOT EXISTS (
  SELECT 1 FROM `ds_auditor` existed
  WHERE existed.`ds_id` = 0 AND existed.`user_id` = holder.`user_id`
);
