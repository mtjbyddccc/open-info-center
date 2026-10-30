# client · 桌面端客户端

数据库审计客户端（本地桌面版），技术栈见 `doc/开发文档.md` §2.1。

- Electron 30+（主进程 Node.js）
- 渲染进程：Vue 3 + TypeScript + Vite
- Monaco Editor（SQL 编辑）、better-sqlite3（本地历史）、electron-builder（打包）

## 规划目录

```
client/
├─ electron/          # 主进程
│  ├─ main.ts         # 入口：窗口、托盘、IPC 注册
│  ├─ preload.ts      # 上下文隔离桥，暴露具名通道
│  └─ modules/        # QueryEngine / SqlGuard / LocalStore / CredentialVault / ApiClient / AutoUpdater
├─ src/               # 渲染进程
│  ├─ main.ts
│  ├─ App.vue
│  ├─ router/         # /login /main(sql工作台/工单/审计/管理)
│  ├─ views/
│  ├─ components/
│  ├─ api/            # 服务端接口封装
│  └─ stores/
├─ index.html
├─ vite.config.ts
└─ package.json
```

## 开发命令

```bash
npm install
npm run dev          # 渲染进程开发服务器
npm run electron:dev # Electron 联调
npm run dist         # electron-builder 出 NSIS 安装包
```
