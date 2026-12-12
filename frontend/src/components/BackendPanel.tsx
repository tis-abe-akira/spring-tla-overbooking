import { useId, useState, type FormEvent } from 'react';
import {
  DEFAULT_DOUBLE_SUBMIT_GUEST,
  computeOverflowCount,
  deriveEventStatus,
  isApplicantTier,
  roundMs,
  type ApplicantTier,
  type BackendMeta,
  type DoubleSubmitSummary,
  type EventDetail,
  type EventStatusKind,
  type ProblemDetailInfo,
  type SimulationResult,
} from '../lib/overbooking';
import { CapacityGauge } from './CapacityGauge';
import { HelpPopover } from './HelpPopover';
import { ProblemDetailBox } from './ProblemDetailBox';
import { SimulationDrilldown } from './SimulationDrilldown';
import { TierSummaryTable } from './TierSummaryTable';

export type SingleReservationFeedback =
  | {
      readonly kind: 'confirmed';
      readonly guestName: string;
      readonly tier: ApplicantTier;
      readonly reservationId: number;
    }
  | {
      readonly kind: 'conflict';
      readonly problem: ProblemDetailInfo;
    }
  | {
      readonly kind: 'error';
      readonly message: string;
    };

export interface BackendPanelProps {
  readonly meta: BackendMeta;
  readonly event: EventDetail;
  readonly simulationResult: SimulationResult | null;
  readonly doubleSubmitSummary: DoubleSubmitSummary | null;
  readonly lastExperimentKind: 'simulation' | 'double-submit' | null;
  readonly singleFeedback: SingleReservationFeedback | null;
  readonly showPanelActions: boolean;
  readonly isSimulating: boolean;
  readonly isDoubleSubmitting: boolean;
  readonly isResetting: boolean;
  readonly isReservingSingle: boolean;
  readonly onSimulate: () => void;
  readonly onDoubleSubmit: (guestName?: string, tier?: ApplicantTier) => void;
  readonly onReset: () => void;
  readonly onReserveSingle: (guestName: string, tier: ApplicantTier) => Promise<void> | void;
}

function StatusPill({
  status,
  event,
}: {
  readonly status: EventStatusKind;
  readonly event: EventDetail;
}) {
  switch (status) {
    case 'overbooked': {
      const overflowCount = computeOverflowCount(event);
      return (
        <span className="status-pill status-pill--overbooked numeric" role="alert">
          オーバーブッキング +{overflowCount}
        </span>
      );
    }
    case 'violated':
      return (
        <span className="status-pill status-pill--overbooked" role="alert">
          不変条件違反
        </span>
      );
    case 'full':
      return (
        <span className="status-pill status-pill--full" role="status">
          満席 · 上限遵守
        </span>
      );
    case 'normal': {
      const remaining = Math.max(
        event.maxAllowed - Math.max(event.reservedCount, event.actualReservationCount),
        0,
      );
      return (
        <span className="status-pill status-pill--normal numeric" role="status">
          正常 · 残 {remaining}
        </span>
      );
    }
    default: {
      const _exhaustive: never = status;
      return _exhaustive;
    }
  }
}

function SingleFeedbackBanner({
  feedback,
}: {
  readonly feedback: SingleReservationFeedback;
}) {
  switch (feedback.kind) {
    case 'confirmed':
      return (
        <div className="form-feedback form-feedback--ok" role="status">
          {feedback.guestName}（{feedback.tier}）の予約を確定しました（ID: #{feedback.reservationId}）
        </div>
      );
    case 'conflict':
      return (
        <div className="form-feedback form-feedback--error" role="alert">
          <div>予約は競合拒否されました（HTTP {feedback.problem.status}）</div>
          <ProblemDetailBox problem={feedback.problem} />
        </div>
      );
    case 'error':
      return (
        <div className="form-feedback form-feedback--error" role="alert">
          予約に失敗しました: {feedback.message}
        </div>
      );
    default: {
      const _exhaustive: never = feedback;
      return _exhaustive;
    }
  }
}

