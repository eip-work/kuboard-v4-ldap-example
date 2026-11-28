#!/usr/bin/env bash
# L3 契约仿真测试：逐字节模拟 Kuboard 侧对 webhook 的真实调用。
#
# 仿真的权威实现是主仓库的
#   kuboard-server/src/main/java/cn/kuboard/webhook/KuboardUserDetailsWebhook.java
#   kuboard-common/src/main/java/cn/kuboard/utils/KbHmacSigner.java
#
#   BASE_URL=http://localhost:18080 bash scripts/kuboard-contract.sh          # 无 secret（样本 A）
#   BASE_URL=http://localhost:18081 SHARED_SECRET=s3cr3t bash scripts/kuboard-contract.sh   # 带 secret（样本 B）
#
# 可选（断言 f 需要，用来临时注入 uid=user010 验证"精确项排第一"）：
#   LDAP_CONTAINER=<openldap 容器名/ID>   LDAP_ADMIN_DN=cn=admin,dc=kuboard,dc=cn
#   LDAP_ADMIN_PASSWORD=Kuboard123        LDAP_BASE_DN=dc=kuboard,dc=cn
# 未设置 LDAP_CONTAINER 时断言 f 记为 [SKIP]（CI 里可用 `docker compose ps -q openldap` 传入）。
#
# 退出码：0 = 全部通过，1 = 有断言失败。依赖：bash + python3 + curl（不引入其它依赖）。
set -uo pipefail

ORIGIN="${BASE_URL:-http://localhost:18080}"
ORIGIN="${ORIGIN%/}"
BASE="$ORIGIN/api/kuboard/example/ldap-users"
SHARED_SECRET="${SHARED_SECRET:-}"
WAIT_SECONDS="${WAIT_SECONDS:-120}"

LDAP_CONTAINER="${LDAP_CONTAINER:-}"
LDAP_ADMIN_DN="${LDAP_ADMIN_DN:-cn=admin,dc=kuboard,dc=cn}"
LDAP_ADMIN_PASSWORD="${LDAP_ADMIN_PASSWORD:-Kuboard123}"
LDAP_BASE_DN="${LDAP_BASE_DN:-dc=kuboard,dc=cn}"
EXTRA_USER_DN="uid=user010,ou=users,$LDAP_BASE_DN"

FAIL=0
SKIPPED=0
CODES_FILE="$(mktemp)"; TMPDIR_RUN="$(mktemp -d)"
BODYF="$TMPDIR_RUN/body"; HDRF="$TMPDIR_RUN/hdr"

cleanup() {
  # 断言 f 中途失败/中断时也要把临时用户删掉，避免污染后续断言（如 total）
  if [[ -n "$LDAP_CONTAINER" ]] && command -v docker >/dev/null 2>&1; then
    docker exec -i "$LDAP_CONTAINER" ldapdelete -x -H ldap://127.0.0.1:389 \
      -D "$LDAP_ADMIN_DN" -w "$LDAP_ADMIN_PASSWORD" "$EXTRA_USER_DN" >/dev/null 2>&1 || true
  fi
  rm -rf "$TMPDIR_RUN" "$CODES_FILE"
}
trap cleanup EXIT

pass() { echo "  [PASS] $1"; }
fail() { echo "  [FAIL] $1  (got: $2)"; FAIL=1; }
skip() { echo "  [SKIP] $1  ($2)"; SKIPPED=$((SKIPPED + 1)); }
section() { echo; echo "== $1 =="; }

# ---------------------------------------------------------------- 基础工具

# 对原始字节做 HMAC-SHA256，输出 sha256=<小写 hex>（与 KbHmacSigner.signHex 一致）
sign_file() { # $1=file $2=secret(可选，默认 SHARED_SECRET)
  SECRET="${2:-$SHARED_SECRET}" python3 -c 'import hashlib,hmac,os,sys
print("sha256=" + hmac.new(os.environ["SECRET"].encode(), sys.stdin.buffer.read(), hashlib.sha256).hexdigest())' < "$1"
}

