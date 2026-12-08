import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  ApiError,
  createReservation,
  fetchEventDetail,
  parseEventDetail,
  resetEvent,
  runConcurrentBurst,
} from './client';

function jsonResponse(body: unknown, status = 200, contentType = 'application/json'): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': contentType },
  });
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('API client boundary parsing and burst requests', () => {
  it('parses a valid EventDetail payload and rejects malformed JSON', () => {
    const parsed = parseEventDetail({
      id: 1,
      name: 'Overbooking Policy Workshop',
      capacity: 5,
      overbookingLimit: 1,
      maxAllowed: 6,
      reservedCount: 2,
      actualReservationCount: 2,
      version: 2,
      overbooked: false,
      countConsistent: true,
      reservations: [
        {
          id: 10,
          eventId: 1,
          guestName: 'Alice',
          createdAt: '2026-12-09T00:00:00Z',
        },
      ],
    });

    expect(parsed.maxAllowed).toBe(6);
    expect(parsed.reservations).toHaveLength(1);
    expect(parsed.reservations[0]?.guestName).toBe('Alice');

    expect(() =>
      parseEventDetail({
        id: 'not-a-number',
        name: 'Broken',
      }),
    ).toThrow(ApiError);
  });

  it('captures RFC 9457 ProblemDetail on 409 conflict', async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(
      jsonResponse(
        {
          type: 'urn:overbooking:capacity-exceeded',
          title: 'Event capacity exceeded',
          status: 409,
          detail: 'Event 1 has reached maxAllowed (6).',
          errorCode: 'EVENT_CAPACITY_EXCEEDED',
        },
        409,
        'application/problem+json',
      ),
    );
    vi.stubGlobal('fetch', fetchMock);

    await expect(createReservation('guarded', 1, 'LateGuest')).rejects.toMatchObject({
      name: 'ApiError',
      status: 409,
      problem: {
        status: 409,
        title: 'Event capacity exceeded',
        detail: 'Event 1 has reached maxAllowed (6).',
        type: 'urn:overbooking:capacity-exceeded',
        errorCode: 'EVENT_CAPACITY_EXCEEDED',
      },
    });
  });

  it('fires 10 concurrent reservations and summarizes 6 confirmed + 4 conflicts', async () => {
    let callIndex = 0;
    const fetchMock = vi.fn<typeof fetch>().mockImplementation(async (_input, init) => {
      callIndex += 1;
      const bodyText = typeof init?.body === 'string' ? init.body : '{}';
      const parsedBody: unknown = JSON.parse(bodyText);
      const guestName =
        typeof parsedBody === 'object' &&
        parsedBody !== null &&
        'guestName' in parsedBody &&
        typeof parsedBody.guestName === 'string'
          ? parsedBody.guestName
          : `Guest-${callIndex}`;

      if (callIndex <= 6) {
        return jsonResponse(
          {
            id: callIndex,
            eventId: 1,
            guestName,
            createdAt: '2026-12-09T00:00:00Z',
            reservedCount: callIndex,
            version: callIndex,
          },
          201,
        );
      }

      return jsonResponse(
        {
          type: 'urn:overbooking:capacity-exceeded',
          title: 'Event capacity exceeded',
          status: 409,
          detail: 'Event 1 has reached maxAllowed (6).',
          errorCode: 'EVENT_CAPACITY_EXCEEDED',
        },
        409,
        'application/problem+json',
      );
    });
    vi.stubGlobal('fetch', fetchMock);

    const summary = await runConcurrentBurst('guarded', 1, 10);

    expect(fetchMock).toHaveBeenCalledTimes(10);
    expect(summary.total).toBe(10);
    expect(summary.confirmed).toBe(6);
    expect(summary.conflicts).toBe(4);
    expect(summary.errors).toBe(0);
    expect(summary.sampleProblem).toEqual({
      status: 409,
      title: 'Event capacity exceeded',
      detail: 'Event 1 has reached maxAllowed (6).',
      type: 'urn:overbooking:capacity-exceeded',
      errorCode: 'EVENT_CAPACITY_EXCEEDED',
    });
  });

  it('fetches and resets event detail via target proxy paths', async () => {
    const emptyEvent = {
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
    };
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
    expect(detail.reservedCount).toBe(0);
    expect(afterReset.version).toBe(0);
  });
});
