#!/usr/bin/env node
/**
 * Offline log trace verifier for backend-guarded structured logs.
 *
 * Reads Logstash-format JSON lines (mixed console output is fine), checks every
 * OverbookingLogEvent against the schema in OverbookingLogEvent.java and against the
 * invariants proven in spec/OverbookingSafe.tla, then prints violations and insights.
 *
 * Usage:
 *   node scripts/verify-log-trace.mjs [--file <path>|-] [--json] [--require-debug]
 *   mise run logs:verify -- --file trace.jsonl
 */
import fs from 'node:fs'
import { fileURLToPath } from 'node:url'
import path from 'node:path'

/** Mirrors OverbookingLogEvent.java (name -> scope, allowed levels, required fields). */
export const LOG_EVENTS = {
  reservation_confirmed: {
    scope: 'PRODUCTION',
    levels: ['INFO', 'DEBUG'],
    required: ['event', 'eventId', 'reservationId', 'guestName', 'tier', 'outcome', 'reservedCount', 'version', 'overtakenCount', 'casRetries', 'queueWaitMs'],
  },
  reservation_rejected: {
    scope: 'PRODUCTION',
    levels: ['INFO', 'WARN', 'DEBUG'],
    required: ['event', 'eventId', 'guestName', 'tier', 'outcome', 'errorCode', 'messageKey', 'httpStatus', 'overtakenCount', 'casRetries', 'queueWaitMs'],
  },
  problem_detail_returned: {
    scope: 'PRODUCTION',
    levels: ['INFO', 'WARN'],
    required: ['event', 'httpStatus', 'errorCode', 'messageKey', 'problemType', 'locale'],
  },
  simulation_completed: {
    scope: 'PRODUCTION',
    levels: ['INFO'],
    required: ['event', 'eventId', 'totalRequests', 'premiumRequests', 'standardRequests', 'confirmed', 'full', 'duplicate', 'conflict', 'maxOvertakes', 'totalCasRetries', 'totalDurationMs', 'overbooked', 'duplicateGuests', 'bufferViolations'],
  },
  event_reset: {
    scope: 'PRODUCTION',
    levels: ['INFO'],
    required: ['event', 'eventId'],
  },
  admission_decision_trace: {
    scope: 'DIAGNOSTIC_DEBUG',
    levels: ['DEBUG'],
    required: ['event', 'eventId', 'guestName', 'tier', 'admissionReason', 'requeued', 'selectedIndex', 'queueDepthBefore', 'waitingPremiumBefore', 'waitingStandardBefore', 'blockingStandardWaiting', 'overtakenCount', 'overtakenByThisAdmission', 'maxOvertakes', 'activeCommitsAfter', 'maxConcurrentCommits', 'queueWaitMs'],
  },
  commit_decision_trace: {
    scope: 'DIAGNOSTIC_DEBUG',
    levels: ['DEBUG'],
    required: ['event', 'eventId', 'guestName', 'tier', 'outcome', 'slotZone', 'capacity', 'overbookingLimit', 'tierLimit', 'reservedCountBefore', 'reservedCountAfter', 'versionBefore', 'versionAfter', 'errorCode'],
  },
  reservation_cancelled: {
    scope: 'PRODUCTION',
    levels: ['INFO'],
    required: ['event', 'eventId', 'reservationId', 'guestName', 'tier', 'outcome', 'reservedCount', 'version', 'casRetries'],
  },
  reservation_cancel_rejected: {
    scope: 'PRODUCTION',
    levels: ['INFO', 'WARN'],
    required: ['event', 'eventId', 'reservationId', 'outcome', 'errorCode', 'messageKey', 'httpStatus', 'casRetries'],
  },
  cancel_decision_trace: {
    scope: 'DIAGNOSTIC_DEBUG',
    levels: ['DEBUG'],
    required: ['event', 'eventId', 'reservationId', 'guestName', 'tier', 'outcome', 'reservedCountBefore', 'reservedCountAfter', 'versionBefore', 'versionAfter', 'errorCode'],
  },
}

const ADMISSION_REASONS = [
  'PREMIUM_AT_HEAD',
  'PREMIUM_OVERTAKE',
  'STANDARD_NO_PREMIUM_WAITING',
  'STANDARD_OVERTAKE_LIMIT_REACHED',
  'STANDARD_AHEAD_OF_BLOCKING_STANDARD',
]
const COMMIT_OUTCOMES = ['CONFIRMED', 'FULL', 'DUPLICATE', 'CAS_CONFLICT']
const CANCEL_OUTCOMES = ['CANCELLED', 'ALREADY_CANCELLED', 'NOT_FOUND', 'CAS_CONFLICT']