export function BackendPanel({
  meta,
  event,
  simulationResult,
  doubleSubmitSummary,
  lastExperimentKind,
  singleFeedback,
  showPanelActions,
  isSimulating,
  isDoubleSubmitting,
  isResetting,
  isReservingSingle,
  onSimulate,
  onDoubleSubmit,
  onReset,
  onReserveSingle,
}: BackendPanelProps) {
  const [guestName, setGuestName] = useState('');
  const [tier, setTier] = useState<ApplicantTier>('STANDARD');
  const headingId = useId();
  const guestInputId = useId();
  const tierSelectId = useId();

  const status = deriveEventStatus(event);
  const isBusy = isSimulating || isDoubleSubmitting || isResetting || isReservingSingle;
  const panelTitle = meta.target === 'naive' ? 'ガードなし' : 'ガードあり';
  const isViolatedPanel = status === 'overbooked' || status === 'violated';
  const panelClass = [
    'backend-panel',
    `backend-panel--${meta.target}`,
    isViolatedPanel ? 'backend-panel--overbooked' : null,
  ]
    .filter(Boolean)
    .join(' ');

  async function handleSingleSubmit(submitEvent: FormEvent<HTMLFormElement>) {
    submitEvent.preventDefault();
    const trimmed = guestName.trim();
    if (trimmed.length === 0) {
      return;
    }
    await onReserveSingle(trimmed, tier);
    setGuestName('');
  }

  function handleManualDoubleSubmit() {
    const targetName = guestName.trim() || DEFAULT_DOUBLE_SUBMIT_GUEST;
    onDoubleSubmit(targetName, tier);
  }

  return (
    <article className={panelClass} aria-labelledby={headingId}>
      <header className="backend-panel__header">
        <div className="backend-panel__title-group">
          <h2 id={headingId} className="backend-panel__title">
            {panelTitle}
          </h2>
          <span className="backend-panel__port numeric">:{meta.port}</span>
          <HelpPopover
            label={`${panelTitle}の仕組みを表示`}
            title={`${panelTitle} (:${meta.port})`}
          >
            <p className="help-popover__lead">{meta.mechanism}</p>
            <p>{meta.guardSummary}</p>
          </HelpPopover>
        </div>
        <StatusPill status={status} event={event} />
      </header>

      <div className="stat-hero">
        <div className="stat-hero__ratio">
          <span
            className={
              isViolatedPanel
                ? 'stat-hero__count stat-hero__count--overbooked numeric'
                : 'stat-hero__count numeric'
            }
          >
            {event.reservedCount}
          </span>
          <span className="stat-hero__divider" aria-hidden="true">
            /
          </span>
          <span className="stat-hero__max numeric">{event.maxAllowed}</span>
        </div>

        <p className="stat-hero__telemetry numeric">
          <span>DB実件数 {event.actualReservationCount}</span>
          <span aria-hidden="true"> · </span>
          <span>v{event.version}</span>
          {!event.countConsistent ? (
            <>
              <span aria-hidden="true"> · </span>
              <span className="stat-hero__mismatch">不整合</span>
            </>
          ) : null}
          {simulationResult !== null ? (
            <>
              <span aria-hidden="true"> · </span>
              <span>所要 {roundMs(simulationResult.totalDurationMs)}ms</span>
              <span aria-hidden="true"> · </span>
              <span>CASリトライ {simulationResult.totalCasRetries}</span>
            </>
          ) : null}
        </p>
      </div>

      {showPanelActions ? (
        <div className="action-row">
          <button
            type="button"
            className="button button-primary"
            disabled={isBusy}
            onClick={onSimulate}
          >
            {isSimulating ? '200件バースト実行中…' : '200件バースト (5:95)'}
            <span className="visually-hidden">（{meta.shortLabel}）</span>
          </button>
          <button
            type="button"
            className="button button-secondary"
            disabled={isBusy}
            onClick={() => onDoubleSubmit()}
          >
            {isDoubleSubmitting ? '送信中…' : '同名2並列'}
            <span className="visually-hidden">（{meta.shortLabel}）</span>
          </button>
          <button
            type="button"
            className="button button-secondary"
            disabled={isBusy}
            onClick={onReset}
          >
            {isResetting ? 'リセット中…' : 'リセット'}
            <span className="visually-hidden">（{meta.shortLabel}）</span>
          </button>
        </div>
      ) : null}

      <CapacityGauge
        target={meta.target}
        event={event}
        simulationResult={simulationResult}
      />

      <TierSummaryTable
        panelLabel={meta.shortLabel}
        simulationResult={simulationResult}
        doubleSubmitSummary={doubleSubmitSummary}
        lastExperimentKind={lastExperimentKind}
      />

      <SimulationDrilldown
        panelLabel={meta.shortLabel}
        event={event}
        simulationResult={simulationResult}
      />

      <details className="panel-drawer" open={singleFeedback !== null ? true : undefined}>
        <summary className="panel-drawer__summary">
          <span className="panel-drawer__label">
            手動予約（1件予約・同名2並列 · 現在 {event.reservations.length} 件）
          </span>
          <span className="panel-drawer__chevron" aria-hidden="true">
            ▾
          </span>
        </summary>

        <div className="panel-drawer__body">
          <form className="single-form" onSubmit={handleSingleSubmit}>
            <div className="field-group">
              <label htmlFor={guestInputId} className="field-label">
                ゲスト名
                <span className="visually-hidden">（{meta.shortLabel}）</span>
              </label>
              <input
                id={guestInputId}
                className="text-input"
                type="text"
                name="guestName"
                value={guestName}
                onChange={(changeEvent) => setGuestName(changeEvent.target.value)}
                placeholder="例: Alice"
                autoComplete="name"
                required
                disabled={isBusy}
              />
            </div>

            <div className="field-group field-group--tier">
              <label htmlFor={tierSelectId} className="field-label">
                ランク
                <span className="visually-hidden">（{meta.shortLabel}）</span>
              </label>
              <select
                id={tierSelectId}
                className="select-input"
                name="tier"
                value={tier}
                onChange={(changeEvent) => {
                  const next = changeEvent.target.value;
                  if (isApplicantTier(next)) {
                    setTier(next);
                  }
                }}
                disabled={isBusy}
              >
                <option value="STANDARD">STANDARD</option>
                <option value="PREMIUM">PREMIUM</option>
              </select>
            </div>

            <div className="single-form__actions">
              <button
                type="submit"
                className="button button-dark"
                disabled={isBusy || guestName.trim().length === 0}
              >
                {isReservingSingle ? '送信中…' : '1件予約'}
                <span className="visually-hidden">（{meta.shortLabel}）</span>
              </button>
              <button
                type="button"
                className="button button-secondary"
                disabled={isBusy}
                onClick={handleManualDoubleSubmit}
              >
                同名2並列
                <span className="visually-hidden">（手動入力・{meta.shortLabel}）</span>
              </button>
            </div>
          </form>

          {singleFeedback !== null ? <SingleFeedbackBanner feedback={singleFeedback} /> : null}
        </div>
      </details>
    </article>
  );
}
