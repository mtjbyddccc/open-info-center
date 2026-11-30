# InfoCenter · 整体控制链 开发文档（db 版）

> **本文定位**：只讲一件事 —— **一条请求从进来到落地，会被哪些闸门拦住、被谁放行、留下什么痕**，以及权限的三层正交关系。
> 用途：画架构图 / 画控制链泳道图 / 对齐评审 / 开发排期。
>
> | 文档 | 负责什么 | 口径 |
> |---|---|---|
> | `需求文档db.md` | 要做什么、为什么、验收标准 | **V1.0（当前基线）** |
> | `开发文档.md` | 技术选型、表结构、API、部署 | V0.2（**待升级对齐**） |
> | **`开发文档db.md`（本文）** | **控制链与权限模型的单一事实源** | 随 V1.0 走 |
> | **`权限控制图解.md`** | **配图版权限说明（看图就会）** | 随本文走 |
> | `prototype/` | 可交互演示原型 | 与本文一致 |

**阅读约定**：本文所有图节点都有**稳定编号**（`G1`~`G9` 控制链闸门、`L-A/L-B/L-C` 权限三层、`S1`~`S7` 工单状态、`A1`~`A5` 授权状态）。画图时直接用编号，画完回填编号表即可对齐。

---

## 0. 速读：一条变更的完整控制链

### 0.1 主链图（Mermaid）

```mermaid
flowchart TD
    subgraph CL["客户端 · 体验层（不可信）"]
        A1["员工输入 SQL"]
        A2["本地 AST 预解析<br/>（仅体验层，可被绕过）"]
        A3["提交变更请求"]
        A4["只读查询直连执行"]
    end

    subgraph SV["中心服务端 · 强制层（唯一可信）"]
        B1["G1 身份闸<br/>企微扫码 → 角色 → 权限点集合"]
        B2["G2 库闸<br/>用户 × 数据源<br/>查询查 q / 变更查 t"]
        B3["G3 解析闸<br/>服务端 AST 重新解析<br/>不信任客户端结论"]
        B4["G4 范围闸<br/>算可写集合<br/>→ L1 / L2 / L3"]
        B5["G5 授权闸<br/>匹配生效 Grant"]
        B6["G6 审批闸<br/>分级审批"]
        B7["G7 备份闸<br/>执行前备份 + 生成回滚 SQL"]
        B8["G8 执行闸<br/>Executor 唯一写入口"]
        B9["G9 对账闸<br/>客户端 vs DB 侧 双源对账"]
    end

    subgraph DB["数据库 · 最终防线"]
        C1["只读账号<br/>SELECT 直连"]
        C2["变更账号<br/>仅服务端持有"]
        C3["可更新视图 / PG RLS<br/>行范围由 DB 层拒绝"]
        C4["DB 侧审计采集<br/>general_log / pgaudit"]
    end

    A1 --> A2 --> A3 --> B1 --> B2 --> B3 --> B4 --> B5
    A1 --> A4 --> C1
    B2 -->|不通过| X1["拒绝<br/>数据源在客户端不可见"]
    B5 -->|命中 且 autoApprove| B7
    B5 -->|未命中 / 超限 / 等级超出| B6
    B6 -->|审批通过| B7
    B6 -->|驳回| X2["终态 REJECTED<br/>驳回意见必填"]
    B7 --> B8 --> C2
    B2 -->|可提单| C3
    B8 --> B9
    C4 -.DB 侧采集.-> B9
    B9 -->|差异 > 容差 2 条| X3["告警<br/>疑似绕过客户端直连"]
```

### 0.2 ASCII 版（贴进任何工具都不走形）

```
   客户端(体验层·不可信)          中心服务端(强制层·唯一可信)            数据库(最终防线)
 ──────────────────────      ──────────────────────────────      ─────────────────────
  员工输入 SQL                    G1 身份闸                            只读账号
        │                              │                             (SELECT 直连)
        ▼                              ▼                                   ▲
  本地 AST 预解析 ──► G2 库闸 ──► G3 解析闸 ──► G4 范围闸              │
  (可被绕过)          │  q/t 开关   │  重新解析    │  可写集合          │
        │             │             │              │                   │
        │             ▼             ▼              ▼                   │
        │          拒绝        (不信任客户端)   L1/L2/L3               │
        │                                        │                   │
        │                                        ▼                   │
        │                                  G5 授权闸                   │
        │                          ┌─────────────┴─────────────┐     │
        │                    命中+免审                      未命中/超限   │
        │                          │                             │     │
        │                          │                        G6 审批闸    │
        │                          │                             │     │
        │                          ▼                             ▼     │
        │                     G7 备份闸 ◄────────────────────────┘     │
        │                     备份+回滚SQL                              │
        │                          │                                    │
        │                          ▼                                    │
        │                     G8 执行闸 ────────────────────► 变更账号   │
        │                          │                        (仅服务端)   │
        │                          ▼                                    │
        └────────────────────► G9 对账闸 ◄──── DB 侧审计采集 ─────────┘
                                   │
                             差异 > 2 条 → 告警
```