sign_str() { # $1=原始字符串（保留结尾换行）
  printf '%s' "$1" | SECRET="${2:-$SHARED_SECRET}" python3 -c 'import hashlib,hmac,os,sys
print("sha256=" + hmac.new(os.environ["SECRET"].encode(), sys.stdin.buffer.read(), hashlib.sha256).hexdigest())'
}

# HTTP 状态码；body 写 $BODYF，响应头写 $HDRF
http_post() { # $1=body 字符串 $2=签名（空=不带）
  local body=$1 sig=$2
  local args=(-sS --max-time 20 -o "$BODYF" -D "$HDRF" -w '%{http_code}'
              -X POST "$BASE" -H 'Content-Type: application/json' --data-binary "$body")
  [[ -n "$sig" ]] && args+=(-H "X-Kuboard-Webhook-Signature: $sig")
  curl "${args[@]}"
}

http_get() { # $1=path+query（如 "/user01" 或 "?username=user01"）
  curl -sS --max-time 20 -o "$BODYF" -D "$HDRF" -w '%{http_code}' "$BASE$1"
}

body_size() { wc -c < "$BODYF" | tr -d ' '; }

header_of() { # $1=响应头文件 $2=头名（大小写不敏感）
  python3 - "$1" "$2" <<'PY'
import sys
name = sys.argv[2].lower()
value = ""
with open(sys.argv[1], "r", errors="replace") as f:
    for line in f:
        if ":" in line:
            k, v = line.split(":", 1)
            if k.strip().lower() == name:
                value = v.strip()
print(value)
PY
}

json_expr() { # $1=JSON 文件 $2=对变量 d 的 python 表达式
  python3 - "$1" "$2" <<'PY'
import json, sys
with open(sys.argv[1], "rb") as f:
    d = json.load(f)
print(eval(sys.argv[2], {"d": d, "len": len, "any": any, "all": all, "set": set}))
PY
}

code_of() { json_expr "$BODYF" 'd.get("code") if isinstance(d, dict) else "INVALID"' 2>/dev/null || echo "INVALID"; }
record_code() { code_of >> "$CODES_FILE"; }

expect_code() { # $1=名称 $2=期望 code
  local got; got=$(code_of)
  record_code
  if [[ "$got" == "$2" ]]; then pass "$1 (code=$got)"; else fail "$1 expected code=$2" "$(head -c 400 "$BODYF")"; fi
}

expect_status() { # $1=名称 $2=期望 HTTP $3=实际
  if [[ "$3" == "$2" ]]; then pass "$1 (HTTP $3)"; else fail "$1 expected HTTP $2" "$3 (body: $(head -c 200 "$BODYF"))"; fi
}

# 模拟 Kuboard 的 new ObjectMapper() 默认配置：未知字段 FAIL、null 可解析但 NON_NULL 契约要求不出现；
# 顶层 / 分页 / 用户三层各自的已知字段白名单（出现其它键 Kuboard 会直接 502）。
strict_parse() { # $1=JSON 文件；stdout 无输出 = 通过，否则打印违规项
  python3 - "$1" <<'PY'
import json, sys

TOP = {"code", "message", "details", "data"}
PAGE = {"list", "pageNum", "pageSize", "total"}
USER = {"username", "fullName", "email", "groups", "createTime"}
errors = []

with open(sys.argv[1], "rb") as f:
    raw = f.read()
try:
    d = json.loads(raw)
except Exception as e:
    print(f"invalid JSON: {e}")
    raise SystemExit(0)

if not isinstance(d, dict):
    errors.append("top-level is not an object")
else:
    for k in d:
        if k not in TOP:
            errors.append(f"unknown top-level field '{k}' (Kuboard: FAIL_ON_UNKNOWN_PROPERTIES -> 502)")
    if type(d.get("code")) is not int:
        errors.append("code is not an int")

def walk(o, path):
    if isinstance(o, dict):
        for k, v in o.items():
            if v is None:
                errors.append(f"null value at {path}.{k} (NON_NULL violated)")
            walk(v, f"{path}.{k}")
    elif isinstance(o, list):
        for i, v in enumerate(o):
            walk(v, f"{path}[{i}]")

if isinstance(d, dict):
    data = d.get("data")
    if isinstance(data, dict):
        if "list" in data:  # 分页形态
            for k in data:
                if k not in PAGE:
                    errors.append(f"unknown page field '{k}'")
            if not isinstance(data.get("list"), list):
                errors.append("data.list is not an array")
            else:
                for i, u in enumerate(data["list"]):
                    if isinstance(u, dict):
                        for k in u:
                            if k not in USER:
                                errors.append(f"unknown user field '{k}' at data.list[{i}]")
                    else:
                        errors.append(f"data.list[{i}] is not an object")
        else:  # 单个用户形态
            for k in data:
                if k not in USER:
                    errors.append(f"unknown user field '{k}' at data")
    walk(d, "$")

print("\n".join(errors))
PY
}

