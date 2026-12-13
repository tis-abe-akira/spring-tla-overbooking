#!/usr/bin/env bash
# TLC に NextEligibleIndexTable を評価させ、期待値テーブルを test resources に書き出す。
# --check を付けると書き出さずに、コミット済みのテーブルとの差分だけを確かめる。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
JAR="${ROOT}/spec/.cache/tla2tools-v1.8.0.jar"
OUT="${ROOT}/backend-guarded/src/test/resources/tla2java/NextEligibleIndex.tlc.txt"
META="$(mktemp -d)"
trap 'rm -rf "${META}"' EXIT

[[ -s "${JAR}" ]] || "${ROOT}/spec/run-tlc.sh" --setup-only >/dev/null

cd "${ROOT}/tools/tla2java/conformance"
RAW="${META}/tlc.out"
if ! java -DTLA-Library="${ROOT}/spec" -cp "${JAR}" tlc2.TLC -deadlock -nowarning -metadir "${META}/states" \
        NextEligibleIndexTable >"${RAW}" 2>&1; then
    cat "${RAW}" >&2
    exit 1
fi
TABLE="${META}/table.txt"
grep '^<<' "${RAW}" | LC_ALL=C sort >"${TABLE}"

if [[ "${1:-}" == "--check" ]]; then
    if ! diff -q "${TABLE}" "${OUT}" >/dev/null; then
        echo "STALE: ${OUT} differs from what TLC computes" >&2
        exit 1
    fi
    echo "OK: ${OUT} is up to date ($(wc -l <"${TABLE}" | tr -d ' ') cases)"
    exit 0
fi
mkdir -p "$(dirname "${OUT}")"
cp "${TABLE}" "${OUT}"
echo "Wrote ${OUT} ($(wc -l <"${OUT}" | tr -d ' ') cases)"
