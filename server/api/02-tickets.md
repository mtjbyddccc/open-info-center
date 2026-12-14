# 02 · 工单域接口契约

> **版本** V1.6 ｜ **日期** 2026-12-07
> **覆盖**：判定预检 1 + 工单 10 = **11 个接口**（`GET /tickets?scope=pending` 承载待审列表，不单设接口）。字段名以 `db/migration/V4__ticket_domain.sql` 为准（camelCase 为响应键名）。
> **状态机**：`DRAFT→PENDING→APPROVED→EXECUTING→SUCCESS/FAILED`，`PENDING→REJECTED/CANCELED`、`APPROVED→CANCELED`、`FAILED→PENDING`（重新提审）、**`FAILED→EXECUTING`（失败重试，V1.2 新增，无需重新审批）**。非法流转一律 `40902`。
> **实现状态（2026-11-24）**：✅ 本域 11 个接口**已全部实现**。V1.2 变更：① D14 语句放行名单增加平台级总开关（**默认关闭，所有变更语句一律走审批**）；② 执行失败（FAILED）后提交人可直接重试，无需重新审批；③ 语句判定新增 `whereNotApplicable`（INSERT 本无 WHERE 子句，属正常形态）。**V1.3 变更：新增表级安全分级集成 —— 语句判定与工单详情下发 `securityLevel`；命中敏感表 L3/L4 时审批要求就高提升；跨中心成员查询 L2+ 敏感表被拦截（见 [05-admin §7](05-admin.md#7-敏感表分级v13-新增)）。** **V1.4 变更（2026-11-25）：① assess / submit 新增 `multiStatement` + `delimiter` 多语句开关（不勾 = 整段单语句，勾上按自定义分隔符切分），见 [§2](#2-判定预检) 请求体；② `resubmit` 新增可选请求体 —— 可携带修正后的 SQL 整单重判（SQL 写错场景无需弃单重提），同时可修正标题 / 原因 / 审核人，见 [§8.2](#82-重新提审)。** **V1.5 变更（2026-12-01，V16）：工单域新增两种业务类型——`OPS`（运维操作报备，审批通过即归档 `ops_operation_log`，无执行环节）与 `CALIBER`（指标口径交叉审核，审批通过后系统自动落库 + 推 OpenMetadata，无执行环节；工单提交入口在 [06-ops-gov §1.2 / §2.3a](06-ops-gov.md)，不在本域）。工单列表 / 详情的 `bizType` 取值扩展，`sqls` 对 OPS/CALIBER 恒为空。** **V1.6 变更（2026-12-07，V21）：变更工单新增草稿功能——保存后停留在 `DRAFT` 态可随时回来编辑（[§3.3](#33-草稿v21)），提交草稿时才跑判定链路 + 校验审核人；工单详情新增 `draftPayload` 字段（仅 DRAFT 态有值）。**

---

## 目录

- [1. 范围与模型红线](#1-范围与模型红线)
- [2. 判定预检](#2-判定预检)
- [3. 提交工单](#3-提交工单)
  - [3.1 提单前选审核人](#31-提单前选审核人)
  - [3.3 草稿（V21）](#33-草稿v21)
- [4. 工单列表](#4-工单列表)
- [5. 工单详情](#5-工单详情)
- [6. 审批](#6-审批)
- [7. 取消工单](#7-取消工单)
- [8. 提交人触发执行 / 重新提审 / 撤销放行](#8-提交人触发执行--重新提审--撤销放行)
- [9. 工单流转时间线](#9-工单流转时间线)
- [10. FR 对照](#10-fr-对照)

---

## 1. 范围与模型红线

| 红线 | 本域体现 |
|---|---|
| **服务端重做解析** | `assess` 与 `submit` 请求体**不收**任何等级 / 可写集合 / 危险项字段；响应中的判定结论全部由服务端独立计算 |
| **判定结果快照** | 提交时写入 `ticket.stmtClass / minApprovers / requireOwner / dangerSnapshot`，之后规则改动不影响已提工单 |
| **会签是硬约束** | 放行条件恒为 `approved_count == approver_count`；任一驳回即终态，其余审批人转 `SKIPPED` |
| **审批 ≠ 执行** | 全部通过只到 `APPROVED`；由提交人点「立即执行」才转 `EXECUTING` |
| **工单通过 = 进放行名单** | `APPROVED` 且未撤销的工单，其 `ticketSql.stmtHash` 即提交人后续免审依据（D14） |
| **自审禁止** | 提交时服务端剔除提交人本人；勾选中若混入提交人返回 `42202` |
| **免审批仍建单** | `minApprovers=0`（L1 开发测试库的普通语句）时提交直接 `APPROVED`，工单照建、审计照写 |

---

## 2. 判定预检

### POST `/api/v1/tickets/assess`

提交前预览判定结论（**不落库、不建工单**）。客户端建单页实时调用，渲染「等级 / 危险项 / 可写集合 / 建议审核人数」面板。

- 权限点：`submit`
- 幂等：纯计算，无副作用

**请求体**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `dsId` | integer | ✔ | 目标数据源 ID（用于取 tier 与授权闸门预检） |
| `sql` | string | ✔ | SQL 文本。**多语句形态由 `multiStatement`/`delimiter` 决定（V1.4）** |
| `multiStatement` | boolean | — | **V1.4 新增**：多语句开关，默认 `false`。false = 整段按**单条语句**判定，文本中的分号不作为分隔符；true = 按 `delimiter` 切分逐条判定 |
| `delimiter` | string | △ | **V1.4 新增**：多语句分隔符，`multiStatement=true` 时必填。1~8 个可见 ASCII 字符，不得含引号 / 反斜杠 / 注释符（违反 → `42201`）。缺省回退 `;` |

> **V1.4 多语句口径**：前端「多语句」勾选框勾上 → 出现分隔符输入框（必填）→ 请求带 `multiStatement=true + delimiter`；不勾 → 两个字段都不传，后端整段按单条判定。切分顺序 = **先按分隔符切割、后剥注释**（分隔符优先于 SQL 语法，语句内部的分号 / 注释符不被误伤）。预检与提交必须传同一组值，预检后修改分隔符须重新预检。

**响应 `data`（Assessment）**

| 字段 | 类型 | 说明 |
|---|---|---|
| `stmts` | [StmtAssessItem](#stmtassessitem)[] | 逐条语句判定 |
| `stmtCount` | integer | 语句条数（R4 阈值 10） |
| `stmtClass` | string | 整单语句类别（取最严）：`READ_ONLY` / `NORMAL` / `HIGH_RISK` |
| `minApprovers` | integer | 按矩阵得出的审批人数下限（0=免审批 / 1=单人 / ≥2=会签） |
| `requireOwner` | boolean | 是否必须含 1 名数据 Owner |
| `estAffectedRows` | integer\|null | 预估影响行数（EXPLAIN，取所有写语句最大值） |
| `estScanRows` | integer\|null | 预估扫描行数 |
| `isFullTable` | boolean | 是否全表变更 |
| `dangerRuleCodes` | string[] | 命中的规则码（R1~R8） |
| `whitelistHit` | boolean | **整单是否命中放行名单**。**V1.2 起放行名单平台级开关默认关闭，本字段恒为 false** |
| `writeCount` | integer | 变更语句条数（0 = 全部只读，提交接口会拒绝） |
| `securityLevel` | string\|null | **V1.3 新增**：整单命中的最高表级安全分级（`L1`~`L4`；未命中敏感表为 null） |

**StmtAssessItem**

| 字段 | 类型 | 说明 |
|---|---|---|
| `seqNo` | integer | 工单内序号 |
| `sqlText` | string | SQL 原文 |
| `statementType` | string | `SELECT` / `INSERT` / `UPDATE` / `DELETE` / `DDL` / `OTHER` |
| `stmtClass` | string | 本条语句类别 |
| `targetTable` | string | 写目标表（SELECT 取主表） |
| `readTables` | string[] | 涉及的其它表（JOIN） |
| `hasWhere` | boolean | 是否有 WHERE |
| `isTautology` | boolean | 谓词是否恒真 |
| `whereNotApplicable` | boolean | **V1.2 新增**：该语句类型本就没有 WHERE 子句（INSERT）——此时「无 WHERE」不构成危险提示，前端不应渲染「（无 WHERE 条件）」 |
| `securityLevel` | string\|null | **V1.3 新增**：本条命中的表级安全分级（`L1`~`L4`；未命中敏感表为 null）。前端在语句行旁展示等级徽章 |
| `estAffectedRows` | integer\|null | 本条预估影响行数 |
| `dangerRuleCodes` | string[] | 本条命中的规则码。**V1.3 起命中敏感表提升审批时整单会追加 `SEC_LEVEL_RISK`** |
| `whitelistHit` | boolean | 本条模板是否已放行。**V1.2 起恒为 false（放行名单总开关默认关闭）** |

**失败语义**

| HTTP | code | 场景 |
|---|---|---|
| 422 | 42201 | SQL 为空 / 超 10 条语句 |
| 422 | 42203 | 命中 BLOCK 类规则（R7 存储过程 / 动态 SQL）——**提示改写，不进工单** |
| 403 | 40302 | 对该数据源无 `can_submit` 授权 |

**判定链路顺序**（服务端内部，与 [03-审批策略域.md §2](../../doc/db_design/03-审批策略域.md) 一致）：授权闸门 → 解析 → 高危判定 → **放行名单（受平台级总开关控制，默认跳过）** → 查矩阵 → **敏感表就高提升（V1.3）**。解析失败 / `sp_` / 动态 SQL 一律 fail-safe 判 `HIGH_RISK`。

> **V1.2 放行名单口径**：D14 放行机制代码保留，但受平台级配置（默认 `false`）与库级 `ds_datasource.is_stmt_whitelist_enabled` 双开关控制；总开关关闭时判定链路直接跳过放行查询，所有变更语句按矩阵走审批。历史已产生的放行资格是查表实时计算的，关闭即刻失效。
>
> **V1.3 敏感表提升口径**（《数据安全项目分级机制》）：逐条写语句查 `sec_table_level`（表级为主，未命中按库）；**本中心成员**（登录人 `center_name` 与记录一致）命中 L3 → 整单 `minApprovers = max(矩阵值, 1)`（不强制 Owner）、L4 → `max(矩阵值, 2)` 且 `requireOwner=true`；**跨中心成员**命中 L2 视同 L3（工单必经）。表级只升不降。详见 [05-admin §7.0](05-admin.md#71-分页查询)。

---

## 3. 提交工单

### POST `/api/v1/tickets`

权限点：`submit`。服务端完整重跑判定链路（不信任客户端预检结果），生成 `DRAFT` → 校验审批人数 → `PENDING`（或免审批直接 `APPROVED`）。

**请求体**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `dsId` | integer | ✔ | 目标数据源 |
| `title` | string(255) | ✔ | 工单标题 |
| `reason` | string(1024) | ✔ | 变更原因（驳回归因时审批人会对照） |
| `sql` | string | ✔ | SQL 文本（变更与只读可混合；提交时只校验**至少 1 条变更语句**）。多语句形态由 `multiStatement`/`delimiter` 决定 |
| `multiStatement` | boolean | — | **V1.4 新增**：多语句开关，默认 `false`，语义同 [§2](#2-判定预检)。**必须与预检时传同一值**，否则判定结论与预检不一致 |
| `delimiter` | string | △ | **V1.4 新增**：多语句分隔符，`multiStatement=true` 时必填，与预检一致 |
| `auditorUserIds` | integer[] | ✔ | 勾选的审核人（≥ `minApprovers`；含提交人本人 → `42202`） |
| `expectExecAt` | string\|null | — | 期望执行时间 `yyyy-MM-dd HH:mm:ss`（P1 定时执行预留） |

**服务端动作顺序**

1. 授权闸门：`sys_user_ds_grant` 校验 `can_submit=1` 且数据源 `ENABLED`（不过 → `40302`）
2. 判定链路（同 [§2](#2-判定预检)）→ 得 `stmtClass / minApprovers / requireOwner / whitelistHit`
3. 审批人数校验：`auditorUserIds.length ≥ minApprovers`；`requireOwner=1` 时至少 1 名 `OWNER`（不过 → `42202`，msg 指明缺人还是缺 Owner）
4. 写 `ticket`（判定快照 + `submittedAt=NOW(3)`）+ `ticket_sql`（逐条：`stmtTemplate / stmtHash / targetTable / judgeDetail / dangerRuleCodes`）
5. 写 `ticket_approver`（每人 `PENDING`，`auditorKind` 从 `ds_auditor` 带出）
6. `whitelistHit=true` 或 `minApprovers=0` → 状态直接 `APPROVED`（`approvedAt=NOW(3)`）。**V1.2 起 `whitelistHit` 恒为 false，仅矩阵 `minApprovers=0`（L1 开发测试库的普通语句）触发免审批直批；V1.3 起命中敏感表 L3/L4 时 `minApprovers` 已就高提升**
7. 写 `audit_change_log(category='TICKET', action='SUBMIT')`；企微通知审核人（`notify_auditors=1` 时）

**响应 `data`（TicketView）**：见 [§5 工单详情](#5-工单详情)。

**失败语义**

| HTTP | code | 场景 |
|---|---|---|
| 422 | 42201 | 标题 / 理由 / SQL 为空等参数问题 |
| 422 | 42202 | 无变更语句 / 审核人数不足 / 缺 Owner / 勾了提交人本人 |
| 422 | 42203 | 命中 BLOCK 类规则（R7），禁止提交 |
| 403 | 40302 | 数据源未授权或已停用 |
| 429 | 42901 | 30 秒内重复提交同一 SQL |

---

### 3.1 提单前选审核人

#### GET `/api/v1/datasources/{dsId}/auditors`

返回该数据源的**候选审核人池**（`ds_auditor` 中 `is_active=1`），供建单页勾选。排除当前登录人（自审禁止）。

权限点：`submit`。

**响应 `data`**

| 字段 | 类型 | 说明 |
|---|---|---|
| `minApprovers` | integer | 该库 `tier × stmtClass` 对应的下限（按当前登录人预选的语句类别给出；语句未定时返回 `NORMAL` 行的值） |
| `requireOwner` | boolean | 是否必须含 Owner |
| `whitelistEnabled` | boolean | **V1.2 起实际口径为「平台总开关 && 该库 `is_stmt_whitelist_enabled`」**；总开关默认关闭，本字段恒为 false（前端提示「本库已关停放行，全部语句需审批」） |
| `auditors` | [AuditorOption](#auditoroption)[] | 候选池 |

**AuditorOption**

| 字段 | 类型 | 说明 |
|---|---|---|
| `userId` | integer | `sys_user.id` |
| `name` | string | 姓名 |
| `deptName` | string\|null | 部门 |
| `auditorKind` | string | `AUDITOR` / `OWNER` |

> 候选池人数不足 `minApprovers` 时接口**正常返回**（不报错），由前端按 FR 提示「该库审核人不足 N 人，请联系管理员」——不做静默降级（[06 域 §5 结论](../../doc/db_design/06-通用规范与流程.md)）。

---

### 3.3 草稿（V21）

变更工单（`bizType='CHANGE'`）支持保存草稿：保存后停留在 `DRAFT` 态，可随时回来继续编辑，编辑完提交才走判定链路与审核人校验。

**设计口径**：

- **草稿只存原始内容**（标题 / 原因 / SQL 原文，落 `ticket.draft_payload`），**不跑判定、不写 `ticket_sql` / `ticket_approver` / 判定快照** —— SQL 写一半也能保存；
- **提交草稿时**才完整重跑判定链路（同 [§3](#3-提交工单) 红线：服务端重做解析）+ 审核人四条规则校验 + `DRAFT→PENDING`（免审批直接 `APPROVED`）；
- 草稿仅创建人本人可见 / 可编辑 / 可删除（`DRAFT` 工单不进他人待审列表）；
- 列表照常按 `status=DRAFT` 过滤，即在「我的工单」里能查到草稿。

#### POST `/api/v1/tickets/drafts`（新建草稿）

权限点：`submit`。

**请求体（DraftSaveRequest）**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `dsId` | integer | ✔ | 目标数据源（须 ENABLED 且有 `can_submit` 授权） |
| `title` | string(255) | — | 标题，空则存「未命名草稿」 |
| `reason` | string(1024) | — | 变更原因 |
| `sql` | string | — | SQL 原文（可以是写一半的内容，**不做解析校验**） |
| `multiStatement` / `delimiter` | | — | 多语句参数，随草稿原样保存，提交时才生效 |
| `expectExecAt` | string\|null | — | 期望执行时间 |

**响应 `data`**：`TicketView`（`status='DRAFT'`，`draftPayload` 为草稿原文）。

#### PUT `/api/v1/tickets/{ticketNo}/draft`（编辑草稿）

权限点：`submit`。仅草稿创建人本人；请求体同上。守卫 `DRAFT`（工单已提交后编辑 → `40902`）。

#### POST `/api/v1/tickets/{ticketNo}/submit-draft`（提交草稿）

权限点：`submit`。仅草稿创建人本人，且工单处于 `DRAFT`。

**请求体**：与 [§3 提交工单](#3-提交工单) 同构且**全部字段可选** —— 传了以提交体为准（编辑后最新值），未传回退草稿原文（支持在列表上直接点提交）。`auditorUserIds` 在此处生效（草稿阶段未选，提交时必传，除非免审批）。

**服务端动作**：授权闸门 → 判定链路 → 审核人校验 → 判定快照 + `ticket_sql` + `ticket_approver` 写回 → `DRAFT→PENDING`（免审批 `APPROVED`）→ 写 `audit_change_log(action='SUBMIT', from=DRAFT)`。

**失败语义**

| HTTP | code | 场景 |
|---|---|---|
| 403 | 40301 | 非草稿创建人 |
| 409 | 40902 | 不在 `DRAFT` 态（已提交 / 已删除） |
| 422 | 42201 | 草稿内无 SQL / 分隔符非法 |
| 422 | 42202 | 无变更语句 / 审核人数不足 / 缺 Owner / 含本人 |
| 429 | 42901 | 30 秒内重复提交相同 SQL |

#### DELETE `/api/v1/tickets/{ticketNo}/draft`（删除草稿）

权限点：`submit`。仅草稿创建人本人，且工单处于 `DRAFT`。物理删除（工单未进过审批链路），先写 `audit_change_log(action='DELETE')` 再删。**响应 `data` 为 `null`**。

---

## 4. 工单列表

### GET `/api/v1/tickets`

**查询参数**

| 参数 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `scope` | string | — | `mine`（默认，我提交的）/ `pending`（待我审核）/ `all`（审核人与管理员可见全部） |
| `status` | string | — | 按 `TicketStatus` 过滤，多值逗号分隔 |
| `dsId` | integer | — | 按数据源过滤 |
| `bizType` | string | — | `CHANGE` / `EXPORT` / `OPS`（运维报备）/ `CALIBER`（口径审核，V16） |
| `page` / `size` | integer | — | 分页，默认 `page=1, size=20` |

**鉴权**：登录即可（不用 `approve` 权限点——提交人要看自己的单）；`scope=all` 需 `approve`，否则 `40301`。

**响应 `data`（PageResult\<TicketListItem\>）**

| 字段 | 类型 | 说明 |
|---|---|---|
| `records[].ticketNo` | string | `T + yyyyMMdd + 6 位序号` |
| `records[].bizType` | string | `CHANGE` / `EXPORT` / `OPS` / `CALIBER` |
| `records[].title` | string | |
| `records[].dsName` | string | 快照 |
| `records[].submitterName` | string | 快照 |
| `records[].status` | string | `TicketStatus` |
| `records[].stmtClass` | string | 判定快照 |
| `records[].approverCount` | integer | 勾选人数 |
| `records[].approvedCount` | integer | 已通过 |
| `records[].rejectedCount` | integer | 已驳回 |
| `records[].myApprovalStatus` | string\|null | 当前登录人在此单上的 `ApproverStatus`（非审批人时省略） |
| `records[].createdAt` | string | |
| `total` / `page` / `size` | | 分页元信息 |

---

## 5. 工单详情

### GET `/api/v1/tickets/{ticketNo}`

**鉴权**：提交人、被勾选审批人、`approve` 权限持有者之外 → `40301`。

**响应 `data`（TicketView）**

| 字段 | 类型 | 说明 |
|---|---|---|
| `ticketNo` | string | |
| `bizType` | string | `CHANGE` / `EXPORT` / `OPS`（运维报备，无执行环节）/ `CALIBER`（口径审核，V16，无执行环节——通过后自动落库并推 OM） |
| `dsId` / `dsName` / `dbType` | | 快照 |
| `title` / `reason` | string | |
| `status` | string | `TicketStatus` |
| `submitter` | object | `{ userId, name, deptName }` |
| `stmtClass` | string | 判定快照 |
| `minApprovers` / `requireOwner` | | 判定快照 |
| `estAffectedRows` / `estScanRows` / `isFullTable` | | 判定快照 |
| `dangerSnapshot` | object | 判定明细快照（服务端判定内核输出原样） |
| `exportPayload` | object\|null | 仅 `bizType='EXPORT'`：`{ tableName, columns[], rowCount, filter }` |
| `opsPayload` | object\|null | **V1.7 新增**：申请内容快照（`ticket.ops_payload` 解析后），仅 `OPS` / `CALIBER` / `CALC_PARAM` 工单有值。`CALIBER`：`{ op(CREATE/UPDATE/DELETE), metricName, before, after, target, deleteSnapshot }`，工单页据此渲染字段级「变更前 → 变更后」，审核人审批前即可看到口径内容；`CALC_PARAM`：`{ op, paramName, before, target, deleteSnapshot }`；`OPS`：`{ opTitle, opDesc, opSql, opTime, relatedTickets, ip }` |
| `draftPayload` | object\|null | **V1.6 新增**：草稿原文 `{ sql, multiStatement, delimiter }`，**仅 `status='DRAFT'` 有值**（编辑回显用）；提交后接口不再下发（库中保留作溯源） |
| `expectExecAt` | string\|null | |
| `submittedAt` / `approvedAt` / `executedAt` | string\|null | |
| `execBatchNo` | integer | 重试递增批次 |
| `revokedAt` / `revokedBy` | string\|integer\|null | 放行撤销标记（非空 = 放行已失效） |
| `errorMsg` | string\|null | 执行失败原因 / DDL 断点 |
| `approvers` | [ApproverItem](#approveritem)[] | 会签进度 |
| `sqls` | [TicketSqlItem](#ticketsqlitem)[] | 语句明细 + 执行结果 |
| `createdAt` / `updatedAt` | string | |

**ApproverItem**

| 字段 | 类型 | 说明 |
|---|---|---|
| `userId` / `name` / `deptName` | | 快照 |
| `auditorKind` | string | `AUDITOR` / `OWNER` |
| `seqNo` | integer | 勾选顺序 |
| `status` | string | `ApproverStatus` |
| `opinion` | string\|null | 审批意见（驳回必填） |
| `rejectReasonCode` | string\|null | `SCOPE_TOO_LARGE` / `REASON_INSUFFICIENT` / `TIMING_UNSUITABLE` / `USE_SCRIPT` / `OTHER` |
| `actedAt` | string\|null | |

**TicketSqlItem**

| 字段 | 类型 | 说明 |
|---|---|---|
| `seqNo` | integer | 执行顺序 |
| `sqlText` | string | SQL 全文 |
| `stmtTemplate` | string | 归一化模板（字面量→`?`，表名列名保留小写） |
| `statementType` / `stmtClass` | string | 判定快照 |
| `targetTable` | string | 与授权表名对齐 |
| `hasWhere` / `isTautology` | boolean | |
| `whereNotApplicable` | boolean | **V1.2 新增**：INSERT 等本无 WHERE 子句的语句为 true，此时「无 WHERE」不构成危险提示 |
| `securityLevel` | string\|null | **V1.3 新增**：提交时命中的表级安全分级快照（`L1`~`L4`；未命中敏感表为 null），从 `ticket_sql.judge_detail` 还原 |
| `estAffectedRows` / `estScanRows` | integer\|null | |
| `dangerRuleCodes` | string[] | 如 `["R1","R3"]` |
| `execStatus` | string | `ExecStatus` |
| `affectedRows` | integer\|null | 实际影响行数 |
| `errorCode` / `errorMsg` | string\|null | |
| `executedAt` | string\|null | |
| `durationMs` | integer\|null | |

---

## 6. 审批

### POST `/api/v1/tickets/{ticketNo}/approve`

权限点：`approve`。会签动作：通过或驳回。**驳回即终态**（工单转 `REJECTED`，其余 `PENDING` 审批人全部转 `SKIPPED`）。

**请求体**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `decision` | string | ✔ | `APPROVED` / `REJECTED` |
| `opinion` | string(1024) | △ | 驳回时**必填**（FR-4.10） |
| `rejectReasonCode` | string | △ | 驳回时必填，取值见 ApproverItem |

**服务端动作**

1. 校验当前登录人是该单 `ticket_approver` 之一且 `status='PENDING'`（否 → `40301` / `40902`）
2. 行级守卫更新 `ticket_approver`（`opinion / rejectReasonCode / actedAt=NOW(3)`）
3. 计数回写 `ticket.approvedCount / rejectedCount`
4. `decision=REJECTED`：工单 `PENDING→REJECTED` + 其余审批人 `SKIPPED`
5. `decision=APPROVED` 且 `approvedCount == approverCount`：工单 `PENDING→APPROVED`（该单全部 `ticketSql` 即构成提交人的放行条目，D14；**V1.2 起放行名单总开关默认关闭，条目仍随工单记录但不产生免审效果**）
6. 写 `audit_change_log(category='TICKET', action='APPROVE'/'REJECT'/'SKIP')`；企微通知剩余审核人与提交人

**响应 `data`**：最新 `TicketView`。

| HTTP | code | 场景 |
|---|---|---|
| 403 | 40301 | 不是本单审批人 |
| 409 | 40902 | 工单不在 `PENDING` / 本人已审过 / 会签已终止 |
| 422 | 42201 | 驳回未填意见或归因 |

---

## 7. 取消工单

### POST `/api/v1/tickets/{ticketNo}/cancel`

权限点：`submit`。仅提交人本人，且工单处于 `PENDING` 或 `APPROVED`。

**请求体**：无（空对象亦可）。

**服务端动作**：状态守卫流转 → 写 `audit_change_log(action='CANCEL')` → 企微通知审核人。
取消 `APPROVED` 的工单**不回收已产生的放行资格以外的任何东西**——该单若已 `APPROVED`，其放行条目随 `status` 离开名单（放行只认 `APPROVED`/`SUCCESS`）。

**响应 `data`**：最新 `TicketView`。

| HTTP | code | 场景 |
|---|---|---|
| 403 | 40301 | 非提交人 |
| 409 | 40902 | 状态为 `EXECUTING` 及之后（`SUCCESS/FAILED/REJECTED/CANCELED` 均不可取消） |

---

## 8. 提交人触发执行 / 重新提审 / 撤销放行

### 8.1 执行

#### POST `/api/v1/tickets/{ticketNo}/execute`

权限点：`submit`。**仅提交人本人**，且工单处于 `APPROVED` **或 `FAILED`**。

**V1.2 失败重试语义**：工单处于 `FAILED` 时提交人可直接再次执行——凭证未配置、目标库临时不可达等环境问题修复后重跑即可，**无需重新走一轮会签**。重试前服务端自动清空上一轮逐条执行结果（`ticket_sql.exec_*` 复位），`execBatchNo` 继续递增（重试次数可审计）。重新提审（[8.2](#82-重新提审)）仍保留，作为想重走会签的可选路径。

**服务端动作**（Executor）

1. 状态守卫 `APPROVED→EXECUTING`（或 `FAILED→EXECUTING`，V1.2），`execBatchNo++`；来自 `FAILED` 时先清空上轮 `ticket_sql` 执行结果
2. 同数据源 FIFO 串行（`idx_ds_status` 取队列，锁该 ds 执行槽）；已有工单在执行 → 本单排队，接口同步返回 `EXECUTING` 态即可（排队进度走轮询，见下）
3. 纯 DML → 单事务，任一失败整体回滚、其余 `SKIPPED`；含 DDL → 逐条执行、失败即停、后续 `SKIPPED`、断点记 `ticket.errorMsg`
4. 逐条回写 `ticket_sql.exec_status / affected_rows / error_code / error_msg / executed_at / duration_ms`
5. 终态：全部成功 → `SUCCESS`；有失败 → `FAILED`
6. 写 `audit_change_log(action='EXECUTE'/'EXEC_SUCCESS'/'EXEC_FAIL')`（来自 FAILED 时 detail 注明「失败后重试执行（无需重新审批）」）；企微通知提交人与审核人

**响应 `data`**：最新 `TicketView`。工单**不会在本次 HTTP 响应里等待执行完成**——若同步执行很快（毫秒级 DML）则直接返回终态，否则返回 `EXECUTING`，客户端轮询 `GET /tickets/{ticketNo}`。

| HTTP | code | 场景 |
|---|---|---|
| 403 | 40301 | 非提交人 |
| 409 | 40902 | 不在 `APPROVED` / `FAILED` 态（`EXECUTING/SUCCESS/REJECTED/CANCELED/PENDING/DRAFT` 均不可执行）；**OPS / CALIBER 工单无执行环节，审批通过后系统已自动完成归档/落库（固定 40902 拦截）** |

### 8.2 重新提审

#### POST `/api/v1/tickets/{ticketNo}/resubmit`

权限点：`submit`。仅提交人，且工单处于 `FAILED`。

**请求体（V1.4，全部字段可选）**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `sql` | string | — | 修正后的 SQL。**传了就走「改语句」路径**：服务端重跑判定（同 §2），审批人数按新判定校验，并把新的判定快照与逐条语句写回 |
| `multiStatement` | boolean | — | 多语句开关，语义同 §2；`sql` 变更时须与预检一致 |
| `delimiter` | string\|null | — | 多语句分隔符，`multiStatement=true` 时必填（违反 → `42201`） |
| `title` | string(255) | — | 新标题，不传则沿用原值 |
| `reason` | string(1024) | — | 新原因，不传则沿用原值 |
| `auditorUserIds` | integer[] | — | 全量替换审核人。**改了语句却没传**时沿用现有名单，但按新判定校验，人数不足直接 `42202` |

> 只传空对象 `{}` = 旧行为：原语句重走一轮会签，内容一字不改。

**改语句（带 `sql`）时的服务端动作**：

1. 状态守卫 `FAILED→PENDING`（行级守卫防并发），同时**判定快照整体替换**：新 SQL 重跑判定链路（含敏感表就高提升），`stmtClass / minApprovers / requireOwner / estAffectedRows / estScanRows / isFullTable / dangerSnapshot` 以新结论为准 —— **改后的 SQL 可能更危险，审批要求只按新结论，不继承旧的**
2. `ticket_sql` **整单重建**（条数可能增减，逐条对位会更新会残留或串位）：新模板 / 新 hash / 新敏感分级快照；**旧语句先摘成摘要写进审计 detail**（`ticket_sql` 一重建旧 SQL 就查不到了）
3. `ticket_approver` **全删重写**（按新名单）；新 SQL 落入 `minApprovers=0` 免审批档时直接 `APPROVED`
4. `title` / `reason` 传了才更新，不传沿用原值
5. 写 `audit_change_log(action='RESUBMIT')`，detail 含新旧语句摘要与新判定结论（`minApprovers` / 是否需 Owner）
6. 30 秒防重冷却与 submit 同口径：**冷却只在真正落库成功后才记录**（早先「进方法就记」会让用户补选审核人后撞上自己失败尝试留下的窗口）

**不改语句（不带 `sql`）时的服务端动作**（旧行为）：`FAILED→PENDING`，`approvedCount/rejectedCount` 清零，全部 `ticket_approver` 重置 `PENDING`（`auditorUserIds` 也传了则整批重建）；`ticket_sql` 的 `exec_*` 清空。**`execBatchNo` 保留累计值**（重试次数是可审计事实）。

**失败语义**

| HTTP | code | 场景 |
|---|---|---|
| 403 | 40301 | 非提交人 |
| 409 | 40902 | 不在 `FAILED` 态 |
| 422 | 42201 | 分隔符非法 |
| 422 | 42202 | 新判定人数不足 / 纯只读语句 / 含本人 / 不在候选池 / 缺 Owner |
| 429 | 42901 | 30 秒内重复提交相同 SQL |

> **V1.2 定位变化**：8.1 已支持 FAILED 直接重试（无需重新审批），本接口降级为「想重走一轮完整会签」的可选路径。**V1.4 再升级**：失败原因是 SQL 写错时，修正语句后走本接口直接重审（工单号与流转历史不断，不必弃单重提）。前端两个按钮并存：「重新执行」走 8.1，「重新提审」走本接口（弹窗可改 SQL + 重选审核人）。

**响应 `data`**：最新 `TicketView`。

### 8.3 撤销语句放行

#### POST `/api/v1/tickets/{ticketNo}/revoke-whitelist`

权限点：`cfg`（管理员专属，[01 域 §2](../../doc/db_design/01-用户与权限域.md) 权限枚举「撤销语句放行」）。

**请求体**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `reason` | string(255) | — | 撤销原因（写审计 `detail`） |

**服务端动作**：`UPDATE ticket SET revoked_at=NOW(3), revoked_by=? WHERE id=? AND revoked_at IS NULL`；**不改变 status**；写 `audit_change_log(category='TICKET', action='REVOKE')`。已撤销过则幂等成功。

**响应 `data`**：最新 `TicketView`（重点字段 `revokedAt / revokedBy`）。

> **语义**：撤销后，该提交人再提交同模板语句时放行名单查不到 → 重新走审批。已 `SUCCESS` 的工单同样可撤（防止「批过一次长期能跑」失控），撤销的是**放行资格**而非工单本身。
>
> **V1.2 说明**：放行名单总开关默认关闭期间，不存在生效的放行条目，本接口调用为幂等空操作（仍写审计留痕）。接口保留，将来重新启用 D14 时恢复原有语义。

---

## 9. 工单流转时间线

### GET `/api/v1/tickets/{ticketNo}/flow`

工单详情页时间线。数据源为 `audit_change_log`（`category='TICKET'`），按 `seq_no` 排序——**无需 JOIN**（原 `ticket_flow` 已并入审计表，D15）。

**鉴权**：同 [§5 详情](#5-工单详情)。

**响应 `data`（FlowItem[]）**

| 字段 | 类型 | 说明 |
|---|---|---|
| `seqNo` | integer | 工单内流水号 |
| `eventTime` | string | `yyyy-MM-dd HH:mm:ss` |
| `action` | string | `SUBMIT` / `RESUBMIT` / `APPROVE` / `REJECT` / `SKIP` / `CANCEL` / `EXECUTE` / `EXEC_SUCCESS` / `EXEC_FAIL` / `REVOKE` |
| `operatorName` | string\|null | 系统动作时为 `null`（`operatorRole='SYSTEM'`） |
| `operatorRole` | string | `USER` / `AUDITOR` / `ADMIN` / `SYSTEM` |
| `fromValue` / `toValue` | string\|null | 状态迁移（如 `PENDING` → `APPROVED`；`REVOKE` 恒为 `APPROVED→APPROVED`） |
| `detail` | string\|null | 审批意见 / 驳回原因 / 撤销理由 |
| `extra` | object\|null | 扩展明细 |

---

## 10. FR 对照

| 接口 | 需求编号 |
|---|---|
| `POST /tickets/assess` | FR-4.2（预检展示：语句类型 / 可写集合估计 / 危险项 / 预估等级） |
| `POST /tickets` | FR-4.1（工单内容）、FR-4.3（高危二次确认，前端）、FR-4.17（选审核人） |
| `POST /tickets/drafts` 等（§3.3，V21） | 草稿：未提交审核可保存、可回来继续编辑、在变更工单列表按 `status=DRAFT` 可查 |
| `GET /datasources/{dsId}/auditors` | FR-6.3（候选池 ≥1 人）、FR-4.17 |
| `GET /tickets` | FR-4.1 列表、会签进度角标 |
| `GET /tickets/{ticketNo}` | FR-4.2（判定快照展示）、FR-4.17（会签进度）、执行结果逐条影响行数 |
| `POST /tickets/{ticketNo}/approve` | FR-4.9（分级审批下限）、FR-4.10（意见必填）、FR-4.17（会签全通过/任一驳回终态）、FR-4.8（驳回归因） |
| `POST /tickets/{ticketNo}/cancel` | FR-4.18（执行前取消） |
| `POST /tickets/{ticketNo}/execute` | FR-4.12（提交人点击执行）、FR-4.14（同库串行）、FR-4.15（失败记断点）；V1.2 起支持 FAILED 直接重试；V1.5 起 OPS / CALIBER 工单固定 40902 拦截（无执行环节） |
| `POST /tickets/{ticketNo}/resubmit` | FR-4.15（修正后重新提审，会签重置） |
| `POST /tickets/{ticketNo}/revoke-whitelist` | D14 撤销放行（[db_design README §4.2 第 1 条](../../doc/db_design/README.md)） |
| `GET /tickets/{ticketNo}/flow` | FR-5.1（工单全生命周期留痕）、D15（流转日志并入审计表） |
