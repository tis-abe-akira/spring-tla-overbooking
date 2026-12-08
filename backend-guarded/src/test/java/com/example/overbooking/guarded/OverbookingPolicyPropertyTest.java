package com.example.overbooking.guarded;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.overbooking.guarded.domain.EventState;
import com.example.overbooking.guarded.domain.OverbookingPolicy;
import com.example.overbooking.guarded.domain.ReservationDecision;
import java.util.ArrayList;
import java.util.List;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.From;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.Size;

class OverbookingPolicyPropertyTest {

    record BookingAttempt(boolean staleVersion, String guestName) {}

    @Provide
    Arbitrary<BookingAttempt> bookingAttempts() {
        Arbitrary<Boolean> stale = Arbitraries.of(true, false);
        Arbitrary<String> guestName =
                Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(16);
        return Combinators.combine(stale, guestName).as(BookingAttempt::new);
    }

    @Property
    void mixedFreshAndStaleRequestsPreserveAllOverbookingInvariants(
            @ForAll @IntRange(min = 0, max = 50) int capacity,
            @ForAll @IntRange(min = 0, max = 20) int overbookingLimit,
            @ForAll @Size(min = 1, max = 100) List<@From("bookingAttempts") BookingAttempt> attempts) {

        int maxAllowed = capacity + overbookingLimit;
        EventState state = new EventState(1L, "Property Workshop", capacity, overbookingLimit, 0, 0L);
        List<String> reservations = new ArrayList<>();

        for (BookingAttempt attempt : attempts) {
            EventState previousState = state;
            long expectedVersion = attempt.staleVersion()
                    ? (state.version() > 0 ? state.version() - 1 : state.version() + 1)
                    : state.version();

            ReservationDecision decision = OverbookingPolicy.evaluate(state, expectedVersion, attempt.guestName());

            if (attempt.staleVersion()) {
                assertThat(decision).isInstanceOf(ReservationDecision.Conflict.class);
                ReservationDecision.Conflict conflict = (ReservationDecision.Conflict) decision;
                assertThat(conflict.expectedVersion()).isEqualTo(expectedVersion);
                assertThat(conflict.actualVersion()).isEqualTo(previousState.version());
                assertThat(state).isEqualTo(previousState);
            } else if (!OverbookingPolicy.hasCapacity(previousState)) {
                assertThat(decision).isInstanceOf(ReservationDecision.Full.class);
                assertThat(state).isEqualTo(previousState);
            } else {
                assertThat(decision).isInstanceOf(ReservationDecision.Confirmed.class);
                ReservationDecision.Confirmed confirmed = (ReservationDecision.Confirmed) decision;
                state = confirmed.nextState();
                reservations.add(confirmed.guestName());
            }

            assertThat(state.reservedCount()).isLessThanOrEqualTo(maxAllowed);
            assertThat(state.reservedCount()).isEqualTo(reservations.size());
            assertThat(state.version()).isEqualTo(state.reservedCount());
            assertThat(state.isOverbooked()).isFalse();
        }
    }

    @Property
    void sequentialFreshRequestsFillExactlyUpToMaxAllowed(
            @ForAll @IntRange(min = 0, max = 50) int capacity,
            @ForAll @IntRange(min = 0, max = 20) int overbookingLimit,
            @ForAll @IntRange(min = 0, max = 100) int requestCount) {

        int maxAllowed = capacity + overbookingLimit;
        EventState state = new EventState(1L, "Sequential Workshop", capacity, overbookingLimit, 0, 0L);
        int confirmedCount = 0;
        int fullCount = 0;

        for (int i = 0; i < requestCount; i++) {
            ReservationDecision decision = OverbookingPolicy.evaluate(state, state.version(), "Guest-" + i);
            switch (decision) {
                case ReservationDecision.Confirmed confirmed -> {
                    state = confirmed.nextState();
                    confirmedCount++;
                }
                case ReservationDecision.Full ignored -> fullCount++;
                case ReservationDecision.Conflict conflict ->
                    throw new AssertionError("Fresh sequential request should not conflict: " + conflict);
            }
        }

        int expectedConfirmed = Math.min(requestCount, maxAllowed);
        int expectedFull = Math.max(0, requestCount - maxAllowed);

        assertThat(confirmedCount).isEqualTo(expectedConfirmed);
        assertThat(fullCount).isEqualTo(expectedFull);
        assertThat(state.reservedCount()).isEqualTo(expectedConfirmed);
        assertThat(state.version()).isEqualTo(expectedConfirmed);
        assertThat(state.isOverbooked()).isFalse();
    }
}
