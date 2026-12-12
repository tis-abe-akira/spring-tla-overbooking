package com.example.overbooking.queue;

import com.example.overbooking.domain.ReservationTier;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class AdmissionQueueTest {

    @Test
    void premiumOvertakesWaitingStandard() throws Exception {
        AdmissionQueue queue = new AdmissionQueue(1, 3);
        List<String> order = new CopyOnWriteArrayList<>();

        try (AdmissionQueue.Permit blocker = queue.acquire(ReservationTier.STANDARD);
             ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {

            executor.submit(() -> acquireAndRecord(queue, ReservationTier.STANDARD, "S1", order));
            awaitWaitingCount(queue, 1);

            executor.submit(() -> acquireAndRecord(queue, ReservationTier.STANDARD, "S2", order));
            awaitWaitingCount(queue, 2);

            executor.submit(() -> acquireAndRecord(queue, ReservationTier.PREMIUM, "P1", order));
            awaitWaitingCount(queue, 3);

            blocker.close();
            executor.shutdown();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(order).containsExactly("P1", "S1", "S2");
    }

    @Test
    void respectsMaxOvertakeLimitOfThree() throws Exception {
        AdmissionQueue queue = new AdmissionQueue(1, 3);
        List<String> order = new CopyOnWriteArrayList<>();

        try (AdmissionQueue.Permit blocker = queue.acquire(ReservationTier.STANDARD);
             ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {

            executor.submit(() -> acquireAndRecord(queue, ReservationTier.STANDARD, "S1", order));
            awaitWaitingCount(queue, 1);

            for (int i = 1; i <= 4; i++) {
                String label = "P" + i;
                executor.submit(() -> acquireAndRecord(queue, ReservationTier.PREMIUM, label, order));
                awaitWaitingCount(queue, 1 + i);
            }

            blocker.close();
            executor.shutdown();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(order).containsExactly("P1", "P2", "P3", "S1", "P4");
    }

    @Test
    void doesNotOvertakeCappedStandardWhileStillOvertakingLaterUncappedStandard() throws Exception {
        AdmissionQueue queue = new AdmissionQueue(1, 3);
        List<String> order = new CopyOnWriteArrayList<>();

        try (AdmissionQueue.Permit blocker = queue.acquire(ReservationTier.STANDARD);
             ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {

            executor.submit(() -> acquireAndRecord(queue, ReservationTier.STANDARD, "S1", order));
            awaitWaitingCount(queue, 1);

            for (int i = 1; i <= 3; i++) {
                String label = "P" + i;
                executor.submit(() -> acquireAndRecord(queue, ReservationTier.PREMIUM, label, order));
                awaitWaitingCount(queue, 1 + i);
            }

            // S1 now has 3 overtakes; S2 joins behind S1 with 0 overtakes.
            executor.submit(() -> acquireAndRecord(queue, ReservationTier.STANDARD, "S2", order));
            awaitWaitingCount(queue, 5);

            // P4 may overtake S2 (0 -> 1) but must stop behind S1 (already at 3 overtakes).
            executor.submit(() -> acquireAndRecord(queue, ReservationTier.PREMIUM, "P4", order));
            awaitWaitingCount(queue, 6);

            blocker.close();
            executor.shutdown();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(order).containsExactly("P1", "P2", "P3", "S1", "P4", "S2");
    }

    @Test
    void preservesFifoOrderWithinSameTier() throws Exception {
        AdmissionQueue queue = new AdmissionQueue(1, 3);
        List<String> order = new CopyOnWriteArrayList<>();

        try (AdmissionQueue.Permit blocker = queue.acquire(ReservationTier.STANDARD);
             ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {

            executor.submit(() -> acquireAndRecord(queue, ReservationTier.PREMIUM, "P1", order));
            awaitWaitingCount(queue, 1);
            executor.submit(() -> acquireAndRecord(queue, ReservationTier.PREMIUM, "P2", order));
            awaitWaitingCount(queue, 2);
            executor.submit(() -> acquireAndRecord(queue, ReservationTier.STANDARD, "S1", order));
            awaitWaitingCount(queue, 3);
            executor.submit(() -> acquireAndRecord(queue, ReservationTier.STANDARD, "S2", order));
            awaitWaitingCount(queue, 4);

            blocker.close();
            executor.shutdown();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(order).containsExactly("P1", "P2", "S1", "S2");
    }

    @Test
    void removesWaiterCleanlyWhenInterrupted() throws Exception {
        AdmissionQueue queue = new AdmissionQueue(1, 3);
        CountDownLatch interruptedObserved = new CountDownLatch(1);
        List<String> order = new CopyOnWriteArrayList<>();

        try (AdmissionQueue.Permit blocker = queue.acquire(ReservationTier.STANDARD);
             ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {

            var cancelledFuture = executor.submit(() -> {
                try (AdmissionQueue.Permit ignored = queue.acquire(ReservationTier.STANDARD)) {
                    order.add("S1");
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    interruptedObserved.countDown();
                }
            });
            awaitWaitingCount(queue, 1);

            cancelledFuture.cancel(true);
            assertThat(interruptedObserved.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(queue.waitingCount()).isZero();

            executor.submit(() -> acquireAndRecord(queue, ReservationTier.STANDARD, "S2", order));
            awaitWaitingCount(queue, 1);

            blocker.close();
            executor.shutdown();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(order).containsExactly("S2");
        assertThat(queue.availablePermits()).isEqualTo(1);
    }

    @Test
    void enforcesMaxConcurrentPermitsUnderVirtualThreadBurst() throws Exception {
        int maxPermits = 4;
        AdmissionQueue queue = new AdmissionQueue(maxPermits, 3);
        AtomicInteger active = new AtomicInteger(0);
        AtomicInteger maxObserved = new AtomicInteger(0);
        AtomicInteger completed = new AtomicInteger(0);

        int totalTasks = 200;
        CountDownLatch startGate = new CountDownLatch(1);

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < totalTasks; i++) {
                ReservationTier tier = (i % 20 == 0) ? ReservationTier.PREMIUM : ReservationTier.STANDARD;
                executor.submit(() -> {
                    startGate.await();
                    try (AdmissionQueue.Permit ignored = queue.acquire(tier)) {
                        int current = active.incrementAndGet();
                        maxObserved.accumulateAndGet(current, Math::max);
                        Thread.sleep(Duration.ofMillis(1));
                        active.decrementAndGet();
                        completed.incrementAndGet();
                    }
                    return null;
                });
            }
            startGate.countDown();
            executor.shutdown();
            assertThat(executor.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(completed.get()).isEqualTo(totalTasks);
        assertThat(maxObserved.get()).isLessThanOrEqualTo(maxPermits);
        assertThat(queue.availablePermits()).isEqualTo(maxPermits);
        assertThat(queue.waitingCount()).isZero();
    }

    private static void acquireAndRecord(AdmissionQueue queue, ReservationTier tier, String label, List<String> order) {
        try (AdmissionQueue.Permit ignored = queue.acquire(tier)) {
            order.add(label);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    private static void awaitWaitingCount(AdmissionQueue queue, int expectedCount) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (queue.waitingCount() < expectedCount) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting for queue waitingCount >= " + expectedCount);
            }
            Thread.sleep(2);
        }
    }
}
