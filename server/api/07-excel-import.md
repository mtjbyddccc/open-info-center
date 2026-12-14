# 07 · Excel 导入建表接口契约

> **版本** V1.0 ｜ **日期** 2026-12-11（V24）
> **覆盖**：上传解析 1 + 提单 1 + 进度查询 1 = **3 个接口**（审批 / 取消 / 执行入口复用 [02-tickets](02-tickets.md)，列表 / 详情 `bizType` 扩展 `IMPORT`）。
> **状态机**：完全复用工单状态机 `PENDING→APPROVED→EXECUTING→SUCCESS/FAILED`（无 DRAFT 环节，提单即 PENDING / 免审直接 APPROVED）。**执行为异步**：execute 接口立即返回 `EXECUTING`，后台建表 + 分批写入，前端轮询 `GET /tickets/{no}/import-progress` 渲染进度条。
> **审批规则跟随目标库**：授权闸门用该库 `sys_user_ds_grant.can_submit`；审批人数按 `ds.tier × NORMAL` 查 `policy_approval_matrix`；新表无敏感分级记录，不触发就高提升。

---

## 1. 模型红线

| 红线 | 本域体现 |
|---|---|
| **服务端重做解析** | 请求不收列类型 / DDL 结论；类型推断与 DDL 生成全部服务端完成；提单时**重读临时文件重做推断**（预览与提交之间文件可能被换） |
| **变更必走工单** | 建表（DDL）+ 写数据必须提单审批；免审批库（矩阵 min_approvers=0）直接 APPROVED 但仍建单留痕 |
| **文件路径不出服务端** | 磁盘文件名 = 服务端生成 UUID（`dir/{importId}.xlsx`），原始文件名仅展示；路径永不来自客户端 |
| **一文件一单** | `ticket_import_file.ticket_id` 守卫更新（UPLOADED→BOUND），防同一文件提多单 |
| **数据一律 PreparedStatement 参数** | 标识符白名单清洗 + 反引号/方括号包裹；数据值全部 PreparedStatement 批量参数 |
| **失败清理** | 建表成功、写入失败 → 回滚当前批 → **DROP TABLE** → 工单 FAILED；重试先 DROP IF EXISTS 重建 |

## 类型推断口径（采样前 100 行）

- 空白单元格不计类型只记 null；含 NULL → 列可空；全空列 → `VARCHAR(255) NULL`；
- 数值家族内部兼容升级：INT → BIGINT → DECIMAL；数值列混入日期/布尔/文本 → 整列退化 VARCHAR；
- DECIMAL(p,s)：p = 样本最大整数位 + 2（上限 38），s = 样本最大小数位（上限 10）；
- 日期：EasyExcel 已转换的日期单元格 + 常见字符串格式（`yyyy-M-d`、`yyyy/M/d`、含时间）；
- 布尔：true/false/y/n/yes/no/是/否；
- VARCHAR 长度 = 样本最大长 × 1.5，向上取 10/50/255/500 档，超 500 → TEXT / NVARCHAR(MAX)；
- 方言映射：MySQL=INT/BIGINT/DECIMAL/DATETIME/TINYINT(1)/VARCHAR/TEXT；SQL Server=同 INT 系 + DATETIME2/BIT/NVARCHAR；
- 列名 sanitize：空白表头补 `col_N`、非法字符→`_`、数字开头加 `c_`、截 64、重名加 `_2` 后缀、保留字（order/group/desc/user…）加 `_col`；
- 表结构口径：自增 `id` 主键（MySQL `BIGINT UNSIGNED AUTO_INCREMENT` / SQLServer `IDENTITY`）+ `created_at`；MySQL InnoDB+utf8mb4_0900_ai_ci，SQL Server NVARCHAR/DATETIME2；不加二级索引。

---

## 1. 上传 + 解析预览

### POST `/api/v1/datasources/{dsId}/excel-import/parse`

multipart/form-data。解析选定 sheet（默认第一个），固定**首行为表头**。

- 权限点：`submit`（且对该库有 `can_submit` 授权，否则 `40302`）

**请求（multipart/form-data）**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `file` | file | ✔ | .xlsx 文件（≤20MB；魔数校验 PK\x03\x04，改扩展名绕过会被拒） |
| `sheetName` | string | △ | 选定 sheet 名；缺省取第一个 sheet |
| `tableName` | string | △ | 目标表名缺省值；缺省由文件名 sanitize 派生 |

**服务端动作**

