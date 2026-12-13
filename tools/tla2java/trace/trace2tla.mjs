#!/usr/bin/env node
/**
 * Turns one StepProbe trace (JSONL) into a TLA+ trace spec that TLC checks against spec/OverbookingSafe.tla.
 *
 * 1. Linearize: probe steps are put in an order the spec can replay, using only rules about the probe itself:
 *    lane steps happen under the lane lock (their seq is the real order), each worker's steps keep program order,
 *    and DB steps are ordered by the event version they read or wrote (the pre-queue capacity check, pre.check, is
 *    a DB read too).
 * 2. Translate: each step becomes a TLA+ action plus constraints on the next state, using only the mapping file.
 *
 * Usage: node trace2tla.mjs <trace.jsonl> <mapping.properties> <outDir>
 */
import fs from 'node:fs'
import path from 'node:path'

export function parseProperties(text) {
  const map = new Map()
  for (const raw of text.split('\n')) {
    const line = raw.trim()
    if (!line || line.startsWith('#')) continue
    const eq = line.indexOf('=')
    map.set(line.slice(0, eq).trim(), line.slice(eq + 1).trim())
  }
  return map
}

export function linearize(events) {
  const byWorker = new Map()
  for (const e of events) {
    if (!byWorker.has(e.worker)) byWorker.set(e.worker, [])
    byWorker.get(e.worker).push(e)
  }
  const edges = new Map(events.map((e) => [e, new Set()]))
  const edge = (a, b) => {
    if (a && b && a !== b) edges.get(a).add(b)
  }
  for (const steps of byWorker.values()) {
    for (let i = 1; i < steps.length; i++) edge(steps[i - 1], steps[i])
  }
  const lane = events.filter((e) => e.step.startsWith('lane.'))
  for (let i = 1; i < lane.length; i++) edge(lane[i - 1], lane[i])

  const guestOf = new Map()
  for (const e of events) if (e.step === 'tx.read') guestOf.set(e.worker, e.guest)
  const writerOfVersion = new Map()
  const confirmedGuest = new Map()
  for (const e of events) {
    if (e.step === 'tx.decide' && e.result === 'CONFIRMED') {
      writerOfVersion.set(e.versionAfter, e)
      confirmedGuest.set(guestOf.get(e.worker), e)
    }
  }
  const lastRead = new Map()
  for (const e of events) {
    if (e.step === 'pre.check') {
      edge(writerOfVersion.get(e.version), e)
      edge(e, writerOfVersion.get(e.version + 1))
    } else if (e.step === 'tx.read') {
      lastRead.set(e.worker, e)
      edge(writerOfVersion.get(e.version), e)
      edge(e, writerOfVersion.get(e.version + 1))
      const booked = confirmedGuest.get(e.guest)
      if (booked && booked.worker !== e.worker) {
        if (e.alreadyBooked) edge(booked, e)
        else edge(e, booked)
      }
    } else if (e.step === 'tx.decide') {
      const read = lastRead.get(e.worker)
      const booked = confirmedGuest.get(guestOf.get(e.worker))
      if (e.result === 'CAS_CONFLICT') edge(writerOfVersion.get(read.version + 1), e)
      if (e.result === 'DUPLICATE' && e.detectedBy === 'UNIQUE') edge(booked, e)
      if (e.result === 'FULL' && booked && booked.worker !== e.worker) edge(e, booked)
    }
  }

  const indegree = new Map(events.map((e) => [e, 0]))
  for (const targets of edges.values()) for (const t of targets) indegree.set(t, indegree.get(t) + 1)
  const ready = events.filter((e) => indegree.get(e) === 0)
  const order = []
  while (ready.length) {
    ready.sort((a, b) => a.seq - b.seq)
    const next = ready.shift()
    order.push(next)
    for (const t of edges.get(next)) {
      indegree.set(t, indegree.get(t) - 1)
      if (indegree.get(t) === 0) ready.push(t)
    }
  }
  if (order.length !== events.length) {
    const stuck = events.filter((e) => !order.includes(e)).map((e) => `seq ${e.seq} ${e.worker} ${e.step}`)
    throw new Error(`not linearizable: ordering constraints form a cycle among ${stuck.join(', ')}`)
  }
  return order
}

const tla = (v) => (typeof v === 'string' ? JSON.stringify(v) : typeof v === 'boolean' ? (v ? 'TRUE' : 'FALSE') : String(v))

