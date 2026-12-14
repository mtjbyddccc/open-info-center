# AI 协作规则 · InfoCenter（数据库审计客户端）

> 本文件是仓库级 AI 规则（Copilot / 其他 AI 工具通用）。改动本项目前请先读完本文件。
> 规则更新时机：踩到新坑、确定新约定、或发现本文件与代码不一致时，**同步改这里**。

## 1. 项目是什么

生产库「数据库审计客户端」：本地桌面客户端（Electron）负责 SQL 编辑 / 只读直连查询 / 本地拦截 / 提单，
轻量中心服务负责企微登录、工单审批、**变更执行（唯一写入口）**、集中审计留痕。

| 层 | 技术 |
|---|---|
| 后端 `server/` | Spring Boot 3.3.5（`java.version=21`，本机跑 JDK 23）、MyBatis 3.0.3、Flyway、JJWT、jsqlparser |
| 前端 `client/` | Vue 3 + Vite 5 + TypeScript + vue-router(hash) + pinia + Electron 30 |
| 库 | MySQL 8 · `center_security`（`mysql8-test.nbhooya.net:3307`，`dev_security`） |
| 安全 | **没有 Spring Security**：Bearer Token + 自定义 `JwtAuthFilter` + `@RequiresPerm` 切面 |

## 2. 本地怎么跑 / 怎么验证

```powershell
# 后端（8099）· 机密在 server/.local/env.ps1（已 gitignore，不要改、不要外传）
cd server; .\scripts\start-local.ps1

# 前端（5173，/api 代理到 8099）
cd client; npm run dev
```

改完**必须**验证（这三条是硬要求，别跳）：

| 改动 | 验证命令 |
|---|---|
| 后端 Java / Mapper | `mvn -DskipTests compile`（路径见下），**改动后必须 Stop 8099 再重启** |
| 前端 TS / Vue | `npx --no-install vue-tsc --noEmit`，且**真跑一次页面**（见坑 #2） |
| 接口行为 | `node server/scripts/smoke-ops-gov.mjs` 等脚本，或临时 node 脚本（用完即删） |

- Maven：`C:\Users\Hooya\tools\apache-maven-3.9.9\bin\mvn.cmd`
- JDK：`C:\Users\Hooya\.jdks\openjdk-23.0.2`
- 测试账号（初始口令 `123456`）：`sam`(ADMIN，13 个权限点) / `raphael`(AUDITOR) / `liangxinyu`(USER+DBA+OPS，无 approve / audit)

## 3. 红线（绝对不要做）

1. **不要擅自 `git commit` / `git push`**：只有用户明确说「提交 / commit / 推送」才执行；多轮迭代未收敛时改动留在工作区。
2. **不要改已执行过的 Flyway 迁移文件**（改注释也算），否则 checksum mismatch 应用起不来。需要变更就新增 `V{n+1}__xxx.sql`。
3. **不要删审计**：`audit_change_log` 是 append-only。要纠正就补一条 `source='SERVER'`、`operator_role='SYSTEM'` 的说明记录。
4. **不要在共享 / 真实库上用界面点「会落库的控件」做验证**：界面联调只做只读断言（渲染、尺寸、文案、DOM 结构）；写操作走接口脚本或专门的测试数据。
   历史事故：测弹窗时把 `sam` 的 ADMIN 改成 USER、用「清空必填再点」验证开关仍落库并刷新了 `updated_at`。
5. **不要用 PowerShell 传中文写库 / 写文件**：PS 5.1 下 `Invoke-RestMethod` 解析中文会变 `?`（0x3F），`Set-Content -NoNewline` 会用 GBK 落盘。
   改业务文件优先用编辑工具；必须用 PowerShell 时按 `[System.IO.File]::WriteAllText($p,$s,[System.Text.UTF8Encoding]::new($false))`，且**先确认读到了内容再写**（读失败会写空文件）。
6. **不要为了省事重写整个文件**：先 `read_file` 看全量上下文，做最小替换；模板里已有的区块、表格列、computed 不能丢。
   历史事故：`ProInfo.vue` 整文件被回退，整块已完成功能丢失。

## 4. 权限模型（最容易改错的地方）

- **13 个权限点**（`ClientPerms`）：`wb / export / submit / approve / audit / usermgr / role / grant / ds / auditor / cfg / opsaudit / governance`，
  只决定「功能/菜单可见」。权限点存在 JWT claim 里 → 改角色后用户**需重登或等续期（≤30min）**才生效。
- **审核资格 ≠ 权限点**（V16/V17 起）：
  - 运维报备（`biz_type=OPS`）→ 平台级**运维审核池**：`ds_auditor(ds_id=0, auditor_kind='OPSAUDIT', is_active=1)`
  - 指标口径（`biz_type=CALIBER`）→ 平台级**口径审核池**：`ds_auditor(ds_id=0, auditor_kind='CALIBER', is_active=1)`
  - 变更/导出工单 → 数据源池：`ds_auditor(ds_id=<该库>, auditor_kind IN ('AUDITOR','OWNER'))`
  - 唯一键是 `uk_ds_user_kind(ds_id,user_id,auditor_kind)`（V18），同一人可同时在运维池和口径池。
