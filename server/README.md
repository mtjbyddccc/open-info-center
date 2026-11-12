# server · InfoCenter 平台服务端

工单流转、变更执行、集中审计、配置下发。**本目录是后端代码**。

当前进度：**阶段 1（地基 + 登录闭环）已实现并通过端到端冒烟**。

---

## 1. 定位与硬约束

| 约束 | 含义 |
|---|---|
| **模型 B** | 所有 SQL（**含 SELECT**）都由服务端执行。客户端**不持有任何数据库凭证**，零直连能力。 |
| **服务端重做解析** | 判定内核在服务端重新解析 SQL，不信任客户端给出的等级与可写集合结论。 |
| **客户端零凭证** | `ds_credential` 的账号口令只在服务端解密使用；`RW_EXEC` / `RW_ADMIN` 账号**永不下发**。 |
| **审计 append-only** | `audit_*` 三张表只提供 INSERT / SELECT 接口，不给 UPDATE / DELETE。 |
| **三层正交权限** | L-A 角色→功能权限点 / L-B 用户×数据源 / L-C 授权 Grant（Phase 1 未启用）。 |

设计依据：`doc/db_design/README.md`（决策 D1~D15）、`doc/开发阶段流程.md`（阶段 1）。

---

## 2. 技术栈

| 组件 | 版本 | 用途 |
|---|---|---|
| JDK | 21.0.8 | 语言基线（LTS） |
| Spring Boot | 3.3.5 | Web / IoC / 自动配置 |
| MyBatis | 3.0.3（starter） | 持久层 |
| Flyway | 随 Boot 3.3.5 | 数据库迁移（14 张表） |
| JJWT | 0.11.5 | JWT 签发与校验（HS256） |
| JSqlParser | 4.6 | SQL 解析（阶段 2 判定内核用） |
| MySQL | 8.0 | 平台库 |
| Maven | 3.9.9 | 构建（wrapper 内置） |

**不使用 Spring Security**：本项目是 Bearer-only 的前后端分离形态，
用 `OncePerRequestFilter` + 自定义 `@RequiresPerm` AOP 即可，
省掉 CSRF / session / form-login 那一整套不适配的机制。

---

## 3. 目录结构

```text
server/
├─ api/openapi.yaml            # ★ 接口契约（OpenAPI 3.0.3）
├─ scripts/dev.sh              # 本地开发一键脚本
├─ .env.example                # 环境变量模板（复制成 .local/env.sh）
├─ .local/                     # 本地机密（已 gitignore）：env.sh / dev.log
├─ .mvn/                       # 项目内 Maven 配置（阿里云镜像，不污染全局 settings）
├─ pom.xml
└─ src/main/
   ├─ java/cn/infocenter/
   │  ├─ common/api/            # ApiResponse / PageResult 统一响应
   │  ├─ common/error/          # ErrorCode 错误码字典 / BizException / 全局异常处理
   │  ├─ common/web/            # ClientIp 取客户端 IP / PingController
   │  ├─ config/                # Jwt / WeCom / Auth / Infocenter 配置 + Jackson 格式
   │  ├─ security/              # ★ 中间件链：JwtAuthFilter / JwtService / @RequiresPerm
   │  │                         #   / ClientPerms 权限点 / RolePerms 角色映射 / ClientVersion
   │  ├─ auth/                  # 企微 OAuth、票据、JWT 换发、续期、登出
   │  ├─ audit/                 # 审计写入（登录域已实现）
   │  ├─ datasource/            # 数据源清单接口
   │  ├─ domain/entity/         # 14 张表的实体
   │  ├─ domain/enums/          # 19 个枚举（落库按 name()，字面值须与 DDL 一致）
   │  └─ mapper/                # MyBatis Mapper 接口
   └─ resources/
      ├─ application.yml        # 基础配置（敏感项全部走环境变量）
      ├─ application-local.yml  # 本地开发覆盖
      ├─ db/migration/          # Flyway V1~V6（= doc/db_design/sql/001~006）
      └─ mapper/                # MyBatis XML（14 个）
```

---

## 4. 环境准备

### 4.1 必备软件

| 组件 | 检查命令 | 要求 |
|---|---|---|
| JDK | `java -version` | ≥ 21，且 `JAVA_HOME` 指向 **JDK 根目录**（含 `bin/javac`） |
| Maven | `./mvnw -v` | 3.9.9（wrapper 自带，无需单独装） |

> ⚠️ **常见坑**：`JAVA_HOME` 指向 `E:\JDK21\bin` 时 Maven 会直接拒绝启动
> （`The JAVA_HOME environment variable is not defined correctly`）。
> 正确值是 `E:\JDK21`。`scripts/dev.sh` 会自动纠正并给出提示。

### 4.2 环境变量

所有敏感项走环境变量，**仓库内不落明文**：

```bash
cp .env.example .local/env.sh     # .local/ 已 gitignore
# 填入 .local/env.sh：
#   INFOCENTER_DB_PASSWORD   平台库口令
#   INFOCENTER_JWT_SECRET    ≥32 字节（openssl rand -hex 32）
#   INFOCENTER_CREDENTIAL_KEY  Base64 32 字节（openssl rand -base64 32）
```

