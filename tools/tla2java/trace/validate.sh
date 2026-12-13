#!/usr/bin/env bash
# Checks every StepProbe trace against spec/OverbookingSafe.tla with TLC.
# Usage: validate.sh [mapping.properties] [trace.jsonl ...]   (defaults: this folder's mapping, backend-guarded/build/traces/*.jsonl)
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
HERE="${ROOT}/tools/tla2java/trace"
JAR="${ROOT}/spec/.cache/tla2tools-v1.8.0.jar"
MAPPING="${1:-${HERE}/trace-mapping.properties}"
shift || true
if [[ $# -gt 0 ]]; then TRACES=("$@"); else TRACES=("${ROOT}"/backend-guarded/build/traces/*.jsonl); fi

accepted=0
rejected=0
for trace in "${TRACES[@]}"; do
    work="$(mktemp -d)"
    name="$(basename "${trace}")"
    if ! node "${HERE}/trace2tla.mjs" "${trace}" "${MAPPING}" "${work}" 2>"${work}/convert.err"; then
        echo "REJECTED ${name}: $(tail -1 "${work}/convert.err")"
        rejected=$((rejected + 1))
        continue
    fi
    (cd "${work}" && java -DTLA-Library="${ROOT}/spec" -cp "${JAR}" tlc2.TLC -nowarning -deadlock \
        -metadir "${work}/states" -config TraceRun.cfg TraceRun >"${work}/tlc.out" 2>&1)
    rc=$?
    if [[ ${rc} -eq 12 ]] && grep -q 'Invariant NotFullyMatched is violated' "${work}/tlc.out"; then
        accepted=$((accepted + 1))
    else
        depth="$(grep -o 'depth of the complete state graph search is [0-9]*' "${work}/tlc.out" | grep -o '[0-9]*$')"
        if [[ -n "${depth}" ]]; then
            step="$(node -e 'const s=require(process.argv[1]);const e=s[process.argv[2]-1];console.log(`step ${process.argv[2]}: ${e.worker} ${e.step} ${JSON.stringify(e)}`)' "${work}/steps.json" "${depth}")"
            echo "REJECTED ${name}: TLC cannot replay ${step}"
        else
            echo "REJECTED ${name}: TLC exit ${rc}: $(grep -m1 -E 'Error|Assumption|violated' "${work}/tlc.out")"
        fi
        rejected=$((rejected + 1))
    fi
done
echo "RESULT: ${accepted} accepted, ${rejected} rejected"
[[ ${rejected} -eq 0 ]]
