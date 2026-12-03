# InfoCenter · Phase 1 数据库设计

> **版本** V2.0 ｜ **日期** 2026-11-04 ｜ **依据** `doc/需求文档db.md` V1.1 + Phase 1 范围决策
> **元数据库** MySQL 8.0（被审计的目标库支持 **MySQL** 与 **SQL Server**）
> **配套文档** `doc/开发阶段流程.md`（阶段拆解）· `doc/需求文档db.md`（需求口径）· `doc/开发文档db.md`（控制链）

---

## 📑 目录

| 文件 | 内容 |
|---|---|
| **[README.md](README.md)**（本页） | 范围决策 · 核心流程 · 表清单总表 · 迁移顺序 · 范围边界 · FR 对照 |
| [01-用户与权限域.md](01-用户与权限域.md) | `sys_user` `sys_role` `sys_user_role` `sys_user_ds_grant`（人×库×表） |
| [02-数据源域.md](02-数据源域.md) | `ds_datasource` `ds_credential` `ds_auditor` |
| [03-审批策略域.md](03-审批策略域.md) | `policy_approval_matrix` + **判定链路** + 内置规则集 + **语句放行名单** |
| [04-工单域.md](04-工单域.md) | `ticket` `ticket_sql` `ticket_approver` + 工单状态机 |
| [05-审计域.md](05-审计域.md) | `audit_query_log` `audit_change_log` `audit_export_log` |
| [06-通用规范与流程.md](06-通用规范与流程.md) | 通用规范 · ER 图 · 关键流程字段流转 · 索引与性能 · 待确认点 |
| **[07-敏感表分级域.md](07-敏感表分级域.md)** | `sec_table_level` 表级安全分级 L1~L4 + 跨中心判定 + 前端待实现清单（V12） |
| **[08-运维审计与口径审计域.md](08-运维审计与口径审计域.md)** | `ops_operation_log` 运维操作报备留痕（OPS 工单物化）+ `gov_metric` 指标口径台账与 OM 异步同步（需求 10 已实现 / 需求 11 契约先行，V14/V15） |
| **[sql/](sql/)** | **可执行的 MySQL 8.0 DDL + 种子数据（6 个脚本）** |

> **想直接建库？** 跳过所有 md，按顺序执行 `sql/001` → `sql/006` 即可（已验证：零错误零告警、可重复执行）。

---

## 1. 设计范围与前提

### 1.1 Phase 1 范围决策

| # | 决策 | 结论 | 对表设计的影响 |
|---|---|---|---|
| D1 | 审批判定模型 | `f(库分级 L1/L2/L3, 语句类别 高危/普通)` | `policy_approval_matrix`（二维矩阵表） |
| D2 | Grant 免审授权体系 | **完全不做**，所有变更走人工审批工单 | **不建** `grant` / `grant_flow` 等表 |
| D3 | L3 库「直接执行」 | 服务端执行，**免人工审批**（仍进工单、仍落审计） | 矩阵里 L3 + NORMAL → `min_approvers=0` |
| D4 | 高危判定规则 | **内置于代码常量**（R1~R8），Phase 1 不建规则表 | **不建** `rule_stmt_rule` / `rule_exception` |
| D5 | 审批人 | 提单人从本库审核人候选池勾选 | `ds_auditor` + `ticket_approver` |
| **D6** | **单人 / 多人审批** | `min_approvers` 一个字段统一表达：**0=免审批 / 1=单人审批 / ≥2=多人会签（全通过）** | `policy_approval_matrix.min_approvers` |
| D7 | 执行前备份 + 一键回滚 | **本阶段不做** | **不建** `ticket_backup` 等表 |
| D8 | 审计表 | **3 张**：`audit_query_log` / `audit_change_log` / `audit_export_log` | 不建 `audit_dblog_log` / `audit_alert_log` |
| **D9** | **授权粒度** | **人 × 库 × 表** —— 权限限制只做到表级，不做行级、不做列级 | `sys_user_ds_grant` 加 `table_name` 列 |
| D10 | 导出超阈值审批 | **复用变更工单表**，加 `biz_type='EXPORT'` | 不建独立导出申请表 |
| D11 | 数据库类型 | **MySQL + SQL Server** | `ds_datasource.db_type`；判定内核做成方言无关 |
| D12 | 交付模块 | 核心闭环 + 审计日志 + 导出管控 + 管理台 | 覆盖本文档全部 14 张表 |
| D13 | 权限归属 | **权限跟随人，不跟随部门** —— 角色和库级授权都直接配在人身上 | **不建** `sys_dept_role_map`；`sys_user.dept_id/dept_name` 降级为纯属性 |
| **D14** | **语句放行名单** | **审批通过 = 这条语句被记住，此后本人免审可直接使用** | 不新增表 —— 用已通过工单的 `ticket_sql` 承载 |
| **D15** | **表数量瘦身** | **24 → 14 张**。砍掉的 10 张及"后面怎么加回来"见 §4.1 | 见 §2 表清单 |

