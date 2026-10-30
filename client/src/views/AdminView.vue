<script setup lang="ts">
/**
 * AdminView · 系统管理（9 个页签）
 * 用户与角色 / 角色权限 / 数据源授权 / 数据源管理 / 授权管理台 / 敏感表 / 权限收敛 / 审核人配置 / 系统参数
 */
import { computed, onMounted, reactive, ref } from 'vue'
import LevelBadge from '@/components/LevelBadge.vue'
import AppModal from '@/components/AppModal.vue'
import { useAuthStore } from '@/stores/auth'
import { toast } from '@/composables/useToast'
import api from '@/mock/api'
import { CONVERGE, GST, PERMS, PERM_LOCKED, SENSITIVE_TABLES, USERS, type DataSource } from '@/mock/seed'

const auth = useAuthStore()

type TabKey = 'users' | 'role' | 'grant' | 'ds' | 'grants' | 'sensitive' | 'converge' | 'auditor' | 'cfg'
const tab = ref<TabKey>('users')

const TABS: { key: TabKey; label: string }[] = [
  { key: 'users', label: '用户与角色' },
  { key: 'role', label: '角色权限' },
  { key: 'grant', label: '数据源授权' },
  { key: 'ds', label: '数据源管理' },
  { key: 'grants', label: '授权管理台' },
  { key: 'sensitive', label: '敏感表管理' },
  { key: 'converge', label: '权限收敛看板' },
  { key: 'auditor', label: '审核人配置' },
  { key: 'cfg', label: '系统参数' },
]

/* ---------------- 数据 ---------------- */
const users = ref<{ key: string; name: string; dept: string; roleTxt: string; lastLogin: string; status: 1 | 0 }[]>([])
const roles = ref<{ code: string; name: string; sys: boolean; perms: string[] }[]>([])
const dsList = ref<DataSource[]>([])
const grants = ref<Awaited<ReturnType<typeof api.grant.listAll>>>([])
const userDsGrants = ref<Awaited<ReturnType<typeof api.admin.userDsGrants>>>({})

const curRoleCode = ref('USER')
const curRole = computed(() => roles.value.find((r) => r.code === curRoleCode.value))

const curGrantUser = ref('zhangsan')

const newDsShow = ref(false)
const newDs = reactive({
  name: '',
  type: 'MySQL' as 'MySQL' | 'PostgreSQL',
  host: '',
  db: '',
  tier: 'L3' as 'L1' | 'L2' | 'L3',
  readonlyAccount: '',
  auditors: [] as string[],
})

const sysCfg = reactive({
  queryTimeout: 30,
  maxRows: 10000,
  l3MaxRows: 1,
  l2MaxRows: 10000,
  exportRowThreshold: 10000,
  ruleStatementLimit: 10,
  rollbackWindowDays: 30,
  minClientVersion: '1.0.0',
  l3DirectWrite: true,
})

async function loadAll() {
  const [u, r, d, g, udg] = await Promise.all([
    api.admin.users(),
    api.admin.roles(),
    api.ds.listAll(),
    api.grant.listAll(),
    api.admin.userDsGrants(),
  ])
  users.value = u
  roles.value = r
  dsList.value = d
  grants.value = g
  userDsGrants.value = udg
}
onMounted(loadAll)

/* ---------------- 角色权限 ---------------- */
function isLocked(code: string, perm: string) {
  return (PERM_LOCKED[code] || []).includes(perm)
}

async function togglePerm(perm: string) {
  if (!curRole.value) return
  if (isLocked(curRole.value.code, perm)) return toast('系统角色的核心权限已锁定，不可取消', 'warn')
  const perms = [...curRole.value.perms]
  const i = perms.indexOf(perm)
  if (i >= 0) perms.splice(i, 1)
  else perms.push(perm)
  await api.admin.setRolePerms(curRole.value.code, perms)
  curRole.value.perms = perms
}

