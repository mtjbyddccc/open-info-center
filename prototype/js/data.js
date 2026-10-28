/* ============================================================
   data.js · 演示数据与字典（全部为前端模拟数据）
============================================================ */

/* 用户与角色 */
const USERS = {
  USER:{name:'张三',dept:'开发部',roleTxt:'普通用户'},
  AUDITOR:{name:'李四',dept:'DBA 组',roleTxt:'审核人'},
  ADMIN:{name:'王五',dept:'平台组',roleTxt:'管理员'},
};

/* 字典 */
const RISK_TXT={
  R1:'UPDATE / DELETE 无 WHERE 或恒真谓词（可写集合 = 全表）',
  R2:'DROP TABLE / DROP DATABASE / TRUNCATE（不可逆全表）',
  R3:'预估影响行数超过阈值（默认 1 万行）',
  R4:'单工单语句数量超过阈值（默认 10 条）',
  R5:'ALTER 删列 / 改列类型等破坏性 DDL',
  R6:'涉及 L1 核心库基础表（绕过视图代理）',
  R7:'涉及敏感表 / 敏感列的写入',
  R8:'预估影响行数在阈值下但扫描行数巨大（无索引全表扫）',
  R9:'同一工单内混入读写混合语句',
  R10:'非工作时间的变更请求',
};
/* 规则分三级：硬阻断 / 强管控 / 提示（仅记录）—— 误报率治理的核心 */
const RISK_SEV={
  R1:'err',R2:'err',R5:'err',R6:'err',
  R3:'warn',R4:'warn',R7:'warn',
  R8:'tip',R9:'tip',R10:'tip',
};
const SEV_TXT={err:'硬阻断 · 不可申请豁免',warn:'强管控 · 需二级审批',tip:'提示 · 仅记录不打扰'};
const ST={
  DRAFT:{t:'草稿',c:'gray'},PENDING:{t:'待审核',c:'amber'},APPROVED:{t:'待执行',c:'blue'},
  EXECUTING:{t:'执行中',c:'purple'},SUCCESS:{t:'已成功',c:'green'},REJECTED:{t:'已驳回',c:'red'},
  FAILED:{t:'执行失败',c:'red'},CANCELED:{t:'已取消',c:'gray'},
};
const RISK={HIGH:{t:'高危',c:'red'},MID:{t:'中危',c:'amber'},LOW:{t:'低危',c:'green'}};
const ACT={
  LOGIN:{t:'登录',c:'blue'},QUERY:{t:'查询上报',c:'gray'},SUBMIT:{t:'提交工单',c:'blue'},
  APPROVE:{t:'审批通过',c:'green'},REJECT:{t:'审批驳回',c:'red'},EXEC:{t:'执行变更',c:'purple'},
  CANCEL:{t:'取消工单',c:'gray'},
  G_REQ:{t:'申请授权',c:'amber'},G_OK:{t:'授权生效',c:'green'},G_NO:{t:'授权驳回',c:'red'},
  G_REVOKE:{t:'授权撤销',c:'red'},G_HIT:{t:'授权命中',c:'green'},
  EXPORT:{t:'导出数据',c:'amber'},VIOLATION:{t:'越权尝试',c:'red'},
  BACKUP:{t:'执行前备份',c:'blue'},ROLLBACK:{t:'发起回滚',c:'amber'},
  DIRECT:{t:'直连变更',c:'amber'},   /* L3 库直连写：不经服务端，仅客户端上报操作日志 */
};
/* 审计来源（可信度标记）：CLIENT=客户端上报（体验层）/ DB=数据库侧采集（强制层）/ SERVER=服务端记录 */
const SRC={CLIENT:{t:'客户端',c:'gray'},DB:{t:'DB 侧',c:'blue'},SERVER:{t:'服务端',c:'purple'}};

/* 工单（覆盖状态机全部状态）
   auditors = 提交人选择的审核人（来自该数据源可选审核人列表，多选 = 会签）
   approvals = 会签进度 { 姓名:{r:'ok'|'no', note, at} }；任一驳回即终态，全部通过才进入「待执行」 */
