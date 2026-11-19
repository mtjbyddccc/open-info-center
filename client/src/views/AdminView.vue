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

type TabKey = 'users' | 'role' | 'grant' | 'ds' | 'grants' | 'policy' | 'sensitive' | 'converge' | 'auditor' | 'cfg'
const tab = ref<TabKey>('users')

const TABS: { key: TabKey; label: string; ready: boolean }[] = [
  { key: 'users', label: '用户与角色', ready: true },
  { key: 'role', label: '角色权限', ready: true },
  { key: 'grant', label: '数据源授权', ready: true },
  { key: 'ds', label: '数据源管理', ready: true },
  { key: 'grants', label: '授权管理台', ready: true },
  { key: 'policy', label: '审批策略', ready: true },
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

/**
 * 授权页签的用户选择器。
 *
 * <p><b>为什么要单独一套选项</b>：`userRows` 只是「用户与角色」页签当前页的 20 条，
 * 而 `sys_user` 有 2162 人（OA 同步）。直接拿 `userRows` 做下拉，管理员只能给前 20 个人授权。
 * 这里默认列出「已有角色的 3 个人」+ 搜索结果，并把已选中的人始终保留在列表里。
 */
const grantUserKeyword = ref('')
const grantUserSearching = ref(false)
const grantUserOptions = ref<AdminUserItem[]>([])

/**
 * 拉「所有已分配角色的人」作为默认选项。
 *
 * <p>为什么不复用 {@code userRows}：那只是「用户与角色」页签当前页的 20 条，
 * 而 `sys_user` 有 2162 人。`raphael`(id=36)、`fuxiaobo`(id=915) 根本不在第一页，
 * 管理员想给审核人开权限却在下拉里找不到人。
 *
 * <p>按 {@code roleId} 逐角色查（角色只有 3 个，每个角色下的人很少），
 * 这样能拿到**全部**有角色的人，与实际需要授权的对象一致。
 */
async function loadGrantUserOptions() {
  const map = new Map<number, AdminUserItem>()
  const roleIds = roles.value.map((r) => r.roleId).filter((x): x is number => typeof x === 'number')
  if (!roleIds.length) {
    // 角色还没加载出来：退化为当前页里筛有角色的人
    for (const u of userRows.value) {
      if (u.roleCodes && u.roleCodes.length) map.set(u.userId, u)
    }
  } else {
    const results = await Promise.all(
      roleIds.map((roleId) =>
        adminApi.listUsers({ roleId, page: 1, size: 200 }).catch(() => ({ records: [] as AdminUserItem[] })),
      ),
    )
    for (const r of results) {
      for (const u of r.records) map.set(u.userId, u)
    }
  }
  // 保留已选中的人与搜索结果，避免下拉项在刷新后消失
  for (const u of grantUserOptions.value) map.set(u.userId, u)
  if (grantUserId.value != null && !map.has(grantUserId.value)) {
    const cur = userRows.value.find((u) => u.userId === grantUserId.value)
    if (cur) map.set(cur.userId, cur)
  }
  grantUserOptions.value = [...map.values()].sort((a, b) => a.userId - b.userId)
}

async function searchGrantUsers() {
  const kw = grantUserKeyword.value.trim()
  if (!kw) {
    await loadGrantUserOptions()
    return
  }
  grantUserSearching.value = true
  try {
    const r = await adminApi.listUsers({ keyword: kw, page: 1, size: 20 })
    const map = new Map(grantUserOptions.value.map((u) => [u.userId, u]))
    for (const u of r.records) map.set(u.userId, u)
    grantUserOptions.value = [...map.values()]
    if (!r.records.length) toast(`没有匹配「${kw}」的用户`, 'warn')
  } catch (e) {
    toast(e instanceof Error ? e.message : '用户检索失败', 'warn')
  } finally {
    grantUserSearching.value = false
  }
}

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
  tier: 'L3',
  status: 'ENABLED',
  exportRowThreshold: 10000,
  isStmtWhitelistEnabled: true,
  roIpWhitelist: '',
  connectTimeoutSec: 10,
  maxConnections: 10,
  remark: '',
  /** L1↔L3 跨级时必填 */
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
    dbName: '', schemaName: 'dbo', tier: 'L3', status: 'ENABLED',
    exportRowThreshold: 10000, isStmtWhitelistEnabled: true, roIpWhitelist: '',
    connectTimeoutSec: 10, maxConnections: 10, remark: '', tierChangeReason: '',
    roUser: '', roPass: '', rwUser: '', rwPass: '',
  }
}

