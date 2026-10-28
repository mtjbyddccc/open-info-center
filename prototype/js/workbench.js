/* ============================================================
   workbench.js · SQL 工作台
   对象树 / 多标签编辑器 / 执行（直连模拟）/ 变更拦截 / 结果集
   依赖：data.js utils.js editor.js（wbEd 由 app.js 注入）
============================================================ */

let wbEd=null;   /* 编辑器实例，app.js 初始化 */

/* ---------- 多标签 ---------- */
const wbTabs=[
  {name:'查询 1',sql:DEMOS.select},
  {name:'查询 2',sql:"EXPLAIN SELECT * FROM t_order WHERE status = 'PENDING_PAY';"},
];
let wbCur=0;

function renderWbTabs(){
  $('wbTabs').innerHTML=wbTabs.map((t,i)=>
    `<div class="ed-tab ${i===wbCur?'on':''}" onclick="switchTab(${i})">${t.name}<span class="x" onclick="event.stopPropagation();closeTab(${i})">×</span></div>`
  ).join('');
}
function switchTab(i){wbCur=i;wbEd.set(wbTabs[i].sql);renderWbTabs();updateStmtLit();}
function closeTab(i){
  if(wbTabs.length<=1)return toast('至少保留一个标签页','warn');
  wbTabs.splice(i,1);wbCur=0;wbEd.set(wbTabs[0].sql);renderWbTabs();updateStmtLit();
}
function syncTabSql(){wbTabs[wbCur].sql=wbEd.get();}
function loadDemo(k){
  /* L3 直连演示：自动把工作台切到 dev-order-db（L3 开发测试库） */
  if(k==='devwrite'){
    const s=$('wbDs');
    const opt=[...s.options].find(o=>o.value.startsWith('dev-order-db'));
    if(opt)s.value=opt.value;
    curDs='dev-order-db';renderTree();
  }
  wbEd.set(DEMOS[k]);syncTabSql();updateStmtLit();
}

/* ---------- 语句识别指示条（含授权等级 / 可写集合 / 命中授权） ---------- */
function updateStmtLit(){
  const st=classify(wbEd.get());
  const lit=$('stmtLit'),lv=$('stmtLv');
  if(!st.length){lit.className='lit';lit.textContent='—';lv.innerHTML='';return}
  const writes=st.filter(s=>!s.readonly);
  if(writes.length===0){
    lit.className='lit ok';lit.innerHTML=`✔ 查询语句（${st.length} 条，可直连执行）`;
    lv.innerHTML='';return;
  }
  /* L3 开发测试库：写操作允许客户端直连执行（不过工单、不经服务端，仅记录操作日志） */
  if(dsDirectWrite(curDs)){
    lit.className='lit ok';lit.innerHTML=`✔ 变更语句（${writes.map(w=>w.type).join(' / ')}）· L3 ${DS_TIER[curDs].name}可直连执行`;
  }else{
    lit.className='lit bad';lit.innerHTML=`✘ 变更语句（${writes.map(w=>w.type).join(' / ')}，将被拦截）`;
  }
  const a=assess(wbEd.get());
  const one=a.stmts.find(x=>!x.readonly);
  const g=matchGrant(one,curUser.name,curDs);
  lv.innerHTML=`<span class="g-lv ${one.level}">${LEVEL[one.level].t.split(' ')[0]}<i>可写集合 ${esc(one.blast)}</i></span>`+
    (dsDirectWrite(curDs)
      ?` <span style="color:var(--amber)">· 直连执行 · 仅记录操作日志</span>`
      :(g?` <span style="color:#5ec894">· 命中授权 ${g.id}${g.autoApprove?'（免审）':''}</span>`:' <span style="color:#8b93a1">· 未命中授权</span>'));
}

/* ---------- 执行 ---------- */
function runSQL(){
  syncTabSql();
  const st=classify(wbEd.get());
  if(!st.length)return toast('请输入 SQL','warn');
  const writes=st.filter(s=>!s.readonly);
  /* L3 开发测试库：写操作允许直连执行（不过工单、不经服务端，仅记录操作日志） */
  if(writes.length&&dsDirectWrite(curDs)){pushHistory(st,'直连执行');directRun(st,writes);return}
  pushHistory(st,writes.length>0?'已拦截':'成功');
  if(writes.length){showBlock(st,writes);return}   /* 变更拦截（L1/L2 生产库） */
  switchRes('result');
  $('resBody').innerHTML='<div class="loading-cell"><span class="spinner"></span>正在以只读账号直连 prod-order-db 执行…</div>';
  $('resStatus').innerHTML='<span class="dot" style="background:var(--amber)"></span>执行中…';
  setTimeout(()=>{
    renderResultTable();
    $('resStatus').innerHTML=`<span class="dot"></span>成功 · ${ORDER_ROWS.length} 行 · 0.32s · prod-order-db 直连（只读账号）<span style="margin-left:auto">首屏 1000 行上限内 · 滚动可续取</span>`;
  },700);
}