check_strict() { # $1=名称 $2=JSON 文件
  local errs; errs=$(strict_parse "$2")
  if [[ -z "$errs" ]]; then pass "$1"; else fail "$1 (strict ObjectMapper simulation)" "$(printf '%s' "$errs" | head -3 | tr '\n' ';')"; fi
}

# ---------------------------------------------------------------- 就绪检查

section "就绪检查"
READY=0
DEADLINE=$((SECONDS + WAIT_SECONDS))
while [[ $SECONDS -lt $DEADLINE ]]; do
  if curl -sf --max-time 3 "$ORIGIN/actuator/health" >/dev/null 2>&1; then READY=1; break; fi
  sleep 2
done
if [[ $READY -ne 1 ]]; then
  echo "  [FAIL] service did not become ready within ${WAIT_SECONDS}s ($ORIGIN/actuator/health)"
  echo
  echo "CONTRACT TEST FAILED"
  exit 1
fi
pass "service ready at $ORIGIN"
if [[ -n "$SHARED_SECRET" ]]; then pass "mode: secret configured (HMAC enforced)"
else pass "mode: no secret (HMAC disabled, backwards compatible)"; fi

# ---------------------------------------------------------------- a) 正确签名 → 200 / code 0 / 响应签名
section "a) POST 原始字节 + 正确签名（Kuboard authenticate 形态）"
KUBOARD_BODY='{"username":"user01","password":"password1"}'
printf '%s' "$KUBOARD_BODY" > "$TMPDIR_RUN/kuboard-body.json"
REQ_SIG=$(sign_file "$TMPDIR_RUN/kuboard-body.json")

if [[ -n "$SHARED_SECRET" ]]; then
  st=$(http_post "$KUBOARD_BODY" "$REQ_SIG")
  expect_status "POST signed -> 200" 200 "$st"
  expect_code "POST signed -> code 0" 0
  cp "$BODYF" "$TMPDIR_RUN/a-body.json"

  resp_sig=$(header_of "$HDRF" 'X-Kuboard-Webhook-Response-Signature')
  if [[ -n "$resp_sig" ]]; then pass "response carries X-Kuboard-Webhook-Response-Signature"; else fail "response signature header missing" "none"; fi
  expected_resp_sig=$(sign_file "$TMPDIR_RUN/a-body.json")
  if [[ "$resp_sig" == "$expected_resp_sig" ]]; then pass "response signature == HMAC(response raw bytes) (Kuboard constant-time verify would pass)"
  else fail "response signature mismatch" "got=$resp_sig expected=$expected_resp_sig"; fi
else
  skip "POST signed -> 200 / response signature" "sample A has no secret"
fi

