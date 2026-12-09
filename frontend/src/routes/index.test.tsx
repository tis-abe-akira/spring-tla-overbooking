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

function mockEventResponse(
  name: string,
  overrides: {
    reservedCount?: number;
    actualReservationCount?: number;
    version?: number;
    overbooked?: boolean;
  } = {},
) {
  const reservedCount = overrides.reservedCount ?? 0;
  const actualReservationCount = overrides.actualReservationCount ?? reservedCount;
  return new Response(
    JSON.stringify({
      id: 1,
      name,
      capacity: 5,
      overbookingLimit: 1,
      maxAllowed: 6,
      reservedCount,
      actualReservationCount,
      version: overrides.version ?? 0,
      overbooked: overrides.overbooked ?? reservedCount > 6,
      countConsistent: reservedCount === actualReservationCount,
      reservations: Array.from({ length: actualReservationCount }, (_, idx) => ({
        id: idx + 1,
        eventId: 1,
        guestName: `Guest-${String(idx + 1).padStart(2, '0')}`,
        createdAt: '2026-12-09T01:00:00.000Z',
      })),
    }),
    {
      status: 200,
      headers: { 'Content-Type': 'application/json' },
    },
  );
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('OverbookingLabPage view mode switching, narrative guidance, and error handling', () => {
  it('switches between 並列比較, ガードなし (8081), and ガードあり (8082)', async () => {
    const user = userEvent.setup();
    const fetchMock = vi.fn<typeof fetch>().mockImplementation(async (input) => {
      const url = typeof input === 'string' ? input : input.toString();
      if (url.startsWith('/api/naive')) {
        return mockEventResponse('Naive Workshop');
      }
      return mockEventResponse('Guarded Workshop');
    });
    vi.stubGlobal('fetch', fetchMock);

    renderLabApp();

    await waitFor(() => {
      expect(screen.getByRole('heading', { name: 'ガードなし (backend-naive)' })).toBeInTheDocument();
      expect(screen.getByRole('heading', { name: 'ガードあり (backend-guarded)' })).toBeInTheDocument();
    });
    expect(
      screen.getByRole('button', { name: '両バックエンドへ同時10件アタック' }),
    ).toBeInTheDocument();
    expect(screen.getByText('OverbookingBug.tla')).toBeInTheDocument();
    expect(screen.getByText('OverbookingSafe.tla')).toBeInTheDocument();

    const naiveToggle = screen.getByRole('button', { name: 'ガードなし (8081)' });
    await user.click(naiveToggle);

    expect(naiveToggle).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByRole('heading', { name: 'ガードなし (backend-naive)' })).toBeInTheDocument();
    expect(
      screen.queryByRole('heading', { name: 'ガードあり (backend-guarded)' }),
    ).not.toBeInTheDocument();
    expect(
      screen.queryByRole('button', { name: '両バックエンドへ同時10件アタック' }),
    ).not.toBeInTheDocument();

    const guardedToggle = screen.getByRole('button', { name: 'ガードあり (8082)' });
    await user.click(guardedToggle);

    expect(guardedToggle).toHaveAttribute('aria-pressed', 'true');
    await waitFor(() => {
      expect(
        screen.getByRole('heading', { name: 'ガードあり (backend-guarded)' }),
      ).toBeInTheDocument();
    });
    expect(
      screen.queryByRole('heading', { name: 'ガードなし (backend-naive)' }),
    ).not.toBeInTheDocument();

    const compareToggle = screen.getByRole('button', { name: '並列比較' });
    await user.click(compareToggle);
    expect(compareToggle).toHaveAttribute('aria-pressed', 'true');
    await waitFor(() => {
      expect(screen.getByRole('heading', { name: 'ガードなし (backend-naive)' })).toBeInTheDocument();
      expect(screen.getByRole('heading', { name: 'ガードあり (backend-guarded)' })).toBeInTheDocument();
    });
  });

  it('transitions narrative to diverged state and triggers guarded retry wave CTA', async () => {
    const user = userEvent.setup();
    let naiveReserved = 0;
    let guardedReserved = 0;
    let guardedVersion = 0;
    let guardedBurstPosts = 0;

    const fetchMock = vi.fn<typeof fetch>().mockImplementation(async (input, init) => {
      const url = typeof input === 'string' ? input : input.toString();
      const method = init?.method ?? 'GET';

      if (url === '/api/naive/events/1' && method === 'GET') {
        return mockEventResponse('Naive Workshop', {
          reservedCount: naiveReserved,
          overbooked: naiveReserved > 6,
        });
      }
      if (url === '/api/guarded/events/1' && method === 'GET') {
        return mockEventResponse('Guarded Workshop', {
          reservedCount: guardedReserved,
          version: guardedVersion,
          overbooked: false,
        });
      }
      if (url === '/api/naive/events/1/reservations' && method === 'POST') {
        naiveReserved += 1;
        return new Response(
          JSON.stringify({
            id: naiveReserved,
            eventId: 1,
            guestName: `Guest-${String(naiveReserved).padStart(2, '0')}`,
            createdAt: '2026-12-09T01:00:00.000Z',
            reservedCount: naiveReserved,
            version: 0,
          }),
          { status: 201, headers: { 'Content-Type': 'application/json' } },
        );
      }
      if (url === '/api/guarded/events/1/reservations' && method === 'POST') {
        guardedBurstPosts += 1;
        // First wave (posts 1..10): 5 confirmed + 5 OPTIMISTIC_LOCK_CONFLICT
        if (guardedBurstPosts <= 5) {
          guardedReserved += 1;
          guardedVersion += 1;
          return new Response(
            JSON.stringify({
              id: guardedReserved,
              eventId: 1,
              guestName: `Guest-${String(guardedReserved).padStart(2, '0')}`,
              createdAt: '2026-12-09T01:00:00.000Z',
              reservedCount: guardedReserved,
              version: guardedVersion,
            }),
            { status: 201, headers: { 'Content-Type': 'application/json' } },
          );
        }
        if (guardedBurstPosts <= 10) {
          return new Response(
            JSON.stringify({
              type: 'urn:overbooking:optimistic-lock-conflict',
              title: 'Optimistic lock conflict',
              status: 409,
              detail: 'Concurrent update detected for event 1.',
              errorCode: 'OPTIMISTIC_LOCK_CONFLICT',
            }),
            { status: 409, headers: { 'Content-Type': 'application/problem+json' } },
          );
        }
        // Retry wave: 11th request claims slot #6, rest hit EVENT_CAPACITY_EXCEEDED
        if (guardedReserved < 6) {
          guardedReserved += 1;
          guardedVersion += 1;
          return new Response(
            JSON.stringify({
              id: guardedReserved,
              eventId: 1,
              guestName: 'Retry-01',
              createdAt: '2026-12-09T01:00:01.000Z',
              reservedCount: guardedReserved,
              version: guardedVersion,
            }),
            { status: 201, headers: { 'Content-Type': 'application/json' } },
          );
        }
        return new Response(
          JSON.stringify({
            type: 'urn:overbooking:capacity-exceeded',
            title: 'Event capacity exceeded',
            status: 409,
            detail: 'Event 1 has reached maxAllowed (6).',
            errorCode: 'EVENT_CAPACITY_EXCEEDED',
          }),
          { status: 409, headers: { 'Content-Type': 'application/problem+json' } },
        );
      }

      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);

    renderLabApp();

    await waitFor(() => {
      expect(
        screen.getByRole('button', { name: '両バックエンドへ同時10件アタック' }),
      ).toBeInTheDocument();
    });

    await user.click(screen.getByRole('button', { name: '両バックエンドへ同時10件アタック' }));

    const retryButton = await screen.findByRole('button', {
      name: '競合リトライを再現（8082 の残り枠を埋める）',
    });
    expect(retryButton).toBeInTheDocument();

    await user.click(retryButton);

    await waitFor(() => {
      expect(screen.getByText('2 種の 409 ガードを両方確認済み')).toBeInTheDocument();
    });
  });

  it('shows start command hint when a backend is offline', async () => {
    const fetchMock = vi.fn<typeof fetch>().mockImplementation(async (input) => {
      const url = typeof input === 'string' ? input : input.toString();
      if (url.startsWith('/api/naive')) {
        throw new Error('Failed to fetch');
      }
      return mockEventResponse('Guarded Workshop');
    });
    vi.stubGlobal('fetch', fetchMock);

    renderLabApp();

    await waitFor(() => {
      expect(screen.getByText('mise run dev:naive')).toBeInTheDocument();
      expect(screen.getByRole('heading', { name: 'ガードあり (backend-guarded)' })).toBeInTheDocument();
    });
  });
});
