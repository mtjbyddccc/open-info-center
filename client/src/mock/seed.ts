/**
 * seed.ts · 初始演示数据（纯内存，刷新页面即重置）
 *
 * 数据来源：prototype/js/data.js + grant.js，按 V1.1 需求口径整理。
 * 将来接真实服务端时，本文件整体丢弃，由 api 层改为 HTTP 调用。
 */
import type { AuditLog, CurrentUser, DictItem, Grant, GrantRequest, Ticket } from '@/types'

/* ============================================================
   用户与身份
============================================================ */

export const USERS: Record<string, CurrentUser> = {
  USER: { key: 'zhangsan', name: '张三', dept: '开发部', roleTxt: '普通用户', role: 'USER' },
  AUDITOR: { key: 'lisi', name: '李四', dept: 'DBA 组', roleTxt: '审核人', role: 'AUDITOR' },
  ADMIN: { key: 'wangwu', name: '王五', dept: '平台组', roleTxt: '管理员', role: 'ADMIN' },
}

/* ============================================================
   字典
============================================================ */

export const RISK_TXT: Record<string, string> = {
  R1: 'UPDATE / DELETE 无 WHERE 或恒真谓词（可写集合 = 全表）',
  R2: 'DROP TABLE / DROP DATABASE / TRUNCATE（不可逆全表）',
  R3: '预估影响行数超过阈值（默认 1 万行）',
  R4: '单工单语句数量超过阈值（默认 10 条）',
  R5: 'ALTER 删列 / 改列类型等破坏性 DDL',
  R6: '涉及 L1 核心库基础表（绕过视图代理）',
  R7: '涉及敏感表 / 敏感列的写入',
  R8: '预估影响行数在阈值下但扫描行数巨大（无索引全表扫）',
  R9: '同一工单内混入读写混合语句',
  R10: '非工作时间的变更请求',
}

/** 规则分三级：硬阻断 / 强管控 / 提示 —— 误报率治理的核心 */
export const RISK_SEV: Record<string, 'err' | 'warn' | 'tip'> = {
  R1: 'err',
  R2: 'err',
  R5: 'err',
  R6: 'err',
  R3: 'warn',
  R4: 'warn',
  R7: 'warn',
  R8: 'tip',
  R9: 'tip',
  R10: 'tip',
}

export const SEV_TXT: Record<string, string> = {
  err: '硬阻断 · 不可申请豁免',
  warn: '强管控 · 需二级审批',
  tip: '提示 · 仅记录不打扰',
}

/** 工单状态 */
export const ST: Record<string, DictItem> = {
  DRAFT: { t: '草稿', c: 'gray' },
  PENDING: { t: '待审核', c: 'amber' },
  APPROVED: { t: '待执行', c: 'blue' },
  EXECUTING: { t: '执行中', c: 'purple' },
  SUCCESS: { t: '已成功', c: 'green' },
  REJECTED: { t: '已驳回', c: 'red' },
  FAILED: { t: '执行失败', c: 'red' },
  CANCELED: { t: '已取消', c: 'gray' },
}

export const RISK: Record<string, DictItem> = {
  HIGH: { t: '高危', c: 'red' },
  MID: { t: '中危', c: 'amber' },
  LOW: { t: '低危', c: 'green' },
}

/** 审计动作 */
export const ACT: Record<string, DictItem> = {
  LOGIN: { t: '登录', c: 'blue' },
  QUERY: { t: '查询上报', c: 'gray' },
  SUBMIT: { t: '提交工单', c: 'blue' },
  APPROVE: { t: '审批通过', c: 'green' },
  REJECT: { t: '审批驳回', c: 'red' },
  EXEC: { t: '执行变更', c: 'purple' },
  CANCEL: { t: '取消工单', c: 'gray' },
  G_REQ: { t: '申请授权', c: 'amber' },
  G_OK: { t: '授权生效', c: 'green' },
  G_NO: { t: '授权驳回', c: 'red' },
  G_REVOKE: { t: '授权撤销', c: 'red' },
  G_HIT: { t: '授权命中', c: 'green' },
  EXPORT: { t: '导出数据', c: 'amber' },
  VIOLATION: { t: '越权尝试', c: 'red' },
  BACKUP: { t: '执行前备份', c: 'blue' },
  ROLLBACK: { t: '发起回滚', c: 'amber' },
  DIRECT: { t: '直连变更', c: 'amber' },
}

/** 审计来源（可信度标记） */
export const SRC: Record<string, DictItem> = {
  CLIENT: { t: '客户端', c: 'gray' },
  DB: { t: 'DB 侧', c: 'blue' },
  SERVER: { t: '服务端', c: 'purple' },
}

/** 授权申请单状态 */
export const GST: Record<string, DictItem> = {
  PENDING: { t: '待审批', c: 'amber' },
  APPROVED: { t: '已生效', c: 'green' },
  REJECTED: { t: '已驳回', c: 'red' },
  EXPIRED: { t: '已过期', c: 'gray' },
  REVOKED: { t: '已撤销', c: 'gray' },
  SUSPENDED: { t: '已暂停', c: 'gray' },
}

/* ============================================================
   数据源
============================================================ */

export interface DataSource {
  name: string
  db: string
  type: 'MySQL' | 'PostgreSQL'
  tier: 'L1' | 'L2' | 'L3'
  tierName: string
  host: string
  readonlyAccount: string
  auditors: string[]
  status: 1 | 0
}

export const DS_LIST: DataSource[] = [
  {
    name: 'prod-order-db',
    db: 'order_center',
    type: 'MySQL',
    tier: 'L1',
    tierName: '核心生产库',
    host: '10.30.0.11:3306',
    readonlyAccount: 'ro_order',
    auditors: ['李四', '王五'],
    status: 1,
  },
  {
    name: 'prod-user-db',
    db: 'user_center',
    type: 'MySQL',
    tier: 'L1',
    tierName: '核心生产库',
    host: '10.30.0.12:3306',
    readonlyAccount: 'ro_user',
    auditors: ['李四', '周八'],
    status: 1,
  },
  {
    name: 'log-db',
    db: 'logs',
    type: 'MySQL',
    tier: 'L3',
    tierName: '日志库',
    host: '10.30.0.31:3306',
    readonlyAccount: 'ro_log',
    auditors: ['王五'],
    status: 1,
  },
  {
    name: 'dev-order-db',
    db: 'dev_order',
    type: 'MySQL',
    tier: 'L3',
    tierName: '开发测试库',
    host: '10.30.5.21:3306',
    readonlyAccount: 'dev_order',
    auditors: ['周八'],
    status: 1,
  },
]