function fieldOf(map, key) {
  const spec = map.get(key)
  const [step, field] = spec.split(':')
  return { step, field }
}

export function translate(events, map, moduleName) {
  const workers = [...new Set(events.map((e) => e.worker))]
  const firstValue = (step, field, worker) => {
    const e = events.find((x) => x.step === step && (worker === undefined || x.worker === worker) && field in x)
    if (!e) throw new Error(`no ${step} step with field ${field}${worker ? ' for ' + worker : ''}`)
    return e[field]
  }

  const defs = []
  const substitutions = []
  for (const [key] of map) {
    if (key.startsWith('const.')) {
      const name = key.slice(6)
      const { step, field } = fieldOf(map, key)
      defs.push(`Trace${name} == ${tla(firstValue(step, field))}`)
      substitutions.push(`    ${name} <- Trace${name}`)
    } else if (key.startsWith('worker.')) {
      const name = key.slice(7)
      const { step, field } = fieldOf(map, key)
      const arms = workers.map((w) => `w = ${tla(w)} -> ${tla(firstValue(step, field, w))}`).join('\n        [] ')
      defs.push(`Trace${name} == [w \\in TraceWorkers |->\n        CASE ${arms}]`)
      substitutions.push(`    ${name} <- Trace${name}`)
    }
  }
  substitutions.push('    Workers <- TraceWorkers')

  const steps = events.map((e, i) => {
    const action = map.get(`step.${e.step}`)
    if (!action) throw new Error(`no mapping for step ${e.step} (seq ${e.seq})`)
    const parts = [`${action}(${tla(e.worker)})`]
    for (const [key, value] of map) {
      const prefix = `set.${e.step}.`
      if (!key.startsWith(prefix)) continue
      const variable = key.slice(prefix.length)
      const [scopeAndField, valueMap] = value.split('|')
      const [scope, field] = scopeAndField.split(':')
      if (!(field in e)) continue
      let v = e[field]
      if (valueMap) {
        const table = Object.fromEntries(valueMap.split(',').map((kv) => kv.split('=')))
        if (!(v in table)) throw new Error(`no value mapping for ${field}=${v} in set.${e.step}.${variable}`)
        v = table[v]
      }
      parts.push(scope === 'local' ? `${variable}'[${tla(e.worker)}] = ${tla(v)}` : `${variable}' = ${tla(v)}`)
    }
    return `    [] i = ${i + 1} -> ${parts.join(' /\\ ')}`
  })

  const module = `---- MODULE ${moduleName} ----
EXTENDS OverbookingSafe, TLC

TraceWorkers == {${workers.map(tla).join(', ')}}
${defs.join('\n')}

VARIABLE l

TraceLen == ${events.length}

StepAt(i) ==
    CASE FALSE -> FALSE
${steps.join('\n')}

TraceInit == Init /\\ l = 1
TraceNext == l <= TraceLen /\\ StepAt(l) /\\ l' = l + 1

\\* Violated exactly when TLC replays every step: that violation means the trace is accepted.
NotFullyMatched == l <= TraceLen
====
`
  const cfg = `CONSTANTS
${substitutions.join('\n')}
INIT TraceInit
NEXT TraceNext
INVARIANT NotFullyMatched
`
  return { module, cfg }
}

export function loadTrace(file) {
  const raw = fs
    .readFileSync(file, 'utf8')
    .split('\n')
    .filter((l) => l.trim())
    .map((l) => JSON.parse(l))
  const names = new Map()
  for (const e of raw) if (!names.has(e.thread)) names.set(e.thread, `w${names.size + 1}`)
  return raw.map((e) => ({ ...e, worker: names.get(e.thread) }))
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const [traceFile, mappingFile, outDir] = process.argv.slice(2)
  const map = parseProperties(fs.readFileSync(mappingFile, 'utf8'))
  const ordered = linearize(loadTrace(traceFile))
  const { module, cfg } = translate(ordered, map, 'TraceRun')
  fs.mkdirSync(outDir, { recursive: true })
  fs.writeFileSync(path.join(outDir, 'TraceRun.tla'), module)
  fs.writeFileSync(path.join(outDir, 'TraceRun.cfg'), cfg)
  fs.writeFileSync(path.join(outDir, 'steps.json'), JSON.stringify(ordered))
}
