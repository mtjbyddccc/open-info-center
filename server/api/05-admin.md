# 05 · 管理台接口契约

> **版本** V1.6 ｜ **日期** 2026-12-01
> **覆盖**：管理台 **23 个接口**。全部为 ADMIN 专属，逐接口 `@RequiresPerm` 二次校验（客户端菜单显隐仅为体验层）。
> **实现状态（2026-11-24）**：✅ 已实现 22 个——§2.0 建档、§2.1 用户列表、§2.2 调角色、§2.3 启停、§2.4 角色清单、§2.5 角色增删改、§3.1 数据源清单、§3.2/§3.3 登记/修改数据源、§3.4 凭证轮换与查询、§4.1 授权清单、§4.2 批量授权、§5.1/§5.2 候选池查改、§6.1/§6.2 策略矩阵查改、**§7.1~§7.4 敏感表分级查改（V1.3 新增，`AdminSecLevelController`）**。**V1.4（2026-11-25）**：§7.2/§7.3 传 `dsId` 时 `dbName` 强制取数据源 `db_name`（前端选数据源即锁定库名）；§7 分项为空（NULL）的行此前编辑报 500 的缺陷已修复。**V1.5（2026-12-01，V16）**：§5 审核人配置扩 `dsId=0` **平台级候选池**（`auditorKind=OPSAUDIT` 运维审核 / `CALIBER` 口径审核），接口无新增，`auditorKind` 取值扩展（见 §5 前言）。**V1.6（2026-12-01，V18）**：新增 **§2.0a 选人搜索** `GET /admin/users/search`（`grant`/`usermgr` 任一，人员增多时授权/审核勾选按人名即搜）；§4.1 授权清单新增 `keyword` 参数（按姓名/登录名过滤）。
> **与契约的实现差异**：① §5.2 审核人调整响应为 `{changed: n}` 而非全量 `DsAuditorItem[]`；② 移除候选池成员为**置停用**（`is_active=0`）而非删行；③ 状态变更审计按枚举缺口声明落 `PERMISSION/ROLE_UPDATE`；④ §3.1 管理视图暂无 `credentials` 聚合与 `auditorCount` 字段。
> **核心原则**：**权限跟随人，不跟随部门**（D13）——本域所有授权 / 角色接口的主体都是 `userId`，没有任何按部门的参数。
> **审计要求**：本域**每个写动作**都要写 `audit_change_log`，`category` / `action` 取值严格按 [05 域 §2 枚举字典](../../doc/db_design/05-审计域.md)，不自造值。

---

## 目录

