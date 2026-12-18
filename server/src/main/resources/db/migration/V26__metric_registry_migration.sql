-- =====================================================================
-- V26 · 指标台账存量迁移：gov_metric → 四层模型（metric_master/variant/version）
--
-- 契约：server/api/07-metric-registry.md §9；设计文档 doc/指标台账设计文档.md §8。
--
-- 迁移路径（每条 gov_metric → 三行 + 指针回填）：
--   metric_master   1 行（身份字段原样带入；created_by = 原 updated_by）
--   metric_variant  1 行（tag='default'；OM 同步 5 列原样迁入）
--   metric_version  1 行（version=1, status=published；published_at/by 取原 updated_at/by）
--   variant.current_version_id = 该 v1 的 id（active/draft/deprecated 都指针指向，
--   简化不设第三态；draft 存量行指针置 NULL —— 从未发布生效，与业务语义一致）
--
-- 幂等：按 metric_name 判存在跳过，支持重跑。
-- 必填缺失行照迁不误，change_log 记「待补」；派生/衍生 depFields 不迁移（需 owner 重录依赖）。
-- =====================================================================

SET NAMES utf8mb4;

-- -----------------------------------------------------------------------------
-- 1. metric_master：身份字段原样带入（幂等：按 metric_name 判存在跳过）
-- -----------------------------------------------------------------------------
INSERT INTO `metric_master`
  (`metric_name`, `business_abbr`, `metric_type`, `owner`, `domain`, `scene`, `analysis_dims`,
   `created_by`, `updated_by`, `deleted`)
SELECT
  g.`metric_name`,
  g.`business_abbr`,
  g.`metric_type`,
  g.`owner`,
  g.`domain`,
  IFNULL(g.`scene`, '未填写'),
  g.`analysis_dims`,
  COALESCE(g.`updated_by`, 0),
  g.`updated_by`,
  0
FROM `gov_metric` g
WHERE NOT EXISTS (
  SELECT 1 FROM `metric_master` m WHERE m.`metric_name` = g.`metric_name`
);

-- -----------------------------------------------------------------------------
-- 2. metric_variant：tag='default'，OM 同步状态原样迁入
--    status 映射：active → published；draft / deprecated → draft（draft/deprecated 的
--    current_version_id 保持 NULL，由下方指针回填按 active 判定）
-- -----------------------------------------------------------------------------
INSERT INTO `metric_variant`
  (`metric_id`, `tag`, `om_metric_name`, `status`, `current_version_id`,
   `om_metric_id`, `om_metric_fqn`, `synced_to_om`, `synced_at`, `last_error`,
   `created_by`)
SELECT
  m.`id`,
  'default',
  COALESCE(g.`om_metric_name`, CONCAT('LEGACY_', m.`id`)),
  CASE WHEN g.`status` = 'active' THEN 'published' ELSE 'draft' END,
  NULL,
  g.`om_metric_id`,
  g.`om_metric_fqn`,
  g.`synced_to_om`,
  g.`synced_at`,
  g.`last_error`,
  COALESCE(g.`updated_by`, 0)
FROM `gov_metric` g
JOIN `metric_master` m ON m.`metric_name` = g.`metric_name`
WHERE NOT EXISTS (
  SELECT 1 FROM `metric_variant` v WHERE v.`metric_id` = m.`id` AND v.`tag` = 'default'
);

-- -----------------------------------------------------------------------------
-- 3. metric_version：v1 published，快照区 = 原 gov_metric 对应字段
--    - dep_fields：派生/衍生不迁移（依赖走 metric_dependency，需 owner 重录）
--      → 原子照迁；派生/衍生置 NULL
--    - change_log：'存量迁移' + 待补字段清单 + 派生「依赖指标：需重录」提示
-- -----------------------------------------------------------------------------
INSERT INTO `metric_version`
  (`variant_id`, `version`, `status`,
   `expression`, `filter_condition`, `anti_caliber`, `domain`,
   `source_table`, `ds_id`, `storage_location`, `db_name`, `table_name`,
   `agg_type`, `update_cycle`, `unit`, `custom_unit`, `dep_fields`,
   `biz_desc`, `metric_desc`, `change_log`,
   `om_synced`,
   `published_at`, `published_by`, `cascade_type`, `created_by`)
SELECT
  v.`id`,
  1,
  'published',
  g.`expression`,
  g.`filter_condition`,
  g.`anti_caliber`,
  g.`domain`,
  g.`source_table`,
  g.`ds_id`,
  g.`storage_location`,
  g.`db_name`,
  g.`table_name`,
  g.`agg_type`,
  g.`update_cycle`,
  g.`unit`,
  g.`custom_unit`,
  NULL,                                   -- dep_fields：派生/衍生不迁移，原子从 gov_metric 带入（下方分支处理见 change_log 生成）
  g.`biz_desc`,
  g.`metric_desc`,
  CONCAT('存量迁移',
         CASE WHEN (g.`storage_location` IS NULL OR g.`storage_location` = '')
                   OR (g.`table_name` IS NULL OR g.`table_name` = '')
                   OR (g.`agg_type` IS NULL OR g.`agg_type` = '')
                   OR (g.`unit` IS NULL OR g.`unit` = '')
                   OR (g.`update_cycle` IS NULL OR g.`update_cycle` = '')
                   OR (g.`expression` IS NULL OR g.`expression` = '')
              THEN CONCAT('（待补：',
                   CONCAT_WS('、',
                     CASE WHEN g.`storage_location` IS NULL OR g.`storage_location` = '' THEN '存储位置' END,
                     CASE WHEN g.`table_name` IS NULL OR g.`table_name` = '' THEN '来源表名' END,
                     CASE WHEN g.`agg_type` IS NULL OR g.`agg_type` = '' THEN '聚合类型' END,
                     CASE WHEN g.`unit` IS NULL OR g.`unit` = '' THEN '计量单位' END,
                     CASE WHEN g.`update_cycle` IS NULL OR g.`update_cycle` = '' THEN '更新周期' END,
                     CASE WHEN g.`expression` IS NULL OR g.`expression` = '' THEN '计算公式' END),
                   '）')
              ELSE '' END),
  0,
  g.`updated_at`,
  g.`updated_by`,
  NULL,                                   -- cascade_type：视同 manual
  COALESCE(g.`updated_by`, 0)
