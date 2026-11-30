#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT_DIR"

TASK="${1:-assembleDebug}"
EXTRA_ARGS=("--parallel" "--max-workers=7")

# On Termux ARM64 Android, override Maven's x86_64 aapt2 with Termux's native ARM64 aapt2
if [ -x "/data/data/com.termux/files/usr/bin/aapt2" ]; then
    EXTRA_ARGS+=("-Pandroid.aapt2FromMavenOverride=/data/data/com.termux/files/usr/bin/aapt2")
fi

echo "[MaixSnap] Running ./gradlew $TASK ${EXTRA_ARGS[*]}"
./gradlew "$TASK" "${EXTRA_ARGS[@]}"
