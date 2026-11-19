<script setup lang="ts">
/**
 * MyGrantsView · 我的权限
 *
 * 数据来源：`GET /api/v1/me/grants`（只读本人，服务端不接受 userId 参数）。
 *
 * **展示的是授权行，不是合并结论**：一行 = 人 × 库 × 表。
 * `*` 表示整库授权；表级行优先于 `*` 行 —— 「我本来有整库、但某张表被单独收了」
 * 必须能一眼看出来，所以整库行与表级行分开呈现。
 *
 * **本页只读**：授权由管理员在「管理台 → 数据源授权」配置，用户不能自助申请或延期。
 * 管理员配好后刷新即可见（服务端按库实时算，不缓存）。
 */
import { computed, onMounted, ref } from 'vue'
import { meApi, groupGrants, type MyGrantGroup } from '@/api/me'
import { TIER_LABEL } from '@/api/ds'

const loading = ref(true)
const error = ref('')
const groups = ref<MyGrantGroup[]>([])

async function load() {
  loading.value = true
  error.value = ''
  try {
    groups.value = groupGrants(await meApi.myGrants())
  } catch (e: unknown) {
    error.value = e instanceof Error ? e.message : '加载失败'
  } finally {
    loading.value = false
  }
}
onMounted(load)

const stats = computed(() => {
  const effective = groups.value.filter((g) => g.effective)
  return {
    dsCount: effective.length,
    queryCount: effective.filter((g) => g.canQuery).length,
    submitCount: effective.filter((g) => g.canSubmit).length,
    tableRows: groups.value.reduce((s, g) => s + g.tableRows.length, 0),
  }
})

const DB_TYPE_LABEL: Record<string, string> = {
  MYSQL: 'MySQL',
  SQLSERVER: 'SQL Server',
}

function statusBadge(g: MyGrantGroup): { cls: string; text: string } {
  if (g.dsStatus === 'DISABLED') return { cls: 'b-red', text: '库已停用' }
  if (!g.canQuery && !g.canSubmit) return { cls: 'b-gray', text: '已收回' }
  return { cls: 'b-green', text: '生效中' }
}
</script>

<template>
  <section id="pg-mygrants" class="page on">
    <div class="page-head">
      <h2>我的权限</h2>
      <span class="desc">授权 = 人 · 数据源 · 表 · 可查询 / 可提单 —— 由管理员配置，本页只读</span>
      <div class="spacer"></div>
      <button class="btn" :disabled="loading" @click="load">刷新</button>
    </div>

    <div class="lv-legend">
      <span><b>可查询</b> = 能在工作台对它跑 SELECT</span>
      <span><b>可提单</b> = 能为它提交变更工单（能提单必然能查）</span>
      <span style="flex: 0 0 100%">
        授权按「人 × 库 × 表」逐行配置：<code>*</code> 表示整库，表级行优先于整库行。
        需要新权限请联系管理员在「管理台 → 数据源授权」配置，配好后刷新本页即可见。
      </span>
    </div>

    <div class="stat-row">
      <div class="stat-card c-green"><div class="v">{{ stats.dsCount }}</div><div class="k">生效数据源</div></div>
      <div class="stat-card c-blue"><div class="v">{{ stats.queryCount }}</div><div class="k">可查询</div></div>
      <div class="stat-card c-amber"><div class="v">{{ stats.submitCount }}</div><div class="k">可提单</div></div>
      <div class="stat-card c-purple"><div class="v">{{ stats.tableRows }}</div><div class="k">表级单独授权行</div></div>
    </div>

    <div v-if="error" class="list-card" style="padding: 16px; color: #c0392b">{{ error }}</div>

    <div class="list-card">
      <div class="list-scroll">
        <table class="table">
          <thead>
            <tr>
              <th>数据源</th>
              <th>编码</th>
              <th>类型</th>
              <th>分级</th>
              <th>可查询</th>
              <th>可提单</th>
              <th>整库授权</th>
              <th>表级授权</th>
              <th>授予时间</th>
              <th>状态</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="g in groups" :key="g.dsId">
              <td class="nowrap">{{ g.dsName ?? '—' }}</td>
              <td class="nowrap"><code>{{ g.dsCode ?? '—' }}</code></td>
              <td class="nowrap">{{ DB_TYPE_LABEL[g.dbType ?? ''] ?? g.dbType ?? '—' }}</td>
              <td><span class="badge b-gray">{{ TIER_LABEL[g.tier ?? ''] ?? g.tier ?? '—' }}</span></td>
              <td>
                <span class="badge" :class="g.canQuery ? 'b-green' : 'b-gray'">
                  {{ g.canQuery ? '可查' : '不可查' }}
                </span>
              </td>
              <td>
                <span class="badge" :class="g.canSubmit ? 'b-green' : 'b-gray'">
                  {{ g.canSubmit ? '可提单' : '不可提单' }}
                </span>
              </td>
              <td class="nowrap">
                <span v-if="g.wildcard" class="badge" :class="g.wildcard.effective ? 'b-blue' : 'b-gray'">
                  {{ g.wildcard.effective ? '整库' : '整库（已收回）' }}
                </span>
                <span v-else class="muted">—</span>
              </td>
              <td class="wrap">
                <template v-if="g.tableRows.length">
                  <span v-for="t in g.tableRows" :key="t.grantId" class="scope-cell" style="margin-right: 8px">
                    <code>{{ t.tableName }}</code>
                    <span class="badge" :class="t.canQuery || t.canSubmit ? 'b-green' : 'b-red'">
                      {{ t.canQuery ? '查' : '' }}{{ t.canSubmit ? '提' : '' }}{{ !t.canQuery && !t.canSubmit ? '收' : '' }}
                    </span>
                  </span>
                </template>
                <span v-else class="muted">—</span>
              </td>
              <td class="num nowrap">{{ g.wildcard?.grantedAt ?? g.tableRows[0]?.grantedAt ?? '—' }}</td>
              <td>
                <span class="badge" :class="statusBadge(g).cls">{{ statusBadge(g).text }}</span>
              </td>
            </tr>
            <tr v-if="!loading && !groups.length">
              <td colspan="10" class="loading-cell">暂无任何数据源授权 · 请联系管理员开通</td>
            </tr>
            <tr v-if="loading">
              <td colspan="10" class="loading-cell">加载中…</td>
            </tr>
          </tbody>
        </table>
      </div>
      <div class="pager">
        共 {{ groups.length }} 个数据源 · 服务端按库实时计算，管理员改完即刻生效
      </div>
    </div>
  </section>
</template>
