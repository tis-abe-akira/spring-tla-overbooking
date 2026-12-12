export type BackendTarget = 'naive' | 'guarded';

export type ViewMode = 'compare' | 'naive' | 'guarded';

export type ApplicantTier = 'STANDARD' | 'PREMIUM';

export type SimulationOutcome = 'CONFIRMED' | 'FULL' | 'DUPLICATE' | 'CONFLICT' | 'ERROR';

export type EventStatusKind = 'normal' | 'full' | 'violated' | 'overbooked';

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
  readonly tier: ApplicantTier;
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
  readonly standardConfirmedCount: number;
  readonly premiumConfirmedCount: number;
  readonly duplicateGuestCount: number;
  readonly bufferViolationsCount: number;
  readonly reservations: readonly ReservationItem[];
}

export interface ReservationConfirmation {
  readonly id: number;
  readonly eventId: number;
  readonly guestName: string;
  readonly tier: ApplicantTier;
  readonly createdAt: string;
  readonly reservedCount: number;
  readonly version: number;
  readonly overtakenCount?: number;
  readonly casRetries?: number;
  readonly queueWaitMs?: number;
}

export interface ProblemDetailInfo {
  readonly status: number;
  readonly title: string;
  readonly detail: string;
  readonly type: string;
  readonly errorCode: string | null;
  readonly messageKey: string | null;
}

export interface TierSummary {
  readonly total: number;
  readonly confirmed: number;
  readonly duplicateRejected: number;
  readonly capacityRejected: number;
  readonly conflictRejected: number;
  readonly avgWaitMs: number;
}

export interface SimulationAttempt {
  readonly requestIndex: number;
  readonly guestName: string;
  readonly tier: ApplicantTier;
  readonly outcome: SimulationOutcome;
  readonly httpStatus: number;
  readonly errorCode: string | null;
  readonly reservationId: number | null;
  readonly overtakenCount: number;
  readonly casRetries: number;
  readonly queueWaitMs: number;
  readonly durationMs: number;
  readonly detail: string | null;
}

export interface SimulationRequestPayload {
  readonly totalRequests: number;
  readonly premiumRatioPercent: number;
  readonly duplicatePairs: number;
  readonly resetBeforeRun: boolean;
}

export interface SimulationResult {
  readonly eventId: number;
  readonly totalRequests: number;
  readonly premiumRequests: number;
  readonly standardRequests: number;
  readonly duplicatePairs: number;
  readonly totalDurationMs: number;
  readonly maxOvertakesObserved: number;
  readonly totalCasRetries: number;
  readonly premiumSummary: TierSummary;
  readonly standardSummary: TierSummary;
  readonly event: EventDetail;
  readonly attempts: readonly SimulationAttempt[];
}

export interface DoubleSubmitSummary {
  readonly guestName: string;
  readonly tier: ApplicantTier;
  readonly confirmed: number;
  readonly duplicates: number;
  readonly otherConflicts: number;
  readonly errors: number;
  readonly sampleProblem: ProblemDetailInfo | null;
}

export interface DuplicateGuestGroup {
  readonly guestName: string;
  readonly count: number;
  readonly tiers: readonly ApplicantTier[];
}

export interface BufferViolationEntry {
  readonly slotIndex: number;
  readonly reservation: ReservationItem;
}

export interface RejectionBreakdownRow {
  readonly code: string;
  readonly count: number;
  readonly sampleDetail: string | null;
}

export const DEFAULT_EVENT_ID = 1;

export const MAX_OVERTAKES_LIMIT = 3;

export const DEFAULT_DOUBLE_SUBMIT_GUEST = 'DoubleSubmit-Alice';

export const DEFAULT_SIMULATION_PAYLOAD: SimulationRequestPayload = {
  totalRequests: 200,
  premiumRatioPercent: 5,
  duplicatePairs: 10,
  resetBeforeRun: true,
};

export const BACKENDS = {
  naive: {
    target: 'naive',
    label: 'ガードなし (backend-naive)',
    shortLabel: 'ガードなし (8081)',
    port: 8081,
    basePath: '/api/naive',
    mechanism: 'TOCTOU / ロックなし · UNIQUE なし',
    guardSummary:
      '参照→待機→非原子更新のため上限 100+10 を突破し、STANDARD が予備枠へ侵入・UNIQUE 制約なしのため同名重複もそのまま確定します。',
    startCommand: 'mise run dev:naive',
  },
  guarded: {
    target: 'guarded',
    label: 'ガードあり (backend-guarded)',
    shortLabel: 'ガードあり (8082)',
    port: 8082,
    basePath: '/api/guarded',
    mechanism: 'K=3 優先ゲート + CAS + UNIQUE(event_id, guest_name)',
    guardSummary:
      '正式枠 100 + PREMIUM 予備枠 10 = 上限 110 を楽観ロック (CAS) で守り、追い越し上限 K=3 の優先制御と UNIQUE 制約で同名重複を RFC 9457 (409) で拒否します。',
    startCommand: 'mise run dev:guarded',
  },
} as const satisfies Record<BackendTarget, BackendMeta>;

