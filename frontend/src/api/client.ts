import {
  BACKENDS,
  DEFAULT_EVENT_ID,
  roundMs,
  summarizeBurst,
  type BackendTarget,
  type BurstAttemptResult,
  type BurstSummary,
  type EventDetail,
  type ProblemDetailInfo,
  type ReservationConfirmation,
  type ReservationItem,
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

function readBoolean(obj: Record<string, unknown>, key: string): boolean {
  const value = obj[key];
  if (typeof value !== 'boolean') {
    throw new ApiError(`Expected boolean for "${key}" in API response`, null);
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
    reservations: rawReservations.map(parseReservationItem),
  };
}

export function parseReservationConfirmation(raw: unknown): ReservationConfirmation {
  if (!isRecord(raw)) {
    throw new ApiError('Invalid reservation confirmation payload', null);
  }
  return {
    id: readNumber(raw, 'id'),
    eventId: readNumber(raw, 'eventId'),
    guestName: readString(raw, 'guestName'),
    createdAt: readString(raw, 'createdAt'),
    reservedCount: readNumber(raw, 'reservedCount'),
    version: readNumber(raw, 'version'),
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

  return {
    status,
    title,
    detail,
    type,
    errorCode,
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

function buildBurstUrl(target: BackendTarget, eventId: number, requestIndex: number): string {
  if (!isLocalLoopbackBrowser()) {
    return buildUrl(target, `/events/${eventId}/reservations`);
  }
  // Browsers cap HTTP/1.1 to 6 concurrent connections per origin, which would
  // serialize a 10-request burst into 6+4 and mask the naive TOCTOU race against
  // maxAllowed=6. Splitting across localhost and 127.0.0.1 gives 12 parallel slots.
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
): Promise<ReservationConfirmation> {
  const response = await fetch(buildUrl(target, `/events/${eventId}/reservations`), {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'application/json, application/problem+json',
    },
    body: JSON.stringify({ guestName }),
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

export interface ConcurrentBurstOptions {
  readonly guestPrefix?: string;
}

export async function runConcurrentBurst(
  target: BackendTarget,
  eventId: number = DEFAULT_EVENT_ID,
  count: number = 10,
  options: ConcurrentBurstOptions = {},
): Promise<BurstSummary> {
  const prefix = options.guestPrefix ?? 'Guest';
  const startedAt = new Date().toISOString();
  const burstOrigin = performance.now();
  const guestNames = Array.from(
    { length: count },
    (_, index) => `${prefix}-${String(index + 1).padStart(2, '0')}`,
  );

  const attempts = await Promise.all(
    guestNames.map(async (guestName, index): Promise<BurstAttemptResult> => {
      const requestIndex = index + 1;
      const startedAtMs = roundMs(performance.now() - burstOrigin);

      const finishTiming = () => {
        const rawEnd = roundMs(performance.now() - burstOrigin);
        const finishedAtMs = Math.max(startedAtMs, rawEnd);
        return {
          requestIndex,
          startedAtMs,
          finishedAtMs,
          durationMs: roundMs(finishedAtMs - startedAtMs),
        };
      };

      try {
        const response = await fetch(buildBurstUrl(target, eventId, index), {
          method: 'POST',
          headers: {
            'Content-Type': 'application/json',
            Accept: 'application/json, application/problem+json',
          },
          body: JSON.stringify({ guestName }),
        });
        const payload = await readJsonSafe(response);
        const timing = finishTiming();

        if (response.ok) {
          return {
            kind: 'confirmed',
            ...timing,
            guestName,
            status: response.status,
            reservation: parseReservationConfirmation(payload),
          };
        }

        const problem = parseProblemDetail(
          payload,
          response.status,
          response.statusText || `HTTP ${response.status}`,
        );
        if (response.status === 409) {
          return {
            kind: 'conflict',
            ...timing,
            guestName,
            status: response.status,
            problem,
          };
        }

        return {
          kind: 'error',
          ...timing,
          guestName,
          status: response.status,
          message: problem.detail,
        };
      } catch (error) {
        const timing = finishTiming();
        const message = error instanceof Error ? error.message : 'Network error';
        return {
          kind: 'error',
          ...timing,
          guestName,
          status: null,
          message,
        };
      }
    }),
  );

  return summarizeBurst(startedAt, attempts);
}

export function runRetryWave(
  target: BackendTarget,
  eventId: number = DEFAULT_EVENT_ID,
  count: number = 4,
): Promise<BurstSummary> {
  return runConcurrentBurst(target, eventId, count, { guestPrefix: 'Retry' });
}
