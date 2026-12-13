#!/usr/bin/env bash
# Minimal TLC runner for a project that has none yet.
# Usage: run-tlc.sh <path/to/Model.tla>   (expects <path/to/Model.cfg> next to it)
# Translates the PlusCal in place, then model-checks. Exit code is TLC's:
# 0 no violation, 12 safety violation, 13 liveness violation.
set -euo pipefail

TLA_VERSION="${TLA_VERSION:-v1.8.0}"
CACHE_DIR="${TLC_CACHE_DIR:-${HOME}/.cache/tla2tools}"
JAR="${CACHE_DIR}/tla2tools-${TLA_VERSION}.jar"

if [[ $# -ne 1 || ! -f "$1" ]]; then
    echo "usage: $0 <path/to/Model.tla>" >&2
    exit 2
fi
tla="$(cd "$(dirname "$1")" && pwd)/$(basename "$1")"
cfg="${tla%.tla}.cfg"
[[ -f "${cfg}" ]] || { echo "missing ${cfg}" >&2; exit 2; }

if ! unzip -tq "${JAR}" >/dev/null 2>&1; then
    mkdir -p "${CACHE_DIR}"
    curl -fsSL --retry 3 -o "${JAR}.tmp" \
        "https://github.com/tlaplus/tlaplus/releases/download/${TLA_VERSION}/tla2tools.jar"
    mv -f "${JAR}.tmp" "${JAR}"
fi

java -cp "${JAR}" pcal.trans -nocfg "${tla}"
rm -f "${tla%.tla}.old"

meta="$(mktemp -d)"
trap 'rm -rf "${meta}"' EXIT
# -deadlock turns deadlock checking off: a finished run is not an error.
java -XX:+UseParallelGC -cp "${JAR}" tlc2.TLC -deadlock -noGenerateSpecTE -workers auto \
    -metadir "${meta}" -config "${cfg}" "${tla}"