- [1. 通用约定](#1-通用约定)
- [2. 用户与角色管理](#2-用户与角色管理)（权限点 `usermgr` / `role`）
  - [2.0a 选人搜索](#20a-选人搜索v16-新增)
- [3. 数据源管理](#3-数据源管理)（权限点 `ds`）
- [4. 用户数据源授权](#4-用户数据源授权)（权限点 `grant`）
- [5. 审核人配置](#5-审核人配置)（权限点 `auditor`）
- [6. 审批策略矩阵](#6-审批策略矩阵)（权限点 `cfg`）
- [7. 敏感表分级](#7-敏感表分级)（权限点 `cfg`，V1.3 新增）
- [8. FR 对照](#8-fr-对照)

---

## 1. 通用约定

- 所有接口 403 / `40301`（缺权限点）兜底；本文各节不再重复列 401 / 403。
- 配置类表（`sys_*` / `ds_datasource` / `ds_auditor` / `policy_*`）软删除（`deleted_at`）；列表接口默认不返回已删除行。
- 数据源分级变更（`TIER_CHANGE`）与凭证轮换（`CRED_ROTATE`）是敏感操作：L3→L1 降级（核心生产→开发测试）须二次确认 + 理由（FR-DS-4），理由进审计 `detail`。
- 凭证接口**只回显掩码**（如 `ro_user: ****`），明文与密文均不出现在任何响应中。

---

## 2. 用户与角色管理

### 2.0a 选人搜索（V1.6 新增）

#### GET `/api/v1/admin/users/search`

权限点：`grant` **或** `usermgr`（任一）。**选人场景的轻量搜索**——数据源授权、审核人配置等下拉输入人名时调用；完整用户管理走 §2.1。

**查询参数**

| 参数 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `keyword` | string | ✔ | 姓名 / 登录名模糊匹配；空/空白返回 `[]` |
| `limit` | integer | — | 条数上限，缺省 20，最大 50 |

**响应 `data`（精简字段，无 PII、无角色聚合）**：只返回**在职在用**（`deleted=0 AND status=1`）账号，姓名/登录名前缀命中排前：

```json
[{ "userId": 1, "username": "zhangsan", "name": "张三", "deptName": "信息管理中心" }]
```

**前端用法**：输入即搜（建议 debounce 300ms），选中项存 `userId` 提交——所有授权 / 审核请求体的主体仍是 `userId`，本接口只解决「人名 → userId」的查找。

### 2.1 用户列表

#### GET `/api/v1/admin/users`

权限点：`usermgr`。

**查询参数**：`keyword`（姓名 / 企微 UserID 模糊）、`deptName`、`status`（`ACTIVE`/`DISABLED`/`LEFT`）、`roleId`、`page`/`size`。

**响应 `data`（PageResult\<AdminUserItem\>）**

| 字段 | 类型 | 说明 |
|---|---|---|
| `records[].userId` | integer | |
| `records[].wecomUserid` | string | 登录匹配键 |
| `records[].name` / `deptName` / `email` | | |
| `records[].mobile` | string\|null | **掩码返回**（`138****5678`，PII） |
| `records[].status` | string | `UserStatus` |
| `records[].roleCodes` | string[] | 持有角色（`USER`/`AUDITOR`/`ADMIN`） |
| `records[].roleTxt` | string | 「普通用户、审核人」形式 |
> | `records[].lastLoginAt` | string\|null | |
> | `records[].dsGrantCount` | integer | 已授权数据源数（列表页快捷提示） |

### 2.0 创建登录人员（管理员预建档）

> **准入模式（V1.1 修订）**：登录人员**统一由管理员预建档**，建档后才允许登录。
> `infocenter.auth.auto-create-user` 默认已改为 `false`——未建档用户登录直接返回
> `PERM_DENIED`（msg「账号尚未开通，请联系管理员在管理台创建后再登录」），
> 不再自动写入 `sys_user`。本接口是唯一的建档入口（替代旧的「首次登录自动建档」）。
>
> **登录匹配键**：`username`（旧系统共享表的登录名列，唯一索引）。
> 本项目沿用旧系统 `sys_user` 表结构（详见 db_design §1），用不到的旧列（password 等）保持原样。

#### POST `/api/v1/admin/users`

权限点：`usermgr`。按登录名预建账号：写入 `sys_user`（`status=1, deleted=0`）并可选赋初始角色，单请求内事务完成。

**请求体**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `username` | string(64) | ✔ | 登录名，登录匹配键，唯一（旧表 username 列） |
| `wecomUserid` | string(64) | — | 企微 UserID（展示 / 审计属性；缺省与 username 同值） |
| `name` | string(64) | ✔ | 姓名（首次登录时仍会被企微资料同步覆盖为最新值） |
| `deptName` | string(50)\|null | — | 部门名称（纯属性，不参与权限计算） |
| `mobile` | string(32)\|null | — | 手机号（唯一；展示时掩码） |
| `roleCodes` | string[] | — | 初始角色（`USER`/`AUDITOR`/`ADMIN`），缺省为空 = 仅建档不赋权 |
| `reason` | string(255) | ✔ | 建档原因（写审计） |

**服务端动作**

1. 校验 `username` 未占用（`idx_username` 唯一索引，重复 → `42201`）
2. INSERT `sys_user`（`username` + `nickname=name` + `deptname` + `phone` + `status=1` + `deleted=0`，等本人首次登录再被企微资料刷新补全）
3. `roleCodes` 非空时逐个 INSERT `sys_user_role(source='MANUAL', created_by=当前管理员)`
4. 写 `audit_change_log(category='PERMISSION', action='GRANT', bizType='USER', bizId=新 userId, detail=reason, extra={roleCodes})`

**响应 `data`**：`AdminUserItem`（同 2.1 单项结构）。

| HTTP | code | 场景 |
|---|---|---|
| 422 | 42201 | `username` 已存在 / `roleCodes` 含未知角色码 |

> **本人登录后**：企微资料（姓名 / 部门 / 手机等非空字段）自动覆盖刷新，角色与授权不受影响。账号的启停走 [2.3](#23-启用--禁用账号)，授权走 §4。

### 2.2 调整用户角色

#### POST `/api/v1/admin/users/{userId}/roles`

权限点：`usermgr`。全量替换式设置（与请求体对齐，多退少补），单次请求内事务完成。

**请求体**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `roleCodes` | string[] | ✔ | 目标角色全集（`USER`/`AUDITOR`/`ADMIN`）；空数组 = 清空角色 |
| `reason` | string(255) | ✔ | 调整原因（写审计） |

**服务端动作**：diff 出新增 / 收回的 `sys_user_role` 行；写 `audit_change_log(category='PERMISSION', action='GRANT'/'REVOKE', bizType='USER', extra={roleCodes:{from,to}})`。

**角色实时生效**：角色在令牌 claim（`roles`/`perms`）中缓存，调整后**下次静默续期**（≤30 分钟）生效；若需即时生效走「禁用账号」通道——契约不提供「强制重签令牌」接口（无会话表，D15）。

**响应 `data`**：`{ roleCodes: string[] }`（调整后全集）。

| HTTP | code | 场景 |
|---|---|---|
| 404 | 40901 | 用户不存在 |
| 422 | 42201 | `roleCodes` 含未知角色码 |

### 2.3 启用 / 禁用账号

#### POST `/api/v1/admin/users/{userId}/status`

权限点：`usermgr`。禁用**即时生效**（`JwtAuthFilter` 每次请求查 `sys_user.status`）。

**请求体**：`{ "status": "ACTIVE" | "DISABLED", "reason": string }`（`LEFT` 由企微同步维护，接口不允许设置）。

**服务端动作**：更新状态 + 写 `audit_change_log(category='LOGIN', action='LOGIN_FAIL' 不适用——此处 action 复用 `STATUS_CHANGE` 所属的 `DATASOURCE` 类？否——**写 `category='LOGIN'`、`action='STATUS_CHANGE'` 不在枚举内，故按 [05 域] 约定写 `category='PERMISSION'`、`action='ROLE_UPDATE'`**：

> ⚠️ **枚举缺口声明**：[05 审计域 §2②](../../doc/db_design/05-审计域.md) 的 `LOGIN` 组只有 `LOGIN`/`LOGOUT`/`LOGIN_FAIL` 三个 action，账号启停没有对齐的 action 字面值。本契约**不自造枚举值**，暂以 `category='PERMISSION'`、`action='ROLE_UPDATE'`、`detail='启用/禁用账号：<原因>'` 承载；**实现前须在服务端 `AuditAction` 常量类补一个 `USER_STATUS_CHANGE` 并回写 05 域文档**（枚举字典以文档为准）。

**响应 `data`**：`{ status: string }`。

### 2.4 角色清单

#### GET `/api/v1/admin/roles`

权限点：`role`。返回 `sys_role` 全部在册角色。

**响应 `data`（RoleItem[]）**

| 字段 | 类型 | 说明 |
|---|---|---|
| `roleId` | integer | |
| `roleCode` | string | |
| `roleName` | string | |
| `roleType` | string | `SYSTEM` / `CUSTOM` |
| `isLocked` | boolean | 系统角色不可删除、核心权限不可编辑 |
| `perms` | string[] | 权限点短码（来自 `sys_role_permission`；权限点**词典**仍在 `ClientPerms` 代码里） |
| `description` | string\|null | |

> **2026-11-20 变更**：`sys_role_permission` 已落地（V11），「角色 → 权限点」绑定落库，
> 因此新增 §2.5 的新增 / 修改 / 删除角色接口，自定义角色可用。
> 权限点**词典**（11 个短码）仍写在代码里（`ClientPerms`），新增权限点仍需改代码。
> 权限点变更对已登录用户在**下次续期（≤30 分钟）或重新登录**后生效（`perms` 在令牌 claim 中缓存）。

### 2.5 角色维护（自定义角色）

#### POST `/api/v1/admin/roles`

权限点：`role`。新建自定义角色（`role_type=CUSTOM`、`is_locked=0`），同一事务内写权限点。

**请求体**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `roleCode` | string | ✔ | 大写字母 / 数字 / 下划线，以字母开头，2~32 位；**唯一**，建好后不可改 |
| `roleName` | string | ✔ | 显示名，≤64 |
| `description` | string | — | ≤255 |
| `perms` | string[] | ✔ | 权限点短码，至少 1 个；取值必须在 `ClientPerms.ALL` 内 |
| `reason` | string | ✔ | 写审计 |

**响应 `data`**：`RoleItem`。**错误**：422 42201（编码格式 / 已存在 / 未知权限点 / 权限点为空）。

#### PUT `/api/v1/admin/roles/{roleId}`

权限点：`role`。修改自定义角色的显示名 / 说明 / 权限点（权限点**全量替换**）。

**请求体**：`roleName`(✔) / `description` / `perms`(✔) / `reason`(✔)。

**错误**：403 40303（系统角色不可修改）；422 42201（未知权限点 / 权限点为空）；404 40901。

#### DELETE `/api/v1/admin/roles/{roleId}?reason=...`

权限点：`role`。删除自定义角色（同事务内先清权限点再删角色）。

**响应 `data`**：`{ deleted: boolean }`。

**错误**：403 40303（系统角色不可删除）；409 40902（**仍被 N 人持有**，须先在「用户与角色」把这些人改成其它角色）。

> 系统角色（`USER`/`AUDITOR`/`ADMIN`）的权限点固定不可改 —— 改坏会让管理员自己也进不去管理台；
> 且 `ADMIN` 在代码层恒有全部权限点（`RolePermService` 兜底），即使权限点行被误删也不会失权。

---

## 3. 数据源管理

### 3.1 数据源列表（管理视图）

#### GET `/api/v1/admin/datasources`

权限点：`ds`。与 Phase 1 `GET /datasources`（个人视图）不同，本接口返回全量 + 管理字段。

**查询参数**：`tier`、`status`、`dbType`、`keyword`、`page`/`size`。

**响应 `data`（PageResult\<AdminDsItem\>）**

| 字段 | 类型 | 说明 |
|---|---|---|
| `records[].id` / `dsCode` / `dsName` | | |
| `records[].dbType` | string | `MYSQL` / `SQLSERVER` |
| `records[].host` / `port` / `dbName` / `schemaName` | | |
| `records[].tier` / `status` | string | |
| `records[].exportRowThreshold` | integer | |
| `records[].isStmtWhitelistEnabled` | boolean | 放行名单开关（D14 止血阀） |
| `records[].roIpWhitelist` | string\|null | 只读凭证 IP 白名单 |
| `records[].connectTimeoutSec` / `maxConnections` | integer | |
| `records[].remark` | string\|null | |
| `records[].credentials` | object[] | `[{credType, username, status, lastRotatedAt, keyId}]`——**无任何密文** |
| `records[].auditorCount` | integer | 候选池人数 |

### 3.2 登记数据源

#### POST `/api/v1/admin/datasources`

权限点：`ds`。

**请求体（DsUpsertRequest）**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `dsCode` | string(32) | ✔ | 业务编码，唯一 |
| `dsName` | string(128) | ✔ | 显示名 |
| `dbType` | string | ✔ | `MYSQL` / `SQLSERVER` |
| `host` / `port` / `dbName` | | ✔ | |
| `schemaName` | string\|null | — | 仅 SQL Server |
| `tier` | string | ✔ | `L1`/`L2`/`L3`（FR-DS-1 必须指定；**数字越大越敏感**：L1 开发测试 / L2 一般业务 / L3 核心生产） |
| `exportRowThreshold` | integer | — | 默认 10000 |
| `isStmtWhitelistEnabled` | boolean | — | 默认 true |
| `roIpWhitelist` | string\|null | — | |
| `connectTimeoutSec` / `maxConnections` | integer | — | 默认 10 |
| `remark` | string\|null | — | |
| `credentials` | object[] | ✔ | 三类账号：`[{credType: RO_READONLY|RW_EXEC|RW_ADMIN, username, password}]`——口令仅出现在本请求，AES-256-GCM 加密落库后**不可再读取** |

**服务端动作**：落 `ds_datasource` + 三条 `ds_credential`（密文）；写 `audit_change_log(category='DATASOURCE', action='CREATE', bizType='DATASOURCE')`。

**响应 `data`**：`AdminDsItem`（同 3.1 单项）。

| HTTP | code | 场景 |
|---|---|---|
| 422 | 42201 | `dsCode` 重复 / 三类账号不齐 / 口令为空 |

### 3.3 修改数据源

#### PUT `/api/v1/admin/datasources/{dsId}`

权限点：`ds`。请求体同 3.2，但 `credentials` **可选**且只允许整体替换指定 `credType` 的口令（不支持单独读改）。

**特殊约束**：

- `tier` 变更 → 写 `audit_change_log(action='TIER_CHANGE', from_value=旧, to_value=新)`；`L3→L1`（跨核心生产与开发测试）须请求体带 `tierChangeReason`（缺 → `42202`，FR-DS-4 敏感操作）
- `isStmtWhitelistEnabled` 变更 → 写 `action='WHITELIST_TOGGLE'`
- `status` 变更（启停）→ 写 `action='STATUS_CHANGE'`；停用后该库下所有授权**即时失效**（下发时过滤，不删记录）

**响应 `data`**：`AdminDsItem`。

### 3.4 轮换凭证

#### POST `/api/v1/admin/datasources/{dsId}/credentials/rotate`

权限点：`ds`。按数据源一键轮换指定类型凭证（FR-2.8）。

**请求体**：`{ "credType": "RO_READONLY" | "RW_EXEC" | "RW_ADMIN", "newPassword": string }`。

**服务端动作**：旧凭证 `status='ROTATING'` → 新建 ACTIVE 凭证（新 `secret_key_id`）→ 旧凭证 `DISABLED`；写 `audit_change_log(category='DATASOURCE', action='CRED_ROTATE', bizType='CREDENTIAL')`。客户端**下次登录**拿到新只读凭证（Phase 1 客户端零凭证，此条针对二阶段恢复直连后的形态）。

**响应 `data`**：`{ credType, status: 'ACTIVE', lastRotatedAt }`。

---

## 4. 用户数据源授权

> 「第一道授权闸门」的配置入口。一行 = 人 × 库 × 表；`table_name='*'` 表示整库；**具体表行优先于 `*` 行，冲突取更严者**（[01 域 §4 匹配规则](../../doc/db_design/01-用户与权限域.md)）。

### 4.1 授权清单

#### GET `/api/v1/admin/grants`

权限点：`grant`。

**查询参数**：`userId`、`dsId`、**`keyword`（V1.6 新增：按姓名/登录名模糊过滤，人员多时清单页直接搜人）**、`page`/`size`。

**响应 `data`（PageResult\<GrantItem\>）**

| 字段 | 类型 | 说明 |
|---|---|---|
| `records[].grantId` | integer | `sys_user_ds_grant.id` |
| `records[].userId` / `userName` / `deptName` | | |
| `records[].dsId` / `dsName` / `dsCode` | | |
| `records[].tableName` | string | `*` = 整库 |
| `records[].canQuery` / `canSubmit` | boolean | |
| `records[].grantedByName` | string\|null | |
| `records[].grantedAt` / `updatedAt` | string | |

### 4.2 设置授权

#### PUT `/api/v1/admin/grants`

权限点：`grant`。批量 upsert（按 `userId + dsId + tableName` 定位）。

**请求体**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `items` | object[] | ✔ | `[{userId, dsId, tableName, canQuery, canSubmit}]`，最多 100 条 |
| `reason` | string(255) | ✔ | 调整原因（写审计） |

**联动规则（服务端强制，不信任客户端传值）**

1. `canSubmit=1` → 自动置 `canQuery=1`
2. `canQuery=0` → 自动置 `canSubmit=0`
3. 冲突取更严者：与既有 `*` 行 / 精确行并存时，任一为 0 则该能力为 0

**服务端动作**：upsert `sys_user_ds_grant`；写 `audit_change_log(category='GRANT', action='GRANT'/'REVOKE', bizType='GRANT', bizId=授权行 id, extra={canQuery:{from,to}, canSubmit:{from,to}})`。

**响应 `data`**：`{ updated: integer }`。

> **删除授权**不单设接口——把该项 `canQuery=false & canSubmit=false` 即等于收回（行保留供审计追溯，与「离职不删记录」一致）。

> **「用户查询口子」用法（2026-11-26）**：`tableName` 可以不传 `*` 而填具体表名，
> 配合 `canQuery=true & canSubmit=false` 就是「只能查这几张表、不能提变更」的最小授权。
> 客户端管理台「数据源授权 → ＋新增授权」按这个形态设计：选用户 → 选数据源 → 填表名（默认 `*`）
> → 只勾「可查询」。这类行在列表上标「仅查询」，与「可查询 + 可提单」一眼可辨。

---

## 5. 审核人配置

> **V16 平台级候选池**：`dsId=0` 表示**平台级池**（不挂库，复用 `ds_auditor` 表）——
> `auditorKind=OPSAUDIT` 为**运维审核池**（运维操作报备的审核人候选），
> `auditorKind=CALIBER` 为**口径审核池**（指标口径交叉审核的审核人候选）。
> 查看与维护接口同 §5.1/§5.2（`GET/PUT /api/v1/admin/datasources/0/auditors`），
> `auditorKind` 取值扩为 `AUDITOR` / `OWNER` / `OPSAUDIT` / `CALIBER`；平台池无「Owner 至少 1 人」校验。

### 5.1 查看候选池

#### GET `/api/v1/admin/datasources/{dsId}/auditors`

权限点：`auditor`。返回该库全部候选审核人（含停用）；`dsId=0` 返回平台级池（运维审核 + 口径审核）。

**响应 `data`（DsAuditorItem[]）**

| 字段 | 类型 | 说明 |
|---|---|---|
| `userId` / `name` / `deptName` | | |
| `auditorKind` | string | `AUDITOR` / `OWNER` / `OPSAUDIT`（运维审核，仅平台池）/ `CALIBER`（口径审核，仅平台池） |
| `isActive` | boolean | 停用后不再出现在提单候选 |
| `createdAt` | string | |

### 5.2 调整候选池

#### PUT `/api/v1/admin/datasources/{dsId}/auditors`

权限点：`auditor`。全量替换式维护。

**请求体**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `members` | object[] | ✔ | `[{userId, auditorKind, isActive}]` |
| `reason` | string(255) | ✔ | |

**校验**：

- 同一 `userId` 不可重复（`uk_ds_user`）
- `auditorKind='OWNER'` 至少 1 人（L3 核心生产库 `require_owner=1` 依赖 Owner 在池中；不足时返回 `42202`，msg 提示「L3 库候选池必须含数据 Owner」）；**`dsId=0` 平台池无此校验**
- 提交人本人若在池中，不影响——自审禁止在**提单时**由服务端剔除

**服务端动作**：diff 新增 / 移除 / 改 kind；写 `audit_change_log(category='AUDITOR', action='ADD'/'REMOVE'/'UPDATE', bizType='AUDITOR')`。

**响应 `data`**：调整后的 `DsAuditorItem[]`。

---

## 6. 审批策略矩阵

### 6.1 查看矩阵

#### GET `/api/v1/admin/policy-matrix`

权限点：`cfg`。返回 `policy_approval_matrix` 全部 9 行（L1/L2/L3 × READ_ONLY/NORMAL/HIGH_RISK）。

**响应 `data`（PolicyMatrixItem[]）**

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | integer | |
| `dsTier` | string | `L1`/`L2`/`L3` |
| `stmtClass` | string | `READ_ONLY` / `NORMAL` / `HIGH_RISK` |
| `minApprovers` | integer | 0=免审批 / 1=单人 / ≥2=会签 |
| `requireOwner` | boolean | |
| `notifyAuditors` | boolean | 提单后企微通知 |
| `enabled` | boolean | 停用行判定时跳过 |
| `updatedByName` | string\|null | 最近修改人 |
| `updatedAt` | string | |

### 6.2 修改矩阵行

#### PUT `/api/v1/admin/policy-matrix/{id}`

权限点：`cfg`。逐行修改。

**请求体**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `minApprovers` | integer | ✔ | 0~10 |
| `requireOwner` | boolean | ✔ | |
| `notifyAuditors` | boolean | — | |
| `enabled` | boolean | — | |
| `reason` | string(255) | ✔ | 调整原因 |

**约束**：

- `dsTier` / `stmtClass` **不可改**（唯一键 `uk_tier_class`，组合变更等于删行重建，不提供）
- `minApprovers=0` 仅允许出现在 `L1+NORMAL`（开发测试库 + 普通变更；服务端校验：其它组合传 0 → `42202`，防止误把核心生产库改成免审批）
- `L3`（核心生产库）的两个非只读行强制 `minApprovers ≥ 2 && requireOwner=true`（违反 → `42202`）

**服务端动作**：更新 + 写 `audit_change_log(category='POLICY', action='UPDATE'/'ENABLE'/'DISABLE', bizType='POLICY', extra={minApprovers:{from,to}, requireOwner:{from,to}})`。

**响应 `data`**：调整后的 `PolicyMatrixItem`。

> **判定快照不受影响**：矩阵改了只影响**新提交**的工单；已提工单的 `stmtClass / minApprovers / requireOwner` 是提交时的快照，不回溯重算（[db_design README §4.2 第 2 条](../../doc/db_design/README.md)）。

---

## 7. 敏感表分级（V1.3 新增）

> **表级安全分级 L1~L4**（公开 / 内部 / 秘密 / 机密，依据《数据安全项目分级机制》），落在 `sec_table_level` 表（V12 迁移）。
> **与库级 `ds_datasource.tier` 是两套独立体系**：tier 是库的运维风险维度，本清单是表的数据敏感度维度，判定按「表级为主、无记录按库」叠加。

### 7.0 判定规则（服务端强制，前端仅展示）

| 维度 | 规则 |
|---|---|
| 优先级 | 有表级记录（ACTIVE）→ 以表级为准；未命中 → 按库 tier 现状运作 |
| 匹配顺序 | 优先 `ds_id` 精确命中；回退 `ds_id IS NULL AND db_name` 的台账行（库未纳管也能判定） |
| 本中心成员（登录人 `center_name` = 记录 `center_name`，默认「信息管理中心」） | 查询/导出不受限；变更按表级提升：L3 → ≥1 审核人（不强制 Owner）、L4 → ≥2 人 + 必含 Owner |
| 跨中心成员 | L1 放行；**L2/L3/L4 查询/导出被拦截**（42203 引导提工单）；变更按同档提升 |
| 快照 | 提交时等级写入 `ticket_sql.judge_detail`（含 `securityLevel` / `secCrossCenter`），之后不重算 |

### 7.1 分页查询

#### GET `/api/v1/admin/sec-table-levels`

权限点：`cfg`。

**查询参数**

| 参数 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `dsId` | integer | — | 按数据源过滤；**-1 表示只看台账行**（`ds_id IS NULL`）；不传不过滤 |
| `level` | string | — | `L1`/`L2`/`L3`/`L4` |
| `keyword` | string | — | 表名 / 中文名 / 系统名模糊匹配 |
| `page` / `size` | integer | — | 默认 `page=1, size=20` |

**响应 `data`（PageResult）**，`records[]` 字段：

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` / `dsId` / `dbName` / `tableName` | | 定位字段（tableName 恒小写） |
| `tableComment` / `systemName` | string\|null | 表中文名 / 所属系统 |
| `securityLevel` | string | `L1`~`L4`（最终等级） |
| `securityLevelDesc` | string | 等级中文（公开级 / 内部级 / 秘密级 / 机密级） |
| `hasPersonalInfo` / `hasSensitiveInfo` / `hasTradeSecret` | string\|null | 分项依据：null=无，`L2`/`L3`/`L4`=该部分敏感度 |
| `securityRemark` | string\|null | 判定备注 |
| `centerName` / `deptCode` | string\|null | 适用范围：中心名（判定维度）/ 部门编码（预留） |
| `opsLevel` / `opsImpact` / `opsRecover` | string\|null | 运维等级三件套（**预留，不参与判定**） |
| `status` | string | `ACTIVE` / `DISABLED` |
| `remark` / `updatedBy` / `createdAt` / `updatedAt` | | |

### 7.2 新增

#### POST `/api/v1/admin/sec-table-levels`

权限点：`cfg`。

**请求体**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `dsId` | integer | △ | 数据源 id；与 dbName 至少一个（台账行也需 db_name）。**V1.4 起传 dsId 时 dbName 一律以 `ds_datasource.db_name` 为准（客户端传值忽略）** |
| `dbName` | string(128) | △ | dsId 为空时必填（台账行手填）；dsId 非空时本字段被忽略 |
| `tableName` | string(128) | ✔ | 保存前归一为小写 |
| `tableComment` / `systemName` | string | — | 描述类 |
| `securityLevel` | string | ✔ | `L1`~`L4` |
| `hasPersonalInfo` / `hasSensitiveInfo` / `hasTradeSecret` | string\|null | — | `L2`~`L4` 或空；分项就高不得高于 securityLevel |
| `securityRemark` / `centerName` / `deptCode` | string | — | centerName 缺省「信息管理中心」 |
| `opsLevel` / `opsImpact` / `opsRecover` | string | — | 运维预留字段，仅存储 |
| `remark` | string(255) | — | |

**约束**：唯一键 `uk_ds_table(ds_id, db_name, table_name)` 冲突 → `42202`；`securityLevel < 分项就高` → `42202`；新增即 `ACTIVE`。

**响应 `data`**：新增后的清单项（含 `securityLevelDesc`）。

### 7.3 编辑

#### PUT `/api/v1/admin/sec-table-levels/{id}`

权限点：`cfg`。请求体同 [7.2](#72-新增)（**V1.4 绑定口径**：传 `dsId` 时 `dbName` 强制取数据源的 `db_name`，客户端传值忽略；数据源不存在/已删除 → `40901`）。

**约束（在 7.2 之上追加）**：**等级只能上调不能下调**——新等级低于当前等级 → `42202`（防止人为降级绕过规则；放宽需安全负责人评估后走清单调整）。

**服务端动作**：更新 + 写 `audit_change_log(category='DATASOURCE', action='TIER_CHANGE', bizNo='dbName.tableName', extra={from:{securityLevel,status}, to:{securityLevel,status}})`。

**响应 `data`**：编辑后的清单项。

### 7.4 启停

#### PUT `/api/v1/admin/sec-table-levels/{id}/status`

权限点：`cfg`。幂等（状态相同返回 0 行，语义上仍成功）。

**请求体**：`{ "status": "ACTIVE" | "DISABLED" }`。

**响应 `data`**：调整后的清单项。停用行不参与判定（等同该表未配置，回退库 tier）。

> **写后缓存**：判定入口带 5 分钟进程内缓存，本域写路径已主动失效；多实例部署时最迟 5 分钟收敛。

---

## 8. FR 对照

| 接口 | 需求编号 |
|---|---|
| `POST /admin/users` | FR-1.2 修订（管理员预建档替代首次登录自动建档）、FR-6.1（登录人员管理） |
| `GET /admin/users` | FR-1.5（禁启用入口）、FR-6.1（用户列表） |
| `GET /admin/users/search` | V1.6 选人搜索（授权/审核勾选按人名找 userId） |
| `POST /admin/users/{userId}/roles` | FR-6.1（用户与角色管理；D13 权限跟随人） |
| `POST /admin/users/{userId}/status` | FR-1.5（禁用/启用）、40103 即时生效 |
| `GET /admin/roles` | FR-6.1（角色与权限点） |
| `POST /admin/roles` / `PUT /admin/roles/{roleId}` / `DELETE /admin/roles/{roleId}` | FR-6.1（自定义角色：新建 / 改权限点 / 删除；系统角色固定） |
| `GET /admin/datasources` | FR-2.1~2.5（管理视图） |
| `POST /admin/datasources` | FR-2.1（登记）、FR-2.2（三类账号分离）、FR-2.3（加密落库） |
| `PUT /admin/datasources/{dsId}` | FR-2.5（启停）、FR-DS-4（分级变更留痕 + L3→L1 二次确认） |
| `POST /admin/datasources/{dsId}/credentials/rotate` | FR-2.8（凭证轮换） |
| `GET /admin/grants` / `PUT /admin/grants` | §7.8.2（用户×数据源授权：可查询/可提单、联动规则、三处生效） |
| `GET/PUT /admin/datasources/{dsId}/auditors` | FR-6.3（候选池 ≥1 人 + Owner）；V16 扩 `dsId=0` 平台级池（OPSAUDIT 运维审核 / CALIBER 口径审核） |
| `GET /admin/policy-matrix` / `PUT /admin/policy-matrix/{id}` | D1/D6（矩阵即策略）、FR-6.4（阈值类参数 Phase 1 为代码常量，矩阵是唯一可配策略） |
| `GET/POST/PUT /admin/sec-table-levels`、`PUT .../status` | FR-6.6（敏感表清单维护，表级打标）；FR-EX-3（敏感表禁导出的数据基础）；《数据安全项目分级机制》审查措施映射 |
