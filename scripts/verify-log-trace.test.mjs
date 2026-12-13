import assert from 'node:assert/strict'
import test from 'node:test'
import { formatReport, verifyLogLines } from './verify-log-trace.mjs'

const j = (obj) => JSON.stringify(obj)

const base = { '@timestamp': '2026-12-12T11:00:00+09:00', requestId: 'req-1', httpMethod: 'POST', httpPath: '/api/events/1/simulate' }

const admission = (overrides = {}) =>
  j({
    ...base,
    level: 'DEBUG',
    event: 'admission_decision_trace',
    eventId: 1,
    guestName: 'g1',
    tier: 'STANDARD',
    admissionReason: 'STANDARD_NO_PREMIUM_WAITING',
    requeued: false,
    selectedIndex: 0,
    queueDepthBefore: 3,
    waitingPremiumBefore: 0,
    waitingStandardBefore: 3,
    blockingStandardWaiting: false,
    overtakenCount: 0,
    overtakenByThisAdmission: 0,
    maxOvertakes: 3,
    activeCommitsAfter: 1,
    maxConcurrentCommits: 4,
    queueWaitMs: 5,
    ...overrides,
  })

const commit = (overrides = {}) =>
  j({
    ...base,
    level: 'DEBUG',
    event: 'commit_decision_trace',
    eventId: 1,
    guestName: 'g1',
    tier: 'STANDARD',
    outcome: 'CONFIRMED',
    slotZone: 'BASE_CAPACITY',
    capacity: 100,
    overbookingLimit: 10,
    tierLimit: 100,
    reservedCountBefore: 0,
    reservedCountAfter: 1,
    versionBefore: 0,
    versionAfter: 1,
    errorCode: 'NONE',
    ...overrides,
  })

const precheck = (overrides = {}) =>
  j({
    ...base,
    level: 'DEBUG',
    event: 'precheck_decision_trace',
    eventId: 1,
    guestName: 'g1',
    tier: 'STANDARD',
    outcome: 'PASS',
    capacity: 100,
    overbookingLimit: 10,
    tierLimit: 100,
    reservedCount: 0,
    version: 0,
    errorCode: 'NONE',
    ...overrides,
  })

const rules = (result) => result.violations.map((v) => v.rule)

test('valid INFO and DEBUG traces pass and produce insights', () => {
  const lines = [
    '{"@timestamp":"x","message":"Spring noise","level":"INFO"}',
    'OpenJDK 64-Bit Server VM warning: Sharing is only supported for boot loader classes',
    admission(),
    commit(),
    admission({ guestName: 'vip', tier: 'PREMIUM', admissionReason: 'PREMIUM_OVERTAKE', selectedIndex: 2, overtakenByThisAdmission: 2, waitingPremiumBefore: 1, waitingStandardBefore: 2, queueDepthBefore: 3, queueWaitMs: 1 }),
    commit({ guestName: 'vip', tier: 'PREMIUM', slotZone: 'PREMIUM_BUFFER', tierLimit: 110, reservedCountBefore: 100, reservedCountAfter: 101, versionBefore: 100, versionAfter: 101 }),
    commit({ guestName: 'late', outcome: 'FULL', slotZone: 'NONE', reservedCountBefore: 100, reservedCountAfter: 100, versionBefore: 101, versionAfter: 101, errorCode: 'EVENT_CAPACITY_EXCEEDED' }),
    commit({ guestName: 'racer', outcome: 'CAS_CONFLICT', slotZone: 'NONE', reservedCountBefore: 5, reservedCountAfter: 5, versionBefore: 5, versionAfter: 5 }),
  ]
  const result = verifyLogLines(lines, { requireDebug: true })
  assert.equal(result.ok, true, JSON.stringify(result.violations))
  assert.equal(result.stats.nonJsonLines, 1)
  assert.equal(result.stats.domainEvents, 6)
  assert.equal(result.metrics.admissionReasons.PREMIUM_OVERTAKE, 1)
  assert.equal(result.metrics.slotZones.PREMIUM_BUFFER, 1)
  assert.equal(result.metrics.commitOutcomes.CAS_CONFLICT, 1)
  assert.equal(result.metrics.avgQueueWaitMsByTier.PREMIUM, 1)
  assert.match(formatReport(result), /log-trace: OK/)
})