/** 审核人池 */
export const AUDITOR_POOL = [
  { name: '李四', dept: 'DBA 组', title: 'DBA' },
  { name: '王五', dept: '平台组', title: '平台管理员' },
  { name: '周八', dept: 'DBA 组', title: '资深 DBA' },
]

/* ============================================================
   对象树 / 表结构
============================================================ */

export const TABLES: Record<string, [string, string][]> = {
  'prod-order-db': [
    ['t_order', '356万'],
    ['t_order_item', '892万'],
    ['t_payment', '354万'],
    ['t_activity_cfg', '128'],
    ['t_stock', '2.1万'],
  ],
  'prod-user-db': [
    ['t_user', '35.2万'],
    ['t_user_login_log', '1,204万'],
  ],
  'log-db': [['t_operation_log', '8,930万']],
  'dev-order-db': [
    ['t_order', '3.2万'],
    ['t_order_item', '11.4万'],
    ['t_dev_config', '86'],
  ],
}

export const T_ORDER_SCHEMA: string[][] = [
  ['id', 'BIGINT', 'NO', 'PRI', 'NULL', '主键'],
  ['order_no', 'VARCHAR(32)', 'NO', 'UNI', 'NULL', '业务单号'],
  ['user_id', 'BIGINT', 'NO', 'MUL', 'NULL', '用户ID'],
  ['amount', 'DECIMAL(12,2)', 'NO', '', '0.00', '金额'],
  ['status', 'VARCHAR(20)', 'NO', 'MUL', 'CREATED', '状态'],
  ['created_at', 'DATETIME', 'NO', '', 'CURRENT_TIMESTAMP', '创建时间'],
  ['updated_at', 'DATETIME', 'NO', '', 'CURRENT_TIMESTAMP', '更新时间'],
]

/* ============================================================
   查询结果集（演示静态数据）
============================================================ */

export const ORDER_COLS = ['order_no', 'amount', 'status', 'nickname', 'created_at']

export const ORDER_ROWS: (string | number)[][] = [
  ['SO202610220091', 299.0, 'PENDING_PAY', '阿伟', '10-22 14:02:11'],
  ['SO202610220090', 1280.5, 'PAID', '球球', '10-22 13:55:47'],
  ['SO202610220089', 59.9, 'PENDING_PAY', '小明', '10-22 13:41:03'],
  ['SO202610220088', 8999.0, 'PAID', 'Vicky', '10-22 13:30:29'],
  ['SO202610220087', 45.0, 'CANCELED', '老王', '10-22 13:12:56'],
  ['SO202610220086', 210.0, 'PENDING_PAY', '大熊', '10-22 12:58:14'],
  ['SO202610220085', 66.6, 'PAID', 'Nana', '10-22 12:40:08'],
  ['SO202610220084', 1500.0, 'SHIPPED', '阿杰', '10-22 12:21:35'],
  ['SO202610220083', 328.0, 'PENDING_PAY', '桃子', '10-22 11:57:42'],
  ['SO202610220082', 99.9, 'COMPLETED', '老陈', '10-22 11:30:19'],
]

/* ============================================================
   工作台演示 SQL
============================================================ */

export const DEMOS: Record<string, string> = {
  select: `-- 查询近 7 天待支付订单（只读语句：客户端直连执行）
SELECT o.order_no, o.amount, o.status, u.nickname, o.created_at
FROM t_order o
JOIN t_user u ON u.id = o.user_id
WHERE o.status = 'PENDING_PAY'
  AND o.created_at >= DATE_SUB(NOW(), INTERVAL 7 DAY)
ORDER BY o.created_at DESC
LIMIT 100;`,
  update: `-- 变更语句演示：修正超时未支付订单（将触发客户端拦截）
UPDATE t_order SET status = 'CANCELED', updated_at = NOW()
WHERE status = 'PENDING_PAY' AND created_at < DATE_SUB(NOW(), INTERVAL 2 DAY);`,
  danger: `-- 高危演示：无 WHERE 全表删除（触发 R1 高危规则）
DELETE FROM t_operation_log;`,
  pseudo: `-- ⚠ 伪 WHERE 演示：1=1 恒真，语义上等价于全表更新
-- 平台按 AST 判定「恒真谓词」，可写集合 = 全表，等级 L1
UPDATE t_order SET status = 'CANCELED', updated_at = NOW()
WHERE 1=1;`,
  single: `-- L3 演示：唯一键等值，可写集合 ≤ 1 行
-- 若命中授权 G2026102001（order_no 模板），可免人工审批
UPDATE t_order SET status = 'CANCELED', updated_at = NOW()
WHERE order_no = 'SO202610220091';`,
  devwrite: `-- L3 直连演示：目标库为 dev-order-db（L3 开发测试库）
-- 写操作允许客户端直连执行：不过工单、不经服务端，仅记录操作日志
UPDATE t_order SET status = 'CANCELED', updated_at = NOW()
WHERE order_no = 'DEV202610280031';`,
}

/* ============================================================
   工单（覆盖状态机全部状态）
============================================================ */

