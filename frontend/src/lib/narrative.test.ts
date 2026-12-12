import { describe, expect, it } from 'vitest';
import { buildLabNarrative } from './narrative';
import type { DoubleSubmitSummary, EventDetail, SimulationResult } from './overbooking';

function makeEvent(overrides: Partial<EventDetail> = {}): EventDetail {
  return {
    id: 1,
    name: 'Overbooking Policy Workshop',
    capacity: 100,
    overbookingLimit: 10,
    maxAllowed: 110,
    reservedCount: 0,
    actualReservationCount: 0,
    version: 0,
    overbooked: false,
    countConsistent: true,
    standardConfirmedCount: 0,
    premiumConfirmedCount: 0,
    duplicateGuestCount: 0,
    bufferViolationsCount: 0,
    reservations: [],
    ...overrides,
  };
}

function makeSimulation(
  event: EventDetail,
  overrides: Partial<SimulationResult> = {},
): SimulationResult {
  return {
    eventId: 1,
    totalRequests: 200,
    premiumRequests: 10,
    standardRequests: 190,
    duplicatePairs: 10,
    totalDurationMs: 128.72,
    maxOvertakesObserved: 3,
    totalCasRetries: 208,
    premiumSummary: {
      total: 10,
      confirmed: 10,
      duplicateRejected: 0,
      capacityRejected: 0,
      conflictRejected: 0,
      avgWaitMs: 67.6,
    },
    standardSummary: {
      total: 190,
      confirmed: 91,
      duplicateRejected: 10,
      capacityRejected: 89,
      conflictRejected: 0,
      avgWaitMs: 90.81,
    },
    event,
    attempts: [],
    ...overrides,
  };
}

function makeDoubleSubmit(overrides: Partial<DoubleSubmitSummary> = {}): DoubleSubmitSummary {
  return {
    guestName: 'DoubleSubmit-Alice',
    tier: 'STANDARD',
    confirmed: 1,
    duplicates: 1,
    otherConflicts: 0,
    errors: 0,
    sampleProblem: null,
    ...overrides,
  };
}