### 0.3 三句话记住整条链

1. **客户端只负责"提出请求"和"提前拦一下"，所有真正的判定都在服务端重做一遍。**
2. **能不能改，不看角色，看「可写集合」** —— 风险等级、审批强度、备份要求全部由它推导。
3. **写账号永远不下发客户端**；行范围由视图 / RLS 在 DB 层拒绝，客户端改包也绕不过。

---

## 1. 信任边界：谁能信、谁不能信

| 层 | 载体 | 可信度 | 为什么 | 兜底 |
|---|---|---|---|---|
| 客户端 | Electron 渲染进程 | ❌ **不可信** | 用户可改包、可注入 | 服务端一律重做解析与判定 |
| 中心服务端 | API + Executor | ✅ **唯一可信** | 平台自己掌控 | —— |
| 数据库 | 视图 / RLS / 审计 | ✅ **最终防线** | 绕过应用层也绕不过 | —— |

**核心原则（写入需求 1.4）**

| # | 原则 | 落地动作 |
|---|---|---|
| 1 | **写路径唯一** | 变更只有服务端 Executor 一个入口，客户端物理上拿不到写账号 |
| 2 | **服务端永远不信客户端** | 工单 SQL、授权申请、命中判定，服务端全部重新 AST 解析重新计算 |
| 3 | **授权约束必须由执行侧强制** | 不接受"申请单写了 where"作为约束；靠视图 / RLS / 谓词校验在 DB 层兜底 |
| 4 | **可写集合是唯一的风险度量** | 一切风险定级、审批强度、备份要求都绑定"平台能保证的最大可写集合" |
| 5 | **审计要有不可绕过的信源** | 核心库开启 DB 侧审计，客户端上报降级为体验层，二者对账 |
| 6 | **客户端是可优化环境，不是可信环境** | 本地拦截是体验层；服务端强制层才是安全底线 |

---

## 2. 三层正交权限模型

> **不是一棵树，是三层正交的平面。** 角色不直接管数据，数据授权也不直接管功能。
> 例：李四是 AUDITOR，能审所有工单，但他自己那条 `t_user` 写授权已过期 —— **审批权 ≠ 变更权**。

> 📖 **配图版见 [`权限控制图解.md`](权限控制图解.md)** —— 5 张 PNG/SVG 图 + 逐图讲解 + 常见疑问速答。
> 只想看图不想看字，直接看下面三张：

**图 A · 三层正交全景**

![三层正交全景](img/04-三层正交全景.png)

**图 B · 权限判定一条龙（我这条 SQL 能不能改）**

![权限判定一条龙](img/01-权限判定一条龙.png)

**图 C · 授权粒度漏斗（表 / 行集 / 单行）**

![授权粒度漏斗](img/02-授权粒度漏斗.png)

### 2.1 分层全景（Mermaid）

```mermaid
flowchart LR
    U["员工<br/>张三 · 李四 · 王五 · 赵六 · 钱七 · 孙九"]

    subgraph LA["L-A 角色 → 功能权限点<br/>「你能用哪些功能」"]
        direction TB
        RA["USER 普通用户"]
        RB["AUDITOR 审核人"]
        RC["ADMIN 管理员"]
        RD["DEV_SENIOR 高级开发"]
        PA["11 个权限点<br/>wb · export · submit · approve · audit<br/>usermgr · role · grant · ds · auditor · cfg"]
        RA --> PA
        RB --> PA
        RC --> PA
        RD --> PA
    end

    subgraph LB["L-B 用户 × 数据源<br/>「你能碰哪些库」"]
        direction TB
        DB1["prod-order-db<br/>L1 核心生产库"]
        DB2["prod-user-db<br/>L1 核心生产库"]
        DB3["log-db<br/>L3 日志库"]
        SW["q = 可查询（直连+下发凭证）<br/>t = 可提单（提交工单/申请）"]
        DB1 --> SW
        DB2 --> SW
        DB3 --> SW
    end

    subgraph LC["L-C 授权 Grant<br/>「能改哪张表的哪些行、哪些列」"]
        direction TB
        G1["主体 subject<br/>操作 operation<br/>对象 ds + table"]
        G2["行范围 row_scope<br/>TABLE · VIEW · RLS · TEMPLATE"]
        G3["规模上限 maxRows<br/>时效 valid_from/to<br/>等级 level · 免审 autoApprove"]
        G1 --> G2 --> G3
    end

    U --> LA
    U --> LB
    U --> LC
    LA -.功能层.- LB
    LB -.库级门闸.- LC
```

### 2.2 L-A 角色 → 功能权限点

权限点定义与系统角色锁定（`prototype/js/data.js` `PERMS` / `PERM_LOCKED`）：

