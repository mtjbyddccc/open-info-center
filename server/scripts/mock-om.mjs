/**
 * mock-om.mjs · 本地 OpenMetadata 假服务（口径台账 OM 推送自测用）
 *
 * 只实现 OmMetricPushService 会调用的三个端点：
 *   POST   /api/v1/metrics                      create_or_update（按 name upsert，返回 {id}）
 *   PATCH  /api/v1/metrics/{id}                 description 兜底写入（200）
 *   DELETE /api/v1/metrics/{id}?hardDelete=...  硬删（200）
 *
 * 控制端点（测试脚本用）：
 *   POST /__reset         清空已收实体与请求记录、failNext/delay 归零
 *   POST /__fail-next     {n:1} 让接下来 n 次 POST /metrics 返回 500（模拟推送失败）
 *   POST /__delay         {ms:500} 每个 OM 请求延迟返回（验证「上传中(2)」可见）
 *   GET  /__state         返回 {metrics, deleted, requests, failNext, delayMs}
 *
 * 用法：
 *   node scripts/mock-om.mjs            # 默认 127.0.0.1:19090
 *   MOCK_OM_PORT=19091 node scripts/mock-om.mjs
 */
import http from 'node:http'

const PORT = Number(process.env.MOCK_OM_PORT || 19090)
const HOST = '127.0.0.1'

let seq = 0
let failNext = 0
let delayMs = 0
/** id → { id, body } */
const metrics = new Map()
/** 已删除的实体（id + name 快照） */
const deleted = []
/** 收到的全部请求（断言 name/displayName/description 等） */
const requests = []

function reset() {
  seq = 0
  failNext = 0
  delayMs = 0
  metrics.clear()
  deleted.length = 0
  requests.length = 0
}

function send(res, code, obj) {
  const body = JSON.stringify(obj || {})
  res.writeHead(code, { 'Content-Type': 'application/json', 'Content-Length': Buffer.byteLength(body) })
  res.end(body)
}

const server = http.createServer(async (req, res) => {
  const chunks = []
  for await (const chunk of req) chunks.push(chunk)
  const raw = Buffer.concat(chunks).toString('utf8')
  let body = null
  try {
    body = raw ? JSON.parse(raw) : null
  } catch {
    body = null
  }
  const url = new URL(req.url, `http://${HOST}:${PORT}`)

  // ---- 控制端点（不记入 requests）----
  if (url.pathname === '/__reset' && req.method === 'POST') {
    reset()
    return send(res, 200, { ok: true })
  }
  if (url.pathname === '/__fail-next' && req.method === 'POST') {
    failNext = Number(body?.n ?? 1)
    return send(res, 200, { ok: true, failNext })
  }
  if (url.pathname === '/__delay' && req.method === 'POST') {
    delayMs = Number(body?.ms ?? 0)
    return send(res, 200, { ok: true, delayMs })
  }
  if (url.pathname === '/__state' && req.method === 'GET') {
    return send(res, 200, {
      metrics: [...metrics.values()],
      deleted,
      requests,
      failNext,
      delayMs,
    })
  }

  // ---- 业务端点 ----
  requests.push({ method: req.method, url: req.url, body })
  if (delayMs > 0) await new Promise((r) => setTimeout(r, delayMs))

  if (req.method === 'POST' && url.pathname === '/api/v1/metrics') {
    if (failNext > 0) {
      failNext -= 1
      return send(res, 500, { code: 500, message: 'mock OM: forced failure' })
    }
    const name = body?.name
    if (!name) return send(res, 400, { code: 400, message: 'name is required' })
    const existing = [...metrics.values()].find((m) => m.body?.name === name)
    const id = existing?.id || `00000000-0000-0000-0000-${String(++seq).padStart(12, '0')}`
    metrics.set(id, { id, body })
    return send(res, 200, { id, name, fullyQualifiedName: name })
  }

  const metricMatch = url.pathname.match(/^\/api\/v1\/metrics\/([^/]+)$/)
  if (metricMatch && req.method === 'PATCH') {
    return send(res, 200, { ok: true })
  }
  if (metricMatch && req.method === 'DELETE') {
    const id = decodeURIComponent(metricMatch[1])
    const row = metrics.get(id)
    deleted.push({ id, name: row?.body?.name ?? null })
    metrics.delete(id)
    return send(res, 200, { ok: true })
  }

  return send(res, 404, { code: 404, message: `mock OM: no route ${req.method} ${url.pathname}` })
})

server.listen(PORT, HOST, () => {
  console.log(`mock OpenMetadata listening on http://${HOST}:${PORT}`)
})