test('missing required field is a schema violation', () => {
  const broken = JSON.parse(commit())
  delete broken.slotZone
  const result = verifyLogLines([j(broken)])
  assert.deepEqual(rules(result), ['SCHEMA_MISSING_FIELD'])
})

test('diagnostic event logged above DEBUG is rejected', () => {
  const result = verifyLogLines([commit({ level: 'INFO' })])
  assert.deepEqual(rules(result), ['DIAGNOSTIC_LEVEL'])
})

test('STANDARD_NO_PREMIUM_WAITING while a PREMIUM waits is a fairness violation', () => {
  const result = verifyLogLines([admission({ waitingPremiumBefore: 1, waitingStandardBefore: 2, queueDepthBefore: 3 })])
  assert.deepEqual(rules(result), ['ADMISSION_REASON_MISMATCH'])
})

test('overtakenCount beyond maxOvertakes breaks BoundedOvertakes', () => {
  const result = verifyLogLines([admission({ overtakenCount: 4 })])
  assert.ok(rules(result).includes('BOUNDED_OVERTAKES'))
})

test('queue depth that does not add up is detected', () => {
  const result = verifyLogLines([admission({ queueDepthBefore: 9 })])
  assert.deepEqual(rules(result), ['QUEUE_DEPTH_MISMATCH'])
})

test('STANDARD entering the PREMIUM buffer breaks BufferReservedForPremium', () => {
  const result = verifyLogLines([
    commit({ tier: 'STANDARD', slotZone: 'PREMIUM_BUFFER', tierLimit: 110, reservedCountBefore: 100, reservedCountAfter: 101, versionBefore: 100, versionAfter: 101 }),
  ])
  assert.ok(rules(result).includes('BUFFER_RESERVED_FOR_PREMIUM'))
})

test('confirming beyond capacity+overbookingLimit breaks WithinAllowedLimit', () => {
  const result = verifyLogLines([
    commit({ tier: 'PREMIUM', slotZone: 'PREMIUM_BUFFER', tierLimit: 111, reservedCountBefore: 110, reservedCountAfter: 111, versionBefore: 110, versionAfter: 111 }),
  ])
  assert.ok(rules(result).includes('WITHIN_ALLOWED_LIMIT'))
})

test('non-atomic CAS transition (count jumps by 2) is detected', () => {
  const result = verifyLogLines([commit({ reservedCountAfter: 2 })])
  assert.ok(rules(result).includes('CAS_TRANSITION'))
})

test('same guest confirmed twice inside one burst breaks NoDuplicateGuest', () => {
  const result = verifyLogLines([
    commit({ guestName: 'dup', reservedCountBefore: 0, reservedCountAfter: 1 }),
    commit({ guestName: 'dup', reservedCountBefore: 1, reservedCountAfter: 2, versionBefore: 1, versionAfter: 2 }),
  ])
  assert.deepEqual(rules(result), ['NO_DUPLICATE_GUEST'])
})

test('two confirmed commits claiming the same slot break CAS linearizability', () => {
  const result = verifyLogLines([
    commit({ guestName: 'a' }),
    commit({ guestName: 'b' }),
  ])
  assert.deepEqual(rules(result), ['CAS_LINEARIZABILITY'])
})

test('event_reset starts a new slot segment so slot 1 may be reused', () => {
  const reset = j({ ...base, level: 'INFO', event: 'event_reset', eventId: 1 })
  const result = verifyLogLines([commit({ guestName: 'a' }), reset, commit({ guestName: 'b', requestId: 'req-2' })])
  assert.equal(result.ok, true, JSON.stringify(result.violations))
})