| code | 权限点 | USER | AUDITOR | ADMIN | DEV_SENIOR |
|---|---|:-:|:-:|:-:|:-:|
| `wb` | SQL 工作台（直连查询） | 🔒 | ✓ | ✓ | ✓ |
| `export` | 结果导出（CSV / Excel） | ✓ | ✓ | ✓ | ✓ |
| `submit` | 提交变更工单 / 授权申请 | 🔒 | ✓ | ✓ | ✓ |
| `approve` | 审批工单 | — | 🔒 | ✓ | — |
| `audit` | 审计日志查询 | — | 🔒 | ✓ | ✓ |
| `usermgr` | 用户与角色管理 | — | — | 🔒 | — |
| `role` | 角色权限配置 | — | — | 🔒 | — |
| `grant` | 用户数据源授权 | — | — | 🔒 | — |
| `ds` | 数据源管理 | — | — | 🔒 | — |
| `auditor` | 审核人配置 | — | — | 🔒 | — |
| `cfg` | 系统参数 | — | — | 🔒 | — |

🔒 = 系统角色核心权限，**不可取消**。角色调整**实时生效**（下次请求即校验），无需重新登录。

**用户 → 角色**

| 用户 | 账号 | 部门 | 角色 | 状态 |
|---|---|---|---|---|
| 张三 | zhangsan | 开发部 | USER | 启用 |
| 李四 | lisi | DBA 组 | AUDITOR | 启用 |
| 王五 | wangwu | 平台组 | ADMIN | 启用 |
| 赵六 | zhaoliu | 开发部 | USER | 启用 |
| 钱七 | qianqi | 运维部 | USER | 启用 |
| 孙九 | sunjiu | 开发部 | USER | 停用（离职随企微失效） |

### 2.3 L-B 用户 × 数据源（库级门闸）

| 用户 | prod-order-db (L1) | prod-user-db (L1) | log-db (L3) |
|---|---|---|---|
| 张三 | 查询 ✓ / 提单 ✓ | 查询 ✓ / 提单 ✗ | — |
| 李四 | ✓ / ✓ | ✓ / ✓ | ✓ / ✓ |
| 王五 | ✓ / ✓ | ✓ / ✓ | ✓ / ✓ |
| 赵六 | — | ✓ / ✓ | — |
| 钱七 | — | — | 查询 ✓ / 提单 ✗ |
| 孙九 | — | — | — |

**联动规则**：开 `t` 自动开 `q`；关 `q` 联动关 `t`。
**未授权数据源在客户端完全不可见**：不下发数据源清单、不下发只读凭证、提单页不可选。
**新用户默认零权限**，须管理员显式授权。

### 2.4 L-C 授权 Grant

```
授权 = (主体, 操作类型, 对象范围, 可写集合, 规模上限, 生效时效, 审批级别, 是否命中免审)
```

**四种行范围实现方式**（最关键的区分）

| 方式 | DB 层如何强制 | 行范围性质 | 适用 | 例子 |
|---|---|---|---|---|
| **TABLE 整表** | ❌ 无约束 | 全部行 | L1 | `t_user` 全表 35.2 万行 |
| **VIEW 视图代理** | MySQL 可更新视图 + `WITH CHECK OPTION` | **固定一批行** | L2 | `v_t_order_dept7` → dept_id=7 |
| **RLS 行级安全** | PG 原生 RLS + `FORCE ROW LEVEL SECURITY` | **固定一批行** | L2 | `rls:dept=7` |
| **TEMPLATE 语句模板** | 服务端谓词校验 + 参数化 | **可变的一类行**（每次 ≤N 行） | L3 | `order_no = :order_no` |

> **TEMPLATE 额外做列级约束**：WHERE 骨架匹配（`:param` 视为通配）**且**被写列 ⊆ 模板 SET 列。
> 「授权了 order_no 等值」≠「可以改这张行的任何列」。

**授权台账（生效中）**

| 授权 ID | 主体 | 库 | 操作 | 表 | 行范围（实现） | 可写列 | 上限 | 等级 | 免审 | 有效期 | 状态 |
|---|---|---|---|---|---|---|---|:-:|---|---|---|
| G20261026001 | 张三 | order-db | UPDATE | t_stock | `sku_id = 8801`（VIEW） | qty, updated_at | 1 | L3 | ✓ | 10-26~11-02 | 生效 |
| G2026102001 | 张三 | order-db | UPDATE | t_order | `order_no = :order_no`（TEMPLATE） | **仅** status, updated_at | 1 | L3 | ✓ | 10-20~11-20 | 生效 |
| G2026101802 | 张三 | order-db | UPDATE | t_order | `dept_id = 7`（VIEW） | status, updated_at | 1000 | L2 | ✓ | 10-18~11-18 | 生效 |
| G2026102303 | 钱七 | order-db | DELETE | t_order_item | `dept_id = 7`（RLS） | 全列 | 500 | L2 | ✓ | 10-23~11-23 | 生效 |
| G2026101205 | 赵六 | user-db | UPDATE | t_user | `id = :id`（TEMPLATE） | **仅** nickname | 1 | L3 | ✓ | 10-12~11-12 | 生效 |
| G2026101504 | 李四 | user-db | UPDATE | t_user | 全表 35.2 万（TABLE） | 全列 | ∞ | L1 | ✗ | 10-15~10-16 | 已过期 |
| G2026101006 | 钱七 | order-db | UPDATE | t_order | 全表 356 万（TABLE） | 全列 | ∞ | L1 | ✗ | 10-10~10-11 | 已撤销 |

