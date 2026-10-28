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
    /* 待我审核 = 我是该工单被选中的审核人之一，且尚未审批 */
    if(tFilter==='audit'){
      if(!['AUDITOR','ADMIN'].includes(curRole))return false;
      if(t.status!=='PENDING')return false;
      if(!tkAuditors(t).includes(curUser.name))return false;
      if((t.approvals||{})[curUser.name])return false;
    }
    if(fS&&t.status!==fS)return false;
    if(fD&&t.ds!==fD)return false;
    if(kw&&!(t.no+t.title+t.submitter).includes(kw))return false;
    return true;
  });
  const myAuditCnt=t=>t.status==='PENDING'&&tkAuditors(t).includes(curUser.name)&&!(t.approvals||{})[curUser.name];
  $('cntAll').textContent=tickets.length;
  $('cntMine').textContent=tickets.filter(t=>t.submitter===curUser.name).length;
  $('cntAudit').textContent=tickets.filter(myAuditCnt).length;
  $('pageTotal').textContent=list.length;
  $('ticketBody').innerHTML=list.length?list.map(t=>{
    const co=tkAuditors(t),ap=t.approvals||{},done=co.filter(n=>ap[n]).length;
    const auditorCell=co.length>1
      ?`<div style="display:flex;flex-wrap:wrap;gap:3px">${co.map(n=>ap[n]
          ?`<span class="badge b-${ap[n].r==='ok'?'green':'red'}">${n} ${ap[n].r==='ok'?'✓':'✗'}</span>`
          :`<span class="badge b-gray">${n} …</span>`).join('')}</div>
        <span style="font-size:11px;color:var(--text-3)">会签 ${done}/${co.length}</span>`
      :(co[0]||'—');
    return `<tr class="clickable" onclick="openTicket('${t.no}')">
    <td class="num" style="color:var(--primary)">${t.no}</td>
    <td><b>${t.title}</b>${t.kind==='ROLLBACK'?' <span class="badge b-amber">回滚</span>':''}${t.autoApproved?' <span class="badge b-green">免审</span>':''}${
      t.rollbackOf?`<div style="color:var(--text-3);font-size:11.5px">来源工单 ${t.rollbackOf}</div>`:''}</td>
    <td>${t.ds}</td>
    <td>${t.submitter}</td>
    <td><span class="badge b-gray">${t.sqls.length} 条 · ${t.sqls[0].type}</span></td>
    <td class="scope-cell">${t.blast?esc(t.blast):'—'}${t.grantId?`<span class="sq">命中 ${t.grantId}</span>`:''}</td>
    <td>${t.level?`<span class="g-lv ${t.level}">${LEVEL[t.level].t.split(' ')[0]}<i>${LEVEL[t.level].t.split(' ')[1]}</i></span>`:'—'}</td>
    <td>${badge(RISK[t.risk])}</td>
    <td>${badge(ST[t.status])}</td>
    <td class="num">${t.createdAt}</td>
    <td>${auditorCell}</td>
    <td><button class="btn btn-sm">详情</button></td></tr>`}).join('')
   :'<tr><td colspan="12" style="text-align:center;color:var(--text-3);padding:30px">暂无符合条件的工单</td></tr>';
  applyRole();
}

/* ================= 详情 ================= */
function openTicket(no){go('detail');renderDetail(no);}

