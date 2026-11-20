# client · 桌面端客户端

数据库审计客户端（本地桌面版）= **Electron 壳 + Vue 3 渲染进程**。
当前阶段：**认证域（selftest S1 登录与会话）已接真实服务端，登录方式为账号密码**，其余业务域仍用 Mock 数据。

- Electron 30（主进程 + preload 白名单 + 自定义协议）
- Vue 3 + TypeScript + Vite 5
- vue-router（hash 模式，Electron 用 `file://` 加载也能正常路由）
- pinia（登录态 / 导航角标）
- electron-builder（出 NSIS 安装包）
- 样式沿用 prototype/ 的设计体系（CSS 直接复用）

## 环境准备

```bash
cd client
npm install
```

- Node 20+ / npm 10+；npm 源已切到 `https://registry.npmmirror.com`（国内镜像，`npm config set registry ...` 可改回官方源）
- npm 11 的 `allow-scripts` 策略会拦下 postinstall，需放行一次：
  `npm approve-scripts electron esbuild vue-demi`（否则 vite 构建缺 esbuild 二进制、Electron 起不来）

环境变量（模板见 `.env.example`，复制为 `.env.local` 后填写，已被根 `.gitignore` 忽略）：

| 变量 | 说明 |
| --- | --- |
| `VITE_API_BASE_URL` | 服务端 API 前缀（**含 `/api/v1`**）。留空时 dev 走 Vite 代理、Electron 生产回退到 `http://127.0.0.1:8099/api/v1` |
| `VITE_CLIENT_VERSION` | 上报服务端的客户端协议版本，默认 `1.0.0`（服务端 `min-client-version` 强控，低于该值拒登） |
| `VITE_USE_MOCK` | 是否走本地 mock 数据（认证域已接真实服务端，该开关仅影响尚未对接的业务域） |

类型定义在 `src/env.d.ts`，新增变量记得同步。

## 开发命令

```bash
cd client
npm install

npm run dev            # 只跑浏览器（http://localhost:5173），调 UI 最快
npm run electron:dev   # vite + Electron 一起起（热更新，改代码自动生效）
npm run electron:start # 先 build 再用 Electron 加载 dist（验证生产形态）
```

## 打包成 Windows 安装包

```bash
cd client
npm run dist           # = build + electron-builder --win → release/InfoCenter-Setup-0.1.0.exe
```

产物：

```text
client/release/
├─ InfoCenter-Setup-0.1.0.exe   # 安装包（NSIS，可选安装目录、建桌面快捷方式）
├─ InfoCenter-Setup-0.1.0.exe.blockmap
└─ win-unpacked/               # 免安装版，双击 InfoCenter.exe 直接运行
```

其他两个变体：

| 命令 | 用途 |
| --- | --- |
| `npm run dist:dir` | 只出 `win-unpacked/`，不出安装包（调试用，快） |
| `npm run dist:installer` | 只出 NSIS 安装包 |

### 打包相关要点

1. **`vite.config.ts` 里 `base: './'` 不能删** —— Electron 生产环境用 `file://` 加载 `dist/index.html`，绝对路径会 404 白屏。
2. **`signAndEditExecutable: false`** —— Windows 非管理员无法创建符号链接，`electron-builder` 解压 `winCodeSign` 会失败。
   这条配置跳过 exe 资源编辑，代价是：图标/版本信息不写入 exe（仍是 Electron 默认图标）。
   *需要自定义图标时*：开启 Windows「开发者模式」（设置 → 隐私和安全性 → 开发者选项 → 允许创建符号链接），
   然后去掉 `package.json` 里 `build.win.signAndEditExecutable`，并在 `build/icon.ico`（256×256）放图标。
3. **首次打包会下载 Electron + NSIS 工具链**（约 150MB），之后走 `%LOCALAPPDATA%\electron-builder\Cache` 缓存。
4. **重新打包前 `release/` 必须能删掉**。如果报 `app.asar: The process cannot access the file`，
   说明有第三方程序（文件监控 / 索引 / 安全软件）锁住了它 —— 退出该程序或重启后再打。
   本机实测是被 `虾壳 (shillshrimp.exe)` 锁定。

