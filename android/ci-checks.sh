#!/usr/bin/env bash
# Run from android/. Keep failure logs in the existing uploaded reports directory.
# Usage: ci-checks.sh [phone|checks|benchmark|release|form-factors|tv-release|automotive-release|wear-release]
# The default runs the phone checks. CI runs optimized builds in separate jobs so R8 stays within the job limit.
set -euo pipefail
retry_delay=${BRINK_CI_RETRY_DELAY_SECONDS:-20}
if [[ ! "$retry_delay" =~ ^([0-9]|[1-5][0-9]|60)$ ]]; then
  echo 'BRINK_CI_RETRY_DELAY_SECONDS must be between 0 and 60' >&2
  exit 2
fi
target=${1:-phone}
log_prefix=ci-gradle-${target}-attempt
case "$target" in
  phone)
    log_prefix=ci-gradle-attempt
    tasks=(:app:assembleBenchmark :app:testDebugUnitTest :app:lintDebug :app:bundleRelease) ;;
  checks) tasks=(:app:testDebugUnitTest :app:lintDebug) ;;
  benchmark) tasks=(:app:assembleBenchmark) ;;
  release) tasks=(:app:bundleRelease) ;;
  form-factors)
    # TV and Automotive compile the phone app's sources, so a phone-only change can break them without touching
    # their folders.
    tasks=(:tv:testDebugUnitTest :tv:assembleDebug :tv:lintDebug
      :automotive:assembleDebug :automotive:lintDebug
      :wear:protocol:test :wear:testDebugUnitTest :wear:assembleDebug :wear:lintDebug) ;;
  tv-release) tasks=(:tv:bundleRelease) ;;
  automotive-release) tasks=(:automotive:bundleRelease) ;;
  wear-release) tasks=(:wear:bundleRelease) ;;
  *)
    echo "Unknown check target '$target'; use phone, checks, benchmark, release, form-factors, tv-release, automotive-release or wear-release" >&2
    exit 2 ;;
esac
mkdir -p build/reports
for attempt in 1 2 3; do
  log="build/reports/${log_prefix}-${attempt}.log"
  if ./gradlew --no-daemon --stacktrace --console=plain --continue --max-workers=1 \
      "${tasks[@]}" 2>&1 | tee "$log"; then
    exit 0
  else
    gradle_status=$?
  fi
  # --continue can report a transport error alongside a real source/check failure.
  if grep -Eq '(^e: |Compilation error|There were failing tests|Lint found [1-9][0-9]* errors|Android resource linking failed|Manifest merger failed)' "$log"; then
    exit "$gradle_status"
  fi
  # Match the actual HTTP transport exception, not an arbitrary test mentioning 429.
  if (( attempt == 3 )) || ! grep -Eq 'Could not (GET|HEAD).*Received status code 429 from server' "$log"; then
    exit "$gradle_status"
  fi
  echo "Maven dependency download was rate-limited; retrying Gradle in ${retry_delay}s (attempt $((attempt + 1))/3)."
  sleep "$retry_delay"
done
