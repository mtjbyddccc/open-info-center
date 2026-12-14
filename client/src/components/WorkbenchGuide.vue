<script setup lang="ts">
/**
 * WorkbenchGuide · SQL 工作台操作手册（弹窗内容）
 *
 * <p>为什么手册要放在应用里、而不是只留一份 doc/*.md：
 * 客户端是打包分发的桌面程序，使用者看不到仓库里的 Markdown。
 * 入口挂在**应用顶部导航栏**（`MainLayout` 顶栏右侧「操作手册」按钮），全站任意页面都能翻到。
 *
 * <p>内容与 `doc/sql工作台操作手册.md` 保持一致 —— 改一处记得同步另一处。
 */
import AppModal from '@/components/AppModal.vue'

defineProps<{ show: boolean }>()
const emit = defineEmits<{ (e: 'close'): void; (e: 'tour'): void }>()
</script>

<template>
  <AppModal :show="show" wide title="SQL 工作台 · 操作手册" @close="emit('close')">
    <div class="guide">
      <!--
        「演示一遍」放在正文最前面：手册是给「想起来要查」的人看的，
        而第一次用的用户根本不知道该查哪一段 —— 引导能直接把界面指给他看。
      -->
      <div class="guide-cta">
        <div>
          <b>第一次用？</b> 点右边按钮，我带你走一遍界面，9 步大约 1 分钟。
        </div>
        <button class="btn btn-primary btn-sm" type="button" @click="emit('tour')">▶ 演示一遍</button>
      </div>

      <h4>1. 界面分区</h4>
      <ul>
        <li><b>左侧「对象浏览」</b>：列出你有权限的数据源与表。宽度可拖动，双击分隔条恢复默认（拖动时显示一条预览线，松手才生效）。</li>
        <li><b>中间编辑器</b>：多标签页，每个标签页<b>独立绑定一个数据源</b>，切标签页即切库。</li>
        <li><b>下方结果区</b>：结果 / 消息 / 查询历史 三个页签，按标签页各自保留。</li>
      </ul>

      <h4>2. 执行 SQL</h4>
      <table class="g-tbl">
        <thead>
          <tr><th>操作</th><th>执行范围</th></tr>
        </thead>
        <tbody>
          <tr><td><span class="kbd">Ctrl</span>+<span class="kbd">Enter</span></td><td>有选中则跑选中；否则只跑<b>光标所在的那一条语句</b></td></tr>
          <tr><td><span class="kbd">Ctrl</span>+<span class="kbd">Shift</span>+<span class="kbd">Enter</span></td><td>强制执行<b>编辑器全文</b>（忽略选区）</td></tr>
          <tr><td><span class="kbd">F5</span></td><td>有选中跑选中，否则跑全文（老习惯保留）</td></tr>
          <tr><td>顶栏「▶ 执行」</td><td>同 <span class="kbd">F5</span></td></tr>
        </tbody>
      </table>
      <p class="tip">
        编辑器里残留的选区（例如点表名后自动选中的 <code>*</code>）不算有效语句，会被自动忽略并提示，不会把
        <code>*</code> 当成 SQL 发给服务端。
      </p>

      <h4>3. 编辑器技巧</h4>
      <ul>
        <li><b>自动补全</b>：<span class="kbd">Ctrl</span>+<span class="kbd">Space</span> 唤出；支持关键字、表名，敲完 <code>表.</code> 后补该表的列。</li>
        <li><b>注释</b>：<span class="kbd">Ctrl</span>+<span class="kbd">/</span> 对选中行（或当前行）加/去 <code>--</code> 注释。</li>
        <li><b>格式化</b>：顶栏「格式化」把关键字大写并整理缩进。注意它只调整写法，<b>不改变语义</b>。</li>
        <li><b>光标位置</b>：顶栏右侧实时显示「第 N 行 M 列」，长 SQL 排错时用得上。</li>
        <li><b>查找</b>：<span class="kbd">Ctrl</span>+<span class="kbd">F</span> 在编辑器内查找替换。</li>
      </ul>

      <h4>4. 对象树怎么用</h4>
      <ul>
        <li><b>单击表名</b>：自动生成一条可执行的查询（已选中占位符 <code>*</code>）。</li>
        <li><b>Alt+单击表名</b>：只把表名插入到光标处，不覆盖已有内容。</li>
        <li><b>右键表名</b>：查询前 100 行 / 查看表结构 / 生成 INSERT 模板 / 生成 UPDATE 模板 / 复制表名 / 复制全名 / 收藏 / 刷新本库表清单。</li>
        <li><b>点 ☆</b>：收藏该表，收藏项<b>固定在列表顶部</b>（本机记住，跨重启保留）。</li>
        <li><b>单击「结构」</b>：弹出该表的字段清单（字段名、类型、可空），数据实时从目标库读取。</li>
        <li><b>搜索框</b>：按表名过滤，右侧显示「命中数/总数」。</li>
        <li><b>数据源行上的 ⟳</b>：只刷新这个库的表清单（不动数据源授权）。</li>
        <li><b>标题栏的 ⟳</b>：整体重新拉取数据源与表清单。工作台是缓存的，管理员改了你的授权后必须先点它。</li>
      </ul>

      <h4>5. 标签页</h4>
      <ul>
        <li><b>＋</b> 新建查询；<b>中键单击</b>标签页可直接关闭。</li>
        <li>标签上的小圆点颜色 = 该库的分级（<b>绿 L1 开发测试库 / 黄 L2 一般业务库 / 红 L3 核心生产库</b>）。</li>
        <li>
          <b>打开 / 保存 / 另存为</b>：标签栏右侧按钮。打开（<span class="kbd">Ctrl</span>+<span class="kbd">O</span>）可多选
          <code>.sql</code> / <code>.txt</code>，空标签页原地载入、否则新开；保存（<span class="kbd">Ctrl</span>+<span class="kbd">S</span>）
          首次弹框、之后静默写回关联文件；另存为用 <span class="kbd">Ctrl</span>+<span class="kbd">Shift</span>+<span class="kbd">S</span>。
        </li>
        <li>标签标题显示关联文件名；有未保存修改时标题后出现 <b>●</b>，保存后消失。也可以把 SQL 文件<b>直接拖进编辑区</b>导入。</li>
      </ul>

      <h4>6. 结果集操作</h4>
      <ul>
        <li><b>排序</b>：点列头循环切换 升序 → 降序 → 取消；空值与 NULL 恒排最后。</li>
        <li><b>筛选</b>：结果区页签行中间的筛选条（常驻）→ 选列、选条件（包含/等于/不等于/为空/不为空）→ 添加。多列为「且」关系，条件以标签显示，点 × 移除。</li>
        <li><b>列宽</b>：拖动列表头右边缘的分隔线调整；<b>双击</b>该分隔线恢复自适应。</li>
        <li><b>行高</b>：右上「舒适 / 紧凑」切换，宽表想一屏多看几行时用紧凑。</li>
        <li><b>还原</b>：出现排序/筛选/列宽改动后，右上会出现「还原」，一键回到原始视图。</li>
        <li><b>单击单元格</b>：复制该单元格内容。</li>
        <li>
          <b>右键单元格</b>：复制单元格 / 复制整行（TSV，可直接粘 Excel）/ 复制整列 / 复制为 IN 列表 /
          复制为 INSERT 语句 / 复制全部列名。
        </li>
        <li><b>查询历史</b>：结果区「查询历史」页签，点行尾「载入」把该 SQL 放回新标签页。记录只截断保留前 200 字符。</li>
      </ul>

      <h4>7. 导出</h4>
      <ul>
        <li>顶栏「导出」先向服务端确认三态：<b>直接导出 / 需审批 / 拒绝</b>，不会绕过敏感表与行数阈值。</li>
        <li>导出的是<b>当前视图</b>：排序、筛选后的行就是文件里的行，报给审计的行数也一致。</li>
        <li>导出事件会写入审计，包含操作人、表名、行数、文件指纹。</li>
      </ul>

      <h4>8. 执行上限</h4>
      <p>
        顶栏「上限」可以调<b>最多返回行数</b>（200 / 1000 / 5000 / 10000）与<b>超时时间</b>（10 / 30 / 60 / 120 秒），
        选择会被本机记住。结果被截断时「消息」页会提示。
      </p>

      <h4>9. 变更语句怎么走</h4>
      <ul>
        <li><b>L1 开发测试库</b>：普通变更走免审批直通，但<b>仍会建单留痕</b>；无 WHERE 的 UPDATE/DELETE、DROP、DDL 仍需审批。</li>
        <li><b>L2 / L3</b>：客户端<b>不允许直连执行</b>，会弹出拦截框：可「转为工单」提交审批，或让管理员为你开通授权。</li>
        <li>审批通过后，回到工单详情由你点击执行 —— 审批和执行是两个动作。</li>
        <li>所有等级/审批人数都来自服务端判定，弹窗里的数字不是前端算的。</li>
      </ul>

      <h4>10. 常见问题</h4>
      <dl>
        <dt>点了执行没反应？</dt>
        <dd>看下方「消息」页签。常见原因是：数据源未加载完、SQL 不完整、或当前只有变更语句被拦截。</dd>

        <dt>为什么只跑了一句？</dt>
        <dd>
          用了 <span class="kbd">Ctrl</span>+<span class="kbd">Enter</span>，它默认只跑光标所在语句。要跑全文用
          <span class="kbd">Ctrl</span>+<span class="kbd">Shift</span>+<span class="kbd">Enter</span>。
        </dd>

        <dt>结果只有 1000 行？</dt>
        <dd>被行数上限截断。加 <code>WHERE</code> 缩小范围，或在顶栏「上限」调大。</dd>

        <dt>提示「跨中心访问 L2+ 表」被拦？</dt>
        <dd>该表被标了敏感等级，跨数据源访问敏感表需要走审批或申请授权，详情见「消息」页签。</dd>

        <dt>能在客户端直接连库吗？</dt>
        <dd>不能。所有查询都由服务端用只读账号代执行，客户端只发 SQL 拿结果，不持有库口令。</dd>
      </dl>
    </div>
  </AppModal>
</template>

<style scoped>
.guide {
  max-height: min(66vh, 620px);
  overflow: auto;
  padding-right: 6px;
  font-size: 13px;
  line-height: 1.75;
  color: var(--text);
}
.guide h4 {
  margin: 16px 0 6px;
  font-size: 13px;
  color: var(--primary);
  border-left: 3px solid var(--primary);
  padding-left: 7px;
}
.guide h4:first-child {
  margin-top: 0;
}
.guide ul {
  margin: 4px 0;
  padding-left: 20px;
}
.guide li {
  margin: 3px 0;
}
.guide p {
  margin: 4px 0;
}
.guide code {
  font-family: var(--mono);
  font-size: 12px;
  padding: 0 3px;
  background: #eef1f6;
  border-radius: 3px;
}
.guide .tip {
  color: var(--text-2);
  background: #f7f9fc;
  border-left: 3px solid var(--border-2);
  padding: 6px 10px;
  border-radius: 0 4px 4px 0;
  font-size: 12.5px;
}
/* 演示入口：放在正文首行，浅蓝底 + 主色按钮，让第一次用的人一眼看到 */
.guide-cta {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 9px 12px;
  margin-bottom: 4px;
  border-radius: 6px;
  background: linear-gradient(90deg, #eef4ff, #f8fbff);
  border: 1px solid #d8e4fb;
  font-size: 12.5px;
  color: var(--text-2);
}
.guide-cta > div {
  flex: 1;
  min-width: 0;
  line-height: 1.6;
}
.guide-cta .btn {
  flex: none;
}
.g-tbl {
  width: 100%;
  border-collapse: collapse;
  margin: 6px 0;
  font-size: 12.5px;
}
.g-tbl th,
.g-tbl td {
  border: 1px solid var(--border);
  padding: 5px 9px;
  text-align: left;
  vertical-align: top;
}
.g-tbl th {
  background: #f3f6fa;
  color: var(--text-2);
  font-weight: 600;
}
.guide dl {
  margin: 4px 0;
}
.guide dt {
  font-weight: 600;
  margin-top: 8px;
  color: var(--text);
}
.guide dd {
  margin: 2px 0 0 0;
  padding-left: 14px;
  color: var(--text-2);
}
</style>
