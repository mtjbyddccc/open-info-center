# InfoCenter 自测用例总览

> **版本** V1.1 ｜ **日期** 2026-11-11 ｜ **依据** `server/api/`（Phase 1 openapi.yaml + Phase 2 五域契约）与 `doc/db_design/sql/`（14 张表 DDL + 种子数据）
> **服务端口**：`local` profile 默认 **8099**（`application-local.yml`），下文 `$BASE = http://127.0.0.1:8099`
>
> **V1.1 变更**（与代码同步）：
> ① 登录匹配键改为**登录名 `sys_user.username`**（沿用旧系统共享表，非企微 UserID）；
> ② **管理员预建档**：`auto-create-user=false`，未建档登录名返回 40301；
> ③ `sys_user` 为与其他系统共用的表（28 列，含 password 等），本项目只映射使用的列，用不到的不动；
> ④ 种子已清空用户角色/授权/审核人池，自测前需按 §3 手工配置。

---

## 1. 套件清单与依赖

| 套件 | 文件 | 依赖接口 | 实现状态 |
|---|---|---|---|
| S1 登录与会话语义 | [01-登录与会话.md](01-登录与会话.md) | Phase 1 认证域 | ✅ 可立即自测 |
| S2 数据源授权闸门 | [02-授权闸门.md](02-授权闸门.md) | Phase 1 datasources + SQL 直改 | ✅ 可立即自测 |
| S3 工单全生命周期 | [03-工单闭环.md](03-工单闭环.md) | Phase 2 工单域 11 接口 | ✅ 后端已实现，可自测 |
| S4 查询与导出管控 | [04-查询与导出.md](04-查询与导出.md) | Phase 2 查询/导出 6 接口 | ✅ 后端已实现，可自测 |
| S5 审计检索与补报 | [05-审计.md](05-审计.md) | Phase 2 审计域 4 接口 | ✅ 后端已实现，可自测 |
| S6 管理台配置闭环 | [06-管理台.md](06-管理台.md) | Phase 2 管理台 22 接口（V1.3 含敏感表分级 4 个） | ✅ 后端已实现，可自测；敏感表分级用例需先执行 `server/scripts/import_sec_level.sql` 导入清单 |
| S7 越权与并发防御 | [07-越权与并发.md](07-越权与并发.md) | 跨域负面用例汇总 | ✅ 后端已实现，可自测 |

> **V1.3 新增自测点（2026-11-24，敏感表分级）**：① 信息管理中心成员提交 L3 表变更 → 预检 `securityLevel=L3`、≥1 审核人；② 提交 L4 表变更 → ≥2 人 + Owner；③ 跨中心成员查询 L2+ 表 → 42203 拦截；④ 未命中清单的表行为与之前一致；⑤ 管理台 `cfg` 账号增改启停清单、非 `cfg` 账号 403。完整判定口径见 [`doc/db_design/07-敏感表分级域.md`](../doc/db_design/07-敏感表分级域.md) §7。

**建议执行顺序**：S1 → S2 → S6（先把账号/授权/策略铺好）→ S3 → S4 → S5 → S7。
S3~S6 之间有数据依赖：S3 产出的工单是 S5 审计检索的数据源；S6 改过的授权会影响 S3 的闸门结果，**所以 S6 的「授权联动」小节要在 S3 之前跑，其余小节放最后**。

## 2.5 下线接口（不测清单）

⛔ 以下接口已随 V1.4 删除（2026-11-12，提交 abd1ed5），**所有涉及它们的步骤跳过不测**：

| 已下线接口 | 原用途 | 涉及用例 |
|---|---|---|
| `POST /auth/dev-login` | 本地模拟登录 | 全部改用 `POST /auth/login` 账号密码；旧用例中出现 `dev-login` 的 curl 一律跳过 |
| `POST /auth/exchange` | 票据换令牌 | 票据相关验证（一次性/60s TTL）整体作废，不测 |
| `GET /auth/wecom/callback` | 企微扫码回调 | 扫码链路整体作废，不测；T1.3 的 404 回归保护已于 2026-11-12 下线时验证过，**日常免测**（仅改动 JwtAuthFilter/认证路由后重跑） |