- `@RequiresPerm` 是**方法级**注解，一旦挂上就先拦。凡「按工单类型/数据范围差异化授权」的逻辑，注解必须去掉、判断下沉到 Service
  （例：`TicketController.approve` 不能挂 `@RequiresPerm(APPROVE)`，因为池成员通常没有 approve 权限点）。
- 管理台「审核人配置」的「配置对象」已拆成两个独立池：「运维审核池」（虚拟 dsId `0`）/「口径审核池」（虚拟 dsId `-1`），
  请求时统一换算为 `ds_id=0`；**保存时只提交本池名单，但必须把另一池的行原样带上**（接口是整池全量替换，漏传会把另一池置停用）。

## 5. 业务主线（改前先理解）

- 工单状态机：`DRAFT → PENDING → APPROVED → EXECUTING → SUCCESS/FAILED`，另有 `REJECTED / CANCELED`。
- 三种特殊 bizType **没有执行环节**：
  - `OPS`（运维报备）审批通过 = 归档进 `ops_operation_log`，状态显示「已归档」
  - `CALIBER`（口径审核）审批通过 = 自动写/删 `gov_metric` + `METRIC_*` 审计 + 异步推 OpenMetadata，状态显示「已生效」
  - `EXPORT` 审批通过即完成
  - 对这三种调 `execute` 一律 40902。
- 指标口径台账（`gov/metrics`）**禁止直写**：新增/修改/删除一律 `POST /gov/metrics/apply`、`PUT/DELETE /{id}/apply`
  建 `CALIBER` 工单 → 审批通过后由 `GovMetricService.applyApprovedTicket` 落库（幂等）。
- 敏感表分级（`sec_table_level`）按 `(ds_id, db_name, table_name)` 匹配运行时查询；管理台只配**已纳管数据源**（列表 `dsId=-2` 排除台账行），
  库名由数据源 `db_name` 强制带入并只读。台账行（`ds_id IS NULL`）仅供 `SecLevelRule.find` 回退匹配。

## 6. 已知坑速查（复现先看这里）

1. **改后端不重启 = 跑旧类**：`mvn spring-boot:run` 打印 `Nothing to compile` 时可能仍在跑旧进程；改完先 `Get-NetTCPConnection -LocalPort 8099` → `Stop-Process`。
   VS Code Java 扩展（ECJ）会往 `target/classes` 写「带错误标记」的 class，出现 `Unresolved compilation problems` 就是它，`mvn clean compile` 解决。
2. **新建 `.vue` 忘写 `<script setup lang="ts">`**：`vue-tsc` 不报错（整文件当模板），只有 Vite 运行时报 `Element is missing end tag` → 新建后必须真跑页面。
3. **`Map.of()` 当映射 + key 可能为 null** → `ImmutableCollections$MapN.get → requireNonNull` NPE（OPS 工单 `ds_id=null` 踩过）。一律用 `new HashMap<>()`。
4. **`AuditService.recordConfig` 参数顺序**：`(category, action, bizType, bizId, bizNo, dsId, dsName, fromValue, toValue, detail, extra, operator)`。
   `extra` 在 MySQL 里是 **JSON 列**，只能放 JSON 字符串或 null；纯文本必须放 `detail`，放错会 `Invalid JSON text` 且**异常被吞 → 审计静默丢失**。
5. **时间反序列化**：GET 结果原样 PUT 回来时用 `JacksonConfig.LenientLocalDateTimeDeserializer`（接受 `yyyy-MM-dd HH:mm:ss` 与 ISO），否则 42201。
6. **Playwright 点 teleport 面板**（`DsSelect`/`MultiSelect`/`NiceSelect`）：常报 `element is outside of the viewport`，用
   `page.evaluate(() => document.querySelector('.dss-panel [data-idx="1"]')?.click())`。
7. **`page.goto('#/xxx')` 不重启组件**：hash 相同不会重挂载（keep-alive/路由复用），要切数据先回列表再点，或换整页 URL。
8. **Psql/PowerShell 的 here-string 长脚本**：落盘再执行（`Set-Content -Encoding utf8` 写 `.mjs` 再 `node`），别在终端里逐行粘贴。
9. **`.ps1` 脚本需带 BOM**：PS 5.1 按 GBK 读无 BOM 文件会把中文引号搞乱；编辑工具改写后会丢 BOM，需要时转回 `UTF8Encoding($true)`。
10. **不要自己用 GB2312 区位码算拼音首字母**：二级汉字算不出（俞→zhb、钰直接丢失）且数组越界 500。
    一律用前端 `pinyin-pro`（`pattern:'first'` + `surname:'head'` 处理姓氏多音字）。
