-- =====================================================================
-- V18 · 平台级审核池允许「同一人同时是运维审核 + 口径审核」
--
-- 背景：V17 复用 ds_auditor 并约定 ds_id=0 为平台级池，运维审核（OPSAUDIT）
-- 与口径审核（CALIBER）共用这一组行。但 V2 的唯一键是 uk_ds_user(ds_id, user_id)，
-- 同一人在 ds_id=0 下只能有一行 —— 管理台把某人加进口径审核池时，
-- 会覆盖掉他的运维审核记录（反之亦然）。
--
-- 变更：唯一键扩为 (ds_id, user_id, auditor_kind)。
-- 数据源池（ds_id>0）仍由服务端按 userId 去重（一人一角色），行为不变。
-- =====================================================================

SET NAMES utf8mb4;

ALTER TABLE `ds_auditor`
  DROP INDEX `uk_ds_user`,
  ADD UNIQUE KEY `uk_ds_user_kind` (`ds_id`, `user_id`, `auditor_kind`);
