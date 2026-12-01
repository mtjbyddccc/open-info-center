# 06 · 运维审计与口径审计接口契约

> **版本** V1.0 ｜ **日期** 2026-12-01
> **覆盖**：运维操作报备 **4 个接口** + 指标口径台账 **5 个接口** = **9 个接口**。
> **写入落点**：`ops_operation_log`（V14）、`gov_metric`（V15）、复用 `ticket` / `ticket_approver` / `audit_change_log`。
> **实现状态（2026-12-01）**：✅ **9 个接口已全部实现并冒烟通过**。
> **需求来源**：开发文档db.md §10（运维审计）、§11（口径审计）；机制详见 [`../../doc/db_design/08-运维审计与口径审计域.md`](../../doc/db_design/08-运维审计与口径审计域.md)。
> **新权限点**（V14 注册）：`opsaudit`（运维审计审核与查看）、`governance`（数据治理 / 口径台账维护）。ADMIN 恒有，自定义角色可勾配。

---

## 目录

- [1. 运维操作报备（opsaudit）](#1-运维操作报备opsaudit)
- [2. 指标口径台账（governance）](#2-指标口径台账governance)

---

## 1. 运维操作报备（opsaudit）

> 运维人员用高权限账号直接操作数据库（如「刷新销售记录广告费」）时**主动报备留痕**。特征：内容主体是自然语言描述，很多没有 SQL、定位不到具体库；审核人关注「操作合理性」而非「库归属」，因此候选池 = 全平台持 `opsaudit` 者，**不按库配**。

### 1.1 链路总览（服务端内部约定，无独立接口）

```
POST /ops-audit/apply（申请人 = 登录人）
  → 校验勾选审核人逐个持 opsaudit（≥1 人，不含提交人本人）
  → 建 biz_type='OPS' 工单（minApprovers=1 固定、stmtClass=READ_ONLY、ops_payload 存申请内容+ip）
  → markSubmitted → 写审计 SUBMIT
  → 走既有会签审批（approve / reject / flow 全复用）
  → 会签全通过（tryFinishApproval 钩子）→ 幂等归档 ops_operation_log（申请内容 + 审批快照）
  驳回 / 跳过不物化；OPS 工单无执行环节（execute 返回 40902，与 EXPORT 同守卫）
```

### 1.2 提交申请

#### POST `/api/v1/ops-audit/apply`

权限点：`submit`。申请人 = 当前登录人。

**请求体**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `opTitle` | string(255) | ✔ | 操作标题（如「刷新销售记录广告费」） |
| `opDesc` | string(5000) | ✔ | 操作描述（自然语言主体） |
| `opSql` | string | — | 实际执行的 SQL（有则附） |
| `dsId` | integer | — | 目标库；**可空**（很多操作定位不到库），传了须存在且 ENABLED |
| `opTime` | string | — | 操作实际发生时间 `yyyy-MM-dd HH:mm:ss`（可补录，缺省 = 提交时间） |
| `relatedTickets` | string(255) | — | 关联工单号，逗号分隔 |
| `auditorUserIds` | integer[] | ✔ | 审核人 ≥1 人，去重后逐个校验须持 `opsaudit`；不能含提交人本人 |

**服务端动作**：审核人资格校验 → 建 OPS 工单 → 审计 SUBMIT。

**响应 `data`**：`TicketView`（与 [02-tickets §5 工单详情](02-tickets.md#5-工单详情) 同构，`bizType='OPS'`）。前端可引导跳工单详情看会签进度。

| HTTP | code | 场景 |
|---|---|---|
| 422 | 42201 | 勾选人未持 opsaudit / 含提交人本人 / 未勾人 / 格式非法 |
| 404 | 40901 | 数据源不存在 |

### 1.3 留痕清单

#### GET `/api/v1/ops-audit`

权限点：`audit` **或** `opsaudit`（任一即可进入，只配运维/DBA 角色的账号也能用）；**可见性由 opsaudit 二次收敛**。

**查询参数**

| 参数 | 类型 | 说明 |
|---|---|---|
| `dsId` | integer | 按目标库过滤 |
| `keyword` | string | 标题 / 描述模糊匹配 |
| `startTime` / `endTime` | string | 按 `op_time` 区间过滤 |
| `scope` | string | `all`（默认）/ `mine` |
| `page` / `size` | integer | size ≤ 200 |

**可见性（服务端强制，前端无法绕过）**：持 `opsaudit` 权限 → 可见全部（`scope=mine` 切自己）；无 `opsaudit` → **强制只看本人申请**（传 scope=all 也被覆盖）。

**响应 `records[]` 字段**

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` / `ticketId` / `ticketNo` | | 追溯链入口（ticketNo → 工单详情 / flow） |
| `opTitle` / `opDesc` / `opSql` | string | 申请内容全文 |
| `dsId` / `dsName` | | 目标库快照（可空） |
| `opTime` | string | 操作发生时间 |
| `relatedTickets` | string | 关联工单号 |
| `approvers` | object[] | 审批快照 `[{userId,userName,kind,opinion,actedAt}]` |
| `userId` / `userName` / `deptName` / `ip` | | 申请人快照 |
| `remark` / `createdAt` | | |

### 1.4 留痕详情

#### GET `/api/v1/ops-audit/{id}`

权限点：`audit` 或 `opsaudit` 之一。行级守卫：申请人或持 `opsaudit` 者可看，否则 `40301`。

来源工单流转时间线复用 [02-tickets §9](02-tickets.md#9-工单流转时间线) `GET /tickets/{ticketNo}/flow`。

### 1.5 审核人候选

#### GET `/api/v1/ops-audit/auditors`

权限点：`submit`。返回全平台持 `opsaudit` 权限的**在职在用**用户：

```json
[{ "userId": 1, "username": "admin", "name": "admin", "deptName": "测试部门" }]
```

---

## 2. 指标口径台账（governance）

> 台账是指标口径的**单一可信源（SSOT）**，落平台库 `gov_metric`。增删改同事务留审计（字段级前后值），事务提交后异步推送 OpenMetadata Metric——前端「同步状态」列展示 未同步 → 上传中 → 已同步/失败。
> OM 未配置（`INFOCENTER_OM_HOST` / `INFOCENTER_OM_TOKEN` 缺失）时推送静默跳过，状态恒「未同步」，台账功能完整可用。

### 2.1 通用约定

- 本节全部接口要求权限点 `governance`。
- 枚举字面值服务端强校验，**必须与 OM entity 一致**（同步不报错的底线）：

| 字段 | 取值 |
|---|---|
| `metricType`（3） | `atomic` / `derived` / `derivative` |
| `aggType`（12） | `Average` `Count` `Max` `Median` `Min` `Mode` `Other` `Percentage` `Ratio` `StandardDeviation` `Variance` `Sum` |
| `unit`（10） | `Count` `Dollars` `Events` `Percentage` `Requests` `Size` `Timestamp` `Transactions` `None` `Other`（→ `customUnit` 必填） |
| `updateCycle`（8） | `Day` `Second` `Minute` `Hour` `Week` `Month` `Quarter` `Year` |
| `status`（3） | `active` / `draft` / `deprecated`（缺省 `draft`） |

### 2.2 数据结构（GovMetric）

| 分组 | 字段 | 说明 |
|---|---|---|
| 定位 | `id` / `metricName`（UK，≤200）/ `businessAbbr` / `metricDesc` | 指标名同步到 OM Metric.name，描述同步到 description |
| 存储 | `dsId`（可空）/ `dbName` / `tableName`（保存自动转小写）/ `storageLocation` | 来源库表；dsId 传了须存在 |
| 分类 | `metricType` / `aggType` / `unit` + `customUnit` / `updateCycle` / `status` | 枚举见上 |
| 归属 | `owner` / `domain`（纯文本）/ `scene` / `analysisDims` | |
| 定义 | `expression`（→ OM metricExpression.code）/ `filterCondition` / `sourceTable` / `depFields` / `antiCaliber` | |
| 同步（只读展示） | `omMetricFqn` / `omMetricId` / `syncedToOm` / `syncedAt` / `lastError` | 推送器回写 |

### 2.3 分页检索

#### GET `/api/v1/gov/metrics`

| 参数 | 说明 |
|---|---|
| `domain` / `owner` / `status` | 精确过滤（均可空） |
| `keyword` | 模糊匹配（名称/缩写/描述） |
| `page` / `size` | size ≤ 200；按 `updatedAt` 倒序 |

**响应 `records[]`**：完整 GovMetric（含同步状态列）。

### 2.4 详情

#### GET `/api/v1/gov/metrics/{id}`

### 2.5 新增

#### POST `/api/v1/gov/metrics`

- 请求体：GovMetric（`id` 与同步组字段忽略；`metricType`、`status` 必填）
- 服务端动作：枚举校验 → 唯一键查重（`metricName` 已存在 → `42201`）→ 落库 + 审计 `METRIC_CREATE` → 事务提交后异步推 OM（失败仅置 `synced_to_om=3`，**不回滚台账**）

### 2.6 修改

#### PUT `/api/v1/gov/metrics/{id}`

- 请求体同 2.5（全量字段）
- 服务端动作：枚举校验 → 查重（排除自身）→ 全字段更新 + 审计 `METRIC_CHANGE`（extra = {from, to} 字段级前后值）→ 重新异步推 OM（覆盖 OM 同名实体）；`syncedToOm` 自动回 0

### 2.7 删除

#### DELETE `/api/v1/gov/metrics/{id}`

- 服务端动作：台账硬删 + 审计 `METRIC_DELETE` → OM 侧硬删（`?hardDelete=true&recursive=true`，已不存在视为成功）
- **响应 `data`**：`{ deleted: true, omDeleted: boolean, omError: string }`
  - `omDeleted=false`：台账已删但 OM 侧删除失败/未配置——台账功能不受影响，前端可 toast「OM 侧清理将稍后重试」

### 2.8 手动重推 OM

#### POST `/api/v1/gov/metrics/{id}/resync`

`synced_to_om=3`（失败态）时前端「重试」按钮调用；重推后状态回 2（上传中）。响应 `data` 省略。

**失败语义**：`40301` 无 `governance` 权限；`40901` 指标 / 数据源不存在；`42201` 枚举非法 / 名称超长 / 已存在 / `unit=Other` 未填自定义单位。

---

## 3. FR 对照（新增）

| 接口 | 需求来源 | 状态 |
|---|---|---|
| `POST /ops-audit/apply` / `GET /ops-audit` / `GET /ops-audit/{id}` / `GET /ops-audit/auditors` | 开发文档db.md §10 运维审计 | ✅ 已实现 |
| `GET/POST/PUT/DELETE /gov/metrics`、`POST /{id}/resync` | 开发文档db.md §11 口径审计 | ✅ 已实现 |