let tickets=[
 {no:'T202610220001',title:'订单超时状态批量修正',ds:'prod-order-db',submitter:'张三',risk:'MID',status:'PENDING',createdAt:'10-22 14:32',
  auditors:['李四','王五'],approvals:{},
  reason:'近两日网关抖动导致 1200+ 笔订单支付回调丢失，需将超时未支付订单统一置为已取消并释放库存。',expect:'审核通过后由我点击执行',risks:[],
  level:'L2',blast:'~ 1,240 行',grantId:'',
  sqls:[{type:'UPDATE',est:'~1,240',text:"UPDATE t_order SET status = 'CANCELED', updated_at = NOW()\nWHERE status = 'PENDING_PAY'\n  AND created_at < DATE_SUB(NOW(), INTERVAL 2 DAY);"}],
  flow:[{t:'10-22 14:32',u:'张三',a:'提交工单',cls:'',note:'服务端预检通过 · 可写集合 ~ 1,240 行（L2 行集级）· 已选 2 位审核人会签（任一驳回即终态）'}]},
 {no:'T202610170015',title:'回填历史用户昵称',ds:'prod-user-db',submitter:'钱七',risk:'HIGH',status:'PENDING',createdAt:'10-17 11:05',
  auditors:['李四','王五','周八'],approvals:{},
  reason:'运营活动统计需要历史用户昵称，全量回填。',expect:'审核通过后由我点击执行',risks:['R1','R3'],
  level:'L1',blast:'全表（352,000 行）',grantId:'',
  sqls:[{type:'UPDATE',est:'全表 ~352,000',text:"UPDATE t_user SET nickname = CONCAT('用户', id);"}],
  flow:[{t:'10-17 11:05',u:'钱七',a:'提交工单',cls:'',note:'触发高危规则 R1（无 WHERE 全表变更）+ R3（影响行数超阈值）· 等级 L1，已选 3 位审核人会签'}]},
 {no:'T202610150031',title:'删除冗余字段 mobile_backup',ds:'prod-user-db',submitter:'赵六',risk:'HIGH',status:'PENDING',createdAt:'10-15 16:48',
  auditors:['李四'],approvals:{},
  reason:'双写迁移已满一个月，旧字段确认无引用，删除以节省存储。',expect:'今日 22:00 低峰执行',risks:['R5'],
  level:'L1',blast:'表结构（不可逆）',grantId:'',
  sqls:[{type:'ALTER',est:'DDL',text:"ALTER TABLE t_user DROP COLUMN mobile_backup;"}],
  flow:[{t:'10-15 16:48',u:'赵六',a:'提交工单',cls:'',note:'触发规则 R5（破坏性 DDL：删列）· 等级 L1，须二级审批（单人审核人 + 数据 Owner）'}]},
 {no:'T202610200012',title:'修复库存负数问题',ds:'prod-order-db',submitter:'张三',risk:'LOW',status:'EXECUTING',createdAt:'10-20 10:11',
  auditors:['李四'],approvals:{'李四':{r:'ok',note:'影响面小，同意。执行前请截图确认。',at:'10-20 11:02'}},
  reason:'并发扣减导致 8 个 SKU 库存为负，修正为 0 并补齐流水。',expect:'审核通过后由我点击执行',risks:[],
  level:'L3',blast:'≤ 8 行',grantId:'',
  sqls:[{type:'UPDATE',est:'~8',exec:{status:'RUN',rows:null},text:"UPDATE t_stock SET qty = 0 WHERE qty < 0;"},
        {type:'INSERT',est:'~8',exec:{status:'WAIT',rows:null},text:"INSERT INTO t_stock_log(sku_id, delta, reason)\nSELECT sku_id, -qty, '修正负库存' FROM t_stock WHERE qty < 0;"}],
  flow:[{t:'10-20 10:11',u:'张三',a:'提交工单',cls:'',note:'预检通过 · 可写集合 ≤ 8 行（L3 单行级）· 低风险'},
        {t:'10-20 11:02',u:'李四',a:'审批通过（会签完成 1/1）',cls:'t-green',note:'影响面小，同意。执行前请截图确认。'},
        {t:'10-20 11:05',u:'张三',a:'提交人触发执行',cls:'t-blue',note:'提交人在客户端点击执行 · 服务端 Executor 取出队列（变更账号）'},
        {t:'10-20 11:05',u:'系统',a:'进入执行队列（prod-order-db 串行）',cls:'t-gray'}]},
 {no:'T202610200011',title:'删除测试账号数据',ds:'prod-user-db',submitter:'张三',risk:'MID',status:'APPROVED',createdAt:'10-20 09:30',
  auditors:['李四','王五'],approvals:{
    '李四':{r:'ok',note:'低峰执行，注意观察主从延迟。',at:'10-20 10:45'},
    '王五':{r:'ok',note:'范围合理，同意清理。',at:'10-20 14:20'}},
  reason:'压测产生的测试账号需要清理。',expect:'今日 22:00 低峰执行',risks:['R3'],
  level:'L1',blast:'~ 12,000 行（超阈值）',grantId:'',
  sqls:[{type:'DELETE',est:'~12,000',text:"DELETE FROM t_user WHERE email LIKE '%@qa-test.internal';"}],
  flow:[{t:'10-20 09:30',u:'张三',a:'提交工单',cls:'',note:'R3：预估影响 12,000 行 · 超出 L2 阈值 → 等级 L1，须二级审批（已选 2 位审核人会签）'},
        {t:'10-20 10:45',u:'李四',a:'审批通过（会签推进 1/2）',cls:'t-green',note:'低峰执行，注意观察主从延迟。'},
        {t:'10-20 14:20',u:'王五',a:'审批通过（会签完成 2/2）',cls:'t-green',note:'范围合理，同意清理。'},
        {t:'10-20 14:20',u:'系统',a:'等待提交人执行',cls:'t-blue',note:'已企微通知提交人张三：审核全部通过，请在客户端点击「立即执行」'}]},
 {no:'T202610210006',title:'用户表新增企微字段',ds:'prod-user-db',submitter:'张三',risk:'LOW',status:'SUCCESS',createdAt:'10-21 15:20',
  auditors:['李四'],approvals:{'李四':{r:'ok',note:'同意。',at:'10-21 15:41'}},
  reason:'对接企微登录，需要落库企微 userid。',expect:'审核通过后由我点击执行',risks:[],
  level:'L2',blast:'表结构（可回退）',grantId:'',
  sqls:[{type:'ALTER',est:'DDL',exec:{status:'SUCCESS',rows:null,dur:'0.86s'},text:"ALTER TABLE t_user ADD COLUMN wecom_userid VARCHAR(64) DEFAULT NULL, ADD UNIQUE KEY uk_wecom (wecom_userid);"}],
  flow:[{t:'10-21 15:20',u:'张三',a:'提交工单',cls:'',note:'预检通过 · 可回退结构变更，不触及存量行 · 低风险'},
        {t:'10-21 15:41',u:'李四',a:'审批通过（会签完成 1/1）',cls:'t-green',note:'同意。'},
        {t:'10-21 15:43',u:'张三',a:'提交人触发执行',cls:'t-blue',note:'提交人在客户端点击执行 · 服务端 Executor 执行'},
        {t:'10-21 15:43',u:'系统',a:'执行成功',cls:'t-green',note:'耗时 0.86s · 已通知提交人与审核人（企微）'}]},
 {no:'T202610220003',title:'修正订单金额精度误差',ds:'prod-order-db',submitter:'张三',risk:'LOW',status:'SUCCESS',createdAt:'10-22 10:15',auditor:'系统（自动审批）',
  autoApproved:true,
  reason:'第三方支付回调存在分位舍入误差，导致 1 笔订单金额与对账文件差 0.01 元。',expect:'命中授权，由我点击执行',risks:[],
  level:'L3',blast:'≤ 1 行',grantId:'G2026102001',
  sqls:[{type:'UPDATE',est:'~1',exec:{status:'SUCCESS',rows:1,dur:'0.12s'},text:"UPDATE t_order SET amount = 299.00, updated_at = NOW()\nWHERE order_no = 'SO202610220091';"}],
  flow:[{t:'10-22 10:15',u:'张三',a:'提交工单',cls:'',note:'预检通过 · 可写集合 ≤ 1 行（L3 单行级）· 命中授权 G2026102001 → 免审'},
        {t:'10-22 10:15',u:'系统',a:'命中授权自动审批',cls:'t-green',note:'命中生效授权 G2026102001（order_no 模板），跳过人工审批'},
        {t:'10-22 10:16',u:'张三',a:'提交人触发执行',cls:'t-blue',note:'免审工单同样由提交人点击执行，服务端排队执行'},
        {t:'10-22 10:16',u:'系统',a:'执行成功',cls:'t-green',note:'耗时 0.12s · 影响 1 行 · 已通知提交人（企微）'}]},
 {no:'T202610180023',title:'订单表加状态索引',ds:'prod-order-db',submitter:'钱七',risk:'LOW',status:'FAILED',createdAt:'10-18 14:02',
  auditors:['李四'],approvals:{'李四':{r:'ok',note:'同意。',at:'10-18 14:20'}},
  reason:'客服后台按状态筛选慢查询，需要补索引。',expect:'审核通过后由我点击执行',risks:[],
  level:'L2',blast:'表结构（可回退）',grantId:'',
  sqls:[{type:'ALTER',est:'DDL',exec:{status:'FAILED',rows:null,err:"Duplicate key name 'idx_status'"},text:"ALTER TABLE t_order ADD INDEX idx_status (status);"}],
  flow:[{t:'10-18 14:02',u:'钱七',a:'提交工单',cls:'',note:'预检通过 · 可回退结构变更 · 低风险'},
        {t:'10-18 14:20',u:'李四',a:'审批通过（会签完成 1/1）',cls:'t-green',note:'同意。'},
        {t:'10-18 14:26',u:'钱七',a:'提交人触发执行',cls:'t-blue',note:'提交人在客户端点击执行'},
        {t:'10-18 14:26',u:'系统',a:'执行失败',cls:'t-red',note:'Duplicate key name · 已记录断点，支持修正后重新提审'}]},
 {no:'T202610210008',title:'清理过期操作日志',ds:'log-db',submitter:'赵六',risk:'HIGH',status:'REJECTED',createdAt:'10-21 09:12',
  auditors:['王五','李四'],approvals:{'王五':{r:'no',note:'日志表有归档策略，禁止 TRUNCATE。请改用按时间分批 DELETE 并走归档流程。',at:'10-21 09:40'}},
  reason:'日志表过大影响查询。',expect:'审核通过后由我点击执行',risks:['R2'],
  level:'L1',blast:'全表（不可逆）',grantId:'',
  sqls:[{type:'TRUNCATE',est:'全表',text:"TRUNCATE TABLE t_operation_log;"}],
  flow:[{t:'10-21 09:12',u:'赵六',a:'提交工单',cls:'',note:'触发高危规则 R2（TRUNCATE）· 等级 L1，已选 2 位审核人会签'},
        {t:'10-21 09:40',u:'王五',a:'审批驳回（会签终止）',cls:'t-red',note:'日志表有归档策略，禁止 TRUNCATE。请改用按时间分批 DELETE 并走归档流程。 · 会签模式下任一驳回即终态，李四无需再审'}]},
 {no:'T202610160009',title:'新增活动配置表',ds:'prod-order-db',submitter:'张三',risk:'LOW',status:'CANCELED',createdAt:'10-16 11:00',
  auditors:['李四'],approvals:{},
  reason:'双十一活动配置。',expect:'审核通过后由我点击执行',risks:[],
  level:'L2',blast:'新表（0 行存量）',grantId:'',
  sqls:[{type:'CREATE',est:'DDL',text:"CREATE TABLE t_activity_cfg (\n  id BIGINT PRIMARY KEY AUTO_INCREMENT,\n  name VARCHAR(64) NOT NULL,\n  start_time DATETIME, end_time DATETIME\n);"}],
  flow:[{t:'10-16 11:00',u:'张三',a:'提交工单',cls:'',note:'预检通过 · 低风险'},
        {t:'10-16 11:18',u:'张三',a:'取消工单',cls:'t-gray',note:'方案调整，使用现有配置表扩展字段。'}]},
];