export const SEED_TICKETS: Ticket[] = [
  {
    no: 'T202610220001',
    title: '订单超时状态批量修正',
    ds: 'prod-order-db',
    submitter: '张三',
    risk: 'MID',
    status: 'PENDING',
    createdAt: '10-22 14:32',
    auditors: ['李四', '王五'],
    approvals: {},
    reason: '近两日网关抖动导致 1200+ 笔订单支付回调丢失，需将超时未支付订单统一置为已取消并释放库存。',
    expect: '审核通过后由我点击执行',
    risks: [],
    level: 'L2',
    blast: '~ 1,240 行',
    grantId: '',
    sqls: [
      {
        type: 'UPDATE',
        est: '~1,240',
        text: "UPDATE t_order SET status = 'CANCELED', updated_at = NOW()\nWHERE status = 'PENDING_PAY'\n  AND created_at < DATE_SUB(NOW(), INTERVAL 2 DAY);",
      },
    ],
    flow: [
      {
        t: '10-22 14:32',
        u: '张三',
        a: '提交工单',
        cls: '',
        note: '服务端预检通过 · 可写集合 ~ 1,240 行（L2 行集级）· 已选 2 位审核人会签（任一驳回即终态）',
      },
    ],
  },
  {
    no: 'T202610170015',
    title: '回填历史用户昵称',
    ds: 'prod-user-db',
    submitter: '钱七',
    risk: 'HIGH',
    status: 'PENDING',
    createdAt: '10-17 11:05',
    auditors: ['李四', '王五', '周八'],
    approvals: {},
    reason: '运营活动统计需要历史用户昵称，全量回填。',
    expect: '审核通过后由我点击执行',
    risks: ['R1', 'R3'],
    level: 'L1',
    blast: '全表（352,000 行）',
    grantId: '',
    sqls: [{ type: 'UPDATE', est: '全表 ~352,000', text: "UPDATE t_user SET nickname = CONCAT('用户', id);" }],
    flow: [
      {
        t: '10-17 11:05',
        u: '钱七',
        a: '提交工单',
        cls: '',
        note: '触发高危规则 R1（无 WHERE 全表变更）+ R3（影响行数超阈值）· 等级 L1，已选 3 位审核人会签',
      },
    ],
  },
  {
    no: 'T202610150031',
    title: '删除冗余字段 mobile_backup',
    ds: 'prod-user-db',
    submitter: '赵六',
    risk: 'HIGH',
    status: 'PENDING',
    createdAt: '10-15 16:48',
    auditors: ['李四'],
    approvals: {},
    reason: '双写迁移已满一个月，旧字段确认无引用，删除以节省存储。',
    expect: '今日 22:00 低峰执行',
    risks: ['R5'],
    level: 'L1',
    blast: '表结构（不可逆）',
    grantId: '',
    sqls: [{ type: 'ALTER', est: 'DDL', text: 'ALTER TABLE t_user DROP COLUMN mobile_backup;' }],
    flow: [
      {
        t: '10-15 16:48',
        u: '赵六',
        a: '提交工单',
        cls: '',
        note: '触发规则 R5（破坏性 DDL：删列）· 等级 L1，须二级审批（单人审核人 + 数据 Owner）',
      },
    ],
  },
  {
    no: 'T202610200012',
    title: '修复库存负数问题',
    ds: 'prod-order-db',
    submitter: '张三',
    risk: 'LOW',
    status: 'EXECUTING',
    createdAt: '10-20 10:11',
    auditors: ['李四'],
    approvals: { 李四: { r: 'ok', note: '影响面小，同意。执行前请截图确认。', at: '10-20 11:02' } },
    reason: '并发扣减导致 8 个 SKU 库存为负，修正为 0 并补齐流水。',
    expect: '审核通过后由我点击执行',
    risks: [],
    level: 'L3',
    blast: '≤ 8 行',
    grantId: '',
    sqls: [
      {
        type: 'UPDATE',
        est: '~8',
        exec: { status: 'RUN', rows: null },
        text: 'UPDATE t_stock SET qty = 0 WHERE qty < 0;',
      },
      {
        type: 'INSERT',
        est: '~8',
        exec: { status: 'WAIT', rows: null },
        text: "INSERT INTO t_stock_log(sku_id, delta, reason)\nSELECT sku_id, -qty, '修正负库存' FROM t_stock WHERE qty < 0;",
      },
    ],
    flow: [
      { t: '10-20 10:11', u: '张三', a: '提交工单', cls: '', note: '预检通过 · 可写集合 ≤ 8 行（L3 单行级）· 低风险' },
      { t: '10-20 11:02', u: '李四', a: '审批通过（会签完成 1/1）', cls: 't-green', note: '影响面小，同意。执行前请截图确认。' },
      {
        t: '10-20 11:05',
        u: '张三',
        a: '提交人触发执行',
        cls: 't-blue',
        note: '提交人在客户端点击执行 · 服务端 Executor 取出队列（变更账号）',
      },
      { t: '10-20 11:05', u: '系统', a: '进入执行队列（prod-order-db 串行）', cls: 't-gray', note: '' },
    ],
  },
  {
    no: 'T202610200011',
    title: '删除测试账号数据',
    ds: 'prod-user-db',
    submitter: '张三',
    risk: 'MID',
    status: 'APPROVED',
    createdAt: '10-20 09:30',
    auditors: ['李四', '王五'],
    approvals: {
      李四: { r: 'ok', note: '低峰执行，注意观察主从延迟。', at: '10-20 10:45' },
      王五: { r: 'ok', note: '范围合理，同意清理。', at: '10-20 14:20' },
    },
    reason: '压测产生的测试账号需要清理。',
    expect: '今日 22:00 低峰执行',
    risks: ['R3'],
    level: 'L1',
    blast: '~ 12,000 行（超阈值）',
    grantId: '',
    sqls: [
      { type: 'DELETE', est: '~12,000', text: "DELETE FROM t_user WHERE email LIKE '%@qa-test.internal';" },
    ],
    flow: [
      {
        t: '10-20 09:30',
        u: '张三',
        a: '提交工单',
        cls: '',
        note: 'R3：预估影响 12,000 行 · 超出 L2 阈值 → 等级 L1，须二级审批（已选 2 位审核人会签）',
      },
      { t: '10-20 10:45', u: '李四', a: '审批通过（会签推进 1/2）', cls: 't-green', note: '低峰执行，注意观察主从延迟。' },
      { t: '10-20 14:20', u: '王五', a: '审批通过（会签完成 2/2）', cls: 't-green', note: '范围合理，同意清理。' },
      {
        t: '10-20 14:20',
        u: '系统',
        a: '等待提交人执行',
        cls: 't-blue',
        note: '已企微通知提交人张三：审核全部通过，请在客户端点击「立即执行」',
      },
    ],
  },
  {
    no: 'T202610210006',
    title: '用户表新增企微字段',
    ds: 'prod-user-db',
    submitter: '张三',
    risk: 'LOW',
    status: 'SUCCESS',
    createdAt: '10-21 15:20',
    auditors: ['李四'],
    approvals: { 李四: { r: 'ok', note: '同意。', at: '10-21 15:41' } },
    reason: '对接企微登录，需要落库企微 userid。',
    expect: '审核通过后由我点击执行',
    risks: [],
    level: 'L2',
    blast: '表结构（可回退）',
    grantId: '',
    sqls: [
      {
        type: 'ALTER',
        est: 'DDL',
        exec: { status: 'SUCCESS', rows: null, dur: '0.86s' },
        text: 'ALTER TABLE t_user ADD COLUMN wecom_userid VARCHAR(64) DEFAULT NULL, ADD UNIQUE KEY uk_wecom (wecom_userid);',
      },
    ],
    flow: [
      { t: '10-21 15:20', u: '张三', a: '提交工单', cls: '', note: '预检通过 · 可回退结构变更，不触及存量行 · 低风险' },
      { t: '10-21 15:41', u: '李四', a: '审批通过（会签完成 1/1）', cls: 't-green', note: '同意。' },
      { t: '10-21 15:43', u: '张三', a: '提交人触发执行', cls: 't-blue', note: '提交人在客户端点击执行 · 服务端 Executor 执行' },
      { t: '10-21 15:43', u: '系统', a: '执行成功', cls: 't-green', note: '耗时 0.86s · 已通知提交人与审核人（企微）' },
    ],
    backup: {
      method: 'DDL',
      snapshotId: 'BK20261021-0001',
      rows: 0,
      rollbackSql: 'ALTER TABLE t_user DROP COLUMN wecom_userid, DROP INDEX uk_wecom;',
      expireAt: '2026-11-20',
    },
  },
  {
    no: 'T202610220003',
    title: '修正订单金额精度误差',
    ds: 'prod-order-db',
    submitter: '张三',
    risk: 'LOW',
    status: 'SUCCESS',
    createdAt: '10-22 10:15',
    auditors: [],
    approvals: {},
    autoApproved: true,
    auditor: '系统（自动审批）',
    reason: '第三方支付回调存在分位舍入误差，导致 1 笔订单金额与对账文件差 0.01 元。',
    expect: '命中授权，由我点击执行',
    risks: [],
    level: 'L3',
    blast: '≤ 1 行',
    grantId: 'G2026102001',
    sqls: [
      {
        type: 'UPDATE',
        est: '~1',
        exec: { status: 'SUCCESS', rows: 1, dur: '0.12s' },
        text: "UPDATE t_order SET amount = 299.00, updated_at = NOW()\nWHERE order_no = 'SO202610220091';",
      },
    ],
    flow: [
      { t: '10-22 10:15', u: '张三', a: '提交工单', cls: '', note: '预检通过 · 可写集合 ≤ 1 行（L3 单行级）· 命中授权 G2026102001 → 免审' },
      { t: '10-22 10:15', u: '系统', a: '命中授权自动审批', cls: 't-green', note: '命中生效授权 G2026102001（order_no 模板），跳过人工审批' },
      { t: '10-22 10:16', u: '张三', a: '提交人触发执行', cls: 't-blue', note: '免审工单同样由提交人点击执行，服务端排队执行' },
      { t: '10-22 10:16', u: '系统', a: '执行成功', cls: 't-green', note: '耗时 0.12s · 影响 1 行 · 已通知提交人（企微）' },
    ],
    backup: {
      method: 'ROW',
      snapshotId: 'BK20261022-0002',
      rows: 1,
      rollbackSql: "UPDATE t_order SET amount = 299.01, updated_at = NOW() WHERE order_no = 'SO202610220091';",
      expireAt: '2026-11-21',
    },
  },
  {
    no: 'T202610180023',
    title: '订单表加状态索引',
    ds: 'prod-order-db',
    submitter: '钱七',
    risk: 'LOW',
    status: 'FAILED',
    createdAt: '10-18 14:02',
    auditors: ['李四'],
    approvals: { 李四: { r: 'ok', note: '同意。', at: '10-18 14:20' } },
    reason: '客服后台按状态筛选慢查询，需要补索引。',
    expect: '审核通过后由我点击执行',
    risks: [],
    level: 'L2',
    blast: '表结构（可回退）',
    grantId: '',
    sqls: [
      {
        type: 'ALTER',
        est: 'DDL',
        exec: { status: 'FAILED', rows: null, err: "Duplicate key name 'idx_status'" },
        text: 'ALTER TABLE t_order ADD INDEX idx_status (status);',
      },
    ],
    flow: [
      { t: '10-18 14:02', u: '钱七', a: '提交工单', cls: '', note: '预检通过 · 可回退结构变更 · 低风险' },
      { t: '10-18 14:20', u: '李四', a: '审批通过（会签完成 1/1）', cls: 't-green', note: '同意。' },
      { t: '10-18 14:26', u: '钱七', a: '提交人触发执行', cls: 't-blue', note: '提交人在客户端点击执行' },
      { t: '10-18 14:26', u: '系统', a: '执行失败', cls: 't-red', note: 'Duplicate key name · 已记录断点，支持修正后重新提审' },
    ],
  },
  {
    no: 'T202610210008',
    title: '清理过期操作日志',
    ds: 'log-db',
    submitter: '赵六',
    risk: 'HIGH',
    status: 'REJECTED',
    createdAt: '10-21 09:12',
    auditors: ['王五', '李四'],
    approvals: {
      王五: {
        r: 'no',
        note: '日志表有归档策略，禁止 TRUNCATE。请改用按时间分批 DELETE 并走归档流程。',
        at: '10-21 09:40',
      },
    },
    reason: '日志表过大影响查询。',
    expect: '审核通过后由我点击执行',
    risks: ['R2'],
    level: 'L1',
    blast: '全表（不可逆）',
    grantId: '',
    sqls: [{ type: 'TRUNCATE', est: '全表', text: 'TRUNCATE TABLE t_operation_log;' }],
    flow: [
      { t: '10-21 09:12', u: '赵六', a: '提交工单', cls: '', note: '触发高危规则 R2（TRUNCATE）· 等级 L1，已选 2 位审核人会签' },
      {
        t: '10-21 09:40',
        u: '王五',
        a: '审批驳回（会签终止）',
        cls: 't-red',
        note: '日志表有归档策略，禁止 TRUNCATE。请改用按时间分批 DELETE 并走归档流程。 · 会签模式下任一驳回即终态，李四无需再审',
      },
    ],
  },
  {
    no: 'T202610160009',
    title: '新增活动配置表',
    ds: 'prod-order-db',
    submitter: '张三',
    risk: 'LOW',
    status: 'CANCELED',
    createdAt: '10-16 11:00',
    auditors: ['李四'],
    approvals: {},
    reason: '双十一活动配置。',
    expect: '审核通过后由我点击执行',
    risks: [],
    level: 'L2',
    blast: '新表（0 行存量）',
    grantId: '',
    sqls: [
      {
        type: 'CREATE',
        est: 'DDL',
        text: 'CREATE TABLE t_activity_cfg (\n  id BIGINT PRIMARY KEY AUTO_INCREMENT,\n  name VARCHAR(64) NOT NULL,\n  start_time DATETIME, end_time DATETIME\n);',
      },
    ],
    flow: [
      { t: '10-16 11:00', u: '张三', a: '提交工单', cls: '', note: '预检通过 · 低风险' },
      { t: '10-16 11:18', u: '张三', a: '取消工单', cls: 't-gray', note: '方案调整，使用现有配置表扩展字段。' },
    ],
  },
]

