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

function mockEventResponse(name: string) {
  return new Response(
    JSON.stringify({
      id: 1,
      name,
      capacity: 5,
      overbookingLimit: 1,
      maxAllowed: 6,
      reservedCount: 0,
      actualReservationCount: 0,
      version: 0,
      overbooked: false,
      countConsistent: true,
      reservations: [],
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

describe('OverbookingLabPage view mode switching and error guidance', () => {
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