> 最后两条是**权限收敛**的活证据：一条到期、一条因"范围过大"被审计发现后撤销。平台价值一半在这儿。

---

## 3. 控制链详解：9 道闸

| 闸 | 名称 | 判定内容 | 不通过的后果 | 对应需求 | 落点 |
|---|---|---|---|---|---|
| **G1** | 身份闸 | 企微扫码 → 角色 → 权限点集合 | 登录失败 / 菜单不可见 | FR-7.1 / FR-6.1 | `user` `role` `role_permission` |
| **G2** | 库闸 | 用户 × 数据源：查询查 `q`，变更查 `t` | 数据源不可见、凭证不下发、提单拒绝 | FR-6.1 展开 7.8.2 | `user_datasource_grant` |
| **G3** | 解析闸 | 服务端 AST 重新解析，**不信客户端结论** | 解析失败按变更处理 | FR-4.2 | `ticket.sql_list` |
| **G4** | 范围闸 | 算可写集合 → 定级 L1/L2/L3 | — | FR-4.2 / 4.2 / 4.3 | `ticket.level` `ticket.blast` |
| **G5** | 授权闸 | 匹配生效 Grant（行范围 + 规模 + 等级） | 未命中 → 转人工工单 | FR-GR-14~18 | `ticket.matched_grant_id` |
| **G6** | 审批闸 | L1 二级 / L2 一级 / 命中免审 0 级 | 驳回为终态 | FR-4.9 / FR-4.10 | `ticket_flow` |
| **G7** | 备份闸 | 按等级+库分级备份 → 生成反向 SQL | 备份失败即阻断执行（L1） | FR-4.13 | `backup_snapshot` |
| **G8** | 执行闸 | Executor 唯一写入口，同库串行 | 记录错误与断点，可重新提审 | FR-4.12 / 4.14 / 4.15 | `ticket.sql_list.affected_rows` |
| **G9** | 对账闸 | 客户端上报 vs DB 侧采集，容差 2 条 | 超容差 → 告警 | FR-5.x | `audit_log` `audit_reconcile` |

### 3.1 G4 范围闸：可写集合怎么算

| 语句形态 | 可写集合 | 等级 | 审批 | 备份要求 |
|---|---|---|---|---|
| `UPDATE t SET ... WHERE pk = 常量` | ≤ 1 行 | **L3** | 免审命中 | 行级快照 |
| `UPDATE t SET ... WHERE pk IN (有限枚举)` | = 枚举数 | L3(≤N) / L2 | 免审 / 一级 | 行级快照 |
| `UPDATE t SET ... WHERE 谓词` | 预估行数 | **L2** | 一级 | 受影响行快照 |
| `UPDATE t SET ...`（无 WHERE / 恒真） | 全表 | **L1** | **二级** | 全表快照 + binlog 位点 |
| `INSERT INTO t ...` | 0 行存量 + N 新增 | L2 | 自动 | 新行快照（可反向 DELETE） |
| `DELETE FROM t WHERE ...` | 预估行数 | L2 / L1 | 一级 / 二级 | 受影响行快照 + 反向 INSERT |
| `CREATE / ALTER / DROP / TRUNCATE` | 表结构 | **L1** | **二级** | DDL 回滚脚本或备份 |

**恒真识别（防止"安全剧场"）** —— 服务端 AST 判定，绝不文本匹配：

| 写法 | 语义 | 判定 |
|---|---|---|
| 无 WHERE | 全表 | L1 |
| `WHERE 1=1` | 恒真合取 | L1 |
| `WHERE col >= 0` | 近似恒真 | L1（保守） |
| `WHERE a=1 OR b=1` | 恒真析取 | L1 |

**等级只可上调不可下调**（防人为降级绕过）；**敏感表策略取更严者**（FR-GR-18）。

### 3.2 G5 授权闸：匹配决策树

```mermaid
flowchart TD
    S["语句已 AST 解析<br/>得到 操作 / 表 / 可写集合 / 等级 / 预估行数"] --> F1{"Grant.status = APPROVED?"}
    F1 -->|否| R0["不命中 → 人工工单"]
    F1 -->|是| F2{"四要素全等?<br/>主体 = 申请人<br/>库 = 工单库<br/>操作 = 语句操作<br/>表 = 语句表"}
    F2 -->|否| R0
    F2 -->|是| F3{"预估行数 ≤ maxRows?"}
    F3 -->|否| R1["降级人工工单<br/>FR-GR-17 通知降级原因"]
    F3 -->|是| F4{"行范围匹配?<br/>TABLE 恒真<br/>TEMPLATE 骨架+列集<br/>VIEW/RLS 限定同一列且值不越界"}
    F4 -->|否| R1
    F4 -->|是| F5{"语句等级 ≤ 授权等级?<br/>LEVEL_RANK 比较"}
    F5 -->|否| R1
    F5 -->|是| F6{"autoApprove = true?"}
    F6 -->|是| OK1["自动审批 auto_approved<br/>+ matched_grant_id"]
    F6 -->|否| OK2["命中但需人工确认"]
    F1 -.到期/撤销/被删.-> R0
```