export function isViewMode(value: unknown): value is ViewMode {
  return value === 'compare' || value === 'naive' || value === 'guarded';
}

export function isApplicantTier(value: unknown): value is ApplicantTier {
  return value === 'STANDARD' || value === 'PREMIUM';
}

export function isSimulationOutcome(value: unknown): value is SimulationOutcome {
  return (
    value === 'CONFIRMED' ||
    value === 'FULL' ||
    value === 'DUPLICATE' ||
    value === 'CONFLICT' ||
    value === 'ERROR'
  );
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

export function computeOverflowCount(event: EventDetail): number {
  const effectiveCount = Math.max(event.reservedCount, event.actualReservationCount);
  return Math.max(effectiveCount - event.maxAllowed, 0);
}

export function hasInvariantViolation(event: EventDetail): boolean {
  return (
    computeOverflowCount(event) > 0 ||
    event.overbooked ||
    event.duplicateGuestCount > 0 ||
    event.bufferViolationsCount > 0
  );
}

export function hasRemainingPremiumBuffer(event: EventDetail): boolean {
  return event.reservedCount >= event.capacity && event.reservedCount < event.maxAllowed;
}

export function deriveEventStatus(event: EventDetail): EventStatusKind {
  const effectiveCount = Math.max(event.reservedCount, event.actualReservationCount);
  if (event.overbooked || effectiveCount > event.maxAllowed) {
    return 'overbooked';
  }
  if (event.duplicateGuestCount > 0 || event.bufferViolationsCount > 0) {
    return 'violated';
  }
  if (effectiveCount >= event.maxAllowed) {
    return 'full';
  }
  return 'normal';
}

export function roundMs(value: number): number {
  if (!Number.isFinite(value) || value <= 0) {
    return 0;
  }
  return Math.round(value * 10) / 10;
}

export function findDuplicateGuests(
  reservations: readonly ReservationItem[],
): readonly DuplicateGuestGroup[] {
  const groups = new Map<
    string,
    { guestName: string; count: number; tiers: Set<ApplicantTier> }
  >();

  for (const reservation of reservations) {
    const trimmed = reservation.guestName.trim();
    const key = trimmed.toLowerCase();
    const existing = groups.get(key);
    if (existing !== undefined) {
      existing.count += 1;
      existing.tiers.add(reservation.tier);
    } else {
      groups.set(key, {
        guestName: trimmed.length > 0 ? trimmed : reservation.guestName,
        count: 1,
        tiers: new Set([reservation.tier]),
      });
    }
  }

  return Array.from(groups.values())
    .filter((entry) => entry.count > 1)
    .sort((a, b) => b.count - a.count || a.guestName.localeCompare(b.guestName))
    .map((entry) => ({
      guestName: entry.guestName,
      count: entry.count,
      tiers: Array.from(entry.tiers),
    }));
}

export function findBufferViolatingReservations(
  event: EventDetail,
): readonly BufferViolationEntry[] {
  const violations: BufferViolationEntry[] = [];
  for (let index = event.capacity; index < event.reservations.length; index += 1) {
    const reservation = event.reservations[index];
    if (reservation !== undefined && reservation.tier === 'STANDARD') {
      violations.push({
        slotIndex: index + 1,
        reservation,
      });
    }
  }
  return violations;
}

export function groupRejectionBreakdown(
  attempts: readonly SimulationAttempt[],
): readonly RejectionBreakdownRow[] {
  const groups = new Map<string, { count: number; sampleDetail: string | null }>();

  for (const attempt of attempts) {
    if (attempt.httpStatus !== 409) {
      continue;
    }
    const code = attempt.errorCode ?? 'HTTP_409';
    const existing = groups.get(code);
    if (existing !== undefined) {
      existing.count += 1;
      if (existing.sampleDetail === null && attempt.detail !== null) {
        existing.sampleDetail = attempt.detail;
      }
    } else {
      groups.set(code, {
        count: 1,
        sampleDetail: attempt.detail,
      });
    }
  }

  return Array.from(groups.entries())
    .map(([code, value]) => ({
      code,
      count: value.count,
      sampleDetail: value.sampleDetail,
    }))
    .sort((a, b) => b.count - a.count || a.code.localeCompare(b.code));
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
