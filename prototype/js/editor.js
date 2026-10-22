/* ============================================================
   editor.js · SQL 编辑器组件（语法高亮 / 行号 / 多实例复用）
             + 语句分类器 SqlGuard（演示本地拦截层）
============================================================ */

const KW=/^(SELECT|FROM|WHERE|UPDATE|DELETE|INSERT|INTO|VALUES|SET|AND|OR|ORDER|GROUP|BY|LIMIT|OFFSET|JOIN|LEFT|RIGHT|INNER|OUTER|ON|AS|CREATE|TABLE|ALTER|DROP|TRUNCATE|RENAME|INDEX|ADD|COLUMN|UNIQUE|KEY|PRIMARY|SHOW|EXPLAIN|DESC|DESCRIBE|USE|NOT|NULL|LIKE|IN|BETWEEN|IS|FOR|IF|EXISTS|DEFAULT|INTERVAL|DISTINCT|CASE|WHEN|THEN|END|BEGIN|COMMIT|ROLLBACK)$/i;
const FN=/^(NOW|CURDATE|CONCAT|IFNULL|DATE_SUB|DATE_FORMAT|COUNT|SUM|AVG|MAX|MIN|SUBSTRING|UPPER|LOWER)$/;

/* 简易 SQL 语法高亮（逐字符扫描，安全转义，不破坏标签） */
function hlSQL(sql){
  let out='',i=0;
  while(i<sql.length){
    const ch=sql[i];
    if(ch==='-'&&sql[i+1]==='-'){                       /* 行注释 */
      let j=sql.indexOf('\n',i);if(j<0)j=sql.length;
      out+=`<span class="tok-cmt">${esc(sql.slice(i,j))}</span>`;i=j;continue;
    }
    if(ch==="'"){                                       /* 字符串 */
      let j=i+1;while(j<sql.length&&sql[j]!=="'")j++;
      out+=`<span class="tok-str">${esc(sql.slice(i,j+1))}</span>`;i=j+1;continue;
    }
    if(/[0-9]/.test(ch)&&!/\w/.test(sql[i-1]||' ')){    /* 数字 */
      let j=i;while(j<sql.length&&/[0-9.]/.test(sql[j]))j++;
      out+=`<span class="tok-num">${esc(sql.slice(i,j))}</span>`;i=j;continue;
    }
    if(/[A-Za-z_]/.test(ch)){                           /* 标识符/关键字/函数 */
      let j=i;while(j<sql.length&&/\w/.test(sql[j]))j++;
      const w=sql.slice(i,j);
      out+=KW.test(w)?`<span class="tok-kw">${w}</span>`:FN.test(w)?`<span class="tok-fn">${w}</span>`:esc(w);
      i=j;continue;
    }
    out+=esc(ch);i++;
  }
  return out;
}

/*
 * 创建一个编辑器实例
 * ids:{gut,pre,ta,onRun?}  返回 {set,get,ta}
 * 结构约定：<div class="editor"> 内含 .gutter + .ed-scroll>(pre+textarea)
 */
function makeEditor(ids){
  const gut=$(ids.gut),pre=$(ids.pre),ta=$(ids.ta);
  function render(){
    pre.innerHTML=hlSQL(ta.value)+'\n';
    const n=ta.value.split('\n').length;
    let g='';for(let k=1;k<=n;k++)g+=k+'\n';
    gut.textContent=g;
  }
  ta.addEventListener('input',render);
  ta.addEventListener('scroll',()=>{
    pre.scrollTop=ta.scrollTop;pre.scrollLeft=ta.scrollLeft;gut.scrollTop=ta.scrollTop;
  });
  ta.addEventListener('keydown',e=>{
    if(e.key==='Enter'&&(e.ctrlKey||e.metaKey)){e.preventDefault();ids.onRun&&ids.onRun();}
  });
  render();
  return {
    set(v){ta.value=v;render();ta.scrollTop=0;},
    get:()=>ta.value,
    ta,
  };
}

/* 语句分类（演示本地 SqlGuard：白名单只读；解析失败按写处理 fail-safe） */
function classify(sql){
  return sql.split(/;\s*\n/)
    .map(s=>s.replace(/--[^\n]*/g,'').trim())
    .filter(s=>s.replace(/\s/g,''))
    .map(s=>{
      const m=s.match(/^(SELECT|SHOW|EXPLAIN|DESC|DESCRIBE|USE|INSERT|UPDATE|DELETE|REPLACE|CREATE|ALTER|DROP|TRUNCATE|RENAME)\b/i);
      const type=m?m[1].toUpperCase():'UNKNOWN';
      let ro=['SELECT','SHOW','EXPLAIN','DESC','DESCRIBE','USE'].includes(type);
      if(/FOR\s+UPDATE/i.test(s))ro=false;   /* SELECT ... FOR UPDATE 按写处理 */
      if(type==='UNKNOWN')ro=false;          /* 解析失败 → 写（fail-safe） */
      return{sql:s,type,readonly:ro};
    });
}