test('simulation summary must agree with the DEBUG commit traces', () => {
  const summary = j({
    ...base,
    level: 'INFO',
    event: 'simulation_completed',
    eventId: 1,
    totalRequests: 1,
    premiumRequests: 0,
    standardRequests: 1,
    confirmed: 2,
    full: 0,
    duplicate: 0,
    conflict: 0,
    maxOvertakes: 0,
    totalCasRetries: 0,
    totalDurationMs: 1,
    overbooked: false,
    duplicateGuests: 0,
    bufferViolations: 0,
  })
  const result = verifyLogLines([commit(), summary])
  assert.ok(rules(result).includes('SUMMARY_ARITHMETIC'))
  assert.ok(rules(result).includes('SUMMARY_TRACE_MISMATCH'))
})

test('early capacity check: FULL only at the tier limit, PASS only below it', () => {
  const ok = verifyLogLines([
    precheck(),
    precheck({ guestName: 'std-late', outcome: 'FULL', reservedCount: 100, version: 100, errorCode: 'EVENT_CAPACITY_EXCEEDED' }),
    precheck({ guestName: 'vip', tier: 'PREMIUM', tierLimit: 110, reservedCount: 100, version: 100 }),
  ])
  assert.equal(ok.ok, true, JSON.stringify(ok.violations))
  assert.deepEqual(ok.metrics.precheckOutcomes, { PASS: 2, FULL: 1 })

  assert.deepEqual(rules(verifyLogLines([precheck({ outcome: 'FULL', reservedCount: 99, errorCode: 'EVENT_CAPACITY_EXCEEDED' })])), ['TIER_LIMIT'])
  assert.deepEqual(rules(verifyLogLines([precheck({ reservedCount: 100 })])), ['TIER_LIMIT'])
  assert.deepEqual(rules(verifyLogLines([precheck({ tier: 'PREMIUM', tierLimit: 100 })])), ['TIER_LIMIT'])
  assert.deepEqual(rules(verifyLogLines([precheck({ outcome: 'FULL', reservedCount: 100, errorCode: 'NONE' })])), ['ERROR_CODE_MISMATCH'])
  assert.deepEqual(rules(verifyLogLines([precheck({ outcome: 'MAYBE' })])), ['UNKNOWN_PRECHECK_OUTCOME'])
})

test('simulation summary counts early FULL rejections from the precheck traces', () => {
  const summary = (full) =>
    j({
      ...base,
      level: 'INFO',
      event: 'simulation_completed',
      eventId: 1,
      totalRequests: 3,
      premiumRequests: 0,
      standardRequests: 3,
      confirmed: 1,
      full,
      duplicate: 0,
      conflict: 0,
      maxOvertakes: 0,
      totalCasRetries: 0,
      totalDurationMs: 1,
      overbooked: false,
      duplicateGuests: 0,
      bufferViolations: 0,
    })
  const lines = [
    precheck(),
    commit(),
    precheck({ guestName: 'g2', reservedCount: 99, version: 99 }),
    commit({ guestName: 'g2', outcome: 'FULL', slotZone: 'NONE', reservedCountBefore: 100, reservedCountAfter: 100, versionBefore: 100, versionAfter: 100, errorCode: 'EVENT_CAPACITY_EXCEEDED' }),
    precheck({ guestName: 'g3', outcome: 'FULL', reservedCount: 100, version: 100, errorCode: 'EVENT_CAPACITY_EXCEEDED' }),
  ]
  const matched = verifyLogLines([...lines, summary(2)])
  assert.equal(matched.ok, true, JSON.stringify(matched.violations))
  assert.ok(verifyLogLines([...lines, summary(1).replace('"confirmed":1', '"confirmed":2')]).violations.some((v) => v.rule === 'SUMMARY_TRACE_MISMATCH'))
})

test('requireDebug fails when only production events exist', () => {
  const info = j({ ...base, level: 'INFO', event: 'event_reset', eventId: 1 })
  assert.equal(verifyLogLines([info]).ok, true)
  assert.deepEqual(rules(verifyLogLines([info], { requireDebug: true })), ['DEBUG_REQUIRED'])
})
