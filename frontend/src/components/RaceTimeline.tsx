import { useState } from 'react';
import {
  type BackendTarget,
  type BurstAttemptResult,
  type BurstSummary,
  type EventDetail,
  type ProblemDetailInfo,
} from '../lib/overbooking';
import { HelpPopover } from './HelpPopover';

export interface RaceTimelineProps {
  readonly target: BackendTarget;
  readonly event: EventDetail;
  readonly burstSummary: BurstSummary | null;
}

type LaneOutcomeTone = 'confirmed' | 'overflow' | 'lock-conflict' | 'capacity-conflict' | 'error';

function formatMs(value: number): string {
  return `${value.toFixed(1)} ms`;
}

function buildOverflowIndexSet(
  attempts: readonly BurstAttemptResult[],
  event: EventDetail,
): ReadonlySet<number> {
  const overflowReservationIds = new Set(
    event.reservations.slice(event.maxAllowed).map((item) => item.id),
  );
  const confirmed = attempts
    .filter((attempt): attempt is Extract<BurstAttemptResult, { kind: 'confirmed' }> =>
      attempt.kind === 'confirmed',
    )
    .slice()
    .sort((a, b) => a.reservation.id - b.reservation.id || a.requestIndex - b.requestIndex);

  const overflowSet = new Set<number>();
  confirmed.forEach((attempt, rank) => {
    if (
      overflowReservationIds.has(attempt.reservation.id) ||
      (event.reservations.length === 0 && rank + 1 > event.maxAllowed)
    ) {
      overflowSet.add(attempt.requestIndex);
    }
  });
  return overflowSet;
}

function selectDefaultLaneIndex(
  sortedAttempts: readonly BurstAttemptResult[],
  overflowSet: ReadonlySet<number>,
): number | null {
  const firstConflict = sortedAttempts.find((attempt) => attempt.kind === 'conflict');
  if (firstConflict !== undefined) {
    return firstConflict.requestIndex;
  }

  const firstOverflow = sortedAttempts.find(
    (attempt) => attempt.kind === 'confirmed' && overflowSet.has(attempt.requestIndex),
  );
  if (firstOverflow !== undefined) {
    return firstOverflow.requestIndex;
  }

  for (let i = sortedAttempts.length - 1; i >= 0; i -= 1) {
    const candidate = sortedAttempts[i];
    if (candidate !== undefined && candidate.kind === 'confirmed') {
      return candidate.requestIndex;
    }
  }

  return sortedAttempts[0]?.requestIndex ?? null;
}

function classifyLane(
  attempt: BurstAttemptResult,
  overflowSet: ReadonlySet<number>,
): { readonly tone: LaneOutcomeTone; readonly badge: string } {
  switch (attempt.kind) {
    case 'confirmed':
      if (overflowSet.has(attempt.requestIndex)) {
        return { tone: 'overflow', badge: '201 OVER' };
      }
      return { tone: 'confirmed', badge: `201 v${attempt.reservation.version}` };
    case 'conflict':
      if (attempt.problem.errorCode === 'OPTIMISTIC_LOCK_CONFLICT') {
        return { tone: 'lock-conflict', badge: '409 LOCK' };
      }
      if (attempt.problem.errorCode === 'EVENT_CAPACITY_EXCEEDED') {
        return { tone: 'capacity-conflict', badge: '409 FULL' };
      }
      return { tone: 'capacity-conflict', badge: '409' };
    case 'error':
      return { tone: 'error', badge: attempt.status !== null ? `ERR ${attempt.status}` : 'ERR' };
    default: {
      const _exhaustive: never = attempt;
      return _exhaustive;
    }
  }
}

function TimelineHelp() {
  return (
    <HelpPopover
      tone="dark"
      label="タイムラインの見方を表示"
      title="RACE TIMELINE の見方"
    >
      <p>
        各バーは同時リクエストの開始〜完了時間（ms）を示します。レーンをクリックすると、HTTP 応答や RFC 9457 ProblemDetail（LOCK / FULL）の詳細を確認できます。
      </p>
    </HelpPopover>
  );
}