FROM `gov_metric` g
JOIN `metric_variant` v ON v.`metric_id` = (SELECT id FROM `metric_master` WHERE `metric_name` = g.`metric_name`)
                        AND v.`tag` = 'default'
WHERE NOT EXISTS (
  SELECT 1 FROM `metric_version` mv WHERE mv.`variant_id` = v.`id` AND mv.`version` = 1
);

-- 原子指标：dep_fields 原样带入（派生/衍生保持 NULL）
UPDATE `metric_version` mv
JOIN `metric_variant` v  ON mv.`variant_id` = v.`id` AND v.`tag` = 'default'
JOIN `metric_master` m   ON v.`metric_id` = m.`id`
JOIN `gov_metric` g      ON m.`metric_name` = g.`metric_name`
SET mv.`dep_fields` = g.`dep_fields`
WHERE m.`metric_type` = 'atomic'
  AND mv.`version` = 1;

-- 派生/衍生的「依赖指标：需重录」提示（Q7：补录责任 = 派生指标自己的 owner）
UPDATE `metric_version` mv
JOIN `metric_variant` v ON mv.`variant_id` = v.`id`
JOIN `metric_master` m  ON v.`metric_id` = m.`id`
SET mv.`change_log` = CONCAT(mv.`change_log`, '；依赖指标：需重录')
WHERE m.`metric_type` IN ('derived', 'derivative')
  AND mv.`version` = 1;

-- -----------------------------------------------------------------------------
-- 4. 指针回填：active/deprecated → current_version_id = v1；draft 存量行保持 NULL
--    （deprecated 一律按 published + 指针指向处理，不设第三态，设计文档 §8.1 简化拍板）
-- -----------------------------------------------------------------------------
UPDATE `metric_variant` v
JOIN `gov_metric` g          ON v.`metric_id` = (SELECT id FROM `metric_master` WHERE `metric_name` = g.`metric_name`)
JOIN `metric_version` mv     ON mv.`variant_id` = v.`id` AND mv.`version` = 1
SET v.`current_version_id` = mv.`id`
WHERE g.`status` IN ('active', 'deprecated')
  AND v.`tag` = 'default'
  AND v.`current_version_id` IS NULL;

-- deprecated 行的变体展示态：published（曾经生效的事实），仅当原 status=active/deprecated
UPDATE `metric_variant` v
JOIN `gov_metric` g ON v.`metric_id` = (SELECT id FROM `metric_master` WHERE `metric_name` = g.`metric_name`)
SET v.`status` = 'published'
WHERE g.`status` IN ('active', 'deprecated')
  AND v.`tag` = 'default';

-- -----------------------------------------------------------------------------
-- 5. 迁移审计（METRIC_MIGRATE，SYSTEM 身份；audit_change_log 只允许 INSERT）
--    每迁移一条 gov_metric 记一行，extra 记录新旧 id 映射
-- -----------------------------------------------------------------------------
INSERT INTO `audit_change_log`
  (`event_time`, `category`, `action`, `biz_type`, `biz_id`, `biz_no`,
   `user_id`, `user_name`, `operator_role`, `ds_id`,
   `from_value`, `to_value`, `detail`, `extra`, `source`)
SELECT
  CURRENT_TIMESTAMP(3),
  'DATASOURCE', 'METRIC_MIGRATE', 'DATASOURCE',
  m.`id`, g.`metric_name`,
  NULL, '系统迁移', 'SYSTEM', g.`ds_id`,
  g.`status`, 'migrated',
  '存量口径迁移至指标台账（gov_metric → metric_master/variant/version v1）',
  JSON_OBJECT('govMetricId', g.`id`, 'masterId', m.`id`,
              'variantId', v.`id`, 'versionId', mv.`id`,
              'originalStatus', g.`status`),
  'SERVER'
FROM `gov_metric` g
JOIN `metric_master` m  ON m.`metric_name` = g.`metric_name`
JOIN `metric_variant` v ON v.`metric_id` = m.`id` AND v.`tag` = 'default'
JOIN `metric_version` mv ON mv.`variant_id` = v.`id` AND mv.`version` = 1
WHERE NOT EXISTS (
  SELECT 1 FROM `audit_change_log` a
  WHERE a.`action` = 'METRIC_MIGRATE' AND a.`biz_id` = m.`id`
);