> 判别标准：任何用例步骤里出现 `ticket`、`wecom/callback`、`exchange`、`dev-login` 字样，且不带「下线回归」标注的 → 跳过。
> 未实现接口（404）见各文件头部的 ⏳ 标注，那是"待实现"，和"已下线"不同——待实现的等实现后再测。

**用例标题标签图例**（每个 `## T` 标题行尾都有）：

| 标签 | 含义 | 怎么处理 |
|---|---|---|
| `✅ 可测` / `✅ 已实测通过` | 接口已实现 | 正常执行 |
| `🔶 部分可测` / `🔶 半可测` | 接口部分实现或仅部分断言可做 | 按标题括注的范围测 |
| `⏳ 待实现` | 接口未实现（404） | 跳过，实现后再测 |
| `⛔ 不测` | 接口已下线或用例依赖违反红线 | **永远跳过** |
| `✅（仅回归）` | 下线接口的 404 保护用例 | 唯一要测的"下线相关"用例 |

## 2. 环境准备

```bash
# 1) 环境变量（server/.env.example → .local/env.sh，填好 DB 口令 / JWT 密钥 / 凭证主密钥）
cd server && source .local/env.sh

# 2) 启动（local profile，Flyway 自动执行迁移；sys_user 已存在则跳过建表）
./mvnw spring-boot:run -Dspring-boot.run.profiles=local
# 日志确认：Tomcat initialized with port 8099

# 3) Swagger UI（接口自测 / 接口血缘取契约）
#    http://127.0.0.1:8099/swagger-ui.html        （全部 36 个接口，含 Phase 2 契约）
#    http://127.0.0.1:8099/v3/api-docs            （机器可读契约，血缘工具入口）
```

> **共享表注意**：`sys_user` 沿用旧系统表结构（`username` 唯一索引为登录键，状态为 int `status` + `deleted` 两列）。
> 列映射见 `SysUser.java` 注释与 `doc/db_design/01-用户与权限域.md` §1。

## 3. 测试账号矩阵（真实登录名，需先手工配授权）

**登录方式**（唯一入口：账号密码，校验 `sys_user.password` 的 BCrypt 密文）：

```bash
curl -s -X POST $BASE/api/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"george","password":"123456","clientVersion":"1.0.0"}'
# data.accessToken / data.refreshToken / data.user.role
```

> 初始口令统一为 `123456`（库中为 BCrypt 密文）。
> 原 `dev-login` / 企微扫码 / 票据换发三个接口已于 2026-11-12 全部移除。

**已建档用户**（来自旧系统共享表，均可登录但默认零权限）：

| username（登录名） | 姓名 | 部门 | 建议自测角色 |
|---|---|---|---|
| `admin` | admin | 信息管理中心 | ADMIN（管理员主账号） |
| `sam` | 俞辉波 | 信息管理中心 | ADMIN（备选） |
| `george` | 吴威 | 总裁室 | 审批人 / OWNER |
| `kitty` | 周巧丹 | 单证财务部（义） | 审核人 |
| `stella` | 吴圣贻 | 高纬进出口 | 数据 Owner |

> 完整用户列表：`SELECT id,username,nickname,deptname,status,deleted FROM sys_user WHERE deleted=0 AND status=1;`（在职在用 1513 人，任选）

**自测前置数据配置**（角色/授权/审核人种子已清空，测试前执行，`<uid>` 用 `SELECT id FROM sys_user WHERE username='<登录名>'` 取）：

