/* ============================================================
   router.js · 页面导航 / 角色权限 / 登录登出
   依赖：data.js(USERS,tickets) 各页面 render* 函数（运行时调用）
============================================================ */

let curRole='USER';
let curUser=USERS.USER;

/* 页面跳转（含权限校验与懒渲染） */
function go(page){
  if(page==='audit'&&!['AUDITOR','ADMIN'].includes(curRole)){toast('仅审核人 / 管理员可访问','warn');return}
  if(page==='admin'&&curRole!=='ADMIN'){toast('仅管理员可访问','warn');return}
  if(page==='grantapprovals'&&!['AUDITOR','ADMIN'].includes(curRole)){toast('仅审核人 / 管理员可访问授权审批','warn');return}
  document.querySelectorAll('.page').forEach(p=>p.classList.remove('on'));
  $('pg-'+page).classList.add('on');
  document.querySelectorAll('.nav-item').forEach(n=>n.classList.toggle('on',n.dataset.page===page));
  if(page==='tickets')renderTickets();
  if(page==='audit')renderAudit();
  if(page==='admin')renderAdmin(curAdminTab);
  if(page==='mygrants')renderMyGrants();
  if(page==='grantapply'){initGrantApply();gaEd.set(gaEd.get());gaRefresh()}
  if(page==='grantapprovals')renderGrantApprovals();
  if(page==='grantdetail'&&curGrantReqId)renderGrantDetail(curGrantReqId);
}

/* 切换演示身份 */
function switchRole(v){
  curRole=v;curUser=USERS[v];
  $('roleSwitch').value=v;
  $('uName').textContent=curUser.name;
  $('uAvatar').textContent=curUser.name;
  $('uDept').textContent=`${curUser.dept} · ${curUser.roleTxt}`;
  $('ssUser').textContent=`${curUser.name} · ${curUser.dept}`;
  applyRole();
  toast(`已切换演示身份：${curUser.name}（${curUser.roleTxt}）`);
  const cur=document.querySelector('.nav-item.on');
  const keep=['workbench','tickets','settings','mygrants','grantapply','grantdetail'];
  if(cur&&!keep.includes(cur.dataset.page))go('workbench');
  else if(cur&&cur.dataset.page==='tickets')renderTickets();
  else if(cur&&cur.dataset.page==='mygrants')renderMyGrants();
  else if(cur&&cur.dataset.page==='grantapprovals')renderGrantApprovals();
}

/* 按角色刷新导航可见性与角标 */
function applyRole(){
  const canAudit=['AUDITOR','ADMIN'].includes(curRole);
  $('navAudit').style.display=canAudit?'':'none';
  $('navAdmin').style.display=curRole==='ADMIN'?'':'none';
  $('tabAudit').style.display=canAudit?'':'none';
  $('navGrantAppr').style.display=canAudit?'':'none';
  const n=tickets.filter(t=>t.status==='PENDING').length;
  const b=$('navTicketBadge');
  b.textContent=n;
  b.classList.toggle('hidden',!canAudit||n===0);
  $('cntAudit').textContent=n;
  /* 授权待审批角标 */
  const gn=GRANT_REQUESTS.filter(r=>r.status==='PENDING').length;
  const gb=$('navGrantBadge');
  gb.textContent=gn;
  gb.classList.toggle('hidden',!canAudit||gn===0);
}

/* 登录 / 登出 */
function doLogin(){
  const r=$('loginRole').value;
  $('roleSwitch').value=r;
  switchRole(r);
  $('pg-login').classList.add('hidden');
  $('app').classList.remove('hidden');
  toast(`欢迎，${curUser.name} · 已通过企业微信扫码登录`);
}
function logout(){
  $('app').classList.add('hidden');
  $('pg-login').classList.remove('hidden');
  toast('已退出登录，会话已吊销');
}