/* ============================================================
   授权（Grant）
============================================================ */

export const SEED_GRANTS: Grant[] = [
  {
    id: 'G20261026001',
    subject: '张三',
    dept: '开发部',
    ds: 'prod-order-db',
    op: 'UPDATE',
    table: 't_stock',
    scopeKind: 'VIEW',
    scopeName: 'v_t_stock_sku_8801',
    scopeDesc: 'sku_id = 8801 的行（视图代理，WITH CHECK OPTION 强制）',
    scopeCol: 'sku_id',
    scopeVal: '8801',
    tmpl: '',
    maxRows: 1,
    level: 'L3',
    from: '2026-10-26',
    to: '2026-11-02',
    autoApprove: true,
    status: 'APPROVED',
    used: 0,
    lastUsed: '—',
    grantedBy: '系统自动审批',
    approvedAt: '10-26 09:13',
    reason: '库存服务每日需要修正指定 SKU 的库存水位，避免每次走工单审批',
  },
  {
    id: 'G2026102001',
    subject: '张三',
    dept: '开发部',
    ds: 'prod-order-db',
    op: 'UPDATE',
    table: 't_order',
    scopeKind: 'TEMPLATE',
    scopeName: 'order_no = :order_no',
    scopeDesc: 'WHERE order_no = :order_no（业务单号唯一键等值）· 仅可写 status / updated_at',
    tmpl: 'UPDATE t_order SET status = :status, updated_at = :updated_at WHERE order_no = :order_no',
    maxRows: 1,
    level: 'L3',
    from: '2026-10-20',
    to: '2026-11-20',
    autoApprove: true,
    status: 'APPROVED',
    used: 37,
    lastUsed: '10-22 14:05',
    grantedBy: '李四',
    approvedAt: '10-20 09:10',
    reason: '客服后台订单状态修正频次高，按单号授权，避免每次走工单审批',
  },
  {
    id: 'G2026101802',
    subject: '张三',
    dept: '开发部',
    ds: 'prod-order-db',
    op: 'UPDATE',
    table: 't_order',
    scopeKind: 'VIEW',
    scopeName: 'v_t_order_dept7',
    scopeDesc: 'dept_id = 7 的行（视图代理，WITH CHECK OPTION 强制）',
    scopeCol: 'dept_id',
    scopeVal: '7',
    tmpl: '',
    maxRows: 1000,
    level: 'L2',
    from: '2026-10-18',
    to: '2026-11-18',
    autoApprove: true,
    status: 'APPROVED',
    used: 12,
    lastUsed: '10-21 16:20',
    grantedBy: '李四',
    approvedAt: '10-18 10:02',
    reason: '负责华东区（dept_id=7）订单数据修复，需要批量改单行状态',
  },
  {
    id: 'G2026102303',
    subject: '钱七',
    dept: '运维部',
    ds: 'prod-order-db',
    op: 'DELETE',
    table: 't_order_item',
    scopeKind: 'RLS',
    scopeName: 'rls:dept=7',
    scopeDesc: 'dept_id = 7 的行（PG RLS 行级安全策略，数据库层强制）',
    scopeCol: 'dept_id',
    scopeVal: '7',
    tmpl: '',
    maxRows: 500,
    level: 'L2',
    from: '2026-10-23',
    to: '2026-11-23',
    autoApprove: true,
    status: 'APPROVED',
    used: 4,
    lastUsed: '10-24 11:02',
    grantedBy: '李四',
    approvedAt: '10-23 08:40',
    reason: '灰度环境脏数据清理，仅限本部门数据',
  },
  {
    id: 'G2026101504',
    subject: '李四',
    dept: 'DBA 组',
    ds: 'prod-user-db',
    op: 'UPDATE',
    table: 't_user',
    scopeKind: 'TABLE',
    scopeName: 't_user',
    scopeDesc: '整表（无行范围限制）—— 可写集合 = 全表 352,000 行',
    tmpl: '',
    maxRows: 9999999,
    level: 'L1',
    from: '2026-10-15',
    to: '2026-10-16',
    autoApprove: false,
    status: 'EXPIRED',
    used: 3,
    lastUsed: '10-16 02:10',
    grantedBy: '王五',
    approvedAt: '10-15 15:00',
    reason: '历史昵称回填（一次性授权，已到期）',
  },
  {
    id: 'G2026101205',
    subject: '赵六',
    dept: '开发部',
    ds: 'prod-user-db',
    op: 'UPDATE',
    table: 't_user',
    scopeKind: 'TEMPLATE',
    scopeName: 'id = :id',
    scopeDesc: 'WHERE id = :id（主键等值）',
    tmpl: 'UPDATE t_user SET nickname = :nickname WHERE id = :id',
    maxRows: 1,
    level: 'L3',
    from: '2026-10-12',
    to: '2026-11-12',
    autoApprove: true,
    status: 'APPROVED',
    used: 9,
    lastUsed: '10-21 09:31',
    grantedBy: '李四',
    approvedAt: '10-12 10:30',
    reason: '用户资料修正（按主键）',
  },
  {
    id: 'G2026101006',
    subject: '钱七',
    dept: '运维部',
    ds: 'prod-order-db',
    op: 'UPDATE',
    table: 't_order',
    scopeKind: 'TABLE',
    scopeName: 't_order',
    scopeDesc: '整表 —— 可写集合 = 全表 3,560,000 行',
    tmpl: '',
    maxRows: 9999999,
    level: 'L1',
    from: '2026-10-10',
    to: '2026-10-11',
    autoApprove: false,
    status: 'REVOKED',
    used: 1,
    lastUsed: '10-10 22:14',
    grantedBy: '王五',
    approvedAt: '10-10 20:00',
    reason: '大促前数据订正（事后审计发现范围过大，已撤销）',
  },
]

