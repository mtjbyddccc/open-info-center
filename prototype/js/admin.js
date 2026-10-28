/* ============================================================
   admin.js · 系统管理（用户与角色 / 数据源 / 审核人配置 / 系统参数）
============================================================ */

let curAdminTab='users';
let curPermRole='USER';      /* 角色权限页：当前选中角色 */
let curGrantUser='zhangsan'; /* 数据源授权页：当前选中用户 */

/* 页面私有数据 */
const ADMIN_USERS=[
  ['张三','zhangsan','开发部','USER',1,'10-22 09:41'],
  ['李四','lisi','DBA 组','AUDITOR',1,'10-22 10:05'],
  ['王五','wangwu','平台组','ADMIN',1,'10-21 09:30'],
  ['周八','zhouba','DBA 组','AUDITOR',1,'10-22 11:12'],
  ['赵六','zhaoliu','开发部','USER',1,'10-21 16:40'],
  ['钱七','qianqi','运维部','USER',1,'10-20 18:12'],
  ['孙九','sunjiu','开发部','USER',0,'10-01 11:20'],
];
const ADMIN_DS=[
  ['prod-order-db','MySQL','10.20.1.11:3306','order_center','ro_order','启用','李四','L1','核心生产库'],
  ['prod-user-db','MySQL','10.20.1.12:3306','user_center','ro_user','启用','李四','L1','核心生产库'],
  ['log-db','MySQL','10.20.1.31:3306','logs','ro_log','停用','王五','L3','日志库'],
  ['dev-order-db','MySQL','10.30.0.21:3306','dev_order','rw_dev','启用','周八','L3','开发测试库（可直连写）'],
];
/* 数据源分级 → 管控强度（保护采用率：核心库强管控，业务库中等，开发库宽松） */
const DS_TIER_CFG={
  L1:{name:'核心生产库',ctrl:'变更必须经服务端执行 + 审批；查询限行数；敏感列默认脱敏；DB 侧兜底采集；强制备份 + 一键回滚',badge:'全量审计 + DB 侧采集'},
  L2:{name:'业务库',ctrl:'变更走审批但可自审批；查询限行数；导出阈值管控；默认执行前备份',badge:'全量审计'},
  L3:{name:'开发测试库',ctrl:'变更走工单即可；不强制脱敏；仅客户端上报；轻量留痕不生成快照',badge:'轻量审计'},
};

function adminTab(k){
  curAdminTab=k;
  document.querySelectorAll('.admin-tabs .tab').forEach(t=>t.classList.toggle('on',t.dataset.at===k));
  renderAdmin(k);
}

