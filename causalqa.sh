#!/usr/bin/env sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
JAR="$ROOT/causalqa.jar"
[ -f "$JAR" ] || JAR="$ROOT/build/causalqa.jar"
[ -f "$JAR" ] || { printf '%s\n' 'Build first: python3 scripts/build.py' >&2; exit 4; }
if [ -n "${JAVA_HOME:-}" ]; then JAVA="$JAVA_HOME/bin/java"; else JAVA=java; fi
exec "$JAVA" -jar "$JAR" "$@"
