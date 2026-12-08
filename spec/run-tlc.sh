#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
TLA_VERSION="${TLA_VERSION:-v1.8.0}"
CACHE_DIR="${SCRIPT_DIR}/.cache"
STATES_DIR="${SCRIPT_DIR}/states"
JAR_PATH="${CACHE_DIR}/tla2tools-${TLA_VERSION}.jar"
JAR_URL="https://github.com/tlaplus/tlaplus/releases/download/${TLA_VERSION}/tla2tools.jar"

verify_jar() {
    local path="$1"
    [[ -s "${path}" ]] || return 1
    if command -v jar >/dev/null 2>&1; then
        jar tf "${path}" >/dev/null 2>&1
    else
        unzip -tq "${path}" >/dev/null 2>&1
    fi
}

ensure_jar() {
    mkdir -p "${CACHE_DIR}"
    if verify_jar "${JAR_PATH}"; then
        echo "Using cached ${JAR_PATH}"
        return 0
    fi

    local tmp_file="${JAR_PATH}.tmp.$$"
    trap 'rm -f "${tmp_file}"' EXIT INT TERM

    echo "Downloading tla2tools.jar (${TLA_VERSION}) from ${JAR_URL}..."
    curl -fsSL --retry 3 --retry-delay 1 -o "${tmp_file}" "${JAR_URL}"

    if ! verify_jar "${tmp_file}"; then
        echo "Error: downloaded file is not a valid jar archive: ${tmp_file}" >&2
        rm -f "${tmp_file}"
        trap - EXIT INT TERM
        return 1
    fi

    mv -f "${tmp_file}" "${JAR_PATH}"
    trap - EXIT INT TERM
    echo "Cached ${JAR_PATH}"
}

run_spec() {
    local spec="${1%.tla}"
    local tla_file="${SCRIPT_DIR}/${spec}.tla"
    local cfg_file="${SCRIPT_DIR}/${spec}.cfg"
    local spec_states_dir="${STATES_DIR}/${spec}"

    if [[ ! -f "${tla_file}" ]]; then
        echo "Error: TLA+ file not found: ${tla_file}" >&2
        return 2
    fi
    if [[ ! -f "${cfg_file}" ]]; then
        echo "Error: TLC config file not found: ${cfg_file}" >&2
        return 2
    fi

    java -cp "${JAR_PATH}" pcal.trans -nocfg "${tla_file}"
    rm -f "${SCRIPT_DIR}/${spec}.old"

    rm -rf "${spec_states_dir}"
    mkdir -p "${spec_states_dir}"

    local rc=0
    java -XX:+UseParallelGC -cp "${JAR_PATH}" tlc2.TLC \
        -deadlock \
        -noGenerateSpecTE \
        -workers auto \
        -cleanup \
        -metadir "${spec_states_dir}" \
        -config "${cfg_file}" \
        "${tla_file}" || rc=$?

    return "${rc}"
}

usage() {
    echo "Usage: $0 --setup-only | <SpecName> [<SpecName> ...]" >&2
}

if [[ $# -eq 0 ]]; then
    usage
    exit 2
fi

if [[ "$1" == "--setup-only" ]]; then
    ensure_jar
    exit 0
fi

ensure_jar

for spec in "$@"; do
    run_spec "${spec}"
done