/* L3 库直连执行：SQL 台直接展示执行结果，操作仅记录操作日志（客户端上报），不经服务端 */
function directRun(st,writes){
  switchRes('result');
  const dsName=curDs;
  $('resBody').innerHTML=`<div class="loading-cell"><span class="spinner"></span>正在直连 ${dsName}（L3 ${DS_TIER[dsName].name} · 读写账号）执行变更…</div>`;
  $('resStatus').innerHTML='<span class="dot" style="background:var(--amber)"></span>执行中…';
  setTimeout(()=>{
    const a=assess(wbEd.get());
    const one=a.stmts.find(x=>!x.readonly);
    const rows=one&&one.est!=null?one.est:1;
    $('resBody').innerHTML=`<div class="msg-log">${
      writes.map((s,i)=>`<span class="t">[${nowStamp()}]</span> <b style="color:var(--green)">[${dsName} · L3 直连]</b> #${i+1} ${s.type} 执行完成 · 影响 ${rows} 行 · 0.1${i+2}s`
      ).join('\n')}
<span class="t">[${nowStamp()}]</span> 本库为 L3 ${DS_TIER[dsName].name}：不进入工单流程、不经服务端执行器
<span class="t">[${nowStamp()}]</span> 操作日志已写入本地 outbox · 异步上报审计（仅留痕，不拦截）</div>`;
    $('resStatus').innerHTML=`<span class="dot"></span>成功 · ${writes.length} 条变更 · 直连 ${dsName}（L3 · 读写账号）<span style="margin-left:auto;color:var(--amber)">已记录操作日志（客户端上报）</span>`;
    pushAudit(curUser.name,curUser.dept,'DIRECT',dsName,
      `${String(wbEd.get()).replace(/--[^\n]*/g,'').replace(/\s+/g,' ').trim().slice(0,90)}…（L3 库直连执行 · 影响 ${rows} 行 · 未经服务端）`,'CLIENT');
    toast('L3 开发测试库 · 变更已直连执行，仅记录操作日志');
  },700);
}
function renderResultTable(){
  $('resBody').innerHTML=`<table class="table"><thead><tr>${ORDER_COLS.map(c=>`<th>${c}</th>`).join('')}</tr></thead><tbody>${
    ORDER_ROWS.map(r=>`<tr>${r.map((v,i)=>`<td class="${i<2||i===4?'num':''}">${v}</td>`).join('')}</tr>`).join('')
  }</tbody></table>`;
}

/* 变更拦截弹窗 */
function showBlock(st,writes){
  $('blkTotal').textContent=st.length;
  $('blkWrite').textContent=writes.length;
  $('blkList').innerHTML=st.map(s=>`<div class="li">${
    s.readonly?badge({t:s.type,c:'green'}):badge({t:s.type,c:'red'})
  }<code>${esc(s.sql.replace(/\s+/g,' ').slice(0,90))}</code>${
    s.readonly?'':'<span style="color:var(--red);font-size:11px;flex:none">禁止直连执行</span>'
  }</div>`).join('');

  /* 可写集合分析 + 命中授权（服务端 AST 判定，不按文本匹配） */
  const a=assess(wbEd.get());
  const one=a.stmts.find(x=>!x.readonly);
  $('blkScope').innerHTML=one?blastBox(one):'';
  $('blkHit').innerHTML=one?hitStrip(one,curUser.name,curDs):'';

  openModal('mBlock');
}
function blockToTicket(){
  closeModal('mBlock');
  go('newticket');
  ntEd.set(wbEd.get());
  const t=$('ntTitle');
  t.value='【来自工作台拦截】'+(t.value.replace('【来自工作台拦截】','')||'变更申请');
  toast('SQL 已带入新建工单，请补充信息并提交审核');
}
/* 拦截 → 直接申请该范围的权限（一次授权、多次合规执行） */
function blockToGrant(){
  const sql=wbEd.get();
  closeModal('mBlock');
  go('grantapply');
  gaEd.set(sql);
  initGrantApply();
  const a=assess(sql);
  const one=a.stmts.find(x=>!x.readonly);
  if(one){
    $('gaOp').value=one.type;
    $('gaTable').value=one.table||$('gaTable').value;
  }
  gaRefresh();
  toast('SQL 已带入授权申请 · 请确认可写集合与有效期后提交');
}
function formatSQL(){toast('SQL 已格式化（演示）');}

/* 导出管控（行数阈值 + 敏感表 + 独立审计） */
function doExport(){
  const a=assess(wbEd.get());
  const one=a.stmts.find(x=>x.readonly);
  const table=one&&one.table?one.table:'t_order';
  const cols=one?ORDER_COLS:['order_no','amount'];
  openExportGate(ORDER_ROWS.length,cols,table);
}

/* ---------- 本地查询历史 ---------- */
function pushHistory(st,status){
  const first=st[0]?st[0].sql.replace(/\s+/g,' ').slice(0,60):'';
  queryHist.unshift([nowStamp(),curDs,first,status]);
  if(queryHist.length>30)queryHist.pop();
  $('histCnt').textContent=queryHist.length;
}

/* ---------- 结果区 Tab ---------- */
function switchRes(k){
  document.querySelectorAll('.res-tab').forEach(t=>t.classList.toggle('on',t.dataset.rt===k));
  if(k==='result'){
    renderResultTable();
    $('resStatus').innerHTML='<span class="dot"></span>就绪 · 结果将以只读账号直连目标库执行';
  }
  if(k==='msg'){
    $('resBody').innerHTML=`<div class="msg-log"><span class="t">[10-22 14:31:02]</span> 连接 prod-order-db(10.20.1.11:3306) 成功 · 会话已设 transaction_read_only=1
<span class="t">[10-22 14:31:02]</span> 语句解析：SELECT ×1 → 白名单，放行
<span class="t">[10-22 14:31:03]</span> 执行完成 · 返回 18 行 · 耗时 0.21s
<span class="t">[10-22 14:31:03]</span> 查询日志已写入本地 outbox，稍后批量上报服务端</div>`;
    $('resStatus').innerHTML='<span class="dot"></span>4 条消息';
  }
  if(k==='hist'){
    $('resBody').innerHTML=`<table class="table"><thead><tr><th>时间</th><th>数据源</th><th>SQL</th><th>状态</th></tr></thead><tbody>${
      queryHist.map(h=>`<tr><td class="num">${h[0]}</td><td>${h[1]}</td><td><code style="font:11.5px var(--mono);color:var(--text-2)">${esc(h[2])}</code></td><td>${
        h[3]==='已拦截'?'<span class="badge b-red">已拦截</span>'
        :h[3]==='直连执行'?'<span class="badge b-amber">直连执行 · L3</span>'
        :`<span class="badge b-green">${h[3]}</span>`
      }</td></tr>`).join('')
    }</tbody></table>`;
    $('resStatus').innerHTML=`<span class="dot"></span>本地 SQLite 保存 · 仅本机可见 · 最近 ${queryHist.length} 条`;
  }
}

/* ---------- 对象树（按数据源分级 + 我的授权范围渲染） ---------- */
function renderTree(){
  $('tree').innerHTML=Object.entries(TABLES).map(([ds,tbls])=>{
    const tier=DS_TIER[ds];
    return `
    <div class="ds ${ds===curDs?'cur':''}"><svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><ellipse cx="12" cy="5" rx="8" ry="3"/><path d="M4 5v14c0 1.66 3.58 3 8 3s8-1.34 8-3V5"/></svg>${ds}${tier?` <span class="g-tier t${tier.tier.slice(1)}" title="${tier.name}">${tier.tier}</span>`:''}${ds===curDs?'<span class="cur-mark">当前</span>':''}</div>
    ${tbls.map(t=>{
      /* 该表上我有行范围授权 → 标记「受限」，只能看到授权范围内的行 */
      const g=GRANTS.find(x=>x.status==='APPROVED'&&x.subject===curUser.name&&x.ds===ds&&x.table===t[0]&&x.scopeKind!=='TABLE');
      return `<div class="tbl" onclick="insertTable('${t[0]}')"><svg class="ic" style="width:13px;height:13px" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><rect x="3" y="3" width="18" height="18" rx="2"/><path d="M3 9h18M9 21V9"/></svg>${t[0]}${g?`<span class="g-tier t3" style="margin-left:4px" title="你的行范围授权：${esc(g.scopeDesc)}">受限</span>`:''}<span class="rows">${t[1]} 行</span><span class="st" onclick="event.stopPropagation();showSchema('${t[0]}')">结构</span></div>`;
    }).join('')}`
  }).join('')+
  `<div class="hint">库 / 表 / 字段元数据由客户端用只读账号直连 information_schema 获取<br>点击表名：插入查询 · 悬停点「结构」：查看表结构<br><br><b style="color:var(--text-2)">「受限」</b> = 你在该表上有行范围授权，只能看到授权范围内的行（视图代理 / PG RLS，数据库层强制）<br><b style="color:var(--amber)">L3 库</b> = 开发测试库，写操作可直连执行：不过工单、不经服务端，仅记录操作日志</div>`;
}
function insertTable(t){
  wbEd.set(`SELECT *\nFROM ${t}\nLIMIT 100;`);
  syncTabSql();updateStmtLit();
  toast(`已插入 ${t} 查询`);
}
function showSchema(t){
  $('schemaTitle').textContent=`表结构 · ${t}（prod-order-db / order_center）`;
  $('schemaBody').innerHTML=T_ORDER_SCHEMA.map(r=>
    `<tr><td class="num">${r[0]}</td><td class="num">${r[1]}</td><td>${r[2]}</td><td>${r[3]}</td><td class="num">${r[4]}</td><td style="color:var(--text-2)">${r[5]}</td></tr>`
  ).join('');
  openModal('mSchema');
}
