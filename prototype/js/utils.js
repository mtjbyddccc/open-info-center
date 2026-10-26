/* ============================================================
   utils.js · 通用工具（DOM / 转义 / 徽章 / Toast / 弹窗）
============================================================ */
const $=id=>document.getElementById(id);

function esc(s){
  return String(s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;');
}
/* 字典元数据 → 徽章 HTML，如 badge(ST.PENDING) */
function badge(meta){return `<span class="badge b-${meta.c}">${meta.t}</span>`;}

function toast(msg,type){
  const t=document.createElement('div');
  t.className='toast '+(type||'ok');
  t.textContent=msg;
  $('toast-box').appendChild(t);
  setTimeout(()=>t.remove(),2600);
}
function openModal(id){$(id).classList.add('show');}
function closeModal(id){$(id).classList.remove('show');}
/* 时间：返回 mm-dd hh:mm 演示格式 */
function nowStamp(){
  const n=new Date();
  const p=v=>String(v).padStart(2,'0');
  return `${p(n.getMonth()+1)}-${p(n.getDate())} ${p(n.getHours())}:${p(n.getMinutes())}`;
}