### 1.2 核心流程（一句话）

```
管理员配权限（人 × 库 × 表）
        │
        ▼
SQL 请求过来 ──► ① 授权闸门：这个人能不能碰这张表？
        │              不过 → 直接拒绝
        ▼
        ② 解析（服务端重做）→ 语句类型 / 目标表 / 归一化模板 / 恒真谓词 / 预估行数
        │
        ▼
        ③ 高危判定（内置规则 R1~R8）→ stmt_class = READ_ONLY / NORMAL / HIGH_RISK
        │
        ▼
        ④ 放行名单查表：这条语句模板以前被批过吗？
        │              批过 → 免审放行，直接执行 + 审计
        ▼ 未命中
        ⑤ 查矩阵 policy_approval_matrix(tier, stmt_class) → min_approvers
        │              0 → 服务端直接执行（免审批，仍进工单、仍落审计）
        ▼ ≥1
        ⑥ 生成审批工单 → 单人批 或 多人会签（全通过）
        │              通过 → 这次执行 + ★ 该语句进入此人的放行名单
        │                      （下次他自己就能直接用，不再找人批）
        ▼
        ⑦ 审计留痕
```

> **④ 是本版新增的核心机制**，详细说明见 [`03-审批策略域.md`](03-审批策略域.md) §4。
>
> **⚠️ 当前口径（2026-11-24）**：步骤 ④ 的「相似语句免审」机制**已实现但默认关闭**（平台配置 `infocenter.ticket.stmt-whitelist-enabled=false`）——所有变更语句一律走审批，不做相似申请免审批。步骤 ⑥ 审批通过后的「进入放行名单」同样不生效（条目仍随工单记录，开关打开后才生效）。
>
> **执行失败出路（2026-11-24 新增）**：`FAILED` 状态的工单除「重新提审（会签重置）」外，还支持**失败重试**——提交人对 FAILED 工单直接再点执行（`FAILED→EXECUTING`），无需重新审批；适用于凭证未配置、目标库临时不可达等环境问题修复后的重跑。
>
> **敏感表就高提升（V1.3 新增）**：步骤 ⑤ 之后新增一步——逐条写语句查 `sec_table_level`（表级安全分级 L1~L4）：命中 L3 → 审批 ≥1 人（不强制 Owner）；L4 → ≥2 人 + Owner；**本中心成员（center_name 比对）之外，跨中心成员查询/导出 L2+ 敏感表直接拦截**。表级为主、无记录按库，详见 [`03-审批策略域.md §5`](03-审批策略域.md) 与 [`07-敏感表分级域.md`](07-敏感表分级域.md)。

### 1.3 判定矩阵（D1/D6 落地）

`min_approvers`：0 = 免审批（服务端直接执行）· 1 = 单人审批 · ≥2 = 多人会签（全部通过）

| | **普通语句**（有 WHERE、非破坏性 DDL） | **高危语句**（无 WHERE / 恒真谓词 / DROP / TRUNCATE / 删列等） |
|---|---|---|
| **L3 核心生产库** | 多人会签（≥2 人，含 1 名 Owner） | 多人会签（≥2 人，含 1 名 Owner） |
| **L2 一般业务库** | 单人审批（≥1 人） | 多人会签（≥2 人） |
| **L1 开发测试库** | **免审批**（服务端直接执行） | 单人审批（≥1 人） |