```sql
-- ① 管理员（ADMIN，role_id=3）
INSERT INTO sys_user_role (user_id,role_id,source)
  SELECT id,3,'MANUAL' FROM sys_user WHERE username='admin';
-- ② 普通用户 A（USER，role_id=1）—— 承担原「张三」的角色
INSERT INTO sys_user_role (user_id,role_id,source)
  SELECT u.id,1,'MANUAL' FROM sys_user u WHERE u.username='george';
-- ③ 审核人 A（USER+AUDITOR）
INSERT INTO sys_user_role (user_id,role_id,source)
  SELECT u.id,2,'MANUAL' FROM sys_user u WHERE u.username='kitty';
-- ④ 数据 Owner（USER+AUDITOR）
INSERT INTO sys_user_role (user_id,role_id,source)
  SELECT u.id,2,'MANUAL' FROM sys_user u WHERE u.username='stella';

-- ⑤ 授权（人×库×表；ds 1=订单生产库 L1 / 2=CRM L2 / 3=沙箱 L3 / 4=报表库 L1）
INSERT INTO sys_user_ds_grant (user_id,ds_id,table_name,can_query,can_submit,granted_by)
  SELECT u.id,3,'*',1,1,1 FROM sys_user u WHERE u.username='george';   -- 沙箱整库（L3 免审批场景）
-- ⑥ 审核人候选池
INSERT INTO ds_auditor (ds_id,user_id,auditor_kind)
  SELECT 1,u.id,'AUDITOR' FROM sys_user u WHERE u.username='kitty';
INSERT INTO ds_auditor (ds_id,user_id,auditor_kind)
  SELECT 1,u.id,'OWNER'  FROM sys_user u WHERE u.username='stella';
```

策略矩阵关键行（`policy_approval_matrix`，种子保留；V13 后数字越大越敏感）：L3+NORMAL→2 人会签且须 Owner；L2+NORMAL→1 人；L1+NORMAL→0 人免审；L1+HIGH_RISK→1 人。

> 下文用例中的「张三 / 李四 / 王五 / 赵六 / 孙七」为角色代称，映射：张三→普通用户 A（george）、李四→无提单权用户、王五→审核人（kitty）、赵六→数据 Owner（stella）、孙七→管理员（admin）。请按实际登录名替换。

## 4. 公共调用约定

```
BASE   = http://127.0.0.1:8099
鉴权   = Authorization: Bearer <accessToken>        （auth/login 响应里取）
版本头 = X-Client-Version: 1.0.0                    （令牌缺 cv claim 时的兜底）
响应   = {code, msg, data}；code=0 成功；失败时 data 整体省略
时间   = yyyy-MM-dd HH:mm:ss
分页   = ?page=1&size=20 → PageResult{records,total,page,size}
```

**登录（唯一取 token 方式：账号密码）：**

```bash
curl -s -X POST $BASE/api/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"george","password":"123456","clientVersion":"1.0.0"}'
# data.accessToken / data.refreshToken / data.user.role
```

**物理层验证**：各用例给出的「验证 SQL」直接在 center_security 库执行；工单号 `T+yyyyMMdd+6位序号` 可用 `SELECT * FROM ticket ORDER BY id DESC LIMIT 1` 取最新。

## 5. 复位方法

**纯配置表**（sys_role / ds_datasource / policy_approval_matrix）种子幂等，重跑 `V6__seed_data.sql` 即复原。

**用户相关表**（sys_user_role / sys_user_ds_grant / ds_auditor）已不设种子，复位 = 清空后按 §3 重配：

```sql
DELETE FROM sys_user_role;
DELETE FROM sys_user_ds_grant;
DELETE FROM ds_auditor;
-- 再执行 §3 的前置数据配置
```

**业务数据**复位：

```sql
DELETE FROM ticket_approver WHERE ticket_id IN (SELECT id FROM ticket);
DELETE FROM ticket_sql      WHERE ticket_id IN (SELECT id FROM ticket);
DELETE FROM ticket;
-- 审计表 append-only，自测数据不删（保留 created_at 当天记录即可区分）
```

> **⚠️ 共享表红线**：`sys_user` 为与其他系统共用的表——任何自测操作**禁止** `INSERT/UPDATE/DELETE` 该表数据
> （包括改 `nickname/phone/status/deleted` 等列做「改名测试」）。S5 T5.2 的快照测试请改用管理台建档的新测试账号。

## 6. 关键错误码速查