describe('buildLabNarrative v2', () => {
  it('returns idle phase before any simulation, double-submit, or manual booking', () => {
    const narrative = buildLabNarrative({
      viewMode: 'compare',
      naiveEvent: makeEvent(),
      guardedEvent: makeEvent(),
      naiveSimulation: null,
      guardedSimulation: null,
      naiveDoubleSubmit: null,
      guardedDoubleSubmit: null,
    });

    expect(narrative.phase).toBe('idle');
    expect(narrative.specs).toEqual(['OverbookingBug.tla', 'OverbookingSafe.tla']);
    expect(narrative.action).toEqual({ kind: 'none', badgeLabel: null });
  });

  it('produces v2 diverged compare headline with PREMIUM buffer CTA when guarded is at 101 / 110', () => {
    const naiveEvent = makeEvent({
      reservedCount: 200,
      actualReservationCount: 200,
      overbooked: true,
      premiumConfirmedCount: 10,
      standardConfirmedCount: 190,
      duplicateGuestCount: 10,
      bufferViolationsCount: 95,
    });
    const guardedEvent = makeEvent({
      reservedCount: 101,
      actualReservationCount: 101,
      version: 101,
      premiumConfirmedCount: 10,
      standardConfirmedCount: 91,
    });

    const narrative = buildLabNarrative({
      viewMode: 'compare',
      naiveEvent,
      guardedEvent,
      naiveSimulation: makeSimulation(naiveEvent, {
        maxOvertakesObserved: 0,
        totalCasRetries: 0,
      }),
      guardedSimulation: makeSimulation(guardedEvent),
      naiveDoubleSubmit: null,
      guardedDoubleSubmit: null,
    });

    expect(narrative.phase).toBe('diverged');
    expect(narrative.headline).toBe(
      '8081 は +90 件超過・重複 10 名・予備枠侵入 95 件 · 8082 は 101 / 110 で全不変条件を維持',
    );
    expect(narrative.diagnosis).toContain('最大追い越し 3 / 3');
    expect(narrative.diagnosis).toContain('CAS リトライ 208 回');
    expect(narrative.action).toEqual({
      kind: 'book-premium-buffer',
      label: '予備枠へ PREMIUM 1件',
    });
  });

  it('shows verified badge without buffer CTA once guarded reaches maxAllowed (110 / 110)', () => {
    const naiveEvent = makeEvent({
      reservedCount: 200,
      actualReservationCount: 200,
      overbooked: true,
      duplicateGuestCount: 10,
      bufferViolationsCount: 95,
    });
    const guardedEvent = makeEvent({
      reservedCount: 110,
      actualReservationCount: 110,
      version: 110,
      premiumConfirmedCount: 10,
      standardConfirmedCount: 100,
    });

    const narrative = buildLabNarrative({
      viewMode: 'compare',
      naiveEvent,
      guardedEvent,
      naiveSimulation: makeSimulation(naiveEvent),
      guardedSimulation: makeSimulation(guardedEvent),
      naiveDoubleSubmit: null,
      guardedDoubleSubmit: null,
    });

    expect(narrative.phase).toBe('diverged');
    expect(narrative.action).toEqual({
      kind: 'none',
      badgeLabel: '上限 110 到達 · 全不変条件を維持',
    });
  });

  it('reports double-submit divergence even when reservedCount stays below maxAllowed', () => {
    const naiveEvent = makeEvent({
      reservedCount: 2,
      actualReservationCount: 2,
      standardConfirmedCount: 2,
      duplicateGuestCount: 1,
    });
    const guardedEvent = makeEvent({
      reservedCount: 1,
      actualReservationCount: 1,
      version: 1,
      standardConfirmedCount: 1,
      duplicateGuestCount: 0,
    });

    const narrative = buildLabNarrative({
      viewMode: 'compare',
      naiveEvent,
      guardedEvent,
      naiveSimulation: null,
      guardedSimulation: null,
      naiveDoubleSubmit: makeDoubleSubmit({ confirmed: 2, duplicates: 0 }),
      guardedDoubleSubmit: makeDoubleSubmit({ confirmed: 1, duplicates: 1 }),
    });

    expect(narrative.phase).toBe('diverged');
    expect(narrative.headline).toBe(
      '8081 は 重複 1 名 · 8082 は 1 / 110 で全不変条件を維持',
    );
    expect(narrative.diagnosis).toContain('同名2並列');
    expect(narrative.action).toEqual({ kind: 'none', badgeLabel: null });
  });

  it('returns single-mode narratives for naive violated and guarded safe states', () => {
    const naiveEvent = makeEvent({
      reservedCount: 140,
      actualReservationCount: 140,
      overbooked: true,
      duplicateGuestCount: 4,
      bufferViolationsCount: 38,
    });
    const naiveSingle = buildLabNarrative({
      viewMode: 'naive',
      naiveEvent,
      guardedEvent: null,
      naiveSimulation: makeSimulation(naiveEvent),
      guardedSimulation: null,
      naiveDoubleSubmit: null,
      guardedDoubleSubmit: null,
    });

    expect(naiveSingle.phase).toBe('single');
    if (naiveSingle.phase === 'single') {
      expect(naiveSingle.target).toBe('naive');
      expect(naiveSingle.tone).toBe('danger');
      expect(naiveSingle.headline).toContain('+30 件超過');
    }

    const guardedEvent = makeEvent({
      reservedCount: 104,
      actualReservationCount: 104,
      version: 104,
      premiumConfirmedCount: 10,
      standardConfirmedCount: 94,
    });
    const guardedSingle = buildLabNarrative({
      viewMode: 'guarded',
      naiveEvent: null,
      guardedEvent,
      naiveSimulation: null,
      guardedSimulation: makeSimulation(guardedEvent),
      naiveDoubleSubmit: null,
      guardedDoubleSubmit: null,
    });

    expect(guardedSingle.phase).toBe('single');
    if (guardedSingle.phase === 'single') {
      expect(guardedSingle.target).toBe('guarded');
      expect(guardedSingle.tone).toBe('safe');
      expect(guardedSingle.action).toEqual({
        kind: 'book-premium-buffer',
        label: '予備枠へ PREMIUM 1件',
      });
    }
  });
});
