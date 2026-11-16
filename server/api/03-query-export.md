# 03 · 查询执行与导出管控接口契约

> **版本** V1.1 ｜ **日期** 2026-11-13
> **覆盖**：工作台查询（服务端代执行）3 + 导出管控 3 = **6 个接口**。
> **写入落点**：`audit_query_log`（V5）、`audit_export_log`（V5）、`ticket(biz_type='EXPORT')`（V4）。
> **实现状态（2026-11-13）**：⏳ 本域 6 个接口**全部未实现**（查询代执行引擎与导出事件上报入口缺位；审计检索侧 `query-logs`/`export-logs` 已可查，但写入侧缺位意味着当前库里只有直改产生的记录）。

---

## 目录

- [1. 模型红线](#1-模型红线)
- [2. 查询执行](#2-查询执行)
  - [2.4 查询历史](#24-查询历史)
  - [2.5 查询审计上报](#25-查询审计上报)
- [3. 导出管控](#3-导出管控)
- [4. FR 对照](#4-fr-对照)

---

## 1. 模型红线

| 红线 | 本域体现 |
|---|---|
| **服务端是唯一 SQL 执行方** | SELECT 也由服务端代执行（Phase 1 的 `GET /datasources` 不下发凭证；客户端零直连）。`RO_READONLY` 账号密文仅在服务端解密使用 |
| **服务端重做解析** | 查询请求不收「语句类型」字段；服务端解析判定，混入写语句的请求直接拒绝（转工单入口） |
| **审计 append-only** | 查询日志 / 导出日志只有写入与检索接口 |
| **两条时间字段** | 上报类接口必须区分 `eventTime`（行为发生时间）与 `createdAt`（入库时间），断网补报场景两者可差数小时 |

---

## 2. 查询执行

### 2.1 执行查询

#### POST `/api/v1/query/run`

权限点：`wb`。服务端代执行只读语句。

**请求体**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `dsId` | integer | ✔ | 数据源 |
| `sql` | string | ✔ | SQL 文本（多语句时全部须为 SELECT，否则整批拒绝） |
| `timeoutSec` | integer | — | 超时（默认 30，上限 30，超过按 30 处理） |
| `maxRows` | integer | — | 返回行数上限（默认 1000，上限 10000） |

**服务端动作**

1. 授权闸门：`can_query=1` 且数据源 `ENABLED`（→ `40302`）
2. 解析：全部语句必须为 `SELECT`（含写语句 → `42202`，msg 引导「变更语句请走工单」）
3. 成本熔断：`EXPLAIN` 预估扫描行数超阈值 → 返回 `42202` 并带 `data.confirmToken`（见失败语义）——客户端二次确认后携 token 重发
4. 用 `RO_READONLY` 账号执行（`SET SESSION transaction_read_only=1`），超时 kill
5. 写 `audit_query_log`（`source='SERVER'`，Phase 2 服务端代执行所以默认 `SERVER`；`eventTime=NOW(3)`）
6. 慢查询（>5s）标记 `isSlow=1` 上报

**响应 `data`（QueryResult）**

| 字段 | 类型 | 说明 |
|---|---|---|
| `cols` | string[] | 列名 |
| `rows` | array | 行数据（值可为 string / number / null） |
| `rowCount` | integer | 返回行数 |
| `durationMs` | integer | 执行耗时 |
| `truncated` | boolean | 是否因 `maxRows` 截断 |
| `isSlow` | boolean | 是否慢查询 |
| `logId` | integer | 本条 `audit_query_log.id`（对账用） |

**失败语义**

| HTTP | code | 场景 |
|---|---|---|
| 403 | 40301 | 无 `wb` 权限点 |
| 403 | 40302 | 数据源未授权（`can_query=0`）或已停用 |
| 422 | 42201 | SQL 为空 |
| 422 | 42202 | 混入写语句 / 超语句数上限 |
| 422 | 42203 | EXPLAIN 扫描行数超熔断阈值且未带确认 token（`data` = `{confirmRequired: true, estScanRows, confirmToken}`，token 5 分钟有效） |
| 429 | 42901 | 超过单用户并发 1（FR-3.9） |
| 500 | 50000 | 目标库连接失败（msg 含原因） |

### 2.4 查询历史

#### GET `/api/v1/query/history`

权限点：`wb`。当前用户最近 N 条查询（服务端从 `audit_query_log` 按 `user_id` 倒序取，含补报记录）。

**响应 `data`（QueryHistoryItem[]）**

| 字段 | 类型 | 说明 |
|---|---|---|
| `eventTime` | string | 查询发生时间 |
| `dsName` | string | |
| `sqlText` | string | 截断至 200 字符 |
| `durationMs` | integer\|null | |
| `rowCount` | integer\|null | |
| `isSlow` / `isTimeout` | boolean | |

### 2.5 查询审计上报

#### POST `/api/v1/query/audit`

> Phase 2 中查询由服务端代执行（`/query/run` 已自动落审计），本接口服务于两个残余场景：
> ① 客户端本地缓存的查询体验记录（如收藏、编辑历史）需要补登；
> ② 二阶段恢复「客户端直连只读」形态后的上报通道（FR-5.2）。

权限点：`wb`。单条上报。

**请求体（AuditQueryLogReport）**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `eventTime` | string | ✔ | 查询发生时间（客户端本地时钟，**不可用上报时间代替**） |
| `dsId` | integer | ✔ | |
| `tableName` | string\|null | — | 涉及主表 |
| `sqlText` | string | ✔ | SQL 全文 |
| `durationMs` | integer\|null | |
| `rowCount` | integer\|null | |
| `scanRows` | integer\|null | |
| `isSlow` / `isTimeout` | boolean | — | 默认 false |
| `errorMsg` | string\|null | |
| `clientVersion` | string\|null | |

**服务端动作**：校验 `dsId` 在用户授权内 → 写 `audit_query_log`（`source='CLIENT'`，快照 `userName / deptName / dsName / ip` 由服务端补全，不信任客户端报送的身份字段）。

**响应**：`ApiResponse<Void>`（`data` 省略）。

| HTTP | code | 场景 |
|---|---|---|
| 403 | 40302 | `dsId` 不在授权内（**拒收**，防止伪造审计） |

---

## 3. 导出管控

> Phase 1 没有敏感表清单（D15），导出管控**只有行数阈值一道**（`ds_datasource.export_row_threshold`，默认 10000）。
> 超阈值走 `biz_type='EXPORT'` 工单审批（D10 复用工单表），审批人、状态机、流转日志全部复用 [02-tickets.md](02-tickets.md)。

### 3.1 导出前检查

#### POST `/api/v1/exports/check`

权限点：`export`。客户端点「导出」时先调本接口，决定「直接导出 / 需审批 / 拒绝」。

**请求体**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `dsId` | integer | ✔ | |
| `tableName` | string(128) | ✔ | 导出涉及的表 |
| `rowCount` | integer | ✔ | 预计导出行数 |
| `columns` | string[] | — | 涉及列清单 |

**响应 `data`（ExportCheckResult）**

| 字段 | 类型 | 说明 |
|---|---|---|
| `decision` | string | `ALLOW`（直接导出）/ `NEED_APPROVAL`（超阈值，需提导出审批工单）/ `DENY`（拒绝） |
| `threshold` | integer | 该库 `export_row_threshold` |
| `denyReason` | string\|null | `DENY` 时的原因（数据源停用 / 无 `export` 权限 / 无该表授权） |

### 3.2 记录导出事件

#### POST `/api/v1/exports`

权限点：`export`。**导出成功与被拒都要调**（被拒的导出也要留痕——`deny_reason` 有值，见 [05 审计域三个容易漏的点](../../doc/db_design/05-审计域.md)）。

**请求体（AuditExportLogReport）**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `eventTime` | string | ✔ | 导出发生时间 |
| `dsId` | integer | ✔ | |
| `tableName` | string(128) | ✔ | |
| `rowCount` | integer | ✔ | 实际导出行数 |
| `columns` | string[] | — | 涉及列 |
| `fileSha256` | string(64) | ✔ | 导出文件指纹 |
| `fileSize` | integer\|null | 字节数 |
| `isApproved` | boolean | — | 是否经审批放行（超阈值导出须为 true） |
| `approveTicketNo` | string\|null | 对应导出审批工单号 |
| `denyReason` | string\|null | 被拒原因（被拒时必填） |

**服务端动作**：

- `isApproved=true` 时校验 `approveTicketNo` 对应工单存在、`bizType='EXPORT'`、`status ∈ ('APPROVED','SUCCESS')` 且提交人是当前用户（否则 `42202`）
- `rowCount > threshold && isApproved=false` → 拒绝并返回 `42202`（**未审批的超阈值导出不可留成功记录**）
- 写 `audit_export_log`（`export_channel='CLIENT'`，`source='CLIENT'`，`ip/clientVersion` 服务端补全）

**响应**：`ApiResponse<Void>`。

### 3.3 提交导出审批工单

#### POST `/api/v1/exports/tickets`

权限点：`export` + `submit`。等价于 [02-tickets.md §3](02-tickets.md#3-提交工单) 的语法糖：服务端代为构造 `ticket(biz_type='EXPORT', export_payload={...})`，走同一套审批。

**请求体**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `dsId` | integer | ✔ | |
| `tableName` | string(128) | ✔ | |
| `rowCount` | integer | ✔ | 预计行数 |
| `columns` | string[] | — | |
| `filter` | string\|null | 过滤条件描述（写入 `export_payload`） |
| `reason` | string(1024) | ✔ | 导出用途 |
| `auditorUserIds` | integer[] | ✔ | 同变更工单规则 |

**响应**：`TicketView`（`bizType='EXPORT'`，`exportPayload` 非空）。

> 导出审批**通过后**仍由客户端执行导出并回写 [§3.2](#32-记录导出事件)（`isApproved=true` + `approveTicketNo`）。

---

## 4. FR 对照

| 接口 | 需求编号 |
|---|---|
| `POST /query/run` | FR-3.3（查询执行）、FR-3.9/3.10（熔断：并发 1 / 超时 30s / 行数上限 / 大扫描拦截）、FR-5.2（查询留痕） |
| `GET /query/history` | FR-3.7（查询历史；Phase 2 服务端持久化，本地 SQLite 为客户端优化项） |
| `POST /query/audit` | FR-5.2（上报）、FR-3.8/FR-5.13（断网排队补报的落点） |
| `POST /exports/check` | FR-EX-2（行数阈值管控） |
| `POST /exports` | FR-EX-1（独立审计事件：人/源/表/行数/列/SHA-256/时间）、FR-EX-6（永久留痕）、被拒也要留痕 |
| `POST /exports/tickets` | FR-EX-2（超阈值审批，D10 复用工单表） |

> **Phase 2 不含**：FR-EX-3 敏感表禁导出（`sensitive_table` 已砍，D15）；FR-EX-4 列脱敏；FR-EX-5 本地加密落盘。这三条在二阶段加回 `sensitive_table` / `sensitive_column` 后补接口，`deny_reason` 字段已预留。
