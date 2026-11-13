<script setup lang="ts">
/**
 * AdminView · 系统管理（9 个页签）
 *
 * 已接服务端（`/api/v1/admin/*`）：
 *  用户与角色 · 角色权限（只读） · 数据源授权（矩阵开关） · 数据源管理（只读） ·
 *  授权管理台 · 审核人配置
 *
 * 未接（服务端接口尚未实现，页面上明确标注，不放演示假数据）：
 *  敏感表管理 · 权限收敛看板 · 系统参数
 *
 * 权限点由服务端逐接口校验：无权限返回 40301，客户端只按 `auth.hasPerm` 隐藏入口。
 */
import { computed, onMounted, ref, watch } from 'vue'
import AppModal from '@/components/AppModal.vue'
import { useAuthStore } from '@/stores/auth'
import { toast } from '@/composables/useToast'
import adminApi, {
  PERM_LABEL,
  PERM_ORDER,
  type AdminUserItem,
  type DatasourceItem,
  type DsAuditorItem,
  type GrantItem,
  type RoleItem,
} from '@/api/admin'

const auth = useAuthStore()

type TabKey = 'users' | 'role' | 'grant' | 'ds' | 'grants' | 'sensitive' | 'converge' | 'auditor' | 'cfg'
const tab = ref<TabKey>('users')

const TABS: { key: TabKey; label: string; ready: boolean }[] = [
  { key: 'users', label: '用户与角色', ready: true },
  { key: 'role', label: '角色权限', ready: true },
  { key: 'grant', label: '数据源授权', ready: true },
  { key: 'ds', label: '数据源管理', ready: true },
  { key: 'grants', label: '授权管理台', ready: true },
  { key: 'sensitive', label: '敏感表管理', ready: false },
  { key: 'converge', label: '权限收敛看板', ready: false },
  { key: 'auditor', label: '审核人配置', ready: true },
  { key: 'cfg', label: '系统参数', ready: false },
]

/** 所有写操作共用的变更原因（审计留痕必填） */
const opReason = ref('管理台调整')

/* ================= 用户与角色 ================= */
const userRows = ref<AdminUserItem[]>([])
const userTotal = ref(0)
const userPage = ref(1)
const userSize = ref(20)
const userKeyword = ref('')
const userStatus = ref('')
const usersLoading = ref(false)
const userPageCount = computed(() => Math.max(1, Math.ceil(userTotal.value / userSize.value)))

async function loadUsers() {
  usersLoading.value = true
  try {
    const r = await adminApi.listUsers({
      keyword: userKeyword.value.trim() || undefined,
      status: userStatus.value || undefined,
      page: userPage.value,
      size: userSize.value,
    })
    userRows.value = r.records
    userTotal.value = r.total
  } catch (e) {
    toast(e instanceof Error ? e.message : '用户列表加载失败', 'warn')
  } finally {
    usersLoading.value = false
  }
}

function searchUsers() {
  userPage.value = 1
  void loadUsers()
}

function userGoPage(delta: number) {
  const next = userPage.value + delta
  if (next < 1 || next > userPageCount.value) return
  userPage.value = next
  void loadUsers()
}

/* ---- 角色编辑弹窗 ---- */
const roleEditShow = ref(false)
const roleEditUser = ref<AdminUserItem | null>(null)
const roleEditCodes = ref<string[]>([])

function openRoleEdit(u: AdminUserItem) {
  roleEditUser.value = u
  roleEditCodes.value = [...u.roleCodes]
  roleEditShow.value = true
}

function toggleRoleCode(code: string) {
  const i = roleEditCodes.value.indexOf(code)
  if (i >= 0) roleEditCodes.value.splice(i, 1)
  else roleEditCodes.value.push(code)
}

async function saveRoles() {
  const u = roleEditUser.value
  if (!u) return
  if (!opReason.value.trim()) return toast('请填写变更原因（审计留痕）', 'warn')
  try {
    const r = await adminApi.updateRoles(u.userId, roleEditCodes.value, opReason.value.trim())
    toast(`角色已更新：${r.roleCodes.length ? r.roleCodes.join('、') : '无角色'}`)
    roleEditShow.value = false
    await loadUsers()
  } catch (e) {
    toast(e instanceof Error ? e.message : '角色更新失败', 'warn')
  }
}

