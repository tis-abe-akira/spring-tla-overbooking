package com.example.overbooking.guarded;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.domain.CancelDecision;
import com.example.overbooking.guarded.domain.EventState;
import com.example.overbooking.guarded.domain.OverbookingPolicy;
import com.example.overbooking.guarded.domain.PriorityScheduler;
import com.example.overbooking.guarded.domain.QueuedRequest;
import com.example.overbooking.guarded.domain.ReservationDecision;
import com.example.overbooking.guarded.domain.ReservationRecord;
import com.example.overbooking.guarded.domain.ReservationStatus;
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

    record BookingAttempt(boolean cancel, boolean staleVersion, ApplicantTier tier, String guestName, int targetSeed) {}

    record QueueStep(boolean enqueue, ApplicantTier tier) {}

    @Provide
    Arbitrary<ApplicantTier> weightedTiers() {
        return Arbitraries.frequency(Tuple.of(5, ApplicantTier.PREMIUM), Tuple.of(95, ApplicantTier.STANDARD));
    }

    @Provide
    Arbitrary<BookingAttempt> bookingAttempts() {
        Arbitrary<Boolean> cancel = Arbitraries.frequency(Tuple.of(3, true), Tuple.of(7, false));
        Arbitrary<Boolean> stale = Arbitraries.frequency(Tuple.of(2, true), Tuple.of(8, false));
        Arbitrary<ApplicantTier> tier = weightedTiers();
        Arbitrary<String> guestName =
                Arbitraries.integers().between(1, 60).map(id -> id % 5 == 0 ? "  Guest-" + id + "  " : "Guest-" + id);
        Arbitrary<Integer> targetSeed = Arbitraries.integers().between(0, 1000);
        return Combinators.combine(cancel, stale, tier, guestName, targetSeed).as(BookingAttempt::new);
    }

    @Provide
    Arbitrary<QueueStep> queueSteps() {
        Arbitrary<Boolean> enqueue = Arbitraries.frequency(Tuple.of(6, true), Tuple.of(4, false));
        return Combinators.combine(enqueue, weightedTiers()).as(QueueStep::new);
    }

    @Property
    void weightedTierAndDuplicateStreamsWithCancellationPreserveAllSafetyInvariants(
            @ForAll @IntRange(min = 1, max = 120) int capacity,
            @ForAll @IntRange(min = 1, max = 30) int overbookingLimit,
            @ForAll @Size(min = 1, max = 200) List<@From("bookingAttempts") BookingAttempt> attempts) {

        int maxAllowed = capacity + overbookingLimit;
        EventState state = new EventState(1L, "Property Workshop", capacity, overbookingLimit, 0, 0L);
        List<ReservationRecord> reservations = new ArrayList<>();
        Set<String> bookedGuests = new HashSet<>();
        Instant fixedTime = Instant.parse("2026-01-01T00:00:00Z");
        int confirmedCount = 0;
        int cancelledCount = 0;

        for (int i = 0; i < attempts.size(); i++) {
            BookingAttempt attempt = attempts.get(i);
            EventState previousState = state;
            long expectedVersion = attempt.staleVersion()
                    ? (state.version() > 0 ? state.version() - 1 : state.version() + 1)
                    : state.version();

            if (attempt.cancel() && !reservations.isEmpty()) {
                int idx = attempt.targetSeed() % reservations.size();
                ReservationRecord target = reservations.get(idx);
                CancelDecision cancelDecision = OverbookingPolicy.evaluateCancel(state, expectedVersion, target);
                if (target.status() == ReservationStatus.CANCELLED) {
                    assertThat(cancelDecision).isEqualTo(new CancelDecision.AlreadyCancelled(target.id()));
                    assertThat(state).isEqualTo(previousState);
                } else if (attempt.staleVersion()) {
                    assertThat(cancelDecision)
                            .isEqualTo(new CancelDecision.Conflict(expectedVersion, previousState.version()));
                    assertThat(state).isEqualTo(previousState);
                } else {
                    assertThat(cancelDecision).isInstanceOf(CancelDecision.Cancelled.class);
                    CancelDecision.Cancelled cancelled = (CancelDecision.Cancelled) cancelDecision;
                    state = cancelled.nextState();
                    cancelledCount++;
                    bookedGuests.remove(target.guestName());
                    reservations.set(
                            idx,
                            new ReservationRecord(
                                    target.id(),
                                    target.eventId(),
                                    target.guestName(),
                                    target.tier(),
                                    ReservationStatus.CANCELLED,
                                    target.createdAt(),
                                    fixedTime));
                }
            } else {
                String normalizedGuest = OverbookingPolicy.normalizeGuestName(attempt.guestName());
                boolean alreadyBooked = bookedGuests.contains(normalizedGuest);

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
                    confirmedCount++;
                    bookedGuests.add(confirmed.guestName());
                    reservations.add(new ReservationRecord(
                            i + 1L,
                            state.id(),
                            confirmed.guestName(),
                            confirmed.tier(),
                            ReservationStatus.CONFIRMED,
                            fixedTime,
                            null));
                }
            }

            long activeCount = reservations.stream()
                    .filter(r -> r.status() == ReservationStatus.CONFIRMED)
                    .count();
            long activeStandardCount = reservations.stream()
                    .filter(r -> r.status() == ReservationStatus.CONFIRMED && r.tier() == ApplicantTier.STANDARD)
                    .count();

            assertThat(state.reservedCount()).isLessThanOrEqualTo(maxAllowed);
            assertThat(state.reservedCount()).isEqualTo((int) activeCount);
            assertThat(state.version()).isEqualTo(confirmedCount + cancelledCount);
            assertThat(state.isOverbooked()).isFalse();
            assertThat(activeStandardCount).isLessThanOrEqualTo(capacity);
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
}