function ProblemDetailInspector({
  laneLabel,
  guestName,
  problem,
  timingText,
}: {
  readonly laneLabel: string;
  readonly guestName: string | null;
  readonly problem: ProblemDetailInfo;
  readonly timingText: string | null;
}) {
  return (
    <div className="race-inspector">
      <div className="race-inspector__header">
        <span className="race-inspector__title">
          {laneLabel} · RFC 9457 · HTTP {problem.status}
        </span>
        {timingText !== null ? (
          <span className="race-inspector__timing numeric">{timingText}</span>
        ) : null}
      </div>
      <dl className="race-inspector__grid">
        {guestName !== null ? (
          <div className="race-inspector__row">
            <dt>guestName</dt>
            <dd>{guestName}</dd>
          </div>
        ) : null}
        <div className="race-inspector__row">
          <dt>errorCode</dt>
          <dd className="race-inspector__code">{problem.errorCode ?? '—'}</dd>
        </div>
        <div className="race-inspector__row">
          <dt>type</dt>
          <dd>{problem.type}</dd>
        </div>
        <div className="race-inspector__row">
          <dt>title</dt>
          <dd>{problem.title}</dd>
        </div>
        <div className="race-inspector__row">
          <dt>detail</dt>
          <dd>{problem.detail}</dd>
        </div>
      </dl>
    </div>
  );
}

function AttemptInspector({
  attempt,
  isOverflow,
}: {
  readonly attempt: BurstAttemptResult;
  readonly isOverflow: boolean;
}) {
  const laneLabel = `Lane #${String(attempt.requestIndex).padStart(2, '0')}`;
  const timingText = `${attempt.startedAtMs.toFixed(1)}ms → ${attempt.finishedAtMs.toFixed(1)}ms (${attempt.durationMs.toFixed(1)}ms)`;

  switch (attempt.kind) {
    case 'confirmed':
      return (
        <div className="race-inspector">
          <div className="race-inspector__header">
            <span className="race-inspector__title">
              {laneLabel} · HTTP {attempt.status} Created
              {isOverflow ? ' · 上限超過' : ''}
            </span>
            <span className="race-inspector__timing numeric">{timingText}</span>
          </div>
          <dl className="race-inspector__grid">
            <div className="race-inspector__row">
              <dt>guestName</dt>
              <dd>{attempt.guestName}</dd>
            </div>
            <div className="race-inspector__row">
              <dt>reservationId</dt>
              <dd className="numeric">#{attempt.reservation.id}</dd>
            </div>
            <div className="race-inspector__row">
              <dt>reservedCount</dt>
              <dd className="numeric">{attempt.reservation.reservedCount}</dd>
            </div>
            <div className="race-inspector__row">
              <dt>version</dt>
              <dd className="numeric">v{attempt.reservation.version}</dd>
            </div>
          </dl>
        </div>
      );
    case 'conflict':
      return (
        <ProblemDetailInspector
          laneLabel={laneLabel}
          guestName={attempt.guestName}
          problem={attempt.problem}
          timingText={timingText}
        />
      );
    case 'error':
      return (
        <div className="race-inspector">
          <div className="race-inspector__header">
            <span className="race-inspector__title">
              {laneLabel} · Error · HTTP {attempt.status ?? 'NETWORK'}
            </span>
            <span className="race-inspector__timing numeric">{timingText}</span>
          </div>
          <dl className="race-inspector__grid">
            <div className="race-inspector__row">
              <dt>guestName</dt>
              <dd>{attempt.guestName}</dd>
            </div>
            <div className="race-inspector__row">
              <dt>message</dt>
              <dd>{attempt.message}</dd>
            </div>
          </dl>
        </div>
      );
    default: {
      const _exhaustive: never = attempt;
      return _exhaustive;
    }
  }
}