/* ============================================================
   授权申请单
============================================================ */

export const SEED_GRANT_REQUESTS: GrantRequest[] = [
  {
    id: 'GR20261026005',
    subject: '赵六',
    dept: '开发部',
    ds: 'prod-order-db',
    op: 'UPDATE',
    table: 't_order',
    scopeKind: 'VIEW',
    scopeName: 'v_t_order_dept3',
    scopeDesc: 'dept_id = 3 的行（视图代理，WITH CHECK OPTION 强制）',
    scopeCol: 'dept_id',
    scopeVal: '3',
    tmpl: '',
    sql: 'UPDATE t_order SET status = :status, updated_at = NOW() WHERE dept_id = 3;',
    maxRows: 1000,
    level: 'L2',
    from: '2026-10-26',
    to: '2026-11-26',
    autoApprove: true,
    reason: '区域运营需要批量修正本部门订单状态，逐单走工单成本太高',
    status: 'PENDING',
    submittedAt: '10-26 14:20',
    approver: '李四',
    level2: '—',
    auto: false,
    flow: [
      {
        t: '10-26 14:20',
        u: '赵六',
        a: '提交授权申请',
        cls: '',
        note: '服务端 AST 解析：可写集合 = ~ 1,000 行（dept_id 等值限定，命中索引）· 预估等级 L2',
      },
    ],
  },
  {
    id: 'GR20261026001',
    subject: '张三',
    dept: '开发部',
    ds: 'prod-order-db',
    op: 'UPDATE',
    table: 't_stock',
    scopeKind: 'VIEW',
    scopeName: 'v_t_stock_sku_8801',
    scopeDesc: 'sku_id = 8801 的行（视图代理）',
    scopeCol: 'sku_id',
    scopeVal: '8801',
    tmpl: '',
    sql: 'UPDATE t_stock SET qty = 880, updated_at = NOW() WHERE sku_id = 8801;',
    maxRows: 1,
    level: 'L3',
    from: '2026-10-26',
    to: '2026-11-02',
    autoApprove: true,
    reason: '库存服务每日需要修正指定 SKU 的库存水位，避免每次走工单审批',
    status: 'APPROVED',
    submittedAt: '10-26 09:12',
    approver: '—',
    level2: '—',
    auto: true,
    flow: [
      { t: '10-26 09:12', u: '张三', a: '提交授权申请', cls: '', note: '服务端 AST 解析：可写集合 = ≤ 1 行 · 预估等级 L3' },
      {
        t: '10-26 09:13',
        u: '系统',
        a: '自动通过并生效',
        cls: 't-green',
        note: 'L3 单行级：范围明确到唯一键等值，命中 L3 自动审批策略，无需人工审批',
      },
    ],
  },
  {
    id: 'GR20261025002',
    subject: '钱七',
    dept: '运维部',
    ds: 'prod-user-db',
    op: 'DELETE',
    table: 't_user',
    scopeKind: 'TABLE',
    scopeName: 't_user',
    scopeDesc: '整表 —— 可写集合 = 全表 352,000 行',
    sql: "DELETE FROM t_user WHERE status = 'TEST';",
    maxRows: 50000,
    level: 'L1',
    from: '2026-10-25',
    to: '2026-10-26',
    autoApprove: false,
    reason: '清理压测残留的 TEST 状态账号',
    status: 'PENDING',
    submittedAt: '10-25 16:40',
    approver: '李四',
    level2: '待二级审批（安全）',
    auto: false,
    flow: [
      {
        t: '10-25 16:40',
        u: '钱七',
        a: '提交授权申请',
        cls: '',
        note: '服务端 AST 解析：可写集合 = ~ 352,000 行（status 非等值限定，未命中索引）· 超出 L2 阈值 10,000 行 → 预估等级 L1',
      },
    ],
  },
  {
    id: 'GR20261024003',
    subject: '赵六',
    dept: '开发部',
    ds: 'prod-order-db',
    op: 'UPDATE',
    table: 't_order',
    scopeKind: 'TEMPLATE',
    scopeName: 'order_no = :order_no',
    scopeDesc: 'WHERE order_no = :order_no（唯一键等值）',
    scopeCol: 'order_no',
    scopeVal: '',
    tmpl: 'UPDATE t_order SET remark = :remark WHERE order_no = :order_no',
    sql: 'UPDATE t_order SET remark = :remark WHERE order_no = :order_no;',
    maxRows: 1,
    level: 'L3',
    from: '2026-10-24',
    to: '2026-11-24',
    autoApprove: true,
    reason: '售后在工单里补录备注，需要按单号改单行',
    status: 'APPROVED',
    submittedAt: '10-24 11:20',
    approver: '李四',
    level2: '—',
    auto: true,
    flow: [
      { t: '10-24 11:20', u: '赵六', a: '提交授权申请', cls: '', note: '预估等级 L3 · 可写集合 ≤ 1 行' },
      { t: '10-24 11:38', u: '李四', a: '授权通过', cls: 't-green', note: '范围明确，同意。命中该授权的变更免人工审批。' },
    ],
  },
  {
    id: 'GR20261022004',
    subject: '李四',
    dept: 'DBA 组',
    ds: 'prod-user-db',
    op: 'UPDATE',
    table: 't_user',
    scopeKind: 'TABLE',
    scopeName: 't_user',
    scopeDesc: '整表 —— 可写集合 = 全表 352,000 行',
    sql: "UPDATE t_user SET nickname = CONCAT('用户', id);",
    maxRows: 9999999,
    level: 'L1',
    from: '2026-10-22',
    to: '2026-10-23',
    autoApprove: false,
    reason: '历史用户昵称回填',
    status: 'REJECTED',
    submittedAt: '10-22 09:40',
    approver: '王五',
    level2: '安全合规',
    auto: false,
    flow: [
      { t: '10-22 09:40', u: '李四', a: '提交授权申请', cls: '', note: '预估等级 L1 · 可写集合 = 全表' },
      { t: '10-22 10:15', u: '王五', a: '授权驳回', cls: 't-red', note: '全表 UPDATE 权限过大。建议改为按 dept_id 视图代理或按 id 模板授权。' },
    ],
  },
]

