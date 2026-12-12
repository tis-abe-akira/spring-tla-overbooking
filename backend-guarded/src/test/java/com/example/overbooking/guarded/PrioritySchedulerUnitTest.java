package com.example.overbooking.guarded;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.overbooking.guarded.domain.AdmissionDecisionSnapshot;
import com.example.overbooking.guarded.domain.AdmissionReason;
import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.domain.PriorityScheduler;
import com.example.overbooking.guarded.domain.QueuedRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import org.junit.jupiter.api.Test;

class PrioritySchedulerUnitTest {

    @Test
    void queuedRequestIncrementsOvertakenCountWithoutMutatingOtherFields() {
        QueuedRequest<String> initial = new QueuedRequest<>("req-1", ApplicantTier.STANDARD, 2);
        QueuedRequest<String> next = initial.withIncrementedOvertaken();

        assertThat(next.payload()).isEqualTo("req-1");
        assertThat(next.tier()).isEqualTo(ApplicantTier.STANDARD);
        assertThat(next.overtakenCount()).isEqualTo(3);
    }

    @Test
    void nextEligibleIndexHandlesEmptyQueueAndPriorityOrdering() {
        assertThat(PriorityScheduler.nextEligibleIndex(List.of(), 3)).isEqualTo(-1);

        List<QueuedRequest<String>> onlyStandards = List.of(
                new QueuedRequest<>("S1", ApplicantTier.STANDARD, 0),
                new QueuedRequest<>("S2", ApplicantTier.STANDARD, 0));
        assertThat(PriorityScheduler.nextEligibleIndex(onlyStandards, 3)).isZero();

        List<QueuedRequest<String>> twoPremiumsBehindStandard = List.of(
                new QueuedRequest<>("S1", ApplicantTier.STANDARD, 2),
                new QueuedRequest<>("P1", ApplicantTier.PREMIUM, 0),
                new QueuedRequest<>("P2", ApplicantTier.PREMIUM, 0));
        assertThat(PriorityScheduler.nextEligibleIndex(twoPremiumsBehindStandard, 3))
                .isEqualTo(1);
    }

    @Test
    void nextEligibleIndexRespectsBlockingStandardThresholdAndOrdering() {
        List<QueuedRequest<String>> blockingAtHead = List.of(
                new QueuedRequest<>("S1", ApplicantTier.STANDARD, 3),
                new QueuedRequest<>("P1", ApplicantTier.PREMIUM, 0));
        assertThat(PriorityScheduler.nextEligibleIndex(blockingAtHead, 3)).isZero();

        List<QueuedRequest<String>> premiumBeforeBlockingStandard = List.of(
                new QueuedRequest<>("S1", ApplicantTier.STANDARD, 1),
                new QueuedRequest<>("P1", ApplicantTier.PREMIUM, 0),
                new QueuedRequest<>("S2", ApplicantTier.STANDARD, 3));
        assertThat(PriorityScheduler.nextEligibleIndex(premiumBeforeBlockingStandard, 3))
                .isEqualTo(1);

        List<QueuedRequest<String>> premiumBetweenTwoBlockingStandards = List.of(
                new QueuedRequest<>("S0", ApplicantTier.STANDARD, 0),
                new QueuedRequest<>("S1", ApplicantTier.STANDARD, 3),
                new QueuedRequest<>("P1", ApplicantTier.PREMIUM, 0),
                new QueuedRequest<>("S2", ApplicantTier.STANDARD, 4));
        assertThat(PriorityScheduler.nextEligibleIndex(premiumBetweenTwoBlockingStandards, 3))
                .isZero();

        List<QueuedRequest<String>> premiumWithHighCountDoesNotBlockLaterPremium = List.of(
                new QueuedRequest<>("P0", ApplicantTier.PREMIUM, 5),
                new QueuedRequest<>("S1", ApplicantTier.STANDARD, 0));
        assertThat(PriorityScheduler.nextEligibleIndex(premiumWithHighCountDoesNotBlockLaterPremium, 3))
                .isZero();
    }

