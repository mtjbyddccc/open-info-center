# InfoCenter 接口文档（Phase 2 扩展）

> **版本** V1.4 ｜ **日期** 2026-12-01 ｜ **状态** 已全部实现（Phase 1 全部 + Phase 2 各域 + 管理台 22 接口；各文件头部有逐域实现说明）
> **认证已切换**：账号密码登录（`POST /auth/login`，BCrypt 比对共享表 `sys_user.password`），
> 企微扫码链路（wecom/callback / exchange / dev-login）已于 2026-11-12 移除——见 [`openapi.yaml`](openapi.yaml)。
> **已实现接口**见 [`openapi.yaml`](openapi.yaml) + Swagger UI（`/swagger-ui.html`，local profile）。
> **V1.3 要点（2026-11-24）**：工单域支持 FAILED 直接重试；放行名单平台级总开关默认关闭；新增表级安全分级（`sec_table_level`，管理台 4 接口 + 查询跨中心拦截 + 审批就高提升），详见 [05-admin §7](05-admin.md#7-敏感表分级v13-新增) 与 [`../../doc/db_design/07-敏感表分级域.md`](../../doc/db_design/07-敏感表分级域.md)。

---

## 1. 本文覆盖什么

Phase 1 只打通了「登录 → 看到数据源」。Phase 2 要打通完整闭环：

```
工作台查询 → 变更提交（判定 + 快照） → 会签审批 → 提交人执行 → 审计留痕 → 管理台配置
```

| 模块 | 契约文件 | 接口数 | 对应表 |
|---|---|---|---|
| 判定预检（提交前预览等级） | [02-tickets.md](02-tickets.md) §2 | 1 | — （无落库） |
| 工单 / 审批 / 执行 / 放行撤销 | [02-tickets.md](02-tickets.md) §3~9 | 10 | `ticket` `ticket_sql` `ticket_approver` |
| 工作台查询（服务端代执行） | [03-query-export.md](03-query-export.md) §2 | 3 | `audit_query_log` |
| 导出管控 | [03-query-export.md](03-query-export.md) §3 | 3 | `audit_export_log` + `ticket(EXPORT)` |
| 审计检索 + 批量补报 | [04-audit.md](04-audit.md) | 4 | `audit_query_log` `audit_change_log` `audit_export_log` |
| 管理台（用户/角色/授权/数据源/审核人/策略矩阵/敏感表分级） | [05-admin.md](05-admin.md) | 22 | 15 张表全部 |
| 运维操作报备 + 指标口径台账 | [06-ops-gov.md](06-ops-gov.md) | 9 | `ops_operation_log` `gov_metric` |

> **实现进度（2026-12-01）**：✅ **50 个接口全部实现**（含 V14 运维审计 4 个 + V15 口径台账 6 个）——Phase 1 全部（login/refresh/logout/me/ping/datasources）+ 工单域 11 + 查询/导出域 6 + 审计 4 + 管理台 22（含 V1.3 敏感表分级 4 个，`AdminSecLevelController`）。各文件头部有逐域清单与实现差异说明。

> **每个接口都能对应到页面操作**：契约 → 页面 → 需求 FR 的对照见各文件末尾的 FR 对照表。

## 2. 与 Phase 1 契约的公共约定（沿用，不另立）

以下约定与 `api/openapi.yaml` info 段完全一致：

| 项 | 约定 |
|---|---|
| 前缀 | `/api/v1` |
| 鉴权 | `Authorization: Bearer <accessToken>`（免鉴权接口显式标注 `security: []`） |
| 响应包装 | `{code, msg, data}`；`code=0` 成功；失败时 `data` 整体省略（non_null） |
| 分页 | 请求 `?page=&size=`（page 从 1 起），响应 `PageResult{records, total, page, size}` |
| 时间 | `yyyy-MM-dd HH:mm:ss`（Jackson 全局格式，不带时区） |
| 枚举 | 字面值 = Java 枚举 `name()` = DDL 列注释（如 `stmt_class: HIGH_RISK`） |
| JSON 列 | 实体侧为 String（原文透传），契约里按 JSON 对象描述 |
| 错误码 | 沿用 15 个（40101~50000），见 Phase 1 契约 §错误码 |
| 版本强控 | 所有接口同 40304；`X-Client-Version` 头为令牌缺 `cv` claim 时的兜底 |

## 3. 全局约定：幂等键与并发

| 场景 | 机制 |
|---|---|
| 工单状态流转 | 服务端 `WHERE id=? AND status=<期望态>` 守卫，失败返回 `40902`（STATE_CONFLICT） |
| 审批并发 | `ticket_approver` 行级 `WHERE status='PENDING'` 守卫，重复审批返回 `40902` |
| 同库执行 | Executor 按 `ds_id` 取 FIFO 队列、串行执行；执行中重复点击返回 `40902` |
| 提交防重 | 同一用户同库同 SQL 文本 30 秒内重复提交返回 `42901`（TOO_MANY_REQUESTS） |

## 4. 模型 B 红线在 Phase 2 的落点

| 红线 | 契约体现 |
|---|---|
| 服务端重做解析 | `POST /tickets/assess` 与 `POST /tickets` 的响应**只含服务端判定结论**；请求体里不收任何「等级 / 可写集合」字段 |
| 凭证不下发 | 本文全部接口无 `secret_cipher` / 账号 / 口令字段；`DataSourceView`（Phase 1）已验证 |
| RW_EXEC 永不下发 | 执行结果只含行数 / 耗时 / 错误，不含任何连接信息 |
| 审计 append-only | 审计三表只有查询与上报接口，**无 UPDATE / DELETE** |

## 5. 文件清单

| 文件 | 内容 |
|---|---|
| [openapi.yaml](openapi.yaml) | Phase 1 已实现接口（保持不动，机器可读） |
| [02-tickets.md](02-tickets.md) | 判定预检 + 工单域（11 个接口） |
| [03-query-export.md](03-query-export.md) | 工作台查询 + 导出管控（6 个接口） |
| [04-audit.md](04-audit.md) | 审计检索 + 批量补报（4 个接口；导出上报与 03 §3.2 同接口不重复计） |
| [05-admin.md](05-admin.md) | 管理台（22 个接口，V1.3 含敏感表分级 4 个） |
| [06-ops-gov.md](06-ops-gov.md) | 运维操作报备（4）+ 指标口径台账与 OM 同步（5） |

> **格式说明**：Phase 2 各域契约用 **Markdown** 而非 YAML——字段表里能直接写「必填 / 取值 / 服务端动作 / 失败语义」，评审效率高于纯 YAML；待阶段 3 判定内核定稿后，再统一定义为 OpenAPI YAML（届时以本目录 md 为翻译底稿）。字段名 / 枚举字面值 / 错误码均已按 DDL 与 Java 枚举核对，可直接对照实现。

## 6. 接口总表（50 个；✅=已实现 ⏳=契约先行）

| # | 方法 | 路径 | 鉴权 | 权限点 | 状态 | 契约 |
|---|---|---|---|---|---|---|
| **判定预检** | | | | | |
| 1 | POST | `/api/v1/tickets/assess` | Bearer | `submit` | ✅ | [02 §2](02-tickets.md#2-判定预检) |
| **工单** | | | | | |
| 2 | POST | `/api/v1/tickets` | Bearer | `submit` | ✅ | [02 §3](02-tickets.md#3-提交工单) |
| 3 | GET | `/api/v1/tickets` | Bearer | — | ✅ | [02 §4](02-tickets.md#4-工单列表) |
| 4 | GET | `/api/v1/tickets/{ticketNo}` | Bearer | — | ✅ | [02 §5](02-tickets.md#5-工单详情) |
| 5 | POST | `/api/v1/tickets/{ticketNo}/approve` | Bearer | `approve` | ✅ | [02 §6](02-tickets.md#6-审批) |
| 6 | POST | `/api/v1/tickets/{ticketNo}/cancel` | Bearer | `submit` | ✅ | [02 §7](02-tickets.md#7-取消工单) |
| 7 | POST | `/api/v1/tickets/{ticketNo}/execute` | Bearer | `submit` | ✅ | [02 §8.1](02-tickets.md#81-执行) |
| 8 | POST | `/api/v1/tickets/{ticketNo}/resubmit` | Bearer | `submit` | ✅ | [02 §8.2](02-tickets.md#82-重新提审) |
| 9 | POST | `/api/v1/tickets/{ticketNo}/revoke-whitelist` | Bearer | `cfg`（ADMIN） | ✅ | [02 §8.3](02-tickets.md#83-撤销语句放行) |
| 10 | GET | `/api/v1/tickets/{ticketNo}/flow` | Bearer | — | ✅ | [02 §9](02-tickets.md#9-工单流转时间线) |
| 11 | GET | `/api/v1/datasources/{dsId}/auditors` | Bearer | `submit` | ✅ | [02 §3.1](02-tickets.md#31-提单前选审核人) |
| **查询执行** | | | | | |
| 12 | POST | `/api/v1/query/run` | Bearer | `wb` | ✅ | [03 §2.1](03-query-export.md#21-执行查询) |
| 13 | GET | `/api/v1/query/history` | Bearer | `wb` | ✅ | [03 §2.4](03-query-export.md#24-查询历史) |
| 14 | POST | `/api/v1/query/audit` | Bearer | `wb` | ✅ | [03 §2.5](03-query-export.md#25-查询审计上报) |
| **导出管控** | | | | | |
| 15 | POST | `/api/v1/exports/check` | Bearer | `export` | ✅ | [03 §3.1](03-query-export.md#31-导出前检查) |
| 16 | POST | `/api/v1/exports` | Bearer | `export` | ✅ | [03 §3.2](03-query-export.md#32-记录导出事件) |
| 17 | POST | `/api/v1/exports/tickets` | Bearer | `export` `submit` | ✅ | [03 §3.3](03-query-export.md#33-提交导出审批工单) |
| **审计** | | | | | |
| 18 | GET | `/api/v1/audit/query-logs` | Bearer | `audit` | ✅ | [04 §2.1](04-audit.md#21-查询日志) |
| 19 | GET | `/api/v1/audit/change-logs` | Bearer | `audit` | ✅ | [04 §2.2](04-audit.md#22-变更日志兼工单流转日志) |
| 20 | GET | `/api/v1/audit/export-logs` | Bearer | `audit` | ✅ | [04 §2.3](04-audit.md#23-导出日志) |
| 21 | POST | `/api/v1/audit/query-logs/batch` | Bearer | `wb` | ✅ | [04 §4](04-audit.md#4-查询日志批量补报) |
| **管理台** | | | | | |
| 22 | POST | `/api/v1/admin/users` | Bearer | `usermgr` | ✅ | [05 §2.0](05-admin.md#20-创建登录人员管理员预建档) |
| 23 | GET | `/api/v1/admin/users` | Bearer | `usermgr` | ✅ | [05 §2](05-admin.md#2-用户与角色管理) |
| 24 | POST | `/api/v1/admin/users/{userId}/roles` | Bearer | `usermgr` | ✅ | [05 §2](05-admin.md#2-用户与角色管理) |
| 25 | POST | `/api/v1/admin/users/{userId}/status` | Bearer | `usermgr` | ✅ | [05 §2](05-admin.md#2-用户与角色管理) |
| 26 | GET | `/api/v1/admin/roles` | Bearer | `role` | ✅ | [05 §2](05-admin.md#2-用户与角色管理) |
| 27 | GET | `/api/v1/admin/datasources` | Bearer | `ds` | ✅ | [05 §3](05-admin.md#3-数据源管理) |
| 28 | POST | `/api/v1/admin/datasources` | Bearer | `ds` | ✅ | [05 §3](05-admin.md#3-数据源管理) |
| 29 | PUT | `/api/v1/admin/datasources/{dsId}` | Bearer | `ds` | ✅ | [05 §3](05-admin.md#3-数据源管理) |
| 30 | POST | `/api/v1/admin/datasources/{dsId}/credentials/rotate` | Bearer | `ds` | ✅ | [05 §3](05-admin.md#3-数据源管理) |
| 31 | GET | `/api/v1/admin/grants` | Bearer | `grant` | ✅ | [05 §4](05-admin.md#4-用户数据源授权) |
| 32 | PUT | `/api/v1/admin/grants` | Bearer | `grant` | ✅ | [05 §4](05-admin.md#4-用户数据源授权) |
| 33 | GET | `/api/v1/admin/datasources/{dsId}/auditors` | Bearer | `auditor` | ✅ | [05 §5](05-admin.md#5-审核人配置) |
| 34 | PUT | `/api/v1/admin/datasources/{dsId}/auditors` | Bearer | `auditor` | ✅ | [05 §5](05-admin.md#5-审核人配置) |
| 35 | GET | `/api/v1/admin/policy-matrix` | Bearer | `cfg` | ✅ | [05 §6](05-admin.md#6-审批策略矩阵) |
| 36 | PUT | `/api/v1/admin/policy-matrix/{id}` | Bearer | `cfg` | ✅ | [05 §6](05-admin.md#6-审批策略矩阵) |
| **敏感表分级（V1.3）** | | | | | |
| 37 | GET | `/api/v1/admin/sec-table-levels` | Bearer | `cfg` | ✅ | [05 §7.1](05-admin.md#71-分页查询) |
| 38 | POST | `/api/v1/admin/sec-table-levels` | Bearer | `cfg` | ✅ | [05 §7.2](05-admin.md#72-新增) |
| 39 | PUT | `/api/v1/admin/sec-table-levels/{id}` | Bearer | `cfg` | ✅ | [05 §7.3](05-admin.md#73-编辑) |
| 40 | PUT | `/api/v1/admin/sec-table-levels/{id}/status` | Bearer | `cfg` | ✅ | [05 §7.4](05-admin.md#74-启停) |
| **运维操作报备（V14）** | | | | | |
| 41 | POST | `/api/v1/ops-audit/apply` | Bearer | `submit` | ✅ | [06 §1.2](06-ops-gov.md#12-提交申请) |
| 42 | GET | `/api/v1/ops-audit` | Bearer | `audit` | ✅ | [06 §1.3](06-ops-gov.md#13-留痕清单) |
| 43 | GET | `/api/v1/ops-audit/{id}` | Bearer | `audit` | ✅ | [06 §1.4](06-ops-gov.md#14-留痕详情) |
| 44 | GET | `/api/v1/ops-audit/auditors` | Bearer | `submit` | ✅ | [06 §1.5](06-ops-gov.md#15-审核人候选) |
| **指标口径台账（V15）** | | | | | |
| 45 | GET | `/api/v1/gov/metrics` | Bearer | `governance` | ✅ | [06 §2.3](06-ops-gov.md#23-分页检索) |
| 46 | GET | `/api/v1/gov/metrics/{id}` | Bearer | `governance` | ✅ | [06 §2.4](06-ops-gov.md#24-详情) |
| 47 | POST | `/api/v1/gov/metrics` | Bearer | `governance` | ✅ | [06 §2.5](06-ops-gov.md#25-新增) |
| 48 | PUT | `/api/v1/gov/metrics/{id}` | Bearer | `governance` | ✅ | [06 §2.6](06-ops-gov.md#26-修改) |
| 49 | DELETE | `/api/v1/gov/metrics/{id}` | Bearer | `governance` | ✅ | [06 §2.7](06-ops-gov.md#27-删除) |
| 50 | POST | `/api/v1/gov/metrics/{id}/resync` | Bearer | `governance` | ✅ | [06 §2.8](06-ops-gov.md#28-手动重推-om) |

> **实现差异说明**（以当前代码 `AdminController` / `AdminDatasourceController` / `AdminPolicyController` / `AdminSecLevelController` / `AuditController` 为准）：
> - 审计检索的 `source` 过滤 `query-logs` 支持实现；`export-logs` 暂未暴露 `fileSha256` 精确过滤参数（契约预留，`idx_fingerprint` 索引已在）；
> - 审核人调整（#34）响应为 `{changed: n}` 而非全量 `DsAuditorItem[]`；移除成员是**置停用**（`is_active=0`）而非删行——比契约更保守，符合「停用不删供审计追溯」原则；
> - **`/exports/check`（#15）暂未接入 `sec_table_level` 表级跨中心校验**（仅 `/query/run` 已接，见 [03 §3](03-query-export.md#3-导出管控) V1.2 口径）；

> 计数说明：`POST /audit/exports` 与 [03 §3.2](03-query-export.md#32-记录导出事件) 是同一接口，此处只计一次；待我审核的工单走 `GET /tickets?scope=pending`，不单设接口。

## 7. 通用枚举字典

以下枚举字面值 = DDL 列注释 = Java 枚举 `name()`，两侧必须一致：

| 枚举 | 取值 |
|---|---|
| `TicketStatus` | `DRAFT` `PENDING` `APPROVED` `EXECUTING` `SUCCESS` `FAILED` `REJECTED` `CANCELED` |
| `TicketBizType` | `CHANGE`（变更）/ `EXPORT`（导出审批） |
| `StmtClass` | `READ_ONLY` `NORMAL` `HIGH_RISK` |
| `StatementType` | `SELECT` `INSERT` `UPDATE` `DELETE` `DDL` `OTHER` |
| `ExecStatus` | `PENDING` `SUCCESS` `FAILED` `SKIPPED` |
| `ApproverStatus` | `PENDING` `APPROVED` `REJECTED` `SKIPPED` |
| `AuditorKind` | `AUDITOR` `OWNER` |
| `AuditCategory` | `LOGIN` `TICKET` `PERMISSION` `GRANT` `DATASOURCE` `POLICY` `AUDITOR` |
| `AuditSource` | `SERVER` `CLIENT` `DB` `RECONCILED` |
| `OperatorRole` | `USER` `AUDITOR` `ADMIN` `SYSTEM` |
| `DsTier` | `L1` `L2` `L3` |
| `DsStatus` | `ENABLED` `DISABLED` |
| `UserStatus` | `ACTIVE` `DISABLED` `LEFT` |
| `DbType` | `MYSQL` `SQLSERVER` |
| `CredType` | `RO_READONLY` `RW_EXEC` `RW_ADMIN` |

## 8. 范围边界（Phase 2 不做，契约不含）

| 不做的能力 | 契约表现 |
|---|---|
| Grant 免审授权体系（D2） | 无 `/grants` 申请 / 审批接口；命中「语句放行名单」由服务端内部判定，提交响应中的 `whitelistHit` 字段即其结果 |
| 备份 + 一键回滚（D7） | 无 `/backups` / `/rollbacks` 接口；`ticket.error_msg` 只记断点 |
| 行级 / 列级权限（D9） | 授权只到表级（`table_name='*'` = 整库），请求体无 `columns` / `row_scope` 字段 |
| 敏感表禁导出 | 导出管控只有行数阈值一道（D15 砍 `sensitive_table`），`deny_reason` 仅在凭证/授权类拒绝时有值 |
| DB 侧采集 + 双源对账 | `source` 字段预留 `DB` / `RECONCILED`，Phase 2 只产生 `CLIENT` / `SERVER` |
| 系统参数配置表 | 阈值（导出 1 万行、单工单 10 条语句）为代码常量，不在接口中出现可写参数 |

---

## 9. 附录：响应字段 → 数据库来源映射

> 每个响应字段的意义与物理来源。`→表.列` = 直接取自该列；`快照` = 事件发生时冗余存储的副本（人事变动不失真）；`计算` = 服务端运行时计算，不落库。

### 9.1 认证 / 用户域（Phase 1）

**TokenResponse**（dev-login / exchange / refresh 响应 `data`）

| 字段 | 意义 | 来源 |
|---|---|---|
| `accessToken` | 访问令牌，每次请求放 Authorization 头 | 计算（HS256 自签自验，无会话表） |
| `refreshToken` | 刷新令牌，静默续期用（7 天） | 计算 |
| `tokenType` | 固定 `Bearer` | 常量 |
| `expiresIn` | 访问令牌有效期（秒） | 配置 `infocenter.jwt.access-token-ttl-seconds` |
| `user` | 用户档案（见 UserProfile） | `sys_user` + 角色表 |

**UserProfile**（`/me` 响应 `data`）

| 字段 | 意义 | 来源 |
|---|---|---|
| `key` | 登录名，客户端会话标识 | `sys_user.username`（登录匹配键） |
| `name` | 姓名 | `sys_user.nickname`（企微资料同步覆盖） |
| `dept` | 部门名称（纯属性） | `sys_user.deptname` |
| `centerName` | 所属中心名（V1.3 新增；敏感表跨中心判定维度——与 `sec_table_level.center_name` 比对） | `sys_user.center_name`（旧表无值时字段整个缺失） |
| `roleTxt` | 角色显示名（多角色「、」连接） | `sys_role.role_name`（经 sys_user_role 关联） |
| `role` | 最高角色 code（ADMIN > AUDITOR > USER），客户端单值判断 | 计算（roles 取最高） |
| `roles` | 全部角色 code 列表（可叠加） | `sys_user_role` JOIN `sys_role.role_code` |
| `perms` | 功能权限点短码（服务端逐接口二次校验） | 计算（`RolePerms.permsOf(roles)`，代码枚举） |
| `minClientVersion` | 平台最低客户端版本 | 配置 `infocenter.min-client-version` |

**DataSourceView**（`GET /datasources` 响应 `data[]`）

| 字段 | 意义 | 来源 |
|---|---|---|
| `id` / `dsCode` / `dsName` / `dbType` | 数据源标识 | `ds_datasource.id / ds_code / ds_name / db_type` |
| `host` / `port` / `dbName` / `schemaName` | 连接信息（仅展示；凭证永不下发） | `ds_datasource.host / port / db_name / schema_name` |
| `tier` | 库分级（L1 开发 / L2 一般 / L3 核心生产，数字越大越敏感）——审批判定第一维 | `ds_datasource.tier` |
| `exportRowThreshold` | 导出行数阈值 | `ds_datasource.export_row_threshold` |
| `canQuery` / `canSubmit` | 当前用户对该库的查询 / 提单能力 | `sys_user_ds_grant.can_query / can_submit`（表级合并后） |
| `grantedTables` | 授权表清单，`'*'` = 整库 | `sys_user_ds_grant.table_name` |

### 9.2 工单域（Phase 2）

**TicketView**（提交 / 详情 / 审批 / 执行响应 `data`）

| 字段 | 意义 | 来源 |
|---|---|---|
| `ticketNo` | 工单号 `T+yyyyMMdd+6位序号` | `ticket.ticket_no` |
| `bizType` | CHANGE 变更 / EXPORT 导出审批 | `ticket.biz_type` |
| `dsId` / `dsName` / `dbType` | 目标数据源（提交时快照） | `ticket.ds_id` + 数据源表快照 |
| `title` / `reason` | 标题 / 变更原因 | `ticket.title / reason` |
| `status` | 状态机当前态（8 种） | `ticket.status` |
| `submitter` | 提交人 userId/name/deptName | `ticket.created_by` + 用户快照 |
| `stmtClass` | 整单语句类别（判定快照，不回溯） | `ticket.stmt_class` |
| `minApprovers` / `requireOwner` | 审批人数下限 / 须含 Owner（判定快照） | `ticket.min_approvers / require_owner` |
| `estAffectedRows` / `estScanRows` / `isFullTable` | 预估影响/扫描行数、是否全表 | `ticket.est_affected_rows / est_scan_rows / is_full_table` |
| `dangerSnapshot` | 判定内核输出原样（JSON） | `ticket.danger_snapshot` |
| `exportPayload` | 导出申请内容（仅 EXPORT） | `ticket.export_payload`（JSON） |
| `expectExecAt` | 期望执行时间（P1 预留） | `ticket.expect_exec_at` |
| `submittedAt` / `approvedAt` / `executedAt` | 三个时间节点 | `ticket.submitted_at / approved_at / executed_at` |
| `execBatchNo` | 执行批次（重试递增） | `ticket.exec_batch_no` |
| `revokedAt` / `revokedBy` | 放行撤销标记（非空 = 免审资格失效，status 不变） | `ticket.revoked_at / revoked_by` |
| `errorMsg` | 执行失败原因 / DDL 断点 | `ticket.error_msg` |
| `approvers[]` | 会签进度：status/opinion/rejectReasonCode/actedAt | `ticket_approver.status / opinion / reject_reason_code / acted_at` |
| `sqls[]` | 语句明细：stmtTemplate/stmtHash/execStatus/affectedRows/durationMs | `ticket_sql.stmt_template / stmt_hash / exec_status / affected_rows / duration_ms` |

**FlowItem**（`GET /tickets/{no}/flow` 时间线）= `audit_change_log(category='TICKET')` 按 `seq_no` 排序，字段 `action / fromValue / toValue / detail / operatorRole` 对应审计表同名列（D15：流转日志并入审计表）。

### 9.3 查询 / 导出 / 审计域（Phase 2）

**QueryResult**（`POST /query/run`）

| 字段 | 意义 | 来源 |
|---|---|---|
| `cols` / `rows` / `rowCount` / `truncated` | 查询结果与截断标记 | 目标库实执行（RO_READONLY 只读会话） |
| `durationMs` / `isSlow` | 耗时 / 慢查询标记（>5s） | 计算，落 `audit_query_log.duration_ms / is_slow` |
| `logId` | 本条日志 ID（对账用） | `audit_query_log.id` |

**QueryLogItem**（`GET /audit/query-logs`）= `audit_query_log` 各列 camelCase 化：
`eventTime→event_time`（行为发生时间，客户端本地时钟）、`createdAt→created_at`（入库时间，断网补报两者可差数小时）、`userName/deptName/dsName` 为**快照列**（服务端补全，不信任客户端报送）、`source` 来源可信度标记（Phase 2 产生 CLIENT/SERVER；DB/RECONCILED 二阶段预留）、`scanRows→scan_rows`。

**ChangeLogItem**（`GET /audit/change-logs`，兼工单流转日志）= `audit_change_log` 各列：
`category/action` 事件分类与动作（REVOKE 双语义：TICKET 下=撤销放行、PERMISSION/GRANT 下=收回权限）、`bizType/bizId/bizNo/seqNo` 业务定位、`operatorRole` 操作人当时角色（USER/AUDITOR/ADMIN/SYSTEM，系统动作 userId=null）、`fromValue/toValue` 状态迁移或字段前后值、`extra` 字段级明细（JSON）。

**ExportLogItem**（`GET /audit/export-logs`）= `audit_export_log` 各列：
`tableName/rowCount/columns` 导出对象与规模（`columns_json` 解析为 `columns`）、`fileSha256/fileSize` 文件指纹（同批数据反复导出的追溯键）、`exportChannel` 通道（CLIENT/SERVER）、`isApproved/approveTicketNo` 审批放行标记与关联工单、`denyReason` 被拒原因（**被拒的导出也有记录**）。

### 9.4 管理台域（Phase 2）

**AdminUserItem**（`GET /admin/users`）

| 字段 | 意义 | 来源 |
|---|---|---|
| `userId` / `username` | 主键 / 登录名（登录匹配键） | `sys_user.id / username` |
| `wecomUserid` | 企微 UserID（展示/审计属性） | `sys_user.wecom_userid` |
| `name` / `deptName` | 姓名 / 部门 | `sys_user.nickname / deptname` |
| `email` | 邮箱（旧表无此列，恒 null） | — |
| `mobile` | 手机号，**掩码返回**（PII） | `sys_user.phone` |
| `status` | 账号状态 | `sys_user.status`(int)+`deleted` 推导：deleted=1→LEFT、status=0→DISABLED、否则 ACTIVE |
| `roleCodes` / `roleTxt` | 持有角色 | `sys_user_role` JOIN `sys_role` |
| `lastLoginAt` | 最近登录（旧表无此列，从审计 LOGIN 事件反查） | `audit_change_log(action='LOGIN')` 最新 event_time |
| `dsGrantCount` | 已授权数据源数 | `COUNT(sys_user_ds_grant WHERE can_query=1 OR can_submit=1)` |

**AdminDsItem / PolicyMatrixItem / GrantItem / DsAuditorItem** 分别对应 `ds_datasource` / `policy_approval_matrix` / `sys_user_ds_grant` / `ds_auditor` 各列（列名 camelCase 化）；凭证对象只含 `credType/username/status/keyId`，**无任何密文字段**（模型 B 红线）。

### 9.5 共享表列映射速查（sys_user，与其他系统共用）

| 本项目字段 | 旧表列 | 说明 |
|---|---|---|
| `username` | `username` | **登录匹配键**（唯一索引） |
| `name` | `nickname` | 姓名 |
| `deptId` / `deptName` | `dept_code` / `deptname` | 纯属性，不参与权限 |
| `mobile` | `phone` | PII 掩码返回 |
| `avatarUrl` | `icon` | 头像 |
| `status` | `status`(int) + `deleted` | deleted=1→LEFT；status=0→DISABLED；否则 ACTIVE |
| `email` / `lastLoginAt` | 无对应列 | 恒 null / 审计反查 |

> 本附录与代码 `SysUser.java` / `SysUserMapper.xml` 同步维护，改列映射时一起改。