/* ============================================================
   审计日志
============================================================ */

type RawAudit = [string, string, string, string, string, string, string, 'CLIENT' | 'DB' | 'SERVER']

const RAW_AUDIT: RawAudit[] = [
  ['10-28 10:22:41', '张三', '开发部', 'DIRECT', 'dev-order-db', "UPDATE t_order SET status='CANCELED' WHERE order_no='DEV202610280031'（L3 库直连执行 · 影响 1 行 · 0.09s）", '192.168.3.21', 'CLIENT'],
  ['10-27 16:05:18', '张三', '开发部', 'DIRECT', 'dev-order-db', "INSERT INTO t_dev_config(name, value) VALUES ('mock_pay', 'on')（L3 库直连执行 · 影响 1 行）", '192.168.3.21', 'CLIENT'],
  ['10-26 14:20:31', '赵六', '开发部', 'G_REQ', 'prod-order-db', '提交授权申请 GR20261026005（t_order UPDATE · L2 · dept_id=3 视图代理）', '192.168.3.77', 'SERVER'],
  ['10-26 09:13:05', '系统', '—', 'G_OK', 'prod-order-db', '授权自动通过并生效 GR20261026001（t_stock UPDATE · L3 · 单行等值）', '10.20.1.5', 'SERVER'],
  ['10-26 09:12:44', '张三', '开发部', 'G_REQ', 'prod-order-db', '提交授权申请 GR20261026001（t_stock UPDATE · L3 · sku_id=8801）', '192.168.3.21', 'SERVER'],
  ['10-26 08:55:12', '张三', '开发部', 'EXPORT', 'prod-order-db', '导出数据 t_order（1,000 行 · 5 列）· 已脱敏', '192.168.3.21', 'CLIENT'],
  ['10-26 08:41:03', '系统', '—', 'VIOLATION', 'prod-user-db', '检测到伪 WHERE 绕过尝试（WHERE 1=1）· 已被服务端 AST 判定拦截', '10.20.1.5', 'SERVER'],
  ['10-25 22:10:31', '系统', '—', 'QUERY', 'prod-order-db', "SELECT ... FROM t_order WHERE status='PAID'（DB 侧采集 · 客户端未上报）", '10.20.1.5', 'DB'],
  ['10-25 21:58:07', '钱七', '运维部', 'QUERY', 'log-db', 'SELECT COUNT(*) FROM t_operation_log（1 行 · 2.87s）', '192.168.8.14', 'CLIENT'],
  ['10-25 19:40:22', '钱七', '运维部', 'G_HIT', 'prod-order-db', '变更命中授权 G2026102303（RLS 行范围）· 自动审批后由服务端执行', '10.20.1.5', 'SERVER'],
  ['10-25 16:40:18', '钱七', '运维部', 'G_REQ', 'prod-user-db', '提交授权申请 GR20261025002（t_user DELETE · L1 整表）', '192.168.8.14', 'SERVER'],
  ['10-25 10:12:55', '系统', '—', 'EXPORT', 'prod-user-db', '导出数据 t_user（8,420 行）· 命中敏感表 PII · 需审批', '192.168.3.77', 'CLIENT'],
  ['10-24 11:38:40', '李四', 'DBA 组', 'G_OK', 'prod-order-db', '授权通过并生效 GR20261024003（t_order UPDATE · L3 · order_no 模板）', '192.168.3.10', 'SERVER'],
  ['10-24 11:20:12', '赵六', '开发部', 'G_REQ', 'prod-order-db', '提交授权申请 GR20261024003（t_order UPDATE · L3）', '192.168.3.77', 'SERVER'],
  ['10-23 08:40:33', '李四', 'DBA 组', 'G_OK', 'prod-order-db', '授权通过并生效 G2026102303（t_order_item DELETE · L2 · PG RLS）', '192.168.3.10', 'SERVER'],
  ['10-22 14:32:11', '张三', '开发部', 'SUBMIT', 'prod-order-db', '提交工单 T202610220001（订单超时状态批量修正）', '192.168.3.21', 'SERVER'],
  ['10-22 14:31:02', '张三', '开发部', 'QUERY', 'prod-order-db', 'SELECT order_no,amount,status FROM t_order WHERE ...（18 行 · 0.21s）', '192.168.3.21', 'CLIENT'],
  ['10-22 13:58:44', '钱七', '运维部', 'QUERY', 'log-db', 'SELECT COUNT(*) FROM t_operation_log（1 行 · 2.87s）', '192.168.8.14', 'DB'],
  ['10-22 11:26:30', '赵六', '开发部', 'QUERY', 'prod-user-db', "SELECT * FROM t_user WHERE email LIKE '%@qa-test...（1,000 行 · 0.65s）", '192.168.3.77', 'CLIENT'],
  ['10-22 10:05:12', '李四', 'DBA 组', 'LOGIN', '—', '企微扫码登录 · Win11 · InfoCenter v1.0.0', '192.168.3.10', 'SERVER'],
  ['10-22 09:41:55', '张三', '开发部', 'LOGIN', '—', '企微扫码登录 · Win11 · InfoCenter v1.0.0', '192.168.3.21', 'SERVER'],
  ['10-21 21:30:07', '系统', '—', 'EXEC', 'prod-user-db', '执行工单 T202610210006 · 成功 · 0.86s', '10.20.1.5', 'SERVER'],
  ['10-21 15:41:33', '李四', 'DBA 组', 'APPROVE', 'prod-user-db', '审批通过 T202610210006', '192.168.3.10', 'SERVER'],
  ['10-21 15:20:01', '张三', '开发部', 'SUBMIT', 'prod-user-db', '提交工单 T202610210006（用户表新增企微字段）', '192.168.3.21', 'SERVER'],
  ['10-21 14:22:10', '赵六', '开发部', 'QUERY', 'prod-order-db', "SELECT * FROM t_order WHERE status='PENDING_PAY' ...（1,000 行 · 0.44s）", '192.168.3.77', 'DB'],
  ['10-21 09:40:18', '王五', '平台组', 'REJECT', 'log-db', '审批驳回 T202610210008（TRUNCATE 高危）', '192.168.1.6', 'SERVER'],
  ['10-21 09:12:44', '赵六', '开发部', 'SUBMIT', 'log-db', '提交工单 T202610210008（清理过期操作日志）', '192.168.3.77', 'SERVER'],
  ['10-20 14:21:36', '系统', '—', 'EXEC', 'prod-order-db', '执行工单 T202610180023 · 失败 · Duplicate key name', '10.20.1.5', 'SERVER'],
  ['10-20 11:02:19', '李四', 'DBA 组', 'APPROVE', 'prod-order-db', '审批通过 T202610200012', '192.168.3.10', 'SERVER'],
  ['10-20 09:30:55', '赵六', '开发部', 'SUBMIT', 'prod-user-db', '提交工单 T202610200011（删除测试账号数据）', '192.168.3.77', 'SERVER'],
]