    @Test
    void dequeueNextThrowsOnEmptyQueue() {
        List<QueuedRequest<String>> empty = new ArrayList<>();
        assertThatThrownBy(() -> PriorityScheduler.dequeueNext(empty, 3)).isInstanceOf(NoSuchElementException.class);
    }

    @Test
    void dequeueNextUpdatesOvertakenOnlyForElementsAheadOfSelectedPremium() {
        List<QueuedRequest<String>> queue = new ArrayList<>(List.of(
                new QueuedRequest<>("S1", ApplicantTier.STANDARD, 0),
                new QueuedRequest<>("S2", ApplicantTier.STANDARD, 1),
                new QueuedRequest<>("P1", ApplicantTier.PREMIUM, 0),
                new QueuedRequest<>("S3", ApplicantTier.STANDARD, 0)));

        PriorityScheduler.DequeuedResult<String> first = PriorityScheduler.dequeueNext(queue, 3);
        assertThat(first)
                .isEqualTo(new PriorityScheduler.DequeuedResult<>(
                        "P1",
                        ApplicantTier.PREMIUM,
                        0,
                        new AdmissionDecisionSnapshot(
                                ApplicantTier.PREMIUM, AdmissionReason.PREMIUM_OVERTAKE, 2, 4, 1, 3, false, 0, 2, 3)));
        assertThat(queue)
                .containsExactly(
                        new QueuedRequest<>("S1", ApplicantTier.STANDARD, 1),
                        new QueuedRequest<>("S2", ApplicantTier.STANDARD, 2),
                        new QueuedRequest<>("S3", ApplicantTier.STANDARD, 0));

        PriorityScheduler.DequeuedResult<String> second = PriorityScheduler.dequeueNext(queue, 3);
        assertThat(second)
                .isEqualTo(new PriorityScheduler.DequeuedResult<>(
                        "S1",
                        ApplicantTier.STANDARD,
                        1,
                        new AdmissionDecisionSnapshot(
                                ApplicantTier.STANDARD,
                                AdmissionReason.STANDARD_NO_PREMIUM_WAITING,
                                0,
                                3,
                                0,
                                3,
                                false,
                                1,
                                0,
                                3)));
        assertThat(queue)
                .containsExactly(
                        new QueuedRequest<>("S2", ApplicantTier.STANDARD, 2),
                        new QueuedRequest<>("S3", ApplicantTier.STANDARD, 0));
    }

    @Test
    void dequeueNextCapsOvertakesAtMaxOvertakesBeforeServingWaitingStandard() {
        List<QueuedRequest<String>> queue = new ArrayList<>(List.of(
                new QueuedRequest<>("S1", ApplicantTier.STANDARD, 0),
                new QueuedRequest<>("P1", ApplicantTier.PREMIUM, 0),
                new QueuedRequest<>("P2", ApplicantTier.PREMIUM, 0),
                new QueuedRequest<>("P3", ApplicantTier.PREMIUM, 0),
                new QueuedRequest<>("P4", ApplicantTier.PREMIUM, 0)));

        List<PriorityScheduler.DequeuedResult<String>> order = new ArrayList<>();
        while (!queue.isEmpty()) {
            order.add(PriorityScheduler.dequeueNext(queue, 3));
        }

        assertThat(order)
                .containsExactly(
                        new PriorityScheduler.DequeuedResult<>(
                                "P1",
                                ApplicantTier.PREMIUM,
                                0,
                                new AdmissionDecisionSnapshot(
                                        ApplicantTier.PREMIUM,
                                        AdmissionReason.PREMIUM_OVERTAKE,
                                        1,
                                        5,
                                        4,
                                        1,
                                        false,
                                        0,
                                        1,
                                        3)),
                        new PriorityScheduler.DequeuedResult<>(
                                "P2",
                                ApplicantTier.PREMIUM,
                                0,
                                new AdmissionDecisionSnapshot(
                                        ApplicantTier.PREMIUM,
                                        AdmissionReason.PREMIUM_OVERTAKE,
                                        1,
                                        4,
                                        3,
                                        1,
                                        false,
                                        0,
                                        1,
                                        3)),
                        new PriorityScheduler.DequeuedResult<>(
                                "P3",
                                ApplicantTier.PREMIUM,
                                0,
                                new AdmissionDecisionSnapshot(
                                        ApplicantTier.PREMIUM,
                                        AdmissionReason.PREMIUM_OVERTAKE,
                                        1,
                                        3,
                                        2,
                                        1,
                                        false,
                                        0,
                                        1,
                                        3)),
                        new PriorityScheduler.DequeuedResult<>(
                                "S1",
                                ApplicantTier.STANDARD,
                                3,
                                new AdmissionDecisionSnapshot(
                                        ApplicantTier.STANDARD,
                                        AdmissionReason.STANDARD_OVERTAKE_LIMIT_REACHED,
                                        0,
                                        2,
                                        1,
                                        1,
                                        true,
                                        3,
                                        0,
                                        3)),
                        new PriorityScheduler.DequeuedResult<>(
                                "P4",
                                ApplicantTier.PREMIUM,
                                0,
                                new AdmissionDecisionSnapshot(
                                        ApplicantTier.PREMIUM,
                                        AdmissionReason.PREMIUM_AT_HEAD,
                                        0,
                                        1,
                                        1,
                                        0,
                                        false,
                                        0,
                                        0,
                                        3)));
    }

