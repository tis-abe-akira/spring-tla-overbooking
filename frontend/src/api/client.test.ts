import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  ApiError,
  createReservation,
  fetchEventDetail,
  parseEventDetail,
  parseProblemDetail,
  parseSimulationResult,
  resetEvent,
  runDoubleSubmit,
  runSimulation,
} from './client';

function jsonResponse(body: unknown, status = 200, contentType = 'application/json'): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': contentType },
  });
}

function makeRawEvent(overrides: Record<string, unknown> = {}): Record<string, unknown> {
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

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('API client v2 boundary parsing and endpoints', () => {
  it('parses a valid v2 EventDetail payload and rejects malformed JSON or invalid tier', () => {
    const parsed = parseEventDetail(
      makeRawEvent({
        reservedCount: 2,
        actualReservationCount: 2,
        version: 2,
        standardConfirmedCount: 1,
        premiumConfirmedCount: 1,
        reservations: [
          {
            id: 10,
            eventId: 1,
            guestName: 'Alice',
            tier: 'PREMIUM',
            createdAt: '2026-12-09T00:00:00Z',
          },
          {
            id: 11,
            eventId: 1,
            guestName: 'Bob',
            tier: 'STANDARD',
            createdAt: '2026-12-09T00:00:01Z',
          },
        ],
      }),
    );

    expect(parsed.maxAllowed).toBe(110);
    expect(parsed.premiumConfirmedCount).toBe(1);
    expect(parsed.standardConfirmedCount).toBe(1);
    expect(parsed.reservations[0]?.tier).toBe('PREMIUM');

    expect(() =>
      parseEventDetail({
        id: 'not-a-number',
        name: 'Broken',
      }),
    ).toThrow(ApiError);

    expect(() =>
      parseEventDetail(
        makeRawEvent({
          reservations: [
            {
              id: 10,
              eventId: 1,
              guestName: 'Alice',
              tier: 'VIP',
              createdAt: '2026-12-09T00:00:00Z',
            },
          ],
        }),
      ),
    ).toThrow(ApiError);
  });

  it('parses RFC 9457 ProblemDetail with messageKey and falls back cleanly on Spring naive errors', () => {
    const guardedProblem = parseProblemDetail(
      {
        type: 'urn:overbooking:duplicate-reservation',
        title: 'Duplicate reservation',
        status: 409,
        detail: 'Guest "Alice" already holds a reservation for event 1.',
        errorCode: 'DUPLICATE_RESERVATION',
        messageKey: 'error.overbooking.duplicate_reservation',
      },
      409,
      'Conflict',
    );

    expect(guardedProblem).toEqual({
      status: 409,
      title: 'Duplicate reservation',
      detail: 'Guest "Alice" already holds a reservation for event 1.',
      type: 'urn:overbooking:duplicate-reservation',
      errorCode: 'DUPLICATE_RESERVATION',
      messageKey: 'error.overbooking.duplicate_reservation',
    });

    const naiveProblem = parseProblemDetail(
      {
        status: 409,
        error: 'Conflict',
        message: 'Event is full',
      },
      409,
      'Conflict',
    );

    expect(naiveProblem).toEqual({
      status: 409,
      title: 'Conflict',
      detail: 'Event is full',
      type: 'about:blank',
      errorCode: null,
      messageKey: null,
    });
  });

  it('sends tier in createReservation and captures RFC 9457 ProblemDetail including messageKey on 409', async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValueOnce(
      jsonResponse(
        {
          id: 42,
          eventId: 1,
          guestName: 'VipGuest',
          tier: 'PREMIUM',
          createdAt: '2026-12-09T00:00:00Z',
          reservedCount: 101,
          version: 101,
          overtakenCount: 1,
          casRetries: 2,
          queueWaitMs: 14,
        },
        201,
      ),
    );
    vi.stubGlobal('fetch', fetchMock);

    const confirmation = await createReservation('guarded', 1, 'VipGuest', 'PREMIUM');
    expect(confirmation.tier).toBe('PREMIUM');
    expect(confirmation.overtakenCount).toBe(1);
    expect(confirmation.casRetries).toBe(2);
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/guarded/events/1/reservations',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({ guestName: 'VipGuest', tier: 'PREMIUM' }),
      }),
    );

    fetchMock.mockResolvedValueOnce(
      jsonResponse(
        {
          type: 'urn:overbooking:capacity-exceeded',
          title: 'Event capacity exceeded',
          status: 409,
          detail: 'Standard capacity (100) has been reached for event 1.',
          errorCode: 'EVENT_CAPACITY_EXCEEDED',
          messageKey: 'error.overbooking.capacity_exceeded',
        },
        409,
        'application/problem+json',
      ),
    );

    await expect(createReservation('guarded', 1, 'LateStd', 'STANDARD')).rejects.toMatchObject({
      name: 'ApiError',
      status: 409,
      problem: {
        status: 409,
        errorCode: 'EVENT_CAPACITY_EXCEEDED',
        messageKey: 'error.overbooking.capacity_exceeded',
      },
    });
  });

  it('parses SimulationResult and posts default 200-request 5:95 payload in runSimulation', async () => {
    const rawSimulation = {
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
      event: makeRawEvent({
        reservedCount: 101,
        actualReservationCount: 101,
        version: 101,
        premiumConfirmedCount: 10,
        standardConfirmedCount: 91,
      }),
      attempts: [
        {
          requestIndex: 1,
          guestName: 'SimGuest-Std-001',
          tier: 'STANDARD',
          outcome: 'CONFIRMED',
          httpStatus: 201,
          errorCode: null,
          reservationId: 1,
          overtakenCount: 2,
          casRetries: 1,
          queueWaitMs: 35,
          durationMs: 42,
          detail: null,
        },
      ],
    };

    const parsedDirect = parseSimulationResult(rawSimulation);
    expect(parsedDirect.maxOvertakesObserved).toBe(3);
    expect(parsedDirect.premiumSummary.confirmed).toBe(10);
    expect(parsedDirect.attempts[0]?.outcome).toBe('CONFIRMED');

    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(jsonResponse(rawSimulation));
    vi.stubGlobal('fetch', fetchMock);

    const result = await runSimulation('guarded', 1);
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/guarded/events/1/simulate',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({
          totalRequests: 200,
          premiumRatioPercent: 5,
          duplicatePairs: 10,
          resetBeforeRun: true,
        }),
      }),
    );
    expect(result.event.reservedCount).toBe(101);
    expect(result.totalCasRetries).toBe(208);

    expect(() => parseSimulationResult({ eventId: 1 })).toThrow(ApiError);
  });

  it('fires 2 concurrent requests with whitespace variant in runDoubleSubmit and classifies duplicate 409', async () => {
    const receivedBodies: string[] = [];
    let callCount = 0;

    const fetchMock = vi.fn<typeof fetch>().mockImplementation(async (_input, init) => {
      callCount += 1;
      receivedBodies.push(typeof init?.body === 'string' ? init.body : '');
      if (callCount === 1) {
        return jsonResponse(
          {
            id: 1,
            eventId: 1,
            guestName: 'DoubleSubmit-Alice',
            tier: 'STANDARD',
            createdAt: '2026-12-09T00:00:00Z',
            reservedCount: 1,
            version: 1,
          },
          201,
        );
      }
      return jsonResponse(
        {
          type: 'urn:overbooking:duplicate-reservation',
          title: 'Duplicate reservation',
          status: 409,
          detail: 'Duplicate guest DoubleSubmit-Alice',
          errorCode: 'DUPLICATE_RESERVATION',
          messageKey: 'error.overbooking.duplicate_reservation',
        },
        409,
        'application/problem+json',
      );
    });
    vi.stubGlobal('fetch', fetchMock);

    const summary = await runDoubleSubmit('guarded', 1, 'DoubleSubmit-Alice', 'STANDARD');

    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(receivedBodies).toEqual([
      JSON.stringify({ guestName: 'DoubleSubmit-Alice', tier: 'STANDARD' }),
      JSON.stringify({ guestName: '  DoubleSubmit-Alice  ', tier: 'STANDARD' }),
    ]);
    expect(summary).toEqual({
      guestName: 'DoubleSubmit-Alice',
      tier: 'STANDARD',
      confirmed: 1,
      duplicates: 1,
      otherConflicts: 0,
      errors: 0,
      sampleProblem: {
        status: 409,
        title: 'Duplicate reservation',
        detail: 'Duplicate guest DoubleSubmit-Alice',
        type: 'urn:overbooking:duplicate-reservation',
        errorCode: 'DUPLICATE_RESERVATION',
        messageKey: 'error.overbooking.duplicate_reservation',
      },
    });
  });

  it('fetches and resets event detail via target proxy paths', async () => {
    const emptyEvent = makeRawEvent();
    const fetchMock = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(jsonResponse(emptyEvent))
      .mockResolvedValueOnce(jsonResponse(emptyEvent));
    vi.stubGlobal('fetch', fetchMock);

    const detail = await fetchEventDetail('naive', 1);
    const afterReset = await resetEvent('naive', 1);

    expect(fetchMock).toHaveBeenNthCalledWith(1, '/api/naive/events/1', expect.any(Object));
    expect(fetchMock).toHaveBeenNthCalledWith(
      2,
      '/api/naive/events/1/reset',
      expect.objectContaining({ method: 'POST' }),
    );
    expect(detail.maxAllowed).toBe(110);
    expect(afterReset.version).toBe(0);
  });
});
