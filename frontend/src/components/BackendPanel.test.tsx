import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import {
  BACKENDS,
  type DoubleSubmitSummary,
  type EventDetail,
  type SimulationResult,
} from '../lib/overbooking';
import { BackendPanel } from './BackendPanel';

function createEventDetail(overrides: Partial<EventDetail> = {}): EventDetail {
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

function createSimulationResult(
  event: EventDetail,
  overrides: Partial<SimulationResult> = {},
): SimulationResult {
  return {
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
    event,
    attempts: [
      {
        requestIndex: 1,
        guestName: 'SimGuest-Prem-001',
        tier: 'PREMIUM',
        outcome: 'CONFIRMED',
        httpStatus: 201,
        errorCode: null,
        reservationId: 1,
        overtakenCount: 0,
        casRetries: 1,
        queueWaitMs: 12,
        durationMs: 25,
        detail: null,
      },
      {
        requestIndex: 2,
        guestName: 'SimGuest-Std-001',
        tier: 'STANDARD',
        outcome: 'CONFIRMED',
        httpStatus: 201,
        errorCode: null,
        reservationId: 2,
        overtakenCount: 3,
        casRetries: 4,
        queueWaitMs: 55,
        durationMs: 70,
        detail: null,
      },
      {
        requestIndex: 3,
        guestName: 'SimGuest-Dup-001',
        tier: 'STANDARD',
        outcome: 'DUPLICATE',
        httpStatus: 409,
        errorCode: 'DUPLICATE_RESERVATION',
        reservationId: null,
        overtakenCount: 0,
        casRetries: 0,
        queueWaitMs: 8,
        durationMs: 14,
        detail: 'Duplicate guest SimGuest-Dup-001',
      },
      {
        requestIndex: 4,
        guestName: 'SimGuest-Std-150',
        tier: 'STANDARD',
        outcome: 'FULL',
        httpStatus: 409,
        errorCode: 'EVENT_CAPACITY_EXCEEDED',
        reservationId: null,
        overtakenCount: 1,
        casRetries: 0,
        queueWaitMs: 40,
        durationMs: 46,
        detail: 'Standard capacity (100) reached.',
      },
    ],
    ...overrides,
  };
}

describe('BackendPanel v2', () => {
  it('renders calm initial state with gauge, 4-cell strip, placeholder, ? popovers, and single-pane actions', async () => {
    const user = userEvent.setup();
    const onSimulate = vi.fn();
    const onDoubleSubmit = vi.fn();
    const onReset = vi.fn();
    const onReserveSingle = vi.fn();

    render(
      <BackendPanel
        meta={BACKENDS.guarded}
        event={createEventDetail()}
        simulationResult={null}
        doubleSubmitSummary={null}
        lastExperimentKind={null}
        singleFeedback={null}
        showPanelActions
        isSimulating={false}
        isDoubleSubmitting={false}
        isResetting={false}
        isReservingSingle={false}
        onSimulate={onSimulate}
        onDoubleSubmit={onDoubleSubmit}
        onReset={onReset}
        onReserveSingle={onReserveSingle}
      />,
    );

    expect(screen.getByRole('heading', { name: 'ガードあり' })).toBeInTheDocument();
    expect(screen.getByText(':8082')).toBeInTheDocument();
    expect(screen.getByText('正常 · 残 110')).toBeInTheDocument();
    expect(screen.getByText('DB実件数 0')).toBeInTheDocument();
    expect(screen.getByText('v0')).toBeInTheDocument();
    expect(
      screen.getByText('200件バースト (5:95) を実行するとランク別集計が表示されます'),
    ).toBeInTheDocument();

    // 4-cell invariant strip shows quiet defaults
    const strip = screen.getByLabelText('不変条件サマリー');
    expect(within(strip).getByText('超過')).toBeInTheDocument();
    expect(within(strip).getByText('重複')).toBeInTheDocument();
    expect(within(strip).getByText('予備枠侵入')).toBeInTheDocument();
    expect(within(strip).getByText('最大追い越し')).toBeInTheDocument();
    expect(within(strip).getByText('—')).toBeInTheDocument();

    // ? popovers open on demand
    await user.click(screen.getByRole('button', { name: 'ガードありの仕組みを表示' }));
    expect(
      screen.getByText('K=3 優先ゲート + CAS + UNIQUE(event_id, guest_name)'),
    ).toBeVisible();

    await user.click(screen.getByRole('button', { name: '不変条件と枠ルールの説明を表示' }));
    expect(screen.getByText(/STANDARD は正式枠 100 まで/)).toBeVisible();

    // Single-pane buttons fire callbacks
    await user.click(screen.getByRole('button', { name: /200件バースト \(5:95\)/ }));
    expect(onSimulate).toHaveBeenCalledTimes(1);

    await user.click(screen.getByRole('button', { name: /^同名2並列（ガードあり/ }));
    expect(onDoubleSubmit).toHaveBeenCalledTimes(1);

    await user.click(screen.getByRole('button', { name: /リセット/ }));
    expect(onReset).toHaveBeenCalledTimes(1);

    // Manual drawer supports tier selection and single reservation
    await user.click(screen.getByText(/手動予約/));
    await user.type(screen.getByLabelText(/ゲスト名/), 'Alice');
    await user.selectOptions(screen.getByLabelText(/ランク/), 'PREMIUM');
    await user.click(screen.getByRole('button', { name: /1件予約/ }));

    expect(onReserveSingle).toHaveBeenCalledWith('Alice', 'PREMIUM');
  });

  it('renders 2-row TierSummaryTable, K=3 telemetry, and interactive 4-tab SimulationDrilldown after simulation', async () => {
    const user = userEvent.setup();
    const guardedEvent = createEventDetail({
      reservedCount: 101,
      actualReservationCount: 101,
      version: 101,
      premiumConfirmedCount: 10,
      standardConfirmedCount: 91,
    });
    const simulation = createSimulationResult(guardedEvent);

    render(
      <BackendPanel
        meta={BACKENDS.guarded}
        event={guardedEvent}
        simulationResult={simulation}
        doubleSubmitSummary={null}
        lastExperimentKind="simulation"
        singleFeedback={null}
        showPanelActions={false}
        isSimulating={false}
        isDoubleSubmitting={false}
        isResetting={false}
        isReservingSingle={false}
        onSimulate={vi.fn()}
        onDoubleSubmit={vi.fn()}
        onReset={vi.fn()}
        onReserveSingle={vi.fn()}
      />,
    );

    // Hero telemetry includes simulation duration & CAS retries
    expect(screen.getByText('所要 128.7ms')).toBeInTheDocument();
    expect(screen.getByText('CASリトライ 208')).toBeInTheDocument();

    // 4-cell strip shows max overtakes out of 3
    expect(screen.getByText('3 / 3')).toBeInTheDocument();

    // Tier summary table renders PREMIUM (5%) and STANDARD (95%) rows
    const summaryRegion = screen.getByRole('region', {
      name: 'ガードあり (8082) ランク別集計（200件バースト）',
    });
    expect(within(summaryRegion).getByText('PREMIUM (5%)')).toBeInTheDocument();
    expect(within(summaryRegion).getByText('STANDARD (95%)')).toBeInTheDocument();
    expect(within(summaryRegion).getByText('67.6ms')).toBeInTheDocument();
    expect(within(summaryRegion).getByText('90.8ms')).toBeInTheDocument();

    // Open drilldown drawer
    await user.click(screen.getByText(/詳細ドリルダウン/));

    // Tab 1: 違反ケース (0 violations on guarded)
    expect(screen.getByText('不変条件違反は 0 件です')).toBeInTheDocument();

    // Keyboard ArrowRight switches to Tab 2: 優先追い越し
    const violationsTab = screen.getByRole('tab', { name: '違反ケース' });
    violationsTab.focus();
    await user.keyboard('{ArrowRight}');
    expect(screen.getByRole('tab', { name: '優先追い越し' })).toHaveAttribute(
      'aria-selected',
      'true',
    );
    expect(screen.getByText('SimGuest-Std-001')).toBeInTheDocument();

    // Click Tab 3: 409 拒否内訳
    await user.click(screen.getByRole('tab', { name: '409 拒否内訳' }));
    expect(screen.getByText('DUPLICATE_RESERVATION')).toBeInTheDocument();
    expect(screen.getByText('EVENT_CAPACITY_EXCEEDED')).toBeInTheDocument();

    // Click Tab 4: 全件検索 and filter by tier & query
    await user.click(screen.getByRole('tab', { name: '全件検索' }));
    expect(screen.getByText('表示 4 / 全 4 件')).toBeInTheDocument();

    const searchRegion = screen.getByRole('tabpanel');
    await user.click(within(searchRegion).getByRole('button', { name: 'PREMIUM' }));
    expect(screen.getByText('表示 1 / 全 1 件')).toBeInTheDocument();
    expect(screen.getByText('SimGuest-Prem-001')).toBeInTheDocument();

    await user.click(within(searchRegion).getByRole('button', { name: 'すべて' }));
    await user.type(screen.getByPlaceholderText('ゲスト名で検索…'), 'Dup');
    expect(screen.getByText('表示 1 / 全 1 件')).toBeInTheDocument();
    expect(screen.getByText('SimGuest-Dup-001')).toBeInTheDocument();
  });

  it('highlights naive violations in StatusPill, invariant strip, and 違反ケース drilldown tab', async () => {
    const user = userEvent.setup();
    const reservations = [
      ...Array.from({ length: 99 }, (_, index) => ({
        id: index + 1,
        eventId: 1,
        guestName: `Std-${index + 1}`,
        tier: 'STANDARD' as const,
        createdAt: '2026-12-09T01:00:00.000Z',
      })),
      {
        id: 100,
        eventId: 1,
        guestName: 'DupGuest',
        tier: 'STANDARD' as const,
        createdAt: '2026-12-09T01:00:01.000Z',
      },
      {
        id: 101,
        eventId: 1,
        guestName: 'DupGuest',
        tier: 'STANDARD' as const,
        createdAt: '2026-12-09T01:00:02.000Z',
      },
    ];

    render(
      <BackendPanel
        meta={BACKENDS.naive}
        event={createEventDetail({
          reservedCount: 101,
          actualReservationCount: 101,
          overbooked: false,
          standardConfirmedCount: 101,
          duplicateGuestCount: 1,
          bufferViolationsCount: 1,
          reservations,
        })}
        simulationResult={null}
        doubleSubmitSummary={null}
        lastExperimentKind={null}
        singleFeedback={null}
        showPanelActions={false}
        isSimulating={false}
        isDoubleSubmitting={false}
        isResetting={false}
        isReservingSingle={false}
        onSimulate={vi.fn()}
        onDoubleSubmit={vi.fn()}
        onReset={vi.fn()}
        onReserveSingle={vi.fn()}
      />,
    );

    // StatusPill reports 不変条件違反 when duplicate/buffer violated even without overflow > 110
    expect(screen.getByRole('alert')).toHaveTextContent('不変条件違反');
    expect(screen.getByText('1 名')).toBeInTheDocument();
    expect(screen.getByText('1 件')).toBeInTheDocument();

    await user.click(screen.getByText(/詳細ドリルダウン/));
    expect(screen.getByText('同名重複（1 名）')).toBeInTheDocument();
    expect(screen.getByText('STANDARD の予備枠侵入（1 件）')).toBeInTheDocument();
    expect(screen.getAllByText(/DupGuest/).length).toBeGreaterThanOrEqual(2);
  });

  it('displays RFC 9457 errorCode and messageKey in ProblemDetailBox for both double-submit and manual conflicts', () => {
    const doubleSubmitSummary: DoubleSubmitSummary = {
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
    };

    render(
      <BackendPanel
        meta={BACKENDS.guarded}
        event={createEventDetail({ reservedCount: 1, actualReservationCount: 1, version: 1 })}
        simulationResult={null}
        doubleSubmitSummary={doubleSubmitSummary}
        lastExperimentKind="double-submit"
        singleFeedback={{
          kind: 'conflict',
          problem: {
            status: 409,
            title: 'Event capacity exceeded',
            detail: 'Standard capacity reached.',
            type: 'urn:overbooking:capacity-exceeded',
            errorCode: 'EVENT_CAPACITY_EXCEEDED',
            messageKey: 'error.overbooking.capacity_exceeded',
          },
        }}
        showPanelActions={false}
        isSimulating={false}
        isDoubleSubmitting={false}
        isResetting={false}
        isReservingSingle={false}
        onSimulate={vi.fn()}
        onDoubleSubmit={vi.fn()}
        onReset={vi.fn()}
        onReserveSingle={vi.fn()}
      />,
    );

    expect(screen.getByText(/同名2並列（DoubleSubmit-Alice · STANDARD）/)).toBeInTheDocument();
    expect(screen.getByText('DUPLICATE_RESERVATION')).toBeInTheDocument();
    expect(screen.getByText('error.overbooking.duplicate_reservation')).toBeInTheDocument();
    expect(screen.getByText('EVENT_CAPACITY_EXCEEDED')).toBeInTheDocument();
    expect(screen.getByText('error.overbooking.capacity_exceeded')).toBeInTheDocument();
  });
});
