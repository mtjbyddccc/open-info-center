-- =====================================================================
-- V13 · 库级分级（tier）编号方向对齐数据安全国标：数字越大，保密要求越高
--
-- 改造前（旧口径，数字越大越「不敏感」）：
--   L1 = 核心生产库（最敏感，写操作 ≥2 人 + Owner）
--   L2 = 一般业务库
--   L3 = 开发测试库（最不敏感，普通变更可免审批、可直连执行）
--
-- 改造后（新口径，与表级 security_level L1 公开 → L4 机密 同向）：
--   L1 = 开发测试库（最不敏感）
--   L2 = 一般业务库
--   L3 = 核心生产库（最敏感）
--
-- 即：**L1 与 L3 互换，L2 保持不变**。语义与审批要求一一对应平移，
-- 因此业务规则（免审批仅 L1+NORMAL、L3 写操作强制 ≥2 人 + Owner）无需额外补救。
--
-- 影响表（已确认全库仅这两张表存 tier 字面值；ticket 只有 ds_name 快照、无 tier 快照）：
--   ds_datasource.tier
--   policy_approval_matrix.ds_tier
--
-- ⚠️ policy_approval_matrix 唯一键是 (ds_tier, stmt_class)，直接 CASE 互换会撞键，
--    因此先搬到临时值 T3/T1，再落到目标值。
-- =====================================================================

-- ---------------------------------------------------------------------
-- 1. 审批策略矩阵：先换到中间态，避免唯一键冲突
-- ---------------------------------------------------------------------
UPDATE `policy_approval_matrix`
SET `ds_tier` = CASE `ds_tier`
                  WHEN 'L1' THEN 'T3'
                  WHEN 'L3' THEN 'T1'
                  ELSE `ds_tier`
                END
WHERE `ds_tier` IN ('L1', 'L3');

UPDATE `policy_approval_matrix`
SET `ds_tier` = CASE `ds_tier`
                  WHEN 'T3' THEN 'L3'
                  WHEN 'T1' THEN 'L1'
                  ELSE `ds_tier`
                END
WHERE `ds_tier` IN ('T1', 'T3');

-- ---------------------------------------------------------------------
-- 2. 数据源：单表无分级参与唯一键，可直接互换
-- ---------------------------------------------------------------------
UPDATE `ds_datasource`
SET `tier` = CASE `tier`
               WHEN 'L1' THEN 'L3'
               WHEN 'L3' THEN 'L1'
               ELSE `tier`
             END
WHERE `tier` IN ('L1', 'L3');