生成密钥：

```bash
openssl rand -hex 32          # JWT 签名密钥
openssl rand -base64 32       # 数据源凭证主密钥（AES-256-GCM）
```

> `INFOCENTER_JWT_SECRET` 缺失或短于 32 字节时，**应用启动即失败**（fail-fast），
> 不允许用默认值兜底。

### 4.3 数据库

平台库 `center_security` 需先建好（空库即可）：

```sql
CREATE DATABASE center_security DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
```

表结构由 **Flyway 自动创建**（`db/migration/V1~V6`），首次启动即完成 14 张表 + 种子数据。

> **共享表说明（V1.1）**：`sys_user` 沿用旧系统已有表（与其他系统共用，含 2162 个真实用户），
> Flyway 的 `CREATE TABLE IF NOT EXISTS` 对已存在的表不生效，**本项目按旧表实际列做代码映射**
> （`nickname→name`、`deptname→deptName`、`phone→mobile`、`icon→avatarUrl`、`status+deleted→ACTIVE/DISABLED/LEFT`，
> 登录匹配键为 `username`）。用不到的旧列（password 等）不读不写。
> V6 种子已移除用户相关数据（角色分配 / 授权 / 审核人池），自测数据按 `selftest/README.md` 手工配置。

> **生产环境待办**：当前本地用的 `dev_security` 账号权限过高（含 SUPER / GRANT OPTION）。
> 上线前需另建**最小权限账号**，并把 `audit_*` 三张表收紧为**仅 INSERT / SELECT**。

---

## 5. 本地运行

```bash
# 体检（校验 JDK、环境变量、端口占用）
./scripts/dev.sh check

# 启动（后台，日志 .local/dev.log）
./scripts/dev.sh start

# 跟踪日志 / 状态 / 停止
./scripts/dev.sh logs
./scripts/dev.sh status
./scripts/dev.sh stop
```

或直接用 Maven：

```bash
source .local/env.sh
./mvnw spring-boot:run -Dspring-boot.run.profiles=local
```

启动后：

| 地址 | 说明 |
|---|---|
| `http://127.0.0.1:8080/api/v1/ping` | 存活探测（免鉴权） |
| `http://127.0.0.1:8080/actuator/health` | 健康检查（免鉴权） |

### 5.1 本地模拟登录

`profile=local` 时 `dev-login-enabled=true`，可直接拿令牌（生产环境该接口返回 404）：

```bash
curl -s -X POST http://127.0.0.1:8080/api/v1/auth/dev-login \
  -H "Content-Type: application/json" \
  -d '{"userId":"george","clientVersion":"1.0.0"}'
```

> `userId` = **登录名（`sys_user.username`）**——`sys_user` 沿用旧系统共享表，
> 登录以 `username` 匹配（非企微 UserID）。未预建档的登录名返回 `40301「账号尚未开通」`。
> 本地 Swagger UI：<http://127.0.0.1:8099/swagger-ui.html>（仅 local profile 开放）。

### 5.2 IntelliJ 配置

1. `File → Open` 选 `server/pom.xml` → `Add as Maven Project`（JDK 选 21）；
2. Run Configuration 选 **Spring Boot**，`InfoCenterApplication`，Active profile 填 `local`；
3. Environment variables 处引用 `.local/env.sh` 里的三个必填项。

---

## 6. 接口清单

完整契约见 **[`api/openapi.yaml`](api/openapi.yaml)**（OpenAPI 3.0.3，可直接导入 Postman / Apifox）。

| 方法 | 路径 | 鉴权 | 权限点 | 说明 |
|---|---|---|---|---|
| GET | `/api/v1/ping` | — | — | 存活探测 |
| GET | `/api/v1/auth/wecom/callback` | — | — | 企微 OAuth 回调 → 302 回客户端 |
| POST | `/api/v1/auth/exchange` | — | — | 一次性票据换发令牌 |
| POST | `/api/v1/auth/refresh` | — | — | 静默续期（每 30 分钟） |
| POST | `/api/v1/auth/logout` | Bearer | — | 登出（记审计） |
| POST | `/api/v1/auth/dev-login` | — | — | 本地模拟登录（生产 404） |
| GET | `/api/v1/me` | Bearer | — | 当前用户档案 + 权限点 |
| GET | `/api/v1/datasources` | Bearer | `wb` | 当前用户可见的数据源清单 |

### 6.1 统一响应

```json
{ "code": 0, "msg": "ok", "data": {} }
```

- `code == 0` 恒为成功；
- 失败时 `data` 缺省，`msg` 是**可直接展示给用户**的中文文案；
- HTTP 状态码与业务码**同时**表达语义（403 类问题不会伪装成 200）。

### 6.2 错误码

