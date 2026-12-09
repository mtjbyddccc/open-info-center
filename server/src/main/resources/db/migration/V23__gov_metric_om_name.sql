-- =====================================================================
-- V23 · 指标口径台账新增「指标英文名」（om_metric_name）
--
-- 背景：OM 推送真环境联调（2026-12-09）发现 OpenMetadata 1.13.3 对实体
--       name 有字符集白名单（字母/数字/下划线等），中文 metric_name 直接
--       推送被拒（400 Invalid request format）——与参考项目 om_metrics
--       全用英文短码（fds.outstanding_balance / center.BigLocationCount）的原因一致。
--
-- 方案：定位组新增 om_metric_name（指标英文名，UK）——
--   - 推 OM 时 name = om_metric_name（displayName 仍 = 中文 metric_name）；
--   - 回写 om_metric_fqn = om_metric_name，与 OM 实际 FQN 一致；
--   - 英文名为空的指标推送失败（last_error 提示补填），补填后重推即可。
-- =====================================================================

SET NAMES utf8mb4;

ALTER TABLE `gov_metric`
  ADD COLUMN `om_metric_name` VARCHAR(200) NULL
    COMMENT '指标英文名（同步到 OM Metric.name；OM 实体名仅允许字母/数字/下划线等，中文名进 displayName）'
    AFTER `metric_name`;

-- 唯一约束：OM 上 name 即 FQN，全局唯一；NULL（未填英文名）不参与唯一性
ALTER TABLE `gov_metric`
  ADD UNIQUE KEY `uk_om_metric_name` (`om_metric_name`);