function renderAdmin(k){
  const el=$('adminBody');
  if(k==='users'){
    el.innerHTML=`<div class="list-scroll"><table class="table"><thead><tr><th>姓名</th><th>企微账号</th><th>部门</th><th>角色</th><th>状态</th><th>最近登录</th><th>操作</th></tr></thead><tbody>
      ${ADMIN_USERS.map(u=>`<tr><td><b>${u[0]}</b></td><td class="num">${u[1]}</td><td>${u[2]}</td>
        <td><select style="padding:2px 6px;border:1px solid var(--border-2);border-radius:4px" onchange="toast('角色已调整（演示）')">${
          ['USER','AUDITOR','ADMIN'].map(r=>`<option ${u[3]===r?'selected':''}>${r}</option>`).join('')
        }</select></td>
        <td><span class="switch ${u[4]?'on':''}" onclick="this.classList.toggle('on');toast('账号状态已切换（演示）')"></span></td>
        <td class="num">${u[5]}</td>
        <td><button class="btn btn-sm" onclick="openGrant('${u[1]}')">数据源授权</button>
            <button class="btn btn-sm" onclick="toast('已下发角色变更（演示）')">保存</button></td></tr>`).join('')}
      </tbody></table></div>
      <div class="pager">角色按企微部门初始映射，管理员可手动调整 · 离职账号随企微自动失效</div>`;
  }
  if(k==='ds'){
    el.innerHTML=`<div style="padding:10px 12px;border-bottom:1px solid var(--border);display:flex;gap:8px">
        <button class="btn btn-primary btn-sm" onclick="openNewDs()">＋ 新增数据源</button>
        <span style="margin-left:auto;color:var(--text-3);font-size:12px;align-self:center">账号分离：L1/L2 查询只读账号下发客户端 · 变更执行账号仅服务端持有；L3 下发读写账号（直连写仅记日志）</span></div>
      <div class="list-scroll"><table class="table"><thead><tr><th>名称</th><th>分级</th><th>类型</th><th>主机</th><th>库</th><th>下发账号</th><th>状态</th><th>可选审核人（会签）</th><th>操作</th></tr></thead><tbody>
      ${ADMIN_DS.map(d=>{
        const auds=DS_AUDITORS[d[0]]||[d[6]];
        return `<tr><td><b>${d[0]}</b><br><span style="color:var(--text-3);font-size:11.5px">${d[8]}</span></td>
        <td><span class="g-tier t${d[7].slice(1)}" title="${DS_TIER_CFG[d[7]].name}">${d[7]}</span></td>
        <td><span class="badge ${d[1]==='MySQL'?'b-blue':'b-purple'}">${d[1]}</span></td><td class="num">${d[2]}</td><td>${d[3]}</td><td class="num">${d[4]}</td>
        <td>${d[5]==='启用'?'<span class="badge b-green">启用</span>':'<span class="badge b-gray">停用</span>'}</td>
        <td>${auds.map(n=>`<span class="badge b-blue">${n}</span>`).join(' ')}${auds.length>1?`<div style="font-size:11px;color:var(--text-3);margin-top:2px">会签 · ${auds.length} 人须全部通过</div>`:''}</td>
        <td><button class="btn btn-sm" onclick="toast('${d[0]} 连接测试通过 · 延迟 3ms')">测试连接</button>
            <button class="btn btn-sm" onclick="toast('编辑数据源（演示）')">编辑</button>
            <button class="btn btn-sm" onclick="toast('${d[7]==='L3'?'L3 库凭证已轮换（读写账号）':'只读凭证已轮换，客户端下次登录生效'}')">轮换凭证</button></td></tr>`}).join('')}
      </tbody></table></div>
      <div class="pager">分级决定管控强度：L1 核心生产库最强（强制脱敏 + DB 侧采集 + 服务端执行），L3 开发测试库最轻 —— <b>写操作可直连执行，仅记录操作日志</b>；一个库可配置多个可选审核人，提单时由提交人选择，多选 = 会签</div>`;
  }
  /* ---------- 角色与功能权限（FR-6.6：角色能用哪些功能） ---------- */
  if(k==='role'){
    const role=ROLES.find(r=>r.code===curPermRole)||ROLES[0];
    const locked=PERM_LOCKED[role.code]||[];
    el.innerHTML=`<div class="perm-layout">
      <div class="perm-side">
        <div class="cap">角色（${ROLES.length}）</div>
        ${ROLES.map(r=>{
          const cnt=ADMIN_USERS.filter(u=>u[3]===r.code).length;
          return `<div class="item ${r.code===curPermRole?'on':''}" onclick="pickRole('${r.code}')">${r.name}${
            r.sys?'<span class="badge b-gray" style="margin-left:auto">系统</span>'
                 :`<span style="margin-left:auto;color:var(--text-3);font-size:11px">${cnt} 人</span>`
          }</div>`;
        }).join('')}
        <div class="foot"><button class="btn btn-sm" style="width:100%;justify-content:center" onclick="toast('新建角色（P1，演示）')">＋ 新建角色</button></div>
      </div>
      <div class="perm-main">
        <div style="display:flex;align-items:center;gap:8px;flex:none">
          <b style="font-size:14px">${role.name}</b>${role.sys?'<span class="badge b-blue">系统角色</span>':'<span class="badge b-purple">自定义</span>'}
          <span style="color:var(--text-3);font-size:12px">角色 = 功能权限集合；系统角色核心权限锁定</span>
          <button class="btn btn-primary btn-sm" style="margin-left:auto" onclick="toast('角色权限已保存，实时生效（演示）')">保存</button>
        </div>
        <table class="table perm-table"><thead><tr><th style="width:90px">权限点</th><th>功能说明</th><th style="width:70px">授权</th></tr></thead><tbody>
        ${PERMS.map(p=>{
          const on=role.perms.includes(p[0]);
          const lock=locked.includes(p[0]);
          return `<tr><td class="num">${p[0]}</td><td>${p[1]}${lock?'<span class="lock">🔒 锁定</span>':''}</td>
          <td><input type="checkbox" ${on?'checked':''} ${lock?'disabled':''} onclick="permToggle('${role.code}','${p[0]}')"></td></tr>`;
        }).join('')}
        </tbody></table>
        <div style="color:var(--text-3);font-size:11.5px;flex:none">权限点双层控制：客户端按权限隐藏菜单（体验层）；服务端逐接口校验角色（强制层，防越权直调 API）。</div>
      </div>
    </div>`;
  }

  /* ---------- 用户数据源授权（FR-6.7：用户能操作哪些库） ---------- */
  if(k==='grant'){
    const u=ADMIN_USERS.find(x=>x[1]===curGrantUser)||ADMIN_USERS[0];
    const g=USER_DS_GRANTS[u[1]]||{};
    el.innerHTML=`<div class="perm-layout">
      <div class="perm-side">
        <div class="cap">用户（${ADMIN_USERS.length}）</div>
        ${ADMIN_USERS.map(x=>`<div class="item ${x[1]===curGrantUser?'on':''}" onclick="pickGrantUser('${x[1]}')">${x[0]}<span style="margin-left:auto;font-size:11px;color:var(--text-3)">${x[2]}</span></div>`).join('')}
      </div>
      <div class="perm-main">
        <div style="display:flex;align-items:center;gap:8px;flex:none">
          <b style="font-size:14px">${u[0]}</b><span class="badge b-blue">${u[3]}</span>
          <span style="color:var(--text-3);font-size:12px">${u[2]} · ${u[1]}</span>
          <button class="btn btn-primary btn-sm" style="margin-left:auto" onclick="toast('授权已保存，客户端下次登录生效（演示）')">保存</button>
        </div>
        <div class="perm-tip">未授权的数据源在客户端<b>不可见</b>：不下发数据源清单与只读凭证、提单页不可选；服务端对凭证下发与工单提交做二次校验。新用户默认无任何数据源权限。</div>
        <table class="table"><thead><tr><th>数据源</th><th>类型 / 主机</th><th style="width:110px">可查询（直连）</th><th style="width:110px">可提单（变更）</th><th>生效状态</th></tr></thead><tbody>
        ${ADMIN_DS.map(d=>{
          const gr=g[d[0]]||{q:0,t:0};
          return `<tr><td><b>${d[0]}</b> <span class="g-tier t${d[7].slice(1)}">${d[7]}</span>${d[5]==='停用'?' <span class="badge b-gray">停用</span>':''}</td>
          <td style="color:var(--text-2)">${d[1]} · ${d[2]}</td>
          <td><span class="switch ${gr.q?'on':''}" onclick="toggleGrant('${u[1]}','${d[0]}','q')"></span></td>
          <td><span class="switch ${gr.t?'on':''}" onclick="toggleGrant('${u[1]}','${d[0]}','t')"></span></td>
          <td>${gr.q?(gr.t?'<span class="badge b-green">查询 + 提单</span>':'<span class="badge b-blue">仅查询</span>'):'<span class="badge b-gray">未授权（不可见）</span>'}</td></tr>`;
        }).join('')}
        </tbody></table>
        <div style="color:var(--text-3);font-size:11.5px;flex:none">开启「可提单」自动开启「可查询」；关闭「可查询」联动关闭「可提单」。写操作的细粒度授权（表 / 行 / 列 / 语句模板，L1–L3 分级）在「授权管理台」配置；按部门 / 角色批量授权为 P1。</div>
      </div>
    </div>`;
  }

  if(k==='grants'){el.innerHTML=renderAdminGrants()}
  if(k==='sensitive'){el.innerHTML=renderAdminSensitive()}
  if(k==='converge'){el.innerHTML=renderAdminConverge()}
  if(k==='auditor'){
    el.innerHTML=`<div class="list-scroll"><table class="table"><thead><tr><th>数据源</th><th>可选审核人（勾选纳入，至少 1 人）</th><th>审批模式</th><th>说明</th></tr></thead><tbody>
      ${ADMIN_DS.map(d=>{
        const list=DS_AUDITORS[d[0]]||[];
        return `<tr><td><b>${d[0]}</b> <span class="g-tier t${d[7].slice(1)}" title="${DS_TIER_CFG[d[7]].name}">${d[7]}</span></td>
        <td>${AUDITOR_POOL.map(a=>`<label style="display:inline-flex;align-items:center;gap:5px;margin:2px 12px 2px 0;font-size:12.5px;cursor:pointer">
            <input type="checkbox" ${list.includes(a.name)?'checked':''} onchange="toggleDsAuditor('${d[0]}','${a.name}')">${a.name}
            <span style="color:var(--text-3)">（${a.dept}）</span></label>`).join('')}</td>
        <td>${list.length>1?`<span class="badge b-amber">会签 · ${list.length} 人须全部通过</span>`:'<span class="badge b-gray">单人审批</span>'}</td>
        <td style="color:var(--text-2)">提单时提交人从勾选的审核人中再次选择；多选 = 会签（任一驳回即终态），全部通过后由提交人点击执行${d[7]==='L1'?'；L1 仍叠加数据 Owner 二级审批':''}</td></tr>`}).join('')}
      </tbody></table></div>
      <div class="pager">工单审批与授权审批分离：工单审「这一次改」，授权审「以后可以改多少」 · <b>一个库可配置多个可选审核人</b>：提交人提单时选择，多选 = 会签，须<b>全部通过</b>才进入「待执行」，任一驳回即终态</div>`;
  }
  if(k==='cfg'){
    el.innerHTML=`<div class="card-body form-grid" style="max-width:820px">
      <div class="field"><label>查询超时（秒）</label><input class="input" value="30"></div>
      <div class="field"><label>结果首屏行数上限</label><input class="input" value="1000"></div>
      <div class="field"><label>R3 影响行数阈值（行）</label><input class="input" value="10000"></div>
      <div class="field"><label>R4 单工单语句数阈值（条）</label><input class="input" value="10"></div>
      <div class="field"><label>会话有效期（小时）</label><input class="input" value="12"></div>
      <div class="field"><label>客户端最低版本（低于拒绝登录）</label><input class="input" value="1.0.0"></div>
      <div style="grid-column:1/-1;margin-top:6px;padding-top:10px;border-top:1px dashed var(--border-2)">
        <div style="font-size:12.5px;color:var(--text-2);margin-bottom:8px"><b>授权分级阈值</b> —— 决定一条变更被判为 L1 / L2 / L3（可写集合上界）</div>
      </div>
      <div class="field"><label>L3 单行级阈值（行）</label><input class="input" value="1"></div>
      <div class="field"><label>L2 行集级阈值（行）</label><input class="input" value="10000"></div>
      <div class="field"><label>导出行数阈值（行）</label><input class="input" value="10000"></div>
      <div class="field"><label>授权默认有效期（天）</label><input class="input" value="30"></div>
      <div class="field"><label>授权到期前提醒（天）</label><input class="input" value="3"></div>
      <div class="field"><label>免审命中后自动审批</label><select class="select"><option>开启</option><option>关闭</option></select></div>
      <div style="grid-column:1/-1;margin-top:6px;padding-top:10px;border-top:1px dashed var(--border-2)">
        <div style="font-size:12.5px;color:var(--text-2);margin-bottom:8px"><b>L3 直连写</b> —— 开发测试库免工单直连，保护研发效率；操作仅记录日志，不经服务端</div>
      </div>
      <div class="field"><label>L3 库直连写</label><select class="select"><option>开启（写操作直连执行 · 仅记录操作日志）</option><option>关闭（L3 也一律走工单）</option></select></div>
      <div class="field"><label>L3 直连操作日志保留（天）</label><input class="input" value="90"></div>
      <div class="field"><label>会签任一驳回</label><select class="select"><option>工单终态驳回（默认）</option><option>转交其余审核人继续</option></select></div>
      <div style="grid-column:1/-1;margin-top:6px;padding-top:10px;border-top:1px dashed var(--border-2)">
        <div style="font-size:12.5px;color:var(--text-2);margin-bottom:8px"><b>备份与回滚</b> —— 回滚是采纳率的关键杠杆：有回滚，审批人敢通过、员工敢用</div>
      </div>
      <div class="field"><label>回滚窗口保留天数（天）</label><input class="input" value="7"></div>
      <div class="field"><label>回滚审批通道</label><select class="select"><option>单人快速审批（默认）</option><option>与原工单同级</option></select></div>
      <div class="field"><label>L1 核心库强制备份</label><select class="select"><option>开启（备份失败阻断执行）</option><option>关闭</option></select></div>
      <div class="field"><label>回滚前二次备份</label><select class="select"><option>开启（回滚也可再回滚）</option><option>关闭</option></select></div>
      <div style="grid-column:1/-1;display:flex;gap:8px;justify-content:flex-end">
        <button class="btn">重置</button>
        <button class="btn btn-primary" onclick="toast('系统参数已保存并下发（演示）')">保存</button></div>
    </div>
    <div class="pager" style="padding:10px 16px">阈值只允许「收紧不允许放宽」：把 L3 阈值从 1 调到 10 意味着一个人可以一次改 10 行而不经审批，属于高危变更，需双人确认</div>`;
  }
}

