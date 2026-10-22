/* ============================================================
   tickets.js · 变更工单
   列表（筛选）/ 详情（审批·取消·重新提审·执行模拟）/ 新建（预检）
   依赖：data.js utils.js editor.js router.js
============================================================ */

let ntEd=null;        /* 新建工单编辑器实例，app.js 初始化 */
let tFilter='all';
let curTicketNo=null;

/* ================= 列表 ================= */
function ticketFilter(k){
  tFilter=k;
  document.querySelectorAll('#pg-tickets .tab').forEach(t=>t.classList.toggle('on',t.dataset.ft===k));
  renderTickets();
}
function renderTickets(){
  const fS=$('fStatus').value,fD=$('fDs').value,kw=$('fKw').value.trim();
  /* 下拉选项重建（保持当前选择） */
  $('fStatus').innerHTML='<option value="">全部状态</option>'+Object.keys(ST).map(k=>`<option ${fS===k?'selected':''}>${k}</option>`).join('');
  $('fDs').innerHTML='<option value="">全部数据源</option>'+[...new Set(tickets.map(t=>t.ds))].map(d=>`<option ${fD===d?'selected':''}>${d}</option>`).join('');

  const list=tickets.filter(t=>{
    if(tFilter==='mine'&&t.submitter!==curUser.name)return false;
    if(tFilter==='audit'){if(!['AUDITOR','ADMIN'].includes(curRole)||t.status!=='PENDING')return false}
    if(fS&&t.status!==fS)return false;
    if(fD&&t.ds!==fD)return false;
    if(kw&&!(t.no+t.title+t.submitter).includes(kw))return false;
    return true;
  });
  $('cntAll').textContent=tickets.length;
  $('cntMine').textContent=tickets.filter(t=>t.submitter===curUser.name).length;
  $('cntAudit').textContent=tickets.filter(t=>t.status==='PENDING').length;
  $('pageTotal').textContent=list.length;
  $('ticketBody').innerHTML=list.length?list.map(t=>`<tr class="clickable" onclick="openTicket('${t.no}')">
    <td class="num" style="color:var(--primary)">${t.no}</td>
    <td><b>${t.title}</b></td>
    <td>${t.ds}</td>
    <td>${t.submitter}</td>
    <td><span class="badge b-gray">${t.sqls.length} 条 · ${t.sqls[0].type}</span></td>
    <td>${badge(RISK[t.risk])}</td>
    <td>${badge(ST[t.status])}</td>
    <td class="num">${t.createdAt}</td>
    <td>${t.auditor}</td>
    <td><button class="btn btn-sm">详情</button></td></tr>`).join('')
   :'<tr><td colspan="10" style="text-align:center;color:var(--text-3);padding:30px">暂无符合条件的工单</td></tr>';
  applyRole();
}

/* ================= 详情 ================= */
function openTicket(no){go('detail');renderDetail(no);}

