/* ============================================================
   grant.js · 权限与授权体系（V1.0 新增）
   · AST 可写集合判定（恒真谓词识别 / 影响行数预估 / 等级评定）
   · 授权匹配（命中免审）
   · 页面：我的权限 / 申请授权 / 授权审批 / 授权详情
   依赖：data.js utils.js editor.js
============================================================ */

/* ============================================================
   0. 字典
============================================================ */
const LEVEL={
  L1:{t:'L1 表级',c:'red',desc:'可写集合 = 全表，或不可逆结构变更'},
  L2:{t:'L2 行集级',c:'amber',desc:'可写集合 = 谓词限定的行集合'},
  L3:{t:'L3 单行级',c:'green',desc:'可写集合 ≤ 1 行（唯一键等值）'},
  RO:{t:'只读',c:'blue',desc:'SELECT 查询，无可写集合'},
};
const LEVEL_RANK={RO:0,L3:1,L2:2,L1:3};
const LEVEL_HELP={
  L1:'全表可写 —— 等价于把整张表的写权限交出去，必须二级审批 + 强制备份',
  L2:'行集可写 —— 受谓词/视图/RLS 限制，可自动审批，命中即执行',
  L3:'单行可写 —— 唯一键等值，最小可写集合，可免审命中',
};
/* 可写集合的实现方式 */
const SCOPE={
  VIEW:{t:'视图代理',c:'blue',desc:'MySQL 可更新视图 + WITH CHECK OPTION，数据库层强制行范围'},
  RLS:{t:'PG RLS',c:'purple',desc:'PostgreSQL 行级安全策略 + FORCE ROW LEVEL SECURITY'},
  TEMPLATE:{t:'语句模板',c:'green',desc:'参数化语句模板，命中模板即视为该语句被授权'},
  TABLE:{t:'整表',c:'red',desc:'无行范围限制，可写集合 = 全表'},
};
/* 授权申请单状态 */
const GST={
  PENDING:{t:'待审批',c:'amber'},APPROVED:{t:'已生效',c:'green'},
  REJECTED:{t:'已驳回',c:'red'},EXPIRED:{t:'已过期',c:'gray'},
  REVOKED:{t:'已撤销',c:'gray'},SUSPENDED:{t:'已暂停',c:'gray'},
};

/* 演示配置：等级阈值（管理员可配，需求默认 L3=1 行、L2=10000 行） */
const GRANT_CFG={l3MaxRows:1,l2MaxRows:10000,exportRowThreshold:10000,exportReviewRows:10000};

/* ============================================================
   1. 表元数据（用于影响行数预估，演示用）
============================================================ */
const TBL_META={
  t_order:        {rows:3560000,  uniq:['order_no'],      idx:['status','created_at','user_id','dept_id']},
  t_order_item:   {rows:8920000,  uniq:[],               idx:['order_id','sku_id','created_at']},
  t_payment:      {rows:3540000,  uniq:['pay_no'],       idx:['status','created_at','dept_id']},
  t_activity_cfg: {rows:128,      uniq:['name'],         idx:[]},
  t_stock:        {rows:21000,    uniq:['sku_id'],       idx:[]},
  t_user:         {rows:352000,   uniq:['mobile'],       idx:['dept_id','email','created_at']},
  t_user_login_log:{rows:12040000,uniq:[],               idx:['user_id','created_at']},
  t_operation_log:{rows:89300000, uniq:[],               idx:['created_at','user_id']},
};

/* ============================================================
   2. 谓词解析：顶层拆分 / 恒真识别 / 范围判定
============================================================ */

/* 顶层拆分（忽略括号内、字符串内）——演示级 AST 近似 */
function splitTop(s,op){
  const parts=[];let depth=0,cur='',q=null;
  const opRe=new RegExp('^\\s*'+op+'\\s+','i');
  for(let i=0;i<s.length;i++){
    const c=s[i];
    if(q){cur+=c;if(c===q&&s[i-1]!=='\\')q=null;continue}
    if(c==="'"||c==='"'||c==='`'){q=c;cur+=c;continue}
    if(c==='('){depth++;cur+=c;continue}
    if(c===')'){depth--;cur+=c;continue}
    /* 顶层 + 前一个字符是空白（避免把 FOR 里的 OR 误判） */
    if(depth===0&&(i===0||/\s/.test(s[i-1]))){
      const m=s.slice(i).match(opRe);
      if(m){parts.push(cur);cur='';i+=m[0].length-1;continue}
    }
    cur+=c;
  }
  parts.push(cur);
  return parts.map(x=>x.trim()).filter(Boolean);
}

/* 恒真谓词：完全恒真 */
const RE_TRUE_EXACT=[
  /^1\s*=\s*1$/,
  /^true$/i,
  /^'([^']*)'\s*=\s*'\1'$/,
  /^"([^"]*)"\s*=\s*"\1"$/,
];
/* 近似恒真谓词：语义上高度可能覆盖全表（保守判定） */
const RE_APPROX=[
  /^\w+\s*>\s*-\d+$/,
  /^\w+\s*>=\s*0$/,
  /^\w+\s+is\s+not\s+null$/i,
  /^\w+\s+is\s+true$/i,
];
function truthOf(branch){
  const t=branch.trim().replace(/^\(|\)$/g,'').trim();
  if(RE_TRUE_EXACT.some(r=>r.test(t)))return 'true';
  if(RE_APPROX.some(r=>r.test(t)))return 'approx';
  return 'normal';
}

/* 范围判定：返回可写集合语义 */
function judgeScope(where){
  if(!where||!where.trim())return{kind:'none',label:'无 WHERE 条件'};
  const orParts=splitTop(where,'OR');
  if(orParts.length>1){
    for(const p of orParts){
      const k=truthOf(p);
      if(k==='true')return{kind:'true',label:'恒真析取（OR 存在恒真分支）'};
      if(k==='approx')return{kind:'approx',label:'近似恒真析取'};
    }
    return{kind:'or',label:`OR 组合（${orParts.length} 个分支）`,parts:orParts};
  }
  const andParts=splitTop(where,'AND');
  const kinds=andParts.map(truthOf);
  if(kinds.length&&kinds.every(k=>k==='true'))return{kind:'true',label:'恒真合取'};
  if(kinds.some(k=>k==='true'||k==='approx'))return{kind:'approx',label:'含恒真 / 近似恒真分支'};
  return{kind:'normal',label:'普通谓词',parts:andParts};
}

/* 影响行数预估（演示：唯一键 → 行数；索引列 → 小量；否则全表）
   注意：绑定参数（:param）同样视为"单值等值"——服务端执行前才知道实参，
   但唯一键等值的可写集合上界仍是 1 行 */
function estRows(table,where,scope){
  const m=TBL_META[table]||{rows:100000,uniq:[],idx:[]};
  if(scope&&(scope.kind==='none'||scope.kind==='true'||scope.kind==='approx'))return m.rows;
  if(!where)return m.rows;
  const w=where.toLowerCase();
  for(const u of m.uniq){
    if(new RegExp('\\b'+u+'\\s*=\\s*[:\'"]?[\\w\\-]+').test(w))return 1;
    const inM=w.match(new RegExp('\\b'+u+'\\s+in\\s*\\(([^)]*)\\)'));
    if(inM)return Math.max(1,inM[1].split(',').filter(x=>x.trim()).length);
  }
  if(scope&&scope.kind==='or'){
    return Math.max(1,m.uniq.length?1:Math.round(m.rows*0.0006)*scope.parts.length);
  }
  for(const ix of m.idx){
    if(new RegExp('\\b'+ix+'\\b').test(w))return Math.max(1,Math.round(m.rows*0.0003));
  }
  return m.rows;
}

