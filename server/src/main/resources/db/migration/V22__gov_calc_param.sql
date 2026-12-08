-- =====================================================================
-- V22 · 计算参数台账（口径台账第二个模块，与指标口径 gov_metric 相互独立）
--
-- 需求：口径台账拆分为「指标口径台账」（gov_metric，V15）与「计算参数台账」
--       （本表 gov_calc_param）。两个模块现阶段不串联：各自维护、各自审核、
--       各自留痕，不做 metric_id 从属、不做级联删除。
--
-- 字段分组与 gov_metric 同构（定位/归属/存储/定义），差异：
--   1. 无 OM 同步组字段——计算参数不是 OM Metric 实体，不推 OpenMetadata；
--   2. title（标题）置定位组首位——一句话概括本条记录（如 修改系数/修改公式/简述）。
--
-- 复用机制（与指标口径完全同构）：
--   写操作交叉审核 → 建 biz_type='CALC_PARAM' 工单（TicketBizType V22 扩枚举），
--   审核人复用平台级口径审核池（ds_id=0, kind=CALIBER），
--   会签全通过后自动落库 + 留审计（审计页可查变更前→变更后）。
-- =====================================================================

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS `gov_calc_param` (
  `id`               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',

  -- ── 定位 ──
  `title`            VARCHAR(200)  NOT NULL              COMMENT '标题（一句话概括，如 修改系数/修改公式/简述）',
  `param_name`       VARCHAR(200)  NOT NULL              COMMENT '参数名（UK）',
  `biz_scene`        VARCHAR(200)           NULL         COMMENT '核心业务场景（如 订单下载）',
  `biz_desc`         TEXT                   NULL         COMMENT '业务描述（整体公式场景描述）',

  -- ── 归属 ──
  `requester`        VARCHAR(200)           NULL         COMMENT '需求方（部门或个人）',
  `owner`            VARCHAR(64)            NULL         COMMENT '责任人（姓名/工号，邮件源头）',
  `executor`         VARCHAR(64)            NULL         COMMENT '执行人（姓名/工号，公式修改人）',

  -- ── 存储 ──
  `ds_id`            BIGINT UNSIGNED        NULL         COMMENT '→ ds_datasource.id（数据源，可空=未纳管）',
  `storage_location` VARCHAR(100)           NULL         COMMENT '存储位置（如 192.168.3.91）',
  `db_name`          VARCHAR(128)           NULL         COMMENT '库名（如 dwd）',
  `table_name`       VARCHAR(128)           NULL         COMMENT '表名（小写，如 dwd_ord_ordinfo_r）',

  -- ── 定义 ──
  `param_field`      VARCHAR(200)           NULL         COMMENT '参数字段（修改参数的字段）',
  `formula`          TEXT                   NULL         COMMENT '公式（计算公式）',

  -- ── 留痕 ──
  `updated_by`       BIGINT UNSIGNED        NULL         COMMENT '最近更新人',
  `created_at`       DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `updated_at`       DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),

  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_param_name` (`param_name`),
  KEY `idx_owner` (`owner`),
  KEY `idx_db_table` (`db_name`, `table_name`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '计算参数台账（口径台账模块之二；与指标口径 gov_metric 相互独立，不推 OM）';