export function seedAuditLogs(): AuditLog[] {
  return RAW_AUDIT.map((r) => ({
    ts: r[0],
    user: r[1],
    dept: r[2],
    action: r[3],
    ds: r[4],
    detail: r[5],
    ip: r[6],
    source: r[7],
  }))
}

/** 双源对账：客户端上报 vs DB 侧采集（DB 侧多于客户端侧 = 存在绕过或丢报） */
export const SEED_RECONCILE = [
  { ds: 'prod-order-db', client: 1284, db: 1297, diff: 13 },
  { ds: 'prod-user-db', client: 642, db: 643, diff: 1 },
  { ds: 'log-db', client: 0, db: 0, diff: 0 },
]

/* ============================================================
   本地查询历史
============================================================ */

export const SEED_QUERY_HIST: [string, string, string, string][] = [
  ['10-22 14:31', 'prod-order-db', 'SELECT order_no, amount, status FROM t_order WHERE ...', '成功'],
  ['10-22 11:26', 'prod-user-db', 'SELECT * FROM t_user WHERE email LIKE ...', '成功'],
  ['10-22 10:58', 'prod-order-db', 'EXPLAIN SELECT * FROM t_order WHERE status=...', '成功'],
  ['10-22 10:12', 'prod-order-db', 'SHOW INDEX FROM t_order', '成功'],
  ['10-21 17:44', 'log-db', 'SELECT COUNT(*) FROM t_operation_log', '成功'],
]

