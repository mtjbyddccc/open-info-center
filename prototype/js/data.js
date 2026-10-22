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
  R1:'UPDATE / DELETE 无 WHERE（全表变更）',
  R2:'DROP TABLE / DROP DATABASE / TRUNCATE',
  R3:'预估影响行数超过阈值（默认 1 万行）',
  R4:'单工单语句数量超过阈值（默认 10 条）',
  R5:'ALTER 删列 / 改列类型等破坏性 DDL',
};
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
};

/* 工单（覆盖状态机全部状态） */
let tickets=[
 {no:'T202610220001',title:'订单超时状态批量修正',ds:'prod-order-db',submitter:'张三',risk:'MID',status:'PENDING',createdAt:'10-22 14:32',auditor:'李四',
  reason:'近两日网关抖动导致 1200+ 笔订单支付回调丢失，需将超时未支付订单统一置为已取消并释放库存。',expect:'审核通过后立即执行',risks:['R3'],
  sqls:[{type:'UPDATE',est:'~1,240',text:"UPDATE t_order SET status = 'CANCELED', updated_at = NOW()\nWHERE status = 'PENDING_PAY'\n  AND created_at < DATE_SUB(NOW(), INTERVAL 2 DAY);"}],
  flow:[{t:'10-22 14:32',u:'张三',a:'提交工单',cls:'',note:'服务端预检通过 · 风险等级：中（R3 预估影响 ~1,240 行）'}]},
 {no:'T202610170015',title:'回填历史用户昵称',ds:'prod-user-db',submitter:'钱七',risk:'HIGH',status:'PENDING',createdAt:'10-17 11:05',auditor:'李四',
  reason:'运营活动统计需要历史用户昵称，全量回填。',expect:'审核通过后立即执行',risks:['R1','R3'],
  sqls:[{type:'UPDATE',est:'全表 ~352,000',text:"UPDATE t_user SET nickname = CONCAT('用户', id);"}],
  flow:[{t:'10-17 11:05',u:'钱七',a:'提交工单',cls:'',note:'触发高危规则 R1（无 WHERE 全表变更）+ R3（影响行数超阈值）'}]},
 {no:'T202610150031',title:'删除冗余字段 mobile_backup',ds:'prod-user-db',submitter:'赵六',risk:'MID',status:'PENDING',createdAt:'10-15 16:48',auditor:'李四',
  reason:'双写迁移已满一个月，旧字段确认无引用，删除以节省存储。',expect:'今日 22:00 低峰执行',risks:['R5'],
  sqls:[{type:'ALTER',est:'DDL',text:"ALTER TABLE t_user DROP COLUMN mobile_backup;"}],
  flow:[{t:'10-15 16:48',u:'赵六',a:'提交工单',cls:'',note:'触发规则 R5（破坏性 DDL：删列）'}]},
 {no:'T202610200012',title:'修复库存负数问题',ds:'prod-order-db',submitter:'张三',risk:'LOW',status:'EXECUTING',createdAt:'10-20 10:11',auditor:'李四',
  reason:'并发扣减导致 8 个 SKU 库存为负，修正为 0 并补齐流水。',expect:'审核通过后立即执行',risks:[],
  sqls:[{type:'UPDATE',est:'~8',exec:{status:'RUN',rows:null},text:"UPDATE t_stock SET qty = 0 WHERE qty < 0;"},
        {type:'INSERT',est:'~8',exec:{status:'WAIT',rows:null},text:"INSERT INTO t_stock_log(sku_id, delta, reason)\nSELECT sku_id, -qty, '修正负库存' FROM t_stock WHERE qty < 0;"}],
  flow:[{t:'10-20 10:11',u:'张三',a:'提交工单',cls:'',note:'预检通过 · 低风险'},
        {t:'10-20 11:02',u:'李四',a:'审批通过',cls:'t-green',note:'影响面小，同意。执行前请截图确认。'},
        {t:'10-20 11:02',u:'系统',a:'进入执行队列（prod-order-db 串行）',cls:'t-gray'}]},
 {no:'T202610200011',title:'删除测试账号数据',ds:'prod-user-db',submitter:'赵六',risk:'MID',status:'APPROVED',createdAt:'10-20 09:30',auditor:'李四',
  reason:'压测产生的测试账号需要清理。',expect:'今日 22:00 低峰执行',risks:['R3'],
  sqls:[{type:'DELETE',est:'~12,000',text:"DELETE FROM t_user WHERE email LIKE '%@qa-test.internal';"}],
  flow:[{t:'10-20 09:30',u:'赵六',a:'提交工单',cls:'',note:'R3：预估影响 12,000 行'},
        {t:'10-20 10:45',u:'李四',a:'审批通过',cls:'t-green',note:'低峰执行，注意观察主从延迟。'}]},
 {no:'T202610210006',title:'用户表新增企微字段',ds:'prod-user-db',submitter:'张三',risk:'LOW',status:'SUCCESS',createdAt:'10-21 15:20',auditor:'李四',
  reason:'对接企微登录，需要落库企微 userid。',expect:'审核通过后立即执行',risks:[],
  sqls:[{type:'ALTER',est:'DDL',exec:{status:'SUCCESS',rows:null,dur:'0.86s'},text:"ALTER TABLE t_user ADD COLUMN wecom_userid VARCHAR(64) DEFAULT NULL, ADD UNIQUE KEY uk_wecom (wecom_userid);"}],
  flow:[{t:'10-21 15:20',u:'张三',a:'提交工单',cls:'',note:'预检通过 · 低风险'},
        {t:'10-21 15:41',u:'李四',a:'审批通过',cls:'t-green',note:'同意。'},
        {t:'10-21 15:41',u:'系统',a:'执行成功',cls:'t-green',note:'耗时 0.86s · 已通知提交人与审核人（企微）'}]},
 {no:'T202610180023',title:'订单表加状态索引',ds:'prod-order-db',submitter:'钱七',risk:'LOW',status:'FAILED',createdAt:'10-18 14:02',auditor:'李四',
  reason:'客服后台按状态筛选慢查询，需要补索引。',expect:'审核通过后立即执行',risks:[],
  sqls:[{type:'ALTER',est:'DDL',exec:{status:'FAILED',rows:null,err:"Duplicate key name 'idx_status'"},text:"ALTER TABLE t_order ADD INDEX idx_status (status);"}],
  flow:[{t:'10-18 14:02',u:'钱七',a:'提交工单',cls:'',note:'预检通过 · 低风险'},
        {t:'10-18 14:20',u:'李四',a:'审批通过',cls:'t-green',note:'同意。'},
        {t:'10-18 14:21',u:'系统',a:'执行失败',cls:'t-red',note:'Duplicate key name · 已记录断点，支持修正后重新提审'}]},
 {no:'T202610210008',title:'清理过期操作日志',ds:'log-db',submitter:'赵六',risk:'HIGH',status:'REJECTED',createdAt:'10-21 09:12',auditor:'王五',
  reason:'日志表过大影响查询。',expect:'审核通过后立即执行',risks:['R2'],
  sqls:[{type:'TRUNCATE',est:'全表',text:"TRUNCATE TABLE t_operation_log;"}],
  flow:[{t:'10-21 09:12',u:'赵六',a:'提交工单',cls:'',note:'触发高危规则 R2（TRUNCATE）'},
        {t:'10-21 09:40',u:'王五',a:'审批驳回',cls:'t-red',note:'日志表有归档策略，禁止 TRUNCATE。请改用按时间分批 DELETE 并走归档流程。'}]},
 {no:'T202610160009',title:'新增活动配置表',ds:'prod-order-db',submitter:'张三',risk:'LOW',status:'CANCELED',createdAt:'10-16 11:00',auditor:'李四',
  reason:'双十一活动配置。',expect:'审核通过后立即执行',risks:[],
  sqls:[{type:'CREATE',est:'DDL',text:"CREATE TABLE t_activity_cfg (\n  id BIGINT PRIMARY KEY AUTO_INCREMENT,\n  name VARCHAR(64) NOT NULL,\n  start_time DATETIME, end_time DATETIME\n);"}],
  flow:[{t:'10-16 11:00',u:'张三',a:'提交工单',cls:'',note:'预检通过 · 低风险'},
        {t:'10-16 11:18',u:'张三',a:'取消工单',cls:'t-gray',note:'方案调整，使用现有配置表扩展字段。'}]},
];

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

