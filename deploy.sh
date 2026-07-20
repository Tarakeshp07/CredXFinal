#!/usr/bin/env bash
#
# Builds the DispatchHub images and pushes them to GHCR.
#
#   ./deploy.sh                     # build both, tag sha + latest, push
#   ./deploy.sh --tag 0.1.0         # also tag a semver release
#   ./deploy.sh --backend-only      # skip the frontend
#   ./deploy.sh --no-push           # build locally, push nothing
#   ./deploy.sh --multi-arch        # amd64 + arm64 (slow, see below)
#
# Auth: export a GitHub classic PAT with write:packages as GHCR_PAT.
#
#   export GHCR_PAT=ghp_xxx
#   ./deploy.sh
#
set -euo pipefail
IFS=$'\n\t'

REGISTRY="ghcr.io"
NAMESPACE="rajaguru2004"
BACKEND_IMAGE="${REGISTRY}/${NAMESPACE}/dispatchhub-backend"
FRONTEND_IMAGE="${REGISTRY}/${NAMESPACE}/dispatchhub-frontend"

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$REPO_ROOT"

BUILD_BACKEND=true
BUILD_FRONTEND=true
PUSH=true
MULTI_ARCH=false
EXTRA_TAG=""

RED=$'\033[0;31m'; GREEN=$'\033[0;32m'; YELLOW=$'\033[0;33m'; RESET=$'\033[0m'
info()  { printf '%s==>%s %s\n' "$GREEN" "$RESET" "$*"; }
warn()  { printf '%s!! %s %s\n' "$YELLOW" "$RESET" "$*" >&2; }
die()   { printf '%sERROR%s %s\n' "$RED" "$RESET" "$*" >&2; exit 1; }

usage() {
    sed -n '3,16p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
    exit 0
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --backend-only)  BUILD_FRONTEND=false; shift ;;
        --frontend-only) BUILD_BACKEND=false; shift ;;
        --no-push)       PUSH=false; shift ;;
        --multi-arch)    MULTI_ARCH=true; shift ;;
        --tag)           EXTRA_TAG="${2:?--tag needs a value}"; shift 2 ;;
        -h|--help)       usage ;;
        *)               die "Unknown option: $1 (try --help)" ;;
    esac
done

# buildx cannot --load a multi-platform build into the local daemon; without a
# push the result would have nowhere to go. Reject the combination here rather
# than failing deep inside buildx with an opaque message.
if [[ "$MULTI_ARCH" == true && "$PUSH" == false ]]; then
    die "--multi-arch requires pushing: a multi-platform build cannot be loaded into the local daemon."
fi

# ---- preflight ----------------------------------------------------------

command -v docker >/dev/null 2>&1 || die "docker not found on PATH"
docker info >/dev/null 2>&1 || die "cannot reach the Docker daemon - is it running?"

if [[ "$MULTI_ARCH" == true ]]; then
    docker buildx version >/dev/null 2>&1 || die "docker buildx is required for --multi-arch"
fi

# Default tag is the git sha, NOT a version parsed out of pom.xml. A naive
# grep for the first <version> there returns the Spring Boot parent's 3.3.4 and
# would silently tag images with the framework version.
if git rev-parse --git-dir >/dev/null 2>&1; then
    GIT_SHA="$(git rev-parse --short HEAD)"
    if [[ -n "$(git status --porcelain)" ]]; then
        # A sha-tagged image built from a dirty tree is a lie about provenance.
        warn "Working tree is dirty; the ${GIT_SHA} tag will not match that commit."
    fi
else
    GIT_SHA="nogit-$(date +%Y%m%d%H%M%S)"
    warn "Not a git repository; using ${GIT_SHA} as the tag."
fi

TAGS=("$GIT_SHA" "latest")
[[ -n "$EXTRA_TAG" ]] && TAGS+=("$EXTRA_TAG")