/* 工单审核人取值（兼容旧字段 auditor / 免审工单） */
function tkAuditors(t){return t.auditors&&t.auditors.length?t.auditors:(t.auditor?[t.auditor]:[])}

/* 查询结果集（演示静态数据） */
const ORDER_COLS=['order_no','amount','status','nickname','created_at'];
const ORDER_ROWS=[
 ['SO202610220091',299.00,'PENDING_PAY','阿伟','10-22 14:02:11'],
 ['SO202610220090',1280.50,'PAID','球球','10-22 13:55:47'],
 ['SO202610220089',59.90,'PENDING_PAY','小明','10-22 13:41:03'],
 ['SO202610220088',8999.00,'PAID','Vicky','10-22 13:30:29'],
 ['SO202610220087',45.00,'CANCELED','老王','10-22 13:12:56'],
 ['SO202610220086',210.00,'PENDING_PAY','大熊','10-22 12:58:14'],
 ['SO202610220085',66.60,'PAID','Nana','10-22 12:40:08'],
 ['SO202610220084',1500.00,'SHIPPED','阿杰','10-22 12:21:35'],
 ['SO202610220083',328.00,'PENDING_PAY','桃子','10-22 11:57:42'],
 ['SO202610220082',99.90,'COMPLETED','老陈','10-22 11:30:19'],
];

