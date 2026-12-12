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

const cancelTrace = (overrides = {}) =>
  j({
    ...base,
    httpPath: '/api/events/1/reservations/1/cancel',
    level: 'DEBUG',
    event: 'cancel_decision_trace',
    eventId: 1,
    reservationId: 1,
    guestName: 'g1',
    tier: 'STANDARD',
    outcome: 'CANCELLED',
    reservedCountBefore: 1,
    reservedCountAfter: 0,
    versionBefore: 1,
    versionAfter: 2,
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

test('requireDebug fails when only production events exist', () => {
  const info = j({ ...base, level: 'INFO', event: 'event_reset', eventId: 1 })
  assert.equal(verifyLogLines([info]).ok, true)
  assert.deepEqual(rules(verifyLogLines([info], { requireDebug: true })), ['DEBUG_REQUIRED'])
})

test('cancellation allows slot reuse, same-guest rebooking, and double-cancel rejection', () => {
  const lines = [
    commit({ guestName: 'alice', reservedCountBefore: 0, reservedCountAfter: 1, versionBefore: 0, versionAfter: 1 }),
    cancelTrace({ guestName: 'alice', reservedCountBefore: 1, reservedCountAfter: 0, versionBefore: 1, versionAfter: 2 }),
    cancelTrace({ guestName: 'alice', outcome: 'ALREADY_CANCELLED', reservedCountBefore: 0, reservedCountAfter: 0, versionBefore: 2, versionAfter: 2, errorCode: 'RESERVATION_ALREADY_CANCELLED' }),
    cancelTrace({ reservationId: 99, guestName: 'NONE', tier: 'NONE', outcome: 'NOT_FOUND', reservedCountBefore: 0, reservedCountAfter: 0, versionBefore: 2, versionAfter: 2, errorCode: 'RESERVATION_NOT_FOUND' }),
    commit({ guestName: 'alice', reservedCountBefore: 0, reservedCountAfter: 1, versionBefore: 2, versionAfter: 3 }),
    j({ ...base, level: 'INFO', event: 'reservation_cancelled', eventId: 1, reservationId: 1, guestName: 'alice', tier: 'STANDARD', outcome: 'CANCELLED', reservedCount: 0, version: 2, casRetries: 0 }),
    j({ ...base, level: 'WARN', event: 'reservation_cancel_rejected', eventId: 1, reservationId: 1, outcome: 'ALREADY_CANCELLED', errorCode: 'RESERVATION_ALREADY_CANCELLED', messageKey: 'error.overbooking.reservation_already_cancelled', httpStatus: 409, casRetries: 0 }),
  ]
  const result = verifyLogLines(lines, { requireDebug: true })
  assert.equal(result.ok, true, JSON.stringify(result.violations))
  assert.equal(result.metrics.cancelTotal, 3)
  assert.equal(result.metrics.cancelOutcomes.CANCELLED, 1)
  assert.equal(result.metrics.cancelOutcomes.ALREADY_CANCELLED, 1)
  assert.equal(result.metrics.cancelOutcomes.NOT_FOUND, 1)
})

test('cancel underflow and mismatched error codes are detected', () => {
  const result = verifyLogLines([
    cancelTrace({ reservedCountBefore: 0, reservedCountAfter: -1, versionBefore: 1, versionAfter: 2 }),
    cancelTrace({ outcome: 'ALREADY_CANCELLED', reservedCountBefore: 1, reservedCountAfter: 1, versionBefore: 1, versionAfter: 1, errorCode: 'NONE' }),
  ])
  assert.deepEqual(rules(result), ['CANCEL_UNDERFLOW', 'ERROR_CODE_MISMATCH'])
})