### Electron 安全基线（已配置，勿改）

`electron/main.js` 已按 `doc/开发文档.md` §9 配置：

- `nodeIntegration: false` + `contextIsolation: true` + `sandbox: true`
- preload 只暴露具名方法（`appInfo` / `openExternal` / `onLoginTicket`），不暴露 `ipcRenderer`
- 禁止任意导航、外链一律走系统浏览器
- 单实例锁；注册 `infocenter://` 自定义协议供企微扫码回调
- 通道清单见 `electron/preload.js`，新增通道需同时在 main 里 `ipcMain.handle` 注册

## 目录结构

```text
client/
├─ index.html
├─ vite.config.ts          # @ → src；base:'./'（Electron file:// 必需）
├─ tsconfig.json
├─ electron/               # ⭐ Electron 主进程（纯 JS，不经 vite 构建）
│  ├─ main.js              # 窗口 / 安全基线 / 单实例 / infocenter:// 协议
│  └─ preload.js           # 上下文隔离桥，只暴露具名 IPC 方法
└─ src/
   ├─ main.ts              # 入口：挂载 + 全局样式
   ├─ App.vue              # 路由出口 + 全局 Toast
   ├─ types.ts             # 前端契约类型（与 DB / OpenAPI 对齐的唯一依据）
   ├─ router/index.ts      # 路由 + 登录守卫 + 角色守卫
   ├─ stores/
   │  ├─ auth.ts           # 登录态、角色、权限点
   │  └─ counter.ts        # 导航角标（待我审核 / 待审授权）
   ├─ mock/
   │  ├─ seed.ts           # 演示数据（纯内存，刷新即重置）
   │  └─ api.ts            # Mock API 层（接真实服务端时只需替换这一个文件）
   ├─ core/
   │  ├─ sql.ts            # 语句分类 classify + 语法高亮 + 时间工具
   │  └─ assess.ts         # 判定内核：可写集合评估 + 授权匹配（与原型 grant.js 对齐）
   ├─ components/
   │  ├─ SqlEditor.vue     # CodeMirror 6：高亮 + 行号 + 表/列智能补全 + Ctrl+Enter（契约不变）
   │  ├─ AppModal.vue
   │  └─ LevelBadge.vue    # L1/L2/L3/RO 徽章
   ├─ layouts/MainLayout.vue
   ├─ styles/              # 从 prototype/css 复制，勿随意改（评审基线）
   └─ views/
      ├─ LoginView.vue
      ├─ WorkbenchView.vue          # SQL 工作台（三路径执行 + 拦截 + 导出管控）
      ├─ tickets/  TicketListView / TicketNewView / TicketDetailView
      ├─ grants/   MyGrantsView / GrantApplyView / GrantApprovalsView / GrantDetailView
      ├─ AuditView.vue              # 7 个页签 + 双源对账
      ├─ AdminView.vue              # 9 个页签
      └─ SettingsView.vue
```

## 接真实服务端时改什么

分层已经铺好，**认证域已按此落地，可作后续业务域的样例**：

| 层 | 位置 | 职责 |
| --- | --- | --- |
| 配置 | `src/api/config.ts` | API 基址、客户端协议版本 |
| 传输 | `src/api/http.ts` | 拆 `{code,msg,data}`、注入 Bearer、401 静默续期一次、失败抛 `ApiError` |
| 会话 | `src/api/session.ts` | 令牌**只存内存**（不落 localStorage，关闭 App 即销毁） |
| 业务 | `src/api/auth.ts` | login（账号密码）/ dev-login / exchange / refresh / logout / me |
| 状态 | `src/stores/auth.ts` | 登录态、令牌调度、到期前自动续期、401 回登录页 |

**登录方式**：主路径是**账号密码登录**（`POST /auth/login`，校验旧系统共享表 `sys_user.password`）——
系统部署在内网、无外网出口，企微扫码链路（`wecom/callback` + `exchange`）保留为可选扩展。

