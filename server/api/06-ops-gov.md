# 06 · 运维审计与口径审计接口契约

> **版本** V1.3（V22 新增计算参数台账）｜ **日期** 2026-12-08
> **覆盖**：运维操作报备 **4 个接口** + 指标口径台账 **7 个接口** + 计算参数台账 **6 个接口** = **17 个接口**。
> **写入落点**：`ops_operation_log`（V14）、`gov_metric`（V15）、`gov_calc_param`（V22）、复用 `ticket` / `ticket_approver` / `audit_change_log`；平台级候选池落 `ds_auditor`（V17，`ds_id=0` 约定）。
> **实现状态（2026-12-01）**：✅ **已实现**（运维报备 4 个冒烟通过；口径台账 V16 改交叉审核链路，见 §2.3a）。
> **需求来源**：开发文档db.md §10（运维审计）、§11（口径审计）；机制详见 [`../../doc/db_design/08-运维审计与口径审计域.md`](../../doc/db_design/08-运维审计与口径审计域.md)。
> **新权限点**（V14 注册）：`opsaudit`（运维审计审核与查看）、`governance`（数据治理 / 口径台账维护）。ADMIN 恒有，自定义角色可勾配。
> **V16 变更**：① `opsaudit` 权限不再等于运维审核资格——管理台「审核人配置」新增**平台级运维审核池**（`ds_auditor`：`ds_id=0, kind=OPSAUDIT`），显式添加才生效（迁移 V17 已把存量持 `opsaudit` 者平滑入池）；② 口径台账新增/修改/删除**一律交叉审核**（`biz_type='CALIBER'` 工单，平台级口径审核池 `kind=CALIBER`），通过后自动落库 + 推 OM，无人可免审。
> **V22 变更**：口径台账拆分为**指标口径**（§2，已有）与**计算参数**（§3，新增 `gov_calc_param` 表）两个**相互独立**的模块——不做 metric_id 从属、不级联、不推 OM；写操作交叉审核链路与指标口径同构（`biz_type='CALC_PARAM'` 工单，复用平台级口径审核池），通过后自动落库 + 留审计。

---

## 目录