/* 对象树 / 表结构 */
const TABLES={
  'prod-order-db':[['t_order','356万'],['t_order_item','892万'],['t_payment','354万'],['t_activity_cfg','128'],['t_stock','2.1万']],
  'prod-user-db':[['t_user','35.2万'],['t_user_login_log','1,204万']],
  'log-db':[['t_operation_log','8,930万']],
  'dev-order-db':[['t_order','3.2万'],['t_order_item','11.4万'],['t_dev_config','86']],
};
const T_ORDER_SCHEMA=[
 ['id','BIGINT','NO','PRI','NULL','主键'],
 ['order_no','VARCHAR(32)','NO','UNI','NULL','业务单号'],
 ['user_id','BIGINT','NO','MUL','NULL','用户ID'],
 ['amount','DECIMAL(12,2)','NO','','0.00','金额'],
 ['status','VARCHAR(20)','NO','MUL','CREATED','状态'],
 ['created_at','DATETIME','NO','','CURRENT_TIMESTAMP','创建时间'],
 ['updated_at','DATETIME','NO','','CURRENT_TIMESTAMP','更新时间'],
];

/* 审计日志（末位为来源：CLIENT=客户端上报 / DB=数据库侧采集 / SERVER=服务端记录） */
let auditLogs=[
 ['10-28 10:22:41','张三','开发部','DIRECT','dev-order-db',"UPDATE t_order SET status='CANCELED' WHERE order_no='DEV202610280031'（L3 库直连执行 · 影响 1 行 · 0.09s）",'192.168.3.21','CLIENT'],
 ['10-27 16:05:18','张三','开发部','DIRECT','dev-order-db',"INSERT INTO t_dev_config(name, value) VALUES ('mock_pay', 'on')（L3 库直连执行 · 影响 1 行）",'192.168.3.21','CLIENT'],
 ['10-26 14:20:31','赵六','开发部','G_REQ','prod-order-db','提交授权申请 GR20261026005（t_order UPDATE · L2 · dept_id=3 视图代理）','192.168.3.77','SERVER'],
 ['10-26 09:13:05','系统','—','G_OK','prod-order-db','授权自动通过并生效 GR20261026001（t_stock UPDATE · L3 · 单行等值）','10.20.1.5','SERVER'],
 ['10-26 09:12:44','张三','开发部','G_REQ','prod-order-db','提交授权申请 GR20261026001（t_stock UPDATE · L3 · sku_id=8801）','192.168.3.21','SERVER'],
 ['10-26 08:55:12','张三','开发部','EXPORT','prod-order-db','导出数据 t_order（1,000 行 · 5 列）· 已脱敏','192.168.3.21','CLIENT'],
 ['10-26 08:41:03','系统','—','VIOLATION','prod-user-db','检测到伪 WHERE 绕过尝试（WHERE 1=1）· 已被服务端 AST 判定拦截','10.20.1.5','SERVER'],
 ['10-25 22:10:31','系统','—','QUERY','prod-order-db','SELECT ... FROM t_order WHERE status=\'PAID\'（DB 侧采集 · 客户端未上报）','10.20.1.5','DB'],
 ['10-25 21:58:07','钱七','运维部','QUERY','log-db','SELECT COUNT(*) FROM t_operation_log（1 行 · 2.87s）','192.168.8.14','CLIENT'],
 ['10-25 19:40:22','钱七','运维部','G_HIT','prod-order-db','变更命中授权 G2026102303（RLS 行范围）· 自动审批后由服务端执行','10.20.1.5','SERVER'],
 ['10-25 16:40:18','钱七','运维部','G_REQ','prod-user-db','提交授权申请 GR20261025002（t_user DELETE · L1 整表）','192.168.8.14','SERVER'],
 ['10-25 10:12:55','系统','—','EXPORT','prod-user-db','导出数据 t_user（8,420 行）· 命中敏感表 PII · 需审批','192.168.3.77','CLIENT'],
 ['10-24 11:38:40','李四','DBA 组','G_OK','prod-order-db','授权通过并生效 GR20261024003（t_order UPDATE · L3 · order_no 模板）','192.168.3.10','SERVER'],
 ['10-24 11:20:12','赵六','开发部','G_REQ','prod-order-db','提交授权申请 GR20261024003（t_order UPDATE · L3）','192.168.3.77','SERVER'],
 ['10-23 08:40:33','李四','DBA 组','G_OK','prod-order-db','授权通过并生效 G2026102303（t_order_item DELETE · L2 · PG RLS）','192.168.3.10','SERVER'],
 ['10-22 14:32:11','张三','开发部','SUBMIT','prod-order-db','提交工单 T202610220001（订单超时状态批量修正）','192.168.3.21','SERVER'],
 ['10-22 14:31:02','张三','开发部','QUERY','prod-order-db','SELECT order_no,amount,status FROM t_order WHERE ...（18 行 · 0.21s）','192.168.3.21','CLIENT'],
 ['10-22 13:58:44','钱七','运维部','QUERY','log-db','SELECT COUNT(*) FROM t_operation_log（1 行 · 2.87s）','192.168.8.14','DB'],
 ['10-22 11:26:30','赵六','开发部','QUERY','prod-user-db','SELECT * FROM t_user WHERE email LIKE \'%@qa-test...（1,000 行 · 0.65s）','192.168.3.77','CLIENT'],
 ['10-22 10:05:12','李四','DBA 组','LOGIN','—','企微扫码登录 · Win11 · InfoCenter v1.0.0','192.168.3.10','SERVER'],
 ['10-22 09:41:55','张三','开发部','LOGIN','—','企微扫码登录 · Win11 · InfoCenter v1.0.0','192.168.3.21','SERVER'],
 ['10-21 21:30:07','系统','—','EXEC','prod-user-db','执行工单 T202610210006 · 成功 · 0.86s','10.20.1.5','SERVER'],
 ['10-21 15:41:33','李四','DBA 组','APPROVE','prod-user-db','审批通过 T202610210006','192.168.3.10','SERVER'],
 ['10-21 15:20:01','张三','开发部','SUBMIT','prod-user-db','提交工单 T202610210006（用户表新增企微字段）','192.168.3.21','SERVER'],
 ['10-21 14:22:10','赵六','开发部','QUERY','prod-order-db','SELECT * FROM t_order WHERE status=\'PENDING_PAY\' ...（1,000 行 · 0.44s）','192.168.3.77','DB'],
 ['10-21 09:40:18','王五','平台组','REJECT','log-db','审批驳回 T202610210008（TRUNCATE 高危）','192.168.1.6','SERVER'],
 ['10-21 09:12:44','赵六','开发部','SUBMIT','log-db','提交工单 T202610210008（清理过期操作日志）','192.168.3.77','SERVER'],
 ['10-20 14:21:36','系统','—','EXEC','prod-order-db','执行工单 T202610180023 · 失败 · Duplicate key name','10.20.1.5','SERVER'],
 ['10-20 11:02:19','李四','DBA 组','APPROVE','prod-order-db','审批通过 T202610200012','192.168.3.10','SERVER'],
 ['10-20 09:30:55','赵六','开发部','SUBMIT','prod-user-db','提交工单 T202610200011（删除测试账号数据）','192.168.3.77','SERVER'],
];

