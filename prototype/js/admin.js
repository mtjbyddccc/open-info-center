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
  ['prod-order-db','MySQL','10.20.1.11:3306','order_center','ro_order','启用','李四'],
  ['prod-user-db','MySQL','10.20.1.12:3306','user_center','ro_user','启用','李四'],
  ['log-db','MySQL','10.20.1.31:3306','logs','ro_log','停用','王五'],
];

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
      <div class="list-scroll"><table class="table"><thead><tr><th>名称</th><th>类型</th><th>主机</th><th>库</th><th>只读账号</th><th>状态</th><th>默认审核人</th><th>操作</th></tr></thead><tbody>
      ${ADMIN_DS.map(d=>`<tr><td><b>${d[0]}</b></td><td><span class="badge ${d[1]==='MySQL'?'b-blue':'b-purple'}">${d[1]}</span></td><td class="num">${d[2]}</td><td>${d[3]}</td><td class="num">${d[4]}</td>
        <td>${d[5]==='启用'?'<span class="badge b-green">启用</span>':'<span class="badge b-gray">停用</span>'}</td><td>${d[6]}</td>
        <td><button class="btn btn-sm" onclick="toast('${d[0]} 连接测试通过 · 延迟 3ms')">测试连接</button>
            <button class="btn btn-sm" onclick="toast('编辑数据源（演示）')">编辑</button>
            <button class="btn btn-sm" onclick="toast('只读凭证已轮换，客户端下次登录生效')">轮换凭证</button></td></tr>`).join('')}
      </tbody></table></div>`;
  }
  if(k==='auditor'){
    el.innerHTML=`<div class="list-scroll"><table class="table"><thead><tr><th>数据源</th><th>默认审核人</th><th>说明</th></tr></thead><tbody>
      ${ADMIN_DS.map(d=>`<tr><td><b>${d[0]}</b></td><td>${d[6]}（DBA）</td><td style="color:var(--text-2)">该数据源的工单默认由 ${d[6]} 审批；提单后企微自动通知</td></tr>`).join('')}
      </tbody></table></div>
      <div class="pager">一级审核 · 预留多级审批流扩展</div>`;
  }
  if(k==='cfg'){
    el.innerHTML=`<div class="card-body form-grid" style="max-width:760px">
      <div class="field"><label>查询超时（秒）</label><input class="input" value="30"></div>
      <div class="field"><label>结果首屏行数上限</label><input class="input" value="1000"></div>
      <div class="field"><label>R3 影响行数阈值（行）</label><input class="input" value="10000"></div>
      <div class="field"><label>R4 单工单语句数阈值（条）</label><input class="input" value="10"></div>
      <div class="field"><label>会话有效期（小时）</label><input class="input" value="12"></div>
      <div class="field"><label>客户端最低版本（低于拒绝登录）</label><input class="input" value="0.2.0"></div>
      <div style="grid-column:1/-1;display:flex;gap:8px;justify-content:flex-end">
        <button class="btn">重置</button>
        <button class="btn btn-primary" onclick="toast('系统参数已保存并下发（演示）')">保存</button></div>
    </div>`;
  }
}