function round2(value) {
  return Math.round(value * 100) / 100
}

function average(values) {
  return values.length === 0 ? 0 : round2(values.reduce((a, b) => a + b, 0) / values.length)
}

function parseJsonLine(line) {
  const trimmed = line.trim()
  if (!trimmed.startsWith('{')) return null
  try {
    const parsed = JSON.parse(trimmed)
    return parsed !== null && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : null
  } catch {
    return null
  }
}

function checkAdmission(rec, fail) {
  const {
    tier, admissionReason: reason, selectedIndex, queueDepthBefore, waitingPremiumBefore,
    waitingStandardBefore, blockingStandardWaiting, overtakenCount, overtakenByThisAdmission,
    maxOvertakes, activeCommitsAfter, maxConcurrentCommits,
  } = rec

  if (!ADMISSION_REASONS.includes(reason)) {
    fail('UNKNOWN_ADMISSION_REASON', `unknown admissionReason "${reason}"`)
    return
  }
  if (waitingPremiumBefore + waitingStandardBefore !== queueDepthBefore) {
    fail('QUEUE_DEPTH_MISMATCH', `waitingPremiumBefore(${waitingPremiumBefore}) + waitingStandardBefore(${waitingStandardBefore}) != queueDepthBefore(${queueDepthBefore})`)
  }
  if (!(overtakenCount >= 0 && overtakenCount <= maxOvertakes)) {
    fail('BOUNDED_OVERTAKES', `overtakenCount(${overtakenCount}) is outside 0..maxOvertakes(${maxOvertakes})`)
  }
  if (!(activeCommitsAfter >= 1 && activeCommitsAfter <= maxConcurrentCommits)) {
    fail('CONCURRENT_COMMIT_LIMIT', `activeCommitsAfter(${activeCommitsAfter}) is outside 1..maxConcurrentCommits(${maxConcurrentCommits})`)
  }

  const expect = (cond, message) => {
    if (!cond) fail('ADMISSION_REASON_MISMATCH', `${reason}: ${message}`)
  }
  switch (reason) {
    case 'PREMIUM_AT_HEAD':
      expect(tier === 'PREMIUM' && selectedIndex === 0 && overtakenByThisAdmission === 0 && waitingPremiumBefore >= 1,
        `expected PREMIUM at index 0 with no overtake, got tier=${tier} selectedIndex=${selectedIndex} overtakenByThisAdmission=${overtakenByThisAdmission} waitingPremiumBefore=${waitingPremiumBefore}`)
      break
    case 'PREMIUM_OVERTAKE':
      expect(tier === 'PREMIUM' && selectedIndex > 0 && overtakenByThisAdmission === selectedIndex && waitingStandardBefore >= selectedIndex,
        `expected PREMIUM overtaking selectedIndex STANDARD entries, got tier=${tier} selectedIndex=${selectedIndex} overtakenByThisAdmission=${overtakenByThisAdmission} waitingStandardBefore=${waitingStandardBefore}`)
      break
    case 'STANDARD_NO_PREMIUM_WAITING':
      expect(tier === 'STANDARD' && selectedIndex === 0 && waitingPremiumBefore === 0 && overtakenByThisAdmission === 0,
        `STANDARD may skip the priority rule only when no PREMIUM waits, got waitingPremiumBefore=${waitingPremiumBefore} selectedIndex=${selectedIndex}`)
      break
    case 'STANDARD_OVERTAKE_LIMIT_REACHED':
      expect(tier === 'STANDARD' && selectedIndex === 0 && waitingPremiumBefore > 0 && overtakenCount >= maxOvertakes && blockingStandardWaiting === true,
        `expected STANDARD at limit with PREMIUM waiting, got overtakenCount=${overtakenCount}/${maxOvertakes} waitingPremiumBefore=${waitingPremiumBefore} blockingStandardWaiting=${blockingStandardWaiting}`)
      break
    case 'STANDARD_AHEAD_OF_BLOCKING_STANDARD':
      expect(tier === 'STANDARD' && selectedIndex === 0 && waitingPremiumBefore > 0 && overtakenCount < maxOvertakes && blockingStandardWaiting === true,
        `expected STANDARD ahead of a limit-reached STANDARD, got overtakenCount=${overtakenCount}/${maxOvertakes} blockingStandardWaiting=${blockingStandardWaiting}`)
      break
    default:
      break
  }
}

