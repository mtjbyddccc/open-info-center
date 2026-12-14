-- =====================================================================
-- V24 · Excel 导入建表（biz_type='IMPORT'）
--
-- 需求：类 Navicat 导入向导 —— 上传 .xlsx → 解析推断列型 → 提工单审批 →
--       审批通过后异步建表 + 分批写入数据，前端轮询进度。
-- 方案：
--   1) ticket 加 import_payload 列（与 export_payload / ops_payload / draft_payload
--      同模式，存导入定义 JSON：importId/sheetName/targetTable/columns/totalRows）；
--   2) 新表 ticket_import_file：上传文件登记 + 生命周期管理（文件本体在服务器
--      磁盘临时目录，不入库；status 标记 UPLOADED/BOUND/CONSUMED/PURGED）；
--   3) 新表 ticket_import_progress：导入执行进度（一工单一行，执行器每批
--      INSERT 后 UPDATE 一次，前端轮询渲染进度条）。
-- =====================================================================

SET NAMES utf8mb4;

-- 1. ticket 加 import_payload（biz_type 字典扩展 IMPORT）
ALTER TABLE `ticket`
  ADD COLUMN `import_payload` JSON NULL
    COMMENT 'biz_type=IMPORT 时的导入定义：{importId,fileName,sheetName,targetTable,columns[],totalRows,batchSize}'
    AFTER `draft_payload`,
  MODIFY COLUMN `biz_type` VARCHAR(16) NOT NULL DEFAULT 'CHANGE'
    COMMENT 'CHANGE 变更 / EXPORT 导出审批 / OPS 运维报备 / CALIBER 口径审核 / CALC_PARAM 计算参数 / IMPORT Excel导入';

-- 2. ticket_import_file · 上传文件登记 + 生命周期
CREATE TABLE `ticket_import_file` (
  `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `import_id`    CHAR(36)        NOT NULL COMMENT '对外凭据（UUID）；磁盘路径由服务端拼 dir/{import_id}.xlsx，不经客户端',
  `file_name`    VARCHAR(255)    NOT NULL COMMENT '原始文件名（仅展示）',
  `file_size`    BIGINT UNSIGNED NOT NULL COMMENT '文件字节数',
  `sheet_name`   VARCHAR(128)    NULL COMMENT '选定解析的 sheet 名',
  `total_rows`   BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '数据行数（不含表头）',
  `columns_meta` JSON            NULL COMMENT '列元数据快照（表头/推断类型/nullable）',
  `status`       VARCHAR(16)     NOT NULL DEFAULT 'UPLOADED'
                 COMMENT 'UPLOADED 已上传未提单 / BOUND 已绑定工单 / CONSUMED 执行成功已删 / PURGED 过期已清理',
  `ticket_id`    BIGINT UNSIGNED NULL COMMENT '→ ticket.id（提单后绑定，一文件一单）',
  `purged_at`    DATETIME(3)     NULL,
  `created_by`   BIGINT UNSIGNED NOT NULL,
  `created_at`   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_import_id` (`import_id`),
  KEY `idx_status_created` (`status`, `created_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'Excel 导入临时文件登记表（文件本体在服务器磁盘，不入库）';

-- 3. ticket_import_progress · 导入执行进度（一工单一行，轮询数据源）
CREATE TABLE `ticket_import_progress` (
  `id`                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `ticket_id`          BIGINT UNSIGNED NOT NULL COMMENT '→ ticket.id',
  `phase`              VARCHAR(16)     NOT NULL DEFAULT 'PENDING'
                       COMMENT 'PENDING/CREATING_TABLE/INSERTING/SUCCESS/FAILED/INTERRUPTED',
  `total_rows`         BIGINT UNSIGNED NOT NULL DEFAULT 0,
  `imported_rows`      BIGINT UNSIGNED NOT NULL DEFAULT 0,
  `failed_rows`        BIGINT UNSIGNED NOT NULL DEFAULT 0,
  `batch_size`         INT             NOT NULL DEFAULT 500,
  `speed_rows_per_sec` INT             NULL COMMENT '近段写入速率（行/秒，每 10 批刷新）',
  `error_msg`          TEXT            NULL,
  `started_at`         DATETIME(3)     NULL,
  `finished_at`        DATETIME(3)     NULL,
  `updated_at`         DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ticket` (`ticket_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'Excel 导入执行进度（前端轮询；服务重启后残留 RUNNING 行由恢复器置 INTERRUPTED）';