if [[ "$PUSH" == true ]]; then
    if [[ -n "${GHCR_PAT:-}" ]]; then
        info "Logging in to ${REGISTRY} as ${NAMESPACE}"
        # Via stdin so the token never lands in shell history or the process list.
        printf '%s' "$GHCR_PAT" | docker login "$REGISTRY" -u "$NAMESPACE" --password-stdin
    else
        warn "GHCR_PAT is not set; assuming you are already logged in to ${REGISTRY}."
        warn "If the push fails: export GHCR_PAT=<classic PAT with write:packages>"
    fi
fi

PLATFORMS="linux/amd64"
if [[ "$MULTI_ARCH" == true ]]; then
    # arm64 here is built under QEMU emulation, and a JVM build plus an esbuild
    # run are exactly the CPU-bound workloads QEMU handles worst - expect
    # 15-30 minutes rather than ~2, with occasional emulated-Node OOMs. amd64
    # images do run on Apple Silicon via Rosetta 2, so single-arch is slow for
    # Mac users but not a blocker. Reserve this for release tags.
    PLATFORMS="linux/amd64,linux/arm64"
    warn "Multi-arch build under emulation - this will take a while."
fi

tag_args() {
    local image="$1" tag
    for tag in "${TAGS[@]}"; do
        printf -- '-t\n%s:%s\n' "$image" "$tag"
    done
}

build_one() {
    local image="$1" context="$2"

    info "Building ${image} [${TAGS[*]}] for ${PLATFORMS}"

    if [[ "$MULTI_ARCH" == true ]]; then
        # buildx directly rather than through compose: compose's multi-platform
        # + push integration is version-dependent and not worth relying on. A
        # documented divergence from the single-arch path below.
        mapfile -t tags < <(tag_args "$image")
        docker buildx build --platform "$PLATFORMS" "${tags[@]}" --push "$context"
    else
        mapfile -t tags < <(tag_args "$image")
        docker build "${tags[@]}" "$context"

        if [[ "$PUSH" == true ]]; then
            local tag
            for tag in "${TAGS[@]}"; do
                info "Pushing ${image}:${tag}"
                docker push "${image}:${tag}"
            done
        fi
    fi
}

if [[ "$BUILD_BACKEND" == true ]]; then
    build_one "$BACKEND_IMAGE" "./backend"
fi

if [[ "$BUILD_FRONTEND" == true ]]; then
    build_one "$FRONTEND_IMAGE" "./frontend"
fi

# ---- verify -------------------------------------------------------------

if [[ "$PUSH" == true ]]; then
    info "Verifying pushed manifests"
    # Cheap, and it catches a push to the wrong namespace immediately.
    [[ "$BUILD_BACKEND"  == true ]] && docker buildx imagetools inspect "${BACKEND_IMAGE}:${GIT_SHA}"  >/dev/null && info "ok: ${BACKEND_IMAGE}:${GIT_SHA}"
    [[ "$BUILD_FRONTEND" == true ]] && docker buildx imagetools inspect "${FRONTEND_IMAGE}:${GIT_SHA}" >/dev/null && info "ok: ${FRONTEND_IMAGE}:${GIT_SHA}"

    cat <<EOF

${GREEN}Pushed.${RESET} Tags: ${TAGS[*]}

${YELLOW}One-time manual step:${RESET} new GHCR packages default to PRIVATE, and
because these are pushed with a PAT (not from an Actions run in the repo) they
land as standalone user-scoped packages with no repo link. Until you flip them
to Public, "docker compose pull" on someone else's machine fails with "denied":

  https://github.com/users/${NAMESPACE}/packages/container/dispatchhub-backend/settings
  https://github.com/users/${NAMESPACE}/packages/container/dispatchhub-frontend/settings

Public images also mean the seeded demo credentials are effectively public -
set DISPATCHHUB_SEED_ENABLED=false for anything internet-reachable.

Then, anywhere:

  docker compose pull && docker compose up -d
EOF
else
    info "Built locally; nothing pushed (--no-push)."
fi
