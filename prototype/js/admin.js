/* ============================================================
   admin.js · 系统管理（用户与角色 / 数据源 / 审核人配置 / 系统参数）
============================================================ */

let curAdminTab='users';

/* 页面私有数据 */
const ADMIN_USERS=[
  ['张三','zhangsan','开发部','USER',1,'10-22 09:41'],
  ['李四','lisi','DBA 组','AUDITOR',1,'10-22 10:05'],
  ['王五','wangwu','平台组','ADMIN',1,'10-21 09:30'],
  ['赵六','zhaoliu','开发部','USER',1,'10-21 16:40'],
  ['钱七','qianqi','运维部','USER',1,'10-20 18:12'],
  ['孙九','sunjiu','开发部','USER',0,'10-01 11:20'],
];
const ADMIN_DS=[
  ['prod-order-db','MySQL','10.20.1.11:3306','order_center','ro_order','启用','李四','L1','核心生产库'],
  ['prod-user-db','MySQL','10.20.1.12:3306','user_center','ro_user','启用','李四','L1','核心生产库'],
  ['log-db','MySQL','10.20.1.31:3306','logs','ro_log','停用','王五','L3','日志库'],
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
        <td><button class="btn btn-sm" onclick="toast('已下发角色变更（演示）')">保存</button></td></tr>`).join('')}
      </tbody></table></div>
      <div class="pager">角色按企微部门初始映射，管理员可手动调整 · 离职账号随企微自动失效</div>`;
  }
  if(k==='ds'){
    el.innerHTML=`<div style="padding:10px 12px;border-bottom:1px solid var(--border);display:flex;gap:8px">
        <button class="btn btn-primary btn-sm" onclick="toast('新建数据源（演示）')">＋ 新增数据源</button>
        <span style="margin-left:auto;color:var(--text-3);font-size:12px;align-self:center">账号分离：查询只读账号下发客户端 · 变更执行账号仅服务端持有（AES-256-GCM 加密，界面不回显）</span></div>
      <div class="list-scroll"><table class="table"><thead><tr><th>名称</th><th>分级</th><th>类型</th><th>主机</th><th>库</th><th>只读账号</th><th>状态</th><th>默认审核人</th><th>操作</th></tr></thead><tbody>
      ${ADMIN_DS.map(d=>`<tr><td><b>${d[0]}</b><br><span style="color:var(--text-3);font-size:11.5px">${d[8]}</span></td>
        <td><span class="g-tier t${d[7].slice(1)}" title="${DS_TIER_CFG[d[7]].name}">${d[7]}</span></td>
        <td><span class="badge ${d[1]==='MySQL'?'b-blue':'b-purple'}">${d[1]}</span></td><td class="num">${d[2]}</td><td>${d[3]}</td><td class="num">${d[4]}</td>
        <td>${d[5]==='启用'?'<span class="badge b-green">启用</span>':'<span class="badge b-gray">停用</span>'}</td><td>${d[6]}</td>
        <td><button class="btn btn-sm" onclick="toast('${d[0]} 连接测试通过 · 延迟 3ms')">测试连接</button>
            <button class="btn btn-sm" onclick="toast('编辑数据源（演示）')">编辑</button>
            <button class="btn btn-sm" onclick="toast('只读凭证已轮换，客户端下次登录生效')">轮换凭证</button></td></tr>`).join('')}
      </tbody></table></div>
      <div class="pager">分级决定管控强度：L1 核心生产库最强（强制脱敏 + DB 侧采集 + 服务端执行），L3 开发测试库最轻 —— 分级是为了保护采用率，不是放松底线</div>`;
  }
  if(k==='grants'){el.innerHTML=renderAdminGrants()}
  if(k==='sensitive'){el.innerHTML=renderAdminSensitive()}
  if(k==='converge'){el.innerHTML=renderAdminConverge()}
  if(k==='auditor'){
    el.innerHTML=`<div class="list-scroll"><table class="table"><thead><tr><th>数据源</th><th>默认审核人</th><th>工单审批</th><th>授权审批</th><th>说明</th></tr></thead><tbody>
      ${ADMIN_DS.map(d=>`<tr><td><b>${d[0]}</b></td><td>${d[6]}（DBA）</td>
        <td>${d[7]==='L1'?'<span class="badge b-amber">二级审批（工单 + 变更）</span>':'<span class="badge b-gray">一级审批</span>'}</td>
        <td>${d[7]==='L1'?'<span class="badge b-red">L1 授权：技术负责人 + 数据 Owner</span>':'<span class="badge b-blue">L2/L3 授权：自动审批</span>'}</td>
        <td style="color:var(--text-2)">该数据源的工单默认由 ${d[6]} 审批；提单后企微自动通知</td></tr>`).join('')}
      </tbody></table></div>
      <div class="pager">工单审批与授权审批分离：工单审「这一次改」，授权审「以后可以改多少」 · L1 授权必须双人确认</div>`;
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
