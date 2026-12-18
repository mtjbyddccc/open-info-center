-- =====================================================================
-- V25 · 指标台账（Metric Registry）四层存储 + OM 同步留痕
--
-- 需求来源：指标台账升级——「指标 + version + tag」体系，支持版本回滚与级联跟随。
-- 详见 doc/指标台账设计文档.md v1.2（2026-12-17 评审通过）与
-- server/api/07-metric-registry.md §1/§7。
--
-- 四层模型：
--   metric_master       指标身份（1 行/指标；metric_name/metric_type 创建后不可改）
--   metric_variant      变体 = 指标 + tag（1 行/tag）；omMetricName / OM 同步状态 / current_version_id 指针
--   metric_version      版本（变体内 v1→v2…，口径快照，published 只读）
--   metric_dependency   依赖钉扎（派生/衍生专用，钉上游原子具体版本 id）
--   metric_om_sync_log  OM 同步留痕（第 4 期启用，建表随第 1 期出）
--
-- 实施约定（契约 §0 / 设计文档 §2.3）：
--   「发布时必填」的字段在表上全部建 NULL（草稿允许半成品），
--   「发布态必须非空」由服务端发布校验执行（42201 一次性报全）。
--   外键策略：与现有库一致只建逻辑外键，不建 FOREIGN KEY（设计文档 §2.6）。
--   metric_version.domain 为实施新增快照列：域升版字段（2026-12-17 评审）落版本快照，
--   发布时回写 metric_master.domain（不触发下游级联）。
-- =====================================================================

SET NAMES utf8mb4;