| code | HTTP | 含义 |
|---|---|---|
| `40101` | 401 | 未登录或缺少访问令牌 |
| `40102` | 401 | 登录状态已失效（签名非法 / 过期 / 格式错误） |
| `40103` | 401 | 账号已被禁用 |
| `40104` | 401 | 刷新令牌无效，需重新扫码 |
| `40301` | 403 | 没有该操作的权限 |
| `40302` | 403 | 没有该数据源的访问权限 |
| `40303` | 403 | 当前角色不允许该操作 |
| `40304` | 403 | 客户端版本过低 |
| `40901` | 404 | 资源不存在 |
| `40902` | 409 | 当前状态不允许该操作 |
| `42201` | 422 | 参数校验失败 |
| `42202` | 422 | 操作不满足业务规则 |
| `42203` | 422 | 高危操作已被拦截 |
| `42901` | 429 | 请求过于频繁 |
| `50000` | 500 | 服务端内部错误 |

### 6.3 与客户端的对接约定

- **成功返回纯数据，失败 `reject(Error)`**（客户端 `client/src/mock/api.ts` 的既有约定）；
- **角色→权限点映射必须两侧一致**（`RolePermsTest` 已断言，改动时同步改 `client/src/mock/seed.ts`）：

  | 角色 | 权限点短码 |
  |---|---|
  | `USER` | `wb` `export` `submit` |
  | `AUDITOR` | 上者 + `approve` `audit` |
  | `ADMIN` | 全部 11 个 |

- 令牌**只存内存**，不写 localStorage / 磁盘；
- 时间统一 `yyyy-MM-dd HH:mm:ss`。

---

## 7. 会话语义（重要）

Phase 1 **不落会话表**（D15 瘦身），采用无状态 JWT：

| 诉求 | 实现 |
|---|---|
| 「App 没关闭就一直在」 | 访问令牌 1800 秒，客户端每 30 分钟静默续期，用户无感 |
| 「App 关闭就销毁凭证」 | 客户端负责：令牌只在内存，进程退出即丢失 |
| 「禁用要立刻生效」 | 服务端**每次请求**校验 `sys_user.status`，不等令牌自然过期 |
| 「服务端怎么强制下线」 | 走「禁用账号」通道（40103 即时生效）；没有单独的吊销接口 |

> `JwtAuthFilter` 每次请求查一次 `sys_user.status` 是「禁用即时生效」与「无状态 JWT」
> 之间的必要代价。若后续成为瓶颈，可加 10~15 秒短 TTL 状态缓存，
> 并接受「禁用后最多延迟一个 TTL 生效」的取舍。

---

## 8. 测试

```bash
./mvnw test          # 单元测试
./scripts/smoke.sh   # 端到端冒烟（需先 ./scripts/dev.sh start）
```

现有 11 个用例：

- `ClientVersionTest` —— 版本比较（低版本拒绝、缺失/非法版本 fail-safe 判过低）；
- `RolePermsTest` —— 角色→权限点映射与客户端一致性断言。

`scripts/smoke.sh` 覆盖 10 组场景 / 16 项断言：ping、缺令牌 401、模拟登录、用户档案、
数据源清单（断言**响应中无凭证字段**）、伪造令牌 40102、低版本 40304、静默续期、
令牌类型混淆 40104、登出。

阶段 2 需补：判定内核的 SQL 解析用例、审批状态机用例、Executor 的写路径用例。

---

## 9. 阶段 1 完成情况

| 项 | 状态 |
|---|---|
| Maven 工程骨架 | ✅ |
| 统一响应 / 错误码 / 全局异常 | ✅ |
| Flyway 迁移（14 表 + 61 索引 + 8 JSON 列 + 种子数据） | ✅ 已对真实库实跑 |
| 14 张表 Entity + MyBatis Mapper（接口 + XML） | ✅ |
| 企微 OAuth 回调 / 票据换发 / 静默续期 / 登出 | ✅ |
| JWT 中间件链 + 权限点 AOP + 版本强控 | ✅ |
| 登录域审计写入 | ✅ 已验证落库 |
| 数据源清单接口（无凭证下发） | ✅ |
| OpenAPI 契约 | ✅ `api/openapi.yaml` |
| 端到端冒烟 | ✅ 见下 |

冒烟覆盖：ping / 无令牌 401 / 模拟登录 / `/me` / 数据源清单 / 伪造令牌 40102 /
低版本 40304 / 静默续期 / 访问令牌冒充刷新令牌 40104 / 审计落库核对。

---

## 10. 阶段 2 待办（不在本阶段范围）

- 判定内核：JSqlParser 重做解析、高危规则 R1~R8、语句放行名单；
- 工单域：提交 → 审批 → 执行状态机，多审核人会签；
- Executor：唯一写入口，L3 服务端直连执行（免审批）；
- 管理台：用户 / 角色 / 授权 / 审核人维护接口（对应 `usermgr` `role` `grant` `ds` `auditor` 权限点）；
- 客户端从 mock 切到真实服务端（`client/src/mock/api.ts` 是唯一需替换的文件）；
- 生产化：最小权限数据库账号、审计表收紧为 append-only、企微应用凭据、限流。
