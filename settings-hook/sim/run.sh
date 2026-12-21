#!/usr/bin/env bash
# Off-device simulation of four hooks: CallModeExitHook, RecordStopHook, MediaKeyPlayersHook,
# LeAudioReconnectHook.
# The stock classes under src/ are small models of the behaviour the hooks meet on the phone;
# see "Simulation" in the README.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
hooks="$here/../app/src/main/java/io/github/thesingular/leaudiofix"
aar=$(find "${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2" -path '*io.github.libxposed*' -name 'api-102*.aar' | head -n 1)
[ -n "$aar" ] || { echo "libxposed API 102 is not in the Gradle cache; build the module once first" >&2; exit 1; }
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
unzip -q "$aar" classes.jar -d "$work"
mkdir "$work/out"
# shellcheck disable=SC2046
javac -nowarn -d "$work/out" -cp "$work/classes.jar" $(find "$here/src" -name '*.java') \
    "$hooks/CallModeExitHook.java" "$hooks/RecordStopHook.java" "$hooks/MediaKeyPlayersHook.java" \
    "$hooks/LeAudioReconnectHook.java"
java -cp "$work/out:$work/classes.jar" io.github.thesingular.leaudiofix.Sim
