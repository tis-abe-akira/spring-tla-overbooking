package com.example.overbooking.queue;

import com.example.overbooking.domain.ReservationTier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Thread-safe admission gate with bounded-overtake priority ordering.
 * PREMIUM requests overtake waiting STANDARD requests, up to {@code maxOvertakes} times per STANDARD waiter.
 */
@Component
public class AdmissionQueue {

    private final ReentrantLock lock = new ReentrantLock();
    private final List<Waiter> waiters = new ArrayList<>();
    private final int maxConcurrentPermits;
    private final int maxOvertakes;
    private int availablePermits;

    @Autowired
    public AdmissionQueue(
            @Value("${app.admission.max-concurrent-permits:4}") int maxConcurrentPermits,
            @Value("${app.admission.max-overtakes:3}") int maxOvertakes
    ) {
        if (maxConcurrentPermits < 1) {
            throw new IllegalArgumentException("maxConcurrentPermits must be >= 1");
        }
        if (maxOvertakes < 0) {
            throw new IllegalArgumentException("maxOvertakes must be >= 0");
        }
        this.maxConcurrentPermits = maxConcurrentPermits;
        this.maxOvertakes = maxOvertakes;
        this.availablePermits = maxConcurrentPermits;
    }

    public Permit acquire(ReservationTier tier) throws InterruptedException {
        Objects.requireNonNull(tier, "tier must not be null");
        lock.lockInterruptibly();
        try {
            if (availablePermits > 0 && waiters.isEmpty()) {
                availablePermits--;
                return new Permit();
            }
            Waiter self = new Waiter(tier, lock.newCondition());
            insertWaiter(self);
            try {
                while (!(waiters.getFirst() == self && availablePermits > 0)) {
                    self.condition.await();
                }
                waiters.removeFirst();
                availablePermits--;
                return new Permit();
            } catch (InterruptedException ex) {
                boolean wasHead = !waiters.isEmpty() && waiters.getFirst() == self;
                waiters.remove(self);
                if (wasHead && availablePermits > 0 && !waiters.isEmpty()) {
                    waiters.getFirst().condition.signal();
                }
                throw ex;
            }
        } finally {
            lock.unlock();
        }
    }

    public int waitingCount() {
        lock.lock();
        try {
            return waiters.size();
        } finally {
            lock.unlock();
        }
    }

    public int availablePermits() {
        lock.lock();
        try {
            return availablePermits;
        } finally {
            lock.unlock();
        }
    }

    public int maxConcurrentPermits() {
        return maxConcurrentPermits;
    }

    private void insertWaiter(Waiter incoming) {
        if (incoming.tier == ReservationTier.STANDARD) {
            waiters.add(incoming);
            return;
        }
        int insertIdx = waiters.size();
        for (int i = waiters.size() - 1; i >= 0; i--) {
            Waiter candidate = waiters.get(i);
            if (candidate.tier == ReservationTier.PREMIUM || candidate.overtakes >= maxOvertakes) {
                break;
            }
            insertIdx = i;
        }
        for (int i = insertIdx; i < waiters.size(); i++) {
            Waiter overtaken = waiters.get(i);
            if (overtaken.tier == ReservationTier.STANDARD) {
                overtaken.overtakes++;
            }
        }
        waiters.add(insertIdx, incoming);
    }

    private void release() {
        lock.lock();
        try {
            availablePermits++;
            if (!waiters.isEmpty()) {
                waiters.getFirst().condition.signal();
            }
        } finally {
            lock.unlock();
        }
    }

    private static final class Waiter {
        private final ReservationTier tier;
        private final Condition condition;
        private int overtakes;

        private Waiter(ReservationTier tier, Condition condition) {
            this.tier = tier;
            this.condition = condition;
        }
    }

    public final class Permit implements AutoCloseable {
        private final AtomicBoolean released = new AtomicBoolean(false);

        @Override
        public void close() {
            if (released.compareAndSet(false, true)) {
                release();
            }
        }
    }
}
