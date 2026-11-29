#!/usr/bin/env bash
# Assert that a **published** multi-platform image really contains the expected platforms.
#
#   ./scripts/assert-multiarch.sh eipwork/kuboard-v4-ldap-example:v4.3.6.0 linux/amd64,linux/arm64
#   EXPECTED_PLATFORMS=linux/amd64,linux/arm64 ./scripts/assert-multiarch.sh <image>
#
# Why: `docker/build-push-action` without an explicit `platforms:` input silently builds
# **only the runner's architecture** (linux/amd64 on GitHub-hosted runners) and pushes a
# single-platform OCI *index*. Nothing fails — `docker pull` on amd64 works, the smoke gate
# passes — and the loss is only visible to users on arm64 (and to anyone looking at the tag
# on Docker Hub). v4.3.6.0 shipped exactly like that, while every earlier release
# (built with `build.sh --push`, which defaults to `linux/amd64,linux/arm64`) was dual-plane.
#
# The script talks to the registry API through the same proxy as `docker pull`
# (HTTPS_PROXY / NO_PROXY honoured), because `docker buildx imagetools inspect --raw`
# is not available on every runner and needs a buildx driver.
set -uo pipefail

IMG="${1:-}"
EXPECTED="${2:-${EXPECTED_PLATFORMS:-}}"

if [[ -z "$IMG" || -z "$EXPECTED" ]]; then
  echo "usage: $0 <image> <expected-platforms,comma-separated>   (e.g. linux/amd64,linux/arm64)" >&2
  exit 2
fi

python3 - "$IMG" "$EXPECTED" <<'PY'
import json, os, sys, urllib.request

image, expected_raw = sys.argv[1], sys.argv[2]
expected = {p.strip() for p in expected_raw.split(",") if p.strip()}

# 解析 "<registry>/<repo>:<tag>"（registry 缺省 docker.io，image 名里没有 "." / ":" 时按 Docker 官方规则补 library/）
ref = image
registry, tag = "docker.io", "latest"
if "@" in ref:
    name, tag = ref.split("@", 1)
else:
    head, sep, last = ref.rpartition(":")
    if sep and "/" not in last:
        name, tag = head, last
    else:
        name = ref
first, _, rest = name.partition("/")
if "." in first or ":" in first or first == "localhost":
    registry, repo = first, rest
else:
    repo = name if "/" in name else f"library/{name}"

proxy = (os.environ.get("HTTPS_PROXY") or os.environ.get("https_proxy") or "").strip()
if proxy:
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({"https": proxy, "http": proxy}))
else:
    # 空串不能传给 ProxyHandler：它会被当成「proxy 主机为空」，报 URLError: no host given
    # （GitHub runner 上 HTTPS_PROXY 就是未设置的）。
    opener = urllib.request.build_opener()

ACCEPT = ", ".join([
    "application/vnd.oci.image.index.v1+json",
    "application/vnd.docker.distribution.manifest.list.v2+json",
    "application/vnd.oci.image.manifest.v1+json",
    "application/vnd.docker.distribution.manifest.v2+json",
])

def open_url(url, headers):
    return opener.open(urllib.request.Request(url, headers=headers), timeout=60)

if registry == "docker.io":
    api = "https://registry-1.docker.io/v2"
    auth = "https://auth.docker.io/token?service=registry.docker.io&scope=repository:%s:pull" % repo
    with open_url(auth, {}) as r:
        token = json.load(r)["token"]
else:
    api = f"https://{registry}/v2"
    token = os.environ.get("REGISTRY_TOKEN", "")

headers = {"Accept": ACCEPT}
if token:
    headers["Authorization"] = "Bearer %s" % token

try:
    with open_url(f"{api}/{repo}/manifests/{tag}", headers) as r:
        body = json.load(r)
        media = body.get("mediaType") or r.headers.get("Content-Type", "")
except Exception as e:  # noqa: BLE001 - 网络/404 都要给出可读失败
    print(f"FAIL: cannot read manifest {registry}/{repo}:{tag}: {e}", file=sys.stderr)
    sys.exit(1)

if "manifests" not in body:
    print(f"FAIL: {image} is a SINGLE-platform manifest, not a multi-arch index", file=sys.stderr)
    print("      hint: 发布时漏了 platforms: linux/amd64,linux/arm64（buildx 默认只构建 runner 自身的架构）", file=sys.stderr)
    sys.exit(1)

platforms = set()
for m in body.get("manifests", []):
    p = m.get("platform") or {}
    os_name, arch, variant = p.get("os"), p.get("architecture"), p.get("variant")
    if not os_name or not arch:
        continue
    if os_name == "unknown" or arch == "unknown":
        # buildx 生成的 attestation（provenance）清单，不是可运行平台
        continue
    platforms.add(f"{os_name}/{arch}" + (f"/{variant}" if variant else ""))

missing = sorted(p for p in expected if p not in platforms)
found = sorted(platforms)

if missing:
    print(f"FAIL: {image} is missing platform(s): {', '.join(missing)}", file=sys.stderr)
    print(f"      contains: {', '.join(found) or '<none>'}", file=sys.stderr)
    sys.exit(1)

print(f"OK: {image} contains {', '.join(expected)} (index platforms: {', '.join(found)})")
PY