尚未对接的业务域仍走 `src/mock/api.ts`（导出 `api.{ds,query,ticket,grant,audit,admin}`）；
逐个域迁移时新增 `src/api/xxx.ts` 并让页面改 import，最终删掉 mock。

服务端契约在 `server/api/openapi.yaml`（OpenAPI 3.0.3，可直接导入 Postman / Apifox）。
Phase 1 已实现的 8 个接口：ping、企微回调、票据换发、静默续期、登出、
本地模拟登录、`/api/v1/me`、`/api/v1/datasources`。

统一响应 `{code, msg, data}`，`code=0` 为成功；失败时 `data` 缺省、`msg` 可直接展示。

> **CORS**：浏览器 dev 模式由 Vite 代理（`vite.config.ts` 的 `/api` → `127.0.0.1:8099`）绕开跨域；
> Electron 生产形态是 `file://` 源（origin `null`），需在服务端 `infocenter.cors-allowed-origins` 显式放行。

以下几件事已经在 mock 层里按服务端语义实现了，**接真实服务端时不要挪回组件**：

| 语义 | 位置 |
| --- | --- |
| 工单提交时重新 AST 解析重新定级（不信任客户端） | api.ticket.create |
| 会签：全部通过才转「待执行」，任一驳回即终态 | api.ticket.approve |
| 只有提交人本人 + APPROVED 状态才能触发执行 | api.ticket.execute |
| 数据源授权联动（开可提单→开可查询；关可查询→关可提单） | api.admin.setUserDsGrant |
| 每次业务动作写审计日志 | pushAudit（内部） |

## 页面与原型对照

10 个页面全部 Vue 化，与 prototype/index.html 行为一致：

| 原型 section | Vue 路由 |
| --- | --- |
| pg-login | /login |
| pg-workbench | /workbench |
| pg-tickets | /tickets |
| pg-newticket | /tickets/new |
| pg-detail | /tickets/:no |
| pg-mygrants | /grants |
| pg-grantapply | /grants/apply |
| pg-grantapprovals | /grants/approvals |
| pg-grantdetail | /grants/requests/:id |
| pg-audit | /audit |
| pg-admin | /admin |
| pg-settings | /settings |

## 已验证的业务链路

- 只读查询直连执行，结果 / 消息 / 历史三页签
- 伪 WHERE（WHERE 1=1）→ 判 L1 全表 → 拦截弹窗展示可写集合与 EXPLAIN 预估
- 变更拦截 → 转工单（SQL 与数据源自动带入）/ 申请授权
- L3 开发测试库写操作直连执行 + 上报「直连变更」日志
- 多审核人会签：提交 → 1/2 推进 → 2/2 转待执行 → 仅提交人可执行 → 成功回填影响行数
- 非提交人看不到「立即执行」按钮；非审核人看不到审批入口
- 数据源按 user_ds_grant.can_query 下发（张三看不到 log-db）
- 授权 L3 申请自动通过并落台账；L2/L1 进待审批队列
- 审计 7 个页签 + 双源对账（DB 侧条数 > 客户端上报 ⇒ 疑似绕过）

## 待办（等 DB 设计定稿 / 服务端就绪后）

1. src/mock/api.ts → 换成 HTTP 客户端，types.ts 与服务端 OpenAPI 字段对齐
2. 企微扫码登录窗口（内嵌 BrowserWindow + loginTicket 换 JWT，主进程接管凭证不落盘）
3. 真实 SQL 解析（node-sql-parser）替换 core/sql.ts 的 classify
4. ~~Monaco Editor 替换 SqlEditor.vue~~ → 已换 CodeMirror 6（体积远小于 Monaco、无需 worker 配置，
   并自带 schema 表/列补全能力；后续如需 Monaco 仍保持同一套 props/emits 契约）
5. 直连查询引擎（mysql2/pg 连接池、只读校验、超时中断、流式取数）
6. 本地 SQLite（查询历史 / 收藏 / 审计 outbox / 工单草稿）
7. 应用图标 `build/icon.ico` + 代码签名证书（需先开 Windows 开发者模式）
8. electron-updater 自动更新（指向内网 nginx 的 latest.yml）