/* ---- 启用 / 禁用 ---- */
async function toggleStatus(u: AdminUserItem) {
  if (u.status === 'LEFT') return toast('离职状态由源系统维护，不可在平台切换', 'warn')
  if (!opReason.value.trim()) return toast('请填写变更原因（审计留痕）', 'warn')
  const next = u.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE'
  try {
    await adminApi.updateStatus(u.userId, next, opReason.value.trim())
    toast(next === 'ACTIVE' ? '已启用' : '已禁用 · 下次请求即被拦截')
    await loadUsers()
  } catch (e) {
    toast(e instanceof Error ? e.message : '状态变更失败', 'warn')
  }
}

const STATUS_LABEL: Record<string, { t: string; c: string }> = {
  ACTIVE: { t: '启用', c: 'green' },
  DISABLED: { t: '禁用', c: 'red' },
  LEFT: { t: '离职', c: 'gray' },
}
const statusOf = (s: string) => STATUS_LABEL[s] || { t: s, c: 'gray' }

/* ================= 角色权限（只读） ================= */
const roles = ref<RoleItem[]>([])
const curRoleCode = ref('')
const curRole = computed(() => roles.value.find((r) => r.roleCode === curRoleCode.value) || null)
const rolesLoading = ref(false)

async function loadRoles() {
  rolesLoading.value = true
  try {
    roles.value = await adminApi.listRoles()
    if (!curRoleCode.value && roles.value.length) curRoleCode.value = roles.value[0].roleCode
  } catch (e) {
    toast(e instanceof Error ? e.message : '角色清单加载失败', 'warn')
  } finally {
    rolesLoading.value = false
  }
}

/* ================= 数据源清单（矩阵 / 配置页共用） ================= */
const dsList = ref<DatasourceItem[]>([])
const dsLoading = ref(false)

async function loadDatasources() {
  dsLoading.value = true
  try {
    dsList.value = await adminApi.listDatasources()
  } catch (e) {
    toast(e instanceof Error ? e.message : '数据源清单加载失败', 'warn')
  } finally {
    dsLoading.value = false
  }
}

const TIER_LABEL: Record<string, string> = { L1: '核心生产', L2: '业务库', L3: '开发测试' }
const TIER_CLASS: Record<string, string> = { L1: 'b-red', L2: 'b-amber', L3: 'b-green' }

/* ================= 数据源授权矩阵 ================= */
const grantUserId = ref<number | null>(null)
const grantRows = ref<GrantItem[]>([])
const grantLoading = ref(false)

/** 某用户在某库上的整库（tableName='*'）授权状态 */
function grantState(dsId: number): { canQuery: boolean; canSubmit: boolean } {
  const hit = grantRows.value.find((g) => g.dsId === dsId && g.tableName === '*')
  return { canQuery: !!hit?.canQuery, canSubmit: !!hit?.canSubmit }
}

async function loadUserGrants() {
  if (!grantUserId.value) {
    grantRows.value = []
    return
  }
  grantLoading.value = true
  try {
    const r = await adminApi.listGrants({ userId: grantUserId.value, page: 1, size: 200 })
    grantRows.value = r.records
  } catch (e) {
    toast(e instanceof Error ? e.message : '授权加载失败', 'warn')
  } finally {
    grantLoading.value = false
  }
}

/**
 * 切换整库授权。
 *
 * 联动由服务端强制（这里只发「意图」，不要在前端自行推算联动结果）：
 *  - 开「可提单」→ 自动开「可查询」
 *  - 关「可查询」→ 自动关「可提单」
 */
async function toggleGrant(ds: DatasourceItem, kind: 'q' | 't') {
  if (!grantUserId.value) return toast('请先选择用户', 'warn')
  if (!opReason.value.trim()) return toast('请填写变更原因（审计留痕）', 'warn')
  const cur = grantState(ds.dsId)
  const next =
    kind === 'q'
      ? { canQuery: !cur.canQuery, canSubmit: cur.canSubmit }
      : { canQuery: cur.canQuery, canSubmit: !cur.canSubmit }
  try {
    await adminApi.updateGrants(
      [{ userId: grantUserId.value, dsId: ds.dsId, tableName: '*', ...next }],
      opReason.value.trim(),
    )
    await loadUserGrants()
    const after = grantState(ds.dsId)
    if (kind === 'q' && !after.canQuery && !after.canSubmit) toast('已关闭可查询，联动关闭可提单')
    else if (kind === 't' && after.canSubmit && after.canQuery && !cur.canQuery) toast('已开启可提单，联动开启可查询')
  } catch (e) {
    toast(e instanceof Error ? e.message : '授权更新失败', 'warn')
  }
}