> **编号方向（V13 统一，2026-11-24）**：**数字越大，保密要求越高**，与表级安全分级
> `security_level`（L1 公开 → L4 机密）同向。V13 迁移把旧口径（L1 核心生产 / L3 开发测试）
> 整体互换，`L2` 保持不变；历史审计里的 tier 字面值是**当时的旧编号**，解读时需换算。

> 只读语句（SELECT）不审批、不进工单，直接走客户端直连 + 审计上报。
> **但只要它命中了放行名单以外的情况，也不会变成写操作** —— 只读永远不进工单。

---

## 2. 表清单总表（17 张）

| # | 表名 | 中文名 | 域 | 核心用途 | 需求编号 |
|---|---|---|---|---|---|
| **用户与权限** | | | | | |
| 1 | `sys_user` | 用户 | U | 企微同步的用户主体（部门为纯属性） | FR-1.2/1.5 |
| 2 | `sys_role` | 角色 | U | 角色定义（功能权限点按 `perm_code` 枚举） | FR-6.1 |
| 3 | `sys_user_role` | 用户角色 | U | 用户↔角色多对多（**权限跟随人**） | FR-6.1/1.3 |
| 4 | `sys_user_ds_grant` | 用户授权 | U | **人 × 库 × 表** 授权（`table_name='*'` 表示整库） | FR-6.1 / §7.8.2 |
| 5 | `sys_role_permission` | 角色权限点 | U | 角色 → 功能权限点绑定（**V11 新增，支持自定义角色**） | FR-6.1 |
| **数据源** | | | | | |
| 5 | `ds_datasource` | 数据源 | D | 数据源登记与分级 | FR-2.1/2.5 |
| 6 | `ds_credential` | 数据源凭证 | D | 三类账号密文 | FR-2.2/2.3/2.8 |
| 7 | `ds_auditor` | 数据源审核人 | D | 审批候选池（单人 / 多人会签的来源） | FR-6.3 |
| **审批策略** | | | | | |
| 8 | `policy_approval_matrix` | 审批策略矩阵 | P | 库分级 × 语句类别 → **需要几个人审批** | D1 / D6 |
| **工单** | | | | | |
| 9 | `ticket` | 工单 | T | 工单主表（变更 + 导出审批） | FR-4.1~4.12 |
| 10 | `ticket_sql` | 工单语句 | T | SQL 明细 + **归一化模板（放行匹配键）** + 执行结果 | FR-4.2 |
| 11 | `ticket_approver` | 审批人 | T | 每人独立意见与进度 | FR-4.17 |
| **数据安全** | | | | | |
| 8b | `sec_table_level` | 敏感表分级 | P | 表级安全分级 L1~L4（公开/内部/秘密/机密）+ 运维等级预留（**V12 新增**） | FR-6.6 / 分级机制 |
| 8c | `ops_operation_log` | 运维操作留痕 | A | 运维高权限操作报备的归档（OPS 工单审批通过后物化，含审批快照；**V14 新增**） | 开发文档db.md §10 |
| 8d | `gov_metric` | 指标口径台账 | P | 指标口径 SSOT（原子/派生/衍生 + OM 异步同步状态；**V15 新增**） | 开发文档db.md §11 |
| **审计** | | | | | |
| 12 | `audit_query_log` | 查询日志 | A | 查询行为（6 个月） | FR-5.2 |
| 13 | `audit_change_log` | 变更日志 | A | 工单全生命周期 + 流转日志 + 权限变更（3 年） | FR-5.1 |
| 14 | `audit_export_log` | 导出日志 | A | 导出事件（3 年） | FR-EX-1/6 |

---

## 3. Migration 顺序