function openDsCreate() {
  resetDsForm()
  dsFormId.value = null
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
    tier: d.tier || 'L3',
    status: d.status || 'ENABLED',
    exportRowThreshold: d.exportRowThreshold ?? 10000,
    isStmtWhitelistEnabled: d.isStmtWhitelistEnabled,
    remark: d.remark || '',
  }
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
    return toast('新增数据源必须配置 RO_READONLY 只读账号', 'warn')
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

/* ---- 凭证轮换 ---- */
const rotateShow = ref(false)
const rotateDsId = ref<number | null>(null)
const rotateDsName = ref('')
const rotateType = ref<'RO_READONLY' | 'RW_EXEC' | 'RW_ADMIN'>('RO_READONLY')
const rotatePass = ref('')
const rotateSaving = ref(false)
const credList = ref<import('@/api/admin').DsCredentialItem[]>([])
const credLoading = ref(false)

async function openRotate(d: DatasourceItem) {
  rotateDsId.value = d.dsId
  rotateDsName.value = d.dsName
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
  if (!rotatePass.value) return toast('请输入新口令', 'warn')
  rotateSaving.value = true
  try {
    await adminApi.rotateCredential(rotateDsId.value, rotateType.value, rotatePass.value)
    toast(`${rotateType.value} 口令已轮换，旧口令立即失效`)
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
const STMT_CLASS_LABEL: Record<string, string> = {
  READ_ONLY: '只读',
  NORMAL: '一般变更',
  HIGH_RISK: '高危',
}

/** 该行是否受 L1 硬约束（服务端同样校验，这里只是提前提示） */
function isL1Write(r: import('@/api/admin').PolicyMatrixItem): boolean {
  return r.dsTier === 'L1' && r.stmtClass !== 'READ_ONLY'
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
            <select v-model="grantUserId" style="min-width: 190px">
              <option v-if="!grantUserOptions.length" :value="null">（请先搜索用户）</option>
              <option v-for="u in grantUserOptions" :key="u.userId" :value="u.userId">
                {{ u.name }}（{{ u.username }}）{{ u.roleTxt ? ' · ' + u.roleTxt : ' · 无角色' }}
              </option>
            </select>

            <input
              v-model="grantUserKeyword"
              class="input"
              style="width: 180px"
              placeholder="搜索姓名 / 登录名后回车"
              @keyup.enter="searchGrantUsers"
            />
            <button class="btn btn-sm" :disabled="grantUserSearching" @click="searchGrantUsers">
              {{ grantUserSearching ? '搜索中…' : '搜索' }}
            </button>

            <span style="font-size: 11.5px; color: var(--text-3)">
              开「可提单」自动开「可查询」；关「可查询」联动关「可提单」（服务端强制）
            </span>
            <span v-if="grantLoading" style="font-size: 12px; color: var(--text-2)">加载中…</span>
          </div>
          <table class="table grant-table">
            <thead>
              <tr>
                <th>数据源</th>
                <th style="width: 105px">分级</th>
                <th style="width: 130px">库</th>
                <th style="width: 150px; text-align: center">可查询</th>
                <th style="width: 150px; text-align: center">可提单</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="d in dsList" :key="d.dsId">
                <td>
                  <b>{{ d.dsName }}</b>
                  <div class="ds-code">{{ d.dsCode }}</div>
                </td>
                <td>
                  <span class="badge" :class="TIER_CLASS[d.tier || ''] || 'b-gray'">
                    {{ d.tier }} {{ TIER_LABEL[d.tier || ''] || '' }}
                  </span>
                </td>
                <td class="num">{{ d.dbName || '—' }}</td>
                <td style="text-align: center">
                  <span
                    class="switch-wrap"
                    :class="{ on: grantState(d.dsId).canQuery }"
                    role="switch"
                    :aria-checked="grantState(d.dsId).canQuery"
                    tabindex="0"
                    :title="grantState(d.dsId).canQuery ? '点击关闭查询权限（会同时关闭提单）' : '点击开启查询权限'"
                    @click="toggleGrant(d, 'q')"
                    @keydown.enter.prevent="toggleGrant(d, 'q')"
                    @keydown.space.prevent="toggleGrant(d, 'q')"
                  >
                    <span class="switch" :class="{ on: grantState(d.dsId).canQuery }"></span>
                    <span class="sw-txt">{{ grantState(d.dsId).canQuery ? '已开' : '未开' }}</span>
                  </span>
                </td>
                <td style="text-align: center">
                  <span
                    class="switch-wrap"
                    :class="{ on: grantState(d.dsId).canSubmit }"
                    role="switch"
                    :aria-checked="grantState(d.dsId).canSubmit"
                    tabindex="0"
                    :title="
                      grantState(d.dsId).canSubmit
                        ? '点击关闭提单权限（查询权限保留）'
                        : '点击开启提单权限（会自动开启查询）'
                    "
                    @click="toggleGrant(d, 't')"
                    @keydown.enter.prevent="toggleGrant(d, 't')"
                    @keydown.space.prevent="toggleGrant(d, 't')"
                  >
                    <span class="switch" :class="{ on: grantState(d.dsId).canSubmit }"></span>
                    <span class="sw-txt">{{ grantState(d.dsId).canSubmit ? '已开' : '未开' }}</span>
                  </span>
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

        <!-- ============ 4. 数据源管理（登记 / 修改 / 凭证轮换） ============ -->
        <div v-else-if="tab === 'ds'" class="list-scroll">
          <div class="filters">
            <button class="btn btn-primary btn-sm" @click="openDsCreate">＋ 登记数据源</button>
            <span style="font-size: 12px; color: var(--text-2)">
              口令只在本页出现一次，AES-256-GCM 加密落库后不可再读取 —— 忘记只能轮换
            </span>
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
                <td class="nowrap">
                  <button class="btn btn-sm" style="margin-right: 4px" @click="openDsEdit(d)">编辑</button>
                  <button class="btn btn-sm" @click="openRotate(d)">凭证</button>
                </td>
              </tr>
              <tr v-if="!dsList.length && !dsLoading">
                <td colspan="10" class="loading-cell">平台尚未纳管任何数据源</td>
              </tr>
            </tbody>
          </table>
          <div class="pager" style="border-top: 1px solid var(--border)">
            账号分离：RO_READONLY 用于工作台查询、RW_EXEC 仅服务端执行工单时使用；两者都不下发客户端（模型 B）。
          </div>
        </div>

        <!-- ============ 6. 审批策略矩阵 ============ -->
        <div v-else-if="tab === 'policy'" class="list-scroll">
          <div class="perm-tip" style="margin: 10px 12px">
            「库分级 × 语句类别 → 需要几个人审批」。改动<b>只影响新提交</b>的工单，
            已提工单的判定是提交时快照，不回溯重算。
            <br />硬约束：免审批（0 人）仅允许 <b>L3 + 一般变更</b>；L1 的写操作必须 ≥ 2 人且含 Owner。
          </div>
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
                  <span class="badge" :class="TIER_CLASS[r.dsTier] || 'b-gray'">
                    {{ r.dsTier }} {{ TIER_LABEL[r.dsTier] || '' }}
                  </span>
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
                  <select
                    :value="r.minApprovers"
                    style="width: 100%"
                    @change="patchPolicy(r, { minApprovers: Number(($event.target as HTMLSelectElement).value) })"
                  >
                    <option
                      v-for="n in 11"
                      :key="n - 1"
                      :value="n - 1"
                      :disabled="n - 1 === 0 && !(r.dsTier === 'L3' && r.stmtClass === 'NORMAL')"
                    >
                      {{ n - 1 === 0 ? '0 · 免审批' : `${n - 1} 人` }}
                    </option>
                  </select>
                </td>
                <td>
                  <span class="badge" :class="r.requireOwner ? 'b-green' : 'b-gray'">
                    {{ r.requireOwner ? '是' : '否' }}
                  </span>
                  <div v-if="isL1Write(r)" style="font-size: 11px; color: var(--text-3)">L1 强制</div>
                </td>
                <td>
                  <span class="badge" :class="r.notifyAuditors ? 'b-blue' : 'b-gray'">
                    {{ r.notifyAuditors ? '开' : '关' }}
                  </span>
                </td>
                <td>
                  <button class="btn btn-sm" @click="patchPolicy(r, { enabled: !r.enabled })">
                    <span class="badge" :class="r.enabled ? 'b-green' : 'b-red'">
                      {{ r.enabled ? '启用' : '停用' }}
                    </span>
                  </button>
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
          <div class="pager" style="border-top: 1px solid var(--border)">
            停用的行在判定时跳过 —— 跳过后按「缺配置」fail-safe 处理（2 人 + 必须 Owner）。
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

    <!-- 数据源登记 / 修改弹窗 -->
    <AppModal
      :show="dsFormShow"
      wide
      :title="dsFormId == null ? '登记数据源' : `修改数据源 · ${dsForm.dsName}`"
      @close="dsFormShow = false"
    >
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
          <label>数据库类型 <span class="req">*</span></label>
          <select v-model="dsForm.dbType" class="input">
            <option value="SQLSERVER">SQL Server</option>
            <option value="MYSQL">MySQL</option>
          </select>
        </div>
        <div class="field">
          <label>分级 <span class="req">*</span></label>
          <select v-model="dsForm.tier" class="input">
            <option value="L1">L1 · 核心生产库</option>
            <option value="L2">L2 · 一般业务库</option>
            <option value="L3">L3 · 开发测试库</option>
          </select>
        </div>
        <div class="field">
          <label>主机 <span class="req">*</span></label>
          <input v-model="dsForm.host" class="input" placeholder="192.168.0.117" />
        </div>
        <div class="field">
          <label>端口 <span class="req">*</span></label>
          <input v-model.number="dsForm.port" class="input" type="number" placeholder="1433" />
        </div>
        <div class="field">
          <label>库名 <span class="req">*</span></label>
          <input v-model="dsForm.dbName" class="input" placeholder="ctd_test" />
        </div>
        <div class="field">
          <label>Schema（仅 SQL Server）</label>
          <input v-model="dsForm.schemaName" class="input" placeholder="dbo" :disabled="dsForm.dbType !== 'SQLSERVER'" />
        </div>
        <div class="field">
          <label>导出行数阈值</label>
          <input v-model.number="dsForm.exportRowThreshold" class="input" type="number" />
        </div>
        <div class="field">
          <label>状态</label>
          <select v-model="dsForm.status" class="input">
            <option value="ENABLED">启用</option>
            <option value="DISABLED">停用（该库授权即时失效）</option>
          </select>
        </div>
        <div class="field">
          <label>只读凭证来源 IP 白名单</label>
          <input v-model="dsForm.roIpWhitelist" class="input" placeholder="192.168.0.0/16" />
        </div>
        <div class="field">
          <label>语句放行名单</label>
          <select v-model="dsForm.isStmtWhitelistEnabled" class="input">
            <option :value="true">启用（命中名单可免审）</option>
            <option :value="false">关闭（全部每次都审批）</option>
          </select>
        </div>
        <div class="field" style="grid-column: 1 / -1">
          <label>备注</label>
          <input v-model="dsForm.remark" class="input" placeholder="可选" />
        </div>
        <div v-if="dsFormId != null" class="field" style="grid-column: 1 / -1">
          <label>分级变更原因（L1 ↔ L3 跨级时必填）</label>
          <input v-model="dsForm.tierChangeReason" class="input" placeholder="跨核心生产与开发测试，属敏感操作" />
        </div>
      </div>

      <div class="card-title" style="margin-top: 14px">
        账号凭证
        <span class="sub">
          {{ dsFormId == null ? '新增必须配置 RO_READONLY' : '留空 = 不改现有口令' }}
        </span>
      </div>
      <div style="display: grid; grid-template-columns: 1fr 1fr 1fr 1fr; gap: 10px">
        <div class="field">
          <label>RO_READONLY 账号</label>
          <input v-model="dsForm.roUser" class="input" placeholder="只读账号名" autocomplete="off" />
        </div>
        <div class="field">
          <label>RO_READONLY 口令</label>
          <input v-model="dsForm.roPass" class="input" type="password" autocomplete="new-password" />
        </div>
        <div class="field">
          <label>RW_EXEC 账号</label>
          <input v-model="dsForm.rwUser" class="input" placeholder="执行账号名（可空）" autocomplete="off" />
        </div>
        <div class="field">
          <label>RW_EXEC 口令</label>
          <input v-model="dsForm.rwPass" class="input" type="password" autocomplete="new-password" />
        </div>
      </div>

      <div class="risk-line risk-MID" style="margin-top: 10px">
        <b style="flex: none">安全</b>
        <span>
          口令只在本请求中出现一次，服务端 AES-256-GCM 加密后落库，之后<b>任何人（含管理员）都无法读回</b>。
          忘记口令的唯一处理方式是「凭证 → 轮换」。
        </span>
      </div>

      <template #footer>
        <button class="btn" @click="dsFormShow = false">取消</button>
        <button class="btn btn-primary" :disabled="dsFormSaving" @click="saveDsForm">
          {{ dsFormSaving ? '保存中…' : '保存' }}
        </button>
      </template>
    </AppModal>

    <!-- 凭证轮换弹窗 -->
    <AppModal :show="rotateShow" :title="`凭证管理 · ${rotateDsName}`" @close="rotateShow = false">
      <div class="card-title">已配置账号<span class="sub">只显示账号类型与轮换时间，不含口令</span></div>
      <table class="table" style="margin-bottom: 12px">
        <thead>
          <tr><th>类型</th><th>账号名</th><th>状态</th><th>上次轮换</th></tr>
        </thead>
        <tbody>
          <tr v-for="c in credList" :key="c.credId">
            <td><span class="badge b-blue">{{ c.credType }}</span></td>
            <td class="num">{{ c.username }}</td>
            <td>
              <span class="badge" :class="c.status === 'ACTIVE' ? 'b-green' : 'b-gray'">{{ c.status }}</span>
            </td>
            <td class="num nowrap">{{ c.lastRotatedAt || '—' }}</td>
          </tr>
          <tr v-if="!credList.length && !credLoading">
            <td colspan="4" class="loading-cell">该数据源还没有任何凭证</td>
          </tr>
        </tbody>
      </table>

      <div class="field">
        <label>轮换类型</label>
        <select v-model="rotateType" class="input">
          <option value="RO_READONLY">RO_READONLY（工作台查询用）</option>
          <option value="RW_EXEC">RW_EXEC（工单执行用）</option>
          <option value="RW_ADMIN">RW_ADMIN（视图代理 / 收敛用）</option>
        </select>
      </div>
      <div class="field">
        <label>新口令 <span class="req">*</span></label>
        <input v-model="rotatePass" class="input" type="password" autocomplete="new-password" />
      </div>
      <div class="risk-line risk-HIGH">
        <b style="flex: none">注意</b>
        <span>轮换后<b>旧口令立即失效</b>。若目标库账号口令没同步改，下一次查询/执行会失败。</span>
      </div>

      <template #footer>
        <button class="btn" @click="rotateShow = false">关闭</button>
        <button class="btn btn-primary" :disabled="rotateSaving" @click="doRotate">
          {{ rotateSaving ? '轮换中…' : '执行轮换' }}
        </button>
      </template>
    </AppModal>
  </section>
</template>