**三条硬规则**
1. `maxRows` 不足 → 不命中，**降级人工**（不是直接拒绝）
2. **语句等级不得超出授权等级** —— L1 语句不能被 L2 授权覆盖
3. VIEW/RLS 授权：WHERE 必须出现 `scopeCol`；若 WHERE 用**字面量**且值 ≠ 授权值 → 越界不命中
   （`WHERE dept_id = 3` 撞上 `dept_id = 7` 的授权会被拒）

### 3.3 G6 审批闸：分级与通道

| 场景 | 审批强度 | 审批人 | SLA 超时策略 |
|---|---|---|---|
| L1 全表 / 不可逆 DDL | **二级审批** | 数据源审核人 + 数据 Owner/安全 | **超时升级，严禁自动通过** |
| L2 行集级 | 一级审批 | 数据源审核人 | 同上 |
| L3 单行级（命中授权） | **0 级 · 自动** | 系统 | —— |
| 命中授权但超规模/等级超出 | 降级为一级/二级人工 | 同上 | —— |
| **回滚工单** | **单人快速审批** | 1 名审核人 | 不占用 L1 二级审批名额 |

### 3.4 G7 备份闸 + G8 执行闸：备份强度

| 可写集合等级 | 备份方式 | 能生成什么回滚 SQL |
|---|---|---|
| L1（全表 / DROP / TRUNCATE） | 全表快照 + binlog 位点 | `RESTORE TABLE t FROM BACKUP '...'` |
| 删列 / 改列 | 受影响列快照 + 原定义备份 | `ALTER TABLE t ADD COLUMN c <原定义>;` |
| L2（行集） | 受影响行快照 | UPDATE→反向 UPDATE / DELETE→反向 INSERT |
| L3（单行） | 行级快照 | 反向 UPDATE |
| 结构变更（ADD COLUMN/INDEX） | 结构回退脚本 + 原定义备份 | `DROP COLUMN` / `DROP INDEX` |
| 新建表 | 同上 | `DROP TABLE` |

**回滚本身也是一次变更**：生成独立回滚工单 → 走快速审批 → 执行前**再做一次备份**（所以**回滚也可再回滚**）→ 全程进审计。

### 3.5 G9 对账闸

| 客户端上报（CLIENT） | DB 侧采集（DB / SERVER） |
|---|---|
| 快、字段丰富、体验层 | 慢、字段少、**最终可信源** |
| 可被改包 / 漏报 | 绕不过 |

| 差异条数 | 判定 | 动作 |
|---|---|---|
| 0 | 一致 | — |
| 1 ~ 2（≤ 容差） | 容差内 | 判为跨端采集延迟，不告警 |
| > 2 | **存在缺口** | 告警：疑似绕过客户端直连 / 上报丢失 |

---

## 4. 状态机

### 4.1 工单状态机

```mermaid
stateDiagram-v2
    [*] --> DRAFT
    DRAFT --> PENDING: 提交
    PENDING --> APPROVED: 审批通过
    PENDING --> APPROVED: 命中授权自动审批 auto_approved
    PENDING --> REJECTED: 驳回（终态）
    PENDING --> CANCELED: 提交人取消
    APPROVED --> EXECUTING: Executor 取队列（同库串行）
    APPROVED --> CANCELED: 提交人取消
    EXECUTING --> SUCCESS: 成功 · 回填 affected_rows
    EXECUTING --> FAILED: 失败 · 记错误与断点
    FAILED --> PENDING: 修正后重新提审
    SUCCESS --> PENDING: 发起回滚 → 生成回滚工单
```

| 编号 | 状态 | 含义 | 可执行动作 |
|---|---|---|---|
| S1 | DRAFT | 草稿 | 提交 / 取消 |
| S2 | PENDING | 待审核 | 审批 / 取消 / 重新提审 |
| S3 | APPROVED | 待执行（已入队列） | 触发执行 / 取消 |
| S4 | EXECUTING | 执行中 | — （等待） |
| S5 | SUCCESS | 已成功 | **发起回滚** |
| S6 | FAILED | 执行失败 | 修正后重新提审 |
| S7 | REJECTED / CANCELED | 终态 | — |

### 4.2 授权状态机

```mermaid
stateDiagram-v2
    [*] --> PENDING: 提交申请
    PENDING --> APPROVED: L3 自动通过 / L2 一级审批 / L1 二级审批
    PENDING --> REJECTED: 驳回（须给改进建议）
    APPROVED --> EXPIRED: 到达 valid_to
    APPROVED --> REVOKED: 管理员 / 数据 Owner 撤销
    APPROVED --> PENDING: 续期重新审批
    EXPIRED --> [*]
    REVOKED --> [*]
```

