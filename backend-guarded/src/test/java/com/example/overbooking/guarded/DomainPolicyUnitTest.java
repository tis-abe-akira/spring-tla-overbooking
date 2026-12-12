package com.example.overbooking.guarded;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.domain.CancelDecision;
import com.example.overbooking.guarded.domain.EventState;
import com.example.overbooking.guarded.domain.OverbookingPolicy;
import com.example.overbooking.guarded.domain.ReservationDecision;
import com.example.overbooking.guarded.domain.ReservationRecord;
import com.example.overbooking.guarded.domain.ReservationStatus;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class DomainPolicyUnitTest {

    @Test
    void eventStateComputesMaxAllowedTierLimitsOverbookingIncrementAndDecrement() {
        EventState base = new EventState(1L, "Workshop", 100, 10, 99, 5L);

        assertThat(base.maxAllowed()).isEqualTo(110);
        assertThat(base.tierLimit(ApplicantTier.STANDARD)).isEqualTo(100);
        assertThat(base.tierLimit(ApplicantTier.PREMIUM)).isEqualTo(110);
        assertThat(base.isOverbooked()).isFalse();

        EventState atMax = new EventState(1L, "Workshop", 100, 10, 110, 110L);
        assertThat(atMax.isOverbooked()).isFalse();

        EventState overMax = new EventState(1L, "Workshop", 100, 10, 111, 111L);
        assertThat(overMax.isOverbooked()).isTrue();

        EventState incremented = base.withIncrementedReservation();
        assertThat(incremented.id()).isEqualTo(1L);
        assertThat(incremented.name()).isEqualTo("Workshop");
        assertThat(incremented.capacity()).isEqualTo(100);
        assertThat(incremented.overbookingLimit()).isEqualTo(10);
        assertThat(incremented.reservedCount()).isEqualTo(100);
        assertThat(incremented.version()).isEqualTo(6L);

        EventState decremented = incremented.withDecrementedReservation();
        assertThat(decremented.reservedCount()).isEqualTo(99);
        assertThat(decremented.version()).isEqualTo(7L);
    }

    @Test
    void normalizeGuestNameTrimsSurroundingWhitespace() {
        assertThat(OverbookingPolicy.normalizeGuestName("  Alice  ")).isEqualTo("Alice");
        assertThat(OverbookingPolicy.normalizeGuestName("Bob")).isEqualTo("Bob");
    }

    @Test
    void hasCapacitySeparatesBaseCapacityForStandardAndBufferForPremium() {
        EventState belowBase = new EventState(1L, "Workshop", 100, 10, 99, 99L);
        EventState atBase = new EventState(1L, "Workshop", 100, 10, 100, 100L);
        EventState lastBufferSlot = new EventState(1L, "Workshop", 100, 10, 109, 109L);
        EventState atMax = new EventState(1L, "Workshop", 100, 10, 110, 110L);

        assertThat(OverbookingPolicy.hasCapacity(belowBase, ApplicantTier.STANDARD))
                .isTrue();
        assertThat(OverbookingPolicy.hasCapacity(belowBase, ApplicantTier.PREMIUM))
                .isTrue();

        assertThat(OverbookingPolicy.hasCapacity(atBase, ApplicantTier.STANDARD))
                .isFalse();
        assertThat(OverbookingPolicy.hasCapacity(atBase, ApplicantTier.PREMIUM)).isTrue();

        assertThat(OverbookingPolicy.hasCapacity(lastBufferSlot, ApplicantTier.STANDARD))
                .isFalse();
        assertThat(OverbookingPolicy.hasCapacity(lastBufferSlot, ApplicantTier.PREMIUM))
                .isTrue();

        assertThat(OverbookingPolicy.hasCapacity(atMax, ApplicantTier.STANDARD)).isFalse();
        assertThat(OverbookingPolicy.hasCapacity(atMax, ApplicantTier.PREMIUM)).isFalse();
    }

    @Test
    void evaluateAppliesDuplicateThenCapacityThenVersionPrecedence() {
        EventState openState = new EventState(1L, "Workshop", 2, 1, 1, 1L);
        EventState baseFullState = new EventState(1L, "Workshop", 2, 1, 2, 2L);
        EventState maxFullState = new EventState(1L, "Workshop", 2, 1, 3, 3L);

        ReservationDecision duplicate =
                OverbookingPolicy.evaluate(maxFullState, 0L, ApplicantTier.STANDARD, " Alice ", true);
        assertThat(duplicate).isEqualTo(new ReservationDecision.Duplicate("Alice"));

        ReservationDecision standardFull =
                OverbookingPolicy.evaluate(baseFullState, 0L, ApplicantTier.STANDARD, "Bob", false);
        assertThat(standardFull).isEqualTo(new ReservationDecision.Full(baseFullState, ApplicantTier.STANDARD));

        ReservationDecision premiumFull =
                OverbookingPolicy.evaluate(maxFullState, 3L, ApplicantTier.PREMIUM, "Vip", false);
        assertThat(premiumFull).isEqualTo(new ReservationDecision.Full(maxFullState, ApplicantTier.PREMIUM));

        ReservationDecision conflict =
                OverbookingPolicy.evaluate(openState, 0L, ApplicantTier.STANDARD, "Carol", false);
        assertThat(conflict).isEqualTo(new ReservationDecision.Conflict(0L, 1L));

        ReservationDecision standardConfirmed =
                OverbookingPolicy.evaluate(openState, 1L, ApplicantTier.STANDARD, "  Carol  ", false);
        assertThat(standardConfirmed)
                .isEqualTo(new ReservationDecision.Confirmed(
                        new EventState(1L, "Workshop", 2, 1, 2, 2L), "Carol", ApplicantTier.STANDARD));

        ReservationDecision premiumBufferConfirmed =
                OverbookingPolicy.evaluate(baseFullState, 2L, ApplicantTier.PREMIUM, " Vip ", false);
        assertThat(premiumBufferConfirmed)
                .isEqualTo(new ReservationDecision.Confirmed(
                        new EventState(1L, "Workshop", 2, 1, 3, 3L), "Vip", ApplicantTier.PREMIUM));
    }

    @Test
    void evaluateCancelChecksAlreadyCancelledThenVersionAndPositiveCount() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        EventState activeEvent = new EventState(1L, "Workshop", 2, 1, 2, 5L);
        EventState emptyEvent = new EventState(1L, "Workshop", 2, 1, 0, 6L);
        ReservationRecord confirmed =
                new ReservationRecord(10L, 1L, "Alice", ApplicantTier.STANDARD, ReservationStatus.CONFIRMED, now, null);
        ReservationRecord cancelled =
                new ReservationRecord(11L, 1L, "Bob", ApplicantTier.STANDARD, ReservationStatus.CANCELLED, now, now);

        assertThat(OverbookingPolicy.evaluateCancel(activeEvent, 5L, cancelled))
                .isEqualTo(new CancelDecision.AlreadyCancelled(11L));

        assertThat(OverbookingPolicy.evaluateCancel(activeEvent, 4L, confirmed))
                .isEqualTo(new CancelDecision.Conflict(4L, 5L));

        assertThat(OverbookingPolicy.evaluateCancel(emptyEvent, 6L, confirmed))
                .isEqualTo(new CancelDecision.Conflict(6L, 6L));

        assertThat(OverbookingPolicy.evaluateCancel(activeEvent, 5L, confirmed))
                .isEqualTo(new CancelDecision.Cancelled(new EventState(1L, "Workshop", 2, 1, 1, 6L), confirmed));
    }

    @Test
    void countDuplicateGuestsAndBufferViolationsDetectInvariantBreaches() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        List<ReservationRecord> clean = List.of(
                new ReservationRecord(1L, 1L, "Alice", ApplicantTier.STANDARD, ReservationStatus.CONFIRMED, now, null),
                new ReservationRecord(2L, 1L, "Bob", ApplicantTier.STANDARD, ReservationStatus.CONFIRMED, now, null),
                new ReservationRecord(3L, 1L, "Vip", ApplicantTier.PREMIUM, ReservationStatus.CONFIRMED, now, null));

        assertThat(OverbookingPolicy.countDuplicateGuests(List.of())).isZero();
        assertThat(OverbookingPolicy.countDuplicateGuests(clean)).isZero();
        assertThat(OverbookingPolicy.countBufferViolations(2, clean)).isZero();
        assertThat(OverbookingPolicy.countBufferViolations(5, clean)).isZero();

        List<ReservationRecord> withCancelledAndRebooked = List.of(
                new ReservationRecord(1L, 1L, "Alice", ApplicantTier.STANDARD, ReservationStatus.CANCELLED, now, now),
                new ReservationRecord(2L, 1L, "Bob", ApplicantTier.STANDARD, ReservationStatus.CONFIRMED, now, null),
                new ReservationRecord(3L, 1L, "Alice", ApplicantTier.STANDARD, ReservationStatus.CONFIRMED, now, null),
                new ReservationRecord(4L, 1L, "Vip", ApplicantTier.PREMIUM, ReservationStatus.CONFIRMED, now, null));
        assertThat(OverbookingPolicy.countDuplicateGuests(withCancelledAndRebooked))
                .isZero();
        assertThat(OverbookingPolicy.countBufferViolations(2, withCancelledAndRebooked))
                .isZero();

        List<ReservationRecord> violated = List.of(
                new ReservationRecord(1L, 1L, "Alice", ApplicantTier.STANDARD, ReservationStatus.CONFIRMED, now, null),
                new ReservationRecord(
                        2L, 1L, " Alice ", ApplicantTier.STANDARD, ReservationStatus.CONFIRMED, now, null),
                new ReservationRecord(3L, 1L, "Bob", ApplicantTier.STANDARD, ReservationStatus.CONFIRMED, now, null),
                new ReservationRecord(4L, 1L, "Vip", ApplicantTier.PREMIUM, ReservationStatus.CONFIRMED, now, null),
                new ReservationRecord(5L, 1L, "Carol", ApplicantTier.STANDARD, ReservationStatus.CONFIRMED, now, null));

        assertThat(OverbookingPolicy.countDuplicateGuests(violated)).isEqualTo(1);
        assertThat(OverbookingPolicy.countBufferViolations(2, violated)).isEqualTo(2);
    }
}