-- -----------------------------------------------------------------------------
-- 1. metric_master 指标主表（身份层）
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `metric_master` (
  `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `metric_name`     VARCHAR(200)    NOT NULL                COMMENT '指标名称，全局唯一，创建后不可改（改名=新建）',
  `business_abbr`   VARCHAR(100)             NULL           COMMENT '业务缩写，如 day_sales_amt（选填）',
  `metric_type`     VARCHAR(16)     NOT NULL                COMMENT 'atomic 原子 / derived 派生 / derivative 衍生，创建后不可改',
  `owner`           VARCHAR(64)     NOT NULL                COMMENT '责任人（必填，非版本触发）',
  `domain`          VARCHAR(64)     NOT NULL                COMMENT '域，如销售域（必填；升版字段：改域=走草稿→发布链路，不级联）',
  `scene`           VARCHAR(255)    NOT NULL                COMMENT '适用场景（必填，非版本触发）',
  `analysis_dims`   VARCHAR(512)             NULL           COMMENT '分析维度（选填）',
  `created_by`      BIGINT UNSIGNED NOT NULL                COMMENT '创建人 → sys_user.id',
  `created_at`      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `updated_by`      BIGINT UNSIGNED          NULL           COMMENT '最近更新人 → sys_user.id',
  `updated_at`      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  `deleted`         TINYINT         NOT NULL DEFAULT 0      COMMENT '软删标记（0 在用 / 1 已删），删除变体全部时置 1',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_metric_name` (`metric_name`),
  KEY `idx_owner` (`owner`),
  KEY `idx_domain` (`domain`),
  KEY `idx_type_status` (`metric_type`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '指标主表（身份层：跨版本/跨变体不变；metric_name/metric_type 创建后不可改）';

-- -----------------------------------------------------------------------------
-- 2. metric_variant 指标变体表（指标 + tag）
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `metric_variant` (
  `id`                 BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
  `metric_id`          BIGINT UNSIGNED NOT NULL COMMENT '→ metric_master.id（逻辑外键）',
  `tag`                VARCHAR(128)    NOT NULL DEFAULT 'default' COMMENT '变体标签，同一指标不同 tag=不同口径变体；创建后不可改',
  `om_metric_name`     VARCHAR(64)     NOT NULL COMMENT '指标英文名，变体级必填；推 OM 的幂等键，字母开头仅字母/数字/下划线',
  `status`             VARCHAR(20)     NOT NULL DEFAULT 'draft' COMMENT 'draft 草稿 / published 已发布（变体级生命周期）',
  `current_version_id` BIGINT          NULL     COMMENT '当前生效版本指针；active = 指针指向的 published 版本',
  -- OM 同步状态（沿用 gov_metric.synced_to_om 语义）
  `om_metric_id`       VARCHAR(64)     NULL     COMMENT 'OM Metric 实体 UUID（推送成功后回写）',
  `om_metric_fqn`      VARCHAR(200)    NULL     COMMENT 'OM 实体 FQN（= om_metric_name，V23 起不拼域前缀）',
  `synced_to_om`       TINYINT         NOT NULL DEFAULT 0 COMMENT '0 未同步 / 2 上传中 / 1 已同步 / 3 失败',
  `synced_at`          DATETIME(3)     NULL     COMMENT '最近一次同步成功时间',
  `last_error`         VARCHAR(500)    NULL     COMMENT '最近一次同步失败信息',
  `created_by`         BIGINT UNSIGNED NOT NULL,
  `created_at`         DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `updated_at`         DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  UNIQUE KEY `uk_metric_tag` (`metric_id`, `tag`),
  KEY `idx_metric` (`metric_id`),
  KEY `idx_om_name` (`om_metric_name`),
  KEY `idx_sync` (`synced_to_om`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '指标变体表（指标+tag；omMetricName/OM 同步状态落本层）';

-- -----------------------------------------------------------------------------
-- 3. metric_version 指标版本表（口径快照）
--     DDL 全部建 NULL（草稿允许半成品），「发布态必须非空」由服务端发布校验执行（§11）
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `metric_version` (
  `id`                BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
  `variant_id`        BIGINT          NOT NULL COMMENT '→ metric_variant.id',
  `version`           INT             NOT NULL COMMENT '版本号，变体内从 1 递增，只增不减',
  `status`            VARCHAR(20)     NOT NULL DEFAULT 'draft' COMMENT 'draft（可编辑）/ published（只读）',
  -- ======== 口径快照区（版本触发字段，随版本固化；发布必填由服务端校验）========
  `expression`        VARCHAR(2048)   NULL COMMENT '计算公式【发布必填】，推 OM metricExpression.code',
  `filter_condition`  VARCHAR(1024)   NULL COMMENT '过滤条件（选填，升版字段）',
  `anti_caliber`      VARCHAR(1024)   NULL COMMENT '不适用场景（原「反面口径」，选填，升版）',
  `domain`            VARCHAR(64)     NULL COMMENT '域快照【升版字段，实施新增列】：草稿改域落本列，发布时回写 metric_master.domain（不触发下游级联）',
  `source_table`      VARCHAR(255)    NULL COMMENT '来源表说明——已移出快照区读当前值（2026-12-17 评审），此列为迁移期冗余，新链路不随版本固化',
  `ds_id`             BIGINT UNSIGNED NULL COMMENT '来源数据源【选填 Q6】→ ds_datasource.id，有「不指定」选项；保留作二期穿透/血缘挂点',
  `storage_location`  VARCHAR(128)    NULL COMMENT '存储位置【发布必填（原子）】',
  `db_name`           VARCHAR(128)    NULL COMMENT '来源库名（选填）',
  `table_name`        VARCHAR(128)    NULL COMMENT '来源表名【发布必填（原子）】，自动转小写',
  `agg_type`          VARCHAR(32)     NULL COMMENT '聚合类型【发布必填】自主填写（2026-12-17：不再强制 OM 枚举；推 OM 时枚举外值进 description）',
  `update_cycle`      VARCHAR(32)     NULL COMMENT '更新周期【发布必填】OM granularity 8 种之一',
  `unit`              VARCHAR(32)     NULL COMMENT '计量单位【发布必填】自主填写',
  `custom_unit`       VARCHAR(64)     NULL COMMENT '自定义单位：unit=Other 时必填（校验层保证）',
  `dep_fields`        VARCHAR(1024)   NULL COMMENT '依赖字段【原子发布必填】，派生/衍生恒 NULL（依赖走 metric_dependency）',
  `biz_desc`          VARCHAR(512)    NULL COMMENT '业务描述（选填）——移出快照区读当前值',
  `metric_desc`       VARCHAR(1024)   NULL COMMENT '指标描述（选填）——移出快照区读当前值',
  `change_log`        VARCHAR(512)    NULL COMMENT '本版本变更说明（发布时必填）',
  -- ======== OM 推送留痕 ========
  `om_synced`         TINYINT         NOT NULL DEFAULT 0 COMMENT '本版本内容是否已推 OM 成功（0 未推 / 1 已推）——历史事实，指针前移不回置',
  -- ======== 审计 ========
  `published_at`      DATETIME(3)     NULL COMMENT '发布时间',
  `published_by`      BIGINT UNSIGNED NULL COMMENT '发布人 → sys_user.id',
  `cascade_type`      VARCHAR(20)     NULL COMMENT '发布来源：manual 人工 / follow 级联跟随 / rollback-cascade 级联回滚自动生成',
  `created_by`        BIGINT UNSIGNED NOT NULL,
  `created_at`        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  UNIQUE KEY `uk_variant_version` (`variant_id`, `version`),
  KEY `idx_variant_status` (`variant_id`, `status`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '指标版本表（口径快照；快照区字段变更=升版）';

-- -----------------------------------------------------------------------------
-- 4. metric_dependency 指标依赖表（派生/衍生专用）
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `metric_dependency` (
  `id`                BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
  `metric_version_id` BIGINT UNSIGNED NOT NULL COMMENT '所属派生/衍生版本 → metric_version.id',
  `dep_metric_id`     BIGINT UNSIGNED NOT NULL COMMENT '依赖的原子指标（→ metric_master.id）',
  `dep_version_id`    BIGINT UNSIGNED NOT NULL COMMENT '钉扎的原子版本 id，恒等于发布时刻该原子的 active',
  `created_at`        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  UNIQUE KEY `uk_dep` (`metric_version_id`, `dep_metric_id`),
  KEY `idx_dep_version` (`dep_version_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '指标依赖表（派生/衍生专用）';

-- -----------------------------------------------------------------------------
-- 5. metric_om_sync_log OM 同步留痕（第 4 期启用，建表随第 1 期出）
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `metric_om_sync_log` (
  `id`                BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
  `variant_id`        BIGINT UNSIGNED NOT NULL COMMENT '→ metric_variant.id',
  `op`                VARCHAR(20)     NOT NULL COMMENT '操作：push 推送 / delete 删除 / reconcile 对账补偿',
  `target_version_id` BIGINT UNSIGNED NULL     COMMENT '推送的目标版本 id（delete 时 NULL）',
  `om_metric_name`    VARCHAR(64)     NOT NULL COMMENT '本次操作的 omMetricName（幂等键）',
  `request_body`      TEXT            NULL     COMMENT '推送请求体（删除时 NULL）',
  `response_body`     VARCHAR(2000)   NULL     COMMENT 'OM 响应摘要',
  `status`            VARCHAR(16)     NOT NULL COMMENT 'success / failed',
  `retry_count`       INT             NOT NULL DEFAULT 0 COMMENT '重试次数',
  `last_error`        VARCHAR(500)    NULL,
  `created_at`        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  KEY `idx_variant_time` (`variant_id`, `created_at`),
  KEY `idx_status` (`status`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'OM 同步留痕（设计文档 §5.3）：失败重试扫描 + 对账依据';