# ---------------------------------------------------------------- b) 验签失败一律 401 且响应体为空
section "b) 验签失败 → 401 + 空 body（Kuboard 转 502 WebhookError）"
if [[ -n "$SHARED_SECRET" ]]; then
  st=$(http_post "$KUBOARD_BODY" "")
  expect_status "missing signature header -> 401" 401 "$st"
  sz=$(body_size); if [[ "$sz" == "0" ]]; then pass "missing signature -> empty body"; else fail "missing signature body must be empty" "$sz bytes"; fi

  st=$(http_post "$KUBOARD_BODY" "sha256=deadbeef")
  expect_status "wrong signature -> 401" 401 "$st"

  # 签名对 user01、body 是 user02：验签必须在反序列化之前拦住
  TAMPERED='{"username":"user02","password":"password2"}'
  st=$(http_post "$TAMPERED" "$REQ_SIG")
  expect_status "tampered body (signature for user01, body user02) -> 401" 401 "$st"

  OTHER_SIG=$(sign_file "$TMPDIR_RUN/kuboard-body.json" "other-secret")
  st=$(http_post "$KUBOARD_BODY" "$OTHER_SIG")
  expect_status "signature made with a different secret -> 401" 401 "$st"
else
  skip "missing/wrong/tampered/other-secret -> 401" "sample A has no secret"
fi

# ---------------------------------------------------------------- c) 大写 hex 的兼容性提示
section "c) 大写 hex 签名（兼容性提示）"
if [[ -n "$SHARED_SECRET" ]]; then
  UPPER_SIG=$(printf '%s' "$REQ_SIG" | tr 'a-f' 'A-F')
  st=$(http_post "$KUBOARD_BODY" "$UPPER_SIG")
  if [[ "$st" == "401" ]]; then
    pass "uppercase hex rejected (HTTP 401) — Kuboard always sends lowercase hex, so this is a compatibility note, not a defect"
  else
    pass "uppercase hex accepted (HTTP $st) — more lenient than expected; Kuboard only emits lowercase hex"
  fi
else
  skip "uppercase hex signature" "sample A has no secret"
fi