| 编号 | 状态 | 含义 |
|---|---|---|
| A1 | PENDING | 待审批 |
| A2 | APPROVED | 生效中（可命中免审） |
| A3 | REJECTED | 已驳回 |
| A4 | REVOKED | 已撤销（队列中未执行工单一并作废） |
| A5 | EXPIRED | 已到期（执行前二次校验有效期） |

### 4.3 备份快照状态

| 编号 | 状态 | 含义 |
|---|---|---|
| B1 | CREATED | 已生成（含反向 SQL） |
| B2 | RETAINED | 保留期内（可回滚） |
| B3 | EXPIRED | 超过保留截止 → **回滚按钮失效** |
| B4 | CONSUMED | 已被一次回滚消费（若开启回滚前二次备份则生成新快照） |

---

## 5. 读侧控制链

> 写侧是"能不能改"，读侧是"能看到什么、能不能带走"。

```mermaid
flowchart TD
    R1["只读语句直连执行"] --> R2{"命中敏感表?<br/>t_user / t_payment"}
    R2 -->|t_user PII| R3["列级脱敏<br/>mobile/id_card/email/address<br/>掩码 ****"]
    R2 -->|t_payment 支付| R4["仅后四位<br/>card_no/bank_account/holder"]
    R2 -->|否| R5["原样返回"]
    R3 --> R6{"导出?"}
    R4 --> R6
    R5 --> R6
    R6 -->|t_user 禁止导出| R7["拒绝导出"]
    R6 -->|行数 > 阈值 10000| R8["需审批后导出"]
    R6 -->|正常| R9["允许导出"]
    R9 --> R10["独立审计事件<br/>表/行数/列/文件 SHA-256 指纹<br/>永久留痕"]
```

**敏感表清单**

| 表 | 库 | 分类 | 敏感列 | 脱敏策略 | 导出策略 | 命中后审批级别 |
|---|---|---|---|---|---|---|
| t_user | user_center | PII | mobile, id_card, email, address | 掩码 `****` | **禁止导出** | L2 · 需数据 Owner 审批 |
| t_payment | order_center | 支付 | card_no, bank_account, holder | 仅后四位 | 需安全审批 | L1 · 二级审批 |
| t_order | order_center | 业务 | — | — | 正常 | — |
| t_user_login_log | user_center | 日志 | ip, device_id | — | 正常 | — |
| t_operation_log | logs | 日志 | — | — | 正常 | — |

> **取更严者原则**（FR-GR-18）：命中授权 + 落在敏感表策略内 → 以表策略为准。
> 例：一条 `UPDATE t_user SET nickname=... WHERE id=1` 算 L3，但 t_user 是 PII 表 → 实际按 L2 一级审批。

---

## 6. 审计链路

```mermaid
flowchart LR
    subgraph CL["客户端上报 CLIENT"]
        L1["登录 / 查询 / 导出 / 越权尝试"]
    end
    subgraph SV["服务端记录 SERVER"]
        S1["提交 / 审批 / 执行 / 备份 / 回滚 / 授权全生命周期"]
    end
    subgraph DBC["DB 侧采集 DB"]
        D1["general_log / pgaudit"]
    end
    L1 --> REC["审计中心<br/>分表存储 · 不可篡改"]
    S1 --> REC
    D1 --> REC
    REC --> CON["双源对账<br/>每小时"]
    CON -->|差异 > 2 条| AL["告警管理员"]
    REC --> RET["保留期<br/>变更/授权/导出 3 年<br/>查询 6 个月"]
```