/* ---------- 新增数据源（弹窗表单，保存后实时生效） ---------- */
function openNewDs(){
  $('ndName').value='';
  $('ndHost').value='';
  $('ndDb').value='';
  $('ndAccount').value='';
  $('ndTier').value='L3';
  /* 可选审核人：默认勾选第一位，至少保留一位 */
  $('ndAuditors').innerHTML=AUDITOR_POOL.map((a,i)=>
    `<label style="display:inline-flex;align-items:center;gap:6px;padding:6px 12px;border:1px solid var(--border-2);border-radius:6px;font-size:12.5px;cursor:pointer;background:#fff">
      <input type="checkbox" class="nd-aud" value="${a.name}" ${i===0?'checked':''} onchange="ndAudChange()">${a.name}
      <span style="color:var(--text-3)">${a.dept} · ${a.title}</span>
    </label>`).join('')+
    `<span style="align-self:center;font-size:11.5px;color:var(--text-3)">已选 <b id="ndAudCnt">1</b> 人 · <span id="ndAudMode">单人审批</span></span>`;
  ndTierTip();
  openModal('mNewDs');
}
function ndAudChange(){
  const n=document.querySelectorAll('.nd-aud:checked').length;
  const c=$('ndAudCnt');if(c)c.textContent=n;
  const m=$('ndAudMode');
  if(m)m.textContent=n>1?`会签 · ${n} 人须全部通过`:(n===1?'单人审批':'至少选择 1 人');
}
/* 分级 → 管控强度说明（含 L3 直连写） */
function ndTierTip(){
  const t=$('ndTier').value;
  const tips={
    L1:'核心生产库：变更必须工单 + 会签（可叠加数据 Owner 二级审批）；查询强制脱敏与行数限制；DB 侧兜底采集；执行前强制备份 + 一键回滚。下发<b>只读账号</b>，变更执行账号仅服务端持有。',
    L2:'业务库：变更走工单（可命中授权免审）；查询限行数、导出阈值管控；默认执行前备份。下发<b>只读账号</b>，变更执行账号仅服务端持有。',
    L3:'开发测试库：<b>写操作允许客户端直连执行</b> —— 不过工单、不经服务端执行器，仅客户端上报操作日志（轻量留痕）。下发<b>读写账号</b>，保障研发效率。',
  };
  $('ndTierTipTxt').innerHTML=tips[t];
  const acc=$('ndAccount');
  if(!acc.value.trim()||/^(ro_|rw_)/.test(acc.value))acc.value=t==='L3'?'rw_':'ro_';
}
function saveNewDs(){
  const name=$('ndName').value.trim();
  const host=$('ndHost').value.trim();
  const db=$('ndDb').value.trim();
  const type=$('ndType').value;
  const tier=$('ndTier').value;
  const acct=$('ndAccount').value.trim()||(tier==='L3'?'rw_new':'ro_new');
  const auds=[...document.querySelectorAll('.nd-aud:checked')].map(c=>c.value);
  if(!name||!host||!db)return toast('请填写名称 / 主机：端口 / 库名','warn');
  if(ADMIN_DS.some(d=>d[0]===name))return toast('数据源名称已存在','warn');
  if(!auds.length)return toast('请至少勾选一位可选审核人','warn');
  const tierName=DS_TIER_CFG[tier].name;
  /* 写入数据源台账（列表 / 分级 / 审核人 / 对象树元数据） */
  ADMIN_DS.push([name,type,host,db,acct,'启用',auds[0],tier,tierName]);
  DS_TIER[name]={tier,name:tierName};
  DS_AUDITORS[name]=auds;
  TABLES[name]=[];
  /* 同步各处下拉：工作台 / 新建工单 / 授权申请 */
  $('wbDs').add(new Option(`${name} · ${type}（${tier==='L3'?'开发测试 · L3 可直连写':tierName}）`));
  $('ntDs').add(new Option(`${name} / ${db}`));
  $('gaDs').add(new Option(name));
  closeModal('mNewDs');
  renderAdmin('ds');
  renderTree();
  toast(`数据源 ${name}（${tier} ${tierName}）已保存 · 审核人 ${auds.join('、')}${auds.length>1?'（会签）':''} · 清单已下发`);
}