/* ================= 授权管理台（分页明细） ================= */
const grantRowsAll = ref<GrantItem[]>([])
const grantTotal = ref(0)
const grantPage = ref(1)
const grantSize = ref(20)
const grantFilterDs = ref<number | ''>('')
const grantsLoading = ref(false)
const grantPageCount = computed(() => Math.max(1, Math.ceil(grantTotal.value / grantSize.value)))

async function loadAllGrants() {
  grantsLoading.value = true
  try {
    const r = await adminApi.listGrants({
      dsId: grantFilterDs.value === '' ? undefined : Number(grantFilterDs.value),
      page: grantPage.value,
      size: grantSize.value,
    })
    grantRowsAll.value = r.records
    grantTotal.value = r.total
  } catch (e) {
    toast(e instanceof Error ? e.message : '授权清单加载失败', 'warn')
  } finally {
    grantsLoading.value = false
  }
}

function grantGoPage(delta: number) {
  const next = grantPage.value + delta
  if (next < 1 || next > grantPageCount.value) return
  grantPage.value = next
  void loadAllGrants()
}

/* ================= 审核人配置 ================= */
const audDsId = ref<number | ''>('')
const audList = ref<DsAuditorItem[]>([])
const audLoading = ref(false)
const audKeyword = ref('')
const audCandidates = ref<AdminUserItem[]>([])
const audKind = ref<'AUDITOR' | 'OWNER'>('AUDITOR')

async function loadAuditors() {
  if (audDsId.value === '') {
    audList.value = []
    return
  }
  audLoading.value = true
  try {
    audList.value = await adminApi.listAuditors(Number(audDsId.value))
  } catch (e) {
    toast(e instanceof Error ? e.message : '审核人加载失败', 'warn')
  } finally {
    audLoading.value = false
  }
}

async function searchAudCandidates() {
  const kw = audKeyword.value.trim()
  if (!kw) return toast('请输入姓名或登录名关键词', 'warn')
  try {
    const r = await adminApi.listUsers({ keyword: kw, page: 1, size: 10 })
    audCandidates.value = r.records
    if (!r.records.length) toast('没有匹配的用户', 'warn')
  } catch (e) {
    toast(e instanceof Error ? e.message : '用户检索失败', 'warn')
  }
}

/** 全量替换式保存：未在列表中的会被置停用（不物理删除，保留审计追溯） */
async function saveAuditors(next: DsAuditorItem[], tip: string) {
  if (audDsId.value === '') return
  if (!opReason.value.trim()) return toast('请填写变更原因（审计留痕）', 'warn')
  try {
    const r = await adminApi.updateAuditors(
      Number(audDsId.value),
      next.map((a) => ({ userId: a.userId, auditorKind: a.auditorKind, isActive: a.isActive })),
      opReason.value.trim(),
    )
    toast(`${tip} · 变更 ${r.changed} 条`)
    await loadAuditors()
  } catch (e) {
    toast(e instanceof Error ? e.message : '审核人保存失败', 'warn')
  }
}

function addAuditor(u: AdminUserItem) {
  if (audList.value.some((a) => a.userId === u.userId && a.isActive)) {
    return toast('该用户已在候选池中', 'warn')
  }
  const next = audList.value.filter((a) => a.userId !== u.userId)
  next.push({
    id: 0,
    dsId: Number(audDsId.value),
    userId: u.userId,
    userName: u.name,
    deptName: u.deptName,
    auditorKind: audKind.value,
    isActive: true,
  })
  void saveAuditors(next, `已加入 ${u.name}`)
  audCandidates.value = []
  audKeyword.value = ''
}

function removeAuditor(a: DsAuditorItem) {
  const next = audList.value.filter((x) => x.userId !== a.userId)
  if (!next.filter((x) => x.isActive).length) {
    return toast('每个数据源至少保留 1 位审核人', 'warn')
  }
  void saveAuditors(next, `已移出 ${a.userName || a.userId}`)
}

function toggleAuditorKind(a: DsAuditorItem) {
  const next = audList.value.map((x) =>
    x.userId === a.userId
      ? { ...x, auditorKind: x.auditorKind === 'AUDITOR' ? 'OWNER' : 'AUDITOR' }
      : x,
  )
  audList.value = next
  void saveAuditors(next, `已切换 ${a.userName || a.userId} 的审核角色`)
}

