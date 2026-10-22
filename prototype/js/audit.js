/* ============================================================
   audit.js · 审计日志页（筛选表单为静态演示，数据渲染）
============================================================ */
function renderAudit(){
  $('auditBody').innerHTML=auditLogs.map(l=>`<tr>
    <td class="num">${l[0]}</td>
    <td><b>${l[1]}</b></td>
    <td style="color:var(--text-2)">${l[2]}</td>
    <td>${badge(ACT[l[3]])}</td>
    <td>${l[4]}</td>
    <td><code style="font:11.5px var(--mono);color:var(--text-2)">${esc(l[5])}</code></td>
    <td class="num">${l[6]}</td>
  </tr>`).join('');
}
