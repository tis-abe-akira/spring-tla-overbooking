import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  ApiError,
  createReservation,
  resetEvent,
  runConcurrentBurst,
} from '../api/client';
import { eventDetailQueryKey, eventDetailQueryOptions } from '../api/queries';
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

function useBackendPanelController(target: BackendTarget, enabled: boolean) {
  const queryClient = useQueryClient();
  const [burstSummary, setBurstSummary] = useState<BurstSummary | null>(null);
  const [singleFeedback, setSingleFeedback] = useState<SingleReservationFeedback | null>(null);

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
      await invalidate();
    },
  });

  const resetMutation = useMutation({
    mutationFn: () => resetEvent(target, DEFAULT_EVENT_ID),
    onSuccess: (updated) => {
      setBurstSummary(null);
      setSingleFeedback(null);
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
    isBurstRunning: burstMutation.isPending,
    isResetting: resetMutation.isPending,
    isReservingSingle: singleMutation.isPending,
    runBurst: () => burstMutation.mutateAsync(),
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

  const controllers = visibleTargets.map((target) => (target === 'naive' ? naive : guarded));

  return (
    <>
      <section className="hero-band">
        <div className="hero-band__copy">
          <span className="hero-band__eyebrow">TLA+ × Spring Boot Concurrency Lab</span>
          <h1 className="hero-band__title">オーバーブッキング防止 並列比較デモ</h1>
          <p className="hero-band__subtitle">
            定員 5 + 許容オーバーブッキング枠 1（上限 6）のイベントへ同時 10 件の予約を送り、
            ロックなしの TOCTOU 破綻と、楽観ロック（CAS）＋RFC 9457 エラー応答の挙動を比較します。
          </p>
        </div>

        {viewMode === 'compare' ? (
          <div className="hero-band__actions">
            <button
              type="button"
              className="button button-primary"
              disabled={isAnyBusy}
              onClick={handleCompareBurst}
            >
              両バックエンドへ同時10件アタック
            </button>
            <button
              type="button"
              className="button button-secondary"
              disabled={isAnyBusy}
              onClick={handleCompareReset}
            >
              両方リセット
            </button>
          </div>
        ) : null}
      </section>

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