| # | 脚本 | 内容 | 表数 |
|---|---|---|---|
| 001 | `sql/001_user_domain.sql` | `sys_user` `sys_role` `sys_user_role` `sys_user_ds_grant` | 4 |
| 002 | `sql/002_datasource_domain.sql` | `ds_datasource` `ds_credential` `ds_auditor` | 3 |
| 003 | `sql/003_policy_domain.sql` | `policy_approval_matrix` | 1 |
| 004 | `sql/004_ticket_domain.sql` | `ticket` `ticket_sql` `ticket_approver` | 3 |
| 005 | `sql/005_audit_domain.sql` | `audit_query_log` `audit_change_log` `audit_export_log` | 3 |
| 006 | `sql/006_seed_data.sql` | 角色 3 · 用户 5 · 用户角色 7 · 数据源 4 · 审核人 6 · 授权 7 · 策略矩阵 9 | — |
| V11 | `db/migration/V11__role_permission.sql`（Flyway） | `sys_role_permission` + 内置角色权限点种子（自定义角色依赖） | 1 |
| V12 | `db/migration/V12__table_sensitivity.sql`（Flyway） | `sec_table_level` 敏感表分级（表级安全分级 L1~L4 + 运维等级预留） | 1 |
| V13 | `db/migration/V13__flip_ds_tier_direction.sql`（Flyway） | 库级 tier 方向统一：L1 开发测试 / L3 核心生产（数据行互换，无表结构变更） | — |
| V14 | `db/migration/V14__ops_audit.sql`（Flyway） | `ops_operation_log` 运维操作留痕 + `ticket.ops_payload` 列 + 权限点种子（opsaudit / governance → ADMIN） | 1 |
| V15 | `db/migration/V15__gov_metric.sql`（Flyway） | `gov_metric` 指标口径台账（SSOT；OM 同步状态字段） | 1 |
| V16 | `db/migration/V16__ticket_ds_nullable.sql`（Flyway） | `ticket.ds_id / ds_name_snapshot / db_type_snapshot` 放开为 NULL（OPS 运维报备允许不指定数据源） | — |
| V17 | `db/migration/V17__auditor_pools.sql`（Flyway） | `ds_auditor.auditor_kind` 扩 `OPSAUDIT` / `CALIBER`（平台级审核池：`ds_id=0`）+ 存量持 `opsaudit` 者平滑入运维池 | — |
| V18 | `db/migration/V18__auditor_pool_kind_uk.sql`（Flyway） | 唯一键 `uk_ds_user(ds_id,user_id)` → `uk_ds_user_kind(ds_id,user_id,auditor_kind)`（同一人可同时是两个平台池成员） | — |

> V12 部署后需执行 `server/scripts/import_sec_level.sql` 导入首批 141 个表的分级清单（详见 [07-敏感表分级域.md §5](07-敏感表分级域.md)）。
> V14 后运维审计 / 口径审计的权限点（opsaudit / governance）由管理员在自定义角色中按需勾配（[08 域](08-运维审计与口径审计域.md) §0）。
> V16 仅为列可空性调整：CHANGE / EXPORT 工单仍由服务端强制携带数据源，语义不变。
> V17 起 `opsaudit` / `governance` 只代表「功能可见」，**不等于审核资格**：能否审批 OPS / CALIBER 工单由平台级审核池（`ds_auditor.ds_id=0`）决定，管理台「审核人配置 → 平台级审核池（运维 / 口径）」维护。

**执行方式**

```bash
mysql -u root -p infocenter < doc/db_design/sql/001_user_domain.sql
mysql -u root -p infocenter < doc/db_design/sql/002_datasource_domain.sql
# ... 依次执行到 006
```

**已验证**（MySQL 8.0.31 实跑）：**14 张表**建成、**61 个索引**（含 14 个主键）、8 个 JSON 列；首次执行**零错误零告警**；脚本可重复执行不报错（建表语句产出 Note 1050「表已存在」，种子数据零告警、数据不变）。

**建库时不要忘了**
- 字符集 `utf8mb4` / `utf8mb4_0900_ai_ci`，引擎 `InnoDB`
- 审计表权限收紧：只给 `INSERT`，不给 `UPDATE` / `DELETE`
- 业务账号不要给 `SUPER` / `FILE` 等高危权限

---

## 4. 范围边界

### 4.1 Phase 1 明确不做（二阶段补）—— 砍掉的 10 张表怎么加回来

> **砍表不等于砍功能**。每一条都留了「以后怎么加回来」的路径，加的时候**不需要改现有表结构**（或只需加一个可空列）。

