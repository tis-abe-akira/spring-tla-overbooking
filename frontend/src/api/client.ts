import {
  BACKENDS,
  DEFAULT_DOUBLE_SUBMIT_GUEST,
  DEFAULT_EVENT_ID,
  DEFAULT_SIMULATION_PAYLOAD,
  isApplicantTier,
  isSimulationOutcome,
  type ApplicantTier,
  type BackendTarget,
  type DoubleSubmitSummary,
  type EventDetail,
  type ProblemDetailInfo,
  type ReservationConfirmation,
  type ReservationItem,
  type SimulationAttempt,
  type SimulationOutcome,
  type SimulationRequestPayload,
  type SimulationResult,
  type TierSummary,
} from '../lib/overbooking';

export class ApiError extends Error {
  readonly status: number | null;
  readonly problem: ProblemDetailInfo | null;

  constructor(message: string, status: number | null, problem: ProblemDetailInfo | null = null) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.problem = problem;
  }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function readString(obj: Record<string, unknown>, key: string): string {
  const value = obj[key];
  if (typeof value !== 'string') {
    throw new ApiError(`Expected string for "${key}" in API response`, null);
  }
  return value;
}

function readOptionalString(obj: Record<string, unknown>, key: string): string | null {
  const value = obj[key];
  return typeof value === 'string' && value.length > 0 ? value : null;
}

function readNumber(obj: Record<string, unknown>, key: string): number {
  const value = obj[key];
  if (typeof value !== 'number' || !Number.isFinite(value)) {
    throw new ApiError(`Expected finite number for "${key}" in API response`, null);
  }
  return value;
}

function readOptionalNumber(obj: Record<string, unknown>, key: string): number | null {
  const value = obj[key];
  if (value === undefined || value === null) {
    return null;
  }
  if (typeof value !== 'number' || !Number.isFinite(value)) {
    throw new ApiError(`Expected finite number or null for "${key}" in API response`, null);
  }
  return value;
}

function readBoolean(obj: Record<string, unknown>, key: string): boolean {
  const value = obj[key];
  if (typeof value !== 'boolean') {
    throw new ApiError(`Expected boolean for "${key}" in API response`, null);
  }
  return value;
}

function readTier(obj: Record<string, unknown>, key: string): ApplicantTier {
  const value = obj[key];
  if (!isApplicantTier(value)) {
    throw new ApiError(`Expected ApplicantTier ("STANDARD" | "PREMIUM") for "${key}"`, null);
  }
  return value;
}

function readOutcome(obj: Record<string, unknown>, key: string): SimulationOutcome {
  const value = obj[key];
  if (!isSimulationOutcome(value)) {
    throw new ApiError(`Expected SimulationOutcome for "${key}"`, null);
  }
  return value;
}

export function parseReservationItem(raw: unknown): ReservationItem {
  if (!isRecord(raw)) {
    throw new ApiError('Invalid reservation item payload', null);
  }
  return {
    id: readNumber(raw, 'id'),
    eventId: readNumber(raw, 'eventId'),
    guestName: readString(raw, 'guestName'),
    tier: readTier(raw, 'tier'),
    createdAt: readString(raw, 'createdAt'),
  };
}

export function parseEventDetail(raw: unknown): EventDetail {
  if (!isRecord(raw)) {
    throw new ApiError('Invalid event detail payload', null);
  }
  const rawReservations = raw['reservations'];
  if (!Array.isArray(rawReservations)) {
    throw new ApiError('Expected array for "reservations" in event detail', null);
  }

  return {
    id: readNumber(raw, 'id'),
    name: readString(raw, 'name'),
    capacity: readNumber(raw, 'capacity'),
    overbookingLimit: readNumber(raw, 'overbookingLimit'),
    maxAllowed: readNumber(raw, 'maxAllowed'),
    reservedCount: readNumber(raw, 'reservedCount'),
    actualReservationCount: readNumber(raw, 'actualReservationCount'),
    version: readNumber(raw, 'version'),
    overbooked: readBoolean(raw, 'overbooked'),
    countConsistent: readBoolean(raw, 'countConsistent'),
    standardConfirmedCount: readNumber(raw, 'standardConfirmedCount'),
    premiumConfirmedCount: readNumber(raw, 'premiumConfirmedCount'),
    duplicateGuestCount: readNumber(raw, 'duplicateGuestCount'),
    bufferViolationsCount: readNumber(raw, 'bufferViolationsCount'),
    reservations: rawReservations.map(parseReservationItem),
  };
}

