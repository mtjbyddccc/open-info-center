-- =====================================================================
-- V16 · OPS 工单允许不指定数据源
--
-- 背景：V14 引入运维操作报备（biz_type='OPS'），契约明确 dsId **可空**
-- （运维操作主体是自然语言描述，很多定位不到具体库）。但 V4 建 ticket 时
-- ds_id / ds_name_snapshot / db_type_snapshot 均为 NOT NULL，
-- 导致「不指定数据源」的报备提交直接 500（Column 'ds_id' cannot be null）。
--
-- 变更：三列放开为 NULL。CHANGE / EXPORT 工单的写入路径仍会强制携带数据源
-- （服务端 requireEnabledDs 校验），本迁移不改变其语义。
-- =====================================================================

SET NAMES utf8mb4;

ALTER TABLE `ticket`
  MODIFY COLUMN `ds_id` BIGINT UNSIGNED NULL COMMENT '→ ds_datasource.id（OPS 运维报备可空）',
  MODIFY COLUMN `ds_name_snapshot` VARCHAR(128) NULL COMMENT '数据源名快照（OPS 运维报备可空）',
  MODIFY COLUMN `db_type_snapshot` VARCHAR(16) NULL COMMENT '类型快照（OPS 运维报备可空）';
