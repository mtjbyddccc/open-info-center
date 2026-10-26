/* ============================================================
   rollback.js · 执行前备份 与 一键回滚
   对应需求文档 V1.0 P0.5：
     FR-4.13 执行前自动备份受影响数据，生成回滚 SQL
     FR-4.16 执行后可一键回滚（回滚工单走独立的低门槛审批通道）

   设计要点：
     ① 备份强度由「可写集合等级 + 数据源分级」共同决定；L1 强制备份，备份失败即阻断执行
     ② 回滚不是界面上的"撤销按钮"，而是一张独立、可审计、可再次回滚的工单
     ③ 回滚工单走「单人快速审批」通道 —— 回滚越难发起，线上事故越难止损

   依赖：data.js(DS_TIER, tickets) utils.js(nowStamp) grant.js(TBL_META)
============================================================ */

let rbSeq=0;

/* ---------- 备份方式（按语句形态 + 等级自动选择） ---------- */
const BACKUP_MODE={
  FULL:{t:'全表快照 + binlog 位点',c:'red',desc:'整表物理快照并记录 binlog 位点 —— DROP / TRUNCATE / 全表变更不可逆，回滚以备份恢复为准'},
  COL :{t:'受影响列快照 + 结构定义',c:'red',desc:'删列 / 改列不可逆 —— 备份被删列的全量数据与原列定义，方可重建该列'},
  ROWS:{t:'受影响行快照',c:'amber',desc:'仅备份本次可写集合命中的行，可生成反向 DML 精确回退'},
  ROW :{t:'行级快照',c:'green',desc:'单行 / 少行快照 —— 反向 UPDATE 即可回退'},
  DDL :{t:'结构回退脚本 + 原定义备份',c:'purple',desc:'结构变更可逆 —— 备份变更前的表定义，生成逆向 DDL'},
};

/* 数据源分级 → 备份策略（分级是为了保护采用率，不是放松底线） */
const TIER_BACKUP={
  L1:{need:'强制备份（失败即阻断执行）',keep:30,text:'核心生产库：强制备份 · 快照保留 30 天 · 同时留存 binlog 位点'},
  L2:{need:'默认备份（管理员可调）',keep:7,text:'业务库：默认备份 · 快照保留 7 天'},
  L3:{need:'轻量留痕（不生成完整快照）',keep:3,text:'开发测试库：仅记录 SQL 与影响行数 · 快照保留 3 天'},
};

/* 生成反向 SQL 所需的主键 / 列清单（演示数据；真实系统由服务端从 AST 取） */
const TBL_PK={
  t_order:'id',t_order_item:'id',t_payment:'id',t_activity_cfg:'id',
  t_stock:'sku_id',t_stock_log:'id',t_user:'id',t_user_login_log:'id',t_operation_log:'id',
};
const TBL_COLS={
  t_order:['id','order_no','user_id','amount','status','created_at','updated_at'],
  t_order_item:['id','order_id','sku_id','price','qty'],
  t_payment:['id','pay_no','order_no','amount','status','created_at'],
  t_activity_cfg:['id','name','start_time','end_time'],
  t_stock:['sku_id','qty','warehouse_id','updated_at'],
  t_stock_log:['id','sku_id','delta','reason','created_at'],
  t_user:['id','mobile','email','nickname','dept_id','created_at'],
  t_user_login_log:['id','user_id','ip','created_at'],
  t_operation_log:['id','user_id','action','created_at'],
};

/* ============================================================
   1. 备份生成
   ============================================================ */

function nextBackupId(){
  rbSeq++;
  const d=new Date(),p=v=>String(v).padStart(2,'0');
  return `BK${d.getFullYear()}${p(d.getMonth()+1)}${p(d.getDate())}-${String(rbSeq).padStart(4,'0')}`;
}