const activeAuditorCount = computed(() => audList.value.filter((a) => a.isActive).length)

/* ================= 初始化 / 页签切换 ================= */
async function loadAll() {
  await Promise.all([loadUsers(), loadRoles(), loadDatasources()])
  if (!grantUserId.value && userRows.value.length) {
    grantUserId.value = userRows.value[0].userId
  }
  await Promise.all([loadUserGrants(), loadAllGrants()])
  if (audDsId.value === '' && dsList.value.length) {
    audDsId.value = dsList.value[0].dsId
    await loadAuditors()
  }
}

onMounted(loadAll)

watch(tab, (t) => {
  if (t === 'users') void loadUsers()
  else if (t === 'role') void loadRoles()
  else if (t === 'grants') void loadAllGrants()
  else if (t === 'auditor' && audDsId.value !== '') void loadAuditors()
})

watch(grantUserId, () => void loadUserGrants())
watch(audDsId, () => void loadAuditors())

/* 权限不足时整页兜底（菜单已隐藏，这里防手工改路由） */
const canView = computed(() => auth.hasPerm('usermgr') || auth.hasPerm('role') || auth.hasPerm('grant'))
</script>

<template>
  <section id="pg-admin" class="page on">
    <div class="page-head">
      <h2>系统管理</h2>
      <span class="desc">仅管理员可见 · 权限点由服务端逐接口校验</span>
      <div class="spacer"></div>
      <span style="font-size: 12px; color: var(--text-2)">变更原因</span>
      <input v-model="opReason" class="input" style="width: 220px" placeholder="审计留痕（必填）" />
    </div>

    <div v-if="!canView" class="list-card">
      <div class="loading-cell" style="padding: 40px 0">你没有管理台权限（需 usermgr / role / grant 之一）</div>
    </div>

    <template v-else>
      <div class="admin-tabs tabs">
        <div v-for="t in TABS" :key="t.key" class="tab" :class="{ on: tab === t.key }" @click="tab = t.key">
          {{ t.label }}
          <span v-if="!t.ready" class="badge b-gray" style="margin-left: 4px; font-size: 10px">P1</span>
        </div>
      </div>

      <div class="admin-body">
        <!-- ============ 1. 用户与角色 ============ -->
        <div v-if="tab === 'users'" class="list-scroll">
          <div class="filters">
            <input v-model="userKeyword" class="input" placeholder="姓名 / 登录名 / 工号" @keyup.enter="searchUsers" />
            <select v-model="userStatus" @change="searchUsers">
              <option value="">全部状态</option>
              <option value="ACTIVE">启用</option>
              <option value="DISABLED">禁用</option>
              <option value="LEFT">离职</option>
            </select>
            <button class="btn btn-sm btn-primary" :disabled="usersLoading" @click="searchUsers">查询</button>
            <span v-if="usersLoading" style="font-size: 12px; color: var(--text-2)">加载中…</span>
          </div>
          <table class="table">
            <thead>
              <tr>
                <th>姓名</th>
                <th>登录名</th>
                <th>部门</th>
                <th>角色</th>
                <th>手机号</th>
                <th class="num">已授权库</th>
                <th>状态</th>
                <th style="width: 140px">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="u in userRows" :key="u.userId">
                <td><b>{{ u.name }}</b></td>
                <td class="num">{{ u.username }}</td>
                <td>{{ u.deptName || '—' }}</td>
                <td>
                  <span v-for="c in u.roleCodes" :key="c" class="badge b-blue" style="margin-right: 3px">{{ c }}</span>
                  <span v-if="!u.roleCodes.length" style="color: var(--text-3); font-size: 12px">无角色</span>
                </td>
                <td class="num">{{ u.mobile || '—' }}</td>
                <td class="num">{{ u.dsGrantCount }}</td>
                <td>
                  <span class="badge" :class="'b-' + statusOf(u.status).c">{{ statusOf(u.status).t }}</span>
                </td>
                <td>
                  <button class="btn btn-sm" @click="openRoleEdit(u)">改角色</button>
                  <button
                    v-if="u.status !== 'LEFT'"
                    class="btn btn-sm"
                    style="margin-left: 4px"
                    @click="toggleStatus(u)"
                  >
                    {{ u.status === 'ACTIVE' ? '禁用' : '启用' }}
                  </button>
                </td>
              </tr>
              <tr v-if="!userRows.length && !usersLoading">
                <td colspan="8" class="loading-cell">没有符合条件的用户</td>
              </tr>
            </tbody>
          </table>
          <div class="pager" style="border-top: 1px solid var(--border)">
            <span>共 {{ userTotal }} 人 · 账号由 OA 源系统主导，平台只做角色与状态调整，不新增/删除</span>
            <div class="spacer"></div>
            <button class="btn btn-sm" :disabled="userPage <= 1 || usersLoading" @click="userGoPage(-1)">上一页</button>
            <span style="margin: 0 8px">{{ userPage }} / {{ userPageCount }}</span>
            <button class="btn btn-sm" :disabled="userPage >= userPageCount || usersLoading" @click="userGoPage(1)">下一页</button>
          </div>
        </div>

        <!-- ============ 2. 角色权限（只读） ============ -->
        <div v-else-if="tab === 'role'" class="perm-layout">
          <div class="perm-side">
            <div class="cap">角色（系统角色）</div>
            <div
              v-for="r in roles"
              :key="r.roleCode"
              class="item"
              :class="{ on: curRoleCode === r.roleCode }"
              @click="curRoleCode = r.roleCode"
            >
              {{ r.roleName }}
              <span v-if="r.isLocked" class="badge b-gray" style="margin-left: auto">锁定</span>
            </div>
            <div v-if="!roles.length && !rolesLoading" class="foot" style="font-size: 12px; color: var(--text-3)">
              无角色数据
            </div>
          </div>
          <div class="perm-main">
            <div class="perm-tip">
              角色 = 功能权限点的集合，决定「能用哪些功能」；与「能碰哪些数据」的授权体系正交。
              <b>Phase 1 权限点写在服务端 `RolePerms` 代码里，管理台只读展示，暂不提供在线编辑。</b>
            </div>
            <table class="table perm-table">
              <thead>
                <tr>
                  <th style="width: 46%">权限点</th>
                  <th>短码</th>
                  <th style="width: 90px">持有</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="code in PERM_ORDER" :key="code">
                  <td><b>{{ PERM_LABEL[code] }}</b></td>
                  <td style="color: var(--text-2); font-size: 12px">{{ code }}</td>
                  <td>
                    <span v-if="curRole?.perms.includes(code)" class="badge b-green">已授予</span>
                    <span v-else style="color: var(--text-3)">—</span>
                  </td>
                </tr>
              </tbody>
            </table>
            <div v-if="curRole" style="padding: 10px 0; font-size: 12px; color: var(--text-2)">
              {{ curRole.roleName }}（{{ curRole.roleCode }}）· {{ curRole.perms.length }} / {{ PERM_ORDER.length }} 个权限点
              <span v-if="curRole.description">· {{ curRole.description }}</span>
            </div>
          </div>
        </div>

        <!-- ============ 3. 数据源授权（矩阵） ============ -->
        <div v-else-if="tab === 'grant'" class="list-scroll">
          <div class="filters">
            <span style="font-size: 12.5px; color: var(--text-2)">用户</span>
            <select v-model="grantUserId">
              <option v-for="u in userRows" :key="u.userId" :value="u.userId">
                {{ u.name }}（{{ u.username }}）
              </option>
            </select>
            <span style="font-size: 11.5px; color: var(--text-3)">
              开「可提单」自动开「可查询」；关「可查询」联动关「可提单」（服务端强制）
            </span>
            <span v-if="grantLoading" style="font-size: 12px; color: var(--text-2)">加载中…</span>
          </div>
          <table class="table">
            <thead>
              <tr>
                <th>数据源</th>
                <th>分级</th>
                <th>库</th>
                <th style="width: 110px">可查询</th>
                <th style="width: 110px">可提单</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="d in dsList" :key="d.dsId">
                <td>
                  <b>{{ d.dsName }}</b>
                  <div style="font-size: 11.5px; color: var(--text-3)">{{ d.dsCode }}</div>
                </td>
                <td>
                  <span class="badge" :class="TIER_CLASS[d.tier || ''] || 'b-gray'">
                    {{ d.tier }} {{ TIER_LABEL[d.tier || ''] || '' }}
                  </span>
                </td>
                <td class="num">{{ d.dbName || '—' }}</td>
                <td>
                  <span
                    class="switch"
                    :class="{ on: grantState(d.dsId).canQuery }"
                    @click="toggleGrant(d, 'q')"
                  ></span>
                </td>
                <td>
                  <span
                    class="switch"
                    :class="{ on: grantState(d.dsId).canSubmit }"
                    @click="toggleGrant(d, 't')"
                  ></span>
                </td>
              </tr>
              <tr v-if="!dsList.length && !dsLoading">
                <td colspan="5" class="loading-cell">平台尚未纳管任何数据源</td>
              </tr>
            </tbody>
          </table>
          <div class="pager" style="border-top: 1px solid var(--border)">
            未授权的数据源在客户端<b>不可见</b>：不下发清单与只读凭证。此处控制整库（<code>*</code>）授权，
            表级细化见「授权管理台」。新用户默认无任何数据源权限，须管理员显式授权。
          </div>
        </div>

        <!-- ============ 4. 数据源管理（只读） ============ -->
        <div v-else-if="tab === 'ds'" class="list-scroll">
          <div class="perm-tip" style="margin: 10px 12px">
            平台纳管的业务库接入配置。<b>新增 / 编辑 / 凭证轮换在 Phase 2 提供</b>，当前为只读视图。
          </div>
          <table class="table">
            <thead>
              <tr>
                <th>名称</th>
                <th>编码</th>
                <th>类型</th>
                <th>库</th>
                <th>分级</th>
                <th>主机</th>
                <th class="num">导出阈值</th>
                <th>放行名单</th>
                <th>状态</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="d in dsList" :key="d.dsId">
                <td><b>{{ d.dsName }}</b></td>
                <td class="num">{{ d.dsCode }}</td>
                <td>{{ d.dbType || '—' }}</td>
                <td class="num">{{ d.dbName || '—' }}</td>
                <td>
                  <span class="badge" :class="TIER_CLASS[d.tier || ''] || 'b-gray'">
                    {{ d.tier }} {{ TIER_LABEL[d.tier || ''] || '' }}
                  </span>
                </td>
                <td class="num">{{ d.host }}:{{ d.port }}</td>
                <td class="num">{{ d.exportRowThreshold?.toLocaleString() ?? '—' }}</td>
                <td>
                  <span class="badge" :class="d.isStmtWhitelistEnabled ? 'b-green' : 'b-gray'">
                    {{ d.isStmtWhitelistEnabled ? '启用' : '关闭（全审）' }}
                  </span>
                </td>
                <td>
                  <span class="badge" :class="d.status === 'ENABLED' ? 'b-green' : 'b-gray'">
                    {{ d.status === 'ENABLED' ? '启用' : '停用' }}
                  </span>
                </td>
              </tr>
              <tr v-if="!dsList.length && !dsLoading">
                <td colspan="9" class="loading-cell">平台尚未纳管任何数据源</td>
              </tr>
            </tbody>
          </table>
          <div class="pager" style="border-top: 1px solid var(--border)">
            账号分离：L1/L2 只读账号下发客户端、变更执行账号仅服务端持有；L3 下发读写账号（写操作直连执行，仅上报操作日志）。
          </div>
        </div>

        <!-- ============ 5. 授权管理台 ============ -->
        <div v-else-if="tab === 'grants'" class="list-scroll">
          <div class="filters">
            <select v-model="grantFilterDs" @change="grantPage = 1; loadAllGrants()">
              <option value="">全部数据源</option>
              <option v-for="d in dsList" :key="d.dsId" :value="d.dsId">{{ d.dsName }}</option>
            </select>
            <span v-if="grantsLoading" style="font-size: 12px; color: var(--text-2)">加载中…</span>
          </div>
          <table class="table">
            <thead>
              <tr>
                <th>主体</th>
                <th>部门</th>
                <th>数据源</th>
                <th>表</th>
                <th style="width: 100px">可查询</th>
                <th style="width: 100px">可提单</th>
                <th>授权人</th>
                <th>更新时间</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="g in grantRowsAll" :key="g.grantId">
                <td class="nowrap"><b>{{ g.userName || g.userId }}</b></td>
                <td class="nowrap">{{ g.deptName || '—' }}</td>
                <td class="nowrap">{{ g.dsName || g.dsCode || g.dsId }}</td>
                <td class="nowrap">
                  <code v-if="g.tableName === '*'" style="color: var(--text-2)">整库</code>
                  <span v-else>{{ g.tableName }}</span>
                </td>
                <td>
                  <span class="badge" :class="g.canQuery ? 'b-green' : 'b-gray'">{{ g.canQuery ? '是' : '否' }}</span>
                </td>
                <td>
                  <span class="badge" :class="g.canSubmit ? 'b-blue' : 'b-gray'">{{ g.canSubmit ? '是' : '否' }}</span>
                </td>
                <td class="nowrap">{{ g.grantedByName || '—' }}</td>
                <td class="num nowrap">{{ g.updatedAt || g.grantedAt || '—' }}</td>
              </tr>
              <tr v-if="!grantRowsAll.length && !grantsLoading">
                <td colspan="8" class="loading-cell">没有授权记录</td>
              </tr>
            </tbody>
          </table>
          <div class="pager" style="border-top: 1px solid var(--border)">
            <span>共 {{ grantTotal }} 条 · 收回（两项均否）时行保留，供审计追溯</span>
            <div class="spacer"></div>
            <button class="btn btn-sm" :disabled="grantPage <= 1 || grantsLoading" @click="grantGoPage(-1)">上一页</button>
            <span style="margin: 0 8px">{{ grantPage }} / {{ grantPageCount }}</span>
            <button class="btn btn-sm" :disabled="grantPage >= grantPageCount || grantsLoading" @click="grantGoPage(1)">下一页</button>
          </div>
        </div>

        <!-- ============ 6. 敏感表管理（P1） ============ -->
        <div v-else-if="tab === 'sensitive'" class="list-scroll" style="padding: 16px">
          <div class="perm-tip">
            敏感列默认脱敏、敏感表导出默认禁止 —— 该配置依赖治理元数据表，<b>Phase 1 未建表，接口未实现</b>。
            当前如需管控请在数据源侧用只读视图裁剪列。
          </div>
          <div class="loading-cell" style="padding: 40px 0">敏感表配置 · 待 Phase 2 实现</div>
        </div>

        <!-- ============ 7. 权限收敛看板（P1） ============ -->
        <div v-else-if="tab === 'converge'" class="list-scroll" style="padding: 16px">
          <div class="perm-tip">
            <b>门禁说明：</b>权限收敛（回收员工个人生产库账号 + 网络层封禁非白名单直连）必须在正式上线前完成并留档。
            收敛未完成时平台只能算「合规摆设」—— 员工仍可绕开客户端直连，事故与漏日志照旧。
          </div>
          <div class="loading-cell" style="padding: 40px 0">
            收敛进度依赖人工留档数据，<b>接口未实现</b> · 待 Phase 2
          </div>
        </div>

        <!-- ============ 8. 审核人配置 ============ -->
        <div v-else-if="tab === 'auditor'" class="list-scroll" style="padding: 12px">
          <div class="perm-tip" style="margin-bottom: 10px">
            每个数据源可配置<b>多个可选审核人</b>（≥1 人）；提交人提单时从中选择，多选 = 会签（须全部通过，任一驳回即终态）。
            <b>AUDITOR</b> 参与审批，<b>OWNER</b> 为数据源责任人（可代审）。
          </div>

          <div class="filters">
            <span style="font-size: 12.5px; color: var(--text-2)">数据源</span>
            <select v-model="audDsId">
              <option value="">请选择</option>
              <option v-for="d in dsList" :key="d.dsId" :value="d.dsId">{{ d.dsName }}</option>
            </select>
            <span style="font-size: 12px; color: var(--text-2)">在池 {{ activeAuditorCount }} 人</span>
            <div class="spacer"></div>
            <input v-model="audKeyword" class="input" placeholder="搜索用户加入候选池" @keyup.enter="searchAudCandidates" />
            <select v-model="audKind">
              <option value="AUDITOR">作为审核人</option>
              <option value="OWNER">作为责任人</option>
            </select>
            <button class="btn btn-sm" :disabled="audDsId === ''" @click="searchAudCandidates">查找</button>
          </div>

          <div v-if="audCandidates.length" class="list-card" style="margin-bottom: 10px">
            <table class="table">
              <thead>
                <tr><th>姓名</th><th>登录名</th><th>部门</th><th>角色</th><th style="width: 90px">操作</th></tr>
              </thead>
              <tbody>
                <tr v-for="u in audCandidates" :key="u.userId">
                  <td><b>{{ u.name }}</b></td>
                  <td class="num">{{ u.username }}</td>
                  <td>{{ u.deptName || '—' }}</td>
                  <td>{{ u.roleTxt || '—' }}</td>
                  <td><button class="btn btn-sm btn-primary" @click="addAuditor(u)">加入</button></td>
                </tr>
              </tbody>
            </table>
          </div>

          <table class="table">
            <thead>
              <tr>
                <th>姓名</th>
                <th class="num">用户 ID</th>
                <th>部门</th>
                <th style="width: 110px">审核角色</th>
                <th style="width: 110px">状态</th>
                <th style="width: 190px">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="a in audList" :key="a.userId">
                <td><b>{{ a.userName || a.userId }}</b></td>
                <td class="num">{{ a.userId }}</td>
                <td>{{ a.deptName || '—' }}</td>
                <td>
                  <span class="badge" :class="a.auditorKind === 'OWNER' ? 'b-purple' : 'b-blue'">
                    {{ a.auditorKind === 'OWNER' ? '责任人' : '审核人' }}
                  </span>
                </td>
                <td>
                  <span class="badge" :class="a.isActive ? 'b-green' : 'b-gray'">{{ a.isActive ? '在池' : '已停用' }}</span>
                </td>
                <td>
                  <button class="btn btn-sm" :disabled="!a.isActive" @click="toggleAuditorKind(a)">
                    {{ a.auditorKind === 'OWNER' ? '改为审核人' : '改为责任人' }}
                  </button>
                  <button
                    v-if="a.isActive"
                    class="btn btn-sm"
                    style="margin-left: 4px"
                    @click="removeAuditor(a)"
                  >
                    移出
                  </button>
                </td>
              </tr>
              <tr v-if="audDsId === ''">
                <td colspan="6" class="loading-cell">请先选择数据源</td>
              </tr>
              <tr v-else-if="!audList.length && !audLoading">
                <td colspan="6" class="loading-cell">该数据源尚未配置审核人 · 至少需 1 人才能提交工单</td>
              </tr>
            </tbody>
          </table>
          <div class="pager" style="border-top: 1px solid var(--border)">
            调整即时生效：清空的用户被置为停用而非物理删除，历史工单的审核记录不受影响。
          </div>
        </div>

        <!-- ============ 9. 系统参数（P1） ============ -->
        <div v-else class="list-scroll" style="padding: 16px">
          <div class="perm-tip">
            查询超时 / 行数阈值 / 回滚窗口等参数目前固化在服务端 <code>application.yml</code>，
            <b>在线编辑接口未实现</b> · 待 Phase 2。改配置需重启服务。
          </div>
          <div class="loading-cell" style="padding: 40px 0">系统参数在线配置 · 待 Phase 2 实现</div>
        </div>
      </div>
    </template>

    <!-- 角色编辑弹窗 -->
    <AppModal :show="roleEditShow" title="调整用户角色" @close="roleEditShow = false">
      <div v-if="roleEditUser" style="display: flex; flex-direction: column; gap: 10px">
        <div style="font-size: 13px">
          <b>{{ roleEditUser.name }}</b>
          <span style="color: var(--text-2)">（{{ roleEditUser.username }} · {{ roleEditUser.deptName || '无部门' }}）</span>
        </div>
        <div style="display: flex; flex-wrap: wrap; gap: 8px">
          <label
            v-for="r in roles"
            :key="r.roleCode"
            style="display: flex; align-items: center; gap: 6px; font-size: 12.5px"
          >
            <input
              type="checkbox"
              :checked="roleEditCodes.includes(r.roleCode)"
              @change="toggleRoleCode(r.roleCode)"
            />
            {{ r.roleName }}
          </label>
        </div>
        <div class="risk-line risk-MID">
          <b style="flex: none">提示</b>
          <span>全量替换式：提交后用户的角色就是上面勾选的结果。权限调整下次请求即生效，无需重新登录。</span>
        </div>
        <div class="field">
          <label>变更原因 <span class="req">*</span></label>
          <input v-model="opReason" class="input" placeholder="写入审计日志，如：转岗至数据组" />
        </div>
      </div>
      <template #footer>
        <button class="btn" @click="roleEditShow = false">取消</button>
        <button class="btn btn-primary" @click="saveRoles">保存</button>
      </template>
    </AppModal>
  </section>
</template>
