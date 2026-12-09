import {
  computeOverflowCount,
  deriveEventStatus,
  type BurstSummary,
  type EventDetail,
  type ReservationItem,
} from '../lib/overbooking';
import { HelpPopover } from './HelpPopover';

export interface SeatSlotGridProps {
  readonly event: EventDetail;
  readonly burstSummary: BurstSummary | null;
}

interface SlotCell {
  readonly slotNumber: number;
  readonly kind: 'base' | 'buffer';
  readonly reservation: ReservationItem | null;
}

export function SeatSlotGrid({ event, burstSummary }: SeatSlotGridProps) {
  const status = deriveEventStatus(event);
  const isOverbooked = status === 'overbooked';
  const overflowCount = computeOverflowCount(event);
  const totalOccupied = Math.max(
    event.reservations.length,
    event.reservedCount,
    event.actualReservationCount,
  );

  const allowedSlots: SlotCell[] = Array.from({ length: event.maxAllowed }, (_, index) => {
    const slotNumber = index + 1;
    return {
      slotNumber,
      kind: slotNumber <= event.capacity ? 'base' : 'buffer',
      reservation: event.reservations[index] ?? null,
    };
  });

  const overflowTotal = Math.max(overflowCount, Math.max(totalOccupied - event.maxAllowed, 0));
  const overflowSlots = Array.from({ length: overflowTotal }, (_, index) => {
    const slotNumber = event.maxAllowed + index + 1;
    return {
      slotNumber,
      reservation: event.reservations[event.maxAllowed + index] ?? null,
    };
  });

  const deflectedConflicts = !isOverbooked && burstSummary !== null ? burstSummary.conflicts : 0;

  return (
    <div className="seat-map">
      <ol className="seat-map__grid" aria-label={`上限内スロット 1 から ${event.maxAllowed}`}>
        {allowedSlots.map((slot) => {
          const occupied = slot.reservation !== null;
          const tileClass = [
            'seat-tile',
            slot.kind === 'buffer' ? 'seat-tile--buffer' : 'seat-tile--base',
            occupied ? 'seat-tile--occupied' : 'seat-tile--empty',
          ].join(' ');

          return (
            <li key={slot.slotNumber} className={tileClass}>
              <div className="seat-tile__top">
                <span className="seat-tile__index numeric">#{slot.slotNumber}</span>
                {slot.kind === 'buffer' ? (
                  <span className="seat-tile__tag">許容+1</span>
                ) : null}
              </div>
              <span className="seat-tile__guest">
                {slot.reservation !== null ? slot.reservation.guestName : '空席'}
              </span>
            </li>
          );
        })}
      </ol>

      <div
        className={
          isOverbooked
            ? 'invariant-wall invariant-wall--breached'
            : 'invariant-wall invariant-wall--intact'
        }
      >
        <span className="invariant-wall__line" aria-hidden="true" />
        <span className="invariant-wall__label">
          <span className="numeric">上限 {event.maxAllowed}</span>
          <HelpPopover label="不変条件の説明を表示" title="不変条件 (WithinAllowedLimit)">
            <p className="help-popover__code">
              <code>
                reservedCount &lt;= capacity ({event.capacity}) + overbookingLimit (
                {event.overbookingLimit})
              </code>
            </p>
            <p>
              通常定員 {event.capacity} 席に許容枠 +{event.overbookingLimit} を足した{' '}
              {event.maxAllowed} 件が絶対に超えてはならない上限です。
            </p>
          </HelpPopover>
        </span>
        <span className="invariant-wall__line" aria-hidden="true" />
      </div>

      {overflowSlots.length > 0 ? (
        <ol
          className="seat-map__overflow"
          aria-label={`上限超過スロット ${overflowSlots.length} 件`}
        >
          {overflowSlots.map((slot, index) => (
            <li
              key={slot.slotNumber}
              className="seat-tile seat-tile--overflow"
              style={{ animationDelay: `${index * 45}ms` }}
            >
              <div className="seat-tile__top">
                <span className="seat-tile__index numeric">#{slot.slotNumber} 超過</span>
              </div>
              <span className="seat-tile__guest">
                {slot.reservation !== null ? slot.reservation.guestName : '超過予約'}
              </span>
            </li>
          ))}
        </ol>
      ) : deflectedConflicts > 0 && burstSummary !== null ? (
        <p className="seat-map__deflected-line numeric" role="status">
          409 で {deflectedConflicts} 件をブロック（LOCK {burstSummary.lockConflicts} / FULL{' '}
          {burstSummary.capacityConflicts}）
        </p>
      ) : null}
    </div>
  );
}