/* 从语句文本中取表名 */
function rbTableOf(text){
  const m=String(text).match(/\b(?:FROM|INTO|UPDATE|TABLE)\s+([`"\w.]+)/i);
  return m?m[1].split('.').pop().replace(/[`"]/g,''):'';
}
/* 从 UPDATE 语句中取被写列 */
function rbSetCols(text){
  const m=String(text).match(/\bSET\s+([\s\S]+?)(?:\bWHERE\b|;|$)/i);
  if(!m)return[];
  return m[1].split(',').map(x=>x.trim().split(/\s*=\s*/)[0].replace(/[`"]/g,'')).filter(c=>/^\w+$/.test(c));
}
/* 从预估行数文本中取数值 */
function rbEstNum(est){
  if(est==null||est==='DDL'||/^只读$/.test(String(est)))return 0;
  const m=String(est).match(/([\d,]+)/);
  if(!m)return 0;
  return parseInt(m[1].replace(/,/g,''),10)||0;
}
/* 快照大小（演示：按平均行宽 112B 估算） */
function rbFmtSize(rows){
  if(!rows)return '12 KB（表结构定义）';
  const b=rows*112;
  if(b<1024)return b+' B';
  if(b<1048576)return (b/1024).toFixed(1)+' KB';
  if(b<1073741824)return (b/1048576).toFixed(1)+' MB';
  return (b/1073741824).toFixed(2)+' GB';
}
function rbKeepUntil(tier){
  const days=(TIER_BACKUP[tier]||TIER_BACKUP.L2).keep;
  const d=new Date(2026,9,26);d.setDate(d.getDate()+days);
  const p=v=>String(v).padStart(2,'0');
  return `${d.getFullYear()}-${p(d.getMonth()+1)}-${p(d.getDate())}`;
}

/* 按语句形态选择备份方式 */
function rbPickMode(t){
  const types=(t.sqls||[]).map(s=>s.type);
  const has=(re)=>(t.sqls||[]).some(s=>re.test(s.text||''));
  if(types.includes('DROP')||types.includes('TRUNCATE'))return 'FULL';
  if(has(/\bDROP\s+COLUMN|\bMODIFY\s+COLUMN|\bCHANGE\s+COLUMN/i))return 'COL';
  if(types.includes('ALTER')||types.includes('CREATE')||types.includes('RENAME'))return 'DDL';
  if(t.level==='L1')return 'FULL';
  if(t.level==='L3')return 'ROW';
  return 'ROWS';
}
/* 备份行数：DDL 无存量行；否则取预估行数合计 */
function rbBackupRows(t){
  let n=0;
  (t.sqls||[]).forEach(s=>{n+=rbEstNum(s.est)});
  if(!n){
    const tb=rbTableOf((t.sqls[0]||{}).text||'');
    const meta=TBL_META[tb];
    if(meta&&t.level==='L1')n=meta.rows;
  }
  return n;
}

/* 生成执行前备份快照 */
function genBackup(t){
  const tier=(DS_TIER[t.ds]||{}).tier||'L2';
  const mode=rbPickMode(t);
  const m=BACKUP_MODE[mode];
  const rows=rbBackupRows(t);
  const id=nextBackupId();
  const dur=(0.15+rows/200000).toFixed(2)+'s';
  return {
    id,mode,modeText:m.t,modeDesc:m.desc,
    tier,tierNeed:TIER_BACKUP[tier].need,tierText:TIER_BACKUP[tier].text,
    target:rbTableOf((t.sqls[0]||{}).text||'')||'—',
    rows,size:rbFmtSize(rows),dur,
    binlog:mode==='FULL'?'mysql-bin.000231 @ 4,182,993':'—',
    keepUntil:rbKeepUntil(tier),
    forced:tier==='L1'||t.level==='L1',
    createdAt:nowStamp(),
    rbsqls:genRollbackSQLs(t,id),
  };
}

/* ============================================================
   2. 回滚 SQL 生成（由快照反向推导）
   ============================================================ */
function genRollbackSQLs(t,bkId){
  const out=[];
  const snapSuffix=String(bkId).replace(/[^0-9A-Za-z]/g,'');
  (t.sqls||[]).forEach(s=>{
    const tb=rbTableOf(s.text||'')||'t_unknown';
    const pk=TBL_PK[tb]||'id';
    const snap=`bk_${tb}_${snapSuffix}`;
    const n0=out.length;
    const rows=rbBackupRows(t);
    if(s.type==='UPDATE'){
      const cols=rbSetCols(s.text||'');
      const setTxt=cols.length?cols.map(c=>`t.${c} = b.${c}`).join(', '):'t.* = b.*';
      out.push({type:'反向 UPDATE',label:`反向 UPDATE（按快照原值回写 ${cols.join('、')||'全部列'}）`,est:`~ ${rows.toLocaleString()} 行`,
        note:`以快照 ${snap} 的<b>原值</b>回写被改列（${cols.join('、')||'全部列'}），不改写其他列`,
        text:`UPDATE ${tb} t\nJOIN ${snap} b ON t.${pk} = b.${pk}\nSET ${setTxt};`});
    }else if(s.type==='DELETE'){
      const cols=TBL_COLS[tb]||[pk];
      out.push({type:'反向 INSERT',label:'反向 INSERT（把被删行原样插回）',est:`~ ${rows.toLocaleString()} 行`,
        note:`把快照 ${snap} 中被删的行原样插回（主键冲突则跳过已存在行）`,
        text:`INSERT INTO ${tb} (${cols.join(', ')})\nSELECT ${cols.join(', ')} FROM ${snap};`});
    }else if(s.type==='INSERT'){
      out.push({type:'反向 DELETE',label:'反向 DELETE（删除本次新增行）',est:`~ ${rows.toLocaleString()} 行`,
        note:`删除本次新增的行（快照 ${snap} 记录了新增行主键）`,
        text:`DELETE FROM ${tb}\nWHERE ${pk} IN (SELECT ${pk} FROM ${snap});`});
    }else if(s.type==='CREATE'){
      out.push({type:'反向 DROP',label:'反向 DROP（删除新建表）',est:'DDL',
        note:'新建表可逆 —— 回退动作即删除该表（表内数据一并清除，执行前会再做一次备份）',
        text:`DROP TABLE ${tb};`});
    }else if(s.type==='DROP'||s.type==='TRUNCATE'){
      out.push({type:'备份恢复',label:`备份恢复（从全量备份还原 ${tb}）`,est:'DDL',
        note:`${s.type} 不可逆 —— 从全量备份 ${snap} 恢复表结构与数据`,
        text:`RESTORE TABLE ${tb} FROM BACKUP '${snap}';`});
    }else if(s.type==='ALTER'||s.type==='RENAME'){
      const cm=s.text.match(/\bADD\s+COLUMN\s+([`"\w]+)/i);
      if(cm)out.push({type:'反向 DDL',label:`反向 DDL（撤销新增列 ${cm[1]}）`,est:'DDL',note:`撤销新增列 ${cm[1]}`,
        text:`ALTER TABLE ${tb} DROP COLUMN ${cm[1]};`});
      const im=s.text.match(/\bADD\s+(?:UNIQUE\s+)?(?:KEY|INDEX)\s+([`"\w]+)/i);
      if(im)out.push({type:'反向 DDL',label:`反向 DDL（撤销新增索引 ${im[1]}）`,est:'DDL',note:`撤销新增索引 ${im[1]}`,
        text:`ALTER TABLE ${tb} DROP INDEX ${im[1]};`});
      const dm=s.text.match(/\bDROP\s+COLUMN\s+([`"\w]+)/i);
      if(dm)out.push({type:'反向 DDL + 数据回填',label:`反向 DDL + 数据回填（重建列 ${dm[1]}）`,est:'DDL',
        note:`删列不可逆 —— 列 ${dm[1]} 的原定义与全量数据已随快照 ${snap} 备份，回滚时按备份重建该列`,
        text:`ALTER TABLE ${tb} ADD COLUMN ${dm[1]} <原列定义取自备份 ${snap}>;`});
      const mm=s.text.match(/\b(?:MODIFY|CHANGE)\s+COLUMN\s+([`"\w]+)/i);
      if(mm)out.push({type:'反向 DDL',label:`反向 DDL（恢复原列定义 ${mm[1]}）`,est:'DDL',
        note:`恢复原列定义（定义取自备份 ${snap}）`,
        text:`ALTER TABLE ${tb} MODIFY COLUMN ${mm[1]} <原定义取自备份 ${snap}>;`});
      const rm=s.text.match(/\bRENAME\s+TO\s+([`"\w]+)/i);
      if(rm)out.push({type:'反向 DDL',label:'反向 DDL（撤销重命名）',est:'DDL',
        note:'撤销重命名（原表名取自备份）',
        text:`ALTER TABLE ${tb} RENAME TO <原表名取自备份 ${snap}>;`});
      if(out.length===n0)out.push({type:'反向 DDL',label:'反向 DDL（人工确认）',est:'DDL',
        note:`依据结构备份 ${snap} 人工确认回退`,
        text:`-- 依据结构备份 ${snap} 人工确认回退`});
    }else{
      out.push({type:'反向操作',label:'反向操作（人工确认）',est:'—',note:`依据快照 ${snap} 人工确认`,
        text:`-- 依据快照 ${snap} 人工确认回退`});
    }
  });
  return out;
}

/* ============================================================
   3. 回滚工单
   ============================================================ */
function nextRollbackNo(){
  let max=0;
  tickets.forEach(t=>{const m=(t.no||'').match(/^RB\d{8}(\d+)$/);if(m)max=Math.max(max,parseInt(m[1],10))});
  const d=new Date(),p=v=>String(v).padStart(2,'0');
  return 'RB'+d.getFullYear()+p(d.getMonth()+1)+p(d.getDate())+String(max+1).padStart(3,'0');
}

/* 依据原工单的备份快照构造一张回滚工单 */
function makeRollbackTicket(src,submitter,stamp){
  const b=src.backup;
  const no=nextRollbackNo();
  const ts=stamp||nowStamp();
  return {
    no,kind:'ROLLBACK',rollbackOf:src.no,
    title:`回滚 ${src.no}：${src.title}`,
    ds:src.ds,submitter:submitter||src.submitter,
    risk:'MID',status:'PENDING',createdAt:ts,auditor:'李四',
    reason:`回滚工单 —— 来源工单 ${src.no}（${src.title}）· 依据执行前快照 ${b.id}（${b.modeText}）生成 ${b.rbsqls.length} 条反向 SQL，恢复变更前数据。`,
    expect:'审批通过后立即执行',
    risks:[],
    level:src.level,blast:src.blast,grantId:'',autoApproved:false,
    sqls:b.rbsqls.map(r=>({type:r.type,est:r.est,text:r.text})),
    flow:[
      {t:ts,u:submitter||src.submitter,a:'发起回滚',cls:'t-amber',
       note:`依据快照 ${b.id}（${b.modeText} · ${b.rows.toLocaleString()} 行）生成 ${b.rbsqls.length} 条反向 SQL`},
      {t:ts,u:'系统',a:'进入回滚快速审批通道',cls:'t-gray',
       note:'回滚走独立低门槛通道：单人审批即可执行，不占用 L1 二级审批名额；执行前同样再做一次备份，可再次回滚'},
    ],
    backup:null,
  };
}

/* ============================================================
   4. 备份与回滚卡片（工单详情右侧）
   ============================================================ */
function backupCardHTML(t){
  if(!t.backup)return '';
  const b=t.backup;
  const rows=[
    ['快照 ID',`<span class="num">${b.id}</span>`],
    ['备份对象',`<b>${b.target}</b> · ${b.rows?`备份 ${b.rows.toLocaleString()} 行`:'无存量行，备份表结构定义'}`],
    ['快照大小',`<span class="num">${b.size}</span>`],
    ['备份耗时',`<span class="num">${b.dur}</span>`],
    ['binlog 位点',`<span class="num">${b.binlog}</span>`],
    ['保留截止',`${b.keepUntil}（${b.tier} 分级保留 ${TIER_BACKUP[b.tier].keep} 天）`],
    ['分级策略',`${b.tierNeed} · ${b.tierText}`],
  ];
  const sqls=b.rbsqls.map((r,i)=>`
    <div class="rb-sql-item">
      <div class="hd"><span class="badge b-amber">${r.type}</span><span style="color:var(--text-2);font-size:12px">${esc(r.label||r.type)}</span><span style="margin-left:auto;color:var(--text-3);font-size:11.5px" class="num">${esc(r.est)}</span></div>
      <pre>${esc(r.text)}</pre>
      <div class="note">${r.note}</div>
    </div>`).join('');
  return `
    <div class="card">
      <div class="card-title">备份与回滚<span class="sub">FR-4.13 执行前备份 · FR-4.16 一键回滚</span></div>
      <div class="card-body">
        <div class="rb-mode">
          <span class="badge b-${BACKUP_MODE[b.mode].c}">${b.modeText}</span>
          ${b.forced?'<span class="badge b-red">强制备份</span>':''}
          <span class="desc">${b.modeDesc}</span>
        </div>
        <div class="info-list rb-kv">
          ${rows.map(r=>`<div class="row"><div class="k">${r[0]}</div><div class="v">${r[1]}</div></div>`).join('')}
        </div>
        <details class="rb-sql" open>
          <summary>回滚 SQL（${b.rbsqls.length} 条，点击展开 / 收起）</summary>
          ${sqls}
        </details>
        <div class="rb-steps">
          <b>回滚机制</b>：执行前由服务端强制备份受影响数据并生成反向 SQL；<br>
          执行成功后可「一键回滚」—— 回滚本身生成一张<b>独立工单</b>，走<b>单人快速审批通道</b>（不占用 L1 二级审批名额），<br>
          回滚执行前会再做一次备份，因此<b>回滚也可再回滚</b>；全流程进审计日志。
        </div>
      </div>
    </div>`;
}

/* ============================================================
   5. 一键回滚（弹窗 → 创建回滚工单）
   ============================================================ */
let rbTargetNo=null;

function openRollback(no){
  const t=tickets.find(x=>x.no===no);
  if(!t||!t.backup){toast('该工单没有可用备份，无法回滚','warn');return}
  const exist=tickets.find(x=>x.rollbackOf===no);
  if(exist){toast(`已存在回滚工单 ${exist.no}`,'warn');openTicket(exist.no);return}
  rbTargetNo=no;
  const b=t.backup;
  $('rbBody').innerHTML=`
    <div class="rb-steps" style="margin-top:0">
      <b>回滚将依据执行前快照生成反向 SQL，由服务端执行</b> —— 不在客户端直接改动数据。
    </div>
    <div class="info-list">
      <div class="row"><div class="k">来源工单</div><div class="v"><b class="num">${t.no}</b> · ${t.title}</div></div>
      <div class="row"><div class="k">原变更</div><div class="v">${t.sqls.map(s=>s.type).join('、')} · 可写集合 ${esc(t.blast||'—')} · ${esc(t.reason||'')}</div></div>
      <div class="row"><div class="k">备份快照</div><div class="v"><span class="num">${b.id}</span> · ${b.modeText} · ${b.rows?b.rows.toLocaleString()+' 行':b.size}</div></div>
      <div class="row"><div class="k">保留截止</div><div class="v">${b.keepUntil}（超过该时间快照自动清理，回滚按钮失效）</div></div>
      <div class="row"><div class="k">回滚 SQL</div><div class="v">${b.rbsqls.length} 条：${b.rbsqls.map(r=>esc(r.label||r.type)).join('、')}</div></div>
    </div>
    <div class="rb-steps">
      <b>审批通道</b>：回滚工单走<b>低门槛单人快速审批</b> —— 1 名审核人确认即可执行，不占用 L1 二级审批名额。<br>
      <b>回滚也是一次变更</b>：同样进审计日志、同样在执行前再做一次备份（可再次回滚），执行失败按工单流程处理。
    </div>`;
  openModal('mRollback');
}

function confirmRollback(){
  const no=rbTargetNo;
  closeModal('mRollback');
  const src=tickets.find(x=>x.no===no);
  if(!src||!src.backup){toast('备份已失效，无法回滚','warn');return}
  const nt=makeRollbackTicket(src,curUser.name);
  tickets.unshift(nt);
  pushAudit(curUser.name,curUser.dept,'ROLLBACK',src.ds,
    `发起回滚 ${nt.no}（来源工单 ${src.no} · 依据快照 ${src.backup.id} · ${src.backup.rbsqls.length} 条反向 SQL）`,'SERVER');
  toast(`回滚工单 ${nt.no} 已创建 · 走单人快速审批通道`);
  go('detail');renderDetail(nt.no);applyRole();
}

/* ============================================================
   6. 演示数据补齐
   —— 真实系统中备份由服务端在执行瞬间生成；此处为「已成功」的工单补上快照，
      并预置一条回滚工单，用于演示「一键回滚 → 低门槛审批通道」链路。
============================================================ */
(function seedRollback(){
  tickets.filter(t=>t.status==='SUCCESS'&&!t.backup).forEach(t=>{
    const b=genBackup(t);
    t.backup=b;
    const i=t.flow.findIndex(f=>f.a==='执行成功');
    const entry={t:i>=0?t.flow[i].t:nowStamp(),u:'系统',a:'执行前备份完成',cls:'t-blue',
      note:`${b.modeText} · 快照 ${b.id} · 备份 ${b.rows.toLocaleString()} 行 · 耗时 ${b.dur} · 保留至 ${b.keepUntil} · 已生成 ${b.rbsqls.length} 条回滚 SQL`};
    if(i>=0)t.flow.splice(i,0,entry);else t.flow.push(entry);
    b.createdAt=entry.t;
  });
  /* 预置回滚工单：来源为一条 L3 免审成功的工单 */
  const src=tickets.find(t=>t.no==='T202610220003');
  if(src&&src.backup&&!tickets.some(t=>t.rollbackOf===src.no)){
    const nt=makeRollbackTicket(src,'张三','10-26 15:10');
    tickets.unshift(nt);
    pushAudit('张三','开发部','ROLLBACK',src.ds,
      `发起回滚 ${nt.no}（来源工单 ${src.no} · 依据快照 ${src.backup.id} · ${src.backup.rbsqls.length} 条反向 SQL）`,'SERVER','10-26 15:10:22');
  }
})();