/* ============================================================
   权限模型（角色权限点 / 用户 × 数据源授权）
============================================================ */

export const PERMS: [string, string][] = [
  ['wb', 'SQL 工作台（直连查询）'],
  ['export', '结果导出（CSV / Excel）'],
  ['submit', '提交变更工单'],
  ['approve', '审批工单（通过 / 驳回）'],
  ['audit', '审计日志查询'],
  ['usermgr', '用户与角色管理'],
  ['role', '角色权限配置'],
  ['grant', '用户数据源授权'],
  ['ds', '数据源管理'],
  ['auditor', '审核人配置'],
  ['cfg', '系统参数'],
]

/** 系统角色的核心权限锁定（不可取消） */
export const PERM_LOCKED: Record<string, string[]> = {
  USER: ['wb', 'submit'],
  AUDITOR: ['approve', 'audit'],
  ADMIN: ['usermgr', 'role', 'grant', 'ds', 'auditor', 'cfg'],
}

export interface Role {
  code: string
  name: string
  sys: boolean
  perms: string[]
}

export const SEED_ROLES: Role[] = [
  { code: 'USER', name: '普通用户', sys: true, perms: ['wb', 'export', 'submit'] },
  { code: 'AUDITOR', name: '审核人', sys: true, perms: ['wb', 'export', 'submit', 'approve', 'audit'] },
  { code: 'ADMIN', name: '管理员', sys: true, perms: PERMS.map((p) => p[0]) },
  { code: 'DEV_SENIOR', name: '高级开发（自定义）', sys: false, perms: ['wb', 'export', 'submit', 'audit'] },
]

/** 用户 × 数据源授权：q=可查询 t=可提单；缺失视为未授权 */
export type UserDsGrant = Record<string, Record<string, { q: number; t: number }>>

export const SEED_USER_DS_GRANTS: UserDsGrant = {
  zhangsan: {
    'prod-order-db': { q: 1, t: 1 },
    'prod-user-db': { q: 1, t: 0 },
    'dev-order-db': { q: 1, t: 1 },
  },
  lisi: {
    'prod-order-db': { q: 1, t: 1 },
    'prod-user-db': { q: 1, t: 1 },
    'log-db': { q: 1, t: 1 },
    'dev-order-db': { q: 1, t: 1 },
  },
  wangwu: {
    'prod-order-db': { q: 1, t: 1 },
    'prod-user-db': { q: 1, t: 1 },
    'log-db': { q: 1, t: 1 },
    'dev-order-db': { q: 1, t: 1 },
  },
  zhaoliu: { 'prod-user-db': { q: 1, t: 1 } },
  qianqi: { 'log-db': { q: 1, t: 0 } },
  sunjiu: {},
}

/* ============================================================
   敏感表 / 权限收敛
============================================================ */

export const SENSITIVE_TABLES = [
  { table: 't_user', ds: 'prod-user-db', cols: 'mobile, email, id_card', lvl: 'PII', policy: '禁止导出 · 查询默认脱敏' },
  { table: 't_payment', ds: 'prod-order-db', cols: 'pay_no, amount', lvl: '财务', policy: '禁止导出' },
  { table: 't_order', ds: 'prod-order-db', cols: 'nickname, amount', lvl: '客户主数据', policy: '导出需审批' },
]

export interface ConvergeItem {
  ds: string
  tier: 'L1' | 'L2' | 'L3'
  accounts: number
  revoked: number
  banned: string
  state: 'done' | 'part' | 'no'
}

export const CONVERGE: ConvergeItem[] = [
  { ds: 'prod-order-db', tier: 'L1', accounts: 12, revoked: 12, banned: '已封禁', state: 'done' },
  { ds: 'prod-user-db', tier: 'L1', accounts: 9, revoked: 9, banned: '已封禁', state: 'done' },
  { ds: 'log-db', tier: 'L3', accounts: 4, revoked: 4, banned: '不适用（L3）', state: 'done' },
  { ds: 'dev-order-db', tier: 'L3', accounts: 6, revoked: 6, banned: '不适用（L3）', state: 'done' },
]
