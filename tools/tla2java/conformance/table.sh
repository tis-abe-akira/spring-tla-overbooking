#!/usr/bin/env bash
# TLC に各 *Table.tla を評価させ、期待値テーブルを test resources に書き出す。
# 対象は NextEligibleIndex (PriorityScheduler) と HasRoom (OverbookingPolicy)。
# --check を付けると書き出さずに、コミット済みのテーブルとの差分だけを確かめる。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
JAR="${ROOT}/spec/.cache/tla2tools-v1.8.0.jar"
OUT_DIR="${ROOT}/backend-guarded/src/test/resources/tla2java"
OPERATORS=(NextEligibleIndex HasRoom)
META="$(mktemp -d)"
trap 'rm -rf "${META}"' EXIT

[[ -s "${JAR}" ]] || "${ROOT}/spec/run-tlc.sh" --setup-only >/dev/null

cd "${ROOT}/tools/tla2java/conformance"
status=0
for op in "${OPERATORS[@]}"; do
    OUT="${OUT_DIR}/${op}.tlc.txt"
    RAW="${META}/${op}.out"
    if ! java -DTLA-Library="${ROOT}/spec" -cp "${JAR}" tlc2.TLC -deadlock -nowarning -metadir "${META}/states-${op}" \
            "${op}Table" >"${RAW}" 2>&1; then
        cat "${RAW}" >&2
        exit 1
    fi
    TABLE="${META}/${op}.txt"
    grep '^<<' "${RAW}" | LC_ALL=C sort >"${TABLE}"

    if [[ "${1:-}" == "--check" ]]; then
        if ! diff -q "${TABLE}" "${OUT}" >/dev/null 2>&1; then
            echo "STALE: ${OUT} differs from what TLC computes" >&2
            status=1
        else
            echo "OK: ${OUT} is up to date ($(wc -l <"${TABLE}" | tr -d ' ') cases)"
        fi
        continue
    fi
    mkdir -p "${OUT_DIR}"
    cp "${TABLE}" "${OUT}"
    echo "Wrote ${OUT} ($(wc -l <"${OUT}" | tr -d ' ') cases)"
done
exit "${status}"