export function parseReservationConfirmation(raw: unknown): ReservationConfirmation {
  if (!isRecord(raw)) {
    throw new ApiError('Invalid reservation confirmation payload', null);
  }
  const overtakenCount = readOptionalNumber(raw, 'overtakenCount');
  const casRetries = readOptionalNumber(raw, 'casRetries');
  const queueWaitMs = readOptionalNumber(raw, 'queueWaitMs');

  return {
    id: readNumber(raw, 'id'),
    eventId: readNumber(raw, 'eventId'),
    guestName: readString(raw, 'guestName'),
    tier: readTier(raw, 'tier'),
    createdAt: readString(raw, 'createdAt'),
    reservedCount: readNumber(raw, 'reservedCount'),
    version: readNumber(raw, 'version'),
    ...(overtakenCount !== null ? { overtakenCount } : {}),
    ...(casRetries !== null ? { casRetries } : {}),
    ...(queueWaitMs !== null ? { queueWaitMs } : {}),
  };
}

export function parseTierSummary(raw: unknown): TierSummary {
  if (!isRecord(raw)) {
    throw new ApiError('Invalid tier summary payload', null);
  }
  return {
    total: readNumber(raw, 'total'),
    confirmed: readNumber(raw, 'confirmed'),
    duplicateRejected: readNumber(raw, 'duplicateRejected'),
    capacityRejected: readNumber(raw, 'capacityRejected'),
    conflictRejected: readNumber(raw, 'conflictRejected'),
    avgWaitMs: readNumber(raw, 'avgWaitMs'),
  };
}

export function parseSimulationAttempt(raw: unknown): SimulationAttempt {
  if (!isRecord(raw)) {
    throw new ApiError('Invalid simulation attempt payload', null);
  }
  return {
    requestIndex: readNumber(raw, 'requestIndex'),
    guestName: readString(raw, 'guestName'),
    tier: readTier(raw, 'tier'),
    outcome: readOutcome(raw, 'outcome'),
    httpStatus: readNumber(raw, 'httpStatus'),
    errorCode: readOptionalString(raw, 'errorCode'),
    reservationId: readOptionalNumber(raw, 'reservationId'),
    overtakenCount: readNumber(raw, 'overtakenCount'),
    casRetries: readNumber(raw, 'casRetries'),
    queueWaitMs: readNumber(raw, 'queueWaitMs'),
    durationMs: readNumber(raw, 'durationMs'),
    detail: readOptionalString(raw, 'detail'),
  };
}

export function parseSimulationResult(raw: unknown): SimulationResult {
  if (!isRecord(raw)) {
    throw new ApiError('Invalid simulation result payload', null);
  }
  const rawAttempts = raw['attempts'];
  if (!Array.isArray(rawAttempts)) {
    throw new ApiError('Expected array for "attempts" in simulation result', null);
  }

  return {
    eventId: readNumber(raw, 'eventId'),
    totalRequests: readNumber(raw, 'totalRequests'),
    premiumRequests: readNumber(raw, 'premiumRequests'),
    standardRequests: readNumber(raw, 'standardRequests'),
    duplicatePairs: readNumber(raw, 'duplicatePairs'),
    totalDurationMs: readNumber(raw, 'totalDurationMs'),
    maxOvertakesObserved: readNumber(raw, 'maxOvertakesObserved'),
    totalCasRetries: readNumber(raw, 'totalCasRetries'),
    premiumSummary: parseTierSummary(raw['premiumSummary']),
    standardSummary: parseTierSummary(raw['standardSummary']),
    event: parseEventDetail(raw['event']),
    attempts: rawAttempts.map(parseSimulationAttempt),
  };
}

export function parseProblemDetail(
  raw: unknown,
  fallbackStatus: number,
  fallbackTitle: string,
): ProblemDetailInfo {
  if (!isRecord(raw)) {
    return {
      status: fallbackStatus,
      title: fallbackTitle,
      detail: fallbackTitle,
      type: 'about:blank',
      errorCode: null,
      messageKey: null,
    };
  }

  const rawStatus = raw['status'];
  const status = typeof rawStatus === 'number' && Number.isFinite(rawStatus) ? rawStatus : fallbackStatus;
  const title =
    readOptionalString(raw, 'title') ??
    readOptionalString(raw, 'error') ??
    fallbackTitle;
  const detail =
    readOptionalString(raw, 'detail') ??
    readOptionalString(raw, 'message') ??
    title;
  const type = readOptionalString(raw, 'type') ?? 'about:blank';
  const errorCode = readOptionalString(raw, 'errorCode');
  const messageKey = readOptionalString(raw, 'messageKey');

  return {
    status,
    title,
    detail,
    type,
    errorCode,
    messageKey,
  };
}

async function readJsonSafe(response: Response): Promise<unknown> {
  const text = await response.text();
  if (text.trim().length === 0) {
    return null;
  }
  try {
    const parsed: unknown = JSON.parse(text);
    return parsed;
  } catch {
    return null;
  }
}

function buildUrl(target: BackendTarget, path: string): string {
  return `${BACKENDS[target].basePath}${path}`;
}