function renderDetail(no){
  const t=tickets.find(x=>x.no===no);if(!t)return;
  curTicketNo=no;
  const canAudit=['AUDITOR','ADMIN'].includes(curRole);
  const isMine=t.submitter===curUser.name;

  /* 操作按钮（按状态与角色） */
  let actions='';
  if(t.status==='PENDING'&&canAudit)actions+=`<button class="btn btn-primary" onclick="openApprove('${no}')">审批（通过 / 驳回）</button>`;
  if(['PENDING','APPROVED'].includes(t.status)&&isMine)actions+=`<button class="btn" onclick="cancelTicket('${no}')">取消工单</button>`;
  if(t.status==='APPROVED'&&(isMine||canAudit))actions+=`<button class="btn" onclick="simulateExec('${no}')">⚡ 演示：触发执行</button>`;
  if(t.status==='FAILED'&&isMine)actions+=`<button class="btn btn-primary" onclick="resubmit('${no}')">修正后重新提审</button>`;

  /* 危险项 */
  const riskLines=t.risks.length
    ?t.risks.map(r=>`<div class="risk-line risk-${(r==='R1'||r==='R2')?'HIGH':'MID'}"><b style="flex:none">${r}</b><span>${RISK_TXT[r]}</span></div>`).join('')
    :'<div class="risk-line risk-LOW"><b style="flex:none">✓</b><span>未触发危险规则</span></div>';

  /* 执行结果卡 */
  const execCard=['EXECUTING','SUCCESS','FAILED'].includes(t.status)?`
    <div class="card"><div class="card-title">执行结果<span class="sub">服务端 Executor · 变更账号 · 同数据源串行</span></div>
    <div class="card-body">
      ${t.sqls.map((s,i)=>{
        const e=s.exec;if(!e)return'';
        const st=e.status==='SUCCESS'?'<span class="badge b-green">成功</span>'
               :e.status==='FAILED'?'<span class="badge b-red">失败</span>'
               :e.status==='RUN'?'<span class="badge b-purple">执行中…</span>'
               :'<span class="badge b-gray">排队中</span>';
        return `<div style="display:flex;gap:10px;align-items:center;padding:7px 0;border-bottom:1px dashed var(--border);font-size:12.5px">
          <span style="color:var(--text-3)">#${i+1} ${s.type}</span>${st}
          <span style="margin-left:auto;color:var(--text-3)" class="num">${e.rows!=null?`影响 ${e.rows.toLocaleString()} 行`:e.dur?`耗时 ${e.dur}`:''}</span>
          ${e.err?`<span style="color:var(--red)">${esc(e.err)}</span>`:''}</div>`;
      }).join('')}
      ${t.status==='EXECUTING'?'<div style="padding:8px 0;color:var(--text-3);font-size:12px"><span class="spinner"></span>正在执行 · 纯 DML 单事务，任一条失败整体回滚</div>':''}
    </div></div>`:'';

  $('detailWrap').innerHTML=`
    <span class="back-link" onclick="go('tickets')">← 返回工单列表</span>
    <div class="d-head">
      <div>
        <div class="no">${t.no} · 创建于 2026-${t.createdAt}</div>
        <h3>${t.title} &nbsp;${badge(ST[t.status])} ${badge(RISK[t.risk])}</h3>
        <div class="meta"><span>数据源：<b>${t.ds}</b></span><span>提交人：${t.submitter}</span><span>审核人：${t.auditor}</span><span>期望执行：${t.expect}</span></div>
      </div>
      <div class="actions">${actions}</div>
    </div>
    <div class="d-grid">
      <div class="l">
        <div class="card"><div class="card-title">SQL 明细<span class="sub">${t.sqls.length} 条语句 · 服务端已重新解析预检</span></div>
          <div class="card-body">${t.sqls.map((s,i)=>`
            <div class="sql-item">
              <div class="hd"><b style="color:var(--text)">#${i+1}</b>${
                badge({t:s.type,c:['UPDATE','DELETE','INSERT','ALTER','DROP','TRUNCATE','CREATE','RENAME'].includes(s.type)?'red':'green'})
              }<span style="margin-left:auto;color:var(--text-3)">预估影响：${s.est}</span></div>
              <pre>${esc(s.text)}</pre>
            </div>`).join('')}
          </div>
        </div>
        ${execCard}
      </div>
      <div class="r">
        <div class="card"><div class="card-title">危险项预检</div><div class="card-body">${riskLines}
          <div style="color:var(--text-3);font-size:11.5px;margin-top:8px">规则 R1–R5 内置，阈值由管理员配置；影响行数为 EXPLAIN 预估值，仅作审批参考。</div></div></div>
        <div class="card"><div class="card-title">变更原因</div><div class="card-body" style="color:var(--text-2)">${t.reason}</div></div>
        <div class="card"><div class="card-title">流转记录<span class="sub">每次流转写 ticket_flow</span></div><div class="card-body"><div class="timeline">
          ${t.flow.map(f=>`<div class="tl-item ${f.cls||''}"><div class="tl-dot"></div><div class="tl-body"><b>${f.a}</b> · ${f.u} <span class="t">${f.t}</span>${f.note?`<div class="note">${f.note}</div>`:''}</div></div>`).join('')}
        </div></div></div>
      </div>
    </div>`;
}

/* ---------- 审批 / 取消 / 重新提审 ---------- */
function openApprove(no){
  $('apOpinion').value='';
  $('apTitle').textContent=`审批工单 ${no}`;
  openModal('mApprove');
}
function doApprove(to){
  const op=$('apOpinion').value.trim();
  if(!op)return toast('请填写审批意见','warn');
  closeModal('mApprove');
  const t=tickets.find(x=>x.no===curTicketNo);
  t.status=to;
  t.flow.push({t:nowStamp(),u:curUser.name,a:to==='APPROVED'?'审批通过':'审批驳回',cls:to==='APPROVED'?'t-green':'t-red',note:op});
  toast(to==='APPROVED'?'已通过 · 工单进入执行队列，已企微通知提交人':'已驳回（终态），已企微通知提交人');
  renderDetail(t.no);applyRole();
}
function cancelTicket(no){
  const t=tickets.find(x=>x.no===no);
  t.status='CANCELED';
  t.flow.push({t:nowStamp(),u:curUser.name,a:'取消工单',cls:'t-gray',note:'提交人主动取消'});
  toast('工单已取消');renderDetail(no);applyRole();
}
function resubmit(no){
  const t=tickets.find(x=>x.no===no);
  t.status='PENDING';
  t.flow.push({t:nowStamp(),u:curUser.name,a:'重新提审',cls:'',note:'已修正后重新提交审核'});
  toast('已重新提审，等待审核人处理');renderDetail(no);applyRole();
}