11. **选人不要走服务端逐次搜索，也不要用 `/admin/users` 分页拉全量**：
    前者每次输入一个请求 + 防抖延迟；后者 1513 人 = 8 个请求，且 `toUserItems` 逐人查角色与授权（N+1）。
    一律用 `GET /admin/auditor-candidates`（在职 + 有角色，一条 SQL 出全量），前端本地拼音过滤。
12. **下拉浮层「滚不动」的根因是 `scroll` 捕获监听**：`DsSelect` / `NiceSelect` / `MultiSelect` 都用
    `window.addEventListener('scroll', onViewportChange, true)` 在页面滚动时收起浮层；捕获阶段也会收到
    **浮层自身的滚动**，结果一滚就收起（表现为「根本不能滚」）。修法：`onViewportChange(e)` 里先判断
    `e.target` 是否落在 `panel` 内，是则直接 return。注意 `resize` 的 `e.target` 是 window，不受影响。
13. **本地文件读写必须走 Electron IPC**：渲染层是 `sandbox:true`，没有 fs，拖进来的 `File` 也没有 `path`。
    工作台的 SQL 打开 / 保存用 `preload` 暴露的 `window.infocenter.openSql / saveSql`（主进程
    `file:openSql` / `file:saveSql`）。改动 `electron/main.js` 必须同步改 `preload.js` 与 `src/env.d.ts` 的类型；
    浏览器环境由 `src/core/sqlFile.ts` 兜底（File System Access 或下载）。

## 7. 代码落点（改哪儿）

```
server/src/main/java/cn/infocenter/
  auth/ security/       登录、JWT、@RequiresPerm 切面、权限点
  admin/               管理台（数据源/授权/策略/敏感表/审核人/角色）
  ticket/              工单：Controller / Service / Executor / assess(判定内核) / dto
  query/               工作台查询导出（只读直连 + 导出工单）
  audit/               审计写入与查询（AuditService 是唯一写入入口）
  ops/                 运维报备留痕
  gov/                 指标口径台账 + OM 同步
server/src/main/resources/
  mapper/*.xml         MyBatis（显式 SQL，可审计）
  db/migration/V*.sql  Flyway（当前 V18，**只能新增**）
client/src/
  api/                 所有 HTTP 调用（按域拆文件，禁止组件里直接 fetch）
  views/               页面（admin / tickets / ops / gov / workbench / audit）
  components/          通用组件（DsSelect / MultiSelect / NiceSelect / SqlBlock / SqlEditor / AppModal ...）
  stores/ composables/ pinia 与组合式逻辑
doc/                   需求/开发/DB 设计/操作手册（db_design/ 是库结构权威来源）
server/api/            接口契约（openapi.yaml + 分域 md）
selftest/              自测用例 S1~S7
```

## 8. 编码约定

- 后端：构造器注入；Service 内做业务校验与审计，Controller 只做参数与权限注解；错误统一抛 `BizException(ErrorCode.*)`，
  错误码沿用现有语义（40301 权限、40901 不存在、40902 状态冲突、42201 参数、42202/42203 查询拦截与熔断）。
- 前端：`api/*.ts` 是唯一出口；页面只做展示与编排；写操作必须填「变更原因」（写审计）。
- 提交信息与注释用中文；不要引入无必要的新依赖（Electron 体积 + 供应链）。
- 表格新增列时把已有列的固定 `width` 改 `min-width`，避免挤掉已完成列。
- **人员选择一律用 `MultiSelect`（`:searchable="true"`）**：搜索框**长在选择框里**，点开即可直接输入，不要在面板顶部
  再放一行独立搜索框，也不要写「输入框 + 搜索按钮」。
  - 候选用 `GET /admin/auditor-candidates`（服务端一次返回「在职 + 已分配角色」的人，一条 SQL）；
    **不要用 `/admin/users` 分页拉全量** —— 1513 人就是 8 个请求，且接口内部逐人查角色/授权（N+1）。
  - 前端过滤用 `client/src/core/pinyin.ts`（`pinyin-pro`），汉字 / 全拼 / 首字母都能命中；
    全量超过 `maxRender`（60）时面板显示「还有 N 项，继续输入缩小范围」。
- **表格里的高危操作必须二次确认**：移出 / 收回 / 停用 / 关闭授权 / 改审核身份等，统一走 `AdminView` 的
  `askConfirm({title,msg,okText,danger}, action)`，禁止一键落库。

## 9. 文档优先级

1. 代码与本文件
2. `doc/db_design/*.md`（库结构 / 索引 / 迁移历史）
3. `server/api/06-ops-gov.md` 等契约文档
4. `doc/需求文档*.md`、`doc/开发文档*.md`（历史依据，部分口径已过时，与代码冲突时以代码为准）