/* 双源对账：客户端上报条数 vs DB 侧采集条数（DB 侧多于客户端侧 = 存在绕过或丢报） */
/* 双源对账：客户端上报 vs DB 侧采集（差异判定与容差阈值见 audit.js RECON_TOL） */
const RECONCILE=[
 {ds:'prod-order-db',client:1284,db:1297,diff:13},
 {ds:'prod-user-db',client:642,db:643,diff:1},
 {ds:'log-db',client:0,db:0,diff:0},
];

/* 审计操作（前端写入演示用） */
function pushAudit(user,dept,action,ds,detail,src,ts){
  auditLogs.unshift([ts||nowStamp(),user,dept,action,ds,detail,'192.168.3.21',src||'CLIENT']);
  if(auditLogs.length>120)auditLogs.pop();
}

/* 数据源分级（L1 核心生产库 / L2 业务库 / L3 开发测试库）
   L3 = 开发测试库：写操作允许客户端直连执行（不过工单、不经服务端），仅记录操作日志 */
const DS_TIER={
  'prod-order-db':{tier:'L1',name:'核心生产库'},
  'prod-user-db':{tier:'L1',name:'核心生产库'},
  'log-db':{tier:'L3',name:'日志库'},
  'dev-order-db':{tier:'L3',name:'开发测试库'},
};

