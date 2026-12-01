#!/usr/bin/env bash
# Deployment smoke test: health, auth boundary, authenticated read, and the page.
set -euo pipefail

BASE_URL="${BASE_URL:-http://127.0.0.1:8080}"
USER_NAME="${APP_OWNER_USERNAME:-owner}"
PASSWORD="${APP_OWNER_PASSWORD:-}"
insecure=()
if [[ "$BASE_URL" == https://* ]]; then
  insecure=(-k)
fi

if [ -z "$PASSWORD" ]; then
  echo "smoke: APP_OWNER_PASSWORD is required" >&2
  exit 1
fi

fail() {
  echo "smoke: $1" >&2
  exit 1
}

health="$(curl "${insecure[@]}" -fsS "$BASE_URL/health")" || fail "health check failed"
[ "$health" = "ok" ] || fail "health returned '$health'"

status="$(curl "${insecure[@]}" -s -o /dev/null -w '%{http_code}' "$BASE_URL/api/conversations")"
[ "$status" = "401" ] || fail "unauthenticated /api/conversations returned $status, expected 401"

jar="$(mktemp)"
trap 'rm -f "$jar"' EXIT
# 密码里不要带双引号；这是本地冒烟，不是通用 JSON 编码器。
login_body="$(printf '{"username":"%s","password":"%s"}' "$USER_NAME" "$PASSWORD")"
curl "${insecure[@]}" -fsS -c "$jar" -H 'Content-Type: application/json' -d "$login_body" \
  "$BASE_URL/api/login" >/dev/null || fail "login failed"

body="$(curl "${insecure[@]}" -fsS -b "$jar" "$BASE_URL/api/conversations")" \
  || fail "authenticated conversations request failed"
case "$body" in
  \[*) ;;
  *) fail "conversations did not return a JSON array" ;;
esac

page="$(curl "${insecure[@]}" -fsS "$BASE_URL/")" || fail "index request failed"
printf '%s' "$page" | grep -qi '<html' || fail "index did not return HTML"

echo "smoke: ok"
