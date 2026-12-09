export type BackendTarget = 'naive' | 'guarded';

export type ViewMode = 'compare' | 'naive' | 'guarded';

export type EventStatusKind = 'normal' | 'full' | 'overbooked';

export interface BackendMeta {
  readonly target: BackendTarget;
  readonly label: string;
  readonly shortLabel: string;
  readonly port: number;
  readonly basePath: string;
  readonly mechanism: string;
  readonly guardSummary: string;
  readonly startCommand: string;
}

export interface ReservationItem {
  readonly id: number;
  readonly eventId: number;
  readonly guestName: string;
  readonly createdAt: string;
}

export interface EventDetail {
  readonly id: number;
  readonly name: string;
  readonly capacity: number;
  readonly overbookingLimit: number;
  readonly maxAllowed: number;
  readonly reservedCount: number;
  readonly actualReservationCount: number;
  readonly version: number;
  readonly overbooked: boolean;
  readonly countConsistent: boolean;
  readonly reservations: readonly ReservationItem[];
}

export interface ReservationConfirmation {
  readonly id: number;
  readonly eventId: number;
  readonly guestName: string;
  readonly createdAt: string;
  readonly reservedCount: number;
  readonly version: number;
}

export interface ProblemDetailInfo {
  readonly status: number;
  readonly title: string;
  readonly detail: string;
  readonly type: string;
  readonly errorCode: string | null;
}

export interface BurstAttemptTiming {
  readonly requestIndex: number;
  readonly startedAtMs: number;
  readonly finishedAtMs: number;
  readonly durationMs: number;
}

export type BurstAttemptResult =
  | (BurstAttemptTiming & {
      readonly kind: 'confirmed';
      readonly guestName: string;
      readonly status: number;
      readonly reservation: ReservationConfirmation;
    })
  | (BurstAttemptTiming & {
      readonly kind: 'conflict';
      readonly guestName: string;
      readonly status: number;
      readonly problem: ProblemDetailInfo;
    })
  | (BurstAttemptTiming & {
      readonly kind: 'error';
      readonly guestName: string;
      readonly status: number | null;
      readonly message: string;
    });

export interface BurstSummary {
  readonly startedAt: string;
  readonly total: number;
  readonly confirmed: number;
  readonly conflicts: number;
  readonly lockConflicts: number;
  readonly capacityConflicts: number;
  readonly otherConflicts: number;
  readonly errors: number;
  readonly totalDurationMs: number;
  readonly sampleProblem: ProblemDetailInfo | null;
  readonly attempts: readonly BurstAttemptResult[];
}

export const DEFAULT_EVENT_ID = 1;

export const BACKENDS = {
  naive: {
    target: 'naive',
    label: 'ガードなし (backend-naive)',
    shortLabel: 'ガードなし (8081)',
    port: 8081,
    basePath: '/api/naive',
    mechanism: 'TOCTOU / ロックなし',
    guardSummary: '参照→50ms待機→非原子更新のため、同時リクエストが上限判定をすり抜けます。',
    startCommand: 'mise run dev:naive',
  },
  guarded: {
    target: 'guarded',
    label: 'ガードあり (backend-guarded)',
    shortLabel: 'ガードあり (8082)',
    port: 8082,
    basePath: '/api/guarded',
    mechanism: 'JdbcClient 楽観ロック (CAS)',
    guardSummary: 'version と reserved_count < maxAllowed の原子更新で上限を死守し、競合・満席時は RFC 9457 (409) を返します。',
    startCommand: 'mise run dev:guarded',
  },
} as const satisfies Record<BackendTarget, BackendMeta>;

export function isViewMode(value: unknown): value is ViewMode {
  return value === 'compare' || value === 'naive' || value === 'guarded';
}

export function visibleTargetsForMode(mode: ViewMode): readonly BackendTarget[] {
  switch (mode) {
    case 'compare':
      return ['naive', 'guarded'];
    case 'naive':
      return ['naive'];
    case 'guarded':
      return ['guarded'];
    default: {
      const _exhaustive: never = mode;
      return _exhaustive;
    }
  }
}

export function deriveEventStatus(event: EventDetail): EventStatusKind {
  const effectiveCount = Math.max(event.reservedCount, event.actualReservationCount);
  if (event.overbooked || effectiveCount > event.maxAllowed) {
    return 'overbooked';
  }
  if (effectiveCount >= event.maxAllowed) {
    return 'full';
  }
  return 'normal';
}

export function computeOverflowCount(event: EventDetail): number {
  const effectiveCount = Math.max(event.reservedCount, event.actualReservationCount);
  return Math.max(effectiveCount - event.maxAllowed, 0);
}

export function roundMs(value: number): number {
  if (!Number.isFinite(value) || value <= 0) {
    return 0;
  }
  return Math.round(value * 10) / 10;
}

export function summarizeBurst(
  startedAt: string,
  attempts: readonly BurstAttemptResult[],
): BurstSummary {
  let confirmed = 0;
  let conflicts = 0;
  let lockConflicts = 0;
  let capacityConflicts = 0;
  let otherConflicts = 0;
  let errors = 0;
  let totalDurationMs = 0;
  let sampleProblem: ProblemDetailInfo | null = null;

  for (const attempt of attempts) {
    if (attempt.finishedAtMs > totalDurationMs) {
      totalDurationMs = attempt.finishedAtMs;
    }

    switch (attempt.kind) {
      case 'confirmed':
        confirmed += 1;
        break;
      case 'conflict':
        conflicts += 1;
        if (attempt.problem.errorCode === 'OPTIMISTIC_LOCK_CONFLICT') {
          lockConflicts += 1;
        } else if (attempt.problem.errorCode === 'EVENT_CAPACITY_EXCEEDED') {
          capacityConflicts += 1;
        } else {
          otherConflicts += 1;
        }
        if (sampleProblem === null) {
          sampleProblem = attempt.problem;
        }
        break;
      case 'error':
        errors += 1;
        break;
      default: {
        const _exhaustive: never = attempt;
        return _exhaustive;
      }
    }
  }

  return {
    startedAt,
    total: attempts.length,
    confirmed,
    conflicts,
    lockConflicts,
    capacityConflicts,
    otherConflicts,
    errors,
    totalDurationMs: roundMs(totalDurationMs),
    sampleProblem,
    attempts,
  };
}

export function formatTimestamp(isoString: string): string {
  const parsed = new Date(isoString);
  if (Number.isNaN(parsed.getTime())) {
    return isoString;
  }
  return new Intl.DateTimeFormat('ja-JP', {
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    fractionalSecondDigits: 3,
  }).format(parsed);
}