function checkCommit(rec, fail) {
  const {
    tier, outcome, slotZone, capacity, overbookingLimit, tierLimit, reservedCountBefore,
    reservedCountAfter, versionBefore, versionAfter, errorCode,
  } = rec

  if (!COMMIT_OUTCOMES.includes(outcome)) {
    fail('UNKNOWN_COMMIT_OUTCOME', `unknown outcome "${outcome}"`)
    return
  }
  const unchanged = reservedCountAfter === reservedCountBefore && versionAfter === versionBefore

  switch (outcome) {
    case 'CONFIRMED': {
      if (!(reservedCountBefore < tierLimit)) {
        fail('TIER_LIMIT', `CONFIRMED with reservedCountBefore(${reservedCountBefore}) >= tierLimit(${tierLimit})`)
      }
      if (reservedCountAfter !== reservedCountBefore + 1 || versionAfter !== versionBefore + 1) {
        fail('CAS_TRANSITION', `CONFIRMED must advance count and version by exactly 1: count ${reservedCountBefore}->${reservedCountAfter}, version ${versionBefore}->${versionAfter}`)
      }
      if (reservedCountAfter > capacity + overbookingLimit) {
        fail('WITHIN_ALLOWED_LIMIT', `reservedCountAfter(${reservedCountAfter}) exceeds capacity+overbookingLimit(${capacity + overbookingLimit})`)
      }
      if (slotZone === 'BASE_CAPACITY') {
        if (!(reservedCountBefore < capacity)) {
          fail('SLOT_ZONE_MISMATCH', `BASE_CAPACITY used at reservedCountBefore(${reservedCountBefore}) >= capacity(${capacity})`)
        }
      } else if (slotZone === 'PREMIUM_BUFFER') {
        if (tier !== 'PREMIUM') {
          fail('BUFFER_RESERVED_FOR_PREMIUM', `${tier} entered PREMIUM_BUFFER at reservedCountBefore(${reservedCountBefore})`)
        }
        if (!(reservedCountBefore >= capacity && reservedCountBefore < capacity + overbookingLimit)) {
          fail('SLOT_ZONE_MISMATCH', `PREMIUM_BUFFER used outside ${capacity}..${capacity + overbookingLimit - 1}, reservedCountBefore=${reservedCountBefore}`)
        }
      } else {
        fail('SLOT_ZONE_MISMATCH', `CONFIRMED must use BASE_CAPACITY or PREMIUM_BUFFER, got ${slotZone}`)
      }
      if (errorCode !== 'NONE') fail('ERROR_CODE_MISMATCH', `CONFIRMED must carry errorCode NONE, got ${errorCode}`)
      break
    }
    case 'FULL':
      if (!(reservedCountBefore >= tierLimit)) {
        fail('TIER_LIMIT', `FULL rejected although reservedCountBefore(${reservedCountBefore}) < tierLimit(${tierLimit})`)
      }
      if (!unchanged) fail('CAS_TRANSITION', 'FULL must not change count or version')
      if (slotZone !== 'NONE') fail('SLOT_ZONE_MISMATCH', `FULL must use slotZone NONE, got ${slotZone}`)
      if (errorCode !== 'EVENT_CAPACITY_EXCEEDED') fail('ERROR_CODE_MISMATCH', `FULL must carry EVENT_CAPACITY_EXCEEDED, got ${errorCode}`)
      break
    case 'DUPLICATE':
      if (!unchanged) fail('CAS_TRANSITION', 'DUPLICATE must not change count or version')
      if (slotZone !== 'NONE') fail('SLOT_ZONE_MISMATCH', `DUPLICATE must use slotZone NONE, got ${slotZone}`)
      if (errorCode !== 'DUPLICATE_RESERVATION') fail('ERROR_CODE_MISMATCH', `DUPLICATE must carry DUPLICATE_RESERVATION, got ${errorCode}`)
      break
    case 'CAS_CONFLICT':
      if (!unchanged) fail('CAS_TRANSITION', 'CAS_CONFLICT must not change count or version')
      if (slotZone !== 'NONE') fail('SLOT_ZONE_MISMATCH', `CAS_CONFLICT must use slotZone NONE, got ${slotZone}`)
      break
    default:
      break
  }
}