| code | 含义 | 高频出现场景 |
|---|---|---|
| 40101 | 令牌缺失/无效 | 未带令牌、token 过期 |
| 40102 | 令牌签名非法/已过期 | 伪造 token |
| 40103 | 账号被禁用/离职（即时生效） | 禁用后仍用旧 token、`deleted=1` 用户登录 |
| 40104 | 刷新令牌无效/过期 | 需重新登录 |
| 40105 | 账号或口令错误 | 口令错、不存在的登录名（两者不可区分） |
| 40301 | 缺权限点/非本单相关人 | 无角色用户调受控接口 |
| 40302 | 数据源未授权/停用 | 无 `sys_user_ds_grant` 的库 |
| 40304 | 客户端版本过低 | clientVersion=0.9.0 |
| 40901 | 资源不存在 | 错误工单号、**已下线接口**（如 `/auth/exchange`） |
| 40902 | 状态冲突/并发冲突 | 重复审批、非 PENDING 审批、执行中重复点击 |
| 42201/42202/42203 | 参数 / 业务校验 / BLOCK 规则 | 会签人数不足、混入写语句查询 |
| 42901 | 限流 / 登录锁定 | 30 秒内重复提交同 SQL；连续 5 次口令错误 |
| 50000 | 目标库连接失败 | 数据源 host 不可达 |

## 7. 迭代日志

### 2026-11-13 实测校准（提交 a356628，服务 8099 / center_security 实库）

> 套件状态修正：**S6 管理台 10/15 已实现、S5 审计检索 3/4 已实现**（原表标 ⏳ 已过时）；
> S3/S4 整体 + S5 补报 + S6 的数据源写操作/策略矩阵仍未实现（带合法 token 访问返回 404）。

本轮实测结论（自测时直接采信）：

| # | 验证点 | 实测结果 |
|---|---|---|
| 1 | 登录响应 | `tokenType=Bearer, expiresIn=1800`；user 含 `name/dept/roleTxt/role/roles/perms/minClientVersion`（**无 key 字段**，openapi.yaml 的 UserProfile 需修订） |
| 2 | 防枚举 | 错口令与不存在用户：同一 `40105`、同一提示（含剩余次数倒计时）✅ |
| 3 | refresh | **必须带 clientVersion**，缺失 `42201「缺少客户端版本」`（契约未写，实测补充） |
| 4 | 建档（T6.2） | 成功；但新账号 `password` 列为 NULL → **登录 40105**（AuthService 拒登无口令账号）——「建档后登录」闭环当前断在初始口令，需与源系统约定 |
| 5 | 调角色 | 全量替换 ✅；审计 `PERMISSION/GRANT|REVOKE_PERMISSION` |
| 6 | 启停 | 同状态 `40902 账号已处于该状态`；`LEFT` 拒设（42201）；审计 `PERMISSION/ROLE_UPDATE`，detail=`账号状态 ACTIVE → DISABLED：原因` |
| 7 | 授权联动 | 服务端强制 ✅（传 canQuery=false+canSubmit=true → 入库双 true）；审计 detail=`user=.. ds=.. table=..`、extra=`canQuery=false→true, ...` |
| 8 | 候选池 | 响应 `{changed:n}`；移除=置停用不删行；**L1 无 Owner 校验未实现**（契约 42202 暂不成立）⚠️ |
| 9 | 权限拦截 | 无权限 → `40301 没有该操作的权限（需要：中文权限点名）` ✅ |
| 10 | 未实现端点 | `/tickets/*`、`/query/*`、`/exports/*`、`/admin/policy-matrix` → 404 ✅ |
| 11 | 审计检索 | `category/action/bizNo` 过滤可用；action 实际字面值 `REVOKE_PERMISSION` / `ROLE_UPDATE`（与契约枚举 `REVOKE` 有差异） |
| 12 | 建档审计 | `PERMISSION/GRANT`，bizNo=登录名；`change-logs?bizNo=selftest_a` 可查全链路 ✅ |

**测试账号更新**（实测在用）：`chenbaowei`=ADMIN 主账号（S2 实测在用）、george=USER、kitty=USER+AUDITOR、stella=AUDITOR、huxy=零权限反例。详见 02-授权闸门.md 执行记录。
