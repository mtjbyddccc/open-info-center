/** 验证扫码接口下线 + 密码登录可用（临时脚本，用完即删） */
const BASE = 'http://127.0.0.1:8099/api/v1'
const H = { 'Content-Type': 'application/json', 'X-Client-Version': '1.0.0' }

const raw = async (path, opts = {}) => {
  const res = await fetch(`${BASE}${path}`, opts)
  return { status: res.status, text: await res.text() }
}

const main = async () => {
  console.log('=== 已下线接口 ===')
  for (const [label, p, opt] of [
    ['GET  /auth/wecom/callback', '/auth/wecom/callback?code=x&format=json', { method: 'GET' }],
    ['POST /auth/exchange', '/auth/exchange', { method: 'POST', headers: H, body: JSON.stringify({ ticket: 'x', clientVersion: '1.0.0' }) }],
    ['POST /auth/dev-login', '/auth/dev-login', { method: 'POST', headers: H, body: JSON.stringify({ userId: 'chenbaowei', clientVersion: '1.0.0' }) }],
  ]) {
    const r = await raw(p, opt)
    console.log(`  ${label.padEnd(28)} → HTTP ${r.status}  ${r.text.slice(0, 90)}`)
  }

  console.log('\n=== 保留接口 ===')
  const lr = await raw('/auth/login', {
    method: 'POST', headers: H,
    body: JSON.stringify({ username: 'chenbaowei', password: '123456', clientVersion: '1.0.0' }),
  })
  const login = JSON.parse(lr.text)
  console.log(`  POST /auth/login  → HTTP ${lr.status} code=${login.code} name=${login.data?.user?.name} role=${login.data?.user?.role} perms=${login.data?.user?.perms?.length}`)

  const me = await raw('/me', { headers: { Authorization: `Bearer ${login.data.accessToken}`, 'X-Client-Version': '1.0.0' } })
  console.log(`  GET  /me          → HTTP ${me.status} ${me.text.slice(0, 70)}`)

  const ping = await raw('/ping', {})
  console.log(`  GET  /ping        → HTTP ${ping.status} ${ping.text.slice(0, 70)}`)
}

main().catch((e) => console.error('异常', e))
