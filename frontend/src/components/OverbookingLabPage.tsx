import { useRef, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  ApiError,
  createReservation,
  resetEvent,
  runDoubleSubmit,
  runSimulation,
} from '../api/client';
import { eventDetailQueryKey, eventDetailQueryOptions } from '../api/queries';
import { buildLabNarrative } from '../lib/narrative';
import {
  BACKENDS,
  DEFAULT_DOUBLE_SUBMIT_GUEST,
  DEFAULT_EVENT_ID,
  visibleTargetsForMode,
  type ApplicantTier,
  type BackendTarget,
  type DoubleSubmitSummary,
  type SimulationResult,
} from '../lib/overbooking';
import { useViewMode } from '../lib/viewModeContext';
import {
  BackendPanel,
  type SingleReservationFeedback,
} from './BackendPanel';
import { ErrorBand } from './ErrorBand';
import { HelpPopover } from './HelpPopover';
import { IncidentNarrative } from './IncidentNarrative';

function useBackendPanelController(target: BackendTarget, enabled: boolean) {
  const queryClient = useQueryClient();
  const [simulationResult, setSimulationResult] = useState<SimulationResult | null>(null);
  const [doubleSubmitSummary, setDoubleSubmitSummary] = useState<DoubleSubmitSummary | null>(null);
  const [lastExperimentKind, setLastExperimentKind] = useState<
    'simulation' | 'double-submit' | null
  >(null);
  const [singleFeedback, setSingleFeedback] = useState<SingleReservationFeedback | null>(null);

  const query = useQuery({
    ...eventDetailQueryOptions(target, DEFAULT_EVENT_ID),
    enabled,
  });

  const invalidate = () =>
    queryClient.invalidateQueries({
      queryKey: eventDetailQueryKey(target, DEFAULT_EVENT_ID),
    });

  const simulationMutation = useMutation({
    mutationFn: () => runSimulation(target, DEFAULT_EVENT_ID),
    onSuccess: (result) => {
      setSimulationResult(result);
      setLastExperimentKind('simulation');
      setSingleFeedback(null);
      queryClient.setQueryData(eventDetailQueryKey(target, DEFAULT_EVENT_ID), result.event);
    },
    onError: (error) => {
      const message = error instanceof Error ? error.message : 'シミュレーション実行に失敗しました';
      setSingleFeedback({ kind: 'error', message });
    },
  });

  const doubleSubmitMutation = useMutation({
    mutationFn: ({
      guestName,
      tier,
    }: {
      readonly guestName?: string;
      readonly tier?: ApplicantTier;
    }) => runDoubleSubmit(target, DEFAULT_EVENT_ID, guestName, tier),
    onSuccess: async (summary) => {
      setDoubleSubmitSummary(summary);
      setLastExperimentKind('double-submit');
      setSingleFeedback(null);
      await invalidate();
    },
    onError: (error) => {
      const message = error instanceof Error ? error.message : '同名2並列リクエストに失敗しました';
      setSingleFeedback({ kind: 'error', message });
    },
  });

  const resetMutation = useMutation({
    mutationFn: () => resetEvent(target, DEFAULT_EVENT_ID),
    onSuccess: (updated) => {
      setSimulationResult(null);
      setDoubleSubmitSummary(null);
      setLastExperimentKind(null);
      setSingleFeedback(null);
      queryClient.setQueryData(eventDetailQueryKey(target, DEFAULT_EVENT_ID), updated);
    },
  });

  const singleMutation = useMutation({
    mutationFn: ({
      guestName,
      tier,
    }: {
      readonly guestName: string;
      readonly tier: ApplicantTier;
    }) => createReservation(target, DEFAULT_EVENT_ID, guestName, tier),
    onSuccess: async (confirmation) => {
      setSingleFeedback({
        kind: 'confirmed',
        guestName: confirmation.guestName,
        tier: confirmation.tier,
        reservationId: confirmation.id,
      });
      await invalidate();
    },
    onError: async (error) => {
      if (error instanceof ApiError && error.status === 409 && error.problem !== null) {
        setSingleFeedback({ kind: 'conflict', problem: error.problem });
      } else {
        const message = error instanceof Error ? error.message : '予約リクエストに失敗しました';
        setSingleFeedback({ kind: 'error', message });
      }
      await invalidate();
    },
  });

  return {
    meta: BACKENDS[target],
    query,
    simulationResult,
    doubleSubmitSummary,
    lastExperimentKind,
    singleFeedback,
    isSimulating: simulationMutation.isPending,
    isDoubleSubmitting: doubleSubmitMutation.isPending,
    isResetting: resetMutation.isPending,
    isReservingSingle: singleMutation.isPending,
    runSimulate: () => simulationMutation.mutateAsync(),
    runDoubleSubmit: (guestName?: string, tier?: ApplicantTier) =>
      doubleSubmitMutation.mutateAsync({ guestName, tier }),
    runReset: () => resetMutation.mutateAsync(),
    reserveSingle: async (guestName: string, tier: ApplicantTier) => {
      try {
        await singleMutation.mutateAsync({ guestName, tier });
      } catch {
        // Error feedback is set in onError.
      }
    },
  };
}