| 动作码 | 含义 | 来源 |
|---|---|---|
| `LOGIN` / `QUERY` / `EXPORT` | 登录 / 查询上报 / 导出数据 | CLIENT |
| `SUBMIT` / `APPROVE` / `REJECT` / `EXEC` / `CANCEL` | 工单生命周期 | SERVER |
| `BACKUP` / `ROLLBACK` | **执行前备份 / 发起回滚** | SERVER |
| `G_REQ` / `G_OK` / `G_NO` / `G_REVOKE` / `G_HIT` | 授权申请/生效/驳回/撤销/**命中免审** | SERVER |
| `VIOLATION` | 越权尝试（伪 WHERE 等） | SERVER |

---

## 7. 画图速查：节点编号表

> 画 draw.io / Visio / PPT 时，**节点名用本文编号**，画完可回填"对应需求"列做交叉检查。

| 编号 | 节点名 | 类型 | 输入 | 判定依据 | 输出 / 落库 | 需求 |
|---|---|---|---|---|---|---|
| G1 | 身份闸 | 菱形 | 企微扫码凭证 | 角色 → 权限点集合 | `session.role` | FR-7.1 |
| G2 | 库闸 | 菱形 | user + ds | `q` / `t` 开关 | `user_datasource_grant` | FR-6.1 |
| G3 | 解析闸 | 处理 | SQL 文本 | 服务端 AST 重解析 | `ticket.sql_list` | FR-4.2 |
| G4 | 范围闸 | 处理 | AST | 可写集合 → L1/L2/L3 | `ticket.level` `ticket.blast` | FR-4.2 / 4.3 |
| G5 | 授权闸 | 菱形 | 语句 + 授权台账 | 4 要素 + 规模 + 等级 + 行范围 | `ticket.matched_grant_id` | FR-GR-14~18 |
| G6 | 审批闸 | 处理 | 工单 | 分级审批 | `ticket_flow` | FR-4.9 |
| G7 | 备份闸 | 处理 | 工单 + 等级 | 备份方式 + 反向 SQL | `backup_snapshot` | FR-4.13 |
| G8 | 执行闸 | 处理 | 已批准工单 | Executor 唯一写入口 | `affected_rows` | FR-4.12 |
| G9 | 对账闸 | 菱形 | 两侧审计 | 容差 2 条 | `audit_reconcile` | FR-5.x |
| L-A | 角色→功能 | 层 | user | 权限点 | `role_permission` | FR-6.1 |
| L-B | 用户×数据源 | 层 | user + ds | q/t | `user_datasource_grant` | FR-6.1 |
| L-C | 授权 Grant | 层 | user + ds + op + table | 可写集合 | `grant` | FR-GR-1 |
| S1~S7 | 工单状态 | 状态 | — | 状态机 | `ticket.status` | FR-4.9~4.16 |
| A1~A5 | 授权状态 | 状态 | — | 状态机 | `grant.status` | FR-GR-5/6/8 |
| B1~B4 | 备份状态 | 状态 | — | 保留期 | `backup_snapshot` | FR-4.13 |

### 7.1 建议分幅（5 张图）

| 图 | 画什么 | 用哪些编号 | 建议尺寸 |
|---|---|---|---|
| **图 1 · 总体架构** | 客户端 / 服务端 / DB 三层 + 信任边界 | 0.1 主链图 | 横向 A3 |
| **图 2 · 权限分层** | L-A / L-B / L-C 三层正交 + 正交关系 | 2.1 分层图 | 纵向 A4 |
| **图 3 · 控制链泳道** | 9 道闸横跨三条泳道，标出每闸的否决分支 | G1~G9 | 横向 A2（最大的一张） |
| **图 4 · 状态机** | 工单 + 授权 + 备份三张状态机并排 | S1~S7 / A1~A5 / B1~B4 | 横向 A4 |
| **图 5 · 数据流与审计** | 审计三来源 → 对账 → 告警 + 读侧管控 | 第 5、6 章 | 横向 A4 |

### 7.2 画图注意

- **G2 与 G5 容易画反**：`G2` 是"这个库你能不能碰"（管理员配的开关），`G5` 是"这个库的这些行你能不能改"（员工申请+审批产生的授权）。前者是**库级**，后者是**行级**。
- **客户端那一层要画成虚线/浅色**，并在图例注明"体验层 · 可被绕过"——这是评审时最容易被质疑的点。
- **写账号只出现在服务端**。任何一张图里如果客户端画着写账号，都是错的。
- **命中免审不是"没有审批"**，图上要画成 `G5 → G6(自动通过)` 的一条绿色支线，不能省略 G6。

---

## 8. 已知缺口（实现与本文的差距）

> 下列 7 项是原型实现相对本文/需求 V1.0 的差距，评审时需明确是"演示简化"还是"待补"。

![权限覆盖地图](img/05-权限覆盖地图.png)

> 覆盖地图：对 `prototype/` 代码逐处核对的现状（✔ 完整 / ◐ 仅前端可绕过 / ✘ 未实现）。
> 逐条说明见 [`权限控制图解.md` 第 5 章](权限控制图解.md)。

| # | 缺口 | 影响 | 建议 |
|---|---|---|---|
| 1 | **敏感表的「命中后审批级别上调」未落地** —— `SENSITIVE_TABLES` 只在导出管控被引用，未回写到等级判定 | `UPDATE t_user ... WHERE id=1` 判 L3 免审，而按 FR-GR-18 应为 L2 一级审批。**这是安全口子** | 在 G4 之后加"表策略取更严者"步骤，产出最终等级 |
| 2 | **L-B 未在客户端真正生效** —— 工作台/提单页数据源下拉硬编码全量，`USER_DS_GRANTS` 只在管理页展示 | 未授权数据源仍可见、可选，FR-6.1 的"不可见"没实现 | 下拉按 `USER_DS_GRANTS[currentUser]` 过滤，提交接口二次校验 |
| 3 | **演示数据自相矛盾** —— 钱七仅授权 `log-db{q,t}`，却持有一条生效的 order-db 授权；赵六在 order-db 上有两张申请单；log-db 已停用仍被 3 人授权 | 演示时"按三层串联推演"会推不通，评审易质疑 | 修正 `USER_DS_GRANTS` 与 `GRANTS` 保持自洽 |
| 4 | **缺「审批授权（L1 二审）」独立权限点** —— 授权审批可见性直接绑死 AUDITOR/ADMIN | 配不出"能审 L1 授权、但不能审工单"的组合；需求里 GRANT_APPROVER / SECURITY 两角色也未实现 | 补 `grant_approve` 权限点 + 两角色 |
| 5 | **无「不能审批自己提交的工单」规则** —— 需求 7.5.4 未写，代码也未校验 | 角色不绑定时存在自提自批 | 增加"提交人 ≠ 审批人"，管理员豁免 |
| 6 | **11 个功能权限点一处都没真正生效** —— `PERMS` 数组只在 `admin.js` 的角色权限矩阵里被读写，无任何页面/动作拿它做判定 | 管理员配的权限点改了等于没改 | 建统一 `can(action)`，客户端按它显隐，服务端逐接口再校验 |
| 7 | **列级脱敏（掩码）没实现** —— `SENSITIVE_TABLES` 里的"掩码显示"只是配置文本，查询结果集里 `mobile/email/id_card` 仍是明文 | PII 表核心保护手段缺失；`t_payment` 的"仅后四位"同理 | 服务端按敏感列做掩码，不靠前端隐藏 |

---

## 9. 相关文档

| 文档 | 关系 |
|---|---|
| `需求文档db.md` | 本文的上游口径（V1.0），第 4 章权限体系、第 7.5 工单为本文的直接来源 |
| `权限控制图解.md` | **配图版权权说明**（5 张图 + 逐图讲解 + FAQ + 覆盖地图） |
| `db_design/` | **Phase 1 表设计**（**14 张表** + 判定矩阵落地 + 语句放行名单 + 状态机 + 可执行 DDL，入口见 `db_design/README.md`） |
| `开发文档.md` | V0.2 技术方案，表结构 / API / 部署，**需按 V1.0 升级对齐**（重点：Grant 八要素表、备份快照表、授权命中字段） |
| `prototype/js/rollback.js` | G7 备份闸 + 回滚链路的可运行实现 |
| `prototype/js/grant.js` | G4 范围闸 + G5 授权闸的可运行实现 |
| `prototype/js/data.js` | 全部演示数据（用户 / 角色 / 数据源 / 授权台账 / 敏感表） |
| `doc/img/_render.js` | 图片再生成脚本（改 Mermaid 源码后 `node doc/img/_render.js`） |
| `doc/img/_check.js` | Mermaid 语法校验脚本（`node doc/img/_check.js <md文件>`，校验文档里的图能否渲染） |

---

## 10. 运维审计
需求分析：
数据库审计客户端左侧SQL工作台那块区域新增运维审计模块，该功能为了给运维人员直接用高权限账号操作数据库的操作留痕，比如需要刷新销售记录相关广告费，该操作可能就是一段描述没有SQL语句的验证，然后我这边需要留痕做一个日志方便以后追责，需要你对已有的审计表看下能否结合。如果不能的话就需要设计新的物理表。
运维人员在运维审计模块申请
新建表 ops_operation_log
新增opsaudit 同时也需要工单审核那一套，目前的话可以简单点，提交的话user就可以提交申请但是审核人必须是至少一个opsaudit
保留期暂时不限制
你再评审下
---
## 11.口径审计
需求分析：
数据库审计客户端左侧SQL工作台区域新增口径审计模块，该功能为了让技术人员修改口径后能够及时反映在数据治理相关表里并且同步到openmetadata数据治理平台。目前我们的指标规范数据是例如
指标名称	存储位置	来源库	来源表	指标类型	owner	域	聚合类型	计量单位	更新周期	指标描述	业务缩写(派生/衍生=维度缩写_原子指标)	分析维度	计算公式	过滤条件	指标来源表	依赖字段	适用场景	反面口径	指标状态									
大存储层库位	192.168.3.91	dws	dws_inv_main_wh_detail_d	派生指标	dhy	inv	Sum	Count	Day	存储层大尺寸的空库位	big_loc	wh	sum(1)	LocationType = 2 and LocationSizeType=1		LocationType，LocationSizeType	仓储	财务	active									
要求：
指标类型分为：原子指标，派生指标，衍生指标
聚合类型分为：Average，Count，Max，Median，Min，Mo后者de，Other，Percentage，Ratio，Standard Deviation，Variance，Sum
计量单位分为：Count，Dollars，Events，Percentage，Requests，Size，Timestamp，Transactions,无单位，标识，编号
更新周期分为：Day，Second，Minute，Hour，Week，Month，Quarter，Year
服务状态分为：active，draft，deprecated

后续需要根据该表内容对openmetadata的指标部分做更改，其中描述部分展示，目前openmetadata部分的内容请参考E:\Gitlabprojects\Myproject\OpenMetaData下的om_metrics,om_metrics_columns,om_metrics_domain,om_metrics_lineage,om_metrics_tags

放在center_security，需要满足创建指标，修改指标，删除指标的功能
同步方式我的想法是审计日志产生和修改OM是一条线做的，例如A要修改口径，口径修改后center_security留下审计表，同时会根据审计表gov_metric对口径进行更改，对om的操作可以异步，需要在前端显示一个状态，例如正在上传OM，上传成功。
需求我想都在一个服务里，然后在这个项目页面申请了，同时后台对OM操作，数据安全页面能够反映当前口径修改状态，