/* ---------------- 数据源授权 ---------------- */
function dsGrant(userKey: string, dsName: string) {
  return userDsGrants.value[userKey]?.[dsName] || { q: 0, t: 0 }
}

async function toggleGrant(userKey: string, dsName: string, kind: 'q' | 't') {
  const cur = dsGrant(userKey, dsName)
  const next = kind === 'q' ? { q: cur.q ? 0 : 1 } : { t: cur.t ? 0 : 1 }
  await api.admin.setUserDsGrant(userKey, dsName, next)
  userDsGrants.value = await api.admin.userDsGrants()
  const after = dsGrant(userKey, dsName)
  if (kind === 'q' && after.q === 0 && after.t === 1) {
    toast('已关闭「可查询」，联动关闭「可提单」')
  }
}

/* ---------------- 数据源管理 ---------------- */
function openNewDs() {
  Object.assign(newDs, {
    name: '',
    type: 'MySQL',
    host: '',
    db: '',
    tier: 'L3',
    readonlyAccount: '',
    auditors: [],
  })
  newDsShow.value = true
}

async function saveNewDs() {
  if (!newDs.name.trim() || !newDs.host.trim() || !newDs.db.trim()) return toast('名称 / 主机 / 库名必填', 'warn')
  if (!newDs.auditors.length) return toast('至少配置 1 位审核人', 'warn')
  await api.ds.create({
    name: newDs.name,
    db: newDs.db,
    type: newDs.type,
    tier: newDs.tier,
    tierName: newDs.tier === 'L1' ? '核心生产库' : newDs.tier === 'L2' ? '业务库' : '开发测试库',
    host: newDs.host,
    readonlyAccount: newDs.readonlyAccount || 'ro_' + newDs.name,
    auditors: newDs.auditors,
    status: 1,
  })
  dsList.value = await api.ds.listAll()
  newDsShow.value = false
  toast('数据源已保存 · 已登录客户端下次刷新生效')
}

/* ---------------- 审核人配置 ---------------- */
async function toggleDsAuditor(ds: DataSource, name: string) {
  const i = ds.auditors.indexOf(name)
  if (i >= 0) {
    if (ds.auditors.length === 1) return toast('每个数据源至少保留 1 位审核人', 'warn')
    ds.auditors.splice(i, 1)
  } else {
    ds.auditors.push(name)
  }
}

const AUDITOR_POOL_NAMES = ['李四', '王五', '周八']

function fmtSize(n: number) {
  return n >= 9999999 ? '不限' : n.toLocaleString()
}
</script>