1. 校验扩展名（.xlsx）+ 大小上限（默认 20MB）+ 魔数（zip 头 `PK\x03\x04`，防改扩展名）；
2. UUID 落盘临时目录（`dir/{importId}.xlsx`，路径永不来自客户端）；
3. EasyExcel 无头流式读：首行表头、采样前 100 行推断类型、全表同步计数；
   超限拦截：>20MB / >50 万行 / >200 列 → `42201`；
4. 写 `ticket_import_file` 登记行（status=UPLOADED）→ 得 importId；
5. 类型推断 + 列名 sanitize（空表头补 col_N / 重名消解 / 保留字加后缀）；
6. 生成 CREATE TABLE（按 `ds.dbType` 双方言）；目标表名冲突检测（RO_READONLY 账号查 information_schema）。

**响应 `data`（ParseResult）**

| 字段 | 类型 | 说明 |
|---|---|---|
| `importId` | string | 后续提单凭据（UUID） |
| `fileName` / `fileSize` | string / integer | 原始文件信息 |
| `sheetNames[]` | string[] | 全部 sheet 名（供切换重新解析） |
| `selectedSheet` | string | 本次解析的 sheet |
| `totalRows` | integer | 数据行数（不含表头，空行不计） |
| `columns[]` | ImportColumnView[] | `{name, rawHeader, dbType, nullable}`（name 已 sanitize） |
| `previewRows` | string[][] | 前 20 行（值统一转字符串） |
| `ddl` | string | 生成的 CREATE TABLE（目标方言口径） |
| `tableName` | string | 默认目标表名（文件名派生，已 sanitize） |
| `suggestedTableName` | string\|null | 冲突时的建议名（原名_1 递增至不冲突） |
| `warnings[]` | string[] | 空表头补名 / 列重命名提示 |

**失败语义**

| HTTP | code | 场景 |
|---|---|---|
| 422 | 42201 | 非 .xlsx 扩展名 / 魔数不符 / 解析损坏 / 超 20MB / 超 50 万行 / 超 200 列 / 空 sheet / 无表头 |
| 403 | 40301 | 缺 submit 权限点 |
| 403 | 40302 | 对该数据源无 can_submit 授权 |
| 422 | 42202 | 检查目标表失败（目标库不可达 / 凭证异常） |

---

## 2. 提单（Excel 导入建表）

### POST `/api/v1/tickets/excel-import`

权限点：`submit`。**审批规则跟随目标库**：矩阵 `ds.tier × NORMAL`；`can_submit` 闸门；自审禁止 / 候选池 / Owner 强制全复用 `validateApprovers`；免审批（minApprovers=0，如 L1 库）直接 APPROVED 但仍建单留痕。

**请求体**

| 字段 | 类型 | 必填 | 说明 |
|---|---|:-:|---|
| `importId` | string | ✔ | parse 接口返回的导入凭据（UUID） |
| `dsId` | integer | ✔ | 目标数据源 |
| `tableName` | string | △ | 目标表名（缺省由文件名派生；非法字符自动替换） |
| `title` | string | ✔ | 工单标题（≤255 字） |
| `reason` | string | ✔ | 导入原因（≤1024 字） |
| `auditorUserIds` | integer[] | △ | 审批人（免审批库可空；须在候选池、不得含本人） |

**服务端动作**

1. importId 校验：存在、本人上传、未绑定其他工单、文件未过期（→ `40901` / `40301` / `42202`）；
2. **重读临时文件重做类型推断**（红线：不信任解析预览接口的缓存结论）；
3. 目标表冲突再查一次（→ `42202`，提示换名）；
4. 审批人数：矩阵 `ds.tier × NORMAL`；`validateApprovers` 四条规则复用；
5. 写 `ticket`（bizType=IMPORT，import_payload JSON，estScanRows=总行数）；
6. 写 `ticket_sql` 1 行：**CREATE TABLE 全文**（statementType=DDL）—— 审批人能看到完整 DDL；
7. 审批人行 + `markSubmitted` / 免审 `markApprovedFromDraft`；
8. `ticket_import_file.bindTicket`（守卫 UPLOADED，一文件一单）；
9. 审计 `SUBMIT`。

**响应 `data`**：`TicketView`（bizType=IMPORT，`importPayload` 字段下发导入定义）。

**失败语义**