function renderDetail(no){
  const t=tickets.find(x=>x.no===no);if(!t)return;
  curTicketNo=no;
  const canAudit=['AUDITOR','ADMIN'].includes(curRole);
  const isMine=t.submitter===curUser.name;
  const co=tkAuditors(t),ap=t.approvals||{};
  const done=co.filter(n=>ap[n]).length;
  /* 轮到我审 = 待审核 & 我是被选中的审核人之一 & 我还没审过 */
  const myTurn=t.status==='PENDING'&&co.includes(curUser.name)&&!ap[curUser.name];

  /* 操作按钮（按状态与角色） */
  let actions='';
  if(myTurn)actions+=`<button class="btn btn-primary" onclick="openApprove('${no}')">审批（通过 / 驳回）</button>`;
  if(['PENDING','APPROVED'].includes(t.status)&&isMine)actions+=`<button class="btn" onclick="cancelTicket('${no}')">取消工单</button>`;
  /* 审核全部通过后：只有提交人能点击执行（需求：提交人手动触发） */
  if(t.status==='APPROVED'&&isMine)actions+=`<button class="btn btn-primary" onclick="simulateExec('${no}')">▶ 立即执行</button>`;
  if(t.status==='FAILED'&&isMine)actions+=`<button class="btn btn-primary" onclick="resubmit('${no}')">修正后重新提审</button>`;
  /* FR-4.16 一键回滚：执行成功且有备份快照时可发起 */
  if(t.status==='SUCCESS'&&t.backup&&(isMine||canAudit)){
    const exist=tickets.find(x=>x.rollbackOf===no);
    actions+=exist
      ?`<button class="btn" onclick="openTicket('${exist.no}')">↩ 已发起回滚 ${exist.no}</button>`
      :`<button class="btn btn-primary" onclick="openRollback('${no}')">↩ 一键回滚</button>`;
  }

  /* 危险项（规则分三级：硬阻断 / 强管控 / 提示） */
  const riskLines=t.risks.length
    ?t.risks.map(r=>{
        const sev=RISK_SEV[r]||'warn';
        const cls=sev==='err'?'HIGH':sev==='warn'?'MID':'LOW';
        return `<div class="risk-line risk-${cls}"><b style="flex:none">${r}</b><span>${RISK_TXT[r]||''}<br><span style="opacity:.75;font-size:11.5px">${SEV_TXT[sev]}</span></span></div>`;
      }).join('')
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

  /* 回滚工单横幅（FR-4.16：回滚走独立的低门槛审批通道） */
  const rbBanner=t.kind==='ROLLBACK'?`<div class="rb-banner"><span class="ic">↩</span><div>
    本工单由「一键回滚」生成 · 来源工单 <b>${t.rollbackOf}</b> · 走<b>回滚快速审批通道</b>（单人审批即可执行，不占用 L1 二级审批名额）·
    回滚执行前同样会再做一次备份，因此<b>回滚也可再回滚</b>；全流程进审计日志。</div></div>`:'';

  /* 待执行横幅：审核已全部通过，等待提交人点击执行（不再自动执行） */
  const waitBanner=t.status==='APPROVED'?`<div class="rb-banner" style="border-color:rgba(59,130,246,.45);background:rgba(59,130,246,.06)">
    <span class="ic" style="color:var(--blue)">▶</span><div>审核已全部通过${co.length>1?`（会签 ${done}/${co.length}）`:''} · 工单<b>不会自动执行</b>，等待提交人 <b>${t.submitter}</b> 在客户端点击「立即执行」；执行仍由服务端变更账号完成（同数据源串行），并全程留痕。${!isMine&&canAudit?'<br>你非本工单提交人，无法代为执行。':''}</div></div>`:'';

  /* 会签进度卡：每个审核人独立审批状态与意见 */
  const signCard=(!t.autoApproved&&co.length)?`<div class="card"><div class="card-title">会签进度<span class="sub">${done}/${co.length} 已审 · 多人须全部通过</span></div><div class="card-body">
    ${co.map(n=>{const a=ap[n];return `<div style="display:flex;flex-wrap:wrap;gap:8px;align-items:center;padding:7px 0;border-bottom:1px dashed var(--border);font-size:12.5px">
      <b style="flex:none">${n}</b>
      ${a?(a.r==='ok'?'<span class="badge b-green">已通过</span>':'<span class="badge b-red">已驳回</span>'):(t.status==='PENDING'?'<span class="badge b-gray">待审批</span>':'<span class="badge b-gray">未审批</span>')}
      ${a&&a.at?`<span style="color:var(--text-3)" class="num">${a.at}</span>`:''}
      ${a&&a.note?`<div style="flex-basis:100%;color:var(--text-2);font-size:11.5px">“${esc(a.note)}”</div>`:''}
    </div>`}).join('')}
    <div style="font-size:11.5px;color:var(--text-3);line-height:1.7;margin-top:6px">提交人提单时从数据源可选审核人中选择了 ${co.length} 位：${co.length>1?'<b>会签</b> —— 须全部通过才进入「待执行」，任一驳回即终态':'单人审批'}。全部通过后由提交人点击执行。</div>
  </div></div>`:'';

  $('detailWrap').innerHTML=`
    <span class="back-link" onclick="go('tickets')">← 返回工单列表</span>
    ${rbBanner}
    ${waitBanner}
    <div class="d-head">
      <div>
        <div class="no">${t.no} · 创建于 2026-${t.createdAt}</div>
        <h3>${t.title} &nbsp;${badge(ST[t.status])} ${badge(RISK[t.risk])} ${t.level?`<span class="g-lv ${t.level}">${LEVEL[t.level].t}</span>`:''}</h3>
        <div class="meta"><span>数据源：<b>${t.ds}</b></span><span>提交人：${t.submitter}</span><span>审核人：${co.length>1?co.join('、')+'（会签）':(co[0]||'—')}</span><span>期望执行：${t.expect}</span></div>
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
        ${backupCardHTML(t)}
      </div>
      <div class="r">
        <div class="card"><div class="card-title">可写集合<span class="sub">平台保证触及的行集合上界</span></div><div class="card-body">
          ${t.level?blastBox({level:t.level,blast:t.blast,est:null,scope:{label:LEVEL[t.level].desc}}):'<div class="risk-line risk-LOW"><b style="flex:none">—</b><span>旧版本工单未记录可写集合</span></div>'}
          ${t.grantId?`<div class="hit-strip hit" style="margin:0"><span class="ic">✓</span><div>命中授权 <b>${t.grantId}</b> → 跳过人工审批，服务端自动排队执行</div></div>`:''}
          ${t.level?`<div style="font-size:11.5px;color:var(--text-3);line-height:1.7">${
            t.level==='L1'?'L1 级变更须走<b>二级审批</b>，执行前强制备份 + 生成回滚 SQL。'
            :t.level==='L2'?'L2 级变更走<b>一级审批</b>；若已持有覆盖该范围的生效授权，命中后免审自动通过。'
            :'L3 级变更可命中单行级授权，<b>免人工审批</b>；无论是否免审，均由提交人点击执行。'}</div>`:''}
          ${t.backup?`<div style="font-size:11.5px;color:var(--text-3);line-height:1.7;margin-top:6px">已生成执行前备份快照 <b class="num">${t.backup.id}</b>（${t.backup.modeText}）· 可回滚 SQL ${t.backup.rbsqls.length} 条 · 保留至 ${t.backup.keepUntil}</div>`:''}
        </div></div>
        ${signCard}
        <div class="card"><div class="card-title">危险项预检</div><div class="card-body">${riskLines}
          <div style="color:var(--text-3);font-size:11.5px;margin-top:8px;line-height:1.7">规则 R1–R10 内置，分三级：硬阻断 / 强管控 / 提示（仅记录）。阈值由管理员配置；影响行数为 EXPLAIN 预估值，仅作审批参考。</div></div></div>
        <div class="card"><div class="card-title">变更原因</div><div class="card-body" style="color:var(--text-2)">${t.reason}</div></div>
        <div class="card"><div class="card-title">流转记录<span class="sub">每次流转写 ticket_flow</span></div><div class="card-body"><div class="timeline">
          ${t.flow.map(f=>`<div class="tl-item ${f.cls||''}"><div class="tl-dot"></div><div class="tl-body"><b>${f.a}</b> · ${f.u} <span class="t">${f.t}</span>${f.note?`<div class="note">${f.note}</div>`:''}</div></div>`).join('')}
        </div></div></div>
      </div>
    </div>`;
}