/* ---------- 多审核人（一个库可配置多个可选审核人，提交人提单时选择） ---------- */
/* 审核人池（管理员在「审核人配置」中按数据源勾选纳入） */
const AUDITOR_POOL=[
  {name:'李四',dept:'DBA 组',title:'DBA'},
  {name:'王五',dept:'平台组',title:'平台管理员'},
  {name:'周八',dept:'DBA 组',title:'资深 DBA'},
];
/* 每个数据源的可选审核人（≥1 人；多于 1 人时提单可多选 = 会签，须全部通过） */
let DS_AUDITORS={
  'prod-order-db':['李四','王五'],
  'prod-user-db':['李四','周八'],
  'log-db':['王五'],
  'dev-order-db':['周八'],
};
/* 当前数据源是否允许直连写（L3 分级 + 可查询授权） */
function dsDirectWrite(ds){const t=DS_TIER[ds];return !!t&&t.tier==='L3'}

/* 本地查询历史（SQLite 模拟） */
let queryHist=[
 ['10-22 14:31','prod-order-db','SELECT order_no, amount, status FROM t_order WHERE ...','成功'],
 ['10-22 11:26','prod-user-db','SELECT * FROM t_user WHERE email LIKE ...','成功'],
 ['10-22 10:58','prod-order-db','EXPLAIN SELECT * FROM t_order WHERE status=...','成功'],
 ['10-22 10:12','prod-order-db','SHOW INDEX FROM t_order','成功'],
 ['10-21 17:44','log-db','SELECT COUNT(*) FROM t_operation_log','成功'],
];

