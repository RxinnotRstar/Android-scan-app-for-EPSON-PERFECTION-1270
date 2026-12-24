#!/bin/bash
# Invoked by build.sh ONLY after a successful build+sign+verify.
# Groups ALL current source changes into ONE commit per successful build and pushes if origin exists.
set -u
SELF="$(cd "$(dirname "$0")" && pwd)"
cd "$SELF" || exit 0

if ! git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
    echo "[publish] not inside a git repository; skip commit/push."
    exit 0
fi
if ! git remote get-url origin >/dev/null 2>&1; then
    echo "[publish] no 'origin' remote configured; build verified locally, no commit."
    exit 0
fi

if [ -z "$(git config user.name)" ]; then git config user.name "RxinnotRstar"; fi
if [ -z "$(git config user.email)" ]; then git config user.email "56676566+rxinnotrstar@users.noreply.github.com"; fi

if ! git add -A; then
    echo "[publish] ERROR: git add failed; nothing committed. (If inside RikkaHub link2symlink proot, use SKIP_PUBLISH=1 and commit in native host/chroot shell immediately after this successful build.)" >&2
    exit 1
fi
if git diff --cached --quiet; then
    echo "[publish] build succeeded; no file changes since last commit, nothing to push."
    exit 0
fi

MSG="${BUILD_COMMIT_MSG:-build: verified successful build $(date '+%Y-%m-%d %H:%M:%S')}"
git commit -m "$MSG" || exit 0
BRANCH="$(git rev-parse --abbrev-ref HEAD)"
if git push origin "$BRANCH"; then
    echo "[publish] pushed verified build commit to origin/$BRANCH"
else
    echo "[publish] git push failed (check credentials/network). Commit is local and corresponds to a successful build."
fi
exit 0
