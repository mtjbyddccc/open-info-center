const {chromium}=require(require('child_process').execSync('npm root -g').toString().trim()+'/playwright');
const path=require('path');

(async()=>{
  const browser=await chromium.launch();
  const page=await browser.newPage();
  const errs=[];
  page.on('console',m=>{if(m.type()==='error')errs.push('CONSOLE: '+m.text())});
  page.on('pageerror',e=>errs.push('PAGEERROR: '+e.message+'\n'+(e.stack||'').split('\n').slice(0,3).join('\n')));
  const url='file:///'+path.resolve(__dirname,'index.html').replace(/\\/g,'/');
  await page.goto(url);
  await page.waitForTimeout(600);

  const step=async(name,fn)=>{
    const before=errs.length;
    try{await fn();}catch(e){errs.push('STEP['+name+']: '+e.message)}
    await page.waitForTimeout(200);
    const n=errs.length-before;
    console.log((n?'✗ ':'✓ ')+name+(n?'  ('+n+' err)':''));
  };

  // 登录
  await step('登录（张三 USER）',async()=>{
    await page.selectOption('#loginRole','USER');
    await page.click('text=模拟扫码成功，进入客户端');
  });
  await page.waitForTimeout(300);
  const loggedIn=await page.evaluate(()=>!document.getElementById('app').classList.contains('hidden'));
  console.log('  登录后 app 可见:',loggedIn);
  if(!loggedIn)throw new Error('登录失败');

  await step('导航：我的权限',()=>page.click('[data-page="mygrants"]'));
  await step('我的权限 有行数',async()=>{
    const n=await page.evaluate(()=>document.querySelectorAll('#mgBody tr').length);
    if(!n)throw new Error('mgBody 空');
    console.log('   我的权限行数:',n);
  });

  await step('点击「＋ 申请授权」',()=>page.click('#pg-mygrants button:has-text("申请授权")'));
  await step('运行评估 gaRefresh',async()=>{
    await page.evaluate(()=>gaRefresh());
    const t=await page.evaluate(()=>document.getElementById('gaPrecheck').innerText.slice(0,80));
    console.log('   评估结果首行:',t.replace(/\n/g,' | '));
  });
  await step('L3 授权申请自动通过（并落生效授权台账）',async()=>{
    await page.evaluate(()=>{go('grantapply');gaEd.set("UPDATE t_stock SET qty = 100 WHERE sku_id = 8801;");gaRefresh();});
    await page.evaluate(()=>{document.getElementById('gaReason').value='冒烟：L3 自动通过';grantSubmit();});
    const r=await page.evaluate(()=>{
      const q=GRANT_REQUESTS[0];
      return q.id+' / '+q.status+' / auto='+q.auto+' / 生效授权='+(GRANTS[0]?GRANTS[0].id+'('+GRANTS[0].status+')':'无');
    });
    console.log('   提交结果:',r);
    if(r.indexOf('APPROVED')<0)throw new Error('L3 未自动通过');
  });

  await step('切换李四 AUDITOR',async()=>{
    await page.evaluate(()=>switchRole('AUDITOR'));
  });
  await step('导航：授权审批',()=>page.click('[data-page="grantapprovals"]'));
  await step('授权审批 有行数',async()=>{
    const n=await page.evaluate(()=>document.querySelectorAll('#gaBody2 tr').length);
    if(!n)throw new Error('gaBody2 空');
    console.log('   审批行数:',n);
  });
  await step('打开授权详情',async()=>{
    await page.evaluate(()=>openGrantReq('GR20261025002'));
    const t=await page.evaluate(()=>document.getElementById('grantDetailWrap').innerText.slice(0,60));
    console.log('   详情首行:',t.replace(/\n/g,' | '));
  });

  await step('导航：审计日志',()=>page.click('[data-page="audit"]'));
  for(const t of ['query','change','export','db','alert','recon','all']){
    await step('审计 tab: '+t,()=>page.evaluate(k=>auditTab(k),t));
  }

  await step('切换王五 ADMIN',()=>page.evaluate(()=>switchRole('ADMIN')));
  await step('导航：系统管理',()=>page.click('[data-page="admin"]'));
  for(const t of ['ds','grants','sensitive','converge','auditor','cfg','users']){
    await step('管理 tab: '+t,()=>page.evaluate(k=>adminTab(k),t));
  }

  await step('工作台：执行变更 SQL（触发拦截）',async()=>{
    await page.evaluate(()=>{go('workbench');wbEd.set('UPDATE t_order SET status=\'X\' WHERE 1=1;');updateStmtLit();runSQL();});
  });
  await step('拦截弹窗内容',async()=>{
    const t=await page.evaluate(()=>document.getElementById('blkScope').innerText.replace(/\n/g,' | '));
    console.log('   可写集合:',t.slice(0,120));
  });
  await step('拦截 → 申请权限',()=>page.evaluate(()=>blockToGrant()));
  await step('导出管控弹窗',async()=>{
    await page.evaluate(()=>{go('workbench');doExport();});
    const t=await page.evaluate(()=>document.getElementById('expBody').innerText.replace(/\n/g,' | '));
    console.log('   导出:',t.slice(0,120));
  });

  await step('工单页：新建工单 + 预检',async()=>{
    await page.evaluate(()=>{go('newticket');ntEd.set(DEMOS.single);runPrecheck();});
    const t=await page.evaluate(()=>document.getElementById('precheckBody').innerText.replace(/\n/g,' | '));
    console.log('   预检:',t.slice(0,260));
  });
  await step('工单列表渲染',async()=>{
    await page.evaluate(()=>go('tickets'));
    const n=await page.evaluate(()=>document.querySelectorAll('#ticketBody tr').length);
    console.log('   工单行数:',n);
  });
  await step('工单详情',async()=>{
    await page.evaluate(()=>openTicket(tickets[0].no));
    const t=await page.evaluate(()=>document.getElementById('detailWrap').innerText.replace(/\n/g,' | '));
    console.log('   详情:',t.slice(0,160));
  });

  /* ---------- 回滚（P0.5：FR-4.13 执行前备份 / FR-4.16 一键回滚） ---------- */
  await step('预置回滚工单（种子数据）',async()=>{
    const r=await page.evaluate(()=>{
      const nt=tickets.find(x=>x.kind==='ROLLBACK');
      return nt?nt.no+' / 来源 '+nt.rollbackOf+' / '+nt.status+' / SQL='+nt.sqls.length:'无';
    });
    console.log('   ',r);
    if(r.indexOf('无')>=0)throw new Error('未预置回滚工单');
  });
  await step('回滚工单详情（横幅 + 反向 SQL）',async()=>{
    const no=await page.evaluate(()=>tickets.find(x=>x.kind==='ROLLBACK').no);
    await page.evaluate(n=>openTicket(n),no);
    const t=await page.evaluate(()=>document.getElementById('detailWrap').innerText.replace(/\n/g,' | '));
    console.log('   详情:',t.slice(0,200));
    if(t.indexOf('回滚快速审批通道')<0)throw new Error('缺少回滚横幅');
  });
  await step('备份与回滚卡片（已成功工单）',async()=>{
    await page.evaluate(()=>openTicket('T202610210006'));
    const r=await page.evaluate(()=>{
      const x=tickets.find(v=>v.no==='T202610210006');
      return '备份='+(x.backup?x.backup.id:'无')+' 方式='+(x.backup?x.backup.modeText:'—')+' 回滚SQL='+(x.backup?x.backup.rbsqls.length:0);
    });
    console.log('   ',r);
    if(r.indexOf('备份=无')>=0)throw new Error('缺少备份快照');
    const t=await page.evaluate(()=>document.getElementById('detailWrap').innerText);
    if(t.indexOf('备份与回滚')<0)throw new Error('详情未渲染备份卡');
  });
  await step('一键回滚 → 生成回滚工单（低门槛通道）',async()=>{
    await page.evaluate(()=>{openTicket('T202610210006');openRollback('T202610210006');});
    const body=await page.evaluate(()=>document.getElementById('rbBody').innerText.replace(/\n/g,' | '));
    console.log('   弹窗:',body.slice(0,160));
    if(body.indexOf('低门槛')<0)throw new Error('弹窗未说明低门槛通道');
    await page.evaluate(()=>confirmRollback());
    const r=await page.evaluate(()=>{
      const nt=tickets.find(x=>x.kind==='ROLLBACK'&&x.rollbackOf==='T202610210006');
      return nt?nt.no+' / '+nt.status+' / SQL='+nt.sqls.length+' / '+nt.flow[1].a:'无';
    });
    console.log('   回滚工单:',r);
    if(r.indexOf('PENDING')<0)throw new Error('回滚工单未创建');
  });
  await step('执行前备份（触发执行时自动生成快照）',async()=>{
    await page.evaluate(()=>{openTicket('T202610200011');simulateExec('T202610200011');});
    const r=await page.evaluate(()=>{
      const x=tickets.find(v=>v.no==='T202610200011');
      return '备份='+(x.backup?x.backup.id:'无')+' 方式='+(x.backup?x.backup.modeText:'—')+' 行数='+(x.backup?x.backup.rows:'—')+' 回滚SQL='+(x.backup?x.backup.rbsqls.length:0);
    });
    console.log('   ',r);
    if(r.indexOf('备份=无')>=0)throw new Error('执行前未生成备份');
    await page.waitForTimeout(1800);
  });
  await step('工作台 demo 按钮 ×5（张三 USER）',async()=>{
    await page.evaluate(()=>{switchRole('USER');go('workbench');});
    for(const k of ['select','update','danger','pseudo','single']){
      await page.evaluate(k=>{loadDemo(k);},k);
      const t=await page.evaluate(()=>document.getElementById('stmtLv').innerText.replace(/\n/g,' '));
      console.log('   '+k+' → '+t);
    }
  });
  await step('工单预检命中授权免审（张三 · single）',async()=>{
    await page.evaluate(()=>{go('newticket');ntEd.set(DEMOS.single);runPrecheck();});
    const g=await page.evaluate(()=>__ntGrant?__ntGrant.id+' / 免审='+__ntGrant.autoApprove:'null');
    console.log('   命中授权:',g);
    if(g==='null')throw new Error('未命中授权');
  });
  await step('切换数据源 wbDs',async()=>{
    await page.evaluate(()=>go('workbench'));
    await page.selectOption('#wbDs',{index:1});
    const t=await page.evaluate(()=>document.getElementById('tree').innerText.split('\n').slice(0,4).join(' | '));
    console.log('   对象树:',t);
  });

  console.log('\n===== 错误汇总 ('+errs.length+') =====');
  errs.slice(0,30).forEach(e=>console.log(e));
  await browser.close();
})();