function isLocalLoopbackBrowser(): boolean {
  if (typeof window === 'undefined' || import.meta.env.MODE === 'test') {
    return false;
  }
  const host = window.location.hostname;
  return host === 'localhost' || host === '127.0.0.1';
}

function buildConcurrentReservationUrl(
  target: BackendTarget,
  eventId: number,
  requestIndex: number,
): string {
  if (!isLocalLoopbackBrowser()) {
    return buildUrl(target, `/events/${eventId}/reservations`);
  }
  const host = requestIndex % 2 === 0 ? 'localhost' : '127.0.0.1';
  const port = BACKENDS[target].port;
  return `http://${host}:${port}/api/events/${eventId}/reservations`;
}

export async function fetchEventDetail(
  target: BackendTarget,
  eventId: number = DEFAULT_EVENT_ID,
): Promise<EventDetail> {
  const response = await fetch(buildUrl(target, `/events/${eventId}`), {
    headers: { Accept: 'application/json' },
  });
  const payload = await readJsonSafe(response);

  if (!response.ok) {
    const problem = parseProblemDetail(payload, response.status, response.statusText || 'Request failed');
    throw new ApiError(problem.detail, response.status, problem);
  }

  return parseEventDetail(payload);
}

export async function createReservation(
  target: BackendTarget,
  eventId: number,
  guestName: string,
  tier: ApplicantTier = 'STANDARD',
): Promise<ReservationConfirmation> {
  const response = await fetch(buildUrl(target, `/events/${eventId}/reservations`), {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'application/json, application/problem+json',
    },
    body: JSON.stringify({ guestName, tier }),
  });
  const payload = await readJsonSafe(response);

  if (!response.ok) {
    const problem = parseProblemDetail(payload, response.status, response.statusText || 'Reservation failed');
    throw new ApiError(problem.detail, response.status, problem);
  }

  return parseReservationConfirmation(payload);
}

export async function resetEvent(
  target: BackendTarget,
  eventId: number = DEFAULT_EVENT_ID,
): Promise<EventDetail> {
  const response = await fetch(buildUrl(target, `/events/${eventId}/reset`), {
    method: 'POST',
    headers: { Accept: 'application/json' },
  });
  const payload = await readJsonSafe(response);

  if (!response.ok) {
    const problem = parseProblemDetail(payload, response.status, response.statusText || 'Reset failed');
    throw new ApiError(problem.detail, response.status, problem);
  }

  return parseEventDetail(payload);
}

export async function runSimulation(
  target: BackendTarget,
  eventId: number = DEFAULT_EVENT_ID,
  payload: SimulationRequestPayload = DEFAULT_SIMULATION_PAYLOAD,
): Promise<SimulationResult> {
  const response = await fetch(buildUrl(target, `/events/${eventId}/simulate`), {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'application/json, application/problem+json',
    },
    body: JSON.stringify(payload),
  });
  const responseBody = await readJsonSafe(response);

  if (!response.ok) {
    const problem = parseProblemDetail(
      responseBody,
      response.status,
      response.statusText || 'Simulation failed',
    );
    throw new ApiError(problem.detail, response.status, problem);
  }

  return parseSimulationResult(responseBody);
}

export async function runDoubleSubmit(
  target: BackendTarget,
  eventId: number = DEFAULT_EVENT_ID,
  guestName: string = DEFAULT_DOUBLE_SUBMIT_GUEST,
  tier: ApplicantTier = 'STANDARD',
): Promise<DoubleSubmitSummary> {
  const normalizedName = guestName.trim() || DEFAULT_DOUBLE_SUBMIT_GUEST;
  const variants = [normalizedName, `  ${normalizedName}  `] as const;

  let confirmed = 0;
  let duplicates = 0;
  let otherConflicts = 0;
  let errors = 0;
  let sampleProblem: ProblemDetailInfo | null = null;

  await Promise.all(
    variants.map(async (variantName, index) => {
      try {
        const response = await fetch(buildConcurrentReservationUrl(target, eventId, index), {
          method: 'POST',
          headers: {
            'Content-Type': 'application/json',
            Accept: 'application/json, application/problem+json',
          },
          body: JSON.stringify({ guestName: variantName, tier }),
        });
        const payload = await readJsonSafe(response);

        if (response.ok) {
          parseReservationConfirmation(payload);
          confirmed += 1;
          return;
        }

        const problem = parseProblemDetail(
          payload,
          response.status,
          response.statusText || `HTTP ${response.status}`,
        );
        if (response.status === 409) {
          if (sampleProblem === null) {
            sampleProblem = problem;
          }
          if (problem.errorCode === 'DUPLICATE_RESERVATION') {
            duplicates += 1;
          } else {
            otherConflicts += 1;
          }
          return;
        }

        errors += 1;
      } catch {
        errors += 1;
      }
    }),
  );

  return {
    guestName: normalizedName,
    tier,
    confirmed,
    duplicates,
    otherConflicts,
    errors,
    sampleProblem,
  };
}
