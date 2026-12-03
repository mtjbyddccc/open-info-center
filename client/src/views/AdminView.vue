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
import { computed, onMounted, reactive, ref, watch } from 'vue'
import AppModal from '@/components/AppModal.vue'
import DsTierBadge from '@/components/DsTierBadge.vue'
import DsSelect from '@/components/DsSelect.vue'
import MultiSelect, { type MultiSelectOption } from '@/components/MultiSelect.vue'
import NiceSelect, { type NiceOption } from '@/components/NiceSelect.vue'
import Pager from '@/components/Pager.vue'
import SecLevelBadge from '@/components/SecLevelBadge.vue'
import { useAuthStore } from '@/stores/auth'
import { toast } from '@/composables/useToast'
import { pyOf } from '@/core/pinyin'
import { TIER_CLASS, TIER_LABEL } from '@/api/ds'
import adminApi, {
  PERM_LABEL,
  PERM_ORDER,
  SEC_LEVEL_LABEL,
  secLevelRank,
  type AdminSearchUser,
  type AdminUserItem,
  type DatasourceItem,
  type DsAuditorItem,
  type GrantItem,
  type RoleItem,
  type SecLevelItem,
} from '@/api/admin'

const auth = useAuthStore()

type TabKey = 'users' | 'role' | 'grant' | 'ds' | 'grants' | 'policy' | 'sensitive' | 'converge' | 'auditor' | 'cfg'
const tab = ref<TabKey>('users')