/* ---------- 权限模型演示数据（FR-6.6 角色权限 / FR-6.7 数据源授权） ---------- */
/* 功能权限点 */
const PERMS=[
  ['wb','SQL 工作台（直连查询）'],
  ['export','结果导出（CSV / Excel）'],
  ['submit','提交变更工单'],
  ['approve','审批工单（通过 / 驳回）'],
  ['audit','审计日志查询'],
  ['usermgr','用户与角色管理'],
  ['role','角色权限配置'],
  ['grant','用户数据源授权'],
  ['ds','数据源管理'],
  ['auditor','审核人配置'],
  ['cfg','系统参数'],
];
/* 系统角色的核心权限锁定（不可取消） */
const PERM_LOCKED={
  USER:['wb','submit'],
  AUDITOR:['approve','audit'],
  ADMIN:['usermgr','role','grant','ds','auditor','cfg'],
};
/* 角色（内置系统角色 + 自定义角色） */
let ROLES=[
  {code:'USER',name:'普通用户',sys:true,perms:['wb','export','submit']},
  {code:'AUDITOR',name:'审核人',sys:true,perms:['wb','export','submit','approve','audit']},
  {code:'ADMIN',name:'管理员',sys:true,perms:PERMS.map(p=>p[0])},
  {code:'DEV_SENIOR',name:'高级开发（自定义）',sys:false,perms:['wb','export','submit','audit']},
];
/* 用户 × 数据源授权：q=可查询（直连+下发凭证） t=可提单（变更工单）；缺失视为未授权 */
let USER_DS_GRANTS={
  zhangsan:{'prod-order-db':{q:1,t:1},'prod-user-db':{q:1,t:0},'dev-order-db':{q:1,t:1}},
  lisi:{'prod-order-db':{q:1,t:1},'prod-user-db':{q:1,t:1},'log-db':{q:1,t:1},'dev-order-db':{q:1,t:1}},
  wangwu:{'prod-order-db':{q:1,t:1},'prod-user-db':{q:1,t:1},'log-db':{q:1,t:1},'dev-order-db':{q:1,t:1}},
  zhaoliu:{'prod-user-db':{q:1,t:1}},
  qianqi:{'log-db':{q:1,t:0}},
  sunjiu:{},
};

