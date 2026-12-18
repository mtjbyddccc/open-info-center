# 07 · 指标台账（Metric Registry）接口契约

> **版本** V1.0（指标台账升级，对应设计文档 v1.2）｜ **日期** 2026-12-18
> **状态**：设计稿（对应《指标台账设计文档》doc/指标台账设计文档.md v1.2，2026-12-17 评审通过）；**未实现**。
> **替代关系**：本模块完成后承接 `06-ops-gov.md` §2 指标口径台账（`gov_metric` 单表）的全部读写路径，
> 旧接口对照见 §9。**计算参数台账（06-ops-gov §3）不受影响**，继续走 `/gov/calc-params/*`。
> **需求来源**：指标台账升级——「指标 + version + tag」体系，支持版本回滚与级联跟随（设计依据见
> 《指标台账设计文档》附录 A 评审记录）。
> **权限点**：沿用 `governance`（数据治理 / 口径台账维护），ADMIN 恒有，自定义角色可勾配。

---

## 目录

- [0. 通用约定](#0-通用约定)
- [1. 存储模型速览（四层 + 一留痕）](#1-存储模型速览四层--一留痕)
- [2. 指标管理（master 层）](#2-指标管理master-层)
- [3. 变体与版本（variant / version 层）](#3-变体与版本variant--version-层)
- [4. 依赖管理（dependency 层，第 2 期）](#4-依赖管理dependency-层第-2-期)
- [5. 审核环节（apply / approve / reject）](#5-审核环节)
- [6. OM 同步（第 4 期，服务端内部约定 + 2 个运维接口）](#6-om-同步第-4-期)
- [7. 数据结构](#7-数据结构)
- [8. 存量迁移（第 1 期交付）](#8-存量迁移第-1-期)
- [9. 旧接口对照（gov/metrics 系列）](#9-旧接口对照)
- [10. 错误码汇总](#10-错误码汇总)

---

## 0. 通用约定

- 路径前缀 `/api/v1/metric-registry`；响应统一 `{code, msg, data}` 包装；分页 `PageResult`。
- 权限点：全部接口要求 `governance`（40301）。
- 所有写操作留审计（`AuditCategory.DATASOURCE`）：`METRIC_CREATE` / `METRIC_CHANGE` / `METRIC_DELETE` / `METRIC_PUBLISH` / `METRIC_ROLLBACK` / `METRIC_DEPRECATE` / `METRIC_MIGRATE`。
- **审核形态分两档**（2026-12-17 评审定稿，见设计文档 §6.5）：

| 操作 | 审核形态 | 通过后动作 |
|---|---|---|
| 发布 / 回滚 | **单人审核**：口径审核池勾 1 名（不能选自己） | 锁内重算级联 → 单事务执行发布/回滚 + 全量级联 → AFTER_COMMIT OM 同步 |
| 废弃 / 删除 | **多人会签（全票通过制）**：按血缘快照逐个通知全部下游 owner | 原子+下游一起级联废弃 + 依赖记录清除 + OM 硬删下线 |

- **DDL 全部建 NULL**（草稿允许半成品），「发布态必须非空」由服务端发布校验执行，缺失一次性返回 42201。
- 逻辑外键（不建 FOREIGN KEY）；Flyway 脚本交付（`V2x__metric_registry.sql`）。

---

## 1. 存储模型速览（四层 + 一留痕）

```
metric_master        指标身份（1 行/指标；metric_name/metric_type 创建后不可改）
  └─ metric_variant  变体 = 指标 + tag（1 行/tag）；omMetricName / OM 同步 5 列 / current_version_id 指针
      └─ metric_version  版本（变体内 v1→v2…，口径快照，published 只读；change_log / cascade_type）
          └─ metric_dependency  依赖钉扎（派生/衍生专用，钉上游原子具体版本 id）
metric_om_sync_log   OM 同步留痕（失败重试 + 对账依据；第 4 期启用，建表随第 1 期出）
```

| 表 | 关键列 | 唯一键 |
|---|---|---|
| `metric_master` | metric_name / business_abbr / metric_type / owner / domain / scene / analysis_dims / deleted | uk_metric_name |
| `metric_variant` | metric_id / tag / om_metric_name / status / current_version_id / om_metric_id / om_metric_fqn / synced_to_om / synced_at / last_error | uk_metric_tag(metric_id, tag) |
| `metric_version` | variant_id / version / status / 快照区 / change_log / om_synced / published_at / published_by / cascade_type | uk_variant_version(variant_id, version) |
| `metric_dependency` | metric_version_id / dep_metric_id / dep_version_id（钉扎） | uk_dep(metric_version_id, dep_metric_id) |
| `metric_om_sync_log` | variant_id / op / target_version_id / om_metric_name / request_body / response_body / status / retry_count / last_error | idx_variant_time |

完整 DDL 见设计文档 §2。**不变式**：任何已发布派生/衍生的依赖 pin ≡ 其依赖原子的当前 active 版本（两头堵：选择只能选最新 + 发布时强制对齐）。

---

## 2. 指标管理（master 层）

### 2.1 分页列表

#### GET `/api/v1/metric-registry/metrics`

权限点：`governance`。

| 参数 | 类型 | 说明 |
|---|---|---|
| `keyword` | string | 模糊匹配（名称 / 英文名 / 缩写） |
| `metricType` | string | atomic / derived / derivative |
| `domain` / `owner` | string | 精确过滤 |
| `status` | string | draft / published |
| `pendingOnly` | boolean | `true` 只返回「待补全」行 |
| `page` / `size` | integer | size ≤ 200；按 `updatedAt` 倒序 |

**响应 `records[]`**：master 字段 + `variants[]`（每变体：variantId / tag / status / currentVersionId / syncedToOm / omMetricFqn）+ `pendingFields[]`（待补字段名清单，空 = 已补全）。

### 2.2 新建指标（一次建三层，无审核）

#### POST `/api/v1/metric-registry/metrics`

一次提交建三层：master 身份 + variant（tag / omMetricName）+ v1 草稿。**不审核**（未生效无风险），建完即可编辑发布；派生/衍生需带 `dependencies`（≥1 个原子指标）。

**请求体**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `metricName` | string(200) | ✔ | 全局唯一，创建后不可改 |
| `metricType` | string | ✔ | atomic / derived / derivative，创建后不可改 |
| `owner` / `domain` / `scene` | string | ✔ | 必填归属字段（domain 升版字段，新建时随首版落快照） |
| `businessAbbr` / `analysisDims` | string | — | 选填 |
| `variant.tag` | string(128) | — | 缺省 `default`；创建后不可改 |
| `variant.omMetricName` | string(64) | ✔ | 字母开头，仅字母/数字/下划线；OM 幂等键 |
| `version.*` | 部分 | | 快照区字段（§7.2），草稿允许缺失 |
| `dependencies` | 派生/衍生 ✔ | | `[{depMetricId}]`，≥1 个；候选只含原子指标 active 变体 |

**响应 `data`**：`{ "masterId": 1, "variantId": 2, "versionId": 3 }`

错误码：`42201` 名称缺失/超长/重复、omMetricName 格式非法、派生未带依赖；`40901` 数据源不存在。

### 2.3 详情

#### GET `/api/v1/metric-registry/metrics/{id}`

master + 变体清单（各含 active 版本概要 + OM 同步状态）。

### 2.2a 更新非版本触发字段（原地，不升版）

#### PUT `/api/v1/metric-registry/metrics/{id}`

- 可更新：`businessAbbr / owner / scene / analysisDims`；
- `metricName / metricType` → `42201`（改名=新建）；
- `domain` 已改判**升版字段**（2026-12-17 评审）→ 传 domain 返回 `40902` 并提示走「复制 active 为新草稿 → publish/apply」。

### 2.3b 删除指标（提交会签审核）

#### DELETE `/api/v1/metric-registry/metrics/{id}`

**审核提交入口**（多人会签 §5.3）。全票通过后执行：软删 master + 删全部变体 + 下游派生/衍生级联废弃 + metric_dependency 引用记录清除 + OM 实体硬删。

- 请求体：`{ "auditorUserIds": [由系统按血缘快照自动生成，无需前端勾选] }`（形态实施时定稿）

### 2.3 血缘查询

```
GET /api/v1/metric-registry/metrics/{id}/downstream      # 全部下游（递归，含各跳指标与依赖路径）
GET /api/v1/metric-registry/metrics/{id}/upstream        # 上游原子（派生/衍生用）
GET /api/v1/metric-registry/atoms?keyword=&tag=          # 依赖下拉候选：metricType=atomic 且有 active 变体
GET /api/v1/metric-registry/variants/{variantId}/detail  # 依赖 chip 抽屉：原子变体 active 版本口径全文
```

`atoms` 候选按**变体（variantId）**返回——依赖钉的是变体 active 版本；多 tag 下拉区分展示（`原子B（电商）`），tag 不参与匹配（§10-2）。

---

## 3. 变体与版本（variant / version 层）

### 3.1 接口清单

```
POST   /api/v1/metric-registry/metrics/{id}/variants                  # 新建变体（tag + omMetricName + 首版快照 → v1 草稿）
GET    /api/v1/metric-registry/variants/{variantId}                   # 变体详情（active 全文 + 版本清单）
GET    /api/v1/metric-registry/variants/{variantId}/versions          # 版本历史（cascade_type / change_log / 快照）
GET    /api/v1/metric-registry/versions/{vid}/diff?to={vid2}          # 版本差异（字段级，仅快照区字段）
PUT    /api/v1/metric-registry/versions/{vid}                         # 编辑草稿（仅 draft 且无进行中工单；published 409；审核中 40911）
POST   /api/v1/metric-registry/versions/{vid}/edit                    # 复制 active 为新草稿（已有草稿时幂等返回）
DELETE /api/v1/metric-registry/variants/{variantId}                   # 删除变体（非 default 且无下游，无需审核）
```

### 3.2 编辑草稿

#### PUT `/api/v1/metric-registry/versions/{vid}`

- 仅 `status=draft` 可编辑；published 版本只读（409，提示走「复制为新草稿」）；
- 有进行中审核工单 → `40911`「该草稿正在审核中」（草稿冻结，§6.5 第 7 条）；
- **sourceTable / bizDesc / metricDesc 属编辑字段**（读当前值），随本接口原地保存，不升版；
- **domain 修改走本接口**（升版字段，2026-12-17 评审改判，从 master PUT 移出）。

### 3.3 版本差异（diff）

#### GET `/api/v1/metric-registry/versions/{vid}/diff?to={vid2}`

字段级对比，**仅快照固化字段**（expression / filterCondition / antiCaliber / aggType / unit / customUnit / updateCycle / depFields / dsId / storageLocation / dbName / tableName / domain）。
`sourceTable / bizDesc / metricDesc` 读当前值，**不在 diff 范围**（2026-12-17 评审）。

---

## 4. 依赖管理（第 2 期）

- 派生/衍生指标的依赖 = **可搜索下拉多选**，候选 = 台账全部原子指标名（`GET /atoms`）；
- 选择范围锁定原子**最新 active 版本**；发布时强制对齐（钉扎校验，过期拦截重钉）；
- 依赖构成变化（增删依赖指标）= 升版，走 metric_dependency；
- 依赖随版本草稿管理（PUT versions/{vid} 的 `dependencies` 数组），无独立 CRUD 接口；
- **存量补录责任 = 派生指标自己的 owner**（Q7）；二期告警才通知双方（派生 owner + 原子 owner）。

---

## 4.x 提交发布 / 回滚 / 废弃（apply 审核式）

### 4.1 提交发布审核

#### POST `/api/v1/metric-registry/versions/{vid}/publish/apply`

```
POST /versions/{vid}/publish/apply（body: { auditorUserId }）
  → 草稿格式校验 + §11 必填逐项校验（一次性报全 42201）
  → 依赖钉扎校验：草稿依赖 pin ≡ 各原子当前 active
      不一致 → 40912 提示「上游 B 已升级到 v(n+1)，请确认跟随新版后重提交」
      （内容是用户改的，依赖重钉是系统做的，前端弹窗确认「跟随上游新版」后重提交）
  → 生成级联计划（内存递归遍历），快照进工单 payload
  → 建 biz_type='METRIC' 工单（单人审核，minApprovers=1）
  → 草稿冻结（编辑接口 40911）
approve → 锁内二次查库乐观校验（40912）→ 单事务「发布 + 全量级联」
  → AFTER_COMMIT OM 同步（失败不影响台账，留痕补偿）→ 留审计
reject → 草稿解锁，可改后再提交
```

**乐观校验冲突**（Q4 拍板）：apply 入口与 approve 锁内二次查库，台账现状与工单快照不一致
（上游已升级 / 指针已移动 / 血缘已变化）→ 拒绝（`40912`）并明确告知冲突原因；前端保留已填内容，改后重提。

### 4.2 回滚审核

#### POST `/api/v1/metric-registry/variants/{variantId}/rollback/apply`

- 请求体：`{ "targetVersionId": number, "auditorUserId": number }`
- 级联回滚计划（回拨/无匹配新建清单）快照进工单；审核通过即全量级联回滚（§4.3）。

### 4.3 废弃 / 删除审核（多人会签）

#### POST `/api/v1/metric-registry/variants/{variantId}/deprecate/apply`
#### DELETE `/api/v1/metric-registry/metrics/{id}/apply`

**会签链路（Q5 拍板 2026-12-17，唯一的多人会签场景）**：

```
提交废弃/删除 → 按 metric_dependency 血缘找出全部下游派生/衍生指标（血缘快照锁定会签池）
  → 逐个通知下游 owner 评审（如 40 个下游 = 40 个会签人）
  → 全票通过制：39 通过 + 1 驳回 = 废弃失败
  → 驳回后二次发起同样的审批：只通知上次驳回的那 1 人（已通过者不重复打扰，也不能改主意——通过是终态）
  → 全部通过 → 执行：原子与下游派生/衍生一起级联废弃
     + metric_dependency 依赖记录清除（Q12 ①）+ OM 硬删下线 + 留审计
```

- **会签池以提交那一刻的血缘快照为准**——审批期间新增的依赖不在本次范围；
- 工单形态：复用 ticket 会签模型，minApprovers = 血缘快照里的全部下游 owner 数（全票通过制）；
  驳回状态按人记录，二次发起只通知未通过者（通过是终态）。

---

## 5. 审核环节（公共链路）

### 5.1 审核工单（复用现有 ticket 模型）

```
POST /api/v1/metric-registry/tickets/{ticketId}/approve    # 审核通过（单人制：1 票即生效；会签制：全票才生效）
POST /api/v1/metric-registry/tickets/{ticketId}/reject     # 驳回（草稿解锁，可改后再提交；废弃会签驳回者记录在案）
```

- 发布/回滚：approve 通过 → 锁内乐观校验 → 单事务「发布 + 全量级联」→ OM 同步 → 审计；
- 废弃/删除：会签全票通过 → 级联废弃 + 依赖记录清除 + OM 硬删 → 审计；
- 级联计划在**提交审核时**生成并快照进工单（payload.before/after 模式）；审核详情页展示完整下游清单。

### 5.2 草稿冻结与并发边界

- 提交审核后草稿锁定（编辑接口 `40911`「该草稿正在审核中」），驳回解锁；冻结对象 = 该份草稿；
- 审批与级联执行同事务/行锁串行：后到者锁内按最新台账重算后执行；
- 提交时乐观校验（§4.6 二次查库）拦截过期提交（40912），冲突原因明确告知，前端保留已填内容；
- 兜底：审计日志记录实际执行清单 + OM 对账任务。

### 5.3 废弃/删除会签细节（2026-12-17 评审定稿）

1. **会签池 = 提交那一刻的血缘快照**（全部下游 owner，含各跳）；
2. **全票通过制**（40 个下游 = 40 票全通过；39+1 驳回 = 失败）；
3. **驳回重审只通知驳回者**；通过是终态，不能改主意；
4. 全票通过 → 原子+下游一起级联废弃 + 依赖记录清除 + OM 硬删下线；
5. 审批期间新增依赖的指标不在本次范围，走自己的废弃流程。

---

## 6. OM 同步（第 4 期）

### 6.1 运维接口

```
POST /api/v1/metric-registry/variants/{variantId}/om-resync     # 手动重推单个变体（对账兜底）
GET  /api/v1/metric-registry/variants/{variantId}/om-logs       # OM 同步留痕（metric_om_sync_log 倒序，分页）
```

### 6.2 同步策略（服务端内部约定，无独立接口）

| 场景 | 动作 |
|---|---|
| 变体首次发布 | 推送（创建） |
| 发布新版本（含级联跟随） | 按 omMetricName 更新（create_or_update + description PATCH 兜底） |
| 回滚（含级联回滚） | 更新回滚后 active 内容 |
| 变体 deprecated / 删除 | 硬删除 OM 实体（`?hardDelete=true&recursive=true`，404 幂等） |
| omMetricName 修改 | 硬删旧实体 + 推送新实体（血缘本就需重建） |
| 一期范围 | 仅推 tag='default' 变体 |

**枚举外值推送（Q10 拍板 2026-12-17）**：聚合类型、计量单位自主填写；推送时归一大写枚举——
命中 OM 枚举 → 正常填 metricType / unitOfMeasurement；**枚举外 → 不填枚举位、原值拼进 description**
（不拒推、不降级推假值）。现有 `OmMetricPushService` 强校验枚举逻辑需放宽。

保障：先台账后 OM（失败不影响台账生效）、metric_om_sync_log 留痕、失败重试、定时对账、手动重推。

---

## 7. 数据结构

### 7.1 master 层（MetricRegistryMasterDTO）

| 字段 | 说明 |
|---|---|
| `id` / `metricName`（UK，中文）/ `businessAbbr` / `metricType` / `owner` / `domain` / `scene` / `analysisDims` | 身份字段；metricName/metricType 创建后不可改（服务端拒绝 UPDATE） |
| `deleted` | 软删标记（0 在用 / 1 已删） |
| `variants[]` | 各变体概要：`{variantId, tag, status, currentVersionId, syncedToOm, omMetricId, omMetricFqn, syncedAt, lastError, pendingFields[]}` |

### 7.2 version 快照区（版本触发字段，随版本固化）

| 字段 | 必填 | 说明 |
|---|:-:|---|
| `expression` | ✔ | 计算公式，推 OM metricExpression.code |
| `aggType` | ✔ | **自主填写**（2026-12-17；推 OM 时枚举外值进描述） |
| `unit` | ✔ | **自主填写** |
| `customUnit` | 条件 | 自定义单位（unit 无法归一枚举时附填） |
| `updateCycle` | ✔ | OM granularity 8 种下拉（维持枚举） |
| `storageLocation` / `tableName` | ✔ | 表名自动转小写 |
| `dsId` / `dbName` | — | 选填（dsId 有「不指定」选项，Q6） |
| `filterCondition` / `antiCaliber`（不适用场景） | — | 选填，升版字段 |
| `depFields` | 原子✔ | 派生/衍生恒 NULL（依赖走依赖表） |
| `changeLog` | ✔（发布时） | 本版本变更说明，发布必填 |

### 7.4 读当前值字段（2026-12-17 评审，不随版本冻结）

| 字段 | 说明 |
|---|---|
| `sourceTable` 来源表说明 / `bizDesc` 业务描述 / `metricDesc` 指标描述 | 原地更新不升版；随 PUT metrics/{id} 之外的「编辑当前值」入口保存；diff 不含 |

### 7.5 dependency 行

`{ metricVersionId, depMetricId, depVersionId }`——dep_version_id 恒等于发布时刻原子 active，无改选入口。

### 7.5a dependency 候选（Q7）

```
GET /api/v1/metric-registry/atoms?keyword=
→ [{ variantId, metricId, metricName, tag, activeVersionId }]   # 候选 = 全部原子指标 active 变体（可搜索）
```

---

## 8. 错误码汇总

| HTTP | code | 场景 |
|---|---|---|
| 403 | 40301 | 无 `governance` 权限 |
| 404 | 40901 | 指标 / 数据源 / 版本 / 变体不存在 |
| 409 | 40902 | 状态不允许（published 重编辑、PUT 传 domain、已废弃重推等） |
| 409 | 40911 | 该草稿正在审核中（草稿冻结） |
| 409 | 40912 | 提交时并发冲突（乐观校验不一致：告知原因，前端保留已填内容） |
| 422 | 42201 | 必填缺失（一次性报全 42201）/ 名称重复 / omMetricName 格式非法 / 未勾审核人 / 审核人资格不符 |

---

## 9. 存量迁移（第 1 期，Flyway `V2x__metric_registry_migration.sql`）

每条 `gov_metric` → master + variant(default tag) + version v1 published 三行；status 映射：
`active → published + 指针指向`；`draft / deprecated → published v1`（草稿变体 current_version_id=NULL）。

- **必填缺失的存量行**：照迁不误 + change_log 记「待补：字段A、字段B」+ 列表页标红，
  不阻断查询与回滚、禁止发布新版本；
- **派生/衍生 depFields 不迁移**：需各自 owner 用可搜索多选框重录依赖后重新发布（Q7）；
- **ds_id 空的行正常迁移不打标**（Q6 选填）；
- 源表 `gov_metric` 全周期保留（迁移后即刻只读，全部迭代完成 + 新链路稳定后才下线，Q2）；
- 迁移脚本幂等（按 metric_name 判存在跳过）；审计 METRIC_MIGRATE。

校验清单见设计文档 §8.4。

---

## 10. 旧接口对照（原 gov/metrics 系列的下场）

| 现有接口 | 新模型下 |
|---|---|
| GET/POST /gov/metrics、GET /{id} | 由 §2 列表/详情/新建承接（四层模型） |
| POST /gov/metrics/apply（建工单） | 由 §4 publish/apply 承接（工单模型复用，勾 1 人） |
| PUT /{id}/apply、DELETE /{id}/apply | 由「编辑草稿→publish/apply」「废弃/删除会签」替代 |
| POST /{id}/resync | 由 §6 om-resync 承接（粒度变体级） |
| GET /{id}/auditors | 复用平台级口径审核池（ds_id=0, kind=CALIBER），形态同构 |

过渡期：旧接口在接口层切换完成前保留可用（与源表全周期保留同期策略），切换完成后下线。
**计算参数台账（/gov/calc-params/*）不受影响。**

---

## 11. FR 对照与实施排期

| 期 | 内容 | 契约章节 | 状态 |
|---|---|---|---|
| 1 | 四表 DDL + 原子 CRUD + 草稿-发布-回滚 + 版本历史/diff + 存量迁移 | §2 / §3 / §8 | ⬜ |
| 2 | 派生/衍生：依赖可搜索下拉多选 + 依赖内容预览抽屉 | §4 / §7.5a | ⬜ |
| 3 | 级联引擎（跟随/回滚/预览/影响分析）+ 提交时乐观校验（40912）+ 废弃/删除多人会签 | §4 / §5 | ⬜ |
| 4 | OM 同步：更新为主（枚举外值进描述）+ 留痕/重试/对账 | §5 / §6 | ⏸ 沿用 OmMetricPushService 已验证路径 |

每期可独立验收；第 3 期依赖第 1 期版本机制，第 2、3 期可并行开发。