- [1. 运维操作报备（opsaudit）](#1-运维操作报备opsaudit)
- [2. 指标口径台账（governance）](#2-指标口径台账governance)
  - [2.3a 口径交叉审核（V16）](#23a-口径交叉审核v16写操作统一链路)
- [3. 计算参数台账（governance，V22）](#3-计算参数台账governancev22)

---

## 1. 运维操作报备（opsaudit）

> 运维人员用高权限账号直接操作数据库（如「刷新销售记录广告费」）时**主动报备留痕**。特征：内容主体是自然语言描述，很多没有 SQL、定位不到具体库；审核人关注「操作合理性」而非「库归属」，因此**候选池化（V16）**：管理台「审核人配置」的平台级运维审核池（`ds_id=0, kind=OPSAUDIT`），**不按库配**。

### 1.1 链路总览（服务端内部约定，无独立接口）

```
POST /ops-audit/apply（申请人 = 登录人）
  → 校验勾选审核人逐个在平台级运维审核池（ds_id=0, kind=OPSAUDIT, is_active=1）（≥1 人，不含提交人本人）
  → 建 biz_type='OPS' 工单（minApprovers=1 固定、stmtClass=READ_ONLY、ops_payload 存申请内容+ip）
  → markSubmitted → 写审计 SUBMIT
  → 走既有会签审批（approve / reject / flow 全复用）
  → 会签全通过（tryFinishApproval 钩子）→ 幂等归档 ops_operation_log（申请内容 + 审批快照）
  驳回 / 跳过不物化；OPS 工单无执行环节（execute 返回 40902，与 EXPORT / CALIBER 同守卫）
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
| `auditorUserIds` | integer[] | ✔ | 审核人 ≥1 人，去重后逐个校验须在**平台级运维审核池**；不能含提交人本人 |

**服务端动作**：审核人资格校验 → 建 OPS 工单 → 审计 SUBMIT。

**响应 `data`**：`TicketView`（与 [02-tickets §5 工单详情](02-tickets.md#5-工单详情) 同构，`bizType='OPS'`）。前端可引导跳工单详情看会签进度。

| HTTP | code | 场景 |
|---|---|---|
| 422 | 42201 | 勾选人不在运维审核池 / 含提交人本人 / 未勾人 / 格式非法 |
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

权限点：`submit`。返回**平台级运维审核池**（`ds_id=0, kind=OPSAUDIT, is_active=1`）中在职在用的用户（V16 起资格与 `opsaudit` 权限分离，由管理台「审核人配置」维护）：

```json
[{ "userId": 1, "username": "admin", "name": "admin", "deptName": "测试部门" }]
```

---

## 2. 指标口径台账（governance）

> 台账是指标口径的**单一可信源（SSOT）**，落平台库 `gov_metric`。**V16 起新增/修改/删除一律走 `biz_type='CALIBER'` 工单交叉审核**（平台级口径审核池勾选 ≥1 人），会签全通过后系统**自动落库** + 留审计——驳回则数据不变。
> **OM 推送（2026-12-09 已启用）**：审核通过落库后按状态自动推送——仅 `active` 推 OM（异步，AFTER_COMMIT）；`draft` 不推（恒「未同步」）；改为 `deprecated` 从 OM 硬删（OM 侧下线）。
> 开关三层：`INFOCENTER_OM_HOST` / `INFOCENTER_OM_TOKEN` 配置 + `INFOCENTER_OM_PUSH_ENABLED=true`（二级开关，默认 false）；任一缺失推送静默跳过，台账功能完整可用。
> 字段映射与状态策略详见 `doc/db_design/08-运维审计与口径审计域.md` §2.3。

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
| 定位 | `id` / `metricName`（UK，≤200，中文）/ `omMetricName`（**指标英文名，V23**；选填，推送 OM 必填，UK）/ `businessAbbr` / `metricDesc` | 英文名同步到 OM Metric.name（OM 拒收中文 name），中文名同步到 displayName，描述拼富文本进 description |
| 定位（V19） | `bizDesc` | **业务描述**（如「海运入库行为」）；纯台账展示字段，**不推 OM** |
| 存储 | `dsId`（可空）/ `dbName` / `tableName`（保存自动转小写）/ `storageLocation` | 来源库表；dsId 传了须存在 |
| 分类 | `metricType` / `aggType` / `unit` + `customUnit` / `updateCycle` / `status` | 枚举见上 |
| 归属 | `owner` / `domain`（纯文本）/ `scene` / `analysisDims` | `analysisDims` 用户自由填写（多项逗号分隔，如「仓库,店铺」），**无字典约束** |
| 定义 | `expression`（→ OM metricExpression.code）/ `filterCondition` / `sourceTable`（**中文名**，如「理论库存表」）/ `depFields` / `antiCaliber` | |
| 同步（只读展示） | `omMetricFqn` / `omMetricId` / `syncedToOm` / `syncedAt` / `lastError` | 推送器回写 |

### 2.3 分页检索

#### GET `/api/v1/gov/metrics`

| 参数 | 说明 |
|---|---|
| `domain` / `owner` / `status` | 精确过滤（均可空） |
| `keyword` | 模糊匹配（名称/缩写/描述） |
| `page` / `size` | size ≤ 200；按 `updatedAt` 倒序 |

**响应 `records[]`**：完整 GovMetric（含同步状态列）。

### 2.3a 口径交叉审核（V16，写操作统一链路）

> 适用于 §2.5 / §2.6 / §2.7 三个写接口。`governance` 权限只控制提交资格，**无人可免审**。

**链路（服务端内部约定，无独立接口）**：

```
POST /gov/metrics/apply（或 PUT /{id}/apply、DELETE /{id}/apply，提交人 = 登录人）
  → 归一化（表名小写、trim、状态缺省 draft）+ 枚举校验 + 名称查重
  → 校验勾选审核人逐个在平台级口径审核池（ds_id=0, kind=CALIBER, is_active=1），≥1 人、不含提交人本人
  → 建 biz_type='CALIBER' 工单（minApprovers=1、stmtClass=READ_ONLY，
     ops_payload 存 op + before/after + target 全量快照）
  → markSubmitted → 写审计 SUBMIT
  → 走既有会签审批（approve / reject / flow 全复用）
  → 会签全通过（tryFinishApproval 钩子）→ 幂等自动落库（新增/修改/删除）
     + 留审计 METRIC_CREATE/CHANGE/DELETE
     + （开关打开时）按状态触发 OM 同步：active → 异步推送；改 deprecated → 异步从 OM 硬删；
       draft → 不推；删除 → OM 侧删除——V19 阶段曾挂起，2026-12-09 起启用
  驳回 / 跳过数据不变；CALIBER 工单无执行环节（execute 返回 40902）
```

**通过后落库的自动审计**以工单提交人为语义主体留痕（`operator=null`，detail 注明「口径审核通过（工单 Txxxxx）」）。

### 2.4 详情

#### GET `/api/v1/gov/metrics/{id}`

### 2.4a 口径审核人候选（V16）

#### GET `/api/v1/gov/metrics/auditors`

权限点：`governance`。返回**平台级口径审核池**（`ds_id=0, kind=CALIBER, is_active=1`）中在职在用的用户，供提交审核工单时勾选：

```json
[{ "userId": 1, "username": "admin", "name": "admin", "deptName": "测试部门" }]
```

与运维侧 `GET /ops-audit/auditors`（[§1.5](#15-审核人候选)）同构。池为空时返回 `[]`——前端应提示「请联系管理员在管理台『审核人配置』的平台级池中添加」。

### 2.5 提交「新增指标」审核

#### POST `/api/v1/gov/metrics/apply`

**不直接落库**——工单通过后自动落库 + 推 OM。

- 请求体：`{ "metric": GovMetric, "auditorUserIds": integer[] }`
  - `metric`：同原 2.5 契约（`id` 与同步组字段忽略；`metricType`、`status` 必填）
  - `auditorUserIds`：≥1 人，须在平台级口径审核池，不含提交人本人
- **响应 `data`**：`TicketView`（`bizType='CALIBER'`），前端可引导跳工单详情看会签进度

### 2.6 提交「修改指标」审核

#### PUT `/api/v1/gov/metrics/{id}/apply`

**不直接更新**——工单通过后自动全字段更新；更新后按状态触发 OM 同步：`active` → 重推 OM（覆盖 OM 同名实体）；改为 `deprecated` → 从 OM 硬删（OM 侧下线，`syncedToOm` 置回 0）；`draft` → 不推。

- 请求体同 2.5；payload 的 `target` 含修改后全量值（含继承的 `omMetricFqn` / `omMetricId`），`before` 为修改前关键字段摘要

### 2.7 提交「删除指标」审核

#### DELETE `/api/v1/gov/metrics/{id}/apply`

**不直接删除**——工单通过后自动台账硬删 + OM 侧硬删（`?hardDelete=true&recursive=true`，已不存在视为成功；OM 删除失败仅告警，不影响台账删除）。

- 请求体：`{ "auditorUserIds": integer[] }`（也兼容空 body → 42201 提示勾人）
- payload 含 `deleteSnapshot`（完整快照含 OM id，供 OM 清理）；**响应 `data`**：`TicketView`

### 2.8 手动重推 OM

#### POST `/api/v1/gov/metrics/{id}/resync`

**2026-12-09 起已启用**。可用条件：`status='active'` 且 `synced_to_om` ∈ {0 未同步, 3 失败}——前端「重试」按钮调用；重推后状态回 2（上传中）。响应 `data` 省略。

- `status=draft` → `40902`「草稿指标不推送 OpenMetadata，转 active 后自动推送」
- `status=deprecated` → `40902`「已废弃指标不再推送 OpenMetadata（OM 侧已下线），如需恢复请改回 active」
- OM 开关未打开（host/token 未配或 `INFOCENTER_OM_PUSH_ENABLED=false`）→ `40902`「OM 同步功能未启用」

**失败语义**：`40301` 无 `governance` 权限；`40901` 指标 / 数据源不存在；`42201` 枚举非法 / 名称超长 / 已存在 / `omMetricName` 格式非法（字母开头 + 字母/数字/下划线，V23）/ `unit=Other` 未填自定义单位 / 未勾审核人 / 审核人不在口径审核池或含本人。

---

## 3. FR 对照（新增）

| 接口 | 需求来源 | 状态 |
|---|---|---|
| `POST /ops-audit/apply` / `GET /ops-audit` / `GET /ops-audit/{id}` / `GET /ops-audit/auditors` | 开发文档db.md §10 运维审计 | ✅ 已实现（V16 审核人改平台级池） |
| `POST /gov/metrics/apply`、`PUT /{id}/apply`、`DELETE /{id}/apply`、`GET/POST /gov/metrics`、`GET /{id}`、`GET /{id}/auditors`、`POST /{id}/resync` | 开发文档db.md §11 口径审计 | ✅ 已实现（V16 交叉审核链路 + V19 字段补强 + V23 指标英文名；OM 推送 2026-12-09 启用） |
| `GET /gov/calc-params`、`GET /{id}`、`GET /auditors`、`POST /apply`、`PUT /{id}/apply`、`DELETE /{id}/apply` | V22 计算参数台账（需求追加） | ✅ 已实现（交叉审核链路与指标口径同构；不推 OM） |

---

## 3. 计算参数台账（governance，V22）

> 口径台账的第二个模块，与「指标口径台账」（§2）**相互独立**——各自维护、各自审核、各自留痕，现阶段不做串联（不做 metric_id 从属、不做级联删除）。落平台库 `gov_calc_param`（V22），**不推 OpenMetadata**（无 OM 同步状态字段）。
> 写操作（新增/修改/删除）与指标口径同构：建 `biz_type='CALC_PARAM'` 审核工单交叉审核（审核人复用平台级口径审核池 `kind=CALIBER`），会签全通过后系统自动落库 + 留审计（`CALC_PARAM_CREATE/CHANGE/DELETE`，detail 存全量前后值）——驳回则数据不变。

### 3.1 数据结构（GovCalcParam）

| 分组 | 字段 | 说明 |
|---|---|---|
| 定位 | `title`（**标题，必填 ≤200**，一句话概括如「修改系数/修改公式/简述」）/ `paramName`（UK，≤200）/ `bizScene`（核心业务场景，如「订单下载」）/ `bizDesc`（业务描述，整体公式场景描述） | title 为第一个字段 |
| 归属 | `requester`（需求方，部门或个人）/ `owner`（责任人，姓名/工号，邮件源头）/ `executor`（执行人，公式修改人） | |
| 存储 | `dsId`（可空）/ `storageLocation`（如 192.168.3.91）/ `dbName`（如 dwd）/ `tableName`（保存自动转小写，如 dwd_ord_ordinfo_r） | dsId 传了须存在 |
| 定义 | `paramField`（参数字段，修改参数的字段）/ `formula`（公式） | 自由文本 |

### 3.2 分页检索

#### GET `/api/v1/gov/calc-params`

| 参数 | 说明 |
|---|---|
| `owner` / `executor` | 精确过滤（均可空） |
| `keyword` | 模糊匹配（标题/参数名/场景/描述） |
| `page` / `size` | size ≤ 200；按 `updatedAt` 倒序 |

### 3.3 详情

#### GET `/api/v1/gov/calc-params/{id}`

### 3.4 审核人候选

#### GET `/api/v1/gov/calc-params/auditors`

复用平台级口径审核池（与 `GET /gov/metrics/auditors` 同构同数据），返回：

```json
[{ "userId": 1, "username": "admin", "name": "admin", "deptName": "测试部门" }]
```

### 3.5 写操作（一律交叉审核，与 §2.3a 同链路）

| 接口 | 语义 | 请求体 |
|---|---|---|
| `POST /api/v1/gov/calc-params/apply` | 提交「新增计算参数」审核（**不直接落库**，通过后自动落库；不推 OM） | `{ "param": GovCalcParam, "auditorUserIds": integer[] }` |
| `PUT /api/v1/gov/calc-params/{id}/apply` | 提交「修改计算参数」审核工单 | 同上（target 含修改后全量值） |
| `DELETE /api/v1/gov/calc-params/{id}/apply` | 提交「删除计算参数」审核工单 | `{ "auditorUserIds": integer[] }`（兼容空 body → 42201） |

- **响应 `data`**：`TicketView`（`bizType='CALC_PARAM'`），前端可引导跳工单详情看会签进度
- 校验：`title` / `paramName` 必填（≤200 字）、参数名全局唯一（UK 查重）、`dsId` 传了须存在且未删除
- payload `before` / `target` 存**全量快照**——审计页可做字段级「变更前 → 变更后」对比
- 审计 action：`CALC_PARAM_CREATE` / `CALC_PARAM_CHANGE` / `CALC_PARAM_DELETE`（`biz_type='CALC_PARAM'`，审计页「功能模块」筛选自动多一项）

**错误码**：`40301` 无 `governance` 权限；`40901` 计算参数 / 数据源不存在；`42201` 标题或参数名缺失超长 / 已存在 / 未勾审核人 / 审核人不在口径审核池或含本人。

### 3.6 与指标口径台账的边界（重要）

| 项 | 约定 |
|---|---|
| 独立性 | 两模块**相互独立**：计算参数不挂 metric_id、指标删除不连带删参数、参数不推 OM |
| 审核流 | 共用平台级口径审核池（`kind=CALIBER`），但工单类型独立（`CALIBER` / `CALC_PARAM`），工单列表与审计「功能模块」筛选可区分 |
| 串联 | 现阶段不做串联；后续若要挂到指标下（构成关系 a+b+c=指标），服务端只需加列与级联查询，契约再评估 |