/* ============================================================
   3. 单语句评估 → 可写集合 + 授权等级
============================================================ */
function assessOne(s){
  const t=s.type;
  const r={type:t,sql:s.sql,table:'',where:'',scope:null,level:'RO',blast:'—',est:null,hits:[],readonly:s.readonly};

  const tm=s.sql.match(/\b(?:FROM|INTO|UPDATE|TABLE)\s+([`"\w.]+)/i);
  if(tm)r.table=tm[1].split('.').pop().replace(/[`"]/g,'');

  const wm=s.sql.match(/\bWHERE\b([\s\S]*)$/i);
  if(wm)r.where=wm[1].replace(/;[\s\S]*$/,'').trim();

  /* --- 只读 --- */
  if(s.readonly){
    r.blast='—（无写入）';
    return r;
  }

  /* --- 结构变更（DDL）：区分「不可逆」与「可回退」 --- */
  if(['DROP','TRUNCATE','ALTER','CREATE','RENAME'].includes(t)){
    const irreversible = t==='DROP'||t==='TRUNCATE'
      || /DROP\s+COLUMN|MODIFY\s+COLUMN|CHANGE\s+COLUMN|DROP\s+INDEX/i.test(s.sql);
    if(t==='CREATE'){
      r.level='L2';r.blast='新表（0 行存量）';
      r.est=0;
      r.hits.push({code:'—',sev:'ok',text:'新建表 —— 无存量行可写，可写集合 = 新表内容，可直接回退（DROP）'});
      return r;
    }
    if(irreversible){
      r.level='L1';
      r.blast=t==='TRUNCATE'||t==='DROP'?'全表（不可逆）':'表结构（不可逆）';
      r.est=TBL_META[r.table]?TBL_META[r.table].rows:null;
      r.hits.push({code:t==='TRUNCATE'||t==='DROP'?'R2':'R5',sev:'err',text:t==='TRUNCATE'||t==='DROP'
        ?'DROP / TRUNCATE —— 可写集合 = 全表且不可逆，无 WHERE 条件可言'
        :'破坏性 DDL —— 表结构变更无行级回退手段'});
      if(/DROP\s+COLUMN|MODIFY\s+COLUMN|CHANGE\s+COLUMN/i.test(s.sql))
        r.hits.push({code:'R5',sev:'err',text:'破坏性 DDL：删列 / 改列类型'});
      return r;
    }
    /* 可回退的结构变更：ADD COLUMN / ADD INDEX / RENAME */
    r.level='L2';
    r.blast='表结构（可回退）';
    r.est=0;
    r.hits.push({code:'—',sev:'ok',text:'可回退的结构变更 —— 不触及存量行，可写集合 = 0 行存量，可用反向 DDL 回退'});
    if(/ADD\s+COLUMN/i.test(s.sql))r.hits.push({code:'—',sev:'ok',text:'新增列 —— 对存量行无影响，NOT NULL 且无默认值时需先回填'});
    if(/ADD\s+(UNIQUE\s+)?(KEY|INDEX)/i.test(s.sql))r.hits.push({code:'—',sev:'ok',text:'新增索引 —— 大表上会持锁，需评估执行窗口'});
    return r;
  }

  /* --- INSERT --- */
  if(t==='INSERT'){
    r.level='L2';
    r.blast='0 行存量 + N 行新增';
    r.est=null;
    r.hits.push({code:'—',sev:'warn',text:'新增写入不触及存量行，可写集合 = 新增行，反向操作为 DELETE'});
    return r;
  }

  /* --- UPDATE / DELETE --- */
  const sc=judgeScope(r.where);
  r.scope=sc;

  if(sc.kind==='none'){
    r.level='L1';r.blast='全表';
    r.est=TBL_META[r.table]?TBL_META[r.table].rows:null;
    r.hits.push({code:'R1',sev:'err',text:'无 WHERE 条件 → 可写集合 = 全表，等价于把该表写权限整体交出'});
  }else if(sc.kind==='true'){
    r.level='L1';r.blast='全表';
    r.est=TBL_META[r.table]?TBL_META[r.table].rows:null;
    r.hits.push({code:'R1',sev:'err',text:`恒真谓词（${sc.label}）→ 语义上等价于无 WHERE，判定为全表`});
  }else if(sc.kind==='approx'){
    r.level='L1';r.blast='全表';
    r.est=TBL_META[r.table]?TBL_META[r.table].rows:null;
    r.hits.push({code:'R1',sev:'err',text:`近似恒真谓词（${sc.label}）→ 保守判定为全表`});
  }else{
    const n=estRows(r.table,r.where,sc);
    r.est=n;
    if(n<=GRANT_CFG.l3MaxRows){
      r.level='L3';r.blast='≤ 1 行';
      r.hits.push({code:'—',sev:'ok',text:`唯一键等值 → 可写集合 ≤ ${GRANT_CFG.l3MaxRows} 行`});
    }else if(n<=GRANT_CFG.l2MaxRows){
      r.level='L2';r.blast=`~ ${n.toLocaleString()} 行`;
      r.hits.push({code:'R3',sev:'ok',text:`预估影响 ${n.toLocaleString()} 行，未超 L2 阈值 ${GRANT_CFG.l2MaxRows.toLocaleString()}`});
    }else{
      r.level='L1';r.blast=`~ ${n.toLocaleString()} 行（超阈值）`;
      r.hits.push({code:'R3',sev:'err',text:`预估影响 ${n.toLocaleString()} 行，超出 L2 阈值 ${GRANT_CFG.l2MaxRows.toLocaleString()}，需降级为 L1`});
    }
  }
  return r;
}

/* 多语句汇总评估 */
function assess(sql){
  const st=classify(sql);
  const items=st.map(assessOne);
  let level='RO',est=null,table='';
  items.forEach(a=>{
    if(LEVEL_RANK[a.level]>LEVEL_RANK[level])level=a.level;
    if(a.est!=null&&(est==null||a.est>est))est=a.est;
    if(!table&&a.table)table=a.table;
  });
  const hits=[];items.forEach(a=>a.hits.forEach(h=>hits.push(h)));
  const main=items.find(a=>!a.readonly&&a.scope)||items[0]||{scope:null};
  return{
    stmts:items,level,est,table,hits,
    writeCount:items.filter(a=>!a.readonly).length,
    scope:main.scope,
    blast:level==='RO'?'—（无写入）':items.filter(a=>!a.readonly).map(a=>a.blast).join(' + '),
  };
}

/* ============================================================
   4. 授权数据
============================================================ */
let GRANTS=[
 {id:'G20261026001',subject:'张三',dept:'开发部',ds:'prod-order-db',op:'UPDATE',table:'t_stock',
  scopeKind:'VIEW',scopeName:'v_t_stock_sku_8801',
  scopeDesc:'sku_id = 8801 的行（视图代理，WITH CHECK OPTION 强制）',
  scopeCol:'sku_id',scopeVal:'8801',
  tmpl:'',maxRows:1,level:'L3',from:'2026-10-26',to:'2026-11-02',autoApprove:true,status:'APPROVED',
  used:0,lastUsed:'—',grantedBy:'系统自动审批',approvedAt:'10-26 09:13',
  reason:'库存服务每日需要修正指定 SKU 的库存水位，避免每次走工单审批'},

 {id:'G2026102001',subject:'张三',dept:'开发部',ds:'prod-order-db',op:'UPDATE',table:'t_order',
  scopeKind:'TEMPLATE',scopeName:'order_no = :order_no',
  scopeDesc:'WHERE order_no = :order_no（业务单号唯一键等值）· 仅可写 status / updated_at',
  tmpl:"UPDATE t_order SET status = :status, updated_at = :updated_at WHERE order_no = :order_no",
  maxRows:1,level:'L3',from:'2026-10-20',to:'2026-11-20',autoApprove:true,status:'APPROVED',
  used:37,lastUsed:'10-22 14:05',grantedBy:'李四',approvedAt:'10-20 09:10',
  reason:'客服后台订单状态修正频次高，按单号授权，避免每次走工单审批'},

 {id:'G2026101802',subject:'张三',dept:'开发部',ds:'prod-order-db',op:'UPDATE',table:'t_order',
  scopeKind:'VIEW',scopeName:'v_t_order_dept7',
  scopeDesc:'dept_id = 7 的行（视图代理，WITH CHECK OPTION 强制）',
  scopeCol:'dept_id',scopeVal:'7',
  tmpl:'',maxRows:1000,level:'L2',from:'2026-10-18',to:'2026-11-18',autoApprove:true,status:'APPROVED',
  used:12,lastUsed:'10-21 16:20',grantedBy:'李四',approvedAt:'10-18 10:02',
  reason:'负责华东区（dept_id=7）订单数据修复，需要批量改单行状态'},

 {id:'G2026102303',subject:'钱七',dept:'运维部',ds:'prod-order-db',op:'DELETE',table:'t_order_item',
  scopeKind:'RLS',scopeName:'rls:dept=7',
  scopeDesc:'dept_id = 7 的行（PG RLS 行级安全策略，数据库层强制）',
  scopeCol:'dept_id',scopeVal:'7',
  tmpl:'',maxRows:500,level:'L2',from:'2026-10-23',to:'2026-11-23',autoApprove:true,status:'APPROVED',
  used:4,lastUsed:'10-24 11:02',grantedBy:'李四',approvedAt:'10-23 08:40',
  reason:'灰度环境脏数据清理，仅限本部门数据'},

 {id:'G2026101504',subject:'李四',dept:'DBA 组',ds:'prod-user-db',op:'UPDATE',table:'t_user',
  scopeKind:'TABLE',scopeName:'t_user',
  scopeDesc:'整表（无行范围限制）—— 可写集合 = 全表 352,000 行',
  tmpl:'',maxRows:9999999,level:'L1',from:'2026-10-15',to:'2026-10-16',autoApprove:false,status:'EXPIRED',
  used:3,lastUsed:'10-16 02:10',grantedBy:'王五',approvedAt:'10-15 15:00',
  reason:'历史昵称回填（一次性授权，已到期）'},

 {id:'G2026101205',subject:'赵六',dept:'开发部',ds:'prod-user-db',op:'UPDATE',table:'t_user',
  scopeKind:'TEMPLATE',scopeName:'id = :id',
  scopeDesc:'WHERE id = :id（主键等值）',
  tmpl:"UPDATE t_user SET nickname = :nickname WHERE id = :id",
  maxRows:1,level:'L3',from:'2026-10-12',to:'2026-11-12',autoApprove:true,status:'APPROVED',
  used:9,lastUsed:'10-21 09:31',grantedBy:'李四',approvedAt:'10-12 10:30',
  reason:'用户资料修正（按主键）'},

 {id:'G2026101006',subject:'钱七',dept:'运维部',ds:'prod-order-db',op:'UPDATE',table:'t_order',
  scopeKind:'TABLE',scopeName:'t_order',
  scopeDesc:'整表 —— 可写集合 = 全表 3,560,000 行',
  tmpl:'',maxRows:9999999,level:'L1',from:'2026-10-10',to:'2026-10-11',autoApprove:false,status:'REVOKED',
  used:1,lastUsed:'10-10 22:14',grantedBy:'王五',approvedAt:'10-10 20:00',
  reason:'大促前数据订正（事后审计发现范围过大，已撤销）'},
];

/* 授权申请单
   申请单自身的审批分级：L3 范围明确到单行/单键 → 系统自动通过；
   L2 行集级 → 一级人工审批；L1 全表/不可逆 → 二级人工审批 */
let GRANT_REQUESTS=[
 {id:'GR20261026005',subject:'赵六',dept:'开发部',ds:'prod-order-db',op:'UPDATE',table:'t_order',
  scopeKind:'VIEW',scopeName:'v_t_order_dept3',
  scopeDesc:'dept_id = 3 的行（视图代理，WITH CHECK OPTION 强制）',
  scopeCol:'dept_id',scopeVal:'3',tmpl:'',
  sql:"UPDATE t_order SET status = :status, updated_at = NOW() WHERE dept_id = 3;",
  maxRows:1000,level:'L2',from:'2026-10-26',to:'2026-11-26',autoApprove:true,
  reason:'区域运营需要批量修正本部门订单状态，逐单走工单成本太高',
  status:'PENDING',submittedAt:'10-26 14:20',approver:'李四',level2:'—',auto:false,
  flow:[{t:'10-26 14:20',u:'赵六',a:'提交授权申请',cls:'',note:'服务端 AST 解析：可写集合 = ~ 1,000 行（dept_id 等值限定，命中索引）· 预估等级 L2'}]},

 {id:'GR20261026001',subject:'张三',dept:'开发部',ds:'prod-order-db',op:'UPDATE',table:'t_stock',
  scopeKind:'VIEW',scopeName:'v_t_stock_sku_8801',
  scopeDesc:'sku_id = 8801 的行（视图代理）',
  scopeCol:'sku_id',scopeVal:'8801',tmpl:'',
  sql:"UPDATE t_stock SET qty = 880, updated_at = NOW() WHERE sku_id = 8801;",
  maxRows:1,level:'L3',from:'2026-10-26',to:'2026-11-02',autoApprove:true,
  reason:'库存服务每日需要修正指定 SKU 的库存水位，避免每次走工单审批',
  status:'APPROVED',submittedAt:'10-26 09:12',approver:'—',level2:'—',auto:true,
  flow:[{t:'10-26 09:12',u:'张三',a:'提交授权申请',cls:'',note:'服务端 AST 解析：可写集合 = ≤ 1 行 · 预估等级 L3'},
        {t:'10-26 09:13',u:'系统',a:'自动通过并生效',cls:'t-green',note:'L3 单行级：范围明确到唯一键等值，命中 L3 自动审批策略，无需人工审批'}]},

 {id:'GR20261025002',subject:'钱七',dept:'运维部',ds:'prod-user-db',op:'DELETE',table:'t_user',
  scopeKind:'TABLE',scopeName:'t_user',
  scopeDesc:'整表 —— 可写集合 = 全表 352,000 行',
  sql:"DELETE FROM t_user WHERE status = 'TEST';",
  maxRows:50000,level:'L1',from:'2026-10-25',to:'2026-10-26',autoApprove:false,
  reason:'清理压测残留的 TEST 状态账号',
  status:'PENDING',submittedAt:'10-25 16:40',approver:'李四',level2:'待二级审批（安全）',auto:false,
  flow:[{t:'10-25 16:40',u:'钱七',a:'提交授权申请',cls:'',note:'服务端 AST 解析：可写集合 = ~ 352,000 行（status 非等值限定，未命中索引）· 超出 L2 阈值 10,000 行 → 预估等级 L1'}]},

 {id:'GR20261024003',subject:'赵六',dept:'开发部',ds:'prod-order-db',op:'UPDATE',table:'t_order',
  scopeKind:'TEMPLATE',scopeName:'order_no = :order_no',
  scopeDesc:'WHERE order_no = :order_no（唯一键等值）',
  scopeCol:'order_no',scopeVal:'',tmpl:'UPDATE t_order SET remark = :remark WHERE order_no = :order_no',
  sql:"UPDATE t_order SET remark = :remark WHERE order_no = :order_no;",
  maxRows:1,level:'L3',from:'2026-10-24',to:'2026-11-24',autoApprove:true,
  reason:'售后在工单里补录备注，需要按单号改单行',
  status:'APPROVED',submittedAt:'10-24 11:20',approver:'李四',level2:'—',auto:true,
  flow:[{t:'10-24 11:20',u:'赵六',a:'提交授权申请',cls:'',note:'预估等级 L3 · 可写集合 ≤ 1 行'},
        {t:'10-24 11:38',u:'李四',a:'授权通过',cls:'t-green',note:'范围明确，同意。命中该授权的变更免人工审批。'}]},

 {id:'GR20261022004',subject:'李四',dept:'DBA 组',ds:'prod-user-db',op:'UPDATE',table:'t_user',
  scopeKind:'TABLE',scopeName:'t_user',
  scopeDesc:'整表 —— 可写集合 = 全表 352,000 行',
  sql:"UPDATE t_user SET nickname = CONCAT('用户', id);",
  maxRows:9999999,level:'L1',from:'2026-10-22',to:'2026-10-23',autoApprove:false,
  reason:'历史用户昵称回填',
  status:'REJECTED',submittedAt:'10-22 09:40',approver:'王五',level2:'安全合规',auto:false,
  flow:[{t:'10-22 09:40',u:'李四',a:'提交授权申请',cls:'',note:'预估等级 L1 · 可写集合 = 全表'},
        {t:'10-22 10:15',u:'王五',a:'授权驳回',cls:'t-red',note:'全表 UPDATE 权限过大。建议改为按 dept_id 视图代理或按 id 模板授权。'}]},
];

/* ============================================================
   5. 授权匹配（命中免审）
============================================================ */

/* 语句模板匹配：模板约束两件事 —— ① 行范围（WHERE 骨架）② 被写列（SET 列集合）
   刻意不做「整句文本相等」：那样会把授权退化成"只能执行一模一样的 SQL"，
   既不实用，也违背「一次授权、多次合规执行」的设计目标。 */
function tmplMatches(tmpl,sql){
  if(!tmpl)return false;
  const norm=w=>w.replace(/\s+/g,' ').trim().replace(/;$/,'');
  /* ① 行范围 */
  const tw=(tmpl.match(/\bWHERE\b([\s\S]*)$/i)||[])[1];
  const sw=(sql.match(/\bWHERE\b([\s\S]*)$/i)||[])[1];
  if(tw===undefined||sw===undefined){if(tw!==sw)return false}
  else if(!skelMatch(norm(tw),norm(sw)))return false;
  /* ② 被写列必须是模板 SET 列的子集（列级越权在模板授权下不成立） */
  const tset=setCols(tmpl);
  if(tset.length){
    const sset=setCols(sql);
    const extra=sset.filter(c=>tset.indexOf(c)<0);
    if(extra.length)return false;
  }
  return true;
}
/* 骨架匹配：把 :param 视作通配 */
function skelMatch(t,s){
  if(t===s)return true;
  const parts=t.split(/:\w+/).map(p=>p.replace(/[.*+?^${}()|[\]\\]/g,'\\$&'));
  try{return new RegExp('^'+parts.join('[^\\s,()]+')+'$','i').test(s)}
  catch(e){return false}
}
/* 取 SET 子句的列名（忽略括号内与字符串内的逗号） */
function setCols(sql){
  const m=sql.match(/\bSET\b([\s\S]*?)(?:\bWHERE\b|$)/i);
  if(!m)return [];
  const out=[];let cur='',depth=0,q=null;
  for(const c of m[1]){
    if(q){cur+=c;if(c===q)q=null;continue}
    if(c==="'"||c==='"'||c==='`'){q=c;cur+=c;continue}
    if(c==='('){depth++;cur+=c;continue}
    if(c===')'){depth--;cur+=c;continue}
    if(c===','&&depth===0){out.push(cur);cur='';continue}
    cur+=c;
  }
  out.push(cur);
  return out.map(x=>x.trim().split(/\s*=/)[0].trim().replace(/[`"]/g,'')).filter(Boolean);
}

/* 从 WHERE 中提取行范围键（列 + 值），用于视图 / RLS 代理的二次校验 */
function scopeKeyOf(where){
  if(!where)return null;
  const m=where.match(/([`"\w]+)\s*(?:=|==|>=|<=|>|<)\s*([:'"`]?[\w.-]+)/i);
  if(!m)return null;
  return {col:m[1].replace(/[`"]/g,''),val:m[2].replace(/^[:'"`]+/,'')};
}

/* 判断语句是否落在授权的行范围内 */
function withinScope(a,g){
  if(g.scopeKind==='TABLE')return true;
  if(g.scopeKind==='TEMPLATE')return tmplMatches(g.tmpl,a.sql);
  if(g.scopeKind==='VIEW'||g.scopeKind==='RLS'){
    /* 视图代理：客户端看不到基表，只能改视图；演示按表名一致 + 非恒真谓词判定 */
    if(a.table!==g.table)return false;
    if(!a.scope||a.scope.kind==='none'||a.scope.kind==='true'||a.scope.kind==='approx')return false;
    /* 行范围键必须与授权一致：WHERE 必须限定到同一列；
       若 WHERE 用字面量限定且与授权值不同 → 越界，不予命中 */
    if(g.scopeCol){
      const w=a.where||'';
      if(w.toLowerCase().indexOf(String(g.scopeCol).toLowerCase())<0)return false;
      const k=scopeKeyOf(w);
      if(k&&k.col.toLowerCase()===String(g.scopeCol).toLowerCase()&&g.scopeVal!=null&&g.scopeVal!==''){
        if(!/^[:@]/.test(k.val)&&String(k.val)!==String(g.scopeVal))return false;
      }
    }
    return true;
  }
  return false;
}

/* 匹配生效授权 */
function matchGrant(a,user,ds){
  if(!a||a.level==='RO')return null;
  const cands=GRANTS.filter(g=>
    g.status==='APPROVED'&&g.subject===user&&g.ds===ds&&g.op===a.type&&g.table===a.table);
  for(const g of cands){
    if(g.maxRows&&a.est!=null&&a.est>g.maxRows)continue;
    if(!withinScope(a,g))continue;
    if(LEVEL_RANK[a.level]>LEVEL_RANK[g.level])continue;   /* 语句等级超出授权等级 */
    return g;
  }
  return null;
}

/* 匹配过程可视化（返回逐步判定，用于展示"为什么命中/没命中"） */
function matchChain(a,user,ds){
  const steps=[];
  if(!a||a.level==='RO')return steps;
  steps.push({st:'pass',tx:`<b>语句等级评估</b> <span>：${LEVEL[a.level].t} · 可写集合 ${esc(a.blast)}</span>`});
  const cands=GRANTS.filter(g=>g.status==='APPROVED'&&g.subject===user&&g.ds===ds&&g.op===a.type&&g.table===a.table);
  if(!cands.length){
    steps.push({st:'fail',tx:`<b>查找生效授权</b> <span>：${esc(user)} 在 ${esc(ds)} 上无 ${a.type} 授权</span>`});
    return steps;
  }
  for(const g of cands){
    steps.push({st:'pass',tx:`<b>命中候选授权</b> <span>${g.id} · ${g.scopeDesc}</span>`});
    if(g.maxRows&&a.est!=null&&a.est>g.maxRows){
      steps.push({st:'fail',tx:`<b>规模上限校验</b> <span>：预估 ${a.est.toLocaleString()} 行 > 上限 ${g.maxRows.toLocaleString()} 行</span>`});
      continue;
    }
    steps.push({st:'pass',tx:`<b>规模上限校验</b> <span>：预估 ${a.est!=null?a.est.toLocaleString():'—'} 行 ≤ 上限 ${g.maxRows.toLocaleString()} 行</span>`});
    if(!withinScope(a,g)){
      steps.push({st:'fail',tx:`<b>可写集合比对</b> <span>：语句范围不在授权范围内</span>`});
      continue;
    }
    steps.push({st:'pass',tx:`<b>可写集合比对</b> <span>：语句范围 ⊆ 授权范围（${SCOPE[g.scopeKind].t}${g.scopeCol?' · 行范围键 '+esc(g.scopeCol):''}）</span>`});
    if(LEVEL_RANK[a.level]>LEVEL_RANK[g.level]){
      steps.push({st:'fail',tx:`<b>等级比对</b> <span>：语句 ${LEVEL[a.level].t} 超出授权 ${LEVEL[g.level].t}</span>`});
      continue;
    }
    steps.push({st:'pass',tx:`<b>等级比对</b> <span>：语句 ${LEVEL[a.level].t} ≤ 授权 ${LEVEL[g.level].t}</span>`});
    if(g.autoApprove){
      steps.push({st:'pass',tx:`<b>免审放行</b> <span>：该授权标记为命中免审 → 自动审批，服务端直接入执行队列</span>`});
    }else{
      steps.push({st:'warn',tx:`<b>转人工审批</b> <span>：该授权未标记命中免审 → 仍需审核人确认</span>`});
    }
    return steps;
  }
  return steps;
}

/* ============================================================
   6. 公共渲染片段
============================================================ */

/* 可写集合分析框 */
function blastBox(a,title){
  const lv=a.level||'RO';
  return `<div class="blast ${lv}">
    <div class="bh">${title||'可写集合（平台执行时能保证触及的行集合上界）'}</div>
    <div class="bm">
      <span class="g-lv ${lv}">${LEVEL[lv].t}</span>
      <span class="num">${esc(a.blast)}</span>
      <span class="spacer"></span>
      ${a.est!=null?`<span class="sub">EXPLAIN 预估 <b>${a.est.toLocaleString()}</b> 行</span>`:''}
    </div>
    <div class="bw">判定依据：${a.scope?`<b>${esc(a.scope.label)}</b>${a.where?' · WHERE '+esc(a.where.slice(0,90)):''}`:'只读语句，无可写集合'}</div>
  </div>`;
}

/* 命中授权提示条 */
function hitStrip(a,user,ds){
  const g=matchGrant(a,user,ds);
  if(!g){
    return `<div class="hit-strip miss"><span class="ic">○</span><div>该语句<b>未命中任何生效授权</b>，提交后需人工审批。${
      a.level==='L1'?'且因等级为 L1，须走<b>二级审批</b>。':''}</div></div>`;
  }
  return `<div class="hit-strip hit"><span class="ic">✓</span><div><b>命中授权 ${g.id}</b>（${g.scopeDesc}）→ ${
    g.autoApprove?'可<b>免人工审批</b>，服务端直接排队执行':'需审核人确认'}</div></div>`;
}

/* 授权卡片（可写集合描述） */
function scopeCard(g){
  const s=SCOPE[g.scopeKind];
  return `<div class="scope-box">
    <div class="t">可写集合定义 <span class="badge b-${s.c}">${s.t}</span></div>
    <div>${esc(g.scopeDesc)}</div>
    <div style="color:var(--text-3);font-size:11.5px;margin-top:4px">${s.desc}</div>
    ${g.tmpl?`<div style="margin-top:6px">语句模板：<code>${esc(g.tmpl)}</code></div>`:''}
  </div>`;
}

/* 与"直接给表权限"的对比说明 */
function cmpBox(a,g){
  const lv=LEVEL_RANK[a.level]>=2?'L1':'L3';
  return `<div class="cmp">
    <div class="bad"><div class="h">✕ 直接给表权限</div>
      <ul>
        <li>可写集合 = 全表（${(TBL_META[a.table]||{rows:0}).rows.toLocaleString()} 行）</li>
        <li>客户端改包即可越权执行任意 UPDATE</li>
        <li>无法区分"改一行"和"改一亿行"</li>
        <li>权限一旦给出无法精确收回</li>
      </ul></div>
    <div class="good"><div class="h">✓ 本次授权</div>
      <ul>
        <li>可写集合 = ${esc(a.blast)}</li>
        <li>${g?esc(g.scopeDesc):'由平台 AST 解析 + DB 层强制'}</li>
        <li>超出范围自动降级为人工审批</li>
        <li>到期自动失效，可随时撤销</li>
      </ul></div>
  </div>`;
}

/* ============================================================
   7. 页面：我的权限
============================================================ */
function renderMyGrants(){
  const mine=GRANTS.filter(g=>g.subject===curUser.name);
  const active=mine.filter(g=>g.status==='APPROVED');
  const hits=active.reduce((s,g)=>s+g.used,0);
  const soon=active.filter(g=>g.to<'2026-11-05').length;
  const scopeTotal=active.reduce((s,g)=>s+(g.maxRows>1000000?0:g.maxRows),0);

  $('mgStats').innerHTML=`
    <div class="stat-card c-blue"><div class="v">${active.length}</div><div class="k">生效授权</div></div>
    <div class="stat-card c-green"><div class="v">${hits}</div><div class="k">免审命中次数</div></div>
    <div class="stat-card c-amber"><div class="v">${soon}</div><div class="k">10 天内到期</div></div>
    <div class="stat-card c-purple"><div class="v">${scopeTotal.toLocaleString()}</div><div class="k">可写集合行数合计（上限）</div></div>`;

  $('mgBody').innerHTML=mine.length?mine.map(g=>{
    const expSoon=g.status==='APPROVED'&&g.to<'2026-11-05';
    return `<tr class="clickable" onclick="openGrantDetail('${g.id}')">
      <td class="grant-id">${g.id}</td>
      <td><span class="g-lv ${g.level}">${LEVEL[g.level].t.split(' ')[0]}<i>${LEVEL[g.level].t.split(' ')[1]}</i></span></td>
      <td class="nowrap">${g.ds}</td>
      <td><span class="badge b-gray">${g.op}</span></td>
      <td class="num nowrap">${g.table}</td>
      <td class="scope-cell">${esc(g.scopeDesc)}<span class="sq">${SCOPE[g.scopeKind].t}${g.scopeName?' · '+esc(g.scopeName):''}</span></td>
      <td class="num">${g.maxRows>1000000?'—':g.maxRows.toLocaleString()}</td>
      <td class="num ${expSoon?'expire-soon':''}">${g.from} ~ ${g.to}${expSoon?'<br><span style="font-size:11px">即将到期</span>':''}</td>
      <td>${g.autoApprove?'<span class="badge b-green">命中免审</span>':'<span class="badge b-gray">需审批</span>'}</td>
      <td class="num">${g.used}</td>
      <td>${badge(GST[g.status])}</td>
      <td><button class="btn btn-sm" onclick="event.stopPropagation();grantRenew('${g.id}')">续期</button></td></tr>`;
  }).join(''):'<tr><td colspan="12" style="text-align:center;color:var(--text-3);padding:30px">你还没有任何授权，点击右上角「申请授权」</td></tr>';

  $('mgPager').textContent=`共 ${mine.length} 条 · 授权 = 主体 · 操作 · 对象 · 可写集合 · 规模上限 · 时效 · 审批级别`;
}

/* ============================================================
   8. 页面：申请授权
============================================================ */
let gaEd=null;          /* 申请页 SQL 编辑器实例 */
let gaAssess=null;      /* 最近一次评估结果 */

function initGrantApply(){
  fillGaTables();
  $('gaTable').value='t_order';
}
/* 目标表下拉随目标数据源联动（避免申请到别的库的表） */
function fillGaTables(){
  const ds=$('gaDs').value;
  const list=TABLES[ds]||[];
  $('gaTable').innerHTML=list.map(t=>`<option value="${t[0]}">${t[0]}（${t[1]} 行）</option>`).join('');
}

function gaRefresh(){
  const sql=gaEd.get();
  if(!sql.trim()){$('gaPrecheck').innerHTML='<div style="color:var(--text-3);padding:20px 0;text-align:center">填写 SQL 后点击「运行评估」</div>';return}
  gaAssess=assess(sql);
  const a=gaAssess.stmts.find(x=>!x.readonly)||gaAssess.stmts[0];
  /* 表 / 操作以 SQL 实际作用对象为准，自动回填表单，避免申请到与 SQL 不一致的授权对象 */
  if(a&&a.table){
    const owner=Object.keys(TABLES).find(d=>(TABLES[d]||[]).some(t=>t[0]===a.table));
    if(owner&&owner!==$('gaDs').value){$('gaDs').value=owner;fillGaTables();}
    if($('gaTable').querySelector('option[value="'+a.table+'"]'))$('gaTable').value=a.table;
  }
  if(a&&a.type&&$('gaOp').querySelector('option[value="'+a.type+'"]'))$('gaOp').value=a.type;
  const op=$('gaOp').value;
  const tbl=$('gaTable').value;

  /* 语句清单：类型已单列，预览文本去掉开头动词，避免 "UPDATE UPDATE ..." */
  const items=gaAssess.stmts.map(s=>{
    const raw=s.sql.replace(/\s+/g,' ').trim().replace(/^[A-Za-z_]+\s+/,'');
    const cut=raw.length>70?raw.slice(0,70)+'…':raw;
    return `<div class="item ${s.readonly?'ok':'err'}">${s.readonly?'✓':'✗'} <div><b>${s.type}</b> ${esc(cut)}
      ${s.readonly?'':`<br><span style="color:var(--text-3)">可写集合：${esc(s.blast)}</span>`}</div></div>`;
  }).join('');

  const hits=gaAssess.hits.map(h=>`<div class="item ${h.sev}">${h.sev==='ok'?'✓':h.sev==='err'?'✗':'!'} <div><b>${h.code}</b> · ${esc(h.text)}</div></div>`).join('');

  $('gaPrecheck').innerHTML=`
    <div class="item ok">✓ <div><b>语法校验</b>：${gaAssess.stmts.length} 条语句解析通过（服务端 tidb-parser 重新解析，<b>不信任客户端结论</b>）</div></div>
    <div class="item ${gaAssess.writeCount?'warn':'ok'}">▣ <div><b>语句清单</b><br>${items}</div></div>
    ${blastBox(a,'可写集合（平台执行时能保证触及的行集合上界）')}
    <div class="item ${a.level==='L1'?'err':a.level==='L2'?'warn':'ok'}">⚑ <div><b>预估授权等级</b>：<span class="g-lv ${a.level}">${LEVEL[a.level].t}</span><br>
      <span style="color:var(--text-2)">${LEVEL_HELP[a.level]}</span></div></div>
    ${hits||'<div class="item ok">✓ <div>未触发危险规则</div></div>'}
    <div style="font-size:11.5px;color:var(--text-3);line-height:1.7;margin-top:4px">
      等级人工可<b>上调</b>（更严）不可下调，防止人为降级绕过规则。判定逻辑见需求文档附录 B。</div>`;

  /* 等级变化时联动表单默认值 */
  if(a.level){
    $('gaLevel').value=a.level;
    if(a.level==='L1'){$('gaMaxRows').value='9999999';$('gaAutoApprove').checked=false;}
    else if(a.level==='L2'){$('gaMaxRows').value='1000';$('gaAutoApprove').checked=true;}
    else{$('gaMaxRows').value='1';$('gaAutoApprove').checked=true;}
  }
  $('gaScopeDesc').value=a.scope?`${a.scope.label} · ${a.where||'（无 WHERE）'}`:'整表';
}

/* 申请单编号：GR + 日期 + 全局递增序号（取现有最大序号 +1，避免与种子数据冲突） */
function nextGrantReqId(){
  let max=0;
  GRANT_REQUESTS.forEach(r=>{const m=r.id.match(/^GR\d{8}(\d+)$/);if(m)max=Math.max(max,parseInt(m[1],10));});
  return 'GR20261026'+String(max+1).padStart(3,'0');
}

/* 申请单审批路径（按等级判定，与页头「分级审批」口径一致） */
function grantPathHTML(level){
  if(level==='L1')return '<span class="badge b-red">二级审批</span>';
  if(level==='L2')return '<span class="badge b-amber">一级审批</span>';
  return '<span class="badge b-green">自动通过</span>';
}

/* 把 SQL 中的字面量值归一为 :param（用于生成「语句模板」授权的模板） */
function toTemplate(sql){
  return sql
    .replace(/=\s*'[^']*'/gi,'= :p')
    .replace(/=\s*\d+(\.\d+)?/g,'= :p')
    .replace(/\bIN\s*\(([^)]*)\)/gi,(m,g)=>'IN ('+g.split(',').map(x=>x.trim()?':p':'').join(',')+')')
    .replace(/;\s*$/,'').trim();
}

/* 申请单通过后落一条生效授权台账 */
function addGrantFromReq(r,grantedBy){
  GRANTS.unshift({id:'G'+r.id.slice(2),subject:r.subject,dept:r.dept,ds:r.ds,op:r.op,table:r.table,
    scopeKind:r.scopeKind,scopeName:r.scopeName,scopeDesc:r.scopeDesc,
    scopeCol:r.scopeCol||'',scopeVal:r.scopeVal||'',tmpl:r.tmpl||'',
    maxRows:r.maxRows,level:r.level,from:r.from,to:r.to,autoApprove:r.autoApprove,status:'APPROVED',
    used:0,lastUsed:'—',grantedBy:grantedBy||curUser.name,approvedAt:nowStamp(),reason:r.reason});
}

function grantSubmit(){
  if(!gaAssess){toast('请先运行评估','warn');return}
  const a=gaAssess.stmts.find(x=>!x.readonly);
  if(!a){toast('只读语句不需要申请变更授权','warn');return}
  const lv=$('gaLevel').value;
  const op=$('gaOp').value;
  const kind=$('gaScopeKind').value;
  const autoPass=(lv==='L3');        /* L3 范围明确到单行/单键 → 系统自动通过，无需人工审批 */
  const table=a.table||$('gaTable').value;      /* 授权对象以 SQL 实际作用的表为准，不以下拉框为准 */
  const k=scopeKeyOf(a.where);                  /* 行范围键从 WHERE 解析 */
  const scopeName=$('gaScopeName').value||(k?`${k.col} = ${k.val}`:'—');
  const req={
    id:nextGrantReqId(),
    subject:curUser.name,dept:curUser.dept,ds:$('gaDs').value,op,table,
    scopeKind:kind,scopeName,
    scopeDesc:$('gaScopeDesc').value||a.scope.label,
    scopeCol:k?k.col:'',scopeVal:k?k.val:'',
    tmpl:kind==='TEMPLATE'?toTemplate(gaEd.get()):'',
    sql:gaEd.get(),maxRows:parseInt($('gaMaxRows').value)||1,level:lv,
    from:$('gaFrom').value,to:$('gaTo').value,autoApprove:$('gaAutoApprove').checked,
    reason:$('gaReason').value||'（未填写）',
    status:autoPass?'APPROVED':'PENDING',submittedAt:nowStamp(),
    approver:autoPass?'—':'李四',
    level2:lv==='L1'?'待二级审批（安全）':'—',auto:autoPass,
    flow:[{t:nowStamp(),u:curUser.name,a:'提交授权申请',cls:'',
      note:`服务端 AST 解析：可写集合 = ${a.blast} · 预估等级 ${LEVEL[lv].t}`}],
  };
  if(autoPass){
    req.flow.push({t:nowStamp(),u:'系统',a:'自动通过并生效',cls:'t-green',
      note:'L3 单行级：范围明确到唯一键等值，命中 L3 自动审批策略，无需人工审批'});
    addGrantFromReq(req,'系统自动审批');
    pushAudit(curUser.name,curUser.dept,'G_OK',req.ds,
      `授权自动通过并生效 ${req.id}（${req.table} ${req.op} · ${LEVEL[lv].t}）`,'SERVER');
  }
  GRANT_REQUESTS.unshift(req);
  pushAudit(curUser.name,curUser.dept,'G_REQ',req.ds,
    `提交授权申请 ${req.id}（${req.table} ${req.op} · ${LEVEL[lv].t} · ${req.scopeDesc}）`);
  if(autoPass)toast('L3 单行级授权已自动通过并生效 · 命中该范围的变更免人工审批');
  else toast('授权申请已提交 · 已通过企微通知授权审核人李四');
  go('grantapprovals');
}

/* ============================================================
   9. 页面：授权审批（列表）
============================================================ */
function renderGrantApprovals(){
  const canApprove=['AUDITOR','ADMIN'].includes(curRole);
  const list=canApprove?GRANT_REQUESTS:GRANT_REQUESTS.filter(r=>r.subject===curUser.name);
  $('gaStats2').innerHTML=`
    <div class="stat-card c-amber"><div class="v">${GRANT_REQUESTS.filter(r=>r.status==='PENDING').length}</div><div class="k">待审批授权</div></div>
    <div class="stat-card c-green"><div class="v">${GRANT_REQUESTS.filter(r=>r.status==='APPROVED').length}</div><div class="k">已生效</div></div>
    <div class="stat-card c-red"><div class="v">${GRANT_REQUESTS.filter(r=>r.status==='REJECTED').length}</div><div class="k">已驳回</div></div>
    <div class="stat-card c-purple"><div class="v">${GRANT_REQUESTS.filter(r=>r.level==='L1'&&r.status==='PENDING').length}</div><div class="k">L1 需二级审批</div></div>`;

  $('gaBody2').innerHTML=list.length?list.map(r=>{
    const a=assess(r.sql);
    const one=a.stmts.find(x=>!x.readonly)||a.stmts[0];
    return `<tr class="clickable" onclick="openGrantReq('${r.id}')">
      <td class="grant-id">${r.id}</td>
      <td class="nowrap"><b>${r.subject}</b><br><span style="color:var(--text-3);font-size:11.5px">${r.dept}</span></td>
      <td class="nowrap">${r.ds}</td>
      <td><span class="badge b-gray">${r.op}</span></td>
      <td class="num nowrap">${r.table}</td>
      <td><span class="g-lv ${r.level}">${LEVEL[r.level].t.split(' ')[0]}<i>${LEVEL[r.level].t.split(' ')[1]}</i></span></td>
      <td class="scope-cell">${esc(r.scopeDesc)}</td>
      <td class="num">${one?esc(one.blast):'—'}</td>
      <td class="num">${r.from} ~ ${r.to}</td>
      <td>${badge(GST[r.status])}</td>
      <td>${grantPathHTML(r.level)}</td>
    </tr>`;
  }).join(''):'<tr><td colspan="11" style="text-align:center;color:var(--text-3);padding:30px">暂无授权申请</td></tr>';
}

/* ============================================================
   10. 页面：授权申请详情（审批）
============================================================ */
let curGrantReqId=null;
function openGrantReq(id){curGrantReqId=id;go('grantdetail');renderGrantDetail(id);}
function openGrantDetail(id){
  const g=GRANTS.find(x=>x.id===id);
  if(!g)return toast('授权不存在','warn');
  $('grantDetailWrap').innerHTML=`
    <span class="back-link" onclick="go('mygrants')">← 返回我的权限</span>
    <div class="d-head">
      <div><div class="no">${g.id} · 授予于 ${g.approvedAt}</div>
        <h3>${g.table} · ${g.op} <span class="g-lv ${g.level}">${LEVEL[g.level].t}</span> ${badge(GST[g.status])}</h3>
        <div class="meta"><span>主体：<b>${g.subject}</b>（${g.dept}）</span><span>数据源：${g.ds}</span>
          <span>规模上限：${g.maxRows>1000000?'不限':g.maxRows.toLocaleString()+' 行'}</span>
          <span>有效期：${g.from} ~ ${g.to}</span></div></div>
      <div class="actions"><button class="btn btn-danger" onclick="grantRevoke('${g.id}')">撤销授权</button></div>
    </div>
    <div class="d-grid">
      <div class="l">
        <div class="card"><div class="card-title">授权定义</div><div class="card-body">
          ${scopeCard(g)}
          <div class="info-list">
            <div class="row"><span class="k">可写集合</span><span class="v">${esc(g.scopeDesc)}</span></div>
            <div class="row"><span class="k">实现方式</span><span class="v">${SCOPE[g.scopeKind].t}${g.scopeName?' · '+esc(g.scopeName):''}</span></div>
            <div class="row"><span class="k">命中免审</span><span class="v">${g.autoApprove?'是 —— 命中后跳过人工审批，服务端直接排队执行':'否 —— 仍需审核人确认'}</span></div>
            <div class="row"><span class="k">使用统计</span><span class="v">命中 ${g.used} 次 · 最近 ${g.lastUsed}</span></div>
          </div></div></div>
        <div class="card"><div class="card-title">授权理由</div><div class="card-body" style="color:var(--text-2)">${esc(g.reason)}</div></div>
      </div>
      <div class="r">
        <div class="card"><div class="card-title">可写集合</div><div class="card-body">
          ${blastBox({level:g.level,blast:g.scopeDesc,est:g.maxRows>1000000?null:g.maxRows,scope:{label:g.scopeDesc}},'平台保证触及的行集合上界')}
          <div style="font-size:11.5px;color:var(--text-3);line-height:1.7">${LEVEL_HELP[g.level]}</div>
        </div></div>
        <div class="card"><div class="card-title">与直接给表权限的差异</div><div class="card-body">
          ${cmpBox({level:g.level,blast:g.scopeDesc,table:g.table},g)}
        </div></div>
      </div>
    </div>`;
}

function renderGrantDetail(id){
  const r=GRANT_REQUESTS.find(x=>x.id===id);if(!r)return;
  curGrantReqId=id;
  const a=assess(r.sql);
  const one=a.stmts.find(x=>!x.readonly)||a.stmts[0];
  const canApprove=['AUDITOR','ADMIN'].includes(curRole);
  let actions='';
  if(r.status==='PENDING'&&canApprove)actions=`<button class="btn btn-danger" onclick="grantDecide('REJECTED')">驳回</button>
    <button class="btn btn-primary" onclick="grantDecide('APPROVED')">通过并授予</button>`;

  $('grantDetailWrap').innerHTML=`
    <span class="back-link" onclick="go('grantapprovals')">← 返回授权审批列表</span>
    <div class="d-head">
      <div>
        <div class="no">${r.id} · 提交于 ${r.submittedAt}</div>
        <h3>${r.table} · ${r.op} 授权申请 <span class="g-lv ${r.level}">${LEVEL[r.level].t}</span> ${badge(GST[r.status])}</h3>
        <div class="meta"><span>申请人：<b>${r.subject}</b>（${r.dept}）</span><span>数据源：${r.ds}</span>
          <span>规模上限：${r.maxRows>1000000?'不限':r.maxRows.toLocaleString()+' 行'}</span>
          <span>有效期：${r.from} ~ ${r.to}</span>
          <span>命中免审：${r.autoApprove?'是':'否'}</span></div>
      </div>
      <div class="actions">${actions}</div>
    </div>
    <div class="d-grid">
      <div class="l">
        <div class="card"><div class="card-title">申请 SQL<span class="sub">服务端已独立重新解析（不信任客户端结论）</span></div>
          <div class="card-body"><div class="sql-item"><pre>${esc(r.sql)}</pre></div></div>
        </div>
        <div class="card"><div class="card-title">授权定义</div><div class="card-body">
          ${scopeCard({scopeKind:r.scopeKind,scopeName:r.scopeName,scopeDesc:r.scopeDesc,tmpl:''})}
          <div class="info-list">
            <div class="row"><span class="k">规模上限</span><span class="v">${r.maxRows>1000000?'不限':r.maxRows.toLocaleString()+' 行'}</span></div>
            <div class="row"><span class="k">有效期</span><span class="v">${r.from} ~ ${r.to}（到期自动失效）</span></div>
            <div class="row"><span class="k">命中免审</span><span class="v">${r.autoApprove?'是 —— 命中后自动审批，服务端排队执行':'否'}</span></div>
            <div class="row"><span class="k">审批路径</span><span class="v">${grantPathHTML(r.level)} ${
              r.level==='L1'?'（授权审核人 + 安全合规各一人）':r.level==='L2'?'（授权审核人一级审批）':'（系统自动通过，无人工介入）'}</span></div>
            <div class="row"><span class="k">二级审批</span><span class="v">${r.level2}</span></div>
          </div></div></div>
        <div class="card"><div class="card-title">申请理由</div><div class="card-body" style="color:var(--text-2)">${esc(r.reason)}</div></div>
      </div>
      <div class="r">
        <div class="card"><div class="card-title">可写集合评估</div><div class="card-body">
          ${blastBox(one||{level:'RO',blast:'—',est:null,scope:null})}
          ${a.hits.map(h=>`<div class="risk-line risk-${h.sev==='err'?'HIGH':h.sev==='warn'?'MID':'LOW'}"><b style="flex:none">${h.code}</b><span>${esc(h.text)}</span></div>`).join('')}
          <div style="font-size:11.5px;color:var(--text-3);margin-top:8px;line-height:1.7">
            <b>${LEVEL[r.level].t}</b>：${LEVEL_HELP[r.level]}</div>
        </div></div>
        <div class="card"><div class="card-title">与直接给表权限的差异</div><div class="card-body">
          ${cmpBox({level:r.level,blast:one?one.blast:'—',table:r.table},null)}
        </div></div>
        <div class="card"><div class="card-title">流转记录<span class="sub">每次流转写 grant_flow</span></div><div class="card-body"><div class="timeline">
          ${r.flow.map(f=>`<div class="tl-item ${f.cls||''}"><div class="tl-dot"></div><div class="tl-body"><b>${f.a}</b> · ${f.u} <span class="t">${f.t}</span>${f.note?`<div class="note">${esc(f.note)}</div>`:''}</div></div>`).join('')}
        </div></div></div>
      </div>
    </div>`;
}

/* 审批动作 */
function grantDecide(to){
  const r=GRANT_REQUESTS.find(x=>x.id===curGrantReqId);if(!r)return;
  const op=$('grantOpinion')?$('grantOpinion').value.trim():'';
  if(to==='REJECTED'&&!op)return toast('驳回必须填写理由（申请人需知道如何改进）','warn');
  r.status=to;
  r.flow.push({t:nowStamp(),u:curUser.name,a:to==='APPROVED'?'授权通过':'授权驳回',
    cls:to==='APPROVED'?'t-green':'t-red',note:op||'同意，按范围授予'});
  if(to==='APPROVED'){
    GRANTS.unshift({id:'G'+r.id.slice(2),subject:r.subject,dept:r.dept,ds:r.ds,op:r.op,table:r.table,
      scopeKind:r.scopeKind,scopeName:r.scopeName,scopeDesc:r.scopeDesc,tmpl:'',
      maxRows:r.maxRows,level:r.level,from:r.from,to:r.to,autoApprove:r.autoApprove,status:'APPROVED',
      used:0,lastUsed:'—',grantedBy:curUser.name,approvedAt:nowStamp(),reason:r.reason});
    pushAudit(curUser.name,curUser.dept,'G_OK',r.ds,`授权通过并生效 ${r.id}（${r.table} ${r.op} · ${LEVEL[r.level].t}）`);
    toast('已通过 · 授权已生效，命中后免人工审批');
  }else{
    pushAudit(curUser.name,curUser.dept,'G_NO',r.ds,`授权驳回 ${r.id}（${r.table} ${r.op}）`);
    toast('已驳回 · 已企微通知申请人');
  }
  renderGrantDetail(r.id);renderGrantApprovals();applyRole();
}

function grantRenew(id){
  const g=GRANTS.find(x=>x.id===id);
  g.to='2026-11-26';g.status='APPROVED';
  pushAudit(curUser.name,curUser.dept,'G_REQ',g.ds,`申请授权续期 ${g.id}（${g.table} ${g.op}）`);
  toast('续期申请已提交 · 等待授权审核人确认');
  renderMyGrants();
}
function grantRevoke(id){
  const g=GRANTS.find(x=>x.id===id);
  g.status='REVOKED';
  pushAudit(curUser.name,curUser.dept,'G_REVOKE',g.ds,`撤销授权 ${g.id}（${g.table} ${g.op}）`);
  toast('授权已撤销 · 客户端下次刷新权限即失效');
  renderMyGrants();
}

/* ============================================================
   11. 管理台：授权管理 / 敏感表 / 权限收敛
============================================================ */
const SENSITIVE_TABLES=[
 ['t_user','user_center','PII','mobile, id_card, email, address','掩码显示（****）','禁止导出','L2 · 需数据 Owner 审批'],
 ['t_payment','order_center','支付','card_no, bank_account, holder','仅后四位','需安全审批','L1 · 二级审批'],
 ['t_order','order_center','业务','—','—','正常','—'],
 ['t_user_login_log','user_center','日志','ip, device_id','—','正常','—'],
 ['t_operation_log','logs','日志','—','—','正常','—'],
];
const CONVERGE=[
 ['prod-order-db','L1','核心生产库','已收敛','已收敛','员工写账号已回收，仅保留平台账号','白名单已下发（10.20.30.0/24）','李四','10-20'],
 ['prod-user-db','L1','核心生产库','部分收敛','已收敛','⚠ 仍有 3 个个人账号持有 t_user 写权限','白名单已下发','李四','10-18'],
 ['log-db','L3','日志库','不适用','未配置','—','⚠ 未配置网络白名单','王五','—'],
];

function renderAdminGrants(){
  return `<div style="padding:10px 12px;border-bottom:1px solid var(--border);display:flex;gap:8px;align-items:center">
      <button class="btn btn-primary btn-sm" onclick="toast('批量导入授权（演示）')">批量导入</button>
      <button class="btn btn-sm" onclick="toast('已导出授权台账 CSV（演示）')">导出台账</button>
      <span style="margin-left:auto;color:var(--text-3);font-size:12px">到期提醒：授权到期自动失效，客户端下次刷新权限即生效</span>
    </div>
    <div class="list-scroll"><table class="table"><thead><tr>
      <th>授权编号</th><th>主体</th><th>数据源</th><th>操作/表</th><th>等级</th><th>可写集合</th><th>规模上限</th><th>有效期</th><th>免审</th><th>命中</th><th>状态</th><th>操作</th>
    </tr></thead><tbody>
    ${GRANTS.map(g=>`<tr>
      <td class="grant-id">${g.id}</td>
      <td class="nowrap"><b>${g.subject}</b><br><span style="color:var(--text-3);font-size:11.5px">${g.dept}</span></td>
      <td class="nowrap">${g.ds}</td>
      <td><span class="badge b-gray">${g.op}</span> <span class="num nowrap">${g.table}</span></td>
      <td><span class="g-lv ${g.level}">${LEVEL[g.level].t.split(' ')[0]}<i>${LEVEL[g.level].t.split(' ')[1]}</i></span></td>
      <td class="scope-cell">${esc(g.scopeDesc)}<span class="sq">${SCOPE[g.scopeKind].t}</span></td>
      <td class="num">${g.maxRows>1000000?'—':g.maxRows.toLocaleString()}</td>
      <td class="num">${g.from} ~ ${g.to}</td>
      <td>${g.autoApprove?'<span class="badge b-green">是</span>':'<span class="badge b-gray">否</span>'}</td>
      <td class="num">${g.used}</td>
      <td>${badge(GST[g.status])}</td>
      <td><button class="btn btn-sm" onclick="toast('已撤销 ${g.id}（演示）')">撤销</button>
          <button class="btn btn-sm" onclick="toast('已生成复核任务（演示）')">复核</button></td></tr>`).join('')}
    </tbody></table></div>
    <div class="pager">授权台账 · 每月复核：命中 0 次的授权建议回收；范围持续被拒的授权建议收窄</div>`;
}

function renderAdminSensitive(){
  return `<div style="padding:10px 12px;border-bottom:1px solid var(--border);display:flex;gap:8px;align-items:center">
      <button class="btn btn-primary btn-sm" onclick="toast('新增敏感表（演示）')">＋ 新增敏感表</button>
      <span style="margin-left:auto;color:var(--text-3);font-size:12px">敏感表由安全/合规部门维护 · 命中后自动降级审批 + 导出管控</span>
    </div>
    <div class="list-scroll"><table class="table"><thead><tr>
      <th>表名</th><th>库</th><th>分类</th><th>敏感列</th><th>脱敏策略</th><th>导出策略</th><th>命中后审批级别</th><th>操作</th>
    </tr></thead><tbody>
    ${SENSITIVE_TABLES.map(s=>`<tr>
      <td class="num"><b>${s[0]}</b></td><td>${s[1]}</td>
      <td><span class="pii-tag ${s[2]==='PII'?'b-red':s[2]==='支付'?'b-amber':'b-gray'}">${s[2]}</span></td>
      <td>${s[3]==='—'?'—':s[3].split(', ').map(c=>`<span class="mask-chip">${c}</span>`).join('')}</td>
      <td>${s[4]}</td>
      <td>${s[5]==='正常'?'<span class="badge b-gray">正常</span>':s[5]==='禁止导出'?'<span class="badge b-red">禁止导出</span>':'<span class="badge b-amber">需审批</span>'}</td>
      <td>${s[6]}</td>
      <td><button class="btn btn-sm" onclick="toast('编辑敏感表策略（演示）')">编辑</button></td></tr>`).join('')}
    </tbody></table></div>
    <div class="pager">敏感列默认在查询结果中脱敏，需显式授权才可见原值；导出事件独立审计并永久留痕</div>`;
}

function renderAdminConverge(){
  const ok=CONVERGE.filter(c=>c[3]==='已收敛'&&c[4]==='已收敛').length;
  const part=CONVERGE.filter(c=>c[3]==='部分收敛').length;
  const no=CONVERGE.filter(c=>c[4]==='未配置').length;
  return `<div class="conv-bar">
      <div class="conv-card ok"><div class="v">${ok}</div><div class="k">已收敛（账号 + 网络）</div></div>
      <div class="conv-card part"><div class="v">${part}</div><div class="k">部分收敛</div></div>
      <div class="conv-card no"><div class="v">${no}</div><div class="k">未收敛</div></div>
      <div class="conv-card"><div class="v">${CONVERGE.length}</div><div class="k">接入数据源</div></div>
    </div>
    <div class="conv-note"><b>⚠ 收敛是本平台价值的唯一前提：</b>只要员工还能用自己的工具直连生产库，平台就只是"合规摆设"——事故照旧、漏日志照旧。
      <b>收敛未完成的数据源不得进入正式上线（里程碑门禁 M6）。</b></div>
    <div class="list-scroll"><table class="table"><thead><tr>
      <th>数据源</th><th>分级</th><th>说明</th><th>账号收敛</th><th>网络收敛</th><th>账号明细</th><th>网络策略</th><th>责任人</th><th>复核日期</th><th>操作</th>
    </tr></thead><tbody>
    ${CONVERGE.map(c=>`<tr>
      <td><b>${c[0]}</b></td>
      <td><span class="g-tier t${c[1].slice(1)}">${c[1]}</span></td>
      <td>${c[2]}</td>
      <td>${c[3]==='已收敛'?'<span class="badge b-green">已收敛</span>':c[3]==='部分收敛'?'<span class="badge b-amber">部分收敛</span>':'<span class="badge b-gray">不适用</span>'}</td>
      <td>${c[4]==='已收敛'?'<span class="badge b-green">已收敛</span>':'<span class="badge b-red">未配置</span>'}</td>
      <td style="color:var(--text-2);font-size:12px">${esc(c[5])}</td>
      <td style="color:var(--text-2);font-size:12px">${esc(c[6])}</td>
      <td>${c[7]}</td><td class="num">${c[8]}</td>
      <td><button class="btn btn-sm" onclick="toast('已生成收敛清单并发送给 DBA（演示）')">生成清单</button>
          <button class="btn btn-sm" onclick="toast('已复核并留档（演示）')">复核留档</button></td></tr>`).join('')}
    </tbody></table></div>
    <div class="pager">收敛清单由平台生成（账号权限快照 + 网络策略建议），交 DBA / 网络组执行，平台复核留档</div>`;
}

/* ============================================================
   12. 导出管控（工作台调用）
============================================================ */
function openExportGate(rows,cols,table){
  const sensitive=SENSITIVE_TABLES.find(s=>s[0]===table);
  const isPII=sensitive&&sensitive[2]!=='业务'&&sensitive[2]!=='日志';
  const denyExport=sensitive&&sensitive[5]==='禁止导出';
  const needReview=rows>GRANT_CFG.exportReviewRows;
  const fp='sha256:'+String(table+rows+cols).split('').reduce((a,c)=>((a<<5)-a+c.charCodeAt(0))|0,0).toString(16);

  let verdict,cls,desc;
  if(denyExport){
    cls='deny';verdict='✕ 禁止导出';
    desc=`<b>${table}</b> 被标记为敏感表（${sensitive[2]}），按策略<b>禁止导出</b>。如确有需要，请走数据申请流程（跨部门审批）。`;
  }else if(needReview){
    cls='review';verdict='! 需审批后导出';
    desc=`本次导出 <b>${rows.toLocaleString()}</b> 行，超过阈值 ${GRANT_CFG.exportRowThreshold.toLocaleString()} 行，需提交导出审批后方可执行。`;
  }else{
    cls='allow';verdict='✓ 允许导出';
    desc=`本次导出 <b>${rows.toLocaleString()}</b> 行，未超阈值，可直接导出。导出行为将<b>独立审计并永久留痕</b>。`;
  }

  $('expBody').innerHTML=`
    <div class="export-lock ${cls}"><div><b>${verdict}</b><br>${desc}</div></div>
    <div class="exp-row"><span class="k">目标表</span><span class="v">${esc(table)}</span></div>
    <div class="exp-row"><span class="k">行数</span><span class="v">${rows.toLocaleString()} 行</span></div>
    <div class="exp-row"><span class="k">涉及列</span><span class="v">${cols.map(c=>`<span class="mask-chip">${esc(c)}</span>`).join('')}</span></div>
    <div class="exp-row"><span class="k">文件指纹</span><span class="v" style="font:11.5px var(--mono)">${fp}</span></div>
    ${isPII?`<div class="exp-row"><span class="k">敏感列</span><span class="v">${sensitive[3].split(', ').map(c=>`<span class="mask-chip">${c}</span>`).join('')}</span></div>
      <div class="exp-row"><span class="k">脱敏</span><span class="v">${sensitive[4]}（${sensitive[2]} 分类默认脱敏）</span></div>`:''}
    <div class="exp-row"><span class="k">留痕</span><span class="v">导出事件写入 <code style="font:11.5px var(--mono)">audit_export_log</code>，保留 3 年</span></div>`;

  $('expOk').textContent=denyExport?'知道了':needReview?'提交导出审批':'确认导出';
  $('expOk').className='btn '+(denyExport?'':'btn-primary');
  $('expOk').onclick=()=>{
    closeModal('mExport');
    if(denyExport){toast('该表禁止导出，请走数据申请流程','warn');return}
    if(needReview){
      pushAudit(curUser.name,curUser.dept,'EXPORT',curDs,`提交导出审批（${table} · ${rows.toLocaleString()} 行）`);
      toast('导出审批已提交 · 审核通过后方可导出');
      return;
    }
    pushAudit(curUser.name,curUser.dept,'EXPORT',curDs,`导出数据（${table} · ${rows.toLocaleString()} 行 · ${cols.length} 列）`);
    toast('已导出到本地（本地加密落盘）· 导出事件已独立审计');
  };
  openModal('mExport');
}
