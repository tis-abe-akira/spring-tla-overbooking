package com.example.overbooking.guarded.service;

import com.example.overbooking.guarded.domain.AdmissionDecisionSnapshot;
import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.domain.PriorityScheduler;
import com.example.overbooking.guarded.domain.QueuedRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class PriorityAdmissionQueue {

    public record AdmissionPermit(
            int overtakenCount,
            long waitMs,
            AdmissionDecisionSnapshot decision,
            boolean requeued,
            int activeCommitsAfter,
            int maxConcurrentCommits) {}

    private static final class WaiterNode {}

    private final int maxOvertakes;
    private final int maxConcurrentCommits;
    private final StepProbe probe;
    private final ConcurrentMap<Long, Lane> lanes = new ConcurrentHashMap<>();

    @Autowired
    public PriorityAdmissionQueue(
            @Value("${lab.guarded.max-overtakes:3}") int maxOvertakes,
            @Value("${lab.guarded.max-concurrent-commits:4}") int maxConcurrentCommits,
            ObjectProvider<StepProbe> probe) {
        this(maxOvertakes, maxConcurrentCommits, probe.getIfAvailable(() -> StepProbe.NONE));
    }

    public PriorityAdmissionQueue(int maxOvertakes, int maxConcurrentCommits) {
        this(maxOvertakes, maxConcurrentCommits, StepProbe.NONE);
    }

    private PriorityAdmissionQueue(int maxOvertakes, int maxConcurrentCommits, StepProbe probe) {
        this.maxOvertakes = maxOvertakes;
        this.maxConcurrentCommits = maxConcurrentCommits;
        this.probe = probe;
    }

    public AdmissionPermit acquire(long eventId, ApplicantTier tier) throws InterruptedException {
        return lane(eventId).enqueueAndAwait(tier, 0, false);
    }

    /**
     * Gives back the caller's commit slot and puts it at the head of the queue in one step, so no other waiter can
     * be admitted while the caller is out of the queue (the CAS-retry path of OverbookingSafe's Release step).
     */
    public AdmissionPermit releaseAndRequeue(long eventId, ApplicantTier tier, int previousOvertakenCount)
            throws InterruptedException {
        return lane(eventId).enqueueAndAwait(tier, previousOvertakenCount, true);
    }

    public void release(long eventId) {
        lane(eventId).release();
    }

    public int activeCommits(long eventId) {
        return lane(eventId).activeCommits();
    }

    public int waitingCount(long eventId) {
        return lane(eventId).waitingCount();
    }

    private Lane lane(long eventId) {
        return lanes.computeIfAbsent(eventId, ignored -> new Lane());
    }

    private final class Lane {

        private final ReentrantLock lock = new ReentrantLock();
        private final Condition turnAvailable = lock.newCondition();
        private final List<QueuedRequest<WaiterNode>> queue = new ArrayList<>();
        private int activeCommits = 0;

        void release() {
            lock.lock();
            try {
                if (activeCommits > 0) {
                    activeCommits--;
                    probe.record("lane.release", Map.of("requeue", false));
                    turnAvailable.signalAll();
                }
            } finally {
                lock.unlock();
            }
        }

        int activeCommits() {
            lock.lock();
            try {
                return activeCommits;
            } finally {
                lock.unlock();
            }
        }

        int waitingCount() {
            lock.lock();
            try {
                return queue.size();
            } finally {
                lock.unlock();
            }
        }

        AdmissionPermit enqueueAndAwait(ApplicantTier tier, int initialOvertakenCount, boolean atHead)
                throws InterruptedException {
            long startNanos = System.nanoTime();
            WaiterNode node = new WaiterNode();
            QueuedRequest<WaiterNode> entry = new QueuedRequest<>(node, tier, initialOvertakenCount);

            lock.lock();
            try {
                if (atHead) {
                    if (activeCommits > 0) {
                        activeCommits--;
                    }
                    queue.addFirst(entry);
                    probe.record("lane.release", Map.of("requeue", true));
                    turnAvailable.signalAll();
                } else {
                    queue.add(entry);
                    probe.record(
                            "lane.enqueue",
                            Map.of(
                                    "tier",
                                    tier.name(),
                                    "maxOvertakes",
                                    maxOvertakes,
                                    "maxConcurrentCommits",
                                    maxConcurrentCommits));
                }

                while (!isMyTurn(node)) {
                    try {
                        turnAvailable.await();
                    } catch (InterruptedException ex) {
                        queue.removeIf(item -> item.payload() == node);
                        turnAvailable.signalAll();
                        throw ex;
                    }
                }

                PriorityScheduler.DequeuedResult<WaiterNode> dequeued =
                        PriorityScheduler.dequeueNext(queue, maxOvertakes);
                activeCommits++;
                probe.record(
                        "lane.admit",
                        Map.of("selectedIndex", dequeued.decision().selectedIndex()));
                long waitMs = (System.nanoTime() - startNanos) / 1_000_000L;
                return new AdmissionPermit(
                        dequeued.overtakenCount(),
                        waitMs,
                        dequeued.decision(),
                        atHead,
                        activeCommits,
                        maxConcurrentCommits);
            } finally {
                lock.unlock();
            }
        }

        private boolean isMyTurn(WaiterNode node) {
            if (activeCommits >= maxConcurrentCommits) {
                return false;
            }
            int nextIndex = PriorityScheduler.nextEligibleIndex(queue, maxOvertakes);
            return queue.get(nextIndex).payload() == node;
        }
    }
}