/* 工作台演示 SQL 样例 */
const DEMOS={
  select:"-- 查询近 7 天待支付订单（只读语句：客户端直连执行）\nSELECT o.order_no, o.amount, o.status, u.nickname, o.created_at\nFROM t_order o\nJOIN t_user u ON u.id = o.user_id\nWHERE o.status = 'PENDING_PAY'\n  AND o.created_at >= DATE_SUB(NOW(), INTERVAL 7 DAY)\nORDER BY o.created_at DESC\nLIMIT 100;",
  update:"-- 变更语句演示：修正超时未支付订单（将触发客户端拦截）\nUPDATE t_order SET status = 'CANCELED', updated_at = NOW()\nWHERE status = 'PENDING_PAY' AND created_at < DATE_SUB(NOW(), INTERVAL 2 DAY);",
  danger:"-- 高危演示：无 WHERE 全表删除（触发 R1 高危规则）\nDELETE FROM t_operation_log;",
  pseudo:"-- ⚠ 伪 WHERE 演示：1=1 恒真，语义上等价于全表更新\n-- 平台按 AST 判定「恒真谓词」，可写集合 = 全表，等级 L1\nUPDATE t_order SET status = 'CANCELED', updated_at = NOW()\nWHERE 1=1;",
  single:"-- L3 演示：唯一键等值，可写集合 ≤ 1 行\n-- 若命中授权 G2026102001（order_no 模板），可免人工审批\nUPDATE t_order SET status = 'CANCELED', updated_at = NOW()\nWHERE order_no = 'SO202610220091';",
  devwrite:"-- L3 直连演示：目标库为 dev-order-db（L3 开发测试库）\n-- 写操作允许客户端直连执行：不过工单、不经服务端，仅记录操作日志\nUPDATE t_order SET status = 'CANCELED', updated_at = NOW()\nWHERE order_no = 'DEV202610280031';",
};

/* 当前数据源（全局，供工作台 / 导出管控使用） */
let curDs='prod-order-db';