/* ---------- 权限页交互（角色权限 / 数据源授权） ---------- */
function pickRole(code){curPermRole=code;renderAdmin('role');}
function permToggle(code,perm){
  const r=ROLES.find(x=>x.code===code);
  if(!r)return;
  const i=r.perms.indexOf(perm);
  if(i>=0)r.perms.splice(i,1);else r.perms.push(perm);
  renderAdmin('role');
}
function pickGrantUser(uid){curGrantUser=uid;renderAdmin('grant');}
function openGrant(uid){curGrantUser=uid;adminTab('grant');}
/* 审核人配置：一个库可纳入多个可选审核人（至少保留 1 人） */
function toggleDsAuditor(ds,name){
  const l=DS_AUDITORS[ds]||(DS_AUDITORS[ds]=[]);
  const i=l.indexOf(name);
  if(i>=0){
    if(l.length<=1)return toast('每个数据源至少保留一位审核人','warn');
    l.splice(i,1);
  }else l.push(name);
  renderAdmin('auditor');
  toast(`${ds} 可选审核人已更新为 ${l.length} 人${l.length>1?'（会签）':''}（演示）`);
}
function toggleGrant(uid,ds,type){
  if(!USER_DS_GRANTS[uid])USER_DS_GRANTS[uid]={};
  if(!USER_DS_GRANTS[uid][ds])USER_DS_GRANTS[uid][ds]={q:0,t:0};
  const g=USER_DS_GRANTS[uid][ds];
  if(type==='q'){g.q=g.q?0:1;if(!g.q)g.t=0;}          /* 关查询联动关提单 */
  else{if(!g.q){toast('请先开启「可查询」权限','warn');return}g.t=g.t?0:1;}
  renderAdmin('grant');
}