| 砍掉的表 | Phase 1 怎么办 | 后面怎么加回来 |
|---|---|---|
| `sys_session` 客户端会话 | 不做会话表，令牌由服务端自签（JWT） | 加表；`audit_*` 里的 `session_id` 列届时补回 |
| `sensitive_column` 敏感列 | 不做列级脱敏 | 加表 + `sensitive_table` 一并加回 |
| ~~`sensitive_table` 敏感表~~ | **已加回（V12，名 `sec_table_level`）**：表级安全分级 L1~L4（公开/内部/秘密/机密）+ 运维等级预留；判定链路「表级就高提升」与跨中心查询拦截已接上（[03 域 §5](03-审批策略域.md)） | 列级脱敏届时加 `sensitive_column` |
| `sys_permission` 权限点字典 | 功能权限点短码写在**代码里枚举**（`ClientPerms`，11 个，01 域 §2） | 加表；届时权限点可在线新增（现在新增权限点需改代码） |
| ~~`sys_role_permission` 角色权限点~~ | **已加回**（V11）：角色→权限点绑定落库，管理台可新建自定义角色并勾选权限点 | — |
| `rule_stmt_rule` 危险规则 | 规则集**内置于代码常量**（03 域 §3，含 `match_type` 契约） | 加表；内核接口不变，规则从常量搬到表即可 |
| `rule_exception` 规则例外 | 不做白名单豁免 | 加表 |
| `sys_config` 系统参数 | 参数**内置为代码常量**（06 域 §1.6）；必须按库配的放 `ds_datasource` | 加表；常量和表值合并读取即可 |
| `ticket_flow` 工单流转日志 | **合入 `audit_change_log`**（`category='TICKET'`） | 拆表从审计日志里迁出（数据已在） |
| `ticket_sql_result` 执行结果 | **合入 `ticket_sql`**（`exec_*` 列） | 拆表从 `ticket_sql` 迁出 |

**另一个没砍表但砍了功能的**：

| 砍掉的能力 | Phase 1 怎么办 | 后面怎么加回来 |
|---|---|---|
| **免审授权体系（D2）** | 所有写操作走人工审批工单 | 加 `grant` / `grant_flow` 表；判定链路的「命中授权免审」环节届时接上 |
| **执行前备份 + 一键回滚（D7）** | 不做 | 加 `ticket_backup` 表 |
| **部门级授权（FR-1.6）** | **不做** —— 权限跟随人 | `sys_user_role.source` 字段已预留 `MANUAL`/`DEPT`，加映射表即可 |
| **部门 → 角色映射（FR-1.3）** | **不做** —— 角色直接配给人 | 同上 |
| **DB 侧审计采集 + 双源对账** | 不做 | 加 `audit_dblog_log`；`audit_query_log.source` 已预留 `DB`/`RECONCILED` |
| **越权告警** | 不做 | 加 `audit_alert_log` |
| **行级 / 列级权限** | 只做到表级（D9） | `sys_user_ds_grant` 加子表，或加 `row_scope` 列 |
| **L3 客户端直连写** | D3 定为服务端执行免审批 | 客户端通道 + 上报协议 |

### 4.2 Phase 1 必须做、但容易漏掉的 5 件

> 这几件**不是**延后项，是本期就得实现、但前期讨论中被裁掉或容易顺带砍掉的。列在这里防止漏。

| # | 事项 | 落点 | 漏了会怎样 |
|---|---|---|---|
| 1 | **放行名单要能撤销** | `ticket.revoked_at` / `revoked_by` | 批过一次就永久能跑，管理员失去收回手段 |
| 2 | **判定结果快照** | `ticket.stmt_class` / `min_approvers` / `danger_snapshot` | 规则一改，已提工单的级别和审批人看到的不一致，审批失去意义 |
| 3 | **提交人 ≠ 审批人** | 提单时剔除 `created_by` 本人 | 自提自批，整个审批链形同虚设 |
| 4 | **审批人数下限校验** | `policy_approval_matrix.min_approvers` + `require_owner` | L1 库单人说批准就放行，等于没有会签 |
| 5 | **服务端重做 SQL 解析** | 判定内核，不信客户端送来的结论 | 客户端把高危语句说成普通语句，判定形同虚设 |

### 4.3 Phase 1 明确不做（部门相关）