/* ---------- 审批（会签）/ 取消 / 重新提审 ---------- */
function openApprove(no){
  const t=tickets.find(x=>x.no===no);if(!t)return;
  const co=tkAuditors(t),ap=t.approvals||{};
  $('apOpinion').value='';
  $('apTitle').textContent=t.kind==='ROLLBACK'?`审批回滚工单 ${no}（快速通道 · 单人审批即可执行）`:`审批工单 ${no}`;
  $('apSign').innerHTML=co.length>1
    ?`<div class="risk-line risk-MID"><b style="flex:none">会签</b><span>本工单由提交人选择了 ${co.length} 位审核人：${co.join('、')}。${
      Object.keys(ap).length?`已审：${Object.entries(ap).map(([n,a])=>`${n}（${a.r==='ok'?'✓ 通过':'✗ 驳回'}）`).join('、')}；`:''
    }你通过后还差 ${co.filter(n=>!ap[n]&&n!==curUser.name).length} 人，全部通过工单才进入「待执行」。</span></div>`
    :`<div class="risk-line risk-LOW"><b style="flex:none">审批</b><span>单人审核模式，你的结论即最终结论；通过后工单进入「待执行」，由提交人点击执行。</span></div>`;
  openModal('mApprove');
}
function doApprove(to){
  const op=$('apOpinion').value.trim();
  if(!op)return toast('请填写审批意见','warn');
  closeModal('mApprove');
  const t=tickets.find(x=>x.no===curTicketNo);if(!t)return;
  if(!t.approvals)t.approvals={};
  /* 记录本审核人的独立意见（会签进度） */
  t.approvals[curUser.name]={r:to==='APPROVED'?'ok':'no',note:op,at:nowStamp()};
  const co=tkAuditors(t);
  if(to==='REJECTED'){
    t.status='REJECTED';
    t.flow.push({t:nowStamp(),u:curUser.name,a:'审批驳回（会签终止）',cls:'t-red',
      note:`${op} · 会签模式下任一审核人驳回，工单即为终态，其余审核人无需再审`});
    toast('已驳回（终态）· 已企微通知提交人');
  }else{
    const left=co.filter(n=>!t.approvals[n]);
    if(left.length){
      t.flow.push({t:nowStamp(),u:curUser.name,a:`审批通过（会签推进 ${co.length-left.length}/${co.length}）`,cls:'t-green',
        note:`${op} · 还差：${left.join('、')}（已企微通知待审审核人）`});
      toast(`已通过 · 会签 ${co.length-left.length}/${co.length} · 等待 ${left.join('、')} 审批`);
    }else{
      t.status='APPROVED';
      t.flow.push({t:nowStamp(),u:curUser.name,a:`审批通过（会签完成 ${co.length}/${co.length}）`,cls:'t-green',
        note:`${op} · 全部审核人已通过`});
      t.flow.push({t:nowStamp(),u:'系统',a:'等待提交人执行',cls:'t-blue',
        note:`已企微通知提交人 ${t.submitter}：审核全部通过，请在客户端点击「立即执行」`});
      toast('全部审核人已通过 · 已企微通知提交人点击执行');
    }
  }
  renderDetail(t.no);applyRole();
}
function cancelTicket(no){
  const t=tickets.find(x=>x.no===no);
  t.status='CANCELED';
  t.flow.push({t:nowStamp(),u:curUser.name,a:'取消工单',cls:'t-gray',note:'提交人主动取消（会签未完成即取消，审批人意见仅留痕）'});
  toast('工单已取消');renderDetail(no);applyRole();
}
function resubmit(no){
  const t=tickets.find(x=>x.no===no);
  t.status='PENDING';
  t.approvals={};
  t.flow.push({t:nowStamp(),u:curUser.name,a:'重新提审',cls:'',note:'已修正后重新提交审核 · 会签进度重置，全部审核人需重新审批'});
  toast('已重新提审，等待审核人处理');renderDetail(no);applyRole();
}