<template>
  <section id="pg-admin" class="page on">
    <div class="page-head">
      <h2>系统管理</h2>
      <span class="desc">仅管理员可见 · 权限点由服务端逐接口校验</span>
    </div>

    <div class="admin-tabs tabs">
      <div v-for="t in TABS" :key="t.key" class="tab" :class="{ on: tab === t.key }" @click="tab = t.key">
        {{ t.label }}
      </div>
    </div>

    <div class="admin-body">
      <!-- 1. 用户与角色 -->
      <div v-if="tab === 'users'" class="list-scroll">
        <table class="table">
          <thead>
            <tr><th>姓名</th><th>企微账号</th><th>部门</th><th>角色</th><th>最近登录</th><th>状态</th></tr>
          </thead>
          <tbody>
            <tr v-for="u in users" :key="u.key">
              <td><b>{{ u.name }}</b></td>
              <td class="num">{{ u.key }}</td>
              <td>{{ u.dept }}</td>
              <td><span class="badge b-blue">{{ u.roleTxt }}</span></td>
              <td class="num">{{ u.lastLogin }}</td>
              <td><span class="badge b-green">{{ u.status === 1 ? '启用' : '停用' }}</span></td>
            </tr>
          </tbody>
        </table>
        <div class="pager" style="border-top: 1px solid var(--border)">
          角色与企微账号绑定，可按企微部门做初始映射；权限调整下次请求即生效，无需重新登录。
        </div>
      </div>

      <!-- 2. 角色权限 -->
      <div v-else-if="tab === 'role'" class="perm-layout">
        <div class="perm-side">
          <div class="cap">角色（系统角色 + 自定义）</div>
          <div
            v-for="r in roles"
            :key="r.code"
            class="item"
            :class="{ on: curRoleCode === r.code }"
            @click="curRoleCode = r.code"
          >
            {{ r.name }}
            <span v-if="r.sys" class="badge b-gray" style="margin-left: auto">系统</span>
          </div>
          <div class="foot">
            <button class="btn btn-sm" style="width: 100%" @click="toast('自定义角色（P1）', 'warn')">＋ 新建角色</button>
          </div>
        </div>
        <div class="perm-main">
          <div class="perm-tip">
            角色 = 功能权限点的集合，决定「能用哪些功能」；与第 4 章「能写哪些数据」的授权体系正交。
            系统角色核心权限锁定不可编辑；客户端按权限隐藏入口（体验层），服务端逐接口校验（强制层）。
          </div>
          <table class="table perm-table">
            <thead>
              <tr><th style="width: 40%">权限点</th><th>说明</th><th style="width: 90px">启用</th></tr>
            </thead>
            <tbody>
              <tr v-for="[code, desc] in PERMS" :key="code">
                <td><b>{{ desc }}</b></td>
                <td style="color: var(--text-2); font-size: 12px">{{ code }}</td>
                <td>
                  <label style="display: flex; align-items: center; gap: 6px">
                    <input
                      type="checkbox"
                      :checked="curRole?.perms.includes(code)"
                      :disabled="isLocked(curRoleCode, code)"
                      @change="togglePerm(code)"
                    />
                    <span v-if="isLocked(curRoleCode, code)" class="lock">锁定</span>
                  </label>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>

      <!-- 3. 数据源授权 -->
      <div v-else-if="tab === 'grant'" class="list-scroll">
        <div class="filters" style="margin: 10px 12px; border-radius: 6px">
          <span style="font-size: 12.5px; color: var(--text-2)">用户</span>
          <select v-model="curGrantUser">
            <option v-for="u in users" :key="u.key" :value="u.key">{{ u.name }}（{{ u.dept }}）</option>
          </select>
          <span style="font-size: 11.5px; color: var(--text-3)">
            q = 可查询（下发只读凭证）· t = 可提单 · 开启可提单自动开启可查询；关闭可查询联动关闭可提单
          </span>
        </div>
        <table class="table">
          <thead>
            <tr><th>数据源</th><th>分级</th><th style="width: 110px">可查询</th><th style="width: 110px">可提单</th></tr>
          </thead>
          <tbody>
            <tr v-for="d in dsList" :key="d.name">
              <td><b>{{ d.name }}</b><div style="font-size: 11.5px; color: var(--text-3)">{{ d.db }}</div></td>
              <td><LevelBadge :level="d.tier" :sub="d.tierName" /></td>
              <td>
                <span class="switch" :class="{ on: dsGrant(curGrantUser, d.name).q }" @click="toggleGrant(curGrantUser, d.name, 'q')"></span>
              </td>
              <td>
                <span class="switch" :class="{ on: dsGrant(curGrantUser, d.name).t }" @click="toggleGrant(curGrantUser, d.name, 't')"></span>
              </td>
            </tr>
          </tbody>
        </table>
        <div class="pager" style="border-top: 1px solid var(--border)">
          未授权的数据源在客户端<b>不可见</b>：不下发清单与只读凭证；服务端双重校验（凭证下发 + 工单提交）。
          新用户默认无任何数据源权限，须管理员显式授权。
        </div>
      </div>

      <!-- 4. 数据源管理 -->
      <div v-else-if="tab === 'ds'" class="list-scroll">
        <div style="padding: 10px 12px; display: flex; justify-content: flex-end">
          <button class="btn btn-primary btn-sm" @click="openNewDs">＋ 新增数据源</button>
        </div>
        <table class="table">
          <thead>
            <tr><th>名称</th><th>类型</th><th>库</th><th>分级</th><th>主机</th><th>下发账号</th><th>可选审核人</th><th>状态</th></tr>
          </thead>
          <tbody>
            <tr v-for="d in dsList" :key="d.name">
              <td><b>{{ d.name }}</b></td>
              <td>{{ d.type }}</td>
              <td class="num">{{ d.db }}</td>
              <td><LevelBadge :level="d.tier" :sub="d.tierName" /></td>
              <td class="num">{{ d.host }}</td>
              <td class="num">{{ d.readonlyAccount }}</td>
              <td>
                <span v-for="a in d.auditors" :key="a" class="badge b-blue" style="margin-right: 3px">{{ a }}</span>
                <span v-if="d.auditors.length > 1" style="font-size: 11.5px; color: var(--amber)">会签</span>
              </td>
              <td><span class="badge b-green">{{ d.status === 1 ? '启用' : '停用' }}</span></td>
            </tr>
          </tbody>
        </table>
        <div class="pager" style="border-top: 1px solid var(--border)">
          账号分离：L1/L2 只读账号下发客户端、变更执行账号仅服务端持有；L3 下发读写账号（写操作直连执行，仅上报操作日志）。
        </div>
      </div>

      <!-- 5. 授权管理台 -->
      <div v-else-if="tab === 'grants'" class="list-scroll">
        <table class="table">
          <thead>
            <tr>
              <th>授权编号</th><th>主体</th><th>数据源</th><th>操作</th><th>表</th>
              <th>等级</th><th>可写集合</th><th>规模上限</th><th>有效期</th><th>命中</th><th>状态</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="g in grants" :key="g.id">
              <td class="nowrap"><span class="grant-id">{{ g.id }}</span></td>
              <td class="nowrap">{{ g.subject }}<div style="font-size: 11.5px; color: var(--text-3)">{{ g.dept }}</div></td>
              <td class="nowrap">{{ g.ds }}</td>
              <td><span class="badge b-gray">{{ g.op }}</span></td>
              <td class="nowrap">{{ g.table }}</td>
              <td><LevelBadge :level="g.level" /></td>
              <td class="scope-cell wrap">{{ g.scopeDesc }}</td>
              <td class="num nowrap">{{ fmtSize(g.maxRows) }}</td>
              <td class="num nowrap">{{ g.from }} ~ {{ g.to }}</td>
              <td class="num nowrap">{{ g.used }} 次</td>
              <td><span class="badge" :class="'b-' + GST[g.status].c">{{ GST[g.status].t }}</span></td>
            </tr>
          </tbody>
        </table>
        <div class="pager" style="border-top: 1px solid var(--border)">
          授权清单 / 批量导入导出 / 到期提醒 / 撤销 / 复核 · 撤销后正在队列中未执行的工单一并作废
        </div>
      </div>

      <!-- 6. 敏感表管理 -->
      <div v-else-if="tab === 'sensitive'" class="list-scroll">
        <table class="table">
          <thead>
            <tr><th>表</th><th>数据源</th><th>敏感列</th><th>级别</th><th>策略</th></tr>
          </thead>
          <tbody>
            <tr v-for="s in SENSITIVE_TABLES" :key="s.table + s.ds">
              <td><b>{{ s.table }}</b></td>
              <td class="nowrap">{{ s.ds }}</td>
              <td>
                <span v-for="c in s.cols.split(',').map((x) => x.trim())" :key="c" class="mask-chip">{{ c }}</span>
              </td>
              <td><span class="pii-tag badge b-amber">{{ s.lvl }}</span></td>
              <td style="font-size: 12px; color: var(--text-2)">{{ s.policy }}</td>
            </tr>
          </tbody>
        </table>
        <div class="pager" style="border-top: 1px solid var(--border)">
          敏感列默认脱敏，需显式授权才可见原值；敏感表导出默认禁止，需走数据申请流程。
        </div>
      </div>

      <!-- 7. 权限收敛看板 -->
      <div v-else-if="tab === 'converge'" class="list-scroll" style="padding: 12px">
        <div class="conv-note">
          <b>门禁说明：</b>权限收敛（回收员工个人生产库账号 + 网络层封禁非白名单直连）必须在正式上线前完成并留档。
          收敛未完成时平台只能算「合规摆设」—— 员工仍可绕开客户端直连，事故与漏日志照旧。
        </div>
        <div class="conv-bar">
          <div class="conv-card ok">
            <div class="v">{{ CONVERGE.filter((c) => c.state === 'done').length }}/{{ CONVERGE.length }}</div>
            <div class="k">已收敛数据源</div>
          </div>
          <div class="conv-card ok">
            <div class="v">{{ CONVERGE.reduce((s, c) => s + c.revoked, 0) }}</div>
            <div class="k">已回收账号数</div>
          </div>
          <div class="conv-card ok"><div class="v">100%</div><div class="k">网络封禁完成度</div></div>
        </div>
        <table class="table">
          <thead>
            <tr><th>数据源</th><th>分级</th><th>账号数</th><th>已回收</th><th>网络封禁</th><th>收敛状态</th></tr>
          </thead>
          <tbody>
            <tr v-for="c in CONVERGE" :key="c.ds">
              <td><b>{{ c.ds }}</b></td>
              <td><LevelBadge :level="c.tier" /></td>
              <td class="num">{{ c.accounts }}</td>
              <td class="num">{{ c.revoked }}</td>
              <td>{{ c.banned }}</td>
              <td><span class="badge b-green">已收敛</span></td>
            </tr>
          </tbody>
        </table>
      </div>

      <!-- 8. 审核人配置 -->
      <div v-else-if="tab === 'auditor'" class="list-scroll" style="padding: 12px">
        <div class="perm-tip" style="margin-bottom: 10px">
          每个数据源可勾选<b>多个可选审核人</b>（≥1 人）；提交人提单时从中选择，多选 = 会签（须全部通过，任一驳回即终态）。
        </div>
        <table class="table">
          <thead>
            <tr>
              <th>数据源</th>
              <th>分级</th>
              <th v-for="n in AUDITOR_POOL_NAMES" :key="n" style="width: 100px; text-align: center">{{ n }}</th>
              <th>结论</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="d in dsList" :key="d.name">
              <td><b>{{ d.name }}</b></td>
              <td><LevelBadge :level="d.tier" /></td>
              <td v-for="n in AUDITOR_POOL_NAMES" :key="n" style="text-align: center">
                <input
                  type="checkbox"
                  style="width: 15px; height: 15px; accent-color: var(--primary); cursor: pointer"
                  :checked="d.auditors.includes(n)"
                  @change="toggleDsAuditor(d, n)"
                />
              </td>
              <td style="font-size: 12px">
                {{ d.auditors.length > 1 ? `${d.auditors.length} 人 · 支持会签` : `${d.auditors.length} 人 · 单人审批` }}
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <!-- 9. 系统参数 -->
      <div v-else class="list-scroll" style="padding: 14px 16px">
        <div class="form-grid">
          <div class="field"><label>查询超时（秒）</label><input v-model.number="sysCfg.queryTimeout" class="input" /></div>
          <div class="field"><label>结果行数上限</label><input v-model.number="sysCfg.maxRows" class="input" /></div>
          <div class="field"><label>L3 单行级阈值（行）</label><input v-model.number="sysCfg.l3MaxRows" class="input" /></div>
          <div class="field"><label>L2 行集级阈值（行）</label><input v-model.number="sysCfg.l2MaxRows" class="input" /></div>
          <div class="field"><label>导出审批阈值（行）</label><input v-model.number="sysCfg.exportRowThreshold" class="input" /></div>
          <div class="field"><label>单工单语句数上限</label><input v-model.number="sysCfg.ruleStatementLimit" class="input" /></div>
          <div class="field"><label>回滚窗口（天）</label><input v-model.number="sysCfg.rollbackWindowDays" class="input" /></div>
          <div class="field"><label>客户端最低版本</label><input v-model="sysCfg.minClientVersion" class="input" /></div>
        </div>
        <div style="display: flex; align-items: center; gap: 10px; margin-bottom: 12px">
          <span class="switch" :class="{ on: sysCfg.l3DirectWrite }" @click="sysCfg.l3DirectWrite = !sysCfg.l3DirectWrite"></span>
          <span style="font-size: 12.5px; color: var(--text-2)">允许 L3 开发测试库直连写（不过工单、仅记录操作日志）</span>
        </div>
        <button class="btn btn-primary" @click="toast('系统参数已保存（演示）')">保存参数</button>
      </div>
    </div>

    <!-- 新增数据源弹窗 -->
    <AppModal :show="newDsShow" wide title="＋ 新增数据源" @close="newDsShow = false">
      <div style="display: grid; grid-template-columns: 1fr 1fr; gap: 12px">
        <div class="field"><label>名称 <span class="req">*</span></label><input v-model="newDs.name" class="input" placeholder="如 dev-user-db" /></div>
        <div class="field">
          <label>类型</label>
          <select v-model="newDs.type" class="select">
            <option>MySQL</option>
            <option>PostgreSQL</option>
          </select>
        </div>
        <div class="field"><label>主机：端口 <span class="req">*</span></label><input v-model="newDs.host" class="input" placeholder="10.30.0.22:3306" /></div>
        <div class="field"><label>库名 <span class="req">*</span></label><input v-model="newDs.db" class="input" placeholder="dev_user" /></div>
        <div class="field">
          <label>分级 <span class="req">*</span></label>
          <select v-model="newDs.tier" class="select">
            <option value="L1">L1 核心生产库（最强管控）</option>
            <option value="L2">L2 业务库（中等管控）</option>
            <option value="L3">L3 开发测试库（写可直连 · 仅记录操作日志）</option>
          </select>
        </div>
        <div class="field">
          <label>下发账号（凭证加密，不回显）</label>
          <input v-model="newDs.readonlyAccount" class="input" placeholder="L1/L2 只读账号 · L3 读写账号" />
        </div>
        <div class="field" style="grid-column: 1/-1">
          <label>可选审核人 <span class="req">*</span>
            <span style="color: var(--text-3); font-weight: 400">　至少 1 人 · 多人时提交人提单可多选（会签，须全部通过）</span>
          </label>
          <div style="display: flex; flex-wrap: wrap; gap: 8px">
            <label v-for="n in AUDITOR_POOL_NAMES" :key="n" style="display: flex; align-items: center; gap: 6px; font-size: 12.5px">
              <input v-model="newDs.auditors" type="checkbox" :value="n" />{{ n }}
            </label>
          </div>
        </div>
      </div>
      <div class="risk-line risk-MID" style="margin-top: 4px">
        <b style="flex: none">分级</b>
        <span>
          {{
            newDs.tier === 'L1'
              ? '核心生产库：全量二级审批 + 强制备份 + 自动回滚；数据库侧审计开启'
              : newDs.tier === 'L2'
                ? '业务库：人工审批（可用授权免审）；数据库侧审计按需'
                : '开发测试库：写操作允许客户端直连执行，仅记录操作日志；数据库侧审计不开'
          }}
        </span>
      </div>
      <template #footer>
        <button class="btn" @click="newDsShow = false">取消</button>
        <button class="btn" @click="toast('连接测试通过 · 延迟 2ms（演示）')">测试连接</button>
        <button class="btn btn-primary" @click="saveNewDs">保存</button>
      </template>
    </AppModal>
  </section>
</template>
