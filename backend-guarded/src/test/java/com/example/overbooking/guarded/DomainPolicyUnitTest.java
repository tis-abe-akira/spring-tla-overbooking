package com.example.overbooking.guarded;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.domain.EventState;
import com.example.overbooking.guarded.domain.OverbookingPolicy;
import com.example.overbooking.guarded.domain.ReservationDecision;
import com.example.overbooking.guarded.domain.ReservationRecord;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class DomainPolicyUnitTest {

    @Test
    void eventStateComputesMaxAllowedTierLimitsOverbookingAndIncrement() {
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
    }

    @Test
    void normalizeGuestNameTrimsSurroundingWhitespace() {
        assertThat(OverbookingPolicy.normalizeGuestName("  Alice  ")).isEqualTo("Alice");
        assertThat(OverbookingPolicy.normalizeGuestName("Bob")).isEqualTo("Bob");
    }

    @Test
    void normalizeGuestNameFoldsFullWidthSpacesAndCharacters() {
        assertThat(OverbookingPolicy.normalizeGuestName("\u3000山田太郎\u3000")).isEqualTo("山田太郎");
        assertThat(OverbookingPolicy.normalizeGuestName("\uFF21\uFF4C\uFF49\uFF43\uFF45"))
                .isEqualTo("Alice");
        assertThat(OverbookingPolicy.isBlankGuestName("\u3000 \u00A0")).isTrue();
        assertThat(OverbookingPolicy.isBlankGuestName(null)).isTrue();
        assertThat(OverbookingPolicy.isBlankGuestName(" 山田 ")).isFalse();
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
    void countDuplicateGuestsAndBufferViolationsDetectInvariantBreaches() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        List<ReservationRecord> clean = List.of(
                new ReservationRecord(1L, 1L, "Alice", ApplicantTier.STANDARD, now),
                new ReservationRecord(2L, 1L, "Bob", ApplicantTier.STANDARD, now),
                new ReservationRecord(3L, 1L, "Vip", ApplicantTier.PREMIUM, now));

        assertThat(OverbookingPolicy.countDuplicateGuests(List.of())).isZero();
        assertThat(OverbookingPolicy.countDuplicateGuests(clean)).isZero();
        assertThat(OverbookingPolicy.countBufferViolations(2, clean)).isZero();
        assertThat(OverbookingPolicy.countBufferViolations(5, clean)).isZero();

        List<ReservationRecord> violated = List.of(
                new ReservationRecord(1L, 1L, "Alice", ApplicantTier.STANDARD, now),
                new ReservationRecord(2L, 1L, " Alice ", ApplicantTier.STANDARD, now),
                new ReservationRecord(3L, 1L, "Bob", ApplicantTier.STANDARD, now),
                new ReservationRecord(4L, 1L, "Vip", ApplicantTier.PREMIUM, now),
                new ReservationRecord(5L, 1L, "Carol", ApplicantTier.STANDARD, now));

        assertThat(OverbookingPolicy.countDuplicateGuests(violated)).isEqualTo(1);
        assertThat(OverbookingPolicy.countBufferViolations(2, violated)).isEqualTo(2);
    }
}