export function RaceTimeline({ target, event, burstSummary }: RaceTimelineProps) {
  const burstKey =
    burstSummary !== null ? `${burstSummary.startedAt}:${burstSummary.total}` : 'standby';

  const [selection, setSelection] = useState<{
    readonly burstKey: string;
    readonly requestIndex: number;
  } | null>(null);

  if (burstSummary === null) {
    const sqlPreview =
      target === 'naive'
        ? 'SELECT reserved_count FROM events WHERE id = ?  -->  sleep(50ms)  -->  UPDATE events SET reserved_count = ?'
        : 'UPDATE events SET reserved_count = reserved_count + 1, version = version + 1 WHERE id = ? AND version = ? AND reserved_count < ?';

    return (
      <div className="race-terminal race-terminal--standby">
        <div className="race-terminal__header">
          <div className="race-terminal__title-group">
            <span className="race-terminal__title">RACE TIMELINE</span>
            <TimelineHelp />
          </div>
          <span className="race-terminal__status numeric">STANDBY</span>
        </div>
        <pre className="race-terminal__sql">
          <code>{sqlPreview}</code>
        </pre>
      </div>
    );
  }

  const sortedAttempts = burstSummary.attempts
    .slice()
    .sort((a, b) => a.requestIndex - b.requestIndex);
  const overflowSet = buildOverflowIndexSet(sortedAttempts, event);
  const defaultIndex = selectDefaultLaneIndex(sortedAttempts, overflowSet);
  const activeIndex =
    selection !== null && selection.burstKey === burstKey
      ? selection.requestIndex
      : defaultIndex;
  const selectedAttempt =
    sortedAttempts.find((attempt) => attempt.requestIndex === activeIndex) ?? null;

  const scaleMax = Math.max(burstSummary.totalDurationMs, 10);

  return (
    <div className="race-terminal">
      <div className="race-terminal__header">
        <div className="race-terminal__title-group">
          <span className="race-terminal__title">RACE TIMELINE</span>
          <TimelineHelp />
        </div>
        <div className="race-terminal__stats numeric">
          <span className="race-stat race-stat--confirmed">確定 {burstSummary.confirmed}</span>
          {burstSummary.conflicts > 0 ? (
            <span className="race-stat race-stat--conflict">409拒否 {burstSummary.conflicts}</span>
          ) : null}
          {burstSummary.errors > 0 ? (
            <span className="race-stat race-stat--error">エラー {burstSummary.errors}</span>
          ) : null}
          <span className="race-stat race-stat--duration">
            {Math.round(burstSummary.totalDurationMs)}ms
          </span>
        </div>
      </div>

      {sortedAttempts.length > 0 ? (
        <>
          <div className="race-axis numeric" aria-hidden="true">
            <span>0ms</span>
            <span>{Math.round(scaleMax / 2)}ms</span>
            <span>{Math.round(scaleMax)}ms</span>
          </div>

          <div className="race-lanes" role="group" aria-label="リクエストレーン一覧">
            {sortedAttempts.map((attempt) => {
              const { tone, badge } = classifyLane(attempt, overflowSet);
              const isSelected = attempt.requestIndex === activeIndex;
              const startPct = Math.min((attempt.startedAtMs / scaleMax) * 100, 94);
              const rawWidthPct = (attempt.durationMs / scaleMax) * 100;
              const widthPct = Math.min(Math.max(rawWidthPct, 4), 100 - startPct);
              const laneLabel = `#${String(attempt.requestIndex).padStart(2, '0')}`;

              return (
                <button
                  key={attempt.requestIndex}
                  type="button"
                  className={`race-lane race-lane--${tone}${isSelected ? ' race-lane--selected' : ''}`}
                  aria-pressed={isSelected}
                  onClick={() =>
                    setSelection({ burstKey, requestIndex: attempt.requestIndex })
                  }
                >
                  <span className="race-lane__id numeric">{laneLabel}</span>
                  <span className="race-lane__track" aria-hidden="true">
                    <span
                      className={`race-lane__bar race-lane__bar--${tone}`}
                      style={{
                        insetInlineStart: `${startPct}%`,
                        inlineSize: `${widthPct}%`,
                      }}
                    />
                  </span>
                  <span className={`race-lane__badge race-lane__badge--${tone} numeric`}>
                    {badge}
                  </span>
                  <span className="race-lane__ms numeric">{formatMs(attempt.durationMs)}</span>
                </button>
              );
            })}
          </div>
        </>
      ) : null}

      <div aria-live="polite">
        {selectedAttempt !== null ? (
          <AttemptInspector
            attempt={selectedAttempt}
            isOverflow={overflowSet.has(selectedAttempt.requestIndex)}
          />
        ) : burstSummary.sampleProblem !== null ? (
          <ProblemDetailInspector
            laneLabel="Sample 409"
            guestName={null}
            problem={burstSummary.sampleProblem}
            timingText={null}
          />
        ) : null}
      </div>
    </div>
  );
}
