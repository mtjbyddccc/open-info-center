-- =====================================================================
-- V20 · 审计变更日志新增「工单业务类型」快照列
--
-- 需求：审计日志要能区分工单来自哪个功能模块 ——
--       SQL 工作台（CHANGE 变更工单）/ 导出审批（EXPORT）/ 运维审计（OPS 运维操作报备）/
--       口径台账（CALIBER 口径审核）。
-- 现状：audit_change_log.category='TICKET' 的流转记录只有 biz_type='TICKET'（被操作对象类型）
--       + biz_id（ticket.id），无法区分工单自身的业务类型。
-- 方案：新增 ticket_biz_type 列，写入时快照 ticket.biz_type（CHANGE/EXPORT/OPS/CALIBER），
--       审计检索接口透出 + 支持按它筛选。
-- 存量数据：V16 之前没有 OPS/CALIBER，早期记录均为 CHANGE/EXPORT，不可靠地回填（取 NULL），
--       历史工单可在检索时经 biz_no 关联 ticket 表还原。
-- =====================================================================

SET NAMES utf8mb4;

ALTER TABLE `audit_change_log`
  ADD COLUMN `ticket_biz_type` VARCHAR(16) NULL
    COMMENT '工单业务类型快照（category=TICKET 时写入）：CHANGE变更/EXPORT导出审批/OPS运维报备/CALIBER口径审核'
    AFTER `biz_no`;
