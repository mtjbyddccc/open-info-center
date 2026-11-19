-- =============================================================================
-- V9 · 查询日志批量补报幂等键
--
-- 背景（04-audit.md §4）：断网恢复后客户端按批补报，服务端需按
-- `clientBatchId + userId` 幂等去重，重发不重复入库。
--
-- 单条上报（POST /query/audit）不带批次号，该列为 NULL；
-- MySQL 唯一索引允许多个 NULL，因此不影响单条上报。
-- =============================================================================

ALTER TABLE `audit_query_log`
  ADD COLUMN `client_batch_id` VARCHAR(64) DEFAULT NULL
      COMMENT '客户端批量补报批次号（幂等键；单条上报为 NULL）' AFTER `ip`,
  ADD UNIQUE KEY `uk_user_batch` (`user_id`, `client_batch_id`);