| 能力 | 处理 |
|---|---|
| 部门级授权（FR-1.6，成员自动继承、离职自动失效） | **不做** —— 权限跟随人，管理员逐人配置 |
| 部门 → 角色映射（FR-1.3 的"按部门初始化"） | **不做** —— 角色直接配给人 |
| `sys_user.dept_id` / `dept_name` | **保留为纯属性** —— 只用于列表展示和审计快照，不参与任何权限计算 |

> **为什么砍掉**：权限跟着部门走，意味着"调岗 = 权限变更"，一次组织架构调整会引发批量权限变更 —— 审批、审计、复核全都要跟上。而系统里真正需要"按部门统一管理"的场景，本质上是"批量给一批人配同一角色"，用管理台的**批量勾选**就能覆盖，不需要继承机制。
> **部门属性仍然保留**：审计要能回答"当时他在哪个部门"，管理台也要能按部门筛人。

---

## 5. 与需求文档 FR 编号对照

| FR | 对应表 |
|---|---|
| FR-1.2 ~ 1.6 登录与账号 | `sys_user` `sys_user_role`（**FR-1.3 的部门初始化与 FR-1.6 部门级授权本期不做**，见 §4.3） |
| FR-2.1 ~ 2.8 数据源管理 | `ds_datasource` `ds_credential` `ds_auditor` |
| FR-3.1 ~ 3.12 工作台 | `sys_user_ds_grant` `ds_credential` `ticket`（拦截转工单） |
| FR-4.1 ~ 4.18 工单 | `ticket` `ticket_sql` `ticket_approver` `policy_approval_matrix` |
| FR-5.1 ~ 5.9 审计 | `audit_query_log` `audit_change_log` `audit_export_log` |
| FR-6.1 ~ 6.7 管理 | `sys_role` `sys_user_role` `sys_user_ds_grant` `ds_auditor` |
| FR-DS-1 ~ DS-4 数据源分级 | `ds_datasource.tier` `policy_approval_matrix` `audit_change_log` |
| FR-EX-1 ~ EX-6 导出管控 | `ticket(biz_type='EXPORT')` `audit_export_log` `ds_datasource.export_row_threshold` |
| **FR-GR-1 ~ GR-45 授权体系** | **Phase 1 全部不实现（D2），无对应表** —— 由「放行名单（D14）」部分替代 |

---

## 6. 常见疑问速答

**Q：审批通过一次，以后这条语句就永远免审了吗？**
A：是 —— 这正是 D14「语句放行名单」。放行按**语句模板**记（`UPDATE t_order SET status=? WHERE id=?`），改参数不改模板，仍然免审；换个写法就不匹配，重新走审批。**管理员可以撤销**（`ticket.revoked_at`），撤销后立刻恢复为每次都审。每个库还有 `ds_datasource.is_stmt_whitelist_enabled` 一键关停整个机制。

**Q：判定规则改了，已经在审的工单会怎样？**
A：**不变**。判定结果在提交时快照进 `ticket.stmt_class` / `min_approvers` / `danger_snapshot`，之后不再重算。审批人看到的级别永远和提交时一致。

**Q：为什么不用数据库外键？**
A：三个原因 —— 分库分表与冷热分离预留、线上加外键会锁表、审计归档批量删数据时被 FK 拖死。改由应用层在事务内校验，**索引照建**（所以 `sys_user_ds_grant.ds_id` 有索引）。

**Q：L3 库普通语句免审批，那还要不要建工单？**
A：**要**。工单照建、`min_approvers=0`、直接进 `APPROVED`。这样"所有写操作都有工单号"，审计能串起来。

**Q：一个人调岗了，他的权限会变吗？**
A：**不会**。权限跟随人走，不跟随部门 —— 角色和库级授权都直接配在 `sys_user_role` / `sys_user_ds_grant` 上。`sys_user.dept_id` / `dept_name` 只是纯属性，用于展示和审计。

**Q：一张工单能改多少张表？**
A：可以多张（`ticket_sql` 一行一条语句），但受 R4 规则约束：单工单语句数默认超 10 条即升级审批。

**Q：为什么只有 14 张表了？**
A：D15 主动瘦身。24 张里有一部分是"提前为二阶段建的"（权限点字典、规则表、敏感表、参数表、流转表、结果表），本期用代码常量或合并列代替，**功能一个不少**，加回来时也不需要改现有表结构。清单见 §4.1。
