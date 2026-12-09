import { describe, expect, it } from 'vitest';
import { buildLabNarrative } from './narrative';
import type { BurstSummary, EventDetail } from './overbooking';

function makeEvent(overrides: Partial<EventDetail> = {}): EventDetail {
  return {
    id: 1,
    name: 'Overbooking Policy Workshop',
    capacity: 5,
    overbookingLimit: 1,
    maxAllowed: 6,
    reservedCount: 0,
    actualReservationCount: 0,
    version: 0,
    overbooked: false,
    countConsistent: true,
    reservations: [],
    ...overrides,
  };
}

function makeBurst(overrides: Partial<BurstSummary> = {}): BurstSummary {
  return {
    startedAt: '2026-12-09T01:00:00.000Z',
    total: 10,
    confirmed: 5,
    conflicts: 5,
    lockConflicts: 5,
    capacityConflicts: 0,
    otherConflicts: 0,
    errors: 0,
    totalDurationMs: 62.4,
    sampleProblem: null,
    attempts: [],
    ...overrides,
  };
}

describe('buildLabNarrative', () => {
  it('returns idle hypothesis before any burst or reservation', () => {
    const narrative = buildLabNarrative({
      viewMode: 'compare',
      naiveEvent: makeEvent(),
      guardedEvent: makeEvent(),
      naiveBurst: null,
      guardedBurst: null,
    });

    expect(narrative.phase).toBe('idle');
    expect(narrative.specs).toEqual(['OverbookingBug.tla', 'OverbookingSafe.tla']);
    expect(narrative.diagnosis).toContain('OverbookingBug.tla');
    expect(narrative.diagnosis).toContain('OverbookingSafe.tla');
    expect(narrative.action).toEqual({ kind: 'none', badgeLabel: null });
  });

  it('returns diverged diagnosis with retry CTA when guarded still has remaining capacity', () => {
    const narrative = buildLabNarrative({
      viewMode: 'compare',
      naiveEvent: makeEvent({
        reservedCount: 10,
        actualReservationCount: 10,
        overbooked: true,
      }),
      guardedEvent: makeEvent({
        reservedCount: 5,
        actualReservationCount: 5,
        version: 5,
      }),
      naiveBurst: makeBurst({
        confirmed: 10,
        conflicts: 0,
        lockConflicts: 0,
        totalDurationMs: 68.2,
      }),
      guardedBurst: makeBurst({
        confirmed: 5,
        conflicts: 5,
        lockConflicts: 5,
        capacityConflicts: 0,
        totalDurationMs: 18.5,
      }),
    });

    expect(narrative.phase).toBe('diverged');
    expect(narrative.headline).toContain('+4');
    expect(narrative.diagnosis).toContain('10 件');
    expect(narrative.diagnosis).toContain('68ms');
    expect(narrative.diagnosis).toContain('v0 → v5');
    expect(narrative.diagnosis).toContain('OPTIMISTIC_LOCK_CONFLICT 5 件');
    expect(narrative.action).toMatchObject({
      kind: 'retry-guarded',
      label: '競合リトライを再現（8082 の残り枠を埋める）',
    });
  });

  it('offers probe-full CTA when guarded is full without having seen EVENT_CAPACITY_EXCEEDED yet', () => {
    const narrative = buildLabNarrative({
      viewMode: 'compare',
      naiveEvent: makeEvent({
        reservedCount: 10,
        actualReservationCount: 10,
        overbooked: true,
      }),
      guardedEvent: makeEvent({
        reservedCount: 6,
        actualReservationCount: 6,
        version: 6,
      }),
      naiveBurst: makeBurst({ confirmed: 10, conflicts: 0, lockConflicts: 0 }),
      guardedBurst: makeBurst({
        confirmed: 6,
        conflicts: 4,
        lockConflicts: 4,
        capacityConflicts: 0,
      }),
      guardedObservedCapacityConflict: false,
    });

    expect(narrative.phase).toBe('diverged');
    expect(narrative.action).toMatchObject({
      kind: 'probe-full-guarded',
      label: '満席状態へもう 1 波送信（EVENT_CAPACITY_EXCEEDED を確認）',
    });
  });

  it('shows verified badge when guarded reached capacity and observed EVENT_CAPACITY_EXCEEDED', () => {
    const narrative = buildLabNarrative({
      viewMode: 'compare',
      naiveEvent: makeEvent({
        reservedCount: 10,
        actualReservationCount: 10,
        overbooked: true,
      }),
      guardedEvent: makeEvent({
        reservedCount: 6,
        actualReservationCount: 6,
        version: 6,
      }),
      naiveBurst: makeBurst({ confirmed: 10, conflicts: 0, lockConflicts: 0 }),
      guardedBurst: makeBurst({
        confirmed: 1,
        conflicts: 3,
        lockConflicts: 1,
        capacityConflicts: 2,
      }),
      guardedObservedCapacityConflict: true,
    });

    expect(narrative.phase).toBe('diverged');
    expect(narrative.action).toEqual({
      kind: 'none',
      badgeLabel: '2 種の 409 ガードを両方確認済み',
    });
  });

  it('returns single-phase diagnosis tailored to naive or guarded when only one backend ran', () => {
    const naiveSingle = buildLabNarrative({
      viewMode: 'naive',
      naiveEvent: makeEvent({
        reservedCount: 9,
        actualReservationCount: 9,
        overbooked: true,
      }),
      guardedEvent: null,
      naiveBurst: makeBurst({
        confirmed: 9,
        conflicts: 1,
        lockConflicts: 0,
        otherConflicts: 1,
        totalDurationMs: 74,
      }),
      guardedBurst: null,
    });

    expect(naiveSingle.phase).toBe('single');
    if (naiveSingle.phase === 'single') {
      expect(naiveSingle.target).toBe('naive');
      expect(naiveSingle.tone).toBe('danger');
      expect(naiveSingle.headline).toContain('+3');
    }

    const guardedSingle = buildLabNarrative({
      viewMode: 'compare',
      naiveEvent: makeEvent(),
      guardedEvent: makeEvent({
        reservedCount: 4,
        actualReservationCount: 4,
        version: 4,
      }),
      naiveBurst: null,
      guardedBurst: makeBurst({
        confirmed: 4,
        conflicts: 6,
        lockConflicts: 6,
      }),
    });

    expect(guardedSingle.phase).toBe('single');
    if (guardedSingle.phase === 'single') {
      expect(guardedSingle.target).toBe('guarded');
      expect(guardedSingle.tone).toBe('safe');
      expect(guardedSingle.action.kind).toBe('retry-guarded');
    }
  });
});
