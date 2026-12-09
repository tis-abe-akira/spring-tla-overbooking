import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  ApiError,
  createReservation,
  resetEvent,
  runConcurrentBurst,
  runRetryWave,
} from '../api/client';
import { eventDetailQueryKey, eventDetailQueryOptions } from '../api/queries';
import { buildLabNarrative } from '../lib/narrative';
import {
  BACKENDS,
  DEFAULT_EVENT_ID,
  visibleTargetsForMode,
  type BackendTarget,
  type BurstSummary,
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
  const [burstSummary, setBurstSummary] = useState<BurstSummary | null>(null);
  const [singleFeedback, setSingleFeedback] = useState<SingleReservationFeedback | null>(null);
  const [observedCapacityConflict, setObservedCapacityConflict] = useState(false);

  const query = useQuery({
    ...eventDetailQueryOptions(target, DEFAULT_EVENT_ID),
    enabled,
  });

  const invalidate = () =>
    queryClient.invalidateQueries({
      queryKey: eventDetailQueryKey(target, DEFAULT_EVENT_ID),
    });

  const burstMutation = useMutation({
    mutationFn: () => runConcurrentBurst(target, DEFAULT_EVENT_ID, 10),
    onSuccess: async (summary) => {
      setBurstSummary(summary);
      setSingleFeedback(null);
      if (summary.capacityConflicts > 0) {
        setObservedCapacityConflict(true);
      }
      await invalidate();
    },
  });

  const retryMutation = useMutation({
    mutationFn: (count: number) => runRetryWave(target, DEFAULT_EVENT_ID, count),
    onSuccess: async (summary) => {
      setBurstSummary(summary);
      setSingleFeedback(null);
      if (summary.capacityConflicts > 0) {
        setObservedCapacityConflict(true);
      }
      await invalidate();
    },
  });

  const resetMutation = useMutation({
    mutationFn: () => resetEvent(target, DEFAULT_EVENT_ID),
    onSuccess: (updated) => {
      setBurstSummary(null);
      setSingleFeedback(null);
      setObservedCapacityConflict(false);
      queryClient.setQueryData(eventDetailQueryKey(target, DEFAULT_EVENT_ID), updated);
    },
  });

  const singleMutation = useMutation({
    mutationFn: (guestName: string) => createReservation(target, DEFAULT_EVENT_ID, guestName),
    onSuccess: async (confirmation) => {
      setSingleFeedback({
        kind: 'confirmed',
        guestName: confirmation.guestName,
        reservationId: confirmation.id,
      });
      await invalidate();
    },
    onError: async (error) => {
      if (error instanceof ApiError && error.status === 409 && error.problem !== null) {
        setSingleFeedback({ kind: 'conflict', problem: error.problem });
        if (error.problem.errorCode === 'EVENT_CAPACITY_EXCEEDED') {
          setObservedCapacityConflict(true);
        }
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
    burstSummary,
    singleFeedback,
    observedCapacityConflict,
    isBurstRunning: burstMutation.isPending || retryMutation.isPending,
    isResetting: resetMutation.isPending,
    isReservingSingle: singleMutation.isPending,
    runBurst: () => burstMutation.mutateAsync(),
    runRetry: (count: number) => retryMutation.mutateAsync(count),
    runReset: () => resetMutation.mutateAsync(),
    reserveSingle: async (guestName: string) => {
      try {
        await singleMutation.mutateAsync(guestName);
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

  const naive = useBackendPanelController('naive', showNaive);
  const guarded = useBackendPanelController('guarded', showGuarded);

  const isAnyBusy =
    naive.isBurstRunning ||
    naive.isResetting ||
    naive.isReservingSingle ||
    guarded.isBurstRunning ||
    guarded.isResetting ||
    guarded.isReservingSingle;

  function handleCompareBurst() {
    void Promise.allSettled([naive.runBurst(), guarded.runBurst()]);
  }

  function handleCompareReset() {
    void Promise.allSettled([naive.runReset(), guarded.runReset()]);
  }

  function handleRetryGuarded(requestCount: number) {
    void guarded.runRetry(requestCount);
  }

  const narrative = buildLabNarrative({
    viewMode,
    naiveEvent: naive.query.data ?? null,
    guardedEvent: guarded.query.data ?? null,
    naiveBurst: naive.burstSummary,
    guardedBurst: guarded.burstSummary,
    guardedObservedCapacityConflict: guarded.observedCapacityConflict,
  });

  const controllers = visibleTargets.map((target) => (target === 'naive' ? naive : guarded));

  return (
    <>
      <section className="action-bar">
        <div className="action-bar__title-group">
          <h1 className="action-bar__title">オーバーブッキング比較デモ</h1>
          <HelpPopover label="この実験の概要を表示" title="オーバーブッキング比較デモ">
            <p>
              定員 5 + 許容枠 1 = 上限 6 に対し同時 10 件の予約を送り、TOCTOU 破綻と楽観ロック（CAS）の挙動を比較します。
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
              onClick={handleCompareBurst}
            >
              同時10件アタック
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
        onRetryGuarded={handleRetryGuarded}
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
              burstSummary={controller.burstSummary}
              singleFeedback={controller.singleFeedback}
              showPanelActions={viewMode !== 'compare'}
              isBurstRunning={controller.isBurstRunning}
              isResetting={controller.isResetting}
              isReservingSingle={controller.isReservingSingle}
              onBurstAttack={() => {
                void controller.runBurst();
              }}
              onReset={() => {
                void controller.runReset();
              }}
              onReserveSingle={controller.reserveSingle}
            />
          );
        })}
      </div>
    </>
  );
}