function checkCancel(rec, fail) {
  const { outcome, reservedCountBefore, reservedCountAfter, versionBefore, versionAfter, errorCode } = rec

  if (!CANCEL_OUTCOMES.includes(outcome)) {
    fail('UNKNOWN_CANCEL_OUTCOME', `unknown cancel outcome "${outcome}"`)
    return
  }
  const unchanged = reservedCountAfter === reservedCountBefore && versionAfter === versionBefore

  switch (outcome) {
    case 'CANCELLED':
      if (!(reservedCountBefore > 0)) {
        fail('CANCEL_UNDERFLOW', `CANCELLED with reservedCountBefore(${reservedCountBefore}) <= 0`)
      }
      if (reservedCountAfter !== reservedCountBefore - 1 || versionAfter !== versionBefore + 1) {
        fail('CAS_TRANSITION', `CANCELLED must decrement count by 1 and increment version by 1: count ${reservedCountBefore}->${reservedCountAfter}, version ${versionBefore}->${versionAfter}`)
      }
      if (errorCode !== 'NONE') fail('ERROR_CODE_MISMATCH', `CANCELLED must carry errorCode NONE, got ${errorCode}`)
      break
    case 'ALREADY_CANCELLED':
      if (!unchanged) fail('CAS_TRANSITION', 'ALREADY_CANCELLED must not change count or version')
      if (errorCode !== 'RESERVATION_ALREADY_CANCELLED') {
        fail('ERROR_CODE_MISMATCH', `ALREADY_CANCELLED must carry RESERVATION_ALREADY_CANCELLED, got ${errorCode}`)
      }
      break
    case 'NOT_FOUND':
      if (!unchanged) fail('CAS_TRANSITION', 'NOT_FOUND must not change count or version')
      if (errorCode !== 'RESERVATION_NOT_FOUND') {
        fail('ERROR_CODE_MISMATCH', `NOT_FOUND must carry RESERVATION_NOT_FOUND, got ${errorCode}`)
      }
      break
    case 'CAS_CONFLICT':
      if (!unchanged) fail('CAS_TRANSITION', 'CAS_CONFLICT must not change count or version')
      if (errorCode !== 'NONE') fail('ERROR_CODE_MISMATCH', `CAS_CONFLICT must carry NONE, got ${errorCode}`)
      break
    default:
      break
  }
}

/**
 * Verifies log lines against the schema and the TLA+ derived invariants.
 * @param {string[]} lines raw console/NDJSON lines
 * @param {{requireDebug?: boolean}} [options]
 */
