-- =====================================================================
-- V21 · 变更工单草稿功能
--
-- 需求：未提交审核的工单可保存为草稿，之后回来继续编辑，提交时才走
--       判定链路 + 审核人校验（DRAFT→PENDING）。
-- 现状：DRAFT 只是提交动作的瞬时态（insert 后立即 markSubmitted 转走）。
-- 方案：ticket 新增 draft_payload 列，草稿态保存 SQL 原文与多语句参数
--       （{sql, multiStatement, delimiter}）。草稿不写 ticket_sql /
--       ticket_approver / 判定快照 —— 判定在提交草稿时才跑，避免
--       「SQL 写一半」的草稿无法保存，也维持「服务端重做解析」红线。
--       提交成功后 draft_payload 保留作溯源（前端仅草稿态回显）。
-- =====================================================================

SET NAMES utf8mb4;

ALTER TABLE `ticket`
  ADD COLUMN `draft_payload` JSON NULL
    COMMENT '草稿原始内容（仅 DRAFT 态使用）：{sql,multiStatement,delimiter}；提交时才跑判定，提交后保留作溯源'
    AFTER `ops_payload`;
