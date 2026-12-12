import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { Footer } from '../components/Footer';
import { OverbookingLabPage } from '../components/OverbookingLabPage';
import { TopNav } from '../components/TopNav';
import { ViewModeProvider, useViewMode } from '../lib/viewModeContext';

function TestAppShell() {
  const { viewMode, setViewMode } = useViewMode();

  return (
    <>
      <TopNav viewMode={viewMode} onChangeViewMode={setViewMode} />
      <main className="page-main">
        <div className="container">
          <OverbookingLabPage />
        </div>
      </main>
      <Footer />
    </>
  );
}

function renderLabApp() {
  const queryClient = new QueryClient({
    defaultOptions: {
      queries: { retry: false },
    },
  });

  return render(
    <QueryClientProvider client={queryClient}>
      <ViewModeProvider initialMode="compare">
        <TestAppShell />
      </ViewModeProvider>
    </QueryClientProvider>,
  );
}

function buildEventPayload(
  name: string,
  overrides: {
    reservedCount?: number;
    actualReservationCount?: number;
    version?: number;
    overbooked?: boolean;
    standardConfirmedCount?: number;
    premiumConfirmedCount?: number;
    duplicateGuestCount?: number;
    bufferViolationsCount?: number;
  } = {},
) {
  const reservedCount = overrides.reservedCount ?? 0;
  const actualReservationCount = overrides.actualReservationCount ?? reservedCount;
  return {
    id: 1,
    name,
    capacity: 100,
    overbookingLimit: 10,
    maxAllowed: 110,
    reservedCount,
    actualReservationCount,
    version: overrides.version ?? 0,
    overbooked: overrides.overbooked ?? reservedCount > 110,
    countConsistent: reservedCount === actualReservationCount,
    standardConfirmedCount: overrides.standardConfirmedCount ?? reservedCount,
    premiumConfirmedCount: overrides.premiumConfirmedCount ?? 0,
    duplicateGuestCount: overrides.duplicateGuestCount ?? 0,
    bufferViolationsCount: overrides.bufferViolationsCount ?? 0,
    reservations: [],
  };
}

