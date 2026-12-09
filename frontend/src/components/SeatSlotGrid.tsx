import {
  computeOverflowCount,
  deriveEventStatus,
  type BurstSummary,
  type EventDetail,
  type ReservationItem,
} from '../lib/overbooking';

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
      <div className="seat-map__header">
        <span className="seat-map__title">座席スロットマップ</span>
        <span className="seat-map__legend numeric">
          定員 1–{event.capacity} · 許容枠 +{event.overbookingLimit}
        </span>
      </div>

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
        <span className="invariant-wall__badge numeric">
          上限ウォール MAX {event.maxAllowed} (WithinAllowedLimit)
        </span>
        <span className="invariant-wall__line" aria-hidden="true" />
      </div>

      {overflowSlots.length > 0 ? (
        <ol className="seat-map__overflow" aria-label={`上限超過スロット ${overflowSlots.length} 件`}>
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
        <div className="seat-map__deflected" role="status">
          <span className="deflected-chip deflected-chip--main numeric">
            409 × {deflectedConflicts} 弾かれた要求
          </span>
          {burstSummary.lockConflicts > 0 ? (
            <span className="deflected-chip deflected-chip--lock numeric">
              LOCK × {burstSummary.lockConflicts}
            </span>
          ) : null}
          {burstSummary.capacityConflicts > 0 ? (
            <span className="deflected-chip deflected-chip--full numeric">
              FULL × {burstSummary.capacityConflicts}
            </span>
          ) : null}
        </div>
      ) : (
        <p className="seat-map__intact-note">上限ウォール維持中 · 超過スロットなし</p>
      )}
    </div>
  );
}