/* 审计日志 */
let auditLogs=[
 ['10-22 14:32:11','张三','开发部','SUBMIT','prod-order-db','提交工单 T202610220001（订单超时状态批量修正）','192.168.3.21'],
 ['10-22 14:31:02','张三','开发部','QUERY','prod-order-db','SELECT order_no,amount,status FROM t_order WHERE ...（18 行 · 0.21s）','192.168.3.21'],
 ['10-22 13:58:44','钱七','运维部','QUERY','log-db','SELECT COUNT(*) FROM t_operation_log（1 行 · 2.87s）','192.168.8.14'],
 ['10-22 11:26:30','赵六','开发部','QUERY','prod-user-db','SELECT * FROM t_user WHERE email LIKE \'%@qa-test...（1,000 行 · 0.65s）','192.168.3.77'],
 ['10-22 10:05:12','李四','DBA 组','LOGIN','—','企微扫码登录 · Win11 · InfoCenter v0.2.0','192.168.3.10'],
 ['10-22 09:41:55','张三','开发部','LOGIN','—','企微扫码登录 · Win11 · InfoCenter v0.2.0','192.168.3.21'],
 ['10-21 21:30:07','系统','—','EXEC','prod-user-db','执行工单 T202610210006 · 成功 · 0.86s','10.20.1.5'],
 ['10-21 15:41:33','李四','DBA 组','APPROVE','prod-user-db','审批通过 T202610210006','192.168.3.10'],
 ['10-21 15:20:01','张三','开发部','SUBMIT','prod-user-db','提交工单 T202610210006（用户表新增企微字段）','192.168.3.21'],
 ['10-21 14:22:10','赵六','开发部','QUERY','prod-order-db','SELECT * FROM t_order WHERE status=\'PENDING_PAY\' ...（1,000 行 · 0.44s）','192.168.3.77'],
 ['10-21 09:40:18','王五','平台组','REJECT','log-db','审批驳回 T202610210008（TRUNCATE 高危）','192.168.1.6'],
 ['10-21 09:12:44','赵六','开发部','SUBMIT','log-db','提交工单 T202610210008（清理过期操作日志）','192.168.3.77'],
 ['10-20 14:21:36','系统','—','EXEC','prod-order-db','执行工单 T202610180023 · 失败 · Duplicate key name','10.20.1.5'],
 ['10-20 11:02:19','李四','DBA 组','APPROVE','prod-order-db','审批通过 T202610200012','192.168.3.10'],
 ['10-20 09:30:55','赵六','开发部','SUBMIT','prod-user-db','提交工单 T202610200011（删除测试账号数据）','192.168.3.77'],
];

