import { useId, useState, type FormEvent } from 'react';
import {
  computeOverflowCount,
  deriveEventStatus,
  formatTimestamp,
  type BackendMeta,
  type BurstSummary,
  type EventDetail,
  type EventStatusKind,
  type ProblemDetailInfo,
} from '../lib/overbooking';
import { HelpPopover } from './HelpPopover';
import { RaceTimeline } from './RaceTimeline';
import { SeatSlotGrid } from './SeatSlotGrid';

export type SingleReservationFeedback =
  | {
      readonly kind: 'confirmed';
      readonly guestName: string;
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
  readonly burstSummary: BurstSummary | null;
  readonly singleFeedback: SingleReservationFeedback | null;
  readonly showPanelActions: boolean;
  readonly isBurstRunning: boolean;
  readonly isResetting: boolean;
  readonly isReservingSingle: boolean;
  readonly onBurstAttack: () => void;
  readonly onReset: () => void;
  readonly onReserveSingle: (guestName: string) => Promise<void> | void;
}

function ProblemDetailBox({ problem }: { readonly problem: ProblemDetailInfo }) {
  return (
    <div className="problem-box">
      <div className="problem-box__header">
        <span>RFC 9457 ProblemDetail</span>
        <span className="numeric">HTTP {problem.status}</span>
      </div>
      <dl className="problem-box__meta">
        <div className="problem-box__row">
          <dt className="problem-box__key">errorCode</dt>
          <dd className="problem-box__value">{problem.errorCode ?? '—'}</dd>
        </div>
        <div className="problem-box__row">
          <dt className="problem-box__key">type</dt>
          <dd className="problem-box__value">{problem.type}</dd>
        </div>
        <div className="problem-box__row">
          <dt className="problem-box__key">title</dt>
          <dd className="problem-box__value">{problem.title}</dd>
        </div>
        <div className="problem-box__row">
          <dt className="problem-box__key">detail</dt>
          <dd className="problem-box__value">{problem.detail}</dd>
        </div>
      </dl>
    </div>
  );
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
          {feedback.guestName} の予約を確定しました（ID: #{feedback.reservationId}）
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
  burstSummary,
  singleFeedback,
  showPanelActions,
  isBurstRunning,
  isResetting,
  isReservingSingle,
  onBurstAttack,
  onReset,
  onReserveSingle,
}: BackendPanelProps) {
  const [guestName, setGuestName] = useState('');
  const headingId = useId();
  const guestInputId = useId();
  const tableCaptionId = useId();

  const status = deriveEventStatus(event);
  const isBusy = isBurstRunning || isResetting || isReservingSingle;
  const panelTitle = meta.target === 'naive' ? 'ガードなし' : 'ガードあり';
  const panelClass = [
    'backend-panel',
    `backend-panel--${meta.target}`,
    status === 'overbooked' ? 'backend-panel--overbooked' : null,
  ]
    .filter(Boolean)
    .join(' ');

  async function handleSingleSubmit(submitEvent: FormEvent<HTMLFormElement>) {
    submitEvent.preventDefault();
    const trimmed = guestName.trim();
    if (trimmed.length === 0) {
      return;
    }
    await onReserveSingle(trimmed);
    setGuestName('');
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
              status === 'overbooked'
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
        </p>
      </div>

      {showPanelActions ? (
        <div className="action-row">
          <button
            type="button"
            className="button button-primary"
            disabled={isBusy}
            onClick={onBurstAttack}
          >
            {isBurstRunning ? '同時10件送信中…' : '同時10件アタック'}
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

      <SeatSlotGrid event={event} burstSummary={burstSummary} />

      <RaceTimeline target={meta.target} event={event} burstSummary={burstSummary} />

      <details className="panel-drawer" open={singleFeedback !== null ? true : undefined}>
        <summary className="panel-drawer__summary">
          <span className="panel-drawer__label">
            手動予約・予約一覧（{event.reservations.length} 件）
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
            <button
              type="submit"
              className="button button-dark"
              disabled={isBusy || guestName.trim().length === 0}
            >
              {isReservingSingle ? '送信中…' : '1件予約'}
              <span className="visually-hidden">（{meta.shortLabel}）</span>
            </button>
          </form>

          {singleFeedback !== null ? <SingleFeedbackBanner feedback={singleFeedback} /> : null}

          <div
            tabIndex={0}
            role="region"
            aria-labelledby={tableCaptionId}
            className="table-wrapper"
          >
            <table className="reservation-table">
              <caption id={tableCaptionId}>
                予約一覧（{meta.shortLabel}・{event.reservations.length} 件）
              </caption>
              <thead>
                <tr>
                  <th scope="col">ID</th>
                  <th scope="col">ゲスト名</th>
                  <th scope="col">予約時刻</th>
                </tr>
              </thead>
              <tbody>
                {event.reservations.length === 0 ? (
                  <tr>
                    <td colSpan={3} className="empty-state">
                      まだ予約はありません。「同時10件アタック」または「1件予約」を試してください。
                    </td>
                  </tr>
                ) : (
                  event.reservations.map((reservation, index) => (
                    <tr
                      key={reservation.id}
                      className={index + 1 > event.maxAllowed ? 'is-overflow' : undefined}
                    >
                      <td className="numeric">#{reservation.id}</td>
                      <td>{reservation.guestName}</td>
                      <td className="numeric">{formatTimestamp(reservation.createdAt)}</td>
                    </tr>
                  ))
                )}
              </tbody>
            </table>
          </div>
        </div>
      </details>
    </article>
  );
}
