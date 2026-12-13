package com.example.overbooking.guarded;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.domain.EventState;
import com.example.overbooking.guarded.domain.OverbookingPolicy;
import com.example.overbooking.guarded.domain.PriorityScheduler;
import com.example.overbooking.guarded.domain.QueuedRequest;
import com.example.overbooking.guarded.domain.ReservationDecision;
import com.example.overbooking.guarded.domain.ReservationRecord;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.From;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.Tuple;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.Size;

class OverbookingPolicyPropertyTest {

    record BookingAttempt(boolean staleVersion, ApplicantTier tier, String guestName) {}

    record QueueStep(boolean enqueue, ApplicantTier tier) {}

    @Provide
    Arbitrary<ApplicantTier> weightedTiers() {
        return Arbitraries.frequency(Tuple.of(5, ApplicantTier.PREMIUM), Tuple.of(95, ApplicantTier.STANDARD));
    }

    @Provide
    Arbitrary<BookingAttempt> bookingAttempts() {
        Arbitrary<Boolean> stale = Arbitraries.frequency(Tuple.of(2, true), Tuple.of(8, false));
        Arbitrary<ApplicantTier> tier = weightedTiers();
        Arbitrary<String> guestName =
                Arbitraries.integers().between(1, 60).map(id -> id % 5 == 0 ? "  Guest-" + id + "  " : "Guest-" + id);
        return Combinators.combine(stale, tier, guestName).as(BookingAttempt::new);
    }

    @Provide
    Arbitrary<QueueStep> queueSteps() {
        Arbitrary<Boolean> enqueue = Arbitraries.frequency(Tuple.of(6, true), Tuple.of(4, false));
        return Combinators.combine(enqueue, weightedTiers()).as(QueueStep::new);
    }

    @Property
    void weightedTierAndDuplicateStreamsPreserveAllSafetyInvariants(
            @ForAll @IntRange(min = 1, max = 120) int capacity,
            @ForAll @IntRange(min = 1, max = 30) int overbookingLimit,
            @ForAll @Size(min = 1, max = 200) List<@From("bookingAttempts") BookingAttempt> attempts) {

        int maxAllowed = capacity + overbookingLimit;
        EventState state = new EventState(1L, "Property Workshop", capacity, overbookingLimit, 0, 0L);
        List<ReservationRecord> reservations = new ArrayList<>();
        Set<String> bookedGuests = new HashSet<>();
        Instant fixedTime = Instant.parse("2026-01-01T00:00:00Z");

        for (int i = 0; i < attempts.size(); i++) {
            BookingAttempt attempt = attempts.get(i);
            EventState previousState = state;
            String normalizedGuest = OverbookingPolicy.normalizeGuestName(attempt.guestName());
            boolean alreadyBooked = bookedGuests.contains(normalizedGuest);
            long expectedVersion = attempt.staleVersion()
                    ? (state.version() > 0 ? state.version() - 1 : state.version() + 1)
                    : state.version();

            ReservationDecision decision = OverbookingPolicy.evaluate(
                    state, expectedVersion, attempt.tier(), attempt.guestName(), alreadyBooked);

            if (alreadyBooked) {
                assertThat(decision).isEqualTo(new ReservationDecision.Duplicate(normalizedGuest));
                assertThat(state).isEqualTo(previousState);
            } else if (!OverbookingPolicy.hasCapacity(previousState, attempt.tier())) {
                assertThat(decision).isEqualTo(new ReservationDecision.Full(previousState, attempt.tier()));
                assertThat(state).isEqualTo(previousState);
            } else if (attempt.staleVersion()) {
                assertThat(decision)
                        .isEqualTo(new ReservationDecision.Conflict(expectedVersion, previousState.version()));
                assertThat(state).isEqualTo(previousState);
            } else {
                assertThat(decision).isInstanceOf(ReservationDecision.Confirmed.class);
                ReservationDecision.Confirmed confirmed = (ReservationDecision.Confirmed) decision;
                state = confirmed.nextState();
                bookedGuests.add(confirmed.guestName());
                reservations.add(
                        new ReservationRecord(i + 1L, state.id(), confirmed.guestName(), confirmed.tier(), fixedTime));
            }

            assertThat(state.reservedCount()).isLessThanOrEqualTo(maxAllowed);
            assertThat(state.reservedCount()).isEqualTo(reservations.size());
            assertThat(state.version()).isEqualTo(state.reservedCount());
            assertThat(state.isOverbooked()).isFalse();
            assertThat(OverbookingPolicy.countDuplicateGuests(reservations)).isZero();
            assertThat(OverbookingPolicy.countBufferViolations(capacity, reservations))
                    .isZero();
        }
    }