    @Test
    void dequeueNextClassifiesAllFiveAdmissionReasonsAndBlockingBoundary() {
        List<QueuedRequest<String>> aheadOfBlockingQueue = new ArrayList<>(List.of(
                new QueuedRequest<>("S0", ApplicantTier.STANDARD, 2),
                new QueuedRequest<>("S1", ApplicantTier.STANDARD, 3),
                new QueuedRequest<>("P1", ApplicantTier.PREMIUM, 0)));

        PriorityScheduler.DequeuedResult<String> aheadOfBlocking =
                PriorityScheduler.dequeueNext(aheadOfBlockingQueue, 3);
        assertThat(aheadOfBlocking.payload()).isEqualTo("S0");
        assertThat(aheadOfBlocking.decision())
                .isEqualTo(new AdmissionDecisionSnapshot(
                        ApplicantTier.STANDARD,
                        AdmissionReason.STANDARD_AHEAD_OF_BLOCKING_STANDARD,
                        0,
                        3,
                        1,
                        2,
                        true,
                        2,
                        0,
                        3));

        PriorityScheduler.DequeuedResult<String> limitReached = PriorityScheduler.dequeueNext(aheadOfBlockingQueue, 3);
        assertThat(limitReached.payload()).isEqualTo("S1");
        assertThat(limitReached.decision())
                .isEqualTo(new AdmissionDecisionSnapshot(
                        ApplicantTier.STANDARD,
                        AdmissionReason.STANDARD_OVERTAKE_LIMIT_REACHED,
                        0,
                        2,
                        1,
                        1,
                        true,
                        3,
                        0,
                        3));

        PriorityScheduler.DequeuedResult<String> premiumAtHead = PriorityScheduler.dequeueNext(aheadOfBlockingQueue, 3);
        assertThat(premiumAtHead.payload()).isEqualTo("P1");
        assertThat(premiumAtHead.decision())
                .isEqualTo(new AdmissionDecisionSnapshot(
                        ApplicantTier.PREMIUM, AdmissionReason.PREMIUM_AT_HEAD, 0, 1, 1, 0, false, 0, 0, 3));

        List<QueuedRequest<String>> nonBlockingBoundaryQueue = new ArrayList<>(List.of(
                new QueuedRequest<>("S0", ApplicantTier.STANDARD, 2),
                new QueuedRequest<>("P1", ApplicantTier.PREMIUM, 0)));
        PriorityScheduler.DequeuedResult<String> overtakeAtBoundary =
                PriorityScheduler.dequeueNext(nonBlockingBoundaryQueue, 3);
        assertThat(overtakeAtBoundary.decision().reason()).isEqualTo(AdmissionReason.PREMIUM_OVERTAKE);
        assertThat(overtakeAtBoundary.decision().blockingStandardWaiting()).isFalse();
        assertThat(overtakeAtBoundary.decision().overtakenByThisAdmission()).isEqualTo(1);
    }
}