/* ---------- 执行（审核全部通过后，由提交人点击触发；服务端执行器） ---------- */
function simulateExec(no){
  const t=tickets.find(x=>x.no===no);if(!t)return;
  if(t.submitter!==curUser.name)return toast('仅提交人可点击执行','warn');
  t.status='EXECUTING';
  t.flow.push({t:nowStamp(),u:curUser.name,a:'提交人触发执行',cls:'t-blue',
    note:'提交人在客户端点击「立即执行」· 服务端 Executor 取出队列（变更账号 · 同数据源串行）'});
  /* FR-4.13 执行前备份：备份方式由「可写集合等级 + 数据源分级」决定；
     L1 强制备份，备份失败即阻断执行（演示中备份恒成功） */
  const bk=genBackup(t);
  t.backup=bk;
  t.flow.push({t:nowStamp(),u:'系统',a:'执行前备份完成',cls:'t-blue',
    note:`${bk.modeText} · 快照 ${bk.id} · 备份 ${bk.rows.toLocaleString()} 行 · 耗时 ${bk.dur} · 保留至 ${bk.keepUntil} · 已生成 ${bk.rbsqls.length} 条回滚 SQL`});
  pushAudit('系统','平台组','BACKUP',t.ds,
    `工单 ${t.no} 执行前备份完成（${bk.modeText} · 快照 ${bk.id} · ${bk.rows.toLocaleString()} 行）`,'SERVER');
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
let __ntRisk='LOW',__ntHits=[],__ntWrites=0,__ntAssess=null,__ntGrant=null;

/* 工单页当前数据源（与工作台解耦，授权匹配以工单里选的数据源为准） */
function ntDs(){
  const el=$('ntDs');
  return el&&el.value?el.value.split(' / ')[0]:curDs;
}

function runPrecheck(){
  const sql=ntEd.get();
  if(!sql.trim()){$('precheckBody').innerHTML='<div style="color:var(--red);padding:14px 0;text-align:center">请先填写 SQL</div>';return}

  /* 服务端独立 AST 解析（不信任客户端结论） */
  const a=assess(sql);
  __ntAssess=a;
  const one=a.stmts.find(x=>!x.readonly);
  const g=one?matchGrant(one,curUser.name,ntDs()):null;
  __ntGrant=g;

  /* 类型已用色块单列，预览文本去掉开头动词，避免 "UPDATE UPDATE ..." */
  const items=a.stmts.map(s=>{
    const raw=s.sql.replace(/\s+/g,' ').trim().replace(/^[A-Za-z_]+\s+/,'');
    const cut=raw.length>46?raw.slice(0,46)+'…':raw;
    return `
    ${badge({t:s.type,c:s.readonly?'green':'red'})} <span style="font:11px var(--mono);color:var(--text-3)">${esc(cut)}</span>
    ${s.readonly?'':`<br><span style="font-size:11.5px;color:var(--text-2)">可写集合：${esc(s.blast)}</span>`}<br>`;
  }).join('');

  const hits=a.hits.map(h=>`<div class="item ${h.sev==='ok'?'ok':h.sev}">${h.sev==='ok'?'✓':h.sev==='err'?'✗':'!'} <div><b>${h.code}</b> · ${esc(h.text)}</div></div>`).join('');

  const lv=one?one.level:'RO';
  __ntRisk=lv==='L1'?'HIGH':lv==='L2'?'MID':'LOW';
  __ntHits=a.hits.filter(h=>h.sev!=='ok').map(h=>h.code);
  __ntWrites=a.writeCount;

  $('precheckBody').innerHTML=`
    <div class="item ${a.writeCount?'err':'ok'}">${a.writeCount?'✗':'✓'} <div><b>语法校验</b>：${a.stmts.length} 条语句解析通过（服务端 tidb-parser 重新解析，<b>不信任客户端结论</b>）</div></div>
    <div class="item ${a.writeCount?'warn':'ok'}">▣ <div><b>语句清单</b>：<br>${items}</div></div>
    ${one?blastBox(one):''}
    ${one?`<div class="item ${lv==='L1'?'err':lv==='L2'?'warn':'ok'}">⚑ <div><b>预估授权等级</b>：<span class="g-lv ${lv}">${LEVEL[lv].t}</span><br>
      <span style="color:var(--text-2)">${LEVEL_HELP[lv]}</span>
      ${lv==='L1'?'<br><b style="color:var(--red)">L1 须走二级审批</b>':''}</div></div>`:''}
    ${one?hitStrip(one,curUser.name,ntDs()):''}
    ${hits||'<div class="item ok">✓ <div>未触发危险规则</div></div>'}
    <div class="item ${__ntRisk==='HIGH'?'err':__ntRisk==='MID'?'warn':'ok'}">◈ <div><b>综合风险等级：${badge(RISK[__ntRisk])}</b>　${
      __ntRisk==='HIGH'?'提交时将要求二次确认，审核人会重点核查':(__ntRisk==='MID'?'需一级审批':'')}</div></div>`;
}
function submitTicket(){
  runPrecheck();
  if(__ntGrant&&__ntGrant.autoApprove){
    $('cfBody').innerHTML=`<b style="color:var(--green)">该变更命中生效授权 ${__ntGrant.id}</b>（${esc(__ntGrant.scopeDesc)}）<br><br>
      提交后由服务端<b>自动审批</b>（免人工会签），工单进入「待执行」，<b>由你在工单详情点击「立即执行」</b>。<br>
      <span style="color:var(--text-3);font-size:12px">客户端仍不持有写账号 —— 唯一写入口始终在服务端，执行前会做备份与审计。</span>`;
    $('mConfirm').querySelector('.modal-h').textContent='命中授权 · 可免审执行';
    $('mConfirm').querySelector('.modal-f .btn-danger').textContent='确认提交';
    openModal('mConfirm');return;
  }
  if(!collectNtAuditors())return toast('请至少选择一位审核人','warn');
  if(__ntRisk==='HIGH'){
    $('cfBody').innerHTML=`本工单包含<b style="color:var(--red)">高危操作</b>：<br>${
      __ntHits.map(c=>`· <b>${c}</b> ${RISK_TXT[c]||''}`).join('<br>')
    }<br><br>将提交给 <b>${collectNtAuditors().join('、')}</b> 会签（须全部通过，任一驳回即终态）。确认要提交审核吗？`;
    openModal('mConfirm');return;
  }
  doSubmitTicket();
}
/* 建单页：渲染该数据源的可选审核人（来自数据源配置，多选 = 会签） */
function renderNtAuditors(){
  const el=$('ntAuditors');if(!el)return;
  const ds=ntDs();
  const list=DS_AUDITORS[ds]||[];
  const pool=AUDITOR_POOL.filter(a=>list.includes(a.name));
  el.innerHTML=(pool.length?pool:[{name:'李四',dept:'DBA 组',title:'DBA'}]).map(a=>
    `<label style="display:inline-flex;align-items:center;gap:6px;padding:6px 12px;border:1px solid var(--border-2);border-radius:6px;font-size:12.5px;cursor:pointer;background:#fff">
      <input type="checkbox" class="nt-aud" value="${a.name}" checked onchange="ntAuditorChange()">${a.name}
      <span style="color:var(--text-3)">${a.dept} · ${a.title}</span>
    </label>`).join('')+
    `<span style="align-self:center;font-size:11.5px;color:var(--text-3)">已选 <b id="ntAudCnt">${list.length||1}</b> 人 · <span id="ntAudMode">${list.length>1?'会签（全部通过后由你执行）':'单人审批'}</span></span>`;
}
function collectNtAuditors(){
  return [...document.querySelectorAll('.nt-aud:checked')].map(c=>c.value);
}
function ntAuditorChange(){
  const n=document.querySelectorAll('.nt-aud:checked').length;
  const c=$('ntAudCnt');if(c)c.textContent=n;
  const m=$('ntAudMode');
  if(m)m.textContent=n>1?'会签（全部通过后由你执行）':(n===1?'单人审批':'至少选择 1 人');
}
function doSubmitTicket(){
  const seq=100+tickets.filter(t=>t.no.startsWith('T20261022')).length;
  const no='T20261022'+String(seq).padStart(4,'0');
  const a=__ntAssess||assess(ntEd.get());
  const one=a.stmts.find(x=>!x.readonly);
  const auto=!!(__ntGrant&&__ntGrant.autoApprove);
  const picked=auto?[]:collectNtAuditors();
  if(!auto&&!picked.length){toast('请至少选择一位审核人','warn');return}
  tickets.unshift({
    no,title:$('ntTitle').value||'（未命名）',
    ds:$('ntDs').value.split(' / ')[0],submitter:curUser.name,
    risk:__ntRisk,status:auto?'APPROVED':'PENDING',createdAt:nowStamp(),
    auditors:auto?['系统（自动审批）']:picked,approvals:{},
    reason:$('ntReason').value,expect:auto?'命中授权免审，由我点击执行':'审核全部通过后，由我点击执行',
    risks:__ntHits,
    level:one?one.level:'RO',blast:one?one.blast:'—',grantId:__ntGrant?__ntGrant.id:'',autoApproved:auto,
    sqls:a.stmts.map(s=>({type:s.type,est:s.readonly?'只读':(s.est!=null?'~ '+s.est.toLocaleString():s.blast),text:s.sql+';'})),
    flow:[
      {t:nowStamp(),u:curUser.name,a:'提交工单',cls:'',note:`服务端预检完成 · 风险等级：${RISK[__ntRisk].t} · 可写集合：${one?esc(one.blast):'—'}${auto?'':` · 已选 ${picked.length} 位审核人${picked.length>1?'会签（任一驳回即终态）':'审批'}`}`},
      ...(auto?[{t:nowStamp(),u:'系统',a:'命中授权自动审批',cls:'t-green',note:`命中生效授权 ${__ntGrant.id}（${esc(__ntGrant.scopeDesc)}），跳过人工审批，进入待执行`},
                 {t:nowStamp(),u:'系统',a:'等待提交人执行',cls:'t-blue',note:'请在工单详情点击「立即执行」，由服务端变更账号执行'}]:[])
    ],
  });
  if(auto)pushAudit(curUser.name,curUser.dept,'G_HIT',$('ntDs').value.split(' / ')[0],`变更命中授权 ${__ntGrant.id} · 自动审批，等待提交人点击执行（工单 ${no}）`,'SERVER');
  toast(auto?'工单已提交 · 命中授权免审，请在工单详情点击「立即执行」'
           :`工单已提交 · 已企微通知 ${picked.length} 位审核人${picked.length>1?'会签（须全部通过）':''}`);
  go('tickets');ticketFilter('all');
}