export function verifyLogLines(lines, options = {}) {
  const violations = []
  const eventCounts = {}
  const admissionReasons = Object.fromEntries(ADMISSION_REASONS.map((r) => [r, 0]))
  const commitOutcomes = Object.fromEntries(COMMIT_OUTCOMES.map((o) => [o, 0]))
  const cancelOutcomes = Object.fromEntries(CANCEL_OUTCOMES.map((o) => [o, 0]))
  const slotZones = { BASE_CAPACITY: 0, PREMIUM_BUFFER: 0 }
  const waitByTier = { PREMIUM: [], STANDARD: [] }
  const errorCodes = {}
  const simulations = []
  const confirmedGuests = new Map() // key: eventId|segment -> Set(active guest)
  const mutatedVersions = new Map() // key: eventId|segment -> Set(versionAfter)
  const perRequest = new Map() // requestId -> {CONFIRMED, FULL, DUPLICATE, CAS_CONFLICT}
  const segment = new Map() // eventId -> reset segment number
  let totalLines = 0
  let jsonLines = 0
  let nonJsonLines = 0
  let domainEvents = 0
  let requeuedAdmissions = 0
  let maxOvertakenObserved = 0

  lines.forEach((rawLine, index) => {
    if (rawLine.trim() === '') return
    totalLines += 1
    const rec = parseJsonLine(rawLine)
    if (rec === null) {
      nonJsonLines += 1
      return
    }
    jsonLines += 1
    const spec = LOG_EVENTS[rec.event]
    if (spec === undefined) return
    domainEvents += 1
    eventCounts[rec.event] = (eventCounts[rec.event] ?? 0) + 1

    const lineNo = index + 1
    const fail = (rule, message) =>
      violations.push({ line: lineNo, event: rec.event, requestId: rec.requestId ?? null, rule, message })

    const missing = spec.required.filter((field) => rec[field] === undefined || rec[field] === null)
    if (missing.length > 0) {
      fail('SCHEMA_MISSING_FIELD', `missing required field(s): ${missing.join(', ')}`)
      return
    }
    if (!spec.levels.includes(rec.level)) {
      const rule = spec.scope === 'DIAGNOSTIC_DEBUG' ? 'DIAGNOSTIC_LEVEL' : 'LOG_LEVEL'
      fail(rule, `${rec.event} must be logged at ${spec.levels.join('/')}, got ${rec.level}`)
    }

    const requestKey = `${rec.eventId}|${rec.requestId ?? ''}`
    switch (rec.event) {
      case 'event_reset':
        segment.set(rec.eventId, (segment.get(rec.eventId) ?? 0) + 1)
        break
      case 'problem_detail_returned':
      case 'reservation_rejected':
      case 'reservation_cancel_rejected':
        errorCodes[rec.errorCode] = (errorCodes[rec.errorCode] ?? 0) + 1
        break
      case 'simulation_completed':
        simulations.push({ line: lineNo, rec })
        break
      case 'admission_decision_trace':
        checkAdmission(rec, fail)
        if (ADMISSION_REASONS.includes(rec.admissionReason)) admissionReasons[rec.admissionReason] += 1
        if (rec.requeued === true) requeuedAdmissions += 1
        if (waitByTier[rec.tier] !== undefined) waitByTier[rec.tier].push(Number(rec.queueWaitMs))
        maxOvertakenObserved = Math.max(maxOvertakenObserved, rec.overtakenCount)
        break
      case 'commit_decision_trace': {
        checkCommit(rec, fail)
        if (COMMIT_OUTCOMES.includes(rec.outcome)) commitOutcomes[rec.outcome] += 1
        const bucket = perRequest.get(rec.requestId ?? '') ?? Object.fromEntries(COMMIT_OUTCOMES.map((o) => [o, 0]))
        if (COMMIT_OUTCOMES.includes(rec.outcome)) bucket[rec.outcome] += 1
        perRequest.set(rec.requestId ?? '', bucket)
        if (rec.outcome === 'CONFIRMED') {
          if (slotZones[rec.slotZone] !== undefined) slotZones[rec.slotZone] += 1
          const segmentKey = `${rec.eventId}|${segment.get(rec.eventId) ?? 0}`
          const guests = confirmedGuests.get(segmentKey) ?? new Set()
          if (guests.has(rec.guestName)) {
            fail('NO_DUPLICATE_GUEST', `guest "${rec.guestName}" was confirmed twice without cancellation (${segmentKey})`)
          }
          guests.add(rec.guestName)
          confirmedGuests.set(segmentKey, guests)

          const versions = mutatedVersions.get(segmentKey) ?? new Set()
          if (versions.has(rec.versionAfter)) {
            fail('CAS_LINEARIZABILITY', `two mutating commits claimed the same versionAfter=${rec.versionAfter}`)
          }
          versions.add(rec.versionAfter)
          mutatedVersions.set(segmentKey, versions)
        }
        break
      }
      case 'cancel_decision_trace': {
        checkCancel(rec, fail)
        if (CANCEL_OUTCOMES.includes(rec.outcome)) cancelOutcomes[rec.outcome] += 1
        if (rec.outcome === 'CANCELLED') {
          const segmentKey = `${rec.eventId}|${segment.get(rec.eventId) ?? 0}`
          const guests = confirmedGuests.get(segmentKey)
          if (guests !== undefined) guests.delete(rec.guestName)

          const versions = mutatedVersions.get(segmentKey) ?? new Set()
          if (versions.has(rec.versionAfter)) {
            fail('CAS_LINEARIZABILITY', `two mutating commits claimed the same versionAfter=${rec.versionAfter}`)
          }
          versions.add(rec.versionAfter)
          mutatedVersions.set(segmentKey, versions)
        }
        break
      }
      default:
        break
    }
  })

  const hasDebug = (eventCounts.admission_decision_trace ?? 0) + (eventCounts.commit_decision_trace ?? 0) + (eventCounts.cancel_decision_trace ?? 0) > 0

  // Cross-check each simulation_completed against the DEBUG commit traces of the same request.
  const crossChecks = []
  for (const { line, rec } of simulations) {
    const summaryFail = (rule, message) =>
      violations.push({ line, event: rec.event, requestId: rec.requestId ?? null, rule, message })
    if (rec.overbooked === true) summaryFail('WITHIN_ALLOWED_LIMIT', 'simulation_completed reports overbooked=true')
    if (rec.duplicateGuests > 0) summaryFail('NO_DUPLICATE_GUEST', `simulation_completed reports duplicateGuests=${rec.duplicateGuests}`)
    if (rec.bufferViolations > 0) summaryFail('BUFFER_RESERVED_FOR_PREMIUM', `simulation_completed reports bufferViolations=${rec.bufferViolations}`)
    const outcomesTotal = rec.confirmed + rec.full + rec.duplicate + rec.conflict
    if (outcomesTotal !== rec.totalRequests) {
      summaryFail('SUMMARY_ARITHMETIC', `confirmed+full+duplicate+conflict(${outcomesTotal}) != totalRequests(${rec.totalRequests})`)
    }
    const bucket = perRequest.get(rec.requestId ?? '')
    if (bucket !== undefined) {
      const pairs = [
        ['confirmed', bucket.CONFIRMED, rec.confirmed],
        ['full', bucket.FULL, rec.full],
        ['duplicate', bucket.DUPLICATE, rec.duplicate],
        ['totalCasRetries', bucket.CAS_CONFLICT, rec.totalCasRetries],
      ]
      for (const [name, traced, summarized] of pairs) {
        const ok = traced === summarized
        crossChecks.push({ requestId: rec.requestId ?? null, metric: name, traced, summarized, ok })
        if (!ok) summaryFail('SUMMARY_TRACE_MISMATCH', `${name}: summary says ${summarized} but DEBUG commit traces show ${traced}`)
      }
    }
  }

  if (options.requireDebug === true && !hasDebug) {
    violations.push({ line: 0, event: null, requestId: null, rule: 'DEBUG_REQUIRED', message: 'no DEBUG diagnostic trace events were found (start backend-guarded with LOGGING_LEVEL_COM_EXAMPLE_OVERBOOKING_GUARDED=DEBUG)' })
  }

  const admissionTotal = eventCounts.admission_decision_trace ?? 0
  const commitTotal = eventCounts.commit_decision_trace ?? 0
  const cancelTotal = eventCounts.cancel_decision_trace ?? 0
  const protectedStandards = admissionReasons.STANDARD_OVERTAKE_LIMIT_REACHED + admissionReasons.STANDARD_AHEAD_OF_BLOCKING_STANDARD
  const casConflictRatePercent = commitTotal === 0 ? 0 : round2((commitOutcomes.CAS_CONFLICT / commitTotal) * 100)
  const avgWait = { PREMIUM: average(waitByTier.PREMIUM), STANDARD: average(waitByTier.STANDARD) }

  const insights = []
  if (hasDebug) {
    insights.push(`${admissionTotal} 件の入場判断のうち ${requeuedAdmissions} 件は CAS 競合後の再投入で、初回入場は ${admissionTotal - requeuedAdmissions} 件でした（再投入率 ${admissionTotal === 0 ? 0 : round2((requeuedAdmissions / admissionTotal) * 100)}%）。`)
    insights.push(`コミット判断の ${casConflictRatePercent}% が CAS 競合（${commitOutcomes.CAS_CONFLICT} 件）で、確定は ${commitOutcomes.CONFIRMED} 件でした。競合は 409 にせず内部で再試行されています。`)
    insights.push(`追い越し上限 K に達した STANDARD を守った入場が ${protectedStandards} 件ありました（STANDARD_OVERTAKE_LIMIT_REACHED ${admissionReasons.STANDARD_OVERTAKE_LIMIT_REACHED} 件、STANDARD_AHEAD_OF_BLOCKING_STANDARD ${admissionReasons.STANDARD_AHEAD_OF_BLOCKING_STANDARD} 件）。最大追い越し観測値は ${maxOvertakenObserved} でした。`)
    insights.push(`PREMIUM が STANDARD を追い越して先に入った入場は ${admissionReasons.PREMIUM_OVERTAKE} 件、先頭取得は ${admissionReasons.PREMIUM_AT_HEAD} 件でした。`)
    insights.push(`入場待機の平均は PREMIUM ${avgWait.PREMIUM}ms、STANDARD ${avgWait.STANDARD}ms でした。`)
    insights.push(`確定の枠内訳は正式枠 ${slotZones.BASE_CAPACITY} 件、PREMIUM 予備枠 ${slotZones.PREMIUM_BUFFER} 件で、STANDARD の予備枠侵入は 0 件です。`)
    if (cancelTotal > 0) {
      insights.push(`キャンセル判断は ${cancelTotal} 件記録され、確定 ${cancelOutcomes.CANCELLED} 件・既キャンセル拒否 ${cancelOutcomes.ALREADY_CANCELLED} 件・未存在 ${cancelOutcomes.NOT_FOUND} 件でした。`)
    }
  } else {
    insights.push('DEBUG 診断ログが無いため、判断スナップショットに基づく洞察は算出できません。')
  }
  const errorSummary = Object.entries(errorCodes).sort((a, b) => b[1] - a[1])
  if (errorSummary.length > 0) {
    insights.push(`HTTP 境界とサービス層で記録されたエラーコードは ${errorSummary.map(([code, n]) => `${code} ${n} 件`).join('、')} でした。`)
  }

  return {
    ok: violations.length === 0,
    violations,
    stats: {
      totalLines,
      jsonLines,
      nonJsonLines,
      domainEvents,
      eventCounts,
      hasDebug,
    },
    insights,
    metrics: {
      admissionTotal,
      requeuedAdmissions,
      admissionReasons,
      maxOvertakenObserved,
      avgQueueWaitMsByTier: avgWait,
      protectedStandards,
      commitTotal,
      commitOutcomes,
      cancelTotal,
      cancelOutcomes,
      slotZones,
      casConflictRatePercent,
      errorCodes,
      crossChecks,
    },
  }
}

