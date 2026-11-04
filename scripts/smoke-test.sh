#!/usr/bin/env bash
# Protocol-level smoke test for the Kuboard external user repository webhook.
# It does not need Kuboard: it only checks this example's own behaviour, so it can
# run locally and in CI against any instance of the sample.
#
#   BASE_URL=http://localhost:18080 bash scripts/smoke-test.sh
#
# Exit code 0 and "SMOKE TEST PASSED" means every assertion held.
set -uo pipefail

ORIGIN="${BASE_URL:-http://localhost:18080}"
ORIGIN="${ORIGIN%/}"
BASE="$ORIGIN/api/kuboard/example/ldap-users"
WAIT_SECONDS="${WAIT_SECONDS:-120}"
FAIL=0

pass() { echo "  [PASS] $1"; }
fail() { echo "  [FAIL] $1  (got: $2)"; FAIL=1; }

echo "== 就绪检查 =="
# 关键：从 BASE_URL 推导 origin，CI / 自定义端口（override 文件）下也能等到服务就绪
READY=0
DEADLINE=$((SECONDS + WAIT_SECONDS))
while [[ $SECONDS -lt $DEADLINE ]]; do
  if curl -sf --max-time 3 "$ORIGIN/actuator/health" >/dev/null 2>&1; then
    READY=1
    break
  fi
  sleep 3
done
if [[ $READY -ne 1 ]]; then
  echo "  [FAIL] service did not become ready within ${WAIT_SECONDS}s ($ORIGIN/actuator/health)"
  echo "         hint: docker compose logs kuboard-ldap-example"
  echo
  echo "SMOKE TEST FAILED"
  exit 1
fi
pass "service ready at $ORIGIN"

code_of() {
  printf '%s' "$1" | python3 -c 'import sys,json
try:
    d=json.load(sys.stdin)
    print(d["code"] if isinstance(d,dict) and "code" in d else "INVALID")
except Exception:
    print("INVALID")'
}

check_code() { # $1=name $2=expected code, rest = curl args
  local name=$1 expected=$2; shift 2
  local body code
  body=$(curl -s --max-time 15 "$@")
  code=$(code_of "$body")
  if [[ "$code" == "$expected" ]]; then pass "$name (code=$code)"; else fail "$name expected code=$expected" "$body"; fi
}

json_field() { # $1=body $2=python expression over parsed `d`
  printf '%s' "$1" | python3 -c "import sys,json
d=json.load(sys.stdin)
print($2)"
}

echo "== 认证 =="
check_code "valid credentials"          0 -X POST "$BASE" -H 'Content-Type: application/json' -d '{"username":"user01","password":"password1"}'
check_code "wrong password -> code 1"   1 -X POST "$BASE" -H 'Content-Type: application/json' -d '{"username":"user01","password":"wrong"}'
check_code "unknown user -> code 1"     1 -X POST "$BASE" -H 'Content-Type: application/json' -d '{"username":"nobody","password":"x"}'
check_code "empty password -> code 1"   1 -X POST "$BASE" -H 'Content-Type: application/json' -d '{"username":"user01","password":""}'
check_code "missing password -> code 1" 1 -X POST "$BASE" -H 'Content-Type: application/json' -d '{"username":"user01"}'

echo "== 注入（必须被拒绝，且必须仍是 SPI 形状）=="
for u in 'user*' '*)(uid=*' 'us(e)r'; do
  body=$(curl -s --max-time 15 -X POST "$BASE" -H 'Content-Type: application/json' -d "{\"username\":\"$u\",\"password\":\"password1\"}")
  code=$(code_of "$body")
  if [[ "$code" == "INVALID" ]]; then fail "injection '$u' must return SPI shape" "$body"
  elif [[ "$code" == "0" ]]; then fail "injection '$u' must not authenticate" "$body"
  else pass "injection '$u' rejected (code=$code)"; fi
done

echo "== 单个用户 =="
check_code "GET /user01 -> code 0"      0 "$BASE/user01"
check_code "GET /nobody -> code 2"      2 "$BASE/nobody"

echo "== 列表 / 分页 =="
page1=$(curl -s --max-time 15 "$BASE?pageNum=1&pageSize=1")
page2=$(curl -s --max-time 15 "$BASE?pageNum=2&pageSize=1")
total=$(json_field "$page1" 'd["data"]["total"]')
size1=$(json_field "$page1" 'len(d["data"]["list"])')
first=$(json_field "$page1" 'd["data"]["list"][0]["username"]')
second=$(json_field "$page2" 'd["data"]["list"][0]["username"]')

[[ "$total" -ge 2 ]] && pass "total=$total" || fail "total should be >= 2" "$total"
[[ "$size1" -eq 1 ]] && pass "pageSize honoured" || fail "pageSize should slice to 1" "$size1"
[[ "$first" != "$second" ]] && pass "page 2 differs from page 1 ($first vs $second)" \
  || fail "pagination is not effective" "$first == $second"

echo "== 信息泄露 =="
for probe in '{"username":"user01","password":"wrong"}' '{"username":"nobody","password":"x"}'; do
  body=$(curl -s --max-time 15 -X POST "$BASE" -H 'Content-Type: application/json' -d "$probe")
  if printf '%s' "$body" | grep -qE 'error code|LDAP:|:389|Incorrect result|NameNotFound'; then
    fail "error body leaks internals" "$body"
  else pass "no internals in error body"; fi
done

echo
if [[ $FAIL -ne 0 ]]; then echo "SMOKE TEST FAILED"; exit 1; fi
echo "SMOKE TEST PASSED"