/* ============================================================
   app.js · 应用入口：登录二维码绘制 + 各组件初始化
   依赖：本目录所有组件（data/utils/editor/router/workbench/tickets/audit/admin）
============================================================ */

/* 模拟企微登录二维码（伪随机点阵 + 三个定位角） */
function drawQR(){
  const c=$('qrCanvas'),x=c.getContext('2d'),n=25,s=c.width/n;
  x.fillStyle='#fff';x.fillRect(0,0,c.width,c.height);
  x.fillStyle='#1b2531';
  let seed=42;const rnd=()=>(seed=seed*16807%2147483647)/2147483647;
  for(let i=0;i<n;i++)for(let j=0;j<n;j++){
    const inEye=(p,q)=>(p<7&&q<7)||(p>n-8&&q<7)||(p<7&&q>n-8);
    if(inEye(i,j))continue;
    if(rnd()>.52)x.fillRect(i*s,j*s,s*.92,s*.92);
  }
  const eye=(px,py)=>{
    x.fillRect(px*s,py*s,7*s,7*s);
    x.fillStyle='#fff';x.fillRect((px+1)*s,(py+1)*s,5*s,5*s);
    x.fillStyle='#1b2531';x.fillRect((px+2)*s,(py+2)*s,3*s,3*s);
  };
  eye(0,0);eye(n-7,0);eye(0,n-7);
}

window.addEventListener('DOMContentLoaded',()=>{
  drawQR();

  /* SQL 工作台 */
  renderTree();
  renderWbTabs();
  wbEd=makeEditor({gut:'wbGutter',pre:'wbPre',ta:'wbTa',onRun:runSQL});
  wbEd.set(wbTabs[0].sql);
  wbEd.ta.addEventListener('input',()=>{syncTabSql();updateStmtLit();});
  updateStmtLit();
  renderResultTable();

  /* 新建工单编辑器 */
  ntEd=makeEditor({gut:'ntGutter',pre:'ntPre',ta:'ntTa'});
  ntEd.set(DEMOS.update);
  renderNtAuditors();

  /* 授权申请页编辑器 */
  gaEd=makeEditor({gut:'gaGutter',pre:'gaPre',ta:'gaTa'});
  gaEd.set(DEMOS.update);
  initGrantApply();

  /* 各页面初始渲染 */
  renderTickets();
  renderAudit();
  renderAdmin('users');
  renderMyGrants();
  renderGrantApprovals();
  applyRole();

  /* 点击遮罩关闭弹窗 */
  document.querySelectorAll('.modal-mask').forEach(m=>{
    m.addEventListener('click',e=>{if(e.target===m)m.classList.remove('show');});
  });
});
