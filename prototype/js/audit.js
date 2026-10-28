/* ============================================================
   audit.js · 审计日志页
   分表视图（查询 / 变更与授权 / 导出 / DB 侧采集 / 告警）
   + 来源可信度标记（CLIENT 体验层 / DB 强制层 / SERVER 服务端）
   + 双源对账（DB 侧多于客户端侧 = 存在绕过或丢报）
============================================================ */

let curAuditTab='all';

const AUDIT_TABS={
  all:     {filter:()=>true},
  query:   {filter:l=>l[3]==='QUERY'},
  change:   {filter:l=>['SUBMIT','APPROVE','REJECT','EXEC','DIRECT','CANCEL','G_REQ','G_OK','G_NO','G_REVOKE','G_HIT','BACKUP','ROLLBACK'].includes(l[3])},
  export:  {filter:l=>l[3]==='EXPORT'},
  db:      {filter:l=>l[7]==='DB'},
  alert:   {filter:l=>l[3]==='VIOLATION'},
};

function auditTab(k){curAuditTab=k;renderAudit();}

/* 标准审计表骨架 */
function auditCardHTML(){
  return `<div class="list-scroll"><table class="table"><thead><tr>
      <th>时间</th><th>人员</th><th>部门</th><th>动作</th><th>数据源</th><th>详情</th><th>来源</th><th>来源 IP</th>
    </tr></thead><tbody id="auditBody"></tbody></table></div>
    <div class="pager" id="auditPager"></div>`;
}

function renderAudit(){
  document.querySelectorAll('#pg-audit .tab').forEach(t=>t.classList.toggle('on',t.dataset.at===curAuditTab));
  const card=$('auditListCard');
  if(curAuditTab==='recon'){renderReconcile(card);return}

  card.innerHTML=auditCardHTML();
  const f=AUDIT_TABS[curAuditTab].filter;
  const srcEl=$('fSrc');
  const src=srcEl?srcEl.value:'';
  let list=auditLogs.filter(f);
  if(src)list=list.filter(l=>(l[7]||'CLIENT')===src);

  const acAll=document.querySelector('#pg-audit .tab[data-at="all"] .cnt');
  if(acAll)acAll.textContent=auditLogs.length;

  $('auditBody').innerHTML=list.length?list.map(l=>`<tr>
    <td class="num">${l[0]}</td>
    <td><b>${l[1]}</b></td>
    <td style="color:var(--text-2)">${l[2]}</td>
    <td>${badge(ACT[l[3]]||{t:l[3],c:'gray'})}</td>
    <td>${l[4]}</td>
    <td><code style="font:11.5px var(--mono);color:var(--text-2)">${esc(l[5])}</code></td>
    <td>${badge(SRC[l[7]||'CLIENT'])}</td>
    <td class="num">${l[6]}</td>
  </tr>`).join(''):'<tr><td colspan="8" style="text-align:center;color:var(--text-3);padding:30px">暂无记录</td></tr>';

  const tips={
    all:'仅追加不可篡改 · 变更 / 授权 / 导出保留 3 年，查询日志保留 6 个月',
    query:'客户端上报为体验层（快、字段丰富）；L1 核心库另有 DB 侧兜底采集作为最终可信源',
    change:'工单与授权生命周期天然发生在服务端，<b>不可绕过</b> · 自动审批的变更标注命中授权编号 · 执行前备份与回滚发起同样留痕',
    export:'导出是最大的数据外带通道，<b>独立审计并永久留痕</b> · 可追溯"谁把哪批数据带出了系统"',
    db:'DB 侧采集（general_log / pgaudit）是<b>最终可信源</b>，客户端被改包也绕不过',
    alert:'越权尝试（识别到伪 WHERE / 参数越界）单独成表，保留 3 年',
  };
  $('auditPager').innerHTML=`共 ${list.length} 条（演示数据） · ${tips[curAuditTab]||tips.all}`;
}

/* ---------- 双源对账 ---------- */

/* 差异容差：客户端上报是异步落库，与 DB 侧采集天然存在毫秒级错位；
   差异 ≤ 2 条判为采集延迟不告警，超出才判定为「绕过客户端直连 / 上报丢失」 */
const RECON_TOL=2;

function renderReconcile(card){
  const totalC=RECONCILE.reduce((s,r)=>s+r.client,0);
  const totalD=RECONCILE.reduce((s,r)=>s+r.db,0);
  const totalDiff=RECONCILE.reduce((s,r)=>s+r.diff,0);
  const overTol=RECONCILE.reduce((s,r)=>s+(r.diff>RECON_TOL?r.diff:0),0);
  card.innerHTML=`
    <div class="list-scroll"><table class="table"><thead><tr>
      <th>数据源</th><th>客户端上报（条）</th><th>DB 侧采集（条）</th><th>差异</th><th>判定</th><th>说明</th>
    </tr></thead><tbody>
    ${RECONCILE.map(r=>{
      const over=r.diff>RECON_TOL;
      const badgeHtml=over?'<span class="badge b-red">存在缺口</span>'
        :(r.diff>0?'<span class="badge b-amber">容差内</span>':'<span class="badge b-green">一致</span>');
      const note=r.diff===0?'两侧条数一致，未发现绕过'
        :over?'DB 侧记录多于客户端上报 → 存在<b>绕过客户端直连</b>或上报丢失，需排查'
        :`DB 侧多 ${r.diff} 条，在容差阈值 ${RECON_TOL} 条内，判为跨端采集延迟，不告警`;
      return `<tr>
      <td><b>${r.ds}</b></td>
      <td class="num">${r.client.toLocaleString()}</td>
      <td class="num">${r.db.toLocaleString()}</td>
      <td class="num" style="color:${over?'var(--red)':(r.diff>0?'var(--amber)':'var(--text-3)')};font-weight:${r.diff>0?'700':'400'}">${r.diff>0?'+'+r.diff:'0'}</td>
      <td>${badgeHtml}</td>
      <td style="color:var(--text-2);font-size:12px">${note}</td></tr>`;
    }).join('')}
    </tbody></table></div>
    <div class="pager">客户端上报 ${totalC.toLocaleString()} 条 · DB 侧采集 ${totalD.toLocaleString()} 条 · 差异 ${totalDiff} 条 ·
      超出容差 ${overTol} 条 ·
      <b style="color:${overTol?'var(--red)':'var(--green)'}">${overTol?'差异已触发告警':'对账一致'}</b>
      · 对账周期：每小时 · 容差阈值 ${RECON_TOL} 条 · 超阈值实时通知管理员</div>`;
}
