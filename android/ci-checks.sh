#!/usr/bin/env bash
# Run from android/. Keep failure logs in the existing uploaded reports directory.
set -euo pipefail
retry_delay=${BRINK_CI_RETRY_DELAY_SECONDS:-20}
if [[ ! "$retry_delay" =~ ^([0-9]|[1-5][0-9]|60)$ ]]; then
  echo 'BRINK_CI_RETRY_DELAY_SECONDS must be between 0 and 60' >&2
  exit 2
fi
mkdir -p build/reports
for attempt in 1 2 3; do
  log="build/reports/ci-gradle-attempt-${attempt}.log"
  if ./gradlew --no-daemon --stacktrace --console=plain --continue --max-workers=1 \
      :app:assembleBenchmark :app:testDebugUnitTest :app:lintDebug :app:bundleRelease 2>&1 | tee "$log"; then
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
