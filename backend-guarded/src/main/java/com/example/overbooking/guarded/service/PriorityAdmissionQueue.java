package com.example.overbooking.guarded.service;

import com.example.overbooking.guarded.domain.AdmissionDecisionSnapshot;
import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.domain.PriorityScheduler;
import com.example.overbooking.guarded.domain.QueuedRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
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
    private final ConcurrentMap<Long, Lane> lanes = new ConcurrentHashMap<>();

    public PriorityAdmissionQueue(
            @Value("${lab.guarded.max-overtakes:3}") int maxOvertakes,
            @Value("${lab.guarded.max-concurrent-commits:4}") int maxConcurrentCommits) {
        this.maxOvertakes = maxOvertakes;
        this.maxConcurrentCommits = maxConcurrentCommits;
    }

    public AdmissionPermit acquire(long eventId, ApplicantTier tier) throws InterruptedException {
        return lane(eventId).enqueueAndAwait(tier, 0, false);
    }

    public AdmissionPermit requeueAndAcquire(long eventId, ApplicantTier tier, int previousOvertakenCount)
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
                    queue.addFirst(entry);
                } else {
                    queue.add(entry);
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
