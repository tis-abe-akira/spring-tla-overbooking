import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import {
  BACKENDS,
  summarizeBurst,
  type BurstAttemptResult,
  type EventDetail,
} from '../lib/overbooking';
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
  it('renders clean header, single-line telemetry, ? popovers, and single-pane actions when showPanelActions is true', async () => {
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
        showPanelActions
        isBurstRunning={false}
        isResetting={false}
        isReservingSingle={false}
        onBurstAttack={onBurstAttack}
        onReset={onReset}
        onReserveSingle={onReserveSingle}
      />,
    );

    expect(screen.getByRole('heading', { name: 'ガードあり' })).toBeInTheDocument();
    expect(screen.getByText(':8082')).toBeInTheDocument();
    expect(screen.getByText('正常 · 残 4')).toBeInTheDocument();
    expect(screen.getByText('DB実件数 2')).toBeInTheDocument();
    expect(screen.getByText('v2')).toBeInTheDocument();
    expect(screen.queryByText('不整合')).not.toBeInTheDocument();
    expect(screen.getByText('許容+1')).toBeInTheDocument();
    expect(screen.getByText('上限 6')).toBeInTheDocument();
    expect(screen.getByText('STANDBY')).toBeInTheDocument();

    // Backend mechanism lives in ? popover
    await user.click(screen.getByRole('button', { name: 'ガードありの仕組みを表示' }));
    expect(screen.getByText('JdbcClient 楽観ロック (CAS)')).toBeVisible();

    // Invariant details live in ? popover
    await user.click(screen.getByRole('button', { name: '不変条件の説明を表示' }));
    expect(screen.getByText(/reservedCount <= capacity \(5\) \+ overbookingLimit \(1\)/)).toBeVisible();

    await user.click(screen.getByRole('button', { name: /同時10件アタック/ }));
    expect(onBurstAttack).toHaveBeenCalledTimes(1);

    await user.click(screen.getByRole('button', { name: /リセット/ }));
    expect(onReset).toHaveBeenCalledTimes(1);

    await user.click(screen.getByText(/手動予約・予約一覧/));
    const input = screen.getByLabelText(/ゲスト名/);
    await user.type(input, 'Alice');
    await user.click(screen.getByRole('button', { name: /1件予約/ }));

    expect(onReserveSingle).toHaveBeenCalledWith('Alice');
    expect(input).toHaveValue('');
  });

  it('omits duplicate panel burst/reset buttons when showPanelActions is false and shows 不整合 on mismatch', () => {
    render(
      <BackendPanel
        meta={BACKENDS.naive}
        event={createEventDetail({
          reservedCount: 4,
          actualReservationCount: 5,
          countConsistent: false,
        })}
        burstSummary={null}
        singleFeedback={null}
        showPanelActions={false}
        isBurstRunning={false}
        isResetting={false}
        isReservingSingle={false}
        onBurstAttack={vi.fn()}
        onReset={vi.fn()}
        onReserveSingle={vi.fn()}
      />,
    );

    expect(screen.queryByRole('button', { name: /同時10件アタック/ })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /リセット/ })).not.toBeInTheDocument();
    expect(screen.getByText('不整合')).toBeInTheDocument();
  });

  it('renders 5 base seats, 1 buffer seat, and 4 overflow tiles past the invariant wall when overbooked', () => {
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
        showPanelActions={false}
        isBurstRunning={false}
        isResetting={false}
        isReservingSingle={false}
        onBurstAttack={vi.fn()}
        onReset={vi.fn()}
        onReserveSingle={vi.fn()}
      />,
    );

    const alert = screen.getByRole('alert');
    expect(alert).toHaveTextContent('オーバーブッキング +4');

    const allowedList = screen.getByRole('list', { name: '上限内スロット 1 から 6' });
    expect(within(allowedList).getAllByRole('listitem')).toHaveLength(6);
    expect(within(allowedList).getByText('許容+1')).toBeInTheDocument();

    const overflowList = screen.getByRole('list', { name: '上限超過スロット 4 件' });
    expect(within(overflowList).getAllByRole('listitem')).toHaveLength(4);
    expect(within(overflowList).getByText('#7 超過')).toBeInTheDocument();
    expect(within(overflowList).getByText('#10 超過')).toBeInTheDocument();
  });

  it('renders 10 timeline lanes, quiet 409 summary line, and switches the RFC 9457 inspector when clicking lanes', async () => {
    const user = userEvent.setup();
    const attempts: BurstAttemptResult[] = [
      ...Array.from({ length: 6 }, (_, idx): BurstAttemptResult => ({
        kind: 'confirmed',
        requestIndex: idx + 1,
        startedAtMs: idx * 0.5,
        finishedAtMs: 12 + idx * 1.5,
        durationMs: 12 + idx,
        guestName: `Guest-${String(idx + 1).padStart(2, '0')}`,
        status: 201,
        reservation: {
          id: idx + 1,
          eventId: 1,
          guestName: `Guest-${String(idx + 1).padStart(2, '0')}`,
          createdAt: '2026-12-09T01:00:00.000Z',
          reservedCount: idx + 1,
          version: idx + 1,
        },
      })),
      {
        kind: 'conflict',
        requestIndex: 7,
        startedAtMs: 1.0,
        finishedAtMs: 16.5,
        durationMs: 15.5,
        guestName: 'Guest-07',
        status: 409,
        problem: {
          status: 409,
          title: 'Optimistic lock conflict',
          detail: 'Concurrent update detected for event 1.',
          type: 'urn:overbooking:optimistic-lock-conflict',
          errorCode: 'OPTIMISTIC_LOCK_CONFLICT',
        },
      },
      ...Array.from({ length: 3 }, (_, offset): BurstAttemptResult => ({
        kind: 'conflict',
        requestIndex: 8 + offset,
        startedAtMs: 1.5 + offset * 0.5,
        finishedAtMs: 20 + offset * 2,
        durationMs: 18.5 + offset * 1.5,
        guestName: `Guest-${String(8 + offset).padStart(2, '0')}`,
        status: 409,
        problem: {
          status: 409,
          title: 'Event capacity exceeded',
          detail: 'Event 1 has reached maxAllowed (6).',
          type: 'urn:overbooking:capacity-exceeded',
          errorCode: 'EVENT_CAPACITY_EXCEEDED',
        },
      })),
    ];

    const summary = summarizeBurst('2026-12-09T01:00:00.000Z', attempts);

    render(
      <BackendPanel
        meta={BACKENDS.guarded}
        event={createEventDetail({
          reservedCount: 6,
          actualReservationCount: 6,
          version: 6,
          reservations: Array.from({ length: 6 }, (_, idx) => ({
            id: idx + 1,
            eventId: 1,
            guestName: `Guest-${String(idx + 1).padStart(2, '0')}`,
            createdAt: '2026-12-09T01:00:00.000Z',
          })),
        })}
        burstSummary={summary}
        singleFeedback={null}
        showPanelActions={false}
        isBurstRunning={false}
        isResetting={false}
        isReservingSingle={false}
        onBurstAttack={vi.fn()}
        onReset={vi.fn()}
        onReserveSingle={vi.fn()}
      />,
    );

    expect(screen.getByText('満席 · 上限遵守')).toBeInTheDocument();
    expect(screen.getByText('409 で 4 件をブロック（LOCK 1 / FULL 3）')).toBeInTheDocument();

    const laneGroup = screen.getByRole('group', { name: 'リクエストレーン一覧' });
    const laneButtons = within(laneGroup).getAllByRole('button');
    expect(laneButtons).toHaveLength(10);

    // Auto-selects the first conflict lane (#07 OPTIMISTIC_LOCK_CONFLICT)
    expect(laneButtons[6]).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByText('OPTIMISTIC_LOCK_CONFLICT')).toBeInTheDocument();
    expect(screen.getByText('urn:overbooking:optimistic-lock-conflict')).toBeInTheDocument();

    // Clicking lane #08 switches inspector to EVENT_CAPACITY_EXCEEDED
    await user.click(laneButtons[7]!);
    expect(laneButtons[7]).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByText('EVENT_CAPACITY_EXCEEDED')).toBeInTheDocument();
    expect(screen.getByText('urn:overbooking:capacity-exceeded')).toBeInTheDocument();
    expect(screen.getByText('Event 1 has reached maxAllowed (6).')).toBeInTheDocument();

    // Clicking lane #01 switches inspector to HTTP 201 Created details
    await user.click(laneButtons[0]!);
    expect(laneButtons[0]).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByText(/Lane #01 · HTTP 201 Created/)).toBeInTheDocument();
  });
});
