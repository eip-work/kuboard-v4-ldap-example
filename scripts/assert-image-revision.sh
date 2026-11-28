#!/usr/bin/env bash
# Assert that an image really was built from the expected commit.
#
#   ./scripts/assert-image-revision.sh ghcr.io/eip-work/kuboard-v4-ldap-example:v4.3.6.0 <sha>
#   GITHUB_SHA=<sha> ./scripts/assert-image-revision.sh <image>     # 期望值取自环境
#
# Why: the repository once shipped a `:v4` image that was a year old while the code was
# already fixed (the old build returned `NameNotFoundException` + LDAP error codes on
# `GET /{username}`). Running the gate against *that* image proves nothing. This check makes
# "the image under test is the code under test" a fact instead of an assumption.
set -uo pipefail

IMG="${1:-}"
EXPECTED="${2:-${GITHUB_SHA:-}}"

if [[ -z "$IMG" ]]; then
  echo "usage: $0 <image> [expected-revision]" >&2
  exit 2
fi
if [[ -z "$EXPECTED" ]]; then
  echo "FAIL: expected revision not given and GITHUB_SHA is empty" >&2
  exit 2
fi

ACTUAL="$(docker image inspect "$IMG" --format '{{ index .Config.Labels "org.opencontainers.image.revision" }}' 2>/dev/null || true)"

if [[ -z "$ACTUAL" || "$ACTUAL" == "<no value>" ]]; then
  echo "FAIL: $IMG has no org.opencontainers.image.revision label" >&2
  echo "      hint: 该镜像不是由 .github/workflows/ci.yml 的 publish job 构建的（历史手工推送的镜像没有这个 label）" >&2
  exit 1
fi

# 允许短 sha 与完整 sha 互相比对（CI 里通常是完整 sha，人工核对常写短 sha）
short() { printf '%s' "$1" | cut -c1-7; }

if [[ "$ACTUAL" == "$EXPECTED" || "$(short "$ACTUAL")" == "$(short "$EXPECTED")" ]]; then
  echo "OK: $IMG revision=$ACTUAL matches expected=$EXPECTED"
  exit 0
fi

echo "FAIL: $IMG was built from $ACTUAL but expected $EXPECTED" >&2
echo "      hint: 镜像与代码不是同一份 —— 这正是「发布物漂移」的典型症状，请不要用它跑门禁" >&2
exit 1
