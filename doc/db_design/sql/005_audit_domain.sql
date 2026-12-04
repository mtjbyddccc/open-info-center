-- =============================================================================
-- InfoCenter · Phase 1 · 005 审计域（三张分表）
--   audit_query_log  —— 查询行为，保留 6 个月
--   audit_change_log —— 工单/登录/权限变更 + 工单流转日志，保留 3 年
--   audit_export_log —— 导出事件，保留 3 年
-- 约定：审计表只允许 INSERT，不允许 UPDATE / DELETE；
--       清理靠 expire_at + 归档任务，保留删除痕迹
--       Phase 1 无会话表，故不存 session_id，以 user_id + ip + client_version 关联
-- 枚举：audit_change_log 的 category / action / biz_type / operator_role / source
--       完整取值与中文描述见文档「05-审计域.md」§2 行为事件枚举字典
--       工单类流转另带 ticket_biz_type（V20）：工单业务类型快照，见 §2 ③ 补充
-- =============================================================================

SET NAMES utf8mb4;

-- -----------------------------------------------------------------------------
-- 12. audit_query_log 查询日志
--     event_time 是客户端本地发生时间，created_at 是入库时间（断网补报时两者差很多）
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `audit_query_log` (
  `id`             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `event_time`     DATETIME(3)  NOT NULL                        COMMENT '查询发生时间（客户端本地时间）',
  `user_id`        BIGINT UNSIGNED DEFAULT NULL,
  `user_name`      VARCHAR(64)  DEFAULT NULL                    COMMENT '快照',
  `dept_name`      VARCHAR(128) DEFAULT NULL                    COMMENT '快照',
  `ds_id`          BIGINT UNSIGNED DEFAULT NULL,
  `ds_name`        VARCHAR(128) DEFAULT NULL                    COMMENT '快照',
  `db_type`        VARCHAR(16)  DEFAULT NULL,
  `table_name`     VARCHAR(128) DEFAULT NULL                    COMMENT '涉及的主表',
  `sql_text`       MEDIUMTEXT   NOT NULL                        COMMENT '查询语句全文',
  `duration_ms`    INT          DEFAULT NULL,
  `row_count`      INT          DEFAULT NULL                    COMMENT '返回行数',
  `scan_rows`      BIGINT UNSIGNED DEFAULT NULL                 COMMENT '扫描行数',
  `is_slow`        BOOLEAN      NOT NULL DEFAULT 0,
  `is_timeout`     BOOLEAN      NOT NULL DEFAULT 0,
  `error_msg`      TEXT         DEFAULT NULL,
  `source`         VARCHAR(16)  NOT NULL DEFAULT 'CLIENT'       COMMENT '记录来源：CLIENT客户端上报/DB数据库侧采集/RECONCILED双源对账',
  `client_version` VARCHAR(32)  DEFAULT NULL,
  `ip`             VARCHAR(45)  DEFAULT NULL,
  `expire_at`      DATETIME(3)  NOT NULL                        COMMENT '归档/清理时间点',
  `created_at`     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '入库时间',
  PRIMARY KEY (`id`),
  KEY `idx_user_time` (`user_id`, `event_time`),
  KEY `idx_ds_time` (`ds_id`, `event_time`),
  KEY `idx_ds_table_time` (`ds_id`, `table_name`, `event_time`),
  KEY `idx_time` (`event_time`),
  KEY `idx_expire` (`expire_at`),
  KEY `idx_sql` (`sql_text`(255))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='查询日志（保留 6 个月）';

-- -----------------------------------------------------------------------------
-- 13. audit_change_log 变更日志
--     仅服务端写入，天然不可绕过；覆盖工单全生命周期、所有配置变更与登录登出
--     ★ 同时承担「工单流转日志」职责（原 ticket_flow 已并入）：
--       category='TICKET' 时 action 取 SUBMIT/APPROVE/REJECT/CANCEL/EXECUTE/EXEC_SUCCESS/EXEC_FAIL，
--       from_value = 原状态，to_value = 新状态，biz_id = ticket.id，seq_no = 工单内流水号
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `audit_change_log` (
  `id`             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `event_time`     DATETIME(3)  NOT NULL,
  `category`       VARCHAR(24)  NOT NULL                        COMMENT '事件大类：LOGIN登录会话/TICKET工单流转/PERMISSION角色权限/GRANT库表授权/DATASOURCE数据源配置/POLICY审批策略/AUDITOR审核人配置',
  `action`         VARCHAR(32)  NOT NULL                        COMMENT '具体动作：LOGIN/LOGOUT/SUBMIT/APPROVE/REJECT/CANCEL/EXECUTE/EXEC_SUCCESS/EXEC_FAIL/REVOKE/TIER_CHANGE/...',
  `biz_type`       VARCHAR(24)  DEFAULT NULL                    COMMENT '业务对象类型：TICKET/DATASOURCE/CREDENTIAL/USER/ROLE/GRANT/POLICY/AUDITOR',
  `biz_id`         BIGINT UNSIGNED DEFAULT NULL                 COMMENT '业务主键',
  `biz_no`         VARCHAR(64)  DEFAULT NULL                    COMMENT '业务编号（工单号等）',
  `ticket_biz_type` VARCHAR(16) DEFAULT NULL                    COMMENT '工单业务类型快照（category=TICKET 时写入）：CHANGE变更/EXPORT导出审批/OPS运维报备/CALIBER口径审核',
  `seq_no`         INT          NOT NULL DEFAULT 1              COMMENT '同一业务单内的流水号（工单流转排序用）',
  `user_id`        BIGINT UNSIGNED DEFAULT NULL                 COMMENT '操作人',
  `user_name`      VARCHAR(64)  DEFAULT NULL                    COMMENT '快照',
  `dept_name`      VARCHAR(128) DEFAULT NULL                    COMMENT '快照',
  `operator_role`  VARCHAR(32)  DEFAULT NULL                    COMMENT '操作人当时的角色：USER普通用户/AUDITOR审核人/ADMIN管理员/SYSTEM系统自动',
  `ds_id`          BIGINT UNSIGNED DEFAULT NULL,
  `ds_name`        VARCHAR(128) DEFAULT NULL,
  `from_value`     VARCHAR(255) DEFAULT NULL                    COMMENT '变更前（流转日志：原状态）',
  `to_value`       VARCHAR(255) DEFAULT NULL                    COMMENT '变更后（流转日志：新状态）',
  `detail`         TEXT         DEFAULT NULL                    COMMENT '备注 / 意见',
  `extra`          JSON         DEFAULT NULL                    COMMENT '扩展明细',
  `ip`             VARCHAR(45)  DEFAULT NULL,
  `client_version` VARCHAR(32)  DEFAULT NULL,
  `source`         VARCHAR(16)  NOT NULL DEFAULT 'SERVER'       COMMENT '记录来源：SERVER服务端/CLIENT客户端/DB数据库侧采集/RECONCILED双源对账',
  `created_at`     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  KEY `idx_biz` (`biz_type`, `biz_id`, `event_time`),
  KEY `idx_biz_seq` (`biz_type`, `biz_id`, `seq_no`),
  KEY `idx_user_time` (`user_id`, `event_time`),
  KEY `idx_action_time` (`action`, `event_time`),
  KEY `idx_time` (`event_time`),
  KEY `idx_category_time` (`category`, `event_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='变更日志（保留 3 年）';

-- -----------------------------------------------------------------------------
-- 14. audit_export_log 导出日志
--     被拒绝的导出也要写一条（deny_reason 有值），否则"试了但没试成"查不到
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `audit_export_log` (
  `id`                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `event_time`        DATETIME(3)  NOT NULL,
  `user_id`           BIGINT UNSIGNED NOT NULL,
  `user_name`         VARCHAR(64)  NOT NULL                    COMMENT '快照',
  `dept_name`         VARCHAR(128) DEFAULT NULL                COMMENT '快照',
  `ds_id`             BIGINT UNSIGNED NOT NULL,
  `ds_name`           VARCHAR(128) NOT NULL                    COMMENT '快照',
  `db_type`           VARCHAR(16)  DEFAULT NULL,
  `table_name`        VARCHAR(128) NOT NULL,
  `row_count`         INT          NOT NULL DEFAULT 0          COMMENT '实际导出行数',
  `columns_json`      JSON         DEFAULT NULL                COMMENT '涉及列清单',
  `file_sha256`       CHAR(64)     DEFAULT NULL                COMMENT '文件指纹',
  `file_size`         BIGINT UNSIGNED DEFAULT NULL             COMMENT '字节数',
  `export_channel`    VARCHAR(24)  NOT NULL DEFAULT 'CLIENT'   COMMENT '导出通道：CLIENT客户端下载/SERVER服务端生成',
  `is_approved`       BOOLEAN      NOT NULL DEFAULT 0          COMMENT '是否经审批放行',
  `approve_ticket_no` VARCHAR(32)  DEFAULT NULL                COMMENT '对应导出审批工单号',
  `deny_reason`       VARCHAR(255) DEFAULT NULL                COMMENT '被拒原因',
  `source`            VARCHAR(16)  NOT NULL DEFAULT 'CLIENT'  COMMENT '记录来源：CLIENT客户端上报/SERVER服务端写入',
  `ip`                VARCHAR(45)  DEFAULT NULL,
  `client_version`    VARCHAR(32)  DEFAULT NULL,
  `created_at`        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  KEY `idx_user_time` (`user_id`, `event_time`),
  KEY `idx_ds_table_time` (`ds_id`, `table_name`, `event_time`),
  KEY `idx_time` (`event_time`),
  KEY `idx_fingerprint` (`file_sha256`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='导出日志（保留 3 年）';
