const {chromium}=require(require('child_process').execSync('npm root -g').toString().trim()+'/playwright');
const path=require('path');
const OUT=path.resolve(__dirname,'_shots');
require('fs').mkdirSync(OUT,{recursive:true});

(async()=>{
  const browser=await chromium.launch();
  const page=await browser.newPage({viewport:{width:1600,height:950},deviceScaleFactor:1});
  const errs=[];
  page.on('pageerror',e=>errs.push('PAGEERROR: '+e.message));
  const url='file:///'+path.resolve(__dirname,'index.html').replace(/\\/g,'/');
  await page.goto(url);
  await page.waitForTimeout(500);
  await page.selectOption('#loginRole','USER');
  await page.click('text=模拟扫码成功，进入客户端');
  await page.waitForTimeout(400);

  const shot=async(name)=>{await page.waitForTimeout(300);await page.evaluate(()=>document.querySelectorAll('.toast').forEach(t=>t.remove()));await page.screenshot({path:path.join(OUT,name+'.png')});console.log('📷',name)};

  // 1. 我的权限
  await page.click('[data-page="mygrants"]');
  await shot('01-我的权限');

  // 2. 申请授权（含评估）
  await page.click('#pg-mygrants button:has-text("申请授权")');
  await page.evaluate(()=>{gaEd.set("UPDATE t_order SET status = 'CANCELED', updated_at = NOW() WHERE order_no = 'SO202610220091';");gaRefresh();});
  await shot('02-申请授权-评估');

  // 3. 拦截弹窗
  await page.evaluate(()=>{go('workbench');loadDemo('pseudo');runSQL();});
  await shot('03-变更拦截-可写集合');
  await page.evaluate(()=>{closeModal('mBlock');document.querySelectorAll('.toast').forEach(t=>t.remove());});

  // 4. 授权审批（李四）
  await page.evaluate(()=>{switchRole('AUDITOR');go('grantapprovals');});
  await shot('04-授权审批');

  // 5. 授权详情
  await page.evaluate(()=>openGrantReq('GR20261025002'));
  await shot('05-授权详情-L1');

  // 6. 审计 - 双源对账
  await page.evaluate(()=>{go('audit');auditTab('recon');});
  await shot('06-审计-双源对账');

  // 7. 审计 - 全部
  await page.evaluate(()=>auditTab('all'));
  await shot('07-审计-全部');

  // 8. 管理 - 授权管理台
  await page.evaluate(()=>{switchRole('ADMIN');go('admin');adminTab('grants');});
  await shot('08-管理-授权管理台');

  // 9. 管理 - 权限收敛看板
  await page.evaluate(()=>adminTab('converge'));
  await shot('09-管理-权限收敛');

  // 10. 管理 - 敏感表
  await page.evaluate(()=>adminTab('sensitive'));
  await shot('10-管理-敏感表');

  // 11. 工单详情
  await page.evaluate(()=>{switchRole('AUDITOR');openTicket('T202610220001');});
  await shot('11-工单详情');

  // 12. 导出管控
  await page.evaluate(()=>{go('workbench');doExport();});
  await shot('12-导出管控');
  await page.evaluate(()=>closeModal('mExport'));

  // 13. 工单详情（已成功 · 备份与回滚卡）
  await page.evaluate(()=>{switchRole('USER');openTicket('T202610210006');});
  await shot('13-工单详情-备份与回滚');

  // 14. 一键回滚弹窗
  await page.evaluate(()=>openRollback('T202610210006'));
  await shot('14-一键回滚弹窗');
  await page.evaluate(()=>closeModal('mRollback'));

  // 15. 回滚工单详情
  await page.evaluate(()=>{const t=tickets.find(x=>x.kind==='ROLLBACK');openTicket(t.no);});
  await shot('15-回滚工单详情');

  // 16. 工单列表（含回滚工单标记）
  await page.evaluate(()=>{go('tickets');});
  await shot('16-工单列表');

  console.log('\n错误:',errs.length);
  errs.forEach(e=>console.log(e));
  await browser.close();
})();