const TABS: { key: TabKey; label: string; ready: boolean }[] = [
  { key: 'users', label: '用户与角色', ready: true },
  { key: 'role', label: '角色权限', ready: true },
  { key: 'grant', label: '数据源授权', ready: true },
  { key: 'ds', label: '数据源管理', ready: true },
  { key: 'grants', label: '授权管理台', ready: true },
  { key: 'policy', label: '审批策略', ready: true },
  { key: 'sensitive', label: '敏感表分级', ready: true },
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
/** 部门关键词（服务端 LIKE 匹配，不必先拉部门清单） */
const userDept = ref('')
/**
 * 角色筛选：'' 全部 / 'HAS' 有角色 / 'NONE' 无角色 / 具体角色 code
 *
 * <p>「有角色 / 无角色」走服务端的 hasRole 布尔参数；具体角色转成 roleId
 * （服务端按 roleId 走 EXISTS 子查询）。分成两种值是因为两者语义不同：
 * 前者问「有没有角色」，后者问「是不是这个角色」。
 */
const userRole = ref('')
/** 授权筛选：'' 全部 / 'HAS' 已授权 / 'NONE' 未授权 */
const userGrant = ref('')

/** 「角色」筛选下拉：全部 / 有无角色 / 具体角色（用分组标题隔开，比 optgroup 缩进更好读） */
const userRoleOptions = computed<NiceOption[]>(() => [
  { value: '', label: '全部角色' },
  { value: 'HAS', label: '有角色' },
  { value: 'NONE', label: '无角色' },
  ...roles.value.map((r) => ({ value: r.roleCode, label: r.roleName, group: '按具体角色' })),
])

const userGrantOptions: NiceOption[] = [
  { value: '', label: '全部授权' },
  { value: 'HAS', label: '已授权数据源' },
  { value: 'NONE', label: '未授权' },
]

const userStatusOptions: NiceOption[] = [
  { value: '', label: '全部状态' },
  { value: 'ACTIVE', label: '启用' },
  { value: 'DISABLED', label: '禁用' },
  { value: 'LEFT', label: '离职' },
]
const usersLoading = ref(false)
const userPageCount = computed(() => Math.max(1, Math.ceil(userTotal.value / userSize.value)))

/** 是否启用了任何筛选（用于「重置」按钮的可用态与提示） */
const hasUserFilter = computed(
  () =>
    !!userKeyword.value.trim() ||
    !!userStatus.value ||
    !!userDept.value.trim() ||
    !!userRole.value ||
    !!userGrant.value,
)

/** 角色 code → roleId（具体角色筛选需要） */
function roleIdOf(code: string): number | undefined {
  return roles.value.find((r) => r.roleCode === code)?.roleId
}

async function loadUsers() {
  usersLoading.value = true
  try {
    const roleSel = userRole.value
    const r = await adminApi.listUsers({
      keyword: userKeyword.value.trim() || undefined,
      deptName: userDept.value.trim() || undefined,
      status: userStatus.value || undefined,
      roleId: roleSel && roleSel !== 'HAS' && roleSel !== 'NONE' ? roleIdOf(roleSel) : undefined,
      hasRole: roleSel === 'HAS' ? true : roleSel === 'NONE' ? false : undefined,
      hasGrant: userGrant.value === 'HAS' ? true : userGrant.value === 'NONE' ? false : undefined,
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

/** 清空所有筛选条件并重新查询 */
function resetUserFilters() {
  userKeyword.value = ''
  userStatus.value = ''
  userDept.value = ''
  userRole.value = ''
  userGrant.value = ''
  searchUsers()
}

function userGoPage(delta: number) {
  const next = userPage.value + delta
  if (next < 1 || next > userPageCount.value) return
  userPage.value = next
  void loadUsers()
}

/** 每页条数变了：页码重回 1，否则可能停在越界页看到空列表 */
function onUserSizeChange(n: number) {
  userSize.value = n
  userPage.value = 1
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
function toggleStatus(u: AdminUserItem) {
  if (u.status === 'LEFT') return toast('离职状态由源系统维护，不可在平台切换', 'warn')
  if (!opReason.value.trim()) return toast('请填写变更原因（审计留痕）', 'warn')
  const next = u.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE'
  const name = u.name || u.username
  askConfirm(
    {
      title: next === 'DISABLED' ? '禁用账号' : '启用账号',
      msg:
        next === 'DISABLED'
          ? `确认禁用「${name}」？禁用后其令牌立即失效、下次请求即被拦截，且无法登录。`
          : `确认启用「${name}」？启用后该账号可正常登录并按已有角色使用功能。`,
      okText: next === 'DISABLED' ? '确认禁用' : '确认启用',
      danger: next === 'DISABLED',
    },
    () => applyUserStatus(u, next),
  )
}

async function applyUserStatus(u: AdminUserItem, next: 'ACTIVE' | 'DISABLED') {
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

/**
 * 生效中的筛选条件文案（逐条列出，供表格上方蓝色条展示）。
 *
 * <p>用数组 + `join(' · ')` 而不是模板里一堆 `v-if="…" · …`：
 * 后者在「只选了授权」这种组合下会剩下一个孤立的分隔符（`过滤 · · 已授权数据源`）。
 */
const userFilterSummary = computed(() => {
  const parts: string[] = []
  if (userKeyword.value.trim()) parts.push(`关键词「${userKeyword.value.trim()}」`)
  if (userDept.value.trim()) parts.push(`部门含「${userDept.value.trim()}」`)
  if (userRole.value === 'HAS') parts.push('有角色')
  else if (userRole.value === 'NONE') parts.push('无角色')
  else if (userRole.value) {
    parts.push(roles.value.find((r) => r.roleCode === userRole.value)?.roleName || userRole.value)
  }
  if (userGrant.value) parts.push(userGrant.value === 'HAS' ? '已授权数据源' : '未授权')
  if (userStatus.value) parts.push(`状态 ${statusOf(userStatus.value).t}`)
  return parts
})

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
    // 角色可能被删掉（当前选中的已不存在）→ 回落第一个
    if (curRoleCode.value && !roles.value.some((r) => r.roleCode === curRoleCode.value)) {
      curRoleCode.value = roles.value[0]?.roleCode || ''
    }
  } catch (e) {
    toast(e instanceof Error ? e.message : '角色清单加载失败', 'warn')
  } finally {
    rolesLoading.value = false
  }
}

/* ---- 角色维护：新建 / 改权限点 / 删除 ---- */
/** 系统角色（is_locked=1）权限点固定，只有自定义角色可编辑 */
const roleEditable = computed(() => !!curRole.value && !curRole.value.isLocked)

/** 当前角色的编辑草稿（改名 / 说明 / 权限点） */
const roleDraft = reactive({ roleName: '', description: '', perms: [] as string[] })

function syncRoleDraft() {
  const r = curRole.value
  roleDraft.roleName = r?.roleName || ''
  roleDraft.description = r?.description || ''
  roleDraft.perms = r ? [...r.perms] : []
}
watch(curRole, syncRoleDraft, { immediate: true })

function toggleRolePerm(code: string) {
  const i = roleDraft.perms.indexOf(code)
  if (i >= 0) roleDraft.perms.splice(i, 1)
  else roleDraft.perms.push(code)
}

const roleSaving = ref(false)

/** 保存自定义角色的名称 / 说明 / 权限点（全量替换） */
async function saveRoleChange() {
  const r = curRole.value
  if (!r || r.isLocked) return
  if (!roleDraft.roleName.trim()) return toast('请填写角色名称', 'warn')
  if (!roleDraft.perms.length) return toast('请至少勾选 1 个权限点', 'warn')
  roleSaving.value = true
  try {
    const saved = await adminApi.updateRole(r.roleId, {
      roleName: roleDraft.roleName.trim(),
      description: roleDraft.description.trim(),
      perms: [...roleDraft.perms],
      reason: opReason.value.trim() || '管理台调整',
    })
    toast(`角色「${saved.roleName}」已保存 · 权限点对已登录用户下次续期或重登后生效`)
    await loadRoles()
    curRoleCode.value = saved.roleCode
  } catch (e) {
    toast(e instanceof Error ? e.message : '角色保存失败', 'warn')
  } finally {
    roleSaving.value = false
  }
}

/* ---- 新建角色 ---- */
const roleNewShow = ref(false)
const roleNewSaving = ref(false)
const roleNewForm = reactive({ roleCode: '', roleName: '', description: '' })
const roleNewPerms = ref<string[]>([])

function openRoleNew() {
  roleNewForm.roleCode = ''
  roleNewForm.roleName = ''
  roleNewForm.description = ''
  roleNewPerms.value = []
  roleNewShow.value = true
}

function toggleNewPerm(code: string) {
  const i = roleNewPerms.value.indexOf(code)
  if (i >= 0) roleNewPerms.value.splice(i, 1)
  else roleNewPerms.value.push(code)
}

async function submitRoleNew() {
  const code = roleNewForm.roleCode.trim().toUpperCase()
  if (!code) return toast('请填写角色编码', 'warn')
  if (!roleNewForm.roleName.trim()) return toast('请填写角色名称', 'warn')
  if (!roleNewPerms.value.length) return toast('请至少勾选 1 个权限点', 'warn')
  roleNewSaving.value = true
  try {
    const created = await adminApi.createRole({
      roleCode: code,
      roleName: roleNewForm.roleName.trim(),
      description: roleNewForm.description.trim(),
      perms: [...roleNewPerms.value],
      reason: opReason.value.trim() || '管理台调整',
    })
    toast(`角色「${created.roleName}」已创建`)
    roleNewShow.value = false
    await loadRoles()
    curRoleCode.value = created.roleCode
  } catch (e) {
    toast(e instanceof Error ? e.message : '角色创建失败', 'warn')
  } finally {
    roleNewSaving.value = false
  }
}

/* ---- 删除角色 ---- */
const roleDelShow = ref(false)
const roleDelSaving = ref(false)

async function doDeleteRole() {
  const r = curRole.value
  if (!r || r.isLocked) return
  roleDelSaving.value = true
  try {
    await adminApi.deleteRole(r.roleId, opReason.value.trim())
    toast(`角色「${r.roleName}」已删除`)
    roleDelShow.value = false
    curRoleCode.value = ''
    await loadRoles()
  } catch (e) {
    toast(e instanceof Error ? e.message : '角色删除失败', 'warn')
  } finally {
    roleDelSaving.value = false
  }
}

/* ================= 数据源清单（矩阵 / 配置页共用） ================= */
const dsList = ref<DatasourceItem[]>([])
const dsLoading = ref(false)

/** 数据源下拉选项：分级渲染成 L1/L2/L3 彩色小标签，不带长串中文说明 */
const dsFilterOptions = computed(() =>
  dsList.value.map((d) => ({
    value: d.dsId,
    label: d.dsName,
    tier: d.tier,
    sub: d.dsCode,
  })),
)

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

/* ================= 数据源授权矩阵 ================= */
const grantUserId = ref<number | null>(null)
const grantRows = ref<GrantItem[]>([])
const grantLoading = ref(false)

/**
 * 授权页签的用户选择器。
 *
 * <p><b>为什么不能复用 `userRows`</b>：那只是「用户与角色」页签当前页的 20 条，
 * 而 `sys_user` 有 2162 人（OA 同步），`raphael`(36)、`fuxiaobo`(915) 根本不在第一页。
 *
 * <p><b>为什么改成下拉而不是搜索框</b>：业务上「能被授权的人」本来就有限 ——
 * 没有角色的账号登进来什么都看不见，授权给他毫无意义。所以直接列出
 * 「所有已分配角色的人」，管理员点选即可，不用先猜名字再搜。
 */
const grantUserOptions = ref<AdminUserItem[]>([])
const grantUserLoading = ref(false)

/** 下拉选项：已分配角色的人（姓名 + 登录名 + 角色名） */
const grantUserSelectOptions = computed<MultiSelectOption[]>(() =>
  grantUserOptions.value.map((u) => {
    const py = pyOf(u.name)
    return {
      value: u.userId,
      label: u.name,
      // 只显示登录名：部门对「认人」没帮助，反而把名字挤窄
      sub: u.username,
      py: `${py.ini} ${py.full}`,
      badge: u.roleTxt || undefined,
    }
  }),
)

/** MultiSelect 用数组 v-model，这里做单值适配 */
const grantUserPick = computed<(string | number)[]>({
  get: () => (grantUserId.value == null ? [] : [grantUserId.value]),
  set: (v) => {
    grantUserId.value = v.length ? Number(v[0]) : null
  },
})

/**
 * 拉「所有已分配角色的人」（一次请求）。
 *
 * <p>与审核人配置共用 `GET /admin/auditor-candidates`：反正是同一批人
 * （没角色的账号授了权也看不到东西），没必要按角色逐个分页拉。
 */
async function loadGrantUserOptions() {
  grantUserLoading.value = true
  try {
    const list = await adminApi.listAuditorCandidates()
    grantUserOptions.value = list.filter((u) => u.status === 'ACTIVE').sort((a, b) => a.userId - b.userId)
  } catch (e) {
    toast(e instanceof Error ? e.message : '候选人员加载失败', 'warn')
    grantUserOptions.value = []
  } finally {
    grantUserLoading.value = false
  }
}

/**
 * 有效的授权行（有任一权限）。
 *
 * <p>服务端「收回」是把两项都置 false 但不物理删行（供审计追溯），
 * 这类行在界面上必须视为**未授权**，否则收回后数据源仍挂在列表里，看起来没生效。
 */
const activeGrantRows = computed(() => grantRows.value.filter((g) => g.canQuery || g.canSubmit))

/** 单个数据源的授权视图 */
interface DsGrantGroup {
  ds: DatasourceItem
  /** 整库（`*`）授权行；为 null 说明权限只来自表级授权 */
  star: GrantItem | null
  /** 表级授权行（`tableName !== '*'`） */
  tables: GrantItem[]
}

/**
 * 只看**当前用户有权限的**数据源。
 *
 * <p>原来是把平台纳管的全部数据源铺成一张开关矩阵，几十个库时管理员
 * 要在一堆「未开」里找他真正关心的那几行。改成「只列已授权 + 单独添加」后，
 * 这个页面就是「这个人现在能碰什么」的直接答案。
 */
const grantedGroups = computed<DsGrantGroup[]>(() => {
  const byDs = new Map<number, GrantItem[]>()
  for (const g of activeGrantRows.value) {
    const arr = byDs.get(g.dsId)
    if (arr) arr.push(g)
    else byDs.set(g.dsId, [g])
  }
  const out: DsGrantGroup[] = []
  for (const d of dsList.value) {
    const rows = byDs.get(d.dsId)
    if (!rows || !rows.length) continue
    out.push({
      ds: d,
      star: rows.find((r) => r.tableName === '*') ?? null,
      tables: rows.filter((r) => r.tableName !== '*'),
    })
  }
  return out
})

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
 * 该数据源的授权是否**只有查询**（拿不到任何提单权限）。
 *
 * <p>这是「用户查询口子」的核心标识：`canQuery=1 / canSubmit=0` 的行必须显眼，
 * 否则管理员看到「可查询 已开」会以为他能提单，实际提交时被拒 ——
 * 权限状态必须一眼可辨，不能让人去点开关才知道。
 */
function isQueryOnly(g: DsGrantGroup): boolean {
  const rows = [...(g.star ? [g.star] : []), ...g.tables].filter((r) => r.canQuery || r.canSubmit)
  if (!rows.length) return false
  return rows.every((r) => r.canQuery && !r.canSubmit)
}

/**
 * 切换整库授权。
 *
 * 联动由服务端强制（这里只发「意图」，不要在前端自行推算联动结果）：
 *  - 开「可提单」→ 自动开「可查询」
 *  - 关「可查询」→ 自动关「可提单」
 */
async function toggleGrant(g: DsGrantGroup, kind: 'q' | 't') {
  if (!grantUserId.value) return toast('请先选择用户', 'warn')
  if (!opReason.value.trim()) return toast('请填写变更原因（审计留痕）', 'warn')
  const cur = { canQuery: !!g.star?.canQuery, canSubmit: !!g.star?.canSubmit }
  const next =
    kind === 'q'
      ? { canQuery: !cur.canQuery, canSubmit: cur.canSubmit }
      : { canQuery: cur.canQuery, canSubmit: !cur.canSubmit }
  // 关闭类操作 = 收回权限，必须二次确认；开启类直接影响较小，直接生效
  const closing = kind === 'q' ? !next.canQuery : !next.canSubmit
  if (!closing) {
    await applyGrantToggle(g, kind, next, cur)
    return
  }
  const who = grantUserOptions.value.find((u) => u.userId === grantUserId.value)?.name || '该用户'
  const what = kind === 'q' ? '可查询' : '可提单'
  askConfirm(
    {
      title: `关闭「${what}」权限`,
      msg:
        kind === 'q'
          ? `确认关闭「${who}」对「${g.ds.dsName}」的**可查询**？关闭后他无法再查这个库，可提单也会一并关闭。`
          : `确认关闭「${who}」对「${g.ds.dsName}」的**可提单**？关闭后他不能再提交该库的变更工单（可查询不受影响）。`,
      okText: '确认关闭',
      danger: true,
    },
    () => applyGrantToggle(g, kind, next, cur),
  )
}

async function applyGrantToggle(
  g: DsGrantGroup,
  kind: 'q' | 't',
  next: { canQuery: boolean; canSubmit: boolean },
  cur: { canQuery: boolean; canSubmit: boolean },
) {
  const uid = grantUserId.value
  if (!uid) return
  try {
    await adminApi.updateGrants(
      [{ userId: uid, dsId: g.ds.dsId, tableName: '*', ...next }],
      opReason.value.trim(),
    )
    await loadUserGrants()
    const after = activeGrantRows.value.find((r) => r.dsId === g.ds.dsId && r.tableName === '*')
    if (kind === 'q' && !after?.canQuery && !after?.canSubmit && !g.tables.length) {
      toast('已关闭全部权限，该数据源已从列表移除')
    } else if (kind === 't' && after?.canSubmit && after?.canQuery && !cur.canQuery) {
      toast('已开启可提单，联动开启可查询')
    }
  } catch (e) {
    toast(e instanceof Error ? e.message : '授权更新失败', 'warn')
  }
}

/* ---------------- 新增授权（单条：用户 → 数据源 → 表名 → 权限） ---------------- */

/**
 * 新增授权弹窗的形态。
 *
 * <p><b>为什么从「多选数据源批量开整库」改成「单条精确指定」</b>：
 * 真实诉求里最常见的一种是「让他只能查这一个库的这几张表」——
 * 批量勾选只能开整库（`*`），表达不了表级范围；而表级授权恰恰是
 * 「用户查询口子」的关键形态（`canQuery=1 / canSubmit=0`）。
 * 一次一条虽然多点几下，但每一次都是明确的、可审计的授权意图。
 */
const grantAddShow = ref(false)
/** 目标数据源（必选） */
const grantAddDsId = ref<string | number>('')
/** 表名：默认 `*` = 整库 */
const grantAddTable = ref('*')
const grantAddCanQuery = ref(true)
const grantAddCanSubmit = ref(false)
const grantAddSubmitting = ref(false)

/** 当前选中的数据源（弹窗内展示分级/库名用） */
const grantAddDs = computed(() => dsList.value.find((d) => d.dsId === Number(grantAddDsId.value)) || null)

/**
 * 该项在该数据源下是否已存在同范围的行。
 *
 * <p>存在就提示「将覆盖」而不是静默重复写 —— 服务端是 upsert，
 * 但用户以为在「新增」时其实在改旧值，是很容易误配的场景。
 */
const grantAddExisting = computed(() => {
  if (!grantAddDs.value) return null
  const t = grantAddTable.value.trim() || '*'
  return activeGrantRows.value.find((r) => r.dsId === grantAddDs.value!.dsId && r.tableName === t) || null
})

/** 两项都关 = 收回该行，不该从「新增」入口做 */
const grantAddBothOff = computed(() => !grantAddCanQuery.value && !grantAddCanSubmit.value)

function openGrantAdd() {
  if (!grantUserId.value) return toast('请先选择用户', 'warn')
  if (!dsList.value.length) return toast('平台尚未纳管任何数据源', 'warn')
  grantAddDsId.value = dsList.value[0].dsId
  grantAddTable.value = '*'
  // 默认只给「可查询」：查询口子是常规诉求，提单属于放大权限，必须显式打开
  grantAddCanQuery.value = true
  grantAddCanSubmit.value = false
  grantAddShow.value = true
}

/**
 * 权限联动（与服务端口径一致，真正裁决仍在服务端）：
 *  - 开「可提单」→ 自动点亮「可查询」
 *  - 关「可查询」→ 自动关掉「可提单」
 */
function setGrantAddPick(kind: 'q' | 't') {
  if (kind === 'q') {
    grantAddCanQuery.value = !grantAddCanQuery.value
    if (!grantAddCanQuery.value) grantAddCanSubmit.value = false
  } else {
    grantAddCanSubmit.value = !grantAddCanSubmit.value
    if (grantAddCanSubmit.value) grantAddCanQuery.value = true
  }
}

async function submitGrantAdd() {
  if (!grantUserId.value) return
  if (!grantAddDs.value) return toast('请选择数据源', 'warn')
  if (grantAddBothOff.value) return toast('两项权限都关闭等于收回，请改用行内「收回」按钮', 'warn')
  if (!opReason.value.trim()) return toast('请填写变更原因（审计留痕）', 'warn')
  const tableName = grantAddTable.value.trim() || '*'
  grantAddSubmitting.value = true
  try {
    await adminApi.updateGrants(
      [
        {
          userId: grantUserId.value,
          dsId: grantAddDs.value.dsId,
          tableName,
          canQuery: grantAddCanQuery.value,
          canSubmit: grantAddCanSubmit.value,
        },
      ],
      opReason.value.trim(),
    )
    toast(
      `已授权「${grantAddDs.value.dsName}${tableName === '*' ? '' : ' / ' + tableName}」` +
        (grantAddCanSubmit.value ? '（可查询 + 可提单）' : '（仅查询）'),
    )
    grantAddShow.value = false
    await loadUserGrants()
  } catch (e) {
    toast(e instanceof Error ? e.message : '授权失败', 'warn')
  } finally {
    grantAddSubmitting.value = false
  }
}

/* ---------------- 收回授权 ---------------- */
const revokeShow = ref(false)
const revokeTarget = ref<DsGrantGroup | null>(null)
const revokeSubmitting = ref(false)

function openRevoke(g: DsGrantGroup) {
  revokeTarget.value = g
  revokeShow.value = true
}

/**
 * 收回该数据源的全部权限（整库 + 表级）。
 *
 * <p><b>必须连表级一起收回</b>：只把整库行置 0 的话，表级行仍在生效，
 * 用户照样能查那几张表 —— 界面显示「已收回」但实际还有权限，是最坏的那种错。
 */
async function submitRevoke() {
  const g = revokeTarget.value
  if (!g || !grantUserId.value) return
  if (!opReason.value.trim()) return toast('请填写变更原因（审计留痕）', 'warn')
  revokeSubmitting.value = true
  try {
    const rows = [...(g.star ? [g.star] : []), ...g.tables]
    await adminApi.updateGrants(
      rows.map((r) => ({
        userId: grantUserId.value as number,
        dsId: r.dsId,
        tableName: r.tableName,
        canQuery: false,
        canSubmit: false,
      })),
      opReason.value.trim(),
    )
    toast(`已收回「${g.ds.dsName}」的权限`)
    revokeShow.value = false
    revokeTarget.value = null
    await loadUserGrants()
  } catch (e) {
    toast(e instanceof Error ? e.message : '收回失败', 'warn')
  } finally {
    revokeSubmitting.value = false
  }
}

/* ================= 授权管理台（分页明细） ================= */
const grantRowsAll = ref<GrantItem[]>([])
const grantTotal = ref(0)
const grantPage = ref(1)
const grantSize = ref(20)
const grantFilterDs = ref<string | number>('')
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

/** 每页条数变了：页码重回 1，否则可能停在越界页看到空列表 */
function onGrantSizeChange(n: number) {
  grantSize.value = n
  grantPage.value = 1
  void loadAllGrants()
}

/* ================= 通用二次确认（表格高危操作） ================= */
/**
 * 表格里的破坏性 / 提权型操作一律走这里确认。
 *
 * <p>直点即生效太容易误触（「移出」点错就是一个人失去审核资格，
 * 「关闭授权」点错就是一个部门查不了库），所以统一包一层：
 * 表行的 `@click` 只负责 `askConfirm(...)`，真正落库在回调里。
 */
const confirmShow = ref(false)
const confirmTitle = ref('')
const confirmMsg = ref('')
const confirmOkText = ref('确认')
const confirmDanger = ref(true)
let confirmHandler: (() => unknown) | null = null

function askConfirm(
  opts: { title: string; msg: string; okText?: string; danger?: boolean },
  action: () => unknown,
) {
  confirmTitle.value = opts.title
  confirmMsg.value = opts.msg
  confirmOkText.value = opts.okText || '确认'
  confirmDanger.value = opts.danger !== false
  confirmHandler = action
  confirmShow.value = true
}

async function confirmOk() {
  const h = confirmHandler
  confirmShow.value = false
  confirmHandler = null
  if (h) await h()
}

/* ================= 审核人配置 ================= */
/**
 * 平台级审核池：运维审核池 / 口径审核池是两个<b>独立</b>的池子，但都落 `ds_auditor` 的 `ds_id=0`，
 * 用 `auditor_kind`（OPSAUDIT / CALIBER）区分。下拉里用虚拟 dsId 表示口径池，实际请求一律传 0。
 */
const AUD_PLATFORM_DS_ID = 0
/** 口径审核池的虚拟 dsId（只用于下拉选择，不发给后端） */
const AUD_CALIBER_PSEUDO_DS_ID = -1

const audDsId = ref<string | number>('')
/** 后端返回的全量行：平台池同时含 OPSAUDIT / CALIBER，页面只展示当前池 */
const audAll = ref<DsAuditorItem[]>([])
const audLoading = ref(false)
const audKind = ref<string>('AUDITOR')

/** 当前是否在配置平台审核池（运维 / 口径） */
const audIsPlatform = computed(() => {
  const id = Number(audDsId.value)
  return id === AUD_PLATFORM_DS_ID || id === AUD_CALIBER_PSEUDO_DS_ID
})
/** 当前选中的平台池类型；数据源池为 null */
const audPoolKind = computed<'OPSAUDIT' | 'CALIBER' | null>(() => {
  const id = Number(audDsId.value)
  if (id === AUD_PLATFORM_DS_ID) return 'OPSAUDIT'
  if (id === AUD_CALIBER_PSEUDO_DS_ID) return 'CALIBER'
  return null
})
/** 实际请求用的 dsId（两个平台池都为 0） */
const audApiDsId = computed(() => (audIsPlatform.value ? AUD_PLATFORM_DS_ID : Number(audDsId.value)))
/** 池名（标题 / 文案用） */
const audPoolName = computed(() =>
  audPoolKind.value === 'OPSAUDIT' ? '运维审核池' : audPoolKind.value === 'CALIBER' ? '口径审核池' : '',
)
/** 当前作用域内展示的行：平台池只看本池成员（另一池的行不进表格） */
const audList = computed<DsAuditorItem[]>(() =>
  audIsPlatform.value ? audAll.value.filter((a) => a.auditorKind === audPoolKind.value) : audAll.value,
)

/**
 * 表格里真正渲染的行：**已停用的不再展示**（用户要求）。
 *
 * <p>停用行仍保留在 `audList` 里 —— 提交走的是全量替换式接口，
 * 少了它们会被后端当「不在名单」再刷一次 `updated_at`；只是不占表格位置。
 * 需要重新启用某人，直接在下拉里重新加一次即可（`audInPool` 只认 active）。
 */
const audVisibleList = computed<DsAuditorItem[]>(() => audList.value.filter((a) => a.isActive))

/** 「加入身份」下拉（仅数据源池使用；平台池的身份由选中的池决定） */
const audKindOptions = computed<NiceOption[]>(() => [
  { value: 'AUDITOR', label: '审核人', hint: '负责审批' },
  { value: 'OWNER', label: '责任人', hint: '库负责人' },
])

/** 审核人类型展示（数据源池 2 种 + 平台池 2 种） */
const AUD_KIND: Record<string, { t: string; c: string }> = {
  AUDITOR: { t: '审核人', c: 'blue' },
  OWNER: { t: '责任人', c: 'purple' },
  OPSAUDIT: { t: '运维审核', c: 'green' },
  CALIBER: { t: '口径审核', c: 'amber' },
}
const audKindOf = (k?: string | null) => (k && AUD_KIND[k]) || { t: k || '—', c: 'gray' }
/** 添加审核人弹窗 */
const audAddShow = ref(false)
const audAdding = ref(false)
/**
 * 「有审核权限的人」全集。
 *
 * <p>审核人候选池只该从**真正能审批**的人里选：持有 `approve` 权限点的角色
 * （`AUDITOR` + `ADMIN`）。在一堆没有审批权的人里搜名字，搜到了也加不进去 ——
 * 那才是真正的坑。
 */
const audCapable = ref<AdminUserItem[]>([])
const audCapableLoading = ref(false)
const audCapableError = ref('')
/** 弹窗内已勾选的人（userId） */
const audPickedIds = ref<(string | number)[]>([])

/**
 * 平台池选人：**一次请求**拿「在职 + 已分配角色」的人，下拉内本地模糊
 * （汉字 / 登录名 / 拼音首字母 / 全拼）。
 *
 * <p>候选来自 `GET /admin/auditor-candidates`（一条 SQL 出全量）。
 * 不再自己分页拉 `/admin/users` —— 那要 8 个请求，而且接口内部还要逐人查角色与授权（N+1）。
 *
 * <p><b>未分配角色的人不进候选</b>：没角色 = 没有任何权限点，连审核相关的菜单都看不到，
 * 加进审核池也履职不了。
 */
const audPlatformUsers = ref<AdminUserItem[]>([])
const audPlatformLoading = ref(false)
/** 已拉过就不重复拉（池成员变化不影响人员全集） */
let audPlatformLoaded = false

/** 当前弹窗的可选人清单：数据源池 = 有审核权限的人；平台池 = 有角色的在职人员 */
const audPickable = computed<AdminUserItem[]>(() =>
  audIsPlatform.value ? audPlatformUsers.value : audCapable.value,
)

/** 拉审核人候选（一次请求） */
async function loadPlatformUsers() {
  if (audPlatformLoaded || audPlatformLoading.value) return
  audPlatformLoading.value = true
  try {
    audPlatformUsers.value = await adminApi.listAuditorCandidates()
    audPlatformLoaded = true
  } catch (e) {
    toast(e instanceof Error ? e.message : '候选人员加载失败', 'warn')
  } finally {
    audPlatformLoading.value = false
  }
}

const audDsName = computed(() => {
  if (audIsPlatform.value) return audPoolName.value
  const d = dsList.value.find((x) => x.dsId === Number(audDsId.value))
  return d ? d.dsName : '—'
})

/** 当前审核人页选中的数据源分级（标题旁必须能看到 L1/L2/L3；平台池无分级） */
const audDsTier = computed(
  () => (audIsPlatform.value ? null : dsList.value.find((x) => x.dsId === Number(audDsId.value))?.tier ?? null),
)

/** 是否已在当前池（平台池的 audList 已按 kind 过滤，同一人可同时在另一个平台池） */
function audInPool(userId: number): boolean {
  return audList.value.some((a) => a.userId === userId && a.isActive)
}

/** 弹窗下拉的选项：已在池的置灰但保留（否则会以为「这个人不存在」） */
const audOptions = computed<MultiSelectOption[]>(() =>
  audPickable.value.map((u) => {
    const already = audInPool(u.userId)
    const py = pyOf(u.name)
    return {
      value: u.userId,
      label: u.name,
      // 只显示登录名：部门对「认人」没帮助，反而把名字挤窄
      sub: u.username,
      // 首字母 + 全拼都放进去，MultiSelect 本地过滤时一起匹配
      py: `${py.ini} ${py.full}`,
      disabled: already,
      badge: already ? '已在池' : u.roleTxt || undefined,
    }
  }),
)

const audPickedCount = computed(() => audPickedIds.value.length)

async function loadAuditors() {
  if (audDsId.value === '') {
    audAll.value = []
    return
  }
  audLoading.value = true
  try {
    audAll.value = await adminApi.listAuditors(audApiDsId.value)
  } catch (e) {
    toast(e instanceof Error ? e.message : '审核人加载失败', 'warn')
  } finally {
    audLoading.value = false
  }
}

/**
 * 加载「有审核权限的人」：持有 AUDITOR / ADMIN 角色的用户。
 *
 * <p>候选源用 `GET /admin/auditor-candidates`（已服务端过滤掉未分配角色的人），
 * 本地再筛 AUDITOR/ADMIN —— 审核权来自 `RolePerms` 里这两个角色，
 * 在没审核权的人里选名字，选到了也加不进去。
 */
async function loadAudCapable() {
  if (audCapableLoading.value) return
  audCapableLoading.value = true
  audCapableError.value = ''
  try {
    const candidates = await adminApi.listAuditorCandidates()
    audCapable.value = candidates
      .filter(
        (u) =>
          u.status === 'ACTIVE' &&
          (u.roleCodes.includes('AUDITOR') || u.roleCodes.includes('ADMIN')),
      )
      .sort((a, b) => a.userId - b.userId)
  } catch (e) {
    audCapableError.value = e instanceof Error ? e.message : '审核人候选加载失败'
  } finally {
    audCapableLoading.value = false
  }
}

async function openAudAdd() {
  if (audDsId.value === '') return toast('请先选择配置对象', 'warn')
  audPickedIds.value = []
  audAddShow.value = true
  if (audIsPlatform.value) {
    audKind.value = audPoolKind.value || 'OPSAUDIT'
    // 首次打开拉全量在职人员（后续复用）；下拉内自带本地模糊搜索
    void loadPlatformUsers()
    return
  }
  audKind.value = 'AUDITOR'
  void loadAudCapable()
}
/**
 * 全量替换式保存：未在列表中的会被置停用（不物理删除，保留审计追溯）。
 *
 * <p>`scopeRows` = **当前作用域**（数据源池 / 运维审核池 / 口径审核池）的完整名单；
 * 平台池提交时必须把另一个池的行原样带上——接口是 ds_id=0 全量替换，
 * 只传本池会被把另一池成员全部置停用。
 */
async function saveAuditors(scopeRows: DsAuditorItem[], tip: string): Promise<boolean> {
  if (audDsId.value === '') return false
  if (!opReason.value.trim()) {
    toast('请填写变更原因（审计留痕）', 'warn')
    return false
  }
  const next = audIsPlatform.value
    ? [...audAll.value.filter((a) => a.auditorKind !== audPoolKind.value), ...scopeRows]
    : scopeRows
  try {
    const r = await adminApi.updateAuditors(
      audApiDsId.value,
      next.map((a) => ({ userId: a.userId, auditorKind: a.auditorKind, isActive: a.isActive })),
      opReason.value.trim(),
    )
    toast(`${tip} · 变更 ${r.changed} 条`)
    await loadAuditors()
    return true
  } catch (e) {
    toast(e instanceof Error ? e.message : '审核人保存失败', 'warn')
    return false
  }
}

async function submitAudAdd() {
  if (!audPickedCount.value) return toast('请至少选择 1 位审核人', 'warn')
  if (!opReason.value.trim()) return toast('请填写变更原因（审计留痕）', 'warn')
  const pickedSet = new Set(audPickedIds.value.map(Number))
  const picks = audPickable.value.filter((u) => pickedSet.has(u.userId) && !audInPool(u.userId))
  if (!picks.length) return toast('所选用户已在当前审核池中', 'warn')
  audAdding.value = true
  try {
    // 只在本池内替换勾选项，其余成员（包含另一平台池的行）原样留给 saveAuditors 合并
    const next = audList.value.filter((a) => !picks.some((u) => u.userId === a.userId))
    picks.forEach((u) =>
      next.push({
        id: 0,
        dsId: audApiDsId.value,
        userId: u.userId,
        userName: u.name,
        deptName: u.deptName,
        auditorKind: audIsPlatform.value ? audPoolKind.value || 'OPSAUDIT' : audKind.value,
        isActive: true,
      }),
    )
    const ok = await saveAuditors(next, `已加入 ${picks.map((p) => p.name).join('、')}`)
    if (ok) audAddShow.value = false
  } finally {
    audAdding.value = false
  }
}

function removeAuditor(a: DsAuditorItem) {
  const next = audList.value.filter((x) => x.userId !== a.userId)
  if (!next.filter((x) => x.isActive).length) {
    return toast(
      audIsPlatform.value
        ? `${audPoolName.value}至少保留 1 位成员（否则对应提单页会没有候选审核人）`
        : '每个数据源至少保留 1 位审核人',
      'warn',
    )
  }
  const who = a.userName || String(a.userId)
  const scope = audIsPlatform.value ? audPoolName.value : `「${audDsName.value}」的审核池`
  askConfirm(
    {
      title: '移出审核人',
      msg: `确认把「${who}」从${scope}移出？移出后其不再具备该范围的审核资格（历史审批记录保留）。`,
      okText: '确认移出',
      danger: true,
    },
    () => saveAuditors(next, `已移出 ${who}`),
  )
}

/** 类型切换（仅数据源池：AUDITOR↔OWNER）；平台池的运维/口径是两套独立名单，不做互切 */
function toggleAuditorKind(a: DsAuditorItem) {
  const nextKind = a.auditorKind === 'AUDITOR' ? 'OWNER' : 'AUDITOR'
  const next = audList.value.map((x) =>
    x.userId === a.userId ? { ...x, auditorKind: nextKind } : x,
  )
  const who = a.userName || String(a.userId)
  askConfirm(
    {
      title: '变更审核角色',
      msg: `确认把「${who}」改为「${audKindOf(nextKind).t}」？这会改变他在该数据源的审批职责（${
        nextKind === 'OWNER' ? '责任人可代审' : '审核人参与会签'
      }）。`,
      okText: '确认变更',
      danger: true,
    },
    () => saveAuditors(next, `已切换 ${who} 的审核类型为「${audKindOf(nextKind).t}」`),
  )
}

/** 类型切换按钮文案（仅数据源池） */
const audToggleLabel = (a: DsAuditorItem) =>
  a.auditorKind === 'OWNER' ? '改为审核人' : '改为责任人'

const activeAuditorCount = computed(() => audList.value.filter((a) => a.isActive).length)

/* ================= 数据源登记 / 修改 / 凭证轮换 ================= */
const dsFormShow = ref(false)
/** 空 = 新增；非空 = 修改该 dsId */
const dsFormId = ref<number | null>(null)
const dsFormSaving = ref(false)
const dsForm = ref({
  dsCode: '',
  dsName: '',
  dbType: 'SQLSERVER',
  host: '',
  port: 1433,
  dbName: '',
  schemaName: 'dbo',
  tier: 'L1',
  status: 'ENABLED',
  exportRowThreshold: 10000,
  isStmtWhitelistEnabled: true,
  roIpWhitelist: '',
  connectTimeoutSec: 10,
  maxConnections: 10,
  remark: '',
  /** L3↔L1 跨级时必填 */
  tierChangeReason: '',
  /** 新增时至少填 RO_READONLY；修改时留空 = 不动凭证 */
  roUser: '',
  roPass: '',
  rwUser: '',
  rwPass: '',
})

function resetDsForm() {
  dsForm.value = {
    dsCode: '', dsName: '', dbType: 'SQLSERVER', host: '', port: 1433,
    dbName: '', schemaName: 'dbo', tier: 'L1', status: 'ENABLED',
    exportRowThreshold: 10000, isStmtWhitelistEnabled: true, roIpWhitelist: '',
    connectTimeoutSec: 10, maxConnections: 10, remark: '', tierChangeReason: '',
    roUser: '', roPass: '', rwUser: '', rwPass: '',
  }
}

/* 数据源表单的下拉选项（分级带中文说明，避免只看到 L1/L2/L3 不知道哪个更敏感） */
const dbTypeOptions: NiceOption[] = [
  { value: 'SQLSERVER', label: 'SQL Server' },
  { value: 'MYSQL', label: 'MySQL' },
]
const tierOptions: NiceOption[] = [
  { value: 'L1', label: 'L1 · 开发测试库', hint: '最不敏感 · 可免审批' },
  { value: 'L2', label: 'L2 · 一般业务库' },
  { value: 'L3', label: 'L3 · 核心生产库', hint: '最敏感 · 写操作需 2 人 + Owner' },
]
const dsStatusOptions: NiceOption[] = [
  { value: 'ENABLED', label: '启用' },
  { value: 'DISABLED', label: '停用', hint: '该库授权即时失效' },
]
const whitelistOptions: NiceOption[] = [
  { value: true, label: '启用', hint: '命中名单可免审' },
  { value: false, label: '关闭', hint: '每次都审批' },
]

function openDsCreate() {
  resetDsForm()
  dsFormId.value = null
  testResult.value = null
  dsFormShow.value = true
}

function openDsEdit(d: DatasourceItem) {
  resetDsForm()
  dsFormId.value = d.dsId
  dsForm.value = {
    ...dsForm.value,
    dsCode: d.dsCode,
    dsName: d.dsName,
    dbType: d.dbType || 'SQLSERVER',
    host: d.host || '',
    port: d.port ?? 1433,
    dbName: d.dbName || '',
    schemaName: 'dbo',
    tier: d.tier || 'L1',
    status: d.status || 'ENABLED',
    exportRowThreshold: d.exportRowThreshold ?? 10000,
    isStmtWhitelistEnabled: d.isStmtWhitelistEnabled,
    remark: d.remark || '',
  }
  testResult.value = null
  dsFormShow.value = true
}

async function saveDsForm() {
  const f = dsForm.value
  if (!f.dsCode.trim() || !f.dsName.trim()) return toast('编码与名称必填', 'warn')
  if (!f.host.trim() || !f.dbName.trim()) return toast('主机与库名必填', 'warn')
  if (!opReason.value.trim()) return toast('请填写变更原因（审计留痕）', 'warn')

  // 凭证：新增必须配只读账号；修改时为可选
  const credentials: { credType: string; username: string; password: string }[] = []
  if (f.roUser.trim() && f.roPass) {
    credentials.push({ credType: 'RO_READONLY', username: f.roUser.trim(), password: f.roPass })
  }
  if (f.rwUser.trim() && f.rwPass) {
    credentials.push({ credType: 'RW_EXEC', username: f.rwUser.trim(), password: f.rwPass })
  }
  if (dsFormId.value == null && !credentials.length) {
    return toast('新增数据源必须配置只读账号（工作台查询靠它）', 'warn')
  }

  dsFormSaving.value = true
  try {
    const payload = {
      dsCode: f.dsCode.trim(),
      dsName: f.dsName.trim(),
      dbType: f.dbType,
      host: f.host.trim(),
      port: Number(f.port),
      dbName: f.dbName.trim(),
      schemaName: f.dbType === 'SQLSERVER' ? f.schemaName.trim() || null : null,
      tier: f.tier,
      status: f.status,
      exportRowThreshold: Number(f.exportRowThreshold),
      isStmtWhitelistEnabled: f.isStmtWhitelistEnabled,
      roIpWhitelist: f.roIpWhitelist.trim() || null,
      connectTimeoutSec: Number(f.connectTimeoutSec),
      maxConnections: Number(f.maxConnections),
      remark: f.remark.trim() || null,
      credentials: credentials.length ? credentials : undefined,
      tierChangeReason: f.tierChangeReason.trim() || null,
      reason: opReason.value.trim(),
    }
    if (dsFormId.value == null) {
      await adminApi.createDatasource(payload)
      toast('数据源已登记')
    } else {
      await adminApi.updateDatasource(dsFormId.value, payload)
      toast('数据源已更新')
    }
    dsFormShow.value = false
    await loadDatasources()
  } catch (e) {
    toast(e instanceof Error ? e.message : '保存失败', 'warn')
  } finally {
    dsFormSaving.value = false
  }
}

/* ---- 测试连接 ---- */
/** 最近一次测试结论；null = 还没测 */
const testResult = ref<import('@/api/admin').DsTestConnectionResult | null>(null)
const testing = ref(false)

/**
 * 用表单当前值实测一次目标库。
 *
 * <p>取<b>只读账号</b>（RO_READONLY）—— 它是必填项，且正是工作台查询会用的账号，
 * 测通就等于「登记完能查」。没填账号/密码时直接提示，不发请求。
 *
 * <p>表单任一连接参数改动后结论立即失效（见下面 watch），
 * 否则会出现「测通过 → 改了端口 → 仍然显示绿色连接成功」的假象。
 */
async function doTestConnection() {
  const f = dsForm.value
  if (!f.host.trim()) return toast('请先填写主机', 'warn')
  if (!f.dbName.trim()) return toast('请先填写库名', 'warn')
  if (!f.roUser.trim()) return toast('请先填写只读账号的账号', 'warn')
  if (!f.roPass) return toast('请先填写只读账号的密码', 'warn')

  testing.value = true
  testResult.value = null
  try {
    testResult.value = await adminApi.testConnection({
      dbType: f.dbType,
      host: f.host.trim(),
      port: Number(f.port),
      dbName: f.dbName.trim(),
      username: f.roUser.trim(),
      password: f.roPass,
    })
  } catch (e) {
    // 走到这里说明是接口层失败（无权限 / 网络），不是「连不上目标库」
    testResult.value = {
      ok: false,
      durationMs: 0,
      errorType: 'REQUEST_FAILED',
      message: e instanceof Error ? e.message : '测试请求失败',
      hint: '请求未到达服务端，请检查登录状态与服务连通性',
    }
  } finally {
    testing.value = false
  }
}

/** 连接参数一变，上一次的测试结论就不再可信，必须清掉 */
watch(
  () => [
    dsForm.value.dbType,
    dsForm.value.host,
    dsForm.value.port,
    dsForm.value.dbName,
    dsForm.value.roUser,
    dsForm.value.roPass,
  ],
  () => {
    if (testResult.value) testResult.value = null
  },
)

/**
 * 切换数据库类型时同步默认端口。
 *
 * <p><b>只在端口还是「另一种类型的默认值」时才改</b>：
 * 一律强制改成默认端口会把用户手填的 13306 之类的自定义端口冲掉，
 * 那比不改更烦人。
 */
watch(
  () => dsForm.value.dbType,
  (next, prev) => {
    if (!prev || prev === next) return
    const prevDefault = prev === 'MYSQL' ? 3306 : 1433
    const nextDefault = next === 'MYSQL' ? 3306 : 1433
    if (Number(dsForm.value.port) === prevDefault) dsForm.value.port = nextDefault
  },
)

/** 凭证类型 → 中文名（界面上不暴露 RO_READONLY 这类枚举名） */
const CRED_LABEL: Record<string, string> = {
  RO_READONLY: '只读账号',
  RW_EXEC: '变更账号',
  RW_ADMIN: '管理账号',
}
const credLabel = (t: string) => CRED_LABEL[t] || t

/** 凭证状态 → 中文名（ACTIVE 这类枚举名对管理员没有意义） */
const CRED_STATUS_LABEL: Record<string, string> = {
  ACTIVE: '正常',
  ROTATING: '轮换中',
  DISABLED: '已停用',
}
const credStatus = (s: string) => CRED_STATUS_LABEL[s] || s

/* ---- 凭证轮换 ---- */
const rotateShow = ref(false)
const rotateDsId = ref<number | null>(null)
const rotateDsName = ref('')
/** 凭证弹窗标题旁要能看出该库分级（L3 的口令操作比 L1 敏感得多） */
const rotateDsTier = ref<string | null>(null)
const rotateType = ref<'RO_READONLY' | 'RW_EXEC' | 'RW_ADMIN'>('RO_READONLY')

const rotateTypeOptions: NiceOption[] = [
  { value: 'RO_READONLY', label: '只读账号', hint: '只能查' },
  { value: 'RW_EXEC', label: '变更账号', hint: '能改数据' },
  { value: 'RW_ADMIN', label: '管理账号', hint: '暂未启用', disabled: true },
]
const rotatePass = ref('')
const rotateSaving = ref(false)
const credList = ref<import('@/api/admin').DsCredentialItem[]>([])
const credLoading = ref(false)

async function openRotate(d: DatasourceItem) {
  rotateDsId.value = d.dsId
  rotateDsName.value = d.dsName
  rotateDsTier.value = d.tier ?? null
  rotateType.value = 'RO_READONLY'
  rotatePass.value = ''
  rotateShow.value = true
  credLoading.value = true
  try {
    credList.value = await adminApi.listCredentials(d.dsId)
  } catch {
    credList.value = []
  } finally {
    credLoading.value = false
  }
}

async function doRotate() {
  if (rotateDsId.value == null) return
  if (!rotatePass.value) return toast('请输入新密码', 'warn')
  rotateSaving.value = true
  try {
    await adminApi.rotateCredential(rotateDsId.value, rotateType.value, rotatePass.value)
    toast(`${credLabel(rotateType.value)}密码已轮换，旧密码立即失效`)
    rotatePass.value = ''
    credList.value = await adminApi.listCredentials(rotateDsId.value)
  } catch (e) {
    toast(e instanceof Error ? e.message : '轮换失败', 'warn')
  } finally {
    rotateSaving.value = false
  }
}

/* ================= 审批策略矩阵 ================= */
const policyRows = ref<import('@/api/admin').PolicyMatrixItem[]>([])
const policyLoading = ref(false)

async function loadPolicy() {
  policyLoading.value = true
  try {
    policyRows.value = await adminApi.listPolicyMatrix()
  } catch (e) {
    toast(e instanceof Error ? e.message : '策略矩阵加载失败', 'warn')
  } finally {
    policyLoading.value = false
  }
}

/** 就地调整某行（minApprovers / requireOwner / enabled），失败时回滚显示 */
async function patchPolicy(
  row: import('@/api/admin').PolicyMatrixItem,
  patch: { minApprovers?: number; requireOwner?: boolean; enabled?: boolean },
) {
  if (!opReason.value.trim()) return toast('请填写变更原因（审计留痕）', 'warn')
  const next = {
    minApprovers: patch.minApprovers ?? row.minApprovers,
    requireOwner: patch.requireOwner ?? row.requireOwner,
    notifyAuditors: row.notifyAuditors,
    enabled: patch.enabled ?? row.enabled,
  }
  try {
    const updated = await adminApi.updatePolicyRow(row.id, { ...next, reason: opReason.value.trim() })
    const i = policyRows.value.findIndex((r) => r.id === row.id)
    if (i >= 0) policyRows.value[i] = updated
    toast('策略已更新（仅影响新提交的工单）')
  } catch (e) {
    toast(e instanceof Error ? e.message : '策略更新失败', 'warn')
    await loadPolicy()
  }
}

/** 语句类别中文名 */

/**
 * 最少审批人数下拉项。
 *
 * <p>「0 人（免审批）」是特权选项：只允许 L1 开发测试库 + 普通变更 选，
 * 其他组合一律置灰 —— 生产库免审批等于不要审批，这里把规则画在界面上，
 * 不让管理员点了才被服务端拒。
 */
function approverOptions(r: import('@/api/admin').PolicyMatrixItem): NiceOption[] {
  const zeroAllowed = r.dsTier === 'L1' && r.stmtClass === 'NORMAL'
  return Array.from({ length: 11 }, (_, n) => ({
    value: n,
    label: n === 0 ? '0 人 · 免审批' : `${n} 人`,
    disabled: n === 0 && !zeroAllowed,
  }))
}
const STMT_CLASS_LABEL: Record<string, string> = {
  READ_ONLY: '只读',
  NORMAL: '一般变更',
  HIGH_RISK: '高危',
}

/** 该行是否受 L3 硬约束（服务端同样校验，这里只是提前提示） */
function isL3Write(r: import('@/api/admin').PolicyMatrixItem): boolean {
  return r.dsTier === 'L3' && r.stmtClass !== 'READ_ONLY'
}

/* ================= 敏感表分级（V12 表级安全分级） ================= */

const secRows = ref<SecLevelItem[]>([])
const secTotal = ref(0)
const secLoading = ref(false)
const secPage = ref(1)
const secSize = ref(20)
const secPageCount = computed(() => Math.max(1, Math.ceil(secTotal.value / secSize.value)))

/** 筛选：库（-2 = 只看已纳管库，-1 = 只看台账行） / 等级 / 关键字 */
const secFilterDs = ref<string | number>(-2)
const secFilterLevel = ref('')
const secKeyword = ref('')

/**
 * 敏感表分级只面向<b>已纳管的数据源表</b>：默认就排除台账行（ds_id IS NULL）——
 * 台账行是早期导入的原始清单，留着只会让人以为“这些库也能在这里配”。
 */
const secDsOptions = computed(() => [
  { value: -2, label: '全部数据源（仅已纳管库）' },
  ...dsFilterOptions.value,
])

const secLevelOptions: NiceOption[] = [
  { value: '', label: '全部等级' },
  { value: 'L1', label: 'L1 公开级' },
  { value: 'L2', label: 'L2 内部级' },
  { value: 'L3', label: 'L3 秘密级' },
  { value: 'L4', label: 'L4 机密级' },
]

/** 分项依据下拉：空 = 无该部分敏感内容 */
const secBasisOptions: NiceOption[] = [
  { value: '', label: '无' },
  { value: 'L2', label: 'L2 内部级' },
  { value: 'L3', label: 'L3 秘密级' },
  { value: 'L4', label: 'L4 机密级' },
]

async function loadSecLevels() {
  secLoading.value = true
  try {
    const r = await adminApi.listSecLevels({
      dsId: secFilterDs.value === '' ? undefined : Number(secFilterDs.value),
      level: secFilterLevel.value || undefined,
      keyword: secKeyword.value.trim() || undefined,
      page: secPage.value,
      size: secSize.value,
    })
    secRows.value = r.records
    secTotal.value = r.total
  } catch (e) {
    toast(e instanceof Error ? e.message : '敏感表分级加载失败', 'warn')
  } finally {
    secLoading.value = false
  }
}

function secSearch() {
  secPage.value = 1
  void loadSecLevels()
}

function secGoPage(delta: number) {
  const next = secPage.value + delta
  if (next < 1 || next > secPageCount.value) return
  secPage.value = next
  void loadSecLevels()
}

function secReset() {
  secFilterDs.value = -2
  secFilterLevel.value = ''
  secKeyword.value = ''
  secPage.value = 1
  void loadSecLevels()
}

/* ---- 新增 / 编辑弹窗 ---- */
const secShow = ref(false)
const secSaving = ref(false)
/** 被编辑行的 id；null = 新增 */
const secEditingId = ref<number | null>(null)
/** 编辑时原等级：等级只能上调，低于它的选项置灰 */
const secOriginLevel = ref<string | null>(null)

const secForm = reactive({
  dsId: '' as string | number,
  dbName: '',
  tableName: '',
  tableComment: '',
  systemName: '',
  securityLevel: 'L2',
  hasPersonalInfo: '',
  hasSensitiveInfo: '',
  hasTradeSecret: '',
  securityRemark: '',
  centerName: '信息管理中心',
  deptCode: '',
  remark: '',
})

/** 等级下拉：编辑时低于原等级的选项禁用（服务端同样会拒，这里提前画出来） */
const secFormLevelOptions = computed<NiceOption[]>(() =>
  ['L1', 'L2', 'L3', 'L4'].map((lv) => ({
    value: lv,
    label: `${lv} ${SEC_LEVEL_LABEL[lv] || ''}`,
    disabled: secOriginLevel.value != null && secLevelRank(lv) < secLevelRank(secOriginLevel.value),
  })),
)

/** 分项就高的最高档，用于提示「最终等级须 ≥ 分项就高」 */
const secFormBasisMax = computed(() =>
  Math.max(0, ...[secForm.hasPersonalInfo, secForm.hasSensitiveInfo, secForm.hasTradeSecret].map(secLevelRank)),
)

function openSecCreate() {
  secEditingId.value = null
  secOriginLevel.value = null
  Object.assign(secForm, {
    // 新增只能落在已纳管库：当前按某库筛选就默认该库，否则默认第一个数据源
    dsId:
      secFilterDs.value === '' || Number(secFilterDs.value) < 0
        ? dsList.value[0]?.dsId ?? ''
        : secFilterDs.value,
    dbName: '',
    tableName: '',
    tableComment: '',
    systemName: '',
    securityLevel: 'L2',
    hasPersonalInfo: '',
    hasSensitiveInfo: '',
    hasTradeSecret: '',
    securityRemark: '',
    centerName: '信息管理中心',
    deptCode: '',
    remark: '',
  })
  syncSecDbName()
  secShow.value = true
}

function openSecEdit(r: SecLevelItem) {
  secEditingId.value = r.id
  secOriginLevel.value = r.securityLevel
  Object.assign(secForm, {
    dsId: r.dsId ?? '',
    dbName: r.dbName || '',
    tableName: r.tableName,
    tableComment: r.tableComment || '',
    systemName: r.systemName || '',
    securityLevel: r.securityLevel,
    hasPersonalInfo: r.hasPersonalInfo || '',
    hasSensitiveInfo: r.hasSensitiveInfo || '',
    hasTradeSecret: r.hasTradeSecret || '',
    securityRemark: r.securityRemark || '',
    centerName: r.centerName || '信息管理中心',
    deptCode: r.deptCode || '',
    remark: r.remark || '',
  })
  // 已纳管行：库名交给数据源决定（存量行即使当年手填过也纠正回数据源口径）
  syncSecDbName()
  secShow.value = true
}

/**
 * 库名与数据源绑定（表级分级只针对已纳管库，库名恒由数据源决定）。
 *
 * <p><b>为什么选完数据源就把库名锁死</b>：表级分级的判定键是「库名 + 表名」，
 * 而 `securityLevel` 是按 `(ds_id, db_name, table_name)` 匹配的。若允许手填一个
 * 与数据源 `db_name` 不一致的库名，记录能存进去却永远匹配不上运行时查询 ——
 * 界面显示「已分级」，实际一点拦截都不生效，是最难排查的那种错。
 */
function syncSecDbName() {
  if (secForm.dsId === '') return
  const ds = dsList.value.find((d) => d.dsId === Number(secForm.dsId))
  // 切数据源必须**覆盖**而不是「空才填」：否则从 A 库切到 B 库时库名仍是 A 的，
  // 存下去就是一条永远匹配不上的脏记录
  secForm.dbName = ds?.dbName || ''
}

async function saveSecLevel() {
  if (!secForm.dsId) return toast('请选择所属数据源', 'warn')
  if (!secForm.dbName.trim()) {
    return toast('所选数据源缺少库名，请先到「数据源管理」补全', 'warn')
  }
  if (!secForm.tableName.trim()) return toast('请填写表名', 'warn')
  if (!secForm.securityLevel) return toast('请选择安全等级', 'warn')
  // 与服务端同口径：最终等级不能低于分项依据的最高档
  if (secLevelRank(secForm.securityLevel) < secFormBasisMax.value) {
    return toast(
      `安全等级（${secForm.securityLevel}）低于分项依据的最高档（L${secFormBasisMax.value}），最终等级须 ≥ 分项就高`,
      'warn',
    )
  }
  secSaving.value = true
  try {
    const payload = {
      dsId: secForm.dsId === '' ? null : Number(secForm.dsId),
      dbName: secForm.dbName.trim() || null,
      tableName: secForm.tableName.trim(),
      tableComment: secForm.tableComment.trim() || null,
      systemName: secForm.systemName.trim() || null,
      securityLevel: secForm.securityLevel,
      hasPersonalInfo: secForm.hasPersonalInfo || null,
      hasSensitiveInfo: secForm.hasSensitiveInfo || null,
      hasTradeSecret: secForm.hasTradeSecret || null,
      securityRemark: secForm.securityRemark.trim() || null,
      centerName: secForm.centerName.trim() || null,
      deptCode: secForm.deptCode.trim() || null,
      remark: secForm.remark.trim() || null,
    }
    if (secEditingId.value == null) {
      await adminApi.createSecLevel(payload)
      toast('已新增敏感表分级')
    } else {
      await adminApi.updateSecLevel(secEditingId.value, payload)
      toast('已保存（等级只能上调，服务端已校验）')
    }
    secShow.value = false
    await loadSecLevels()
  } catch (e) {
    toast(e instanceof Error ? e.message : '保存失败', 'warn')
  } finally {
    secSaving.value = false
  }
}

/** 启停：停用行不参与判定（幂等） */
function toggleSecLevel(r: SecLevelItem) {
  const next = r.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE'
  askConfirm(
    {
      title: next === 'ACTIVE' ? '启用分级' : '停用分级',
      msg:
        next === 'ACTIVE'
          ? `确认启用「${r.tableName}」的 ${r.securityLevel} 分级？启用后立即参与运行时判定。`
          : `确认停用「${r.tableName}」的分级？停用后该表不再参与拦截判定（等于降回库分级），是一个放开动作。`,
      okText: next === 'ACTIVE' ? '确认启用' : '确认停用',
      danger: next === 'DISABLED',
    },
    () => applySecToggle(r, next),
  )
}

async function applySecToggle(r: SecLevelItem, next: 'ACTIVE' | 'DISABLED') {
  try {
    await adminApi.toggleSecLevel(r.id, next)
    r.status = next
    toast(next === 'ACTIVE' ? '已启用（参与判定）' : '已停用（不参与判定）')
  } catch (e) {
    toast(e instanceof Error ? e.message : '状态更新失败', 'warn')
    await loadSecLevels()
  }
}

/** 库显示名：已纳管取数据源名，台账行直接显示库名 */
function secDsText(r: SecLevelItem): string {
  if (r.dsId == null) return r.dbName || '—'
  const ds = dsList.value.find((d) => d.dsId === r.dsId)
  return ds ? `${ds.dsName} / ${r.dbName}` : `${r.dbName}（ds#${r.dsId}）`
}

/* ================= 初始化 / 页签切换 ================= */
async function loadAll() {
  await Promise.all([loadUsers(), loadRoles(), loadDatasources()])

  // 授权页签的人选：优先「已分配角色的人」，其次当前页第一条
  // （默认选 admin(id=1) 那种无角色账号会让整张表看起来全是「未开」，容易误判）
  await loadGrantUserOptions()
  if (!grantUserId.value && grantUserOptions.value.length) {
    grantUserId.value = grantUserOptions.value[0].userId
  } else if (!grantUserId.value && userRows.value.length) {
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
  if (t === 'users') {
    void loadUsers().then(loadGrantUserOptions)
  } else if (t === 'role') void loadRoles()
  else if (t === 'grants') void loadAllGrants()
  else if (t === 'ds') void loadDatasources()
  else if (t === 'policy') void loadPolicy()
  else if (t === 'sensitive') void loadSecLevels()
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
          <div class="filters user-filters">
            <input
              v-model="userKeyword"
              class="input"
              placeholder="姓名 / 登录名 / 工号"
              @keyup.enter="searchUsers"
            />
            <input
              v-model="userDept"
              class="input"
              style="width: 130px"
              placeholder="部门"
              @keyup.enter="searchUsers"
            />
            <NiceSelect
              v-model="userRole"
              :options="userRoleOptions"
              placeholder="全部角色"
              style="width: 148px; flex: none"
              @change="searchUsers"
            />
            <NiceSelect
              v-model="userGrant"
              :options="userGrantOptions"
              placeholder="全部授权"
              style="width: 132px; flex: none"
              @change="searchUsers"
            />
            <NiceSelect
              v-model="userStatus"
              :options="userStatusOptions"
              placeholder="全部状态"
              style="width: 118px; flex: none"
              @change="searchUsers"
            />
            <button class="btn btn-sm btn-primary" :disabled="usersLoading" @click="searchUsers">查询</button>
            <button class="btn btn-sm" :disabled="!hasUserFilter || usersLoading" @click="resetUserFilters">
              重置
            </button>
            <span v-if="usersLoading" style="font-size: 12px; color: var(--text-2)">加载中…</span>
          </div>
          <div v-if="hasUserFilter" class="filter-summary">
            已按 <b>{{ userTotal }}</b> 条结果过滤 ·
            <span v-for="(p, i) in userFilterSummary" :key="p">
              {{ i > 0 ? ' · ' : '' }}{{ p }}
            </span>
          </div>
          <div class="tbl-scroll">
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
                <td colspan="8" class="loading-cell">
                  {{ hasUserFilter ? '没有符合筛选条件的用户' : '没有用户' }}
                </td>
              </tr>
            </tbody>
          </table>
          </div>
          <Pager
            :total="userTotal"
            :page="userPage"
            :page-count="userPageCount"
            :size="userSize"
            :loading="usersLoading"
            @go="userGoPage"
            @size="onUserSizeChange"
          >
            <span>
              共 {{ userTotal }} 人 · 有角色的排在前面 · 账号由 OA 源系统主导，平台只做角色与状态调整，不新增/删除
            </span>
          </Pager>
        </div>

        <!-- ============ 2. 角色权限（系统角色只读 · 自定义角色可编辑） ============ -->
        <div v-else-if="tab === 'role'" class="perm-layout">
          <div class="perm-side">
            <div class="cap">角色</div>
            <div
              v-for="r in roles"
              :key="r.roleCode"
              class="item"
              :class="{ on: curRoleCode === r.roleCode }"
              @click="curRoleCode = r.roleCode"
            >
              <span class="t-name">{{ r.roleName }}</span>
              <span v-if="r.isLocked" class="badge b-gray" style="margin-left: auto">系统</span>
              <span v-else class="badge b-blue" style="margin-left: auto">自定义</span>
            </div>
            <div v-if="!roles.length && !rolesLoading" class="foot" style="font-size: 12px; color: var(--text-3)">
              无角色数据
            </div>
            <div class="foot">
              <button class="btn btn-sm btn-primary" style="width: 100%" @click="openRoleNew">＋ 新建角色</button>
            </div>
          </div>
          <div class="perm-main">
            <div class="perm-tip">
              角色 = 功能权限点的集合，决定「能用哪些功能」；与「能碰哪些数据」的数据源授权体系正交。
              <b>系统角色的权限点固定</b>（改坏会导致管理员也进不去管理台），需要不同组合请新建自定义角色。
              权限点变更对已登录用户在<b>下次续期（≤30 分钟）或重新登录</b>后生效。
            </div>

            <template v-if="curRole">
              <!-- 自定义角色可以改名称 / 说明；系统角色只展示 -->
              <div v-if="roleEditable" style="display: flex; gap: 10px; flex-wrap: wrap; flex: none">
                <div class="field" style="margin-bottom: 0; width: 160px">
                  <label>角色编码</label>
                  <input class="input" :value="curRole.roleCode" disabled title="角色编码是功能权限的契约键，建好后不可修改" />
                </div>
                <div class="field" style="margin-bottom: 0; width: 180px">
                  <label>角色名称 <span class="req">*</span></label>
                  <input v-model="roleDraft.roleName" class="input" maxlength="64" />
                </div>
                <div class="field" style="margin-bottom: 0; flex: 1; min-width: 200px">
                  <label>角色说明</label>
                  <input v-model="roleDraft.description" class="input" maxlength="255" placeholder="这个角色是干什么用的" />
                </div>
              </div>

              <table class="table perm-table">
                <thead>
                  <tr>
                    <th v-if="roleEditable" style="width: 56px">授予</th>
                    <th style="width: 42%">权限点</th>
                    <th>短码</th>
                    <th style="width: 90px">持有</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="code in PERM_ORDER" :key="code">
                    <td v-if="roleEditable">
                      <input
                        type="checkbox"
                        :aria-label="PERM_LABEL[code]"
                        :checked="roleDraft.perms.includes(code)"
                        @change="toggleRolePerm(code)"
                      />
                    </td>
                    <td><b>{{ PERM_LABEL[code] }}</b></td>
                    <td style="color: var(--text-2); font-size: 12px">{{ code }}</td>
                    <td>
                      <span v-if="(roleEditable ? roleDraft.perms : curRole.perms).includes(code)" class="badge b-green">
                        已授予
                      </span>
                      <span v-else style="color: var(--text-3)">—</span>
                    </td>
                  </tr>
                </tbody>
              </table>

              <div style="display: flex; align-items: center; gap: 8px; flex: none; padding: 4px 0">
                <span style="font-size: 12px; color: var(--text-2)">
                  {{ curRole.roleName }}（{{ curRole.roleCode }}）·
                  {{ (roleEditable ? roleDraft.perms.length : curRole.perms.length) }} / {{ PERM_ORDER.length }} 个权限点
                  <span v-if="curRole.description">· {{ curRole.description }}</span>
                </span>
                <div class="spacer"></div>
                <template v-if="roleEditable">
                  <button class="btn btn-sm btn-danger" :disabled="roleSaving" @click="roleDelShow = true">删除角色</button>
                  <button class="btn btn-sm btn-primary" :disabled="roleSaving" @click="saveRoleChange">
                    {{ roleSaving ? '保存中…' : '保存' }}
                  </button>
                </template>
                <span v-else style="font-size: 12px; color: var(--text-3)">系统角色不可修改</span>
              </div>
            </template>
            <div v-else class="loading-cell">请选择左侧角色</div>
          </div>
        </div>

        <!-- ============ 3. 数据源授权（只列已授权 + 按需添加） ============ -->
        <div v-else-if="tab === 'grant'" class="list-scroll">
          <div class="filters">
            <span style="font-size: 12.5px; color: var(--text-2)">用户</span>
            <!-- 只列「已分配角色的人」：没有角色的账号登进来什么都看不见，授权给他没有意义 -->
            <MultiSelect
              v-model="grantUserPick"
              :options="grantUserSelectOptions"
              :multiple="false"
              :disabled="grantUserLoading"
              searchable
              search-placeholder="输入姓名 / 拼音 / 首字母"
              placeholder="选择用户（已分配角色的人）"
              empty-text="还没有人分配角色，请到「用户与角色」页签配置"
              style="width: 280px; flex: none"
            />

            <div class="divider" style="width: 1px; height: 18px; background: var(--border)"></div>

            <button
              class="btn btn-primary btn-sm"
              :disabled="!grantUserId || grantLoading"
              @click="openGrantAdd"
            >
              ＋ 新增授权
            </button>

            <span v-if="grantLoading" style="font-size: 12px; color: var(--text-2)">加载中…</span>
            <span v-else class="grant-count">
              已授权 <b>{{ grantedGroups.length }}</b> / {{ dsList.length }} 个数据源
            </span>
          </div>

          <div class="tbl-scroll">
          <table class="table grant-table">
            <thead>
              <tr>
                <th>数据源</th>
                <th style="width: 105px">分级</th>
                <th style="width: 130px">库</th>
                <th style="width: 110px">范围</th>
                <th style="width: 130px; text-align: center">可查询</th>
                <th style="width: 130px; text-align: center">可提单</th>
                <th style="width: 90px; text-align: center">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="g in grantedGroups" :key="g.ds.dsId">
                <td>
                  <b>{{ g.ds.dsName }}</b>
                  <div class="ds-code">{{ g.ds.dsCode }}</div>
                </td>
                <td>
                  <DsTierBadge :tier="g.ds.tier" short />
                </td>
                <td class="num">{{ g.ds.dbName || '—' }}</td>
                <td>
                  <!-- 权限可能只来自表级授权：此时整库开关没意义，必须说清楚 -->
                  <span v-if="g.star" class="badge b-blue">整库</span>
                  <span
                    v-else
                    class="badge b-purple"
                    :title="`仅授权以下表：${g.tables.map((t) => t.tableName).join('、')}`"
                  >
                    表级 {{ g.tables.length }} 张
                  </span>
                  <!-- 「仅查询」必须显眼：否则看到「可查询 已开」会误以为能提单 -->
                  <span
                    v-if="isQueryOnly(g)"
                    class="badge b-amber"
                    style="margin-left: 4px"
                    title="只有查询权限，不能提交变更工单"
                  >
                    仅查询
                  </span>
                </td>
                <td style="text-align: center">
                  <span
                    v-if="!g.star"
                    class="dim"
                    :title="`权限来自表级授权，本页不改；表清单见「授权管理台」`"
                  >
                    见表级
                  </span>
                  <span
                    v-else
                    class="switch-wrap"
                    :class="{ on: !!g.star.canQuery }"
                    role="switch"
                    :aria-checked="!!g.star.canQuery"
                    tabindex="0"
                    :title="g.star.canQuery ? '点击关闭查询权限（会同时关闭提单）' : '点击开启查询权限'"
                    @click="toggleGrant(g, 'q')"
                    @keydown.enter.prevent="toggleGrant(g, 'q')"
                    @keydown.space.prevent="toggleGrant(g, 'q')"
                  >
                    <span class="switch" :class="{ on: !!g.star.canQuery }"></span>
                    <span class="sw-txt">{{ g.star.canQuery ? '已开' : '未开' }}</span>
                  </span>
                </td>
                <td style="text-align: center">
                  <span v-if="!g.star" class="dim">见表级</span>
                  <span
                    v-else
                    class="switch-wrap"
                    :class="{ on: !!g.star.canSubmit }"
                    role="switch"
                    :aria-checked="!!g.star.canSubmit"
                    tabindex="0"
                    :title="
                      g.star.canSubmit
                        ? '点击关闭提单权限（查询权限保留）'
                        : '点击开启提单权限（会自动开启查询）'
                    "
                    @click="toggleGrant(g, 't')"
                    @keydown.enter.prevent="toggleGrant(g, 't')"
                    @keydown.space.prevent="toggleGrant(g, 't')"
                  >
                    <span class="switch" :class="{ on: !!g.star.canSubmit }"></span>
                    <span class="sw-txt">{{ g.star.canSubmit ? '已开' : '未开' }}</span>
                  </span>
                </td>
                <td style="text-align: center">
                  <button class="btn btn-sm btn-revoke" @click="openRevoke(g)">收回</button>
                </td>
              </tr>
              <tr v-if="!grantedGroups.length && !grantLoading">
                <td colspan="7" class="loading-cell">
                  <template v-if="!grantUserId">请先选择用户</template>
                  <template v-else-if="!dsList.length">平台尚未纳管任何数据源</template>
                  <template v-else>
                    该用户暂无任何数据源权限 —— 点上方「＋ 添加数据源授权」开通
                  </template>
                </td>
              </tr>
            </tbody>
          </table>
          </div>
          <div class="pager" style="border-top: 1px solid var(--border)">
            只显示<b>该用户已有权限</b>的数据源；未授权的库在客户端<b>完全不可见</b>（不下发清单与只读凭证）。
            此处控制整库（<code>*</code>）授权，表级细化见「授权管理台」。
          </div>
        </div>

        <!-- ============ 4. 数据源管理（登记 / 修改 / 凭证轮换） ============ -->
        <div v-else-if="tab === 'ds'" class="list-scroll">
          <div class="filters">
            <button class="btn btn-primary btn-sm" @click="openDsCreate">＋ 登记数据源</button>
            <span style="font-size: 12px; color: var(--text-2)">
              密码可随时在「编辑」里重填覆盖（V14 起不再加密存储，不会再出现「解密失败」）
            </span>
          </div>
          <div class="tbl-scroll">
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
                <th style="width: 150px">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="d in dsList" :key="d.dsId">
                <td><b>{{ d.dsName }}</b></td>
                <td class="num">{{ d.dsCode }}</td>
                <td>{{ d.dbType || '—' }}</td>
                <td class="num">{{ d.dbName || '—' }}</td>
                <td>
                  <DsTierBadge :tier="d.tier" short />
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
                <td class="nowrap">
                  <button class="btn btn-sm" style="margin-right: 4px" @click="openDsEdit(d)">编辑</button>
                  <!--
                    「凭证」按钮已按需求下线（V14：凭证不再加密，改密码直接在「编辑」里填即可，
                    不必再走「选类型 → 输密码 → 确认轮换」这一套）。
                    保留代码便于以后恢复：
                    <button class="btn btn-sm" @click="openRotate(d)">凭证</button>
                  -->
                </td>
              </tr>
              <tr v-if="!dsList.length && !dsLoading">
                <td colspan="10" class="loading-cell">平台尚未纳管任何数据源</td>
              </tr>
            </tbody>
          </table>
          </div>
          <div class="pager" style="border-top: 1px solid var(--border)">
            账号分离：<b>只读账号</b>（RO_READONLY）只能查，工作台用它；<b>变更账号</b>（RW_EXEC）能改，只在服务端执行工单时用 —— 两个账号都不会下发到客户端。
          </div>
        </div>

        <!-- ============ 6. 审批策略矩阵 ============ -->
        <div v-else-if="tab === 'policy'" class="list-scroll">
          <div class="perm-tip" style="margin: 10px 12px">
            「库分级 × 语句类别 → 需要几个人审批」。改动<b>只影响新提交</b>的工单，
            已提工单的判定是提交时快照，不回溯重算。
            <br />硬约束：免审批（0 人）仅允许 <b>L1 开发测试库 + 一般变更</b>；L3 核心生产库的写操作必须 ≥ 2 人且含 Owner。
          </div>
          <div class="tbl-scroll">
          <table class="table">
            <thead>
              <tr>
                <th>分级</th>
                <th>语句类别</th>
                <th style="width: 190px">最少审批人数</th>
                <th style="width: 110px">须含 Owner</th>
                <th style="width: 100px">企微通知</th>
                <th style="width: 100px">启用</th>
                <th>最近修改</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="r in policyRows" :key="r.id">
                <td>
                  <DsTierBadge :tier="r.dsTier" short />
                </td>
                <td>
                  <span
                    class="badge"
                    :class="r.stmtClass === 'HIGH_RISK' ? 'b-red' : r.stmtClass === 'NORMAL' ? 'b-amber' : 'b-gray'"
                  >
                    {{ STMT_CLASS_LABEL[r.stmtClass] || r.stmtClass }}
                  </span>
                </td>
                <td>
                  <NiceSelect
                    size="sm"
                    :model-value="r.minApprovers"
                    :options="approverOptions(r)"
                    style="width: 118px"
                    @change="(v) => patchPolicy(r, { minApprovers: Number(v) })"
                  />
                </td>
                <td>
                  <span
                    v-if="isL3Write(r)"
                    class="badge b-amber"
                    title="L3 核心生产库的写操作必须包含数据 Owner，此开关不可关闭"
                  >
                    强制 Owner
                  </span>
                  <span
                    v-else
                    class="switch-wrap"
                    :class="{ on: r.requireOwner }"
                    role="switch"
                    :aria-checked="r.requireOwner"
                    tabindex="0"
                    :title="r.requireOwner ? '点击关闭：不强制包含数据 Owner' : '点击开启：必须包含 1 名数据 Owner'"
                    @click="patchPolicy(r, { requireOwner: !r.requireOwner })"
                    @keydown.enter.prevent="patchPolicy(r, { requireOwner: !r.requireOwner })"
                    @keydown.space.prevent="patchPolicy(r, { requireOwner: !r.requireOwner })"
                  >
                    <span class="switch" :class="{ on: r.requireOwner }"></span>
                    <span class="sw-txt">{{ r.requireOwner ? '需要' : '不需要' }}</span>
                  </span>
                </td>
                <td>
                  <span
                    class="badge"
                    :class="r.notifyAuditors ? 'b-blue' : 'b-gray'"
                    title="提单后是否企微通知审核人；该开关 Phase 1 暂不支持在线修改"
                  >
                    {{ r.notifyAuditors ? '通知' : '不通知' }}
                  </span>
                </td>
                <td>
                  <span
                    class="switch-wrap"
                    :class="{ on: r.enabled }"
                    role="switch"
                    :aria-checked="r.enabled"
                    tabindex="0"
                    :title="r.enabled ? '点击停用：该行在判定时被跳过，按缺配置 fail-safe 处理' : '点击启用该行策略'"
                    @click="patchPolicy(r, { enabled: !r.enabled })"
                    @keydown.enter.prevent="patchPolicy(r, { enabled: !r.enabled })"
                    @keydown.space.prevent="patchPolicy(r, { enabled: !r.enabled })"
                  >
                    <span class="switch" :class="{ on: r.enabled }"></span>
                    <span class="sw-txt">{{ r.enabled ? '启用' : '停用' }}</span>
                  </span>
                </td>
                <td class="nowrap">
                  {{ r.updatedByName || '—' }}
                  <div style="font-size: 11px; color: var(--text-3)">{{ r.updatedAt || '' }}</div>
                </td>
              </tr>
              <tr v-if="!policyRows.length && !policyLoading">
                <td colspan="7" class="loading-cell">策略矩阵为空（Flyway 种子应已有 9 行）</td>
              </tr>
            </tbody>
          </table>
          </div>
          <div class="pager" style="border-top: 1px solid var(--border)">
            停用的行在判定时跳过 —— 跳过后按「缺配置」fail-safe 处理（2 人 + 必须 Owner）。
          </div>
        </div>

        <!-- ============ 5. 授权管理台 ============ -->
        <div v-else-if="tab === 'grants'" class="list-scroll">
          <div class="filters">
            <DsSelect
              v-model="grantFilterDs"
              :options="[{ value: '', label: '全部数据源' }, ...dsFilterOptions]"
              placeholder="全部数据源"
              style="width: 240px; flex: none"
              @change="grantPage = 1; loadAllGrants()"
            />
            <span v-if="grantsLoading" style="font-size: 12px; color: var(--text-2)">加载中…</span>
          </div>
          <div class="tbl-scroll">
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
                <td class="nowrap">
                  <b>{{ g.dsName || g.dsCode || g.dsId }}</b>
                  <DsTierBadge :tier="g.dsTier" short style="margin-left: 6px" />
                </td>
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
          </div>
          <Pager
            :total="grantTotal"
            :page="grantPage"
            :page-count="grantPageCount"
            :size="grantSize"
            :loading="grantsLoading"
            @go="grantGoPage"
            @size="onGrantSizeChange"
          >
            <span>共 {{ grantTotal }} 条 · 收回（两项均否）时行保留，供审计追溯</span>
          </Pager>
        </div>

        <!-- ============ 6b. 敏感表分级（V12 表级安全分级） ============ -->
        <div v-else-if="tab === 'sensitive'" class="list-scroll">
          <div class="perm-tip" style="margin: 10px 12px">
            表级<b>数据敏感度</b>（L1 公开 / L2 内部 / L3 秘密 / L4 机密），与库的运维分级（L1 开发测试 / L2 一般业务 / L3 核心生产）是
            <b>两套独立体系</b>。按<b>已纳管数据源的库表</b>配置；判定口径：<b>有表级记录以表级为主</b>，没有记录按库分级现状。
            <br />命中后只升不降：L3 变更需 ≥1 名审核人，L4 需 ≥2 人会签且必含 Owner；
            跨中心成员查询 L2+ 表将被拦截并引导提工单。等级<b>只能上调不能下调</b>，且须 ≥ 分项依据的最高档。
          </div>

          <div class="filters">
            <DsSelect
              v-model="secFilterDs"
              :options="secDsOptions"
              placeholder="全部数据源"
              empty-text="暂无数据源"
              style="width: 230px; flex: none"
              @change="secSearch"
            />
            <NiceSelect
              v-model="secFilterLevel"
              :options="secLevelOptions"
              placeholder="全部等级"
              style="width: 150px; flex: none"
              @change="secSearch"
            />
            <input
              v-model="secKeyword"
              class="input"
              placeholder="表名 / 中文名 / 系统名"
              style="width: 220px"
              @keyup.enter="secSearch"
            />
            <button class="btn btn-sm btn-primary" :disabled="secLoading" @click="secSearch">查询</button>
            <button class="btn btn-sm" @click="secReset">重置</button>
            <span style="margin-left: auto"></span>
            <button class="btn btn-sm btn-primary" @click="openSecCreate">＋ 新增分级</button>
            <span v-if="secLoading" style="font-size: 12px; color: var(--text-2)">加载中…</span>
          </div>

          <div class="tbl-scroll">
            <table class="table">
              <thead>
                <tr>
                  <th>库</th>
                  <th>表名</th>
                  <th>表中文名</th>
                  <th>所属系统</th>
                  <th style="width: 110px">安全等级</th>
                  <th>分项依据</th>
                  <th>中心</th>
                  <th style="width: 90px">状态</th>
                  <th>更新时间 / 人</th>
                  <th style="width: 150px">操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="r in secRows" :key="r.id">
                  <td class="nowrap">
                    <b>{{ secDsText(r) }}</b>
                    <!-- 台账行：库还没纳管，仅靠 dbName 回退匹配 -->
                    <span v-if="r.dsId == null" class="badge b-gray" style="margin-left: 4px" title="库未纳管，按库名回退匹配">
                      台账
                    </span>
                  </td>
                  <td class="nowrap"><code style="font-size: 12px">{{ r.tableName }}</code></td>
                  <td class="wrap" style="max-width: 220px">{{ r.tableComment || '—' }}</td>
                  <td class="nowrap">{{ r.systemName || '—' }}</td>
                  <td class="nowrap">
                    <SecLevelBadge :level="r.securityLevel" full />
                  </td>
                  <td class="wrap" style="font-size: 11.5px; color: var(--text-2); max-width: 190px">
                    <template v-if="r.hasPersonalInfo || r.hasSensitiveInfo || r.hasTradeSecret">
                      <span v-if="r.hasPersonalInfo" class="badge b-gray" style="margin-right: 3px">
                        个人信息 {{ r.hasPersonalInfo }}
                      </span>
                      <span v-if="r.hasSensitiveInfo" class="badge b-gray" style="margin-right: 3px">
                        敏感个人信息 {{ r.hasSensitiveInfo }}
                      </span>
                      <span v-if="r.hasTradeSecret" class="badge b-gray">商业秘密 {{ r.hasTradeSecret }}</span>
                    </template>
                    <span v-else style="color: var(--text-3)">—</span>
                  </td>
                  <td class="nowrap">{{ r.centerName || '—' }}</td>
                  <td class="nowrap">
                    <span class="badge" :class="r.status === 'ACTIVE' ? 'b-green' : 'b-gray'">
                      {{ r.status === 'ACTIVE' ? '参与判定' : '已停用' }}
                    </span>
                  </td>
                  <td class="nowrap">
                    {{ r.updatedByName || r.updatedBy || '—' }}
                    <div style="font-size: 11px; color: var(--text-3)">{{ r.updatedAt || '' }}</div>
                  </td>
                  <td class="nowrap">
                    <button class="btn btn-sm" @click="openSecEdit(r)">编辑</button>
                    <button class="btn btn-sm" style="margin-left: 4px" @click="toggleSecLevel(r)">
                      {{ r.status === 'ACTIVE' ? '停用' : '启用' }}
                    </button>
                  </td>
                </tr>
                <tr v-if="!secRows.length && !secLoading">
                  <td colspan="10" class="loading-cell">清单为空（可点「新增分级」，或用后端脚本导入首批数据）</td>
                </tr>
              </tbody>
            </table>
          </div>

          <Pager
            :total="secTotal"
            :page="secPage"
            :page-count="secPageCount"
            :size="secSize"
            :loading="secLoading"
            @go="secGoPage"
            @size="(n) => { secSize = n; secPage = 1; loadSecLevels() }"
          >
            <span>共 {{ secTotal }} 条 · 停用行不参与判定 · 清单改动不影响已提工单（提交时快照）</span>
          </Pager>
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
            <br />
            <b>运维审核池</b>决定谁能审运维报备工单，<b>口径审核池</b>决定谁能审指标口径增删改——两个池互相独立，
            进入名单才具备对应审核资格，与数据源审核人互不影响。
          </div>

          <div class="filters">
            <span style="font-size: 12.5px; color: var(--text-2)">配置对象</span>
            <DsSelect
              v-model="audDsId"
              :options="[
                { value: 0, label: '运维审核池' },
                { value: -1, label: '口径审核池' },
                ...dsFilterOptions,
              ]"
              placeholder="请选择"
              style="width: 260px; flex: none"
            />
            <span style="font-size: 12px; color: var(--text-2)">在池 {{ activeAuditorCount }} 人</span>
            <div style="flex: 1"></div>
            <button class="btn btn-sm btn-primary" :disabled="audDsId === ''" @click="openAudAdd">
              ＋ 添加审核人
            </button>
          </div>

          <div class="tbl-scroll">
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
              <tr v-for="a in audVisibleList" :key="a.id || a.userId + ':' + a.auditorKind">
                <td><b>{{ a.userName || a.userId }}</b></td>
                <td class="num">{{ a.userId }}</td>
                <td>{{ a.deptName || '—' }}</td>
                <td>
                  <span class="badge" :class="'b-' + audKindOf(a.auditorKind).c">
                    {{ audKindOf(a.auditorKind).t }}
                  </span>
                </td>
                <td>
                  <span class="badge" :class="a.isActive ? 'b-green' : 'b-gray'">{{ a.isActive ? '在池' : '已停用' }}</span>
                </td>
                <td>
                  <button
                    v-if="!audIsPlatform"
                    class="btn btn-sm"
                    :disabled="!a.isActive"
                    @click="toggleAuditorKind(a)"
                  >
                    {{ audToggleLabel(a) }}
                  </button>
                  <button
                    v-if="a.isActive"
                    class="btn btn-sm"
                    :style="audIsPlatform ? '' : 'margin-left: 4px'"
                    @click="removeAuditor(a)"
                  >
                    移出
                  </button>
                </td>
              </tr>
              <tr v-if="audDsId === ''">
                <td colspan="6" class="loading-cell">请先选择配置对象（运维审核池 / 口径审核池 / 数据源）</td>
              </tr>
              <tr v-else-if="!audVisibleList.length && !audLoading">
                <td colspan="6" class="loading-cell">
                  {{ audIsPlatform ? audPoolName + '尚未配置成员：请「＋ 添加审核人」把有资格的人加进来' : '该数据源尚未配置审核人 · 至少需 1 人才能提交工单' }}
                </td>
              </tr>
            </tbody>
          </table>
          </div>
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

    <!-- 通用二次确认（表格里的高危 / 提权操作） -->
    <AppModal :show="confirmShow" :title="confirmTitle" @close="confirmShow = false">
      <div style="font-size: 13px; line-height: 1.8; color: var(--text-2)">{{ confirmMsg }}</div>
      <template #footer>
        <button class="btn" @click="confirmShow = false">取消</button>
        <button class="btn" :class="confirmDanger ? 'btn-danger' : 'btn-primary'" @click="confirmOk">
          {{ confirmOkText }}
        </button>
      </template>
    </AppModal>

    <!-- 添加审核人弹窗 -->
    <AppModal :show="audAddShow" wide title="添加审核人" @close="audAddShow = false">
      <div class="grant-add-head">
        <span>
          <template v-if="audIsPlatform"><b>{{ audPoolName }}</b></template>
          <template v-else>数据源 <b>{{ audDsName }}</b></template>
          <DsTierBadge :tier="audDsTier" short style="margin-left: 6px" />
          ·
          {{ audIsPlatform ? '按姓名搜索在职在用账号，选中后加入本池' : '仅列出有审核权限的人（持有审核人或管理员角色）' }}
        </span>
        <span class="grant-add-cnt">已选 <b>{{ audPickedCount }}</b></span>
      </div>

      <div class="aud-pick-row">
        <div class="field" style="margin-bottom: 0; flex: 1; min-width: 0">
          <label>审核人 <span class="req">*</span></label>
          <MultiSelect
            v-model="audPickedIds"
            :options="audOptions"
            :disabled="audIsPlatform ? false : audCapableLoading"
            :searchable="true"
            :loading="audIsPlatform && audPlatformLoading"
            :search-placeholder="'输入姓名 / 拼音 / 首字母'"
            :placeholder="audIsPlatform ? '从下拉中选择（可多选）' : '从有审核权限的人中选择（可多选）'"
            :empty-text="audIsPlatform ? '暂无可选人员（验证「用户管理」权限后重试）' : '没有找到有审核权限的人'"
          />
        </div>
        <div class="field" v-if="!audIsPlatform" style="margin-bottom: 0; width: 132px; flex: none">
          <label>加入身份</label>
          <NiceSelect v-model="audKind" :options="audKindOptions" placeholder="请选择" />
        </div>
      </div>

      <div v-if="audIsPlatform && !audPlatformUsers.length && !audPlatformLoading" class="loading-cell">
        暂无可选人员，可在下拉内输入姓名 / 拼音 / 首字母搜索
      </div>
      <div v-else-if="audIsPlatform && audPlatformLoading" class="loading-cell">
        <span class="spinner"></span>正在加载在职人员…
      </div>
      <div v-else-if="audCapableLoading" class="loading-cell">
        <span class="spinner"></span>正在加载有审核权限的人…
      </div>
      <div v-else-if="audCapableError" class="loading-cell" style="color: var(--red)">
        {{ audCapableError }}
      </div>
      <div v-else-if="!audIsPlatform && !audCapable.length" class="loading-cell">
        没有找到持有「审核人 / 管理员」角色的人 —— 请先到「用户与角色」给他们分配角色
      </div>
      <div v-else-if="!audPickable.length" class="loading-cell">输入姓名或登录名搜索人员</div>

      <div class="field" style="margin-top: 12px; margin-bottom: 0">
        <label>变更原因 <span class="req">*</span></label>
        <input v-model="opReason" class="input" placeholder="写入审计日志，如：新增项目审核人" />
      </div>

      <template #footer>
        <button class="btn" @click="audAddShow = false">取消</button>
        <button class="btn btn-primary" :disabled="!audPickedCount || audAdding" @click="submitAudAdd">
          {{ audAdding ? '提交中…' : `确认加入（${audPickedCount}）` }}
        </button>
      </template>
    </AppModal>

    <!-- 敏感表分级：新增 / 编辑弹窗 -->
    <AppModal
      :show="secShow"
      wide
      :title="secEditingId == null ? '新增敏感表分级' : '编辑敏感表分级'"
      @close="secShow = false"
    >
      <div class="form-grid">
        <div class="field">
          <label>所属数据源 <span class="req">*</span></label>
          <DsSelect
            v-model="secForm.dsId"
            :options="dsFilterOptions"
            placeholder="请选择数据源"
            empty-text="暂无数据源，请先到「数据源管理」登记"
            style="width: 100%"
            @change="syncSecDbName"
          />
          <div style="font-size: 11.5px; color: var(--text-3); margin-top: 4px">
            表级分级按 <b>库名 + 表名</b> 匹配运行时查询，库名由所选数据源决定
          </div>
        </div>

        <div class="field">
          <label>库名</label>
          <input
            v-model="secForm.dbName"
            class="input"
            readonly
            disabled
            placeholder="由数据源自动带入"
          />
          <div style="font-size: 11.5px; color: var(--text-3); margin-top: 4px">
            已锁定为数据源的 <code>db_name</code>（手填不一致会永远不生效）
          </div>
        </div>

        <div class="field">
          <label>表名 <span class="req">*</span></label>
          <input v-model="secForm.tableName" class="input" placeholder="物理表名（保存时自动转小写）" />
        </div>

        <div class="field">
          <label>表中文名 / 注释</label>
          <input v-model="secForm.tableComment" class="input" placeholder="如 订单主表" />
        </div>

        <div class="field">
          <label>所属系统</label>
          <input v-model="secForm.systemName" class="input" placeholder="如 WMS / OMS / 数据中台" />
        </div>

        <div class="field">
          <label>安全等级 <span class="req">*</span></label>
          <NiceSelect v-model="secForm.securityLevel" :options="secFormLevelOptions" placeholder="请选择" />
          <div style="font-size: 11.5px; color: var(--text-3); margin-top: 4px">
            <template v-if="secOriginLevel">
              当前 {{ secOriginLevel }} · <b>只能上调不能下调</b>
            </template>
            <template v-else>最终等级须 ≥ 下方三个分项依据的最高档</template>
          </div>
        </div>

        <div class="field">
          <label>含个人信息</label>
          <NiceSelect v-model="secForm.hasPersonalInfo" :options="secBasisOptions" placeholder="无" />
        </div>

        <div class="field">
          <label>含敏感个人信息</label>
          <NiceSelect v-model="secForm.hasSensitiveInfo" :options="secBasisOptions" placeholder="无" />
        </div>

        <div class="field">
          <label>涉商业秘密</label>
          <NiceSelect v-model="secForm.hasTradeSecret" :options="secBasisOptions" placeholder="无" />
        </div>

        <div class="field">
          <label>所属中心</label>
          <input v-model="secForm.centerName" class="input" placeholder="默认 信息管理中心" />
          <div style="font-size: 11.5px; color: var(--text-3); margin-top: 4px">
            判定维度：非本中心成员访问 L2+ 表会被拦截
          </div>
        </div>

        <div class="field">
          <label>部门编码</label>
          <input v-model="secForm.deptCode" class="input" placeholder="预留字段，可留空" />
        </div>

        <div class="field">
          <label>判定备注</label>
          <input v-model="secForm.securityRemark" class="input" placeholder="如 含身份证号 → L4" />
        </div>

        <div class="field">
          <label>备注</label>
          <input v-model="secForm.remark" class="input" placeholder="可选" />
        </div>
      </div>

      <div v-if="secFormBasisMax > secLevelRank(secForm.securityLevel)" class="risk-line risk-HIGH" style="margin-top: 10px">
        <b style="flex: none">注意</b>
        <span>
          分项依据最高档为 L{{ secFormBasisMax }}，最终等级不能低于它（服务端会拒绝保存）
        </span>
      </div>

      <template #footer>
        <button class="btn" :disabled="secSaving" @click="secShow = false">取消</button>
        <button class="btn btn-primary" :disabled="secSaving" @click="saveSecLevel">
          {{ secSaving ? '保存中…' : '保存' }}
        </button>
      </template>
    </AppModal>

    <!-- 新增授权弹窗：用户 → 数据源 → 表名（默认 * 整库）→ 权限 -->
    <AppModal :show="grantAddShow" title="新增授权" @close="grantAddShow = false">
      <div class="grant-add-head" style="margin-bottom: 10px">
        <span>
          用户
          <b>{{ grantUserOptions.find((u) => u.userId === grantUserId)?.name || grantUserId }}</b>
          · 精确指定「哪个库的哪张表」能做什么
        </span>
      </div>

      <div class="field">
        <label>数据源 <span class="req">*</span></label>
        <DsSelect
          v-model="grantAddDsId"
          :options="dsFilterOptions"
          placeholder="请选择数据源"
          empty-text="平台尚未纳管任何数据源"
          style="width: 100%"
        />
        <div v-if="grantAddDs" style="margin-top: 6px; display: flex; align-items: center; gap: 8px">
          <DsTierBadge :tier="grantAddDs.tier" short />
          <span class="ds-code">{{ grantAddDs.dsCode }}</span>
          <span class="num" style="font-size: 12px; color: var(--text-3)">库：{{ grantAddDs.dbName || '—' }}</span>
        </div>
      </div>

      <div class="field">
        <label>表名</label>
        <input
          v-model="grantAddTable"
          class="input"
          placeholder="* = 整库；也可填单表名，如 sys_user"
        />
        <div style="font-size: 11.5px; color: var(--text-3); margin-top: 4px">
          默认 <code>*</code> 授权整库；填具体表名则只放行那张表（表级收紧优先于 <code>*</code> 行）
        </div>
      </div>

      <div class="field">
        <label>权限</label>
        <div style="display: flex; align-items: center; gap: 18px; padding: 2px 0">
          <span
            class="switch-wrap"
            :class="{ on: grantAddCanQuery }"
            role="switch"
            :aria-checked="grantAddCanQuery"
            tabindex="0"
            title="只读查询权限"
            @click="setGrantAddPick('q')"
            @keydown.enter.prevent="setGrantAddPick('q')"
            @keydown.space.prevent="setGrantAddPick('q')"
          >
            <span class="switch" :class="{ on: grantAddCanQuery }"></span>
            <span class="sw-txt">可查询</span>
          </span>
          <span
            class="switch-wrap"
            :class="{ on: grantAddCanSubmit }"
            role="switch"
            :aria-checked="grantAddCanSubmit"
            tabindex="0"
            title="提交变更工单的权限（开启会自动点亮可查询）"
            @click="setGrantAddPick('t')"
            @keydown.enter.prevent="setGrantAddPick('t')"
            @keydown.space.prevent="setGrantAddPick('t')"
          >
            <span class="switch" :class="{ on: grantAddCanSubmit }"></span>
            <span class="sw-txt">可提单</span>
          </span>
          <span class="badge" :class="grantAddBothOff ? 'b-gray' : grantAddCanSubmit ? 'b-green' : 'b-blue'">
            {{ grantAddBothOff ? '无权限' : grantAddCanSubmit ? '查询 + 提单' : '仅查询' }}
          </span>
        </div>
      </div>

      <div v-if="grantAddExisting" class="hit-strip miss" style="margin: 8px 0 0">
        <span class="ic">!</span>
        <div>
          该用户在此范围（<code>{{ grantAddExisting.tableName }}</code>）已有授权，
          提交后将<b>覆盖</b>为本次勾选的结果。
        </div>
      </div>

      <div v-if="grantAddBothOff" class="hit-strip miss" style="margin: 8px 0 0">
        <span class="ic">!</span>
        <div>两项权限都关闭等于<b>收回</b>该范围授权 —— 请改用列表里的「收回」按钮。</div>
      </div>

      <div class="field" style="margin-top: 12px; margin-bottom: 0">
        <label>变更原因 <span class="req">*</span></label>
        <input v-model="opReason" class="input" placeholder="写入审计日志，如：为其开通 XX 库只读查询" />
      </div>

      <template #footer>
        <button class="btn" @click="grantAddShow = false">取消</button>
        <button
          class="btn btn-primary"
          :disabled="grantAddSubmitting || grantAddBothOff"
          @click="submitGrantAdd"
        >
          {{ grantAddSubmitting ? '提交中…' : '确认授权' }}
        </button>
      </template>
    </AppModal>

    <!-- 收回授权确认弹窗 -->
    <AppModal :show="revokeShow" title="收回数据源权限" title-color="var(--red)" @close="revokeShow = false">
      <div v-if="revokeTarget" style="display: flex; flex-direction: column; gap: 10px">
        <div style="font-size: 13px">
          确认收回
          <b>{{ grantUserOptions.find((u) => u.userId === grantUserId)?.name || grantUserId }}</b>
          对 <b>{{ revokeTarget.ds.dsName }}</b> 的全部权限？
        </div>
        <div class="risk-line risk-MID">
          <b style="flex: none">影响</b>
          <span>
            整库授权{{ revokeTarget.star ? '（可查询/可提单）' : '（无）' }}
            <template v-if="revokeTarget.tables.length">
              + {{ revokeTarget.tables.length }} 条表级授权
            </template>
            一并收回；客户端立即看不到该库。授权行保留供审计追溯，可随时重新添加。
          </span>
        </div>
        <div class="field" style="margin-bottom: 0">
          <label>变更原因 <span class="req">*</span></label>
          <input v-model="opReason" class="input" placeholder="写入审计日志，如：项目结束回收权限" />
        </div>
      </div>
      <template #footer>
        <button class="btn" @click="revokeShow = false">取消</button>
        <button class="btn btn-danger" :disabled="revokeSubmitting" @click="submitRevoke">
          {{ revokeSubmitting ? '收回中…' : '确认收回' }}
        </button>
      </template>
    </AppModal>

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

    <!-- 新建角色弹窗 -->
    <AppModal :show="roleNewShow" title="新建角色" @close="roleNewShow = false">
      <div style="display: flex; flex-direction: column; gap: 10px">
        <div class="field" style="margin-bottom: 0">
          <label>
            角色编码 <span class="req">*</span>
            <span style="color: var(--text-3); font-weight: 400">大写字母 / 数字 / 下划线，建好后不可修改</span>
          </label>
          <input v-model="roleNewForm.roleCode" class="input" placeholder="如 RISK_REVIEWER" maxlength="32" />
        </div>
        <div class="field" style="margin-bottom: 0">
          <label>角色名称 <span class="req">*</span></label>
          <input v-model="roleNewForm.roleName" class="input" placeholder="如 风险复核员" maxlength="64" />
        </div>
        <div class="field" style="margin-bottom: 0">
          <label>角色说明</label>
          <input v-model="roleNewForm.description" class="input" placeholder="可选：这个角色负责什么" maxlength="255" />
        </div>
        <div class="field" style="margin-bottom: 0">
          <label>
            权限点 <span class="req">*</span>
            <span style="color: var(--text-3); font-weight: 400">已选 {{ roleNewPerms.length }} / {{ PERM_ORDER.length }}</span>
          </label>
          <div style="display: grid; grid-template-columns: 1fr 1fr; gap: 6px 14px; padding: 4px 0">
            <label
              v-for="code in PERM_ORDER"
              :key="code"
              style="display: flex; align-items: center; gap: 6px; font-size: 12.5px; font-weight: 400"
            >
              <input type="checkbox" :checked="roleNewPerms.includes(code)" @change="toggleNewPerm(code)" />
              {{ PERM_LABEL[code] }}
            </label>
          </div>
        </div>
        <div class="risk-line risk-MID">
          <b style="flex: none">提示</b>
          <span>权限点只决定「能用哪些功能」；能不能碰某个库还要在「数据源授权」里单独开通。角色建好后可在本页继续调整权限点。</span>
        </div>
      </div>
      <template #footer>
        <button class="btn" @click="roleNewShow = false">取消</button>
        <button class="btn btn-primary" :disabled="roleNewSaving" @click="submitRoleNew">
          {{ roleNewSaving ? '创建中…' : '创建' }}
        </button>
      </template>
    </AppModal>

    <!-- 删除角色确认 -->
    <AppModal :show="roleDelShow" title="删除角色" title-color="var(--red)" @close="roleDelShow = false">
      <div v-if="curRole" style="display: flex; flex-direction: column; gap: 10px">
        <div style="font-size: 13px">
          确认删除角色 <b>{{ curRole.roleName }}</b>（{{ curRole.roleCode }}）？
        </div>
        <div class="risk-line risk-MID">
          <b style="flex: none">注意</b>
          <span>仍被用户持有的角色不能删除（需先到「用户与角色」把这些人改成其它角色）。删除后该角色的权限点配置一并移除，不可恢复。</span>
        </div>
        <div class="field" style="margin-bottom: 0">
          <label>变更原因 <span class="req">*</span></label>
          <input v-model="opReason" class="input" placeholder="写入审计日志，如：角色合并，停用该角色" />
        </div>
      </div>
      <template #footer>
        <button class="btn" @click="roleDelShow = false">取消</button>
        <button class="btn btn-danger" :disabled="roleDelSaving" @click="doDeleteRole">
          {{ roleDelSaving ? '删除中…' : '确认删除' }}
        </button>
      </template>
    </AppModal>

    <!-- 数据源登记 / 修改弹窗 -->
    <AppModal
      :show="dsFormShow"
      wide
      :title="dsFormId == null ? '登记数据源' : `修改数据源 · ${dsForm.dsName}`"
      @close="dsFormShow = false"
    >
      <!-- ① 连接与账号：必须排在最前。
           原来凭证区在弹窗底部，正文滚高 766px 而可视区只有 663px，
           管理员不滚动就以为「没有填密码的地方」——登录信息被埋在了折叠区外面。 -->
      <div class="card-title" style="margin-top: 0">
        连接信息
        <span class="sub">填完可先点「测试连接」验证，再保存</span>
      </div>
      <div style="display: grid; grid-template-columns: 1fr 1fr 1fr 1fr; gap: 10px 14px">
        <div class="field">
          <label>数据库类型 <span class="req">*</span></label>
          <NiceSelect v-model="dsForm.dbType" :options="dbTypeOptions" placeholder="请选择" />
        </div>
        <div class="field" style="grid-column: span 2">
          <label>主机 <span class="req">*</span></label>
          <input v-model="dsForm.host" class="input" placeholder="192.168.0.117" />
        </div>
        <div class="field">
          <label>端口 <span class="req">*</span></label>
          <!-- placeholder 跟类型走：MySQL 下显示 1433 会让人以为必填 SQL Server 端口 -->
          <input
            v-model.number="dsForm.port"
            class="input"
            type="number"
            :placeholder="dsForm.dbType === 'MYSQL' ? '3306' : '1433'"
          />
        </div>
        <div class="field">
          <label>库名 <span class="req">*</span></label>
          <input
            v-model="dsForm.dbName"
            class="input"
            :placeholder="dsForm.dbType === 'MYSQL' ? 'hooya_pim_goods_test1' : 'ctd_test'"
          />
        </div>
        <div class="field">
          <label>Schema（仅 SQL Server）</label>
          <input
            v-model="dsForm.schemaName"
            class="input"
            placeholder="dbo"
            :disabled="dsForm.dbType !== 'SQLSERVER'"
          />
        </div>
      </div>

      <div class="card-title" style="margin-top: 12px">
        账号凭证
        <span class="sub">
          {{ dsFormId == null ? '新增必须配置只读账号' : '留空 = 不改现有密码' }}
        </span>
      </div>

      <!--
        两组账号必须靠分组标题区分职责，组内字段才敢简写成「账号 / 密码」。
        直接平铺成四个「账号 / 密码」的话，谁也分不清哪组是查询用、哪组是执行用。
      -->
      <div class="cred-group">
        <div class="cred-group-h">
          <span class="cred-tag tag-blue">只读账号</span>
          <span class="cred-group-desc">
            <b>必填</b>。工作台查表、看表结构、导出结果都用它 —— 库里给这个账号只读权限就行
          </span>
        </div>
        <div class="cred-row">
          <div class="field">
            <label>账号 <span class="req">*</span></label>
            <input
              v-model="dsForm.roUser"
              class="input"
              placeholder="能查数据的库账号"
              autocomplete="off"
              aria-label="只读账号"
            />
          </div>
          <div class="field">
            <label>密码 <span class="req">*</span></label>
            <input
              v-model="dsForm.roPass"
              class="input"
              type="password"
              placeholder="上面那个账号的密码"
              autocomplete="new-password"
              aria-label="只读账号密码"
            />
          </div>
        </div>
      </div>

      <div class="cred-group">
        <div class="cred-group-h">
          <span class="cred-tag tag-purple">变更账号</span>
          <span class="cred-group-desc">
            可选。提工单<b>改数据</b>（改/删/增）时，由服务端用它去库里执行 ——
            <b>只用来查询的数据源可以不填</b>；不填则该库的变更工单执行会失败
          </span>
        </div>
        <div class="cred-row">
          <div class="field">
            <label>账号</label>
            <input
              v-model="dsForm.rwUser"
              class="input"
              placeholder="能改数据的库账号（可空）"
              autocomplete="off"
              aria-label="变更账号"
            />
          </div>
          <div class="field">
            <label>密码</label>
            <input
              v-model="dsForm.rwPass"
              class="input"
              type="password"
              placeholder="上面那个账号的密码（可空）"
              autocomplete="new-password"
              aria-label="变更账号密码"
            />
          </div>
        </div>
      </div>

      <!-- 测试连接：结论就地展示，不弹 toast（要看错误原文与分类建议） -->
      <div class="ds-test-row">
        <button class="btn btn-sm" :disabled="testing" @click="doTestConnection">
          {{ testing ? '测试中…' : '⚡ 测试连接' }}
        </button>
        <span class="ds-test-tip">用上面的<b>只读账号</b>实测一次，不会保存任何内容</span>
      </div>
      <div
        v-if="testResult"
        class="ds-test-result"
        :class="testResult.ok ? 'ok' : 'bad'"
      >
        <div class="tr-head">
          <b>{{ testResult.ok ? '✓ 连接成功' : '✗ 连接失败' }}</b>
          <span class="tr-meta">{{ testResult.durationMs }}ms</span>
          <span v-if="testResult.ok && testResult.dbVersion" class="tr-meta">
            · {{ testResult.dbVersion }}
          </span>
          <span v-if="testResult.ok && testResult.username" class="tr-meta">
            · 账号 {{ testResult.username }}
          </span>
        </div>
        <div v-if="!testResult.ok" class="tr-body">
          <div v-if="testResult.hint" class="tr-hint">{{ testResult.hint }}</div>
          <div v-if="testResult.errorMsg" class="tr-raw">{{ testResult.errorMsg }}</div>
        </div>
      </div>

      <!-- ② 平台侧配置 -->
      <div class="card-title" style="margin-top: 14px">
        平台配置
        <span class="sub">编码与名称用于授权矩阵与审计留痕</span>
      </div>
      <div style="display: grid; grid-template-columns: 1fr 1fr; gap: 10px 14px">
        <div class="field">
          <label>业务编码 <span class="req">*</span></label>
          <input v-model="dsForm.dsCode" class="input" placeholder="如 ctd-test-db（全局唯一）" />
        </div>
        <div class="field">
          <label>显示名 <span class="req">*</span></label>
          <input v-model="dsForm.dsName" class="input" placeholder="如 CTD 测试库" />
        </div>
        <div class="field">
          <label>分级 <span class="req">*</span></label>
          <NiceSelect v-model="dsForm.tier" :options="tierOptions" placeholder="请选择" />
        </div>
        <div class="field">
          <label>状态</label>
          <NiceSelect v-model="dsForm.status" :options="dsStatusOptions" placeholder="请选择" />
        </div>
        <div class="field">
          <label>导出行数阈值</label>
          <input v-model.number="dsForm.exportRowThreshold" class="input" type="number" />
        </div>
        <div class="field">
          <label>语句放行名单</label>
          <NiceSelect
            v-model="dsForm.isStmtWhitelistEnabled"
            :options="whitelistOptions"
            placeholder="请选择"
          />
        </div>
        <div class="field">
          <label>只读凭证来源 IP 白名单</label>
          <input v-model="dsForm.roIpWhitelist" class="input" placeholder="192.168.0.0/16" />
        </div>
        <div class="field">
          <label>备注</label>
          <input v-model="dsForm.remark" class="input" placeholder="可选" />
        </div>
        <div v-if="dsFormId != null" class="field" style="grid-column: 1 / -1">
          <label>分级变更原因（L3 ↔ L1 跨级时必填）</label>
          <input v-model="dsForm.tierChangeReason" class="input" placeholder="跨核心生产与开发测试，属敏感操作" />
        </div>
      </div>

      <div class="risk-line risk-MID" style="margin-top: 10px">
        <b style="flex: none">安全</b>
        <span>
          密码保存后可随时在「编辑」里重填覆盖（不再有「加密后读不回、只能轮换」的限制）。
          请仅授予必要的库权限，并注意：<b>能读平台数据库的人即可读到这些密码</b>。
        </span>
      </div>

      <template #footer>
        <button class="btn" @click="dsFormShow = false">取消</button>
        <button class="btn btn-primary" :disabled="dsFormSaving" @click="saveDsForm">
          {{ dsFormSaving ? '保存中…' : '保存' }}
        </button>
      </template>
    </AppModal>

    <!--
      凭证轮换弹窗已按需求下线（V14）：
      凭证不再加密，改密码直接在「编辑数据源」的账号密码处填即可，
      不必再走「选类型 → 输密码 → 确认轮换」这套流程。整段保留便于以后恢复。

    <AppModal
      :show="rotateShow"
      :title="`凭证管理 · ${rotateDsName}${rotateDsTier ? '（' + rotateDsTier + ' ' + (TIER_LABEL[rotateDsTier] || '') + '）' : ''}`"
      @close="rotateShow = false"
    >
      ...
    </AppModal>
    -->
  </section>
</template>
