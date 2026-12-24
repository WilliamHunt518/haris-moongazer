#!/usr/bin/env bash
# Compiles the server, and tries again when a library couldn't be downloaded: Maven Central turns GitHub's machines away now
# and then ("429 Too Many Requests"). Any other failure ends it at once.
# Usage: tools/fetch_libraries.sh
set -uo pipefail
cd "$(dirname "$0")/../server"
LOG=$(mktemp)
for wait in 20 60 120 0; do
  ./gradlew --no-daemon testClasses 2>&1 | tee "$LOG" && exit 0
  grep -qE 'Could not (GET|HEAD|resolve|download)|Too Many Requests' "$LOG" || exit 1
  [ $wait = 0 ] || { echo "A download failed. Trying again in $wait s."; sleep $wait; }
done
exit 1
