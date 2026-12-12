import {
  MAX_OVERTAKES_LIMIT,
  computeOverflowCount,
  type BackendTarget,
  type EventDetail,
  type SimulationResult,
} from '../lib/overbooking';
import { HelpPopover } from './HelpPopover';

export interface CapacityGaugeProps {
  readonly target: BackendTarget;
  readonly event: EventDetail;
  readonly simulationResult: SimulationResult | null;
}

function toPercent(value: number, total: number): string {
  if (total <= 0 || value <= 0) {
    return '0%';
  }
  const pct = Math.min(100, (value / total) * 100);
  return `${pct.toFixed(2)}%`;
}

export function CapacityGauge({ target, event, simulationResult }: CapacityGaugeProps) {
  const effectiveCount = Math.max(event.reservedCount, event.actualReservationCount);
  const overflowCount = computeOverflowCount(event);
  const scaleMax = Math.max(event.maxAllowed, effectiveCount, 1);

  const baseFilled = Math.min(effectiveCount, event.capacity);
  const bufferFilled = Math.max(Math.min(effectiveCount, event.maxAllowed) - event.capacity, 0);
  const overflowFilled = Math.max(effectiveCount - event.maxAllowed, 0);

  const capacityMarkerPct = toPercent(event.capacity, scaleMax);
  const maxAllowedMarkerPct = toPercent(event.maxAllowed, scaleMax);

  const showMaxOvertakes = target === 'guarded' && simulationResult !== null;
  const maxOvertakesValue = simulationResult?.maxOvertakesObserved ?? 0;
  const overtakesViolated = showMaxOvertakes && maxOvertakesValue > MAX_OVERTAKES_LIMIT;

  const gaugeAriaLabel =
    `予約ゲージ: 正式枠 ${baseFilled} / ${event.capacity}、` +
    `PREMIUM 予備枠 ${bufferFilled} / ${event.overbookingLimit}` +
    (overflowFilled > 0 ? `、上限超過 +${overflowFilled}` : '');

  return (
    <section className="capacity-gauge" aria-label="枠使用状況と不変条件">
      <div className="capacity-gauge__header">
        <div className="capacity-gauge__legend numeric">
          <span className="gauge-legend-item">
            <span className="gauge-swatch gauge-swatch--base" aria-hidden="true" />
            正式枠 {event.capacity}
          </span>
          <span className="gauge-legend-item">
            <span className="gauge-swatch gauge-swatch--buffer" aria-hidden="true" />
            PREMIUM 予備枠 +{event.overbookingLimit}
          </span>
          {overflowFilled > 0 ? (
            <span className="gauge-legend-item gauge-legend-item--overflow">
              <span className="gauge-swatch gauge-swatch--overflow" aria-hidden="true" />
              超過 +{overflowFilled}
            </span>
          ) : null}
        </div>
        <HelpPopover
          label="不変条件と枠ルールの説明を表示"
          title="不変条件 (100 + 10 = 110)"
        >
          <p className="help-popover__lead">
            STANDARD は正式枠 {event.capacity} まで、PREMIUM のみ予備枠 +{event.overbookingLimit}（上限{' '}
            {event.maxAllowed}）へ入れます。
          </p>
          <p>
            さらに同名重複禁止（UNIQUE）と追い越し上限 K={MAX_OVERTAKES_LIMIT} を同時に検証します。
          </p>
        </HelpPopover>
      </div>

      <div className="capacity-gauge__track" role="img" aria-label={gaugeAriaLabel}>
        <div
          className="capacity-gauge__segment capacity-gauge__segment--base"
          style={{ width: toPercent(baseFilled, scaleMax) }}
        />
        <div
          className="capacity-gauge__segment capacity-gauge__segment--buffer"
          style={{ width: toPercent(bufferFilled, scaleMax) }}
        />
        {overflowFilled > 0 ? (
          <div
            className="capacity-gauge__segment capacity-gauge__segment--overflow"
            style={{ width: toPercent(overflowFilled, scaleMax) }}
          />
        ) : null}
        <span
          className="capacity-gauge__marker capacity-gauge__marker--capacity"
          style={{ insetInlineStart: capacityMarkerPct }}
          aria-hidden="true"
        />
        {overflowFilled > 0 ? (
          <span
            className="capacity-gauge__marker capacity-gauge__marker--limit"
            style={{ insetInlineStart: maxAllowedMarkerPct }}
            aria-hidden="true"
          />
        ) : null}
      </div>

      <dl className="invariant-strip" aria-label="不変条件サマリー">
        <div
          className={
            overflowCount > 0
              ? 'invariant-cell invariant-cell--violated'
              : 'invariant-cell'
          }
        >
          <dt className="invariant-cell__label">超過</dt>
          <dd className="invariant-cell__value numeric">
            {overflowCount > 0 ? `+${overflowCount}` : '0'}
          </dd>
        </div>

        <div
          className={
            event.duplicateGuestCount > 0
              ? 'invariant-cell invariant-cell--violated'
              : 'invariant-cell'
          }
        >
          <dt className="invariant-cell__label">重複</dt>
          <dd className="invariant-cell__value numeric">
            {event.duplicateGuestCount > 0 ? `${event.duplicateGuestCount} 名` : '0'}
          </dd>
        </div>

        <div
          className={
            event.bufferViolationsCount > 0
              ? 'invariant-cell invariant-cell--violated'
              : 'invariant-cell'
          }
        >
          <dt className="invariant-cell__label">予備枠侵入</dt>
          <dd className="invariant-cell__value numeric">
            {event.bufferViolationsCount > 0 ? `${event.bufferViolationsCount} 件` : '0'}
          </dd>
        </div>

        <div
          className={
            overtakesViolated
              ? 'invariant-cell invariant-cell--violated'
              : 'invariant-cell'
          }
        >
          <dt className="invariant-cell__label">最大追い越し</dt>
          <dd className="invariant-cell__value numeric">
            {showMaxOvertakes ? `${maxOvertakesValue} / ${MAX_OVERTAKES_LIMIT}` : '—'}
          </dd>
        </div>
      </dl>
    </section>
  );
}
