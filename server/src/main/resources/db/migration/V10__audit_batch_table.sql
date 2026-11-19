-- =============================================================================
-- V10 · 批量补报幂等：改用独立批次表
--
-- V9 把 (user_id, client_batch_id) 唯一键加在 `audit_query_log` 上 —— 这是错的：
-- **一个批次含多条日志**，第二行就撞唯一键（Duplicate entry），整批报 50000。
--
-- 正确模型：幂等键属于「批次」这个对象，不属于「日志」这个对象。
--   audit_query_batch  一行 = 一次批量补报（user_id + client_batch_id 唯一）
--   audit_query_log.client_batch_id 只作追溯用（不加唯一键）
-- =============================================================================

-- ① 去掉错的唯一键，保留列作追溯
ALTER TABLE `audit_query_log`
  DROP INDEX `uk_user_batch`;

-- ② 批次表：唯一键在这里才成立
CREATE TABLE IF NOT EXISTS `audit_query_batch` (
  `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `client_batch_id` VARCHAR(64)  NOT NULL                    COMMENT '客户端生成的批次号（UUID）',
  `user_id`         BIGINT UNSIGNED NOT NULL                 COMMENT '上报人',
  `user_name`       VARCHAR(64)  DEFAULT NULL                COMMENT '快照',
  `log_count`       INT          NOT NULL DEFAULT 0          COMMENT '本批日志条数',
  `source`          VARCHAR(16)  NOT NULL DEFAULT 'CLIENT'   COMMENT '记录来源',
  `ip`              VARCHAR(45)  DEFAULT NULL,
  `client_version`  VARCHAR(32)  DEFAULT NULL,
  `created_at`      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_batch` (`user_id`, `client_batch_id`),
  KEY `idx_created` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='查询日志批量补报批次（幂等键）';
