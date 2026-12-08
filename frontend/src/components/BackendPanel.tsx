import { useId, useState, type FormEvent } from 'react';
import {
  computeCapacitySegments,
  computeOverflowCount,
  deriveEventStatus,
  formatTimestamp,
  type BackendMeta,
  type BurstSummary,
  type EventDetail,
  type EventStatusKind,
  type ProblemDetailInfo,
} from '../lib/overbooking';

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

function StatusBanner({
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
        <div className="status-banner status-banner--overbooked" role="alert">
          <span className="status-banner__label">オーバーブッキング発生！</span>
          <span className="status-banner__detail numeric">
            上限 {event.maxAllowed} 件を {overflowCount} 件超過
          </span>
        </div>
      );
    }
    case 'full':
      return (
        <div className="status-banner status-banner--full" role="status">
          <span className="status-banner__label">満席（上限遵守）</span>
          <span className="status-banner__detail numeric">
            上限 {event.maxAllowed} 件に到達（追加予約は拒否）
          </span>
        </div>
      );
    case 'normal': {
      const remaining = Math.max(
        event.maxAllowed - Math.max(event.reservedCount, event.actualReservationCount),
        0,
      );
      return (
        <div className="status-banner status-banner--normal" role="status">
          <span className="status-banner__label">正常</span>
          <span className="status-banner__detail numeric">
            残り受付可能枠: {remaining} 件
          </span>
        </div>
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
  const segments = computeCapacitySegments(event);
  const isBusy = isBurstRunning || isResetting || isReservingSingle;
  const panelClass =
    status === 'overbooked'
      ? 'backend-panel backend-panel--overbooked'
      : 'backend-panel';
  const mechanismBadgeClass =
    meta.target === 'naive' ? 'badge badge--naive' : 'badge badge--guarded';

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
            {meta.label}
          </h2>
          <p className="backend-panel__event-name">{event.name}</p>
        </div>
        <div className="backend-panel__badges">
          <span className="badge badge--port">:{meta.port}</span>
          <span className={mechanismBadgeClass}>{meta.mechanism}</span>
        </div>
      </header>

      <p className="mechanism-note">{meta.guardSummary}</p>

      <StatusBanner status={status} event={event} />

      <div className="kpi-grid">
        <div className={status === 'overbooked' ? 'kpi-card kpi-card--alert' : 'kpi-card'}>
          <span className="kpi-card__label">予約数 / 上限</span>
          <span className="kpi-card__value numeric">
            {event.reservedCount} / {event.maxAllowed}
          </span>
          <span className="kpi-card__hint">
            {status === 'overbooked' ? `超過 +${segments.overflowCount}` : '上限内'}
          </span>
        </div>

        <div className="kpi-card">
          <span className="kpi-card__label">定員 + 許容枠</span>
          <span className="kpi-card__value numeric">
            {event.capacity} + {event.overbookingLimit}
          </span>
          <span className="kpi-card__hint numeric">最大 {event.maxAllowed} 件</span>
        </div>

        <div className={event.countConsistent ? 'kpi-card' : 'kpi-card kpi-card--alert'}>
          <span className="kpi-card__label">DB実件数</span>
          <span className="kpi-card__value numeric">{event.actualReservationCount}</span>
          <span className="kpi-card__hint">
            {event.countConsistent ? '整合' : '不整合'}
          </span>
        </div>

        <div className="kpi-card">
          <span className="kpi-card__label">Version</span>
          <span className="kpi-card__value numeric">v{event.version}</span>
          <span className="kpi-card__hint">楽観ロック世代</span>
        </div>
      </div>

      <div className="capacity-meter">
        <div className="capacity-meter__header">
          <span>定員占有バー</span>
          <span className="numeric">
            {event.reservedCount} / {event.maxAllowed}
            {segments.overflowCount > 0 ? `（+${segments.overflowCount} 超過）` : ''}
          </span>
        </div>
        <div
          className="capacity-meter__track"
          role="img"
          aria-label={`定員 ${event.capacity}、許容枠 ${event.overbookingLimit}、上限 ${event.maxAllowed} に対し予約数 ${event.reservedCount}`}
        >
          <div
            className="capacity-meter__segment capacity-meter__segment--base"
            style={{ inlineSize: `${segments.basePct}%` }}
          />
          <div
            className="capacity-meter__segment capacity-meter__segment--buffer"
            style={{ inlineSize: `${segments.bufferPct}%` }}
          />
          <div
            className="capacity-meter__segment capacity-meter__segment--overflow"
            style={{ inlineSize: `${segments.overflowPct}%` }}
          />
        </div>
        <div className="capacity-meter__legend">
          <span className="legend-item">
            <span className="legend-swatch legend-swatch--base" aria-hidden="true" />
            <span>通常定員 (0–{event.capacity})</span>
          </span>
          <span className="legend-item">
            <span className="legend-swatch legend-swatch--buffer" aria-hidden="true" />
            <span>許容枠 (+{event.overbookingLimit})</span>
          </span>
          <span className="legend-item">
            <span className="legend-swatch legend-swatch--overflow" aria-hidden="true" />
            <span>上限超過</span>
          </span>
        </div>
      </div>

      <div className="panel-controls">
        <div className="action-row">
          <button
            type="button"
            className="button button-primary"
            disabled={isBusy}
            onClick={onBurstAttack}
          >
            {isBurstRunning ? '同時10件送信中…' : '同時10件予約アタック'}
            <span className="visually-hidden">（{meta.shortLabel}）</span>
          </button>
          <button
            type="button"
            className="button button-secondary"
            disabled={isBusy}
            onClick={onReset}
          >
            {isResetting ? 'リセット中…' : 'データリセット'}
            <span className="visually-hidden">（{meta.shortLabel}）</span>
          </button>
        </div>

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
      </div>

      <div aria-live="polite">
        {burstSummary !== null ? (
          <div className="burst-report">
            <div className="burst-report__heading">
              <h3 className="burst-report__title">直近の同時アタック結果</h3>
              <span className="numeric">{formatTimestamp(burstSummary.startedAt)}</span>
            </div>
            <div className="burst-report__stats numeric">
              <span className="burst-stat">確定 {burstSummary.confirmed} 件</span>
              <span className="burst-stat">409 競合拒否 {burstSummary.conflicts} 件</span>
              <span className="burst-stat">エラー {burstSummary.errors} 件</span>
            </div>
            {burstSummary.sampleProblem !== null ? (
              <ProblemDetailBox problem={burstSummary.sampleProblem} />
            ) : null}
          </div>
        ) : null}
      </div>

      <div className="table-section">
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
                    まだ予約はありません。「同時10件予約アタック」または「1件予約」を試してください。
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
    </article>
  );
}
