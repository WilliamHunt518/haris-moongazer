#!/usr/bin/env bash
# Builds ArduPilot's simulated copter (SITL) for the checks in this folder, and puts the program and its default settings,
# `arducopter` and `copter.parm`, in the folder given. ArduPilot is GPLv3 and HARIS is MIT, so it is fetched from its own
# repository each time and never kept in this one. About 6 minutes. Needs git, a C++ compiler and python3 with venv.
# Usage: tools/vehicles/get_sitl.sh ~/sitl [Copter-4.7.2]
set -euo pipefail
mkdir -p "$1"
OUT=$(cd "$1" && pwd)
TAG=${2:-Copter-4.7.2}
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
case "$OUT/" in "$ROOT"/*) echo "Choose a folder outside the HARIS repository" >&2; exit 2;; esac
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
git clone -q --depth 1 -b "$TAG" --recurse-submodules --shallow-submodules https://github.com/ArduPilot/ardupilot "$WORK/ardupilot"
python3 -m venv "$WORK/venv"
. "$WORK/venv/bin/activate"
pip install -q setuptools empy==3.3.4 pymavlink==2.4.50 pexpect future dronecan
cd "$WORK/ardupilot"
./waf configure --board sitl > "$WORK/log" 2>&1 && ./waf copter >> "$WORK/log" 2>&1 || { tail -40 "$WORK/log"; exit 1; }
cp build/sitl/bin/arducopter Tools/autotest/default_params/copter.parm "$OUT/"
echo "$TAG is in $OUT"