/* ---------- 执行模拟（演示闭环） ---------- */
function simulateExec(no){
  const t=tickets.find(x=>x.no===no);
  t.status='EXECUTING';
  t.sqls.forEach((s,i)=>s.exec={status:i===0?'RUN':'WAIT',rows:null});
  t.flow.push({t:nowStamp(),u:'系统',a:'开始执行',cls:'t-gray',note:'Executor 取出队列 · 变更账号连接 · 开始逐条执行'});
  renderDetail(no);
  setTimeout(()=>{
    t.status='SUCCESS';
    t.sqls.forEach(s=>s.exec={status:'SUCCESS',rows:s.est==='DDL'?null:(parseInt(String(s.est).replace(/[^\d]/g,''))||8),dur:'0.4s'});
    t.flow.push({t:nowStamp(),u:'系统',a:'执行成功',cls:'t-green',note:'已回填影响行数 · 企微通知提交人与审核人'});
    renderDetail(no);applyRole();
    toast('执行成功 · 影响行数已回填 · 双方已收到企微通知');
  },1600);
}

/* ================= 新建工单 ================= */
let __ntRisk='LOW',__ntHits=[],__ntWrites=0;

function runPrecheck(){
  const st=classify(ntEd.get());
  if(!st.length){$('precheckBody').innerHTML='<div style="color:var(--red);padding:14px 0;text-align:center">请先填写 SQL</div>';return}
  const writes=st.filter(s=>!s.readonly);
  const hits=[];
  st.forEach(s=>{
    if(['UPDATE','DELETE'].includes(s.type)&&!/\bWHERE\b/i.test(s.sql))hits.push(['err','R1',RISK_TXT.R1]);
    if(['DROP','TRUNCATE'].includes(s.type))hits.push(['err','R2',RISK_TXT.R2]);
    if(/DROP\s+COLUMN|MODIFY\s+COLUMN|CHANGE\s+COLUMN/i.test(s.sql))hits.push(['warn','R5',RISK_TXT.R5]);
    if(['UPDATE','DELETE'].includes(s.type)&&/\bWHERE\b/i.test(s.sql))hits.push(['ok','R3','影响行数预估 ~1,240 行（未超阈值 10,000）']);
  });
  if(st.length>10)hits.push(['warn','R4',RISK_TXT.R4]);
  __ntRisk=hits.some(h=>h[1]==='R1'||h[1]==='R2')?'HIGH':(writes.length||hits.some(h=>h[0]==='warn'))?'MID':'LOW';
  __ntHits=hits;__ntWrites=writes.length;
  $('precheckBody').innerHTML=`
    <div class="item ${writes.length===0?'ok':'err'}">${writes.length===0?'✓':'✗'} <div><b>语法校验</b>：${st.length} 条语句解析通过（服务端 tidb-parser 重新解析，不信任客户端结论）</div></div>
    <div class="item ${writes.length?'warn':'ok'}">▣ <div><b>语句清单</b>：<br>${st.map(s=>
      `${badge({t:s.type,c:s.readonly?'green':'red'})} <span style="font:11px var(--mono);color:var(--text-3)">${esc(s.sql.replace(/\s+/g,' ').slice(0,46))}…</span><br>`).join('')}</div></div>
    ${hits.map(h=>`<div class="item ${h[0]}">${h[0]==='ok'?'✓':h[0]==='err'?'✗':'!'} <div><b>${h[1]}</b> · ${h[2]}</div></div>`).join('')||'<div class="item ok">✓ <div>未触发危险规则</div></div>'}
    <div class="item ${__ntRisk==='HIGH'?'err':__ntRisk==='MID'?'warn':'ok'}">⚑ <div><b>综合风险等级：${badge(RISK[__ntRisk])}</b>　${__ntRisk==='HIGH'?'提交时将要求二次确认，审核人会重点核查':''}</div></div>`;
}
function submitTicket(){
  runPrecheck();
  if(__ntRisk==='HIGH'){
    $('cfBody').innerHTML=`本工单包含<b style="color:var(--red)">高危操作</b>：<br>${
      __ntHits.filter(h=>h[0]!=='ok').map(h=>`· <b>${h[1]}</b> ${h[2]}`).join('<br>')
    }<br><br>确认要提交审核吗？`;
    openModal('mConfirm');return;
  }
  doSubmitTicket();
}
function doSubmitTicket(){
  const seq=100+tickets.filter(t=>t.no.startsWith('T20261022')).length;
  const no='T20261022'+String(seq).padStart(4,'0');
  const st=classify(ntEd.get());
  tickets.unshift({
    no,title:$('ntTitle').value||'（未命名）',
    ds:$('ntDs').value.split(' / ')[0],submitter:curUser.name,
    risk:__ntRisk,status:'PENDING',createdAt:nowStamp(),auditor:'李四',
    reason:$('ntReason').value,expect:'审核通过后立即执行',
    risks:__ntHits.filter(h=>h[0]!=='ok').map(h=>h[1]),
    sqls:st.map(s=>({type:s.type,est:s.readonly?'只读':'~1,240',text:s.sql+';'})),
    flow:[{t:nowStamp(),u:curUser.name,a:'提交工单',cls:'',note:'服务端预检完成 · 风险等级：'+RISK[__ntRisk].t}],
  });
  toast('工单已提交 · 已通过企微通知审核人李四');
  go('tickets');ticketFilter('all');
}
