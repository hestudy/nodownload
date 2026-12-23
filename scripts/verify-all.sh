#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
export SEED="${SEED:-20261223}"

echo "==> [Layer 1/3] Go remote-worker tests (with -race) & binary build (SEED=${SEED})"
if ! command -v ffmpeg >/dev/null 2>&1; then
  echo "WARNING: ffmpeg not found on PATH; media E2E tests in Go server_test/vault_test will skip" >&2
fi
(
  cd "${ROOT_DIR}/remote-worker"
  go test -race -count=1 ./...
  go build -o /dev/null ./cmd/nodownload-worker
)

echo "==> [Layer 2/3] Android JVM unit, property/fuzz & Compose UI tests (SEED=${SEED})"
(
  cd "${ROOT_DIR}"
  ./gradlew :app:testDebugUnitTest --rerun "-Dtest.seed=${SEED}"
)

echo "==> [Layer 3/3] Android Debug APK assembly"
(
  cd "${ROOT_DIR}"
  ./gradlew :app:assembleDebug
)

echo "==> ALL VERIFICATION LAYERS PASSED (SEED=${SEED})"
