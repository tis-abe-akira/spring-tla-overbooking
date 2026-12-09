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

describe('OverbookingLabPage view mode switching, quiet summary strip, and error handling', () => {
  it('switches between 並列比較, ガードなし, and ガードあり with zero idle narrative noise', async () => {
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
      expect(screen.getByRole('heading', { name: 'ガードなし' })).toBeInTheDocument();
      expect(screen.getByRole('heading', { name: 'ガードあり' })).toBeInTheDocument();
    });

    // Idle state hides summary strip and shows only one pair of action buttons in the top bar
    expect(screen.queryByRole('complementary', { name: 'インシデント診断' })).not.toBeInTheDocument();
    expect(screen.getAllByRole('button', { name: /同時10件アタック/ })).toHaveLength(1);
    expect(screen.getAllByRole('button', { name: /リセット/ })).toHaveLength(1);

    // Overview & TLA+ specs live inside the ? popover
    await user.click(screen.getByRole('button', { name: 'この実験の概要を表示' }));
    expect(screen.getByText('8081: OverbookingBug.tla')).toBeVisible();
    expect(screen.getByText('8082: OverbookingSafe.tla')).toBeVisible();

    const naiveToggle = screen.getByRole('button', { name: 'ガードなし' });
    await user.click(naiveToggle);

    expect(naiveToggle).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByRole('heading', { name: 'ガードなし' })).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'ガードあり' })).not.toBeInTheDocument();
    // Single-pane mode renders panel-level actions
    expect(screen.getAllByRole('button', { name: /同時10件アタック/ })).toHaveLength(1);

    const guardedToggle = screen.getByRole('button', { name: 'ガードあり' });
    await user.click(guardedToggle);

    expect(guardedToggle).toHaveAttribute('aria-pressed', 'true');
    await waitFor(() => {
      expect(screen.getByRole('heading', { name: 'ガードあり' })).toBeInTheDocument();
    });
    expect(screen.queryByRole('heading', { name: 'ガードなし' })).not.toBeInTheDocument();

    const compareToggle = screen.getByRole('button', { name: '並列比較' });
    await user.click(compareToggle);
    expect(compareToggle).toHaveAttribute('aria-pressed', 'true');
    await waitFor(() => {
      expect(screen.getByRole('heading', { name: 'ガードなし' })).toBeInTheDocument();
      expect(screen.getByRole('heading', { name: 'ガードあり' })).toBeInTheDocument();
    });
  });

  it('reveals summary strip after burst, opens ? diagnosis popover, and runs guarded retry wave', async () => {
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
      expect(screen.getByRole('button', { name: '同時10件アタック' })).toBeInTheDocument();
    });

    await user.click(screen.getByRole('button', { name: '同時10件アタック' }));

    const retryButton = await screen.findByRole('button', {
      name: '8082 をリトライで埋める',
    });
    expect(retryButton).toBeInTheDocument();
    expect(screen.getByText('8081 は +4 件超過 · 8082 は 5 / 6 で上限維持')).toBeInTheDocument();

    // Open ? diagnosis popover
    await user.click(screen.getByRole('button', { name: '診断の詳細を表示' }));
    expect(screen.getByRole('region', { name: '何が起きたか' })).toBeVisible();
    expect(screen.getByText('OverbookingBug.tla')).toBeVisible();
    expect(screen.getByText('OverbookingSafe.tla')).toBeVisible();

    await user.click(retryButton);

    await waitFor(() => {
      expect(screen.getByText('2 種の 409 ガード確認済み')).toBeInTheDocument();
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
      expect(screen.getByRole('heading', { name: 'ガードあり' })).toBeInTheDocument();
    });
  });
});