/* 本地查询历史（SQLite 模拟） */
let queryHist=[
 ['10-22 14:31','prod-order-db','SELECT order_no, amount, status FROM t_order WHERE ...','成功'],
 ['10-22 11:26','prod-user-db','SELECT * FROM t_user WHERE email LIKE ...','成功'],
 ['10-22 10:58','prod-order-db','EXPLAIN SELECT * FROM t_order WHERE status=...','成功'],
 ['10-22 10:12','prod-order-db','SHOW INDEX FROM t_order','成功'],
 ['10-21 17:44','log-db','SELECT COUNT(*) FROM t_operation_log','成功'],
];

/* 工作台演示 SQL 样例 */
const DEMOS={
  select:"-- 查询近 7 天待支付订单（只读语句：客户端直连执行）\nSELECT o.order_no, o.amount, o.status, u.nickname, o.created_at\nFROM t_order o\nJOIN t_user u ON u.id = o.user_id\nWHERE o.status = 'PENDING_PAY'\n  AND o.created_at >= DATE_SUB(NOW(), INTERVAL 7 DAY)\nORDER BY o.created_at DESC\nLIMIT 100;",
  update:"-- 变更语句演示：修正超时未支付订单（将触发客户端拦截）\nUPDATE t_order SET status = 'CANCELED', updated_at = NOW()\nWHERE status = 'PENDING_PAY' AND created_at < DATE_SUB(NOW(), INTERVAL 2 DAY);",
  danger:"-- 高危演示：无 WHERE 全表删除（触发 R1 高危规则）\nDELETE FROM t_operation_log;",
};
