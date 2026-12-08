# 04 · 审计域接口契约

> **版本** V1.1 ｜ **日期** 2026-11-13
> **覆盖**：审计检索 3 + 批量补报 1 = **4 个接口**（导出事件上报与 [03 §3.2](03-query-export.md#32-记录导出事件) 同接口，不重复计）。
> **表**：`audit_query_log`（6 个月）/ `audit_change_log`（3 年）/ `audit_export_log`（3 年），DDL 见 `db/migration/V5__audit_domain.sql`。
> **红线**：三张表 **append-only**——只有查询与上报接口，无 UPDATE / DELETE。
> **实现状态（2026-11-13，`AuditController`）**：✅ 三个检索接口（§2.1/§2.2/§2.3）已实现，扩展过滤参数齐全；⏳ §4 批量补报未实现（批量上报入口缺位）。
> **实现差异**：① 检索响应为服务端组装的 Map（字段与契约一致，含 `id` 首列）；② `export-logs` 的 `columns` 以 `columnsJson` 原文返回（契约 `columns` 为解析后数组，消费端自行解析）；③ `export-logs` 暂未暴露 `fileSha256` 精确过滤参数（`idx_fingerprint` 索引已建，二阶段补）。

---

## 目录

- [1. 通用约定](#1-通用约定)
- [2. 审计检索](#2-审计检索)
- [3. 客户端导出事件上报](#3-客户端导出事件上报)
- [4. 查询日志批量补报](#4-查询日志批量补报)
- [5. FR 对照](#5-fr-对照)

---

## 1. 通用约定

### 权限点

| 接口 | 权限点 |
|---|---|
| 审计检索（三表） | `audit` |
| 查询日志上报 | `wb` |
| 导出事件上报 | `export` |

### 检索公共参数（三表一致）

| 参数 | 类型 | 说明 |
|---|---|---|
| `userId` | integer | 按操作人 |
| `dsId` | integer | 按数据源 |
| `timeFrom` / `timeTo` | string | `yyyy-MM-dd HH:mm:ss`，闭区间，按 `event_time` |
| `page` / `size` | integer | 默认 `page=1, size=20`，`size` 上限 200 |

### 响应公共字段（快照语义）

所有 `userName / deptName / dsName` 均为**事件发生时的快照**——用户改名换部门后历史不失真（[01 域 §1](../../doc/db_design/01-用户与权限域.md)）。

### 时间字段语义

| 字段 | 含义 | 用途 |
|---|---|---|
| `eventTime` | 行为**真正发生**的时间（客户端本地时钟 / 服务端动作时钟） | 「我什么时候查的」 |
| `createdAt` | 记录**入库**时间 | 「什么时候上报到服务端的」；断网补报时两者可差数小时 |

---

## 2. 审计检索

### 2.1 查询日志

#### GET `/api/v1/audit/query-logs`

权限点：`audit`。数据源：`audit_query_log`。

**扩展过滤参数**

| 参数 | 类型 | 说明 |
|---|---|---|
| `tableName` | string | 涉及主表 |
| `sqlKeyword` | string | SQL 关键词（`LIKE %kw%`，走 `idx_sql` 前缀） |
| `isSlow` / `isTimeout` | boolean | |
| `source` | string | `CLIENT` / `DB` / `RECONCILED`（Phase 2 只产生 `CLIENT`） |

**响应 `data`（PageResult\<QueryLogItem\>）**

| 字段 | 类型 | 说明 |
|---|---|---|
| `records[].id` | integer | |
| `records[].eventTime` / `createdAt` | string | |
| `records[].userId` / `userName` / `deptName` | | 快照 |
| `records[].dsId` / `dsName` / `dbType` | | |
| `records[].tableName` | string\|null | |
| `records[].sqlText` | string | 全文 |
| `records[].durationMs` / `rowCount` / `scanRows` | integer\|null | |
| `records[].isSlow` / `isTimeout` | boolean | |
| `records[].errorMsg` | string\|null | |
| `records[].source` | string | 来源可信度标记（FR-5.5） |
| `records[].clientVersion` / `ip` | string\|null | |

### 2.2 变更日志（兼工单流转日志）

#### GET `/api/v1/audit/change-logs`

权限点：`audit`。数据源：`audit_change_log`。

**扩展过滤参数**

| 参数 | 类型 | 说明 |
|---|---|---|
| `category` | string | `LOGIN` / `TICKET` / `PERMISSION` / `GRANT` / `DATASOURCE` / `POLICY` / `AUDITOR` |
| `action` | string | 如 `SUBMIT` / `APPROVE` / `REVOKE` / `TIER_CHANGE` |
| `bizType` / `bizNo` | string | 按业务对象检索（如传工单号查全生命周期） |
| `ticketBizType` | string | 工单业务类型快照（V20）：`CHANGE`（SQL 工作台）/ `EXPORT`（导出审批）/ `OPS`（运维审计）/ `CALIBER`（指标口径台账）/ `CALC_PARAM`（计算参数台账，V22），筛选某功能模块工单的全部流转记录 |
| `operatorRole` | string | `USER` / `AUDITOR` / `ADMIN` / `SYSTEM` |
| `source` | string | |

**响应 `data`（PageResult\<ChangeLogItem\>）**

| 字段 | 类型 | 说明 |
|---|---|---|
| `records[].eventTime` / `createdAt` | string | |
| `records[].category` / `action` | string | |
| `records[].bizType` / `bizId` / `bizNo` / `seqNo` | | |
| `records[].ticketBizType` | string\|null | 工单业务类型快照，仅 `category='TICKET'` 有值；V20 之前的历史记录为 NULL |
| `records[].userId` / `userName` / `deptName` | | 快照；系统动作 `userId=null` |
| `records[].operatorRole` | string | |
| `records[].dsId` / `dsName` | | |
| `records[].fromValue` / `toValue` | string\|null | 状态类事件=状态名；配置类事件=字段值 |
| `records[].detail` | string\|null | 审批意见 / 驳回原因 / 失败原因 |
| `records[].extra` | object\|null | 配置类事件的字段级前后值 |
| `records[].sqls` | array（缺失=无） | 仅 CHANGE / EXPORT 工单类日志附带：`ticket_sql` 逐条语句明细（`sqlText` / `stmtClass` / `execStatus` / `affectedRows` 等）；导出工单无 `ticket_sql` 行，字段缺失即为「无语句」 |
| `records[].payload` | object（缺失=无） | 仅 OPS / CALIBER / CALC_PARAM 工单类日志附带：`ticket.ops_payload` 解析后的申请内容 —— OPS 含 `opTitle / opDesc / opSql（操作 SQL）/ opTime / relatedTickets / ip`；CALIBER 含 `op（CREATE/UPDATE/DELETE）/ before / after（指标字段级前后快照）`；CALC_PARAM 含 `op / before / target（计算参数字段级前后快照，V22）`。与 CHANGE 工单的 `sqls` 对应，审计页可不跳工单详情直接查看内容 |
| `records[].ip` / `clientVersion` / `source` | | |

> **注意**：`REVOKE` 字面值在两个 `category` 下含义不同——`TICKET.REVOKE` = 撤销语句放行；`PERMISSION.REVOKE` / `GRANT.REVOKE` = 收回权限。检索时必须先看 `category`（[05 域 §2](../../doc/db_design/05-审计域.md)）。

### 2.3 导出日志

#### GET `/api/v1/audit/export-logs`

权限点：`audit`。数据源：`audit_export_log`。

**扩展过滤参数**：`tableName`、`fileSha256`（精确，走 `idx_fingerprint`——「同一份数据被反复导出」的追溯键）、`isApproved`、`source`。

**响应 `data`（PageResult\<ExportLogItem\>）**

| 字段 | 类型 | 说明 |
|---|---|---|
| `records[].eventTime` / `createdAt` | string | |
| `records[].userId` / `userName` / `deptName` | | 快照 |
| `records[].dsId` / `dsName` / `dbType` | | |
| `records[].tableName` | string | |
| `records[].rowCount` | integer | |
| `records[].columns` | string[]\|null | `columns_json` 解析后 |
| `records[].fileSha256` / `fileSize` | | 文件指纹 |
| `records[].exportChannel` | string | `CLIENT` / `SERVER` |
| `records[].isApproved` | boolean | |
| `records[].approveTicketNo` | string\|null | 关联导出审批工单 |
| `records[].denyReason` | string\|null | 被拒原因（**被拒的导出也有记录**） |
| `records[].ip` / `clientVersion` / `source` | | |

---

## 3. 客户端导出事件上报

### POST `/api/v1/audit/exports`

> 与 [03-query-export.md §3.2](03-query-export.md#32-记录导出事件) **是同一个接口**（`POST /api/v1/exports`）。此处不重复定义，仅说明上报约定。

- 客户端在导出动作完成后**立即上报**（不排队——导出是合规关键事件，丢失不可接受；查询日志才允许排队补报）
- 上报失败时客户端本地保留并重试，UI 提示「导出审计未确认」（[03 域 FR-3.13](../../doc/需求文档db.md)）

---

## 4. 查询日志批量补报

### POST `/api/v1/audit/query-logs/batch`

权限点：`wb`。断网恢复后的批量补报通道（FR-5.2 / FR-3.8）。**这是 `audit_query_log` 唯一的客户端批量入口**。

**请求体**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `logs` | [AuditQueryLogReport](03-query-export.md#25-查询审计上报)[] | ✔ | 最多 50 条/批；`eventTime` 为客户端本地时间 |
| `clientBatchId` | string(64) | ✔ | 客户端生成的批次号（UUID），用于幂等去重 |

**服务端动作**：

1. 按 `clientBatchId + userId` 幂等去重（同批次重复提交返回成功且不重复入库）
2. 逐条校验 `dsId` 授权；**未授权库的条目拒收整批**（`40302`，防伪造审计——批量场景不做「好的入库坏的丢弃」的混合语义）
3. 入库 `source='CLIENT'`，`ip / clientVersion` 服务端补全
4. 超过单批 50 条 → `42201`

**响应 `data`**

| 字段 | 类型 | 说明 |
|---|---|---|
| `accepted` | integer | 入库条数 |
| `duplicated` | integer | 幂等去重条数 |

**失败语义**

| HTTP | code | 场景 |
|---|---|---|
| 403 | 40302 | 批内含未授权数据源条目（整批拒收） |
| 422 | 42201 | 单批超 50 条 / `eventTime` 缺失 |
| 429 | 42901 | 上报频率超限（限流保护，客户端退避重试） |

---

## 5. FR 对照

| 接口 | 需求编号 |
|---|---|
| `GET /audit/query-logs` | FR-5.6（按人员/时间/数据源/SQL 关键词/动作/来源筛选）、FR-5.5（source 可信度标记） |
| `GET /audit/change-logs` | FR-5.1（服务端集中记录，天然不可绕过）、工单详情页时间线的取数接口 |
| `GET /audit/export-logs` | FR-EX-1/EX-6（导出追溯：「谁把哪批数据带出了系统」） |
| `POST /audit/query-logs/batch` | FR-5.2（异步上报 + 断网补报）、FR-3.8（断网容错） |
| `POST /audit/exports` | 同 [03 §3.2](03-query-export.md#32-记录导出事件) |

> **Phase 2 不含**：FR-5.3 DB 侧采集、FR-5.4 双源对账（`audit_dblog_log` 表与对账任务均在二阶段）；FR-5.7 审计日志导出；FR-5.8 哈希链防抵赖。`source` 字段已预留 `DB` / `RECONCILED` 取值，届时无需改契约结构。