function jsonResponse(body: unknown, status = 200, contentType = 'application/json') {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': contentType },
  });
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('OverbookingLabPage v2 integration', () => {
  it('switches view modes cleanly and hides narrative in idle state', async () => {
    const user = userEvent.setup();
    const fetchMock = vi.fn<typeof fetch>().mockImplementation(async (input) => {
      const url = typeof input === 'string' ? input : input.toString();
      if (url.startsWith('/api/naive')) {
        return jsonResponse(buildEventPayload('Naive Workshop'));
      }
      return jsonResponse(buildEventPayload('Guarded Workshop'));
    });
    vi.stubGlobal('fetch', fetchMock);

    renderLabApp();

    await waitFor(() => {
      expect(screen.getByRole('heading', { name: 'ガードなし' })).toBeInTheDocument();
      expect(screen.getByRole('heading', { name: 'ガードあり' })).toBeInTheDocument();
    });

    expect(screen.queryByRole('complementary', { name: 'インシデント診断' })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: '200件バースト (5:95)' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '同名2並列' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'リセット' })).toBeInTheDocument();

    // Overview popover describes v2 scale & TLA+ specs
    await user.click(screen.getByRole('button', { name: 'この実験の概要を表示' }));
    expect(screen.getByText('8081: OverbookingBug.tla')).toBeVisible();
    expect(screen.getByText('8082: OverbookingSafe.tla')).toBeVisible();

    await user.click(screen.getByRole('button', { name: 'ガードなし' }));
    expect(screen.getByRole('heading', { name: 'ガードなし' })).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'ガードあり' })).not.toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'ガードあり' }));
    await waitFor(() => {
      expect(screen.getByRole('heading', { name: 'ガードあり' })).toBeInTheDocument();
    });
    expect(screen.queryByRole('heading', { name: 'ガードなし' })).not.toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: '並列比較' }));
    await waitFor(() => {
      expect(screen.getByRole('heading', { name: 'ガードなし' })).toBeInTheDocument();
      expect(screen.getByRole('heading', { name: 'ガードあり' })).toBeInTheDocument();
    });
  });

  it('runs 200-request /simulate on both backends, updates panels from result.event, and books a PREMIUM buffer slot', async () => {
    const user = userEvent.setup();
    let guardedReserved = 0;
    let guardedPremium = 0;
    let guardedVersion = 0;
    const postedBodies: string[] = [];

    const fetchMock = vi.fn<typeof fetch>().mockImplementation(async (input, init) => {
      const url = typeof input === 'string' ? input : input.toString();
      const method = init?.method ?? 'GET';

      if (url === '/api/naive/events/1' && method === 'GET') {
        return jsonResponse(buildEventPayload('Naive Workshop'));
      }
      if (url === '/api/guarded/events/1' && method === 'GET') {
        return jsonResponse(
          buildEventPayload('Guarded Workshop', {
            reservedCount: guardedReserved,
            version: guardedVersion,
            premiumConfirmedCount: guardedPremium,
            standardConfirmedCount: Math.max(guardedReserved - guardedPremium, 0),
          }),
        );
      }
      if (url === '/api/naive/events/1/simulate' && method === 'POST') {
        const naiveAfter = buildEventPayload('Naive Workshop', {
          reservedCount: 200,
          actualReservationCount: 200,
          overbooked: true,
          premiumConfirmedCount: 10,
          standardConfirmedCount: 190,
          duplicateGuestCount: 10,
          bufferViolationsCount: 95,
        });
        return jsonResponse({
          eventId: 1,
          totalRequests: 200,
          premiumRequests: 10,
          standardRequests: 190,
          duplicatePairs: 10,
          totalDurationMs: 184.5,
          maxOvertakesObserved: 0,
          totalCasRetries: 0,
          premiumSummary: {
            total: 10,
            confirmed: 10,
            duplicateRejected: 0,
            capacityRejected: 0,
            conflictRejected: 0,
            avgWaitMs: 52.0,
          },
          standardSummary: {
            total: 190,
            confirmed: 190,
            duplicateRejected: 0,
            capacityRejected: 0,
            conflictRejected: 0,
            avgWaitMs: 53.2,
          },
          event: naiveAfter,
          attempts: [],
        });
      }
      if (url === '/api/guarded/events/1/simulate' && method === 'POST') {
        guardedReserved = 101;
        guardedPremium = 10;
        guardedVersion = 101;
        const guardedAfter = buildEventPayload('Guarded Workshop', {
          reservedCount: guardedReserved,
          actualReservationCount: guardedReserved,
          version: guardedVersion,
          premiumConfirmedCount: guardedPremium,
          standardConfirmedCount: 91,
        });
        return jsonResponse({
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
          event: guardedAfter,
          attempts: [],
        });
      }
      if (url === '/api/guarded/events/1/reservations' && method === 'POST') {
        postedBodies.push(typeof init?.body === 'string' ? init.body : '');
        guardedReserved += 1;
        guardedPremium += 1;
        guardedVersion += 1;
        return jsonResponse(
          {
            id: 102,
            eventId: 1,
            guestName: 'BufferVip-01',
            tier: 'PREMIUM',
            createdAt: '2026-12-09T01:00:05.000Z',
            reservedCount: guardedReserved,
            version: guardedVersion,
          },
          201,
        );
      }

      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);

    renderLabApp();

    await waitFor(() => {
      expect(screen.getByRole('button', { name: '200件バースト (5:95)' })).toBeInTheDocument();
    });

    await user.click(screen.getByRole('button', { name: '200件バースト (5:95)' }));

    const bufferButton = await screen.findByRole('button', { name: '予備枠へ PREMIUM 1件' });
    expect(bufferButton).toBeInTheDocument();
    expect(
      screen.getByText(
        '8081 は +90 件超過・重複 10 名・予備枠侵入 95 件 · 8082 は 101 / 110 で全不変条件を維持',
      ),
    ).toBeInTheDocument();

    // Open ? diagnosis popover
    await user.click(screen.getByRole('button', { name: '診断の詳細を表示' }));
    expect(screen.getByRole('region', { name: '何が起きたか' })).toBeVisible();

    // Book 1 PREMIUM buffer slot on guarded
    await user.click(bufferButton);

    await waitFor(() => {
      expect(postedBodies).toContain(
        JSON.stringify({ guestName: 'BufferVip-01', tier: 'PREMIUM' }),
      );
      expect(screen.getByText('DB実件数 102')).toBeInTheDocument();
    });
  });

  it('runs 1-click 同名2並列 across both backends and displays duplicate divergence', async () => {
    const user = userEvent.setup();
    let naiveReserved = 0;
    let guardedReserved = 0;

    const fetchMock = vi.fn<typeof fetch>().mockImplementation(async (input, init) => {
      const url = typeof input === 'string' ? input : input.toString();
      const method = init?.method ?? 'GET';

      if (url === '/api/naive/events/1' && method === 'GET') {
        return jsonResponse(
          buildEventPayload('Naive Workshop', {
            reservedCount: naiveReserved,
            duplicateGuestCount: naiveReserved >= 2 ? 1 : 0,
          }),
        );
      }
      if (url === '/api/guarded/events/1' && method === 'GET') {
        return jsonResponse(
          buildEventPayload('Guarded Workshop', {
            reservedCount: guardedReserved,
            version: guardedReserved,
          }),
        );
      }
      if (url === '/api/naive/events/1/reservations' && method === 'POST') {
        naiveReserved += 1;
        return jsonResponse(
          {
            id: naiveReserved,
            eventId: 1,
            guestName: 'DoubleSubmit-Alice',
            tier: 'STANDARD',
            createdAt: '2026-12-09T01:00:00.000Z',
            reservedCount: naiveReserved,
            version: 0,
          },
          201,
        );
      }
      if (url === '/api/guarded/events/1/reservations' && method === 'POST') {
        if (guardedReserved === 0) {
          guardedReserved += 1;
          return jsonResponse(
            {
              id: 1,
              eventId: 1,
              guestName: 'DoubleSubmit-Alice',
              tier: 'STANDARD',
              createdAt: '2026-12-09T01:00:00.000Z',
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
      }

      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);

    renderLabApp();

    await waitFor(() => {
      expect(screen.getByRole('button', { name: '同名2並列' })).toBeInTheDocument();
    });

    await user.click(screen.getByRole('button', { name: '同名2並列' }));

    await waitFor(() => {
      expect(
        screen.getByText('8081 は 重複 1 名 · 8082 は 1 / 110 で全不変条件を維持'),
      ).toBeInTheDocument();
      expect(screen.getByText('DUPLICATE_RESERVATION')).toBeInTheDocument();
      expect(screen.getByText('error.overbooking.duplicate_reservation')).toBeInTheDocument();
    });
  });

  it('shows start command hint when a backend is offline', async () => {
    const fetchMock = vi.fn<typeof fetch>().mockImplementation(async (input) => {
      const url = typeof input === 'string' ? input : input.toString();
      if (url.startsWith('/api/naive')) {
        throw new Error('Failed to fetch');
      }
      return jsonResponse(buildEventPayload('Guarded Workshop'));
    });
    vi.stubGlobal('fetch', fetchMock);

    renderLabApp();

    await waitFor(() => {
      expect(screen.getByText('mise run dev:naive')).toBeInTheDocument();
      expect(screen.getByRole('heading', { name: 'ガードあり' })).toBeInTheDocument();
    });
  });
});
