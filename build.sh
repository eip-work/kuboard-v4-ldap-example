#!/usr/bin/env bash
# Build (and optionally push) the example image.
#
#   ./build.sh                                  # build for the local platform, tag :0.0.1-SNAPSHOT + :v4
#   ./build.sh v4.3.4.0                         # build with a specific version tag
#   ./build.sh v4.3.4.0 --platform=linux/arm64  # build for one explicit platform
#   ./build.sh v4.3.4.0 --push                  # multi-arch build and push (needs docker buildx)
#   ./build.sh v4.3.4.0 --push --dry-run        # only print the command
#
# Why not always multi-arch: `docker buildx build --platform a,b --load` fails with
# "docker exporter does not support multi-platform output" (Docker 25+). Multi-platform
# builds can only be pushed (or exported to a registry), so plain `./build.sh` builds
# the local platform only.
#
# Environment:
#   IMAGE            image repository        (default eipwork/kuboard-v4-ldap-example)
#   PLATFORMS        push platforms          (default linux/amd64,linux/arm64)
#   BUILD_NETWORK    passed to docker build  (e.g. "host" when the default bridge has no DNS)
set -euo pipefail

IMAGE="${IMAGE:-eipwork/kuboard-v4-ldap-example}"
PLATFORMS="${PLATFORMS:-linux/amd64,linux/arm64}"
BUILD_NETWORK="${BUILD_NETWORK:-}"
VERSION=""
PUSH=0
DRY_RUN=0
EXPLICIT_PLATFORM=0

for arg in "$@"; do
  case "$arg" in
    --push) PUSH=1 ;;
    --dry-run) DRY_RUN=1 ;;
    --platform=*) PLATFORMS="${arg#--platform=}"; EXPLICIT_PLATFORM=1 ;;
    -h|--help)
      awk 'NR>1 && /^#/ {sub(/^# ?/, ""); print; next} NR>1 {exit}' "$0"
      exit 0
      ;;
    -*) echo "unknown argument: $arg" >&2; exit 2 ;;
    *)
      if [[ -n "$VERSION" ]]; then
        echo "unexpected argument: $arg" >&2
        exit 2
      fi
      VERSION="$arg"
      ;;
  esac
done
VERSION="${VERSION:-0.0.1-SNAPSHOT}"

local_platform() {
  case "$(uname -m)" in
    x86_64|amd64) echo "linux/amd64" ;;
    aarch64|arm64) echo "linux/arm64" ;;
    *) echo "linux/$(uname -m)" ;;
  esac
}

TAGS=(-t "$IMAGE:$VERSION" -t "$IMAGE:v4")
BUILD_ARGS=(--build-arg "KUBOARD_LDAP_EXAMPLE_VERSION=$VERSION")
[[ -n "$BUILD_NETWORK" ]] && BUILD_ARGS+=(--network "$BUILD_NETWORK")

if [[ "$PUSH" == "1" ]]; then
  CMD=(docker buildx build --platform "$PLATFORMS" "${BUILD_ARGS[@]}" "${TAGS[@]}" --push .)
else
  PLATFORM="$PLATFORMS"
  if [[ "$EXPLICIT_PLATFORM" == "0" ]]; then
    PLATFORM="$(local_platform)"
  elif [[ "$PLATFORMS" == *","* ]]; then
    echo "error: a local build supports a single platform; use --push for multi-platform" >&2
    exit 2
  fi
  CMD=(docker build --platform "$PLATFORM" "${BUILD_ARGS[@]}" "${TAGS[@]}" .)
fi

echo "+ ${CMD[*]}"
if [[ "$DRY_RUN" == "1" ]]; then
  exit 0
fi
if [[ "$PUSH" == "1" ]] && ! docker buildx version >/dev/null 2>&1; then
  echo "error: --push needs the docker buildx plugin (multi-platform images can only be pushed)" >&2
  exit 1
fi
"${CMD[@]}"
