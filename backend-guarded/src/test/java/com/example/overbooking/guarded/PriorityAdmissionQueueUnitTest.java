package com.example.overbooking.guarded;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.overbooking.guarded.domain.AdmissionDecisionSnapshot;
import com.example.overbooking.guarded.domain.AdmissionReason;
import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.service.PriorityAdmissionQueue;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class PriorityAdmissionQueueUnitTest {

    private static final long EVENT_ID = 1L;

    @Test
    void acquireAndReleaseManageActiveCommitsAndIgnoreSpuriousRelease() throws Exception {
        PriorityAdmissionQueue queue = new PriorityAdmissionQueue(3, 1);

        assertThat(queue.activeCommits(EVENT_ID)).isZero();
        assertThat(queue.waitingCount(EVENT_ID)).isZero();

        queue.release(EVENT_ID);
        assertThat(queue.activeCommits(EVENT_ID)).isZero();

        PriorityAdmissionQueue.AdmissionPermit permit = queue.acquire(EVENT_ID, ApplicantTier.STANDARD);
        assertThat(permit.overtakenCount()).isZero();
        assertThat(permit.waitMs()).isBetween(0L, 10_000L);
        assertThat(permit.requeued()).isFalse();
        assertThat(permit.activeCommitsAfter()).isEqualTo(1);
        assertThat(permit.maxConcurrentCommits()).isEqualTo(1);
        assertThat(permit.decision())
                .isEqualTo(new AdmissionDecisionSnapshot(
                        ApplicantTier.STANDARD,
                        AdmissionReason.STANDARD_NO_PREMIUM_WAITING,
                        0,
                        1,
                        0,
                        1,
                        false,
                        0,
                        0,
                        3));
        assertThat(queue.activeCommits(EVENT_ID)).isEqualTo(1);
        assertThat(queue.waitingCount(EVENT_ID)).isZero();

        CountDownLatch otherThreadEntered = new CountDownLatch(1);
        Thread other = Thread.ofVirtual().start(() -> {
            otherThreadEntered.countDown();
            queue.release(EVENT_ID);
        });
        assertThat(otherThreadEntered.await(500, TimeUnit.MILLISECONDS)).isTrue();
        other.join(500);
        assertThat(other.isAlive()).isFalse();
        assertThat(queue.activeCommits(EVENT_ID)).isZero();
    }

    @Test
    void waitingPremiumsOvertakeStandardUpToMaxOvertakesThenStandardProceeds() throws Exception {
        PriorityAdmissionQueue queue = new PriorityAdmissionQueue(2, 1);
        queue.acquire(EVENT_ID, ApplicantTier.STANDARD);

        List<String> admissionOrder = new CopyOnWriteArrayList<>();
        AtomicReference<PriorityAdmissionQueue.AdmissionPermit> standardPermit = new AtomicReference<>();
        AtomicReference<PriorityAdmissionQueue.AdmissionPermit> firstPremiumPermit = new AtomicReference<>();
        AtomicReference<PriorityAdmissionQueue.AdmissionPermit> thirdPremiumPermit = new AtomicReference<>();
        CountDownLatch allDone = new CountDownLatch(4);

        Thread s1 = startWaiter(queue, ApplicantTier.STANDARD, false, 0, permit -> {
            standardPermit.set(permit);
            admissionOrder.add("S1");
            queue.release(EVENT_ID);
            allDone.countDown();
        });
        awaitWaitingCount(queue, 1);

        Thread p1 = startWaiter(queue, ApplicantTier.PREMIUM, false, 0, permit -> {
            firstPremiumPermit.set(permit);
            admissionOrder.add("P1");
            queue.release(EVENT_ID);
            allDone.countDown();
        });
        awaitWaitingCount(queue, 2);

        Thread p2 = startWaiter(queue, ApplicantTier.PREMIUM, false, 0, permit -> {
            admissionOrder.add("P2");
            queue.release(EVENT_ID);
            allDone.countDown();
        });
        awaitWaitingCount(queue, 3);

        Thread p3 = startWaiter(queue, ApplicantTier.PREMIUM, false, 0, permit -> {
            thirdPremiumPermit.set(permit);
            admissionOrder.add("P3");
            queue.release(EVENT_ID);
            allDone.countDown();
        });
        awaitWaitingCount(queue, 4);

        queue.release(EVENT_ID);

        assertThat(allDone.await(500, TimeUnit.MILLISECONDS)).isTrue();
        s1.join(500);
        p1.join(500);
        p2.join(500);
        p3.join(500);

        assertThat(admissionOrder).containsExactly("P1", "P2", "S1", "P3");
        assertThat(firstPremiumPermit.get().decision())
                .isEqualTo(new AdmissionDecisionSnapshot(
                        ApplicantTier.PREMIUM, AdmissionReason.PREMIUM_OVERTAKE, 1, 4, 3, 1, false, 0, 1, 2));
        assertThat(standardPermit.get().overtakenCount()).isEqualTo(2);
        assertThat(standardPermit.get().requeued()).isFalse();
        assertThat(standardPermit.get().activeCommitsAfter()).isEqualTo(1);
        assertThat(standardPermit.get().maxConcurrentCommits()).isEqualTo(1);
        assertThat(standardPermit.get().decision())
                .isEqualTo(new AdmissionDecisionSnapshot(
                        ApplicantTier.STANDARD,
                        AdmissionReason.STANDARD_OVERTAKE_LIMIT_REACHED,
                        0,
                        2,
                        1,
                        1,
                        true,
                        2,
                        0,
                        2));
        assertThat(thirdPremiumPermit.get().decision())
                .isEqualTo(new AdmissionDecisionSnapshot(
                        ApplicantTier.PREMIUM, AdmissionReason.PREMIUM_AT_HEAD, 0, 1, 1, 0, false, 0, 0, 2));
        assertThat(queue.activeCommits(EVENT_ID)).isZero();
        assertThat(queue.waitingCount(EVENT_ID)).isZero();
    }

    @Test
    void requeueAndAcquirePlacesCallerAtHeadPreservingOvertakenCount() throws Exception {
        PriorityAdmissionQueue queue = new PriorityAdmissionQueue(2, 1);
        queue.acquire(EVENT_ID, ApplicantTier.STANDARD);

        List<String> admissionOrder = new CopyOnWriteArrayList<>();
        AtomicReference<PriorityAdmissionQueue.AdmissionPermit> requeuedPermit = new AtomicReference<>();
        CountDownLatch allDone = new CountDownLatch(3);

        Thread tailStandard = startWaiter(queue, ApplicantTier.STANDARD, false, 0, permit -> {
            admissionOrder.add("TailS");
            queue.release(EVENT_ID);
            allDone.countDown();
        });
        awaitWaitingCount(queue, 1);

        Thread retriedStandard = startWaiter(queue, ApplicantTier.STANDARD, true, 2, permit -> {
            requeuedPermit.set(permit);
            admissionOrder.add("RetryS");
            queue.release(EVENT_ID);
            allDone.countDown();
        });
        awaitWaitingCount(queue, 2);

        Thread laterPremium = startWaiter(queue, ApplicantTier.PREMIUM, false, 0, permit -> {
            admissionOrder.add("LateP");
            queue.release(EVENT_ID);
            allDone.countDown();
        });
        awaitWaitingCount(queue, 3);

        queue.release(EVENT_ID);

        assertThat(allDone.await(500, TimeUnit.MILLISECONDS)).isTrue();
        tailStandard.join(500);
        retriedStandard.join(500);
        laterPremium.join(500);

        assertThat(admissionOrder).containsExactly("RetryS", "LateP", "TailS");
        assertThat(requeuedPermit.get().overtakenCount()).isEqualTo(2);
        assertThat(requeuedPermit.get().requeued()).isTrue();
        assertThat(requeuedPermit.get().activeCommitsAfter()).isEqualTo(1);
        assertThat(requeuedPermit.get().maxConcurrentCommits()).isEqualTo(1);
        assertThat(requeuedPermit.get().decision())
                .isEqualTo(new AdmissionDecisionSnapshot(
                        ApplicantTier.STANDARD,
                        AdmissionReason.STANDARD_OVERTAKE_LIMIT_REACHED,
                        0,
                        3,
                        1,
                        2,
                        true,
                        2,
                        0,
                        2));
    }

    @Test
    void interruptedWaiterRemovesOnlyItselfAndUnblocksFollowingWaiters() throws Exception {
        PriorityAdmissionQueue queue = new PriorityAdmissionQueue(3, 1);
        queue.acquire(EVENT_ID, ApplicantTier.STANDARD);

        CountDownLatch interruptedCaught = new CountDownLatch(1);
        Thread doomedWaiter = Thread.ofVirtual().start(() -> {
            try {
                queue.acquire(EVENT_ID, ApplicantTier.STANDARD);
            } catch (InterruptedException ex) {
                interruptedCaught.countDown();
            }
        });
        awaitWaitingCount(queue, 1);

        CountDownLatch healthyAcquired = new CountDownLatch(1);
        Thread healthyWaiter = startWaiter(queue, ApplicantTier.STANDARD, false, 0, permit -> {
            healthyAcquired.countDown();
            queue.release(EVENT_ID);
        });
        awaitWaitingCount(queue, 2);

        doomedWaiter.interrupt();
        assertThat(interruptedCaught.await(500, TimeUnit.MILLISECONDS)).isTrue();
        doomedWaiter.join(500);
        assertThat(queue.waitingCount(EVENT_ID)).isEqualTo(1);

        queue.release(EVENT_ID);
        assertThat(healthyAcquired.await(500, TimeUnit.MILLISECONDS)).isTrue();
        healthyWaiter.join(500);
        assertThat(queue.activeCommits(EVENT_ID)).isZero();
        assertThat(queue.waitingCount(EVENT_ID)).isZero();
    }

    @Test
    void eachEventHasItsOwnLaneSoABusyEventDoesNotBlockOthers() throws Exception {
        PriorityAdmissionQueue queue = new PriorityAdmissionQueue(1, 1);
        queue.acquire(EVENT_ID, ApplicantTier.STANDARD);

        PriorityAdmissionQueue.AdmissionPermit otherEvent = queue.acquire(2L, ApplicantTier.PREMIUM);

        assertThat(otherEvent.overtakenCount()).isZero();
        assertThat(otherEvent.activeCommitsAfter()).isEqualTo(1);
        assertThat(queue.activeCommits(EVENT_ID)).isEqualTo(1);
        assertThat(queue.activeCommits(2L)).isEqualTo(1);

        queue.release(2L);
        queue.release(EVENT_ID);
        assertThat(queue.activeCommits(EVENT_ID)).isZero();
        assertThat(queue.activeCommits(2L)).isZero();
    }

    @FunctionalInterface
    private interface PermitConsumer {
        void accept(PriorityAdmissionQueue.AdmissionPermit permit);
    }

    private static Thread startWaiter(
            PriorityAdmissionQueue queue,
            ApplicantTier tier,
            boolean requeue,
            int previousOvertaken,
            PermitConsumer onPermit) {
        return Thread.ofVirtual().start(() -> {
            try {
                PriorityAdmissionQueue.AdmissionPermit permit = requeue
                        ? queue.requeueAndAcquire(EVENT_ID, tier, previousOvertaken)
                        : queue.acquire(EVENT_ID, tier);
                onPermit.accept(permit);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private static void awaitWaitingCount(PriorityAdmissionQueue queue, int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500);
        while (queue.waitingCount(EVENT_ID) < expected && System.nanoTime() < deadline) {
            Thread.sleep(2);
        }
        assertThat(queue.waitingCount(EVENT_ID)).isEqualTo(expected);
    }
}
