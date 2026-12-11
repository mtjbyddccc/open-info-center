# 08 · Excel 导入建表（V24）手测清单

> 契约见 `server/api/07-excel-import.md`；迁移 V24__excel_import.sql；权限复用 `submit` / `approve`。

## 前置

- [ ] Flyway V24 迁移成功（ticket.import_payload 列 + ticket_import_file + ticket_import_progress）
- [ ] 目标数据源已配置 RW_EXEC 变更账号（ACTIVE）与 RO_READONLY 账号
- [ ] 当前用户对目标库有 `can_submit=1` 授权

## 上传 / 解析

- [ ] 正常 xlsx：返回 sheet 清单、列推断（表头/类型/nullable）、前 20 行预览、CREATE TABLE DDL、默认表名
- [ ] 超 20MB 拒绝（42201）；.xls 拒绝；.exe 改名 .xlsx 拒绝（魔数校验）；损坏文件友好报错
- [ ] 200 列 / 50 万行边界：超限拒绝并提示
- [ ] 中文表头、重名表头、空表头、特殊字符表头（`订单#ID`、`order`、`desc`）→ sanitize 正确且 DDL 可执行
- [ ] 同名目标表已存在 → 返回冲突 + 建议名；MySQL / SQL Server 各测一次
- [ ] 无 can_submit 用户上传 → 40302

## 提单 / 审批

- [ ] 提单后 ticket.biz_type=IMPORT、ticket_sql 有 1 行 CREATE TABLE 全文、import_payload 完整
- [ ] 同一 importId 二次提单被拒（一文件一单）；他人使用我的 importId 被拒（40301）
- [ ] 审批规则跟随目标库：L1+NORMAL 免审直接 APPROVED；L3 矩阵生效（会签人数 / Owner）
- [ ] 审批驳回 → REJECTED 终态；提交人取消 → CANCELED
- [ ] 工单列表 bizType 筛选 IMPORT 正常；详情 importPayload 下发

## 执行 / 进度

- [ ] 点执行 → 接口立即返回 EXECUTING；轮询 import-progress 的 importedRows 递增到 totalRows → SUCCESS
- [ ] 构造中途脏数据（超长 / 类型错）→ 批次失败 → 建出的表被 DROP → FAILED，错误信息含断点行数
- [ ] 失败重试：重建重插 → SUCCESS
- [ ] 目标库不可达 / RW_EXEC 未配置 → CRED_MISSING / CONNECT_FAILED 语义与工单执行一致
- [ ] 执行中重启服务 → TicketRecoveryRunner 收尾工单 FAILED、进度行 INTERRUPTED
- [ ] 同一用户并发第二个导入 → 42901
- [ ] 成功后临时文件即时删除；失败保留，终态 24h 后被清理

## DDL 正确性（双库实测）

- [ ] MySQL：utf8mb4 中文不乱码、id 自增、created_at 默认值生效
- [ ] SQL Server：NVARCHAR 中文、IDENTITY、DATETIME2
- [ ] DECIMAL 精度按样本极值生成且写入不截断

## 审计

- [ ] audit_change_log 可按 ticketBizType=IMPORT 筛出 SUBMIT / EXECUTE / EXEC_SUCCESS / EXEC_FAIL 全链
- [ ] 审计 detail 无文件磁盘路径明文
