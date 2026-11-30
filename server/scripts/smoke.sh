#!/usr/bin/env bash
# =====================================================================
# 端到端冒烟（对**已启动**的服务执行）
#
#   ./scripts/dev.sh start      # 先启动
#   ./scripts/smoke.sh          # 再冒烟
#
# 覆盖：ping / 缺令牌 / 模拟登录 / 档案 / 数据源清单（无凭证） /
#       伪造令牌 / 版本过低 / 静默续期 / 令牌类型混淆 / 登出
# =====================================================================
set -uo pipefail

BASE="${INFOCENTER_BASE_URL:-http://127.0.0.1:8080}"
PASS=0
FAIL=0

green() { printf '\033[32m  ✓\033[0m %s\n' "$*"; }
red()   { printf '\033[31m  ✗\033[0m %s\n' "$*"; FAIL=$((FAIL+1)); }

# assert <描述> <期望片段> <实际响应>
assert() {
  local desc="$1" expect="$2" actual="$3"
  if [[ "$actual" == *"$expect"* ]]; then
    green "$desc"
    PASS=$((PASS+1))
  else
    red "$desc —— 期望含 [$expect]，实际：${actual:0:200}"
  fi
}

json_field() {  # 从 JSON 文本里取顶层字符串字段
  echo "$1" | grep -o "\"$2\":\"[^\"]*\"" | head -1 | sed "s/\"$2\":\"//; s/\"$//"
}

echo "== 1. ping（免鉴权）=="
R=$(curl -s "$BASE/api/v1/ping")
assert "ping 返回 code=0"        '"code":0'        "$R"
assert "ping 返回服务端时间"      'serverTime'      "$R"

echo "== 2. 无令牌访问受保护接口 → 401 =="
R=$(curl -s -o /dev/null -w '%{http_code}' "$BASE/api/v1/me")
assert "HTTP 状态为 401" "401" "$R"
R=$(curl -s "$BASE/api/v1/me")
assert "业务码为 40101" '"code":40101' "$R"

echo "== 3. 模拟登录 → 拿到令牌 =="
R=$(curl -s -X POST "$BASE/api/v1/auth/dev-login" \
      -H "Content-Type: application/json" \
      -d '{"userId":"demo_zhangsan","clientVersion":"1.0.0"}')
TOKEN=$(json_field "$R" accessToken)
if [[ -n "$TOKEN" ]]; then green "签发访问令牌"; PASS=$((PASS+1));
else red "未签发访问令牌 —— $R"; fi
REFRESH=$(json_field "$R" refreshToken)
[[ -n "$REFRESH" ]] && { green "签发刷新令牌"; PASS=$((PASS+1)); } || { red "未签发刷新令牌"; }
assert "档案含权限点 wb" '"wb"' "$R"

echo "== 4. /me 取当前用户档案 =="
R=$(curl -s "$BASE/api/v1/me" -H "Authorization: Bearer $TOKEN")
assert "返回 key= demo_zhangsan" '"key":"demo_zhangsan"' "$R"
assert "角色为 USER"             '"role":"USER"'      "$R"

echo "== 5. 数据源清单（第一道授权闸门，且不含凭证）=="
R=$(curl -s "$BASE/api/v1/datasources" -H "Authorization: Bearer $TOKEN")
assert "返回 code=0" '"code":0' "$R"
if echo "$R" | grep -qiE '"(secret|password|cipher|iv)"'; then
  red "响应中出现了凭证字段 —— 模型 B 被破坏：$R"
else
  green "响应中无任何凭证字段"; PASS=$((PASS+1))
fi

echo "== 6. 伪造令牌 → 40102 =="
R=$(curl -s "$BASE/api/v1/me" -H "Authorization: Bearer not.a.real.token")
assert "业务码为 40102" '"code":40102' "$R"

echo "== 7. 客户端版本过低 → 40304 =="
R=$(curl -s -X POST "$BASE/api/v1/auth/dev-login" \
      -H "Content-Type: application/json" \
      -d '{"userId":"demo_zhangsan","clientVersion":"0.9.0"}')
assert "业务码为 40304" '"code":40304' "$R"

echo "== 8. 静默续期 =="
R=$(curl -s -X POST "$BASE/api/v1/auth/refresh" \
      -H "Content-Type: application/json" \
      -d "{\"refreshToken\":\"$REFRESH\",\"clientVersion\":\"1.0.0\"}")
NEW_TOKEN=$(json_field "$R" accessToken)
if [[ -n "$NEW_TOKEN" ]]; then green "换发新令牌"; PASS=$((PASS+1));
else red "续期失败 —— $R"; fi

echo "== 9. 拿访问令牌当刷新令牌 → 40104 =="
R=$(curl -s -X POST "$BASE/api/v1/auth/refresh" \
      -H "Content-Type: application/json" \
      -d "{\"refreshToken\":\"$TOKEN\",\"clientVersion\":\"1.0.0\"}")
assert "业务码为 40104" '"code":40104' "$R"

echo "== 10. 登出 =="
R=$(curl -s -X POST "$BASE/api/v1/auth/logout" -H "Authorization: Bearer $TOKEN")
assert "登出返回 code=0" '"code":0' "$R"

echo
echo "-------------------------------------"
printf '通过 %s 项，失败 %s 项\n' "$PASS" "$FAIL"
[[ "$FAIL" -eq 0 ]] || exit 1