    @Property
    void prioritySchedulerEnforcesBoundedOvertakesAcrossArbitraryArrivals(
            @ForAll @IntRange(min = 1, max = 5) int maxOvertakes,
            @ForAll @Size(min = 1, max = 150) List<@From("queueSteps") QueueStep> steps) {

        List<QueuedRequest<Integer>> queue = new ArrayList<>();
        Set<Integer> enqueuedIds = new HashSet<>();
        Set<Integer> dequeuedIds = new HashSet<>();
        int nextId = 1;

        for (QueueStep step : steps) {
            if (step.enqueue() || queue.isEmpty()) {
                int id = nextId++;
                queue.add(new QueuedRequest<>(id, step.tier(), 0));
                enqueuedIds.add(id);
            } else {
                PriorityScheduler.DequeuedResult<Integer> result = PriorityScheduler.dequeueNext(queue, maxOvertakes);
                assertThat(result.overtakenCount()).isLessThanOrEqualTo(maxOvertakes);
                assertThat(dequeuedIds.add(result.payload())).isTrue();
            }
        }

        while (!queue.isEmpty()) {
            PriorityScheduler.DequeuedResult<Integer> result = PriorityScheduler.dequeueNext(queue, maxOvertakes);
            assertThat(result.overtakenCount()).isLessThanOrEqualTo(maxOvertakes);
            assertThat(dequeuedIds.add(result.payload())).isTrue();
        }

        assertThat(dequeuedIds).isEqualTo(enqueuedIds);
    }

    /**
     * The early capacity check (PreCheck) rejects exactly when the reservation count has reached the tier limit, and
     * whatever it rejects the commit-time check would also reject, at that count and at every later (larger) count.
     */
    @Property
    void earlyFullRejectionMatchesTierLimitAndIsNeverAcceptedAtCommit(
            @ForAll @IntRange(min = 0, max = 120) int capacity,
            @ForAll @IntRange(min = 0, max = 30) int overbookingLimit,
            @ForAll @IntRange(min = 0, max = 200) int reservedCount,
            @ForAll @IntRange(min = 0, max = 20) int laterCommits,
            @ForAll ApplicantTier tier) {

        EventState atArrival =
                new EventState(1L, "Early check", capacity, overbookingLimit, reservedCount, reservedCount);
        int tierLimit = tier == ApplicantTier.PREMIUM ? capacity + overbookingLimit : capacity;
        boolean earlyPass = OverbookingPolicy.hasCapacity(atArrival, tier);

        assertThat(earlyPass).isEqualTo(reservedCount < tierLimit);
        if (!earlyPass) {
            EventState atCommit = new EventState(
                    1L,
                    "Early check",
                    capacity,
                    overbookingLimit,
                    reservedCount + laterCommits,
                    reservedCount + laterCommits);
            assertThat(OverbookingPolicy.evaluate(atCommit, atCommit.version(), tier, "late-guest", false))
                    .isInstanceOf(ReservationDecision.Full.class);
        }
        if (tier == ApplicantTier.STANDARD && earlyPass) {
            assertThat(OverbookingPolicy.hasCapacity(atArrival, ApplicantTier.PREMIUM))
                    .isTrue();
        }
    }
}