# ---------------------------------------------------------------- d) 签名对象是原始字节（含尾部换行）
section "d) 签名对象 = 发出去的原始 body 字节"
if [[ -n "$SHARED_SECRET" ]]; then
  # 用文件 + --data-binary 精确发字节：Kuboard 的 ObjectMapper 就产出这一串（无空格/无换行）
  st=$(curl -sS --max-time 20 -o "$BODYF" -D "$HDRF" -w '%{http_code}' -X POST "$BASE" \
        -H 'Content-Type: application/json' \
        -H "X-Kuboard-Webhook-Signature: $REQ_SIG" \
        --data-binary @"$TMPDIR_RUN/kuboard-body.json")
  expect_status "POST exact Kuboard bytes ({\"username\":\"user01\",\"password\":\"password1\"}) -> 200" 200 "$st"
  expect_code "exact bytes -> code 0" 0

  # 同一签名 + body 尾部多一个 \n → 401：证明签的是原始字节，不是反序列化后的对象
  st=$(http_post "$KUBOARD_BODY
" "$REQ_SIG")
  expect_status "body with trailing \\n, same signature -> 401" 401 "$st"
else
  skip "exact bytes / trailing newline" "sample A has no secret"
fi

# ---------------------------------------------------------------- e) findByUsername 形态：GET ?username=
section "e) GET ?username=user01（Kuboard findByUsername 形态）"
st=$(http_get "?username=user01")
expect_status "GET ?username=user01 -> 200" 200 "$st"
expect_code "GET ?username=user01 -> code 0" 0
cp "$BODYF" "$TMPDIR_RUN/e-body.json"

u=$(json_expr "$BODYF" 'd["data"]["list"][0]["username"]' 2>/dev/null || echo MISSING)
if [[ "$u" == "user01" ]]; then pass "data.list[0].username == user01 (Kuboard takes list[0])"; else fail "data.list[0].username" "$u"; fi

g=$(json_expr "$BODYF" '"test-group" in (d["data"]["list"][0].get("groups") or [])' 2>/dev/null || echo False)
if [[ "$g" == "True" ]]; then pass "groups contains test-group (real LDAP group, reverse search)"; else fail "groups should contain test-group" "$(json_expr "$BODYF" 'd["data"]["list"][0].get("groups")' 2>/dev/null)"; fi

ct=$(json_expr "$BODYF" 'd["data"]["list"][0].get("createTime")' 2>/dev/null || echo MISSING)
if printf '%s' "$ct" | grep -qE '^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\.[0-9]{3}[+-][0-9]{2}:[0-9]{2}$'; then
  pass "createTime is ISO-8601 with millis + offset ($ct)"
else fail "createTime format (expected yyyy-MM-ddTHH:mm:ss.SSS+08:00)" "$ct"; fi

rsig=$(header_of "$HDRF" 'X-Kuboard-Webhook-Response-Signature')
if [[ -z "$rsig" ]]; then pass "GET is not response-signed (Kuboard does not verify GET)"; else fail "GET must not carry response signature" "$rsig"; fi

# ---------------------------------------------------------------- f) 精确匹配排第一（user01 vs user010）
section "f) user01 与 user010 并存时精确项排第一"
can_ldap=0
if [[ -n "$LDAP_CONTAINER" ]] && command -v docker >/dev/null 2>&1; then can_ldap=1; fi

if [[ $can_ldap -eq 1 ]]; then
  added=$(docker exec -i "$LDAP_CONTAINER" ldapadd -x -H ldap://127.0.0.1:389 \
            -D "$LDAP_ADMIN_DN" -w "$LDAP_ADMIN_PASSWORD" 2>&1 <<LDIF
dn: $EXTRA_USER_DN
objectClass: inetOrgPerson
uid: user010
cn: User Zero Ten
sn: Ten
mail: user010@example.com
userPassword: password10
LDIF
)
  if printf '%s' "$added" | grep -qiE 'adding new entry|^$'; then pass "temporarily added uid=user010"; else fail "ldapadd uid=user010" "$added"; fi

  st=$(http_get "?username=user01")
  expect_status "GET ?username=user01 while user010 exists -> 200" 200 "$st"
  first=$(json_expr "$BODYF" 'd["data"]["list"][0]["username"]' 2>/dev/null || echo MISSING)
  cnt=$(json_expr "$BODYF" 'len(d["data"]["list"])' 2>/dev/null || echo 0)
  if [[ "$first" == "user01" && "$cnt" -ge 2 ]]; then pass "exact match is ranked first (list[0]=user01, n=$cnt)"
  else fail "exact match must be list[0] (user01) with user010 present" "list[0]=$first n=$cnt"; fi

  deleted=$(docker exec -i "$LDAP_CONTAINER" ldapdelete -x -H ldap://127.0.0.1:389 \
              -D "$LDAP_ADMIN_DN" -w "$LDAP_ADMIN_PASSWORD" "$EXTRA_USER_DN" 2>&1)
  if [[ -z "$deleted" ]]; then pass "temporary uid=user010 removed (directory restored)"; else fail "ldapdelete uid=user010" "$deleted"; fi
else
  skip "exact match ranked first (user01 vs user010)" "LDAP_CONTAINER not set"
fi

# ---------------------------------------------------------------- g) list 形态：username 为空串也带上
section "g) GET ?pageNum=1&pageSize=2&username=（Kuboard list 形态，username 空串也带）"
st=$(http_get "?pageNum=1&pageSize=2&username=")
expect_status "GET list -> 200" 200 "$st"
expect_code "GET list -> code 0" 0
cp "$BODYF" "$TMPDIR_RUN/g-body.json"

st=$(http_get "?pageNum=1&pageSize=200&username=")
real_total=$(json_expr "$BODYF" 'd["data"]["total"]' 2>/dev/null || echo -1)
real_len=$(json_expr "$BODYF" 'len(d["data"]["list"])' 2>/dev/null || echo -1)

total=$(json_expr "$TMPDIR_RUN/g-body.json" 'd["data"]["total"]' 2>/dev/null || echo -2)
psize=$(json_expr "$TMPDIR_RUN/g-body.json" 'd["data"]["pageSize"]' 2>/dev/null || echo -2)
plen=$(json_expr "$TMPDIR_RUN/g-body.json" 'len(d["data"]["list"])' 2>/dev/null || echo -2)
pnum=$(json_expr "$TMPDIR_RUN/g-body.json" 'd["data"]["pageNum"]' 2>/dev/null || echo -2)

if [[ "$total" == "$real_total" && "$total" -ge 2 ]]; then pass "total is the real row count ($total)"; else fail "total should equal real count $real_total" "$total"; fi
if [[ "$psize" == "2" ]]; then pass "pageSize honoured (2)"; else fail "pageSize should be 2" "$psize"; fi
expected_len=$(( real_total < 2 ? real_total : 2 ))
if [[ "$plen" == "$expected_len" ]]; then pass "list sliced to pageSize (n=$plen)"; else fail "list length should be $expected_len" "$plen"; fi
if [[ "$pnum" == "1" ]]; then pass "pageNum echoed (1)"; else fail "pageNum should be 1" "$pnum"; fi

# ---------------------------------------------------------------- h) username=nobody → code 0 + list []
section "h) GET ?username=nobody（Kuboard 据 list 为空判 404）"
st=$(http_get "?username=nobody")
expect_status "GET ?username=nobody -> 200" 200 "$st"
expect_code "GET ?username=nobody -> code 0 (not an error)" 0
empty=$(json_expr "$BODYF" 'd["data"]["list"] == []' 2>/dev/null || echo False)
if [[ "$empty" == "True" ]]; then pass "data.list == [] (Kuboard then raises NOT_FOUND)"; else fail "data.list must be empty" "$(head -c 200 "$BODYF")"; fi

# ---------------------------------------------------------------- i) 路径端点
section "i) 路径端点 GET /{username}"
st=$(http_get "/user01")
expect_status "GET /user01 -> 200" 200 "$st"
expect_code "GET /user01 -> code 0" 0
cp "$BODYF" "$TMPDIR_RUN/i-user01.json"

st=$(http_get "/nobody")
expect_status "GET /nobody -> 200" 200 "$st"
expect_code "GET /nobody -> code 2 (USER_NOT_FOUND)" 2

# ---------------------------------------------------------------- j) 认证失败语义 code=1
section "j) 错误码语义：认证失败 → code 1（Kuboard → BadCredentials）"
for probe in \
  '{"username":"user01","password":"wrong"}|wrong password' \
  '{"username":"nobody","password":"whatever"}|unknown user' \
  '{"username":"user01","password":""}|empty password' ; do
  body=${probe%%|*}; name=${probe##*|}
  if [[ -n "$SHARED_SECRET" ]]; then sig=$(sign_str "$body"); else sig=""; fi
  st=$(http_post "$body" "$sig")
  expect_status "$name -> 200" 200 "$st"
  expect_code "$name -> code 1" 1
done

# ---------------------------------------------------------------- k) GET 端点不签名
section "k) GET 两个端点：不带请求签名，也不回带响应签名"
st=$(http_get "/user01")
rsig=$(header_of "$HDRF" 'X-Kuboard-Webhook-Response-Signature')
if [[ "$st" == "200" && -z "$rsig" ]]; then pass "GET /user01 unsigned request accepted, no response signature"
else fail "GET /user01 unsigned behaviour" "HTTP $st sig=$rsig"; fi
st=$(http_get "?username=user02")
rsig=$(header_of "$HDRF" 'X-Kuboard-Webhook-Response-Signature')
if [[ "$st" == "200" && -z "$rsig" ]]; then pass "GET ?username=user02 unsigned request accepted, no response signature"
else fail "GET ?username=user02 unsigned behaviour" "HTTP $st sig=$rsig"; fi

# ---------------------------------------------------------------- l) Kuboard 默认 ObjectMapper 可解析
section "l) 响应体可被 new ObjectMapper() 默认配置解析（无未知字段 / 无 null 值）"
for pair in \
  "$TMPDIR_RUN/e-body.json|GET ?username=user01" \
  "$TMPDIR_RUN/g-body.json|GET list" \
  "$TMPDIR_RUN/i-user01.json|GET /user01" ; do
  f=${pair%%|*}; label=${pair##*|}
  [[ -f "$f" ]] || continue
  check_strict "$label strict-parse" "$f"
done
if [[ -n "$SHARED_SECRET" && -f "$TMPDIR_RUN/a-body.json" ]]; then check_strict "POST (authenticate) strict-parse" "$TMPDIR_RUN/a-body.json"; fi

if json_expr "$TMPDIR_RUN/e-body.json" 'type(d["data"]["list"][0].get("createTime")) is str' | grep -q True; then
  pass "createTime is serialized as a string (java.util.Date -> configured ISO-8601)"
else fail "createTime must be a JSON string" "$(json_expr "$TMPDIR_RUN/e-body.json" 'type(d["data"]["list"][0].get("createTime")).__name__')"; fi

if json_expr "$TMPDIR_RUN/e-body.json" 'type(d["code"]) is int' | grep -q True; then
  pass "code is a JSON number (int)"
else fail "code must be an int" "$(json_expr "$TMPDIR_RUN/e-body.json" 'type(d["code"]).__name__')"; fi

# 负向自检：证明上面的严格解析不是空转 —— 塞一个未知字段 / 一个 null 值，必须被抓到
printf '%s' '{"code":0,"message":"ok","data":{"username":"user01","bogus":1}}' > "$TMPDIR_RUN/neg-unknown.json"
if strict_parse "$TMPDIR_RUN/neg-unknown.json" | grep -q "unknown user field 'bogus'"; then
  pass "strict checker self-test: unknown field is detected (would be a 502 on Kuboard)"
else fail "strict checker is vacuous: unknown field not detected" "$(strict_parse "$TMPDIR_RUN/neg-unknown.json")"; fi

printf '%s' '{"code":0,"message":null,"data":null}' > "$TMPDIR_RUN/neg-null.json"
if strict_parse "$TMPDIR_RUN/neg-null.json" | grep -q "null value"; then
  pass "strict checker self-test: null value is detected (NON_NULL violated)"
else fail "strict checker is vacuous: null value not detected" "$(strict_parse "$TMPDIR_RUN/neg-null.json")"; fi

# ---------------------------------------------------------------- m) code 只取 0/1/2/3
section "m) code 取值域（Kuboard switch 的 default 会静默当成功）"
bad_codes=$(python3 - "$CODES_FILE" <<'PY'
import sys
seen = set()
with open(sys.argv[1]) as f:
    for line in f:
        line = line.strip()
        if line:
            seen.add(line)
print(",".join(sorted(c for c in seen if c not in {"0", "1", "2", "3"})))
PY
)
if [[ -z "$bad_codes" ]]; then pass "all observed codes are within {0,1,2,3} ($(sort -u "$CODES_FILE" | tr '\n' ' '))"
else fail "unexpected code value(s) — Kuboard would treat them as SUCCESS silently" "$bad_codes"; fi
echo "       note: Kuboard's switch has 'default: break' -> an out-of-range code is silently treated as success (upstream defect, out of scope here)."

# ---------------------------------------------------------------- n) 无 secret 样本（向后兼容）
section "n) 未配置 secret 的样本（向后兼容）"
if [[ -z "$SHARED_SECRET" ]]; then
  st=$(http_post "$KUBOARD_BODY" "")
  expect_status "POST without signature (no secret configured) -> 200" 200 "$st"
  expect_code "POST without signature -> code 0" 0
  rsig=$(header_of "$HDRF" 'X-Kuboard-Webhook-Response-Signature')
  if [[ -z "$rsig" ]]; then pass "no response signature header when secret is unset"; else fail "response signature must be absent without secret" "$rsig"; fi
else
  skip "unsigned POST accepted when no secret configured" "sample B has a secret, 401 is expected"
fi

# ---------------------------------------------------------------- 收尾
echo
if [[ $FAIL -ne 0 ]]; then
  echo "CONTRACT TEST FAILED"
  exit 1
fi
[[ $SKIPPED -gt 0 ]] && echo "($SKIPPED assertion group(s) skipped — see [SKIP] above)"
echo "CONTRACT TEST PASSED"
exit 0