| HTTP | code | 场景 |
|---|---|---|
| 409 | 40901 | 导入文件不存在 / 已过期 |
| 403 | 40301 / 40302 | 非本人文件 / 无 can_submit 授权 |
| 409 | 40902 | 文件已绑定其它工单（含并发绑定） |
| 422 | 42202 | 目标表已存在 / 审批人校验失败 |

---

## 2. 导入进度查询

### GET `/api/v1/tickets/{ticketNo}/import-progress`

前端轮询（建议 1s 间隔），渲染 Navicat 式进度条。可见性与工单详情同口径（提交人 / 审批人 / approve 权限）。

**响应 `data`（ImportProgressView）**

| 字段 | 类型 | 说明 |
|---|---|---|
| `ticketNo` | string | 工单号 |
| `status` | string | 工单态（PENDING/APPROVED/EXECUTING/SUCCESS/FAILED） |
| `phase` | string | PENDING / CREATING_TABLE / INSERTING / SUCCESS / FAILED / INTERRUPTED |
| `totalRows` | integer | 总数据行数 |
| `importedRows` | integer | 已写入行数（每批刷新） |
| `failedRows` | integer | 失败行数（V1 恒 0：单批失败整单失败） |
| `percent` | integer | 服务端算好（0~100），前端直接渲染 |
| `speedRowsPerSec` | integer\|null | 写入速率（行/秒，每 10 批刷新） |
| `errorMsg` | string\|null | 失败原因（含断点批次行数） |
| `startedAt` / `finishedAt` | string\|null | yyyy-MM-dd HH:mm:ss |

**服务端动作**

1. 工单可见性校验（提交人 / 审批人 / approve 权限，→ `40301`）；
2. 进度行未创建（工单未执行）→ 返回 phase=PENDING 全零。

---

## 3. 执行（异步）

### POST `/api/v1/tickets/{ticketNo}/execute`（复用工单接口）

IMPORT 工单的 execute 在 `TicketService.execute` 内**异步分流**：置 EXECUTING（行级守卫，双击只成功一次）→ 审计 EXECUTE → 投递独立线程池 → **立即返回 EXECUTING 视图**。

**后台执行**（`ExcelImportExecutor`，线程池 max=2）：
1. 取 RW_EXEC 凭证直连目标库（与工单执行器同口径，错误码 CRED_MISSING / CRED_DISABLED / CRED_DECRYPT_FAILED / CONNECT_FAILED）；
2. `CREATE TABLE`（DDL 隐式提交）→ phase=CREATING_TABLE → INSERTING；
3. EasyExcel 流式读，每 500 行一批：PreparedStatement `executeBatch` + commit + 进度表 UPDATE（每 10 批刷新速率）；
4. 全部成功 → 进度 SUCCESS + 工单 SUCCESS + 审计 EXEC_SUCCESS + **立即删临时文件**；
5. 失败 → 回滚当前批 → **DROP 建出的表** → 工单 FAILED（错误信息含断点）→ 失败工单保留临时文件供重试（终态超时后清理）。

**崩溃恢复**：执行中 JVM 中断 → 工单卡 EXECUTING → `TicketRecoveryRunner` 启动时收尾 FAILED，进度行置 INTERRUPTED（与其他业务类型同口径）。失败重试从建表阶段重新开始（重试前 DROP 残留表由失败清理保证）。

**响应 `data`**：`TicketView`（status=EXECUTING，立即返回）。

## 3. 生命周期与安全限额

| 项 | 取值 | 说明 |
|---|---|---|
| 文件大小 | ≤ 20MB（`spring.servlet.multipart`） | 解析时二次校验 |
| 行数 | ≤ 50 万行（空行不计） | 超限 42201 |
| 列数 | ≤ 200 列 | 同上 |
| 临时文件保留 | 24h（`infocenter.excel-import.ttl-hours`） | 终态/未绑定超时清理；失败工单终态超时前保留供重试 |
| 执行并发 | 单用户 1 个进行中（42901）；全局线程池 2 | 仿查询并发闸门 |
| k8s 部署 | 单副本；`INFOCENTER_IMPORT_DIR` 建议指到 hostPath 持久卷 | 容器重建不丢待执行文件 |

## FR 对照

- 需求「Excel 导入成一张表（类 Navicat 导入向导）」：上传解析 → 预览确认 → 工单审批 → 异步导入 + 进度可视化。
- 安全模型对齐：工作台只读（SELECT only）不变；导入作为「建表变更」走 IMPORT 工单，审批规则跟随目标库（tier × NORMAL 矩阵 + can_submit 闸门）。
