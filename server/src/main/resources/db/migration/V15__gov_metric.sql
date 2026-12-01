-- =====================================================================
-- V15 · 口径审计（gov_metric 指标口径台账 + OM 异步同步）
--
-- 需求来源：开发文档db.md §11 口径审计。
-- 详见 doc/db_design/08-运维审计与口径审计域.md §2。
--
-- 定位：gov_metric 是指标口径的**单一可信源（SSOT）**，
-- open-info-center 负责台账的增删改与审计留痕，并异步推送 OpenMetadata Metric
-- （Java RestClient 直推 OM REST API，字段映射对齐 om_metrics/fds/pusher.py）。
--
-- 与 OM 侧 om_lineage.om_metric 的关系：
--   字段严格对齐（metric_type/agg_type/unit/update_cycle 字面值 = OM entity），
--   本表是权威源；om_metric 表退化为 OM 同步的中间状态。
--
-- synced_to_om 状态机（沿用 om_metrics 包既有语义）：
--   0=未同步  2=上传中  1=已同步  3=同步失败（可手动重推）
-- =====================================================================

SET NAMES utf8mb4;

-- -----------------------------------------------------------------------------
-- 1. gov_metric 指标口径台账
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `gov_metric` (
  `id`                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',

  -- ── 定位 ──
  `metric_name`       VARCHAR(200)    NOT NULL                COMMENT '指标名称（UK；同步到 OM Metric.name）',
  `business_abbr`     VARCHAR(100)             NULL           COMMENT '业务缩写（派生/衍生 = 维度缩写_原子指标）',
  `metric_desc`       TEXT                     NULL           COMMENT '指标描述（同步到 OM description，含口径说明）',

  -- ── 存储（来源库表；ds_id 可空 = 未纳管台账）──
  `ds_id`             BIGINT UNSIGNED          NULL           COMMENT '→ ds_datasource.id（来源库，未纳管时 NULL）',
  `db_name`           VARCHAR(128)             NULL           COMMENT '来源库名',
  `table_name`        VARCHAR(128)             NULL           COMMENT '来源表名（小写）',
  `storage_location`  VARCHAR(100)             NULL           COMMENT '存储位置（如 192.168.3.91）',

  -- ── 分类（枚举字面值与 OM entity 严格一致）──
  `metric_type`       VARCHAR(16)     NOT NULL                COMMENT '指标类型：atomic 原子 / derived 派生 / derivative 衍生',
  `agg_type`          VARCHAR(32)              NULL           COMMENT '聚合类型：Average/Count/Max/Median/Min/Mode/Other/Percentage/Ratio/StandardDeviation/Variance/Sum（OM MetricType）',
  `unit`              VARCHAR(32)              NULL           COMMENT '计量单位：Count/Dollars/Events/Percentage/Requests/Size/Timestamp/Transactions/None/Other（OM unitOfMeasurement）',
  `custom_unit`       VARCHAR(32)              NULL           COMMENT '自定义单位：unit=Other 时必填（如 标识/编号，OM customUnitOfMeasurement）',
  `update_cycle`      VARCHAR(16)              NULL           COMMENT '更新周期：Day/Second/Minute/Hour/Week/Month/Quarter/Year（OM granularity）',
  `status`            VARCHAR(16)     NOT NULL DEFAULT 'draft' COMMENT '指标状态：active / draft / deprecated（同步到 OM 的 enabled 与生命周期）',

  -- ── 归属 ──
  `owner`             VARCHAR(64)              NULL           COMMENT '责任人（工号/姓名）',
  `domain`            VARCHAR(64)              NULL           COMMENT '域（纯文本，如 inv/ord；本期不映射 OM Domain FQN）',
  `scene`             VARCHAR(255)             NULL           COMMENT '适用场景',
  `analysis_dims`     VARCHAR(255)             NULL           COMMENT '分析维度',

  -- ── 口径定义 ──
  `expression`        TEXT                     NULL           COMMENT '计算公式（同步到 OM metricExpression.code，language=SQL）',
  `filter_condition`  VARCHAR(500)             NULL           COMMENT '过滤条件',
  `source_table`      VARCHAR(200)             NULL           COMMENT '指标来源表',
  `dep_fields`        VARCHAR(500)             NULL           COMMENT '依赖字段（逗号分隔）',
  `anti_caliber`      VARCHAR(500)             NULL           COMMENT '反面口径（错误用法说明）',

  -- ── OM 同步状态 ──
  `om_metric_fqn`     VARCHAR(200)             NULL           COMMENT 'OM Metric FQN（domain.metric_name）',
  `om_metric_id`      VARCHAR(64)              NULL           COMMENT 'OM Metric 实体 UUID（推送成功后回填）',
  `synced_to_om`      TINYINT         NOT NULL DEFAULT 0       COMMENT '0=未同步 2=上传中 1=已同步 3=同步失败（可手动重推）',
  `synced_at`         DATETIME(3)              NULL           COMMENT '最近一次同步成功时间',
  `last_error`        VARCHAR(500)             NULL           COMMENT '最近一次同步失败的错误信息',

  -- ── 留痕 ──
  `updated_by`        BIGINT UNSIGNED          NULL           COMMENT '最近更新人',
  `created_at`        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `updated_at`        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),

  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_metric_name` (`metric_name`),
  KEY `idx_domain` (`domain`),
  KEY `idx_owner` (`owner`),
  KEY `idx_status` (`status`),
  KEY `idx_sync` (`synced_to_om`),
  KEY `idx_db_table` (`db_name`, `table_name`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '指标口径台账（单一可信源；异步同步 OpenMetadata Metric）';
