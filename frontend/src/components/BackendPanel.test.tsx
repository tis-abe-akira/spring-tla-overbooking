import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import { BACKENDS, type BurstSummary, type EventDetail } from '../lib/overbooking';
import { BackendPanel } from './BackendPanel';

function createEventDetail(overrides: Partial<EventDetail> = {}): EventDetail {
  return {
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
        id: 1,
        eventId: 1,
        guestName: 'Guest-01',
        createdAt: '2026-12-09T01:00:00.000Z',
      },
      {
        id: 2,
        eventId: 1,
        guestName: 'Guest-02',
        createdAt: '2026-12-09T01:00:01.000Z',
      },
    ],
    ...overrides,
  };
}

describe('BackendPanel', () => {
  it('renders normal status, KPI counters, and triggers burst/reset/single actions', async () => {
    const user = userEvent.setup();
    const onBurstAttack = vi.fn();
    const onReset = vi.fn();
    const onReserveSingle = vi.fn();

    render(
      <BackendPanel
        meta={BACKENDS.guarded}
        event={createEventDetail()}
        burstSummary={null}
        singleFeedback={null}
        isBurstRunning={false}
        isResetting={false}
        isReservingSingle={false}
        onBurstAttack={onBurstAttack}
        onReset={onReset}
        onReserveSingle={onReserveSingle}
      />,
    );

    expect(screen.getByText('正常')).toBeInTheDocument();
    expect(screen.getAllByText('2 / 6').length).toBeGreaterThanOrEqual(1);
    expect(screen.getByText('5 + 1')).toBeInTheDocument();
    expect(screen.getByText('整合')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /同時10件予約アタック/ }));
    expect(onBurstAttack).toHaveBeenCalledTimes(1);

    await user.click(screen.getByRole('button', { name: /データリセット/ }));
    expect(onReset).toHaveBeenCalledTimes(1);

    const input = screen.getByLabelText(/ゲスト名/);
    await user.type(input, 'Alice');
    await user.click(screen.getByRole('button', { name: /1件予約/ }));

    expect(onReserveSingle).toHaveBeenCalledWith('Alice');
    expect(input).toHaveValue('');
  });

  it('displays overbooking alert banner and overflow metrics when maxAllowed is exceeded', () => {
    const reservations = Array.from({ length: 10 }, (_, idx) => ({
      id: idx + 1,
      eventId: 1,
      guestName: `Guest-${String(idx + 1).padStart(2, '0')}`,
      createdAt: '2026-12-09T01:00:00.000Z',
    }));

    render(
      <BackendPanel
        meta={BACKENDS.naive}
        event={createEventDetail({
          reservedCount: 10,
          actualReservationCount: 10,
          overbooked: true,
          reservations,
        })}
        burstSummary={null}
        singleFeedback={null}
        isBurstRunning={false}
        isResetting={false}
        isReservingSingle={false}
        onBurstAttack={vi.fn()}
        onReset={vi.fn()}
        onReserveSingle={vi.fn()}
      />,
    );

    const alert = screen.getByRole('alert');
    expect(alert).toHaveTextContent('オーバーブッキング発生！');
    expect(alert).toHaveTextContent('上限 6 件を 4 件超過');
    expect(screen.getByText('10 / 6')).toBeInTheDocument();
  });

  it('renders burst summary counts and RFC 9457 ProblemDetail details on 409 conflicts', () => {
    const summary: BurstSummary = {
      startedAt: '2026-12-09T01:00:00.000Z',
      total: 10,
      confirmed: 6,
      conflicts: 4,
      errors: 0,
      sampleProblem: {
        status: 409,
        title: 'Event capacity exceeded',
        detail: 'Event 1 has reached maxAllowed (6).',
        type: 'urn:overbooking:capacity-exceeded',
        errorCode: 'EVENT_CAPACITY_EXCEEDED',
      },
      attempts: [],
    };

    render(
      <BackendPanel
        meta={BACKENDS.guarded}
        event={createEventDetail({
          reservedCount: 6,
          actualReservationCount: 6,
          version: 6,
        })}
        burstSummary={summary}
        singleFeedback={null}
        isBurstRunning={false}
        isResetting={false}
        isReservingSingle={false}
        onBurstAttack={vi.fn()}
        onReset={vi.fn()}
        onReserveSingle={vi.fn()}
      />,
    );

    expect(screen.getByText('満席（上限遵守）')).toBeInTheDocument();
    expect(screen.getByText('確定 6 件')).toBeInTheDocument();
    expect(screen.getByText('409 競合拒否 4 件')).toBeInTheDocument();
    expect(screen.getByText('EVENT_CAPACITY_EXCEEDED')).toBeInTheDocument();
    expect(screen.getByText('urn:overbooking:capacity-exceeded')).toBeInTheDocument();
    expect(screen.getByText('Event 1 has reached maxAllowed (6).')).toBeInTheDocument();
  });
});