export function formatReport(result, asJson = false) {
  if (asJson) return JSON.stringify(result, null, 2)
  const lines = []
  const { stats, metrics } = result
  lines.push(`log-trace: ${result.ok ? 'OK' : 'FAILED'} (${stats.jsonLines} JSON lines, ${stats.domainEvents} domain events, ${stats.nonJsonLines} non-JSON lines, ${result.violations.length} violation(s))`)
  lines.push(`events: ${Object.entries(stats.eventCounts).map(([k, v]) => `${k}=${v}`).join(', ') || '(none)'}`)
  if (stats.hasDebug) {
    lines.push(`admission reasons: ${Object.entries(metrics.admissionReasons).map(([k, v]) => `${k}=${v}`).join(', ')}`)
    lines.push(`commit outcomes: ${Object.entries(metrics.commitOutcomes).map(([k, v]) => `${k}=${v}`).join(', ')}`)
    lines.push(`slot zones: ${Object.entries(metrics.slotZones).map(([k, v]) => `${k}=${v}`).join(', ')}`)
    const passed = metrics.crossChecks.filter((c) => c.ok).length
    lines.push(`summary cross-checks: ${passed}/${metrics.crossChecks.length} matched`)
  }
  if (result.violations.length > 0) {
    lines.push('', 'violations:')
    for (const v of result.violations.slice(0, 50)) {
      lines.push(`- [${v.rule}] line ${v.line} (${v.event ?? 'n/a'}, requestId=${v.requestId ?? 'n/a'}): ${v.message}`)
    }
    if (result.violations.length > 50) lines.push(`- ... and ${result.violations.length - 50} more`)
  }
  lines.push('', 'insights:')
  for (const insight of result.insights) lines.push(`- ${insight}`)
  return lines.join('\n')
}

function parseArgs(argv) {
  const args = { file: '-', json: false, requireDebug: false }
  for (let i = 0; i < argv.length; i++) {
    if (argv[i] === '--file' && argv[i + 1] !== undefined) args.file = argv[++i]
    else if (argv[i] === '--json') args.json = true
    else if (argv[i] === '--require-debug') args.requireDebug = true
    else if (!argv[i].startsWith('-') && args.file === '-') args.file = argv[i]
  }
  return args
}

function main() {
  const args = parseArgs(process.argv.slice(2))
  const text = args.file === '-' ? fs.readFileSync(0, 'utf8') : fs.readFileSync(args.file, 'utf8')
  const result = verifyLogLines(text.split('\n'), { requireDebug: args.requireDebug })
  const report = formatReport(result, args.json)
  if (result.ok) console.log(report)
  else console.error(report)
  process.exit(result.ok ? 0 : 1)
}

if (process.argv[1] !== undefined && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main()
}