export function OverbookingLabPage() {
  const { viewMode } = useViewMode();
  const visibleTargets = visibleTargetsForMode(viewMode);
  const showNaive = visibleTargets.includes('naive');
  const showGuarded = visibleTargets.includes('guarded');
  const bufferVipSeqRef = useRef(0);

  const naive = useBackendPanelController('naive', showNaive);
  const guarded = useBackendPanelController('guarded', showGuarded);

  const isAnyBusy =
    naive.isSimulating ||
    naive.isDoubleSubmitting ||
    naive.isResetting ||
    naive.isReservingSingle ||
    guarded.isSimulating ||
    guarded.isDoubleSubmitting ||
    guarded.isResetting ||
    guarded.isReservingSingle;

  function handleCompareSimulate() {
    void Promise.allSettled([naive.runSimulate(), guarded.runSimulate()]);
  }

  function handleCompareDoubleSubmit() {
    void Promise.allSettled([
      naive.runDoubleSubmit(DEFAULT_DOUBLE_SUBMIT_GUEST, 'STANDARD'),
      guarded.runDoubleSubmit(DEFAULT_DOUBLE_SUBMIT_GUEST, 'STANDARD'),
    ]);
  }

  function handleCompareReset() {
    bufferVipSeqRef.current = 0;
    void Promise.allSettled([naive.runReset(), guarded.runReset()]);
  }

  function handleBookPremiumBuffer() {
    bufferVipSeqRef.current += 1;
    const guestName = `BufferVip-${String(bufferVipSeqRef.current).padStart(2, '0')}`;
    void guarded.reserveSingle(guestName, 'PREMIUM');
  }

  const narrative = buildLabNarrative({
    viewMode,
    naiveEvent: naive.query.data ?? null,
    guardedEvent: guarded.query.data ?? null,
    naiveSimulation: naive.simulationResult,
    guardedSimulation: guarded.simulationResult,
    naiveDoubleSubmit: naive.doubleSubmitSummary,
    guardedDoubleSubmit: guarded.doubleSubmitSummary,
  });

  const controllers = visibleTargets.map((target) => (target === 'naive' ? naive : guarded));

  return (
    <>
      <section className="action-bar">
        <div className="action-bar__title-group">
          <h1 className="action-bar__title">オーバーブッキング比較デモ</h1>
          <HelpPopover label="この実験の概要を表示" title="オーバーブッキング比較デモ">
            <p>
              正式枠 100 + PREMIUM 予備枠 10 = 上限 110 に対し、PREMIUM 5% : STANDARD 95% の 200
              並列バーストを実行し、追い越し上限 K = 3・同名重複禁止・CAS 原子更新の挙動を比較します。
            </p>
            <div className="help-popover__chips">
              <span className="spec-chip">8081: OverbookingBug.tla</span>
              <span className="spec-chip">8082: OverbookingSafe.tla</span>
            </div>
          </HelpPopover>
        </div>

        {viewMode === 'compare' ? (
          <div className="action-bar__actions">
            <button
              type="button"
              className="button button-primary"
              disabled={isAnyBusy}
              onClick={handleCompareSimulate}
            >
              200件バースト (5:95)
            </button>
            <button
              type="button"
              className="button button-secondary"
              disabled={isAnyBusy}
              onClick={handleCompareDoubleSubmit}
            >
              同名2並列
            </button>
            <button
              type="button"
              className="button button-secondary"
              disabled={isAnyBusy}
              onClick={handleCompareReset}
            >
              リセット
            </button>
          </div>
        ) : null}
      </section>

      <IncidentNarrative
        narrative={narrative}
        isBusy={isAnyBusy}
        onBookPremiumBuffer={handleBookPremiumBuffer}
      />

      <div
        className={
          viewMode === 'compare'
            ? 'comparison-grid'
            : 'comparison-grid comparison-grid--single'
        }
      >
        {controllers.map((controller) => {
          if (controller.query.isPending) {
            return (
              <div key={controller.meta.target} className="loading-card">
                {controller.meta.label} からイベント状態を取得中…
              </div>
            );
          }

          if (controller.query.isError) {
            const message =
              controller.query.error instanceof Error
                ? controller.query.error.message
                : 'サーバーに接続できませんでした';
            return (
              <ErrorBand
                key={controller.meta.target}
                meta={controller.meta}
                message={message}
                onRetry={() => {
                  void controller.query.refetch();
                }}
              />
            );
          }

          return (
            <BackendPanel
              key={controller.meta.target}
              meta={controller.meta}
              event={controller.query.data}
              simulationResult={controller.simulationResult}
              doubleSubmitSummary={controller.doubleSubmitSummary}
              lastExperimentKind={controller.lastExperimentKind}
              singleFeedback={controller.singleFeedback}
              showPanelActions={viewMode !== 'compare'}
              isSimulating={controller.isSimulating}
              isDoubleSubmitting={controller.isDoubleSubmitting}
              isResetting={controller.isResetting}
              isReservingSingle={controller.isReservingSingle}
              onSimulate={() => {
                void controller.runSimulate().catch(() => undefined);
              }}
              onDoubleSubmit={(guestName, tier) => {
                void controller.runDoubleSubmit(guestName, tier).catch(() => undefined);
              }}
              onReset={() => {
                void controller.runReset().catch(() => undefined);
              }}
              onReserveSingle={controller.reserveSingle}
            />
          );
        })}
      </div>
    </>
  );
}
