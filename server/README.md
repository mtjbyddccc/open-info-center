# server · 中心服务端

工单流转、变更执行、集中审计、配置下发，技术栈见 `doc/开发文档.md` §2.2。

- Go 1.22+ / Gin
- MySQL 8 + GORM（平台库）
- SQL 预检：tidb parser（MySQL）/ pg_query_go（PG）
- 部署：Docker Compose（app + mysql + nginx）

## 规划目录

```text
server/
├─ cmd/server/main.go        # 入口
├─ internal/
│  ├─ auth/                  # 企微 OAuth、JWT、client_session
│  ├─ datasource/            # 数据源 CRUD、凭证加解密与下发
│  ├─ ticket/                # 提单预检、审批状态机
│  ├─ executor/              # 唯一写入口，每数据源 FIFO 队列
│  ├─ audit/                 # 审计上报接收与查询（append-only）
│  ├─ notify/                # 企微消息
│  ├─ admin/                 # 用户/角色/权限/授权/系统参数
│  └─ model/                 # 表模型
├─ pkg/                      # 公共库（response / jwt / crypto）
└─ go.mod
```

## 统一响应

```json
{ "code": 0, "msg": "ok", "data": {} }
```

## 本地运行

```bash
go mod tidy
go run ./cmd/server
```
