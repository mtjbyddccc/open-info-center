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
function loadDemo(k){wbEd.set(DEMOS[k]);syncTabSql();updateStmtLit();}

/* ---------- 语句识别指示条 ---------- */
function updateStmtLit(){
  const st=classify(wbEd.get());
  const lit=$('stmtLit');
  if(!st.length){lit.className='lit';lit.textContent='—';return}
  const writes=st.filter(s=>!s.readonly);
  if(writes.length===0){lit.className='lit ok';lit.innerHTML=`✔ 查询语句（${st.length} 条，可直连执行）`;}
  else{lit.className='lit bad';lit.innerHTML=`✘ 变更语句（${writes.map(w=>w.type).join(' / ')}，将被拦截）`;}
}

/* ---------- 执行 ---------- */
function runSQL(){
  syncTabSql();
  const st=classify(wbEd.get());
  if(!st.length)return toast('请输入 SQL','warn');
  const writes=st.filter(s=>!s.readonly);
  pushHistory(st,writes.length>0);
  if(writes.length){showBlock(st,writes);return}   /* 变更拦截 */
  switchRes('result');
  $('resBody').innerHTML='<div class="loading-cell"><span class="spinner"></span>正在以只读账号直连 prod-order-db 执行…</div>';
  $('resStatus').innerHTML='<span class="dot" style="background:var(--amber)"></span>执行中…';
  setTimeout(()=>{
    renderResultTable();
    $('resStatus').innerHTML=`<span class="dot"></span>成功 · ${ORDER_ROWS.length} 行 · 0.32s · prod-order-db 直连（只读账号）<span style="margin-left:auto">首屏 1000 行上限内 · 滚动可续取</span>`;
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
function formatSQL(){toast('SQL 已格式化（演示）');}

/* ---------- 本地查询历史 ---------- */
function pushHistory(st,isWrite){
  const first=st[0]?st[0].sql.replace(/\s+/g,' ').slice(0,60):'';
  queryHist.unshift([nowStamp(),'prod-order-db',first,isWrite?'已拦截':'成功']);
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
        h[3]==='已拦截'?'<span class="badge b-red">已拦截</span>':`<span class="badge b-green">${h[3]}</span>`
      }</td></tr>`).join('')
    }</tbody></table>`;
    $('resStatus').innerHTML=`<span class="dot"></span>本地 SQLite 保存 · 仅本机可见 · 最近 ${queryHist.length} 条`;
  }
}

/* ---------- 对象树 ---------- */
function renderTree(){
  $('tree').innerHTML=Object.entries(TABLES).map(([ds,tbls])=>`
    <div class="ds"><svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><ellipse cx="12" cy="5" rx="8" ry="3"/><path d="M4 5v14c0 1.66 3.58 3 8 3s8-1.34 8-3V5"/></svg>${ds}</div>
    ${tbls.map(t=>`<div class="tbl" onclick="insertTable('${t[0]}')"><svg class="ic" style="width:13px;height:13px" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><rect x="3" y="3" width="18" height="18" rx="2"/><path d="M3 9h18M9 21V9"/></svg>${t[0]}<span class="rows">${t[1]} 行</span><span class="st" onclick="event.stopPropagation();showSchema('${t[0]}')">结构</span></div>`).join('')}`
  ).join('')+
  `<div class="hint">库 / 表 / 字段元数据由客户端用只读账号直连 information_schema 获取<br>点击表名：插入查询 · 悬停点「结构」：查看表结构</div>`;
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
