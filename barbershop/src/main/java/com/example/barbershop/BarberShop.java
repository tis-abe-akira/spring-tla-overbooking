package com.example.barbershop;

import com.example.barbershop.domain.ArrivalDecision;
import com.example.barbershop.domain.ArrivalPolicy;
import com.example.barbershop.domain.BarberState;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The sleeping barber from {@code spec/BarberSafe.tla}. One lock guards all shared state; each model label
 * is one hold of it (see {@code spec/LEDGER.md}). {@link Condition#await()} releases the lock, so the code
 * before and after an {@code await} belongs to two different labels.
 */
public final class BarberShop {

    /** A seated customer. {@code done} is the model's {@code cust[c] = "done"}. */
    public static final class Ticket {
        private final String name;
        private boolean done;

        private Ticket(String name) {
            this.name = name;
        }

        public String name() {
            return name;
        }
    }

    private final int chairs;
    final ReentrantLock lock = new ReentrantLock();
    private final Condition barberWake = lock.newCondition();
    private final Condition haircutDone = lock.newCondition();
    private final Deque<Ticket> queue = new ArrayDeque<>();
    private BarberState barber = BarberState.AWAKE;
    private final List<String> seated = new ArrayList<>();
    private final List<String> served = new ArrayList<>();

    /** Test seam: runs inside the barber's {@code Check} hold, just before it sleeps. */
    Runnable beforeSleep = () -> {};

    public BarberShop(int chairs) {
        if (chairs < 1) {
            throw new IllegalArgumentException("chairs must be at least 1");
        }
        this.chairs = chairs;
    }

    /**
     * A customer's visit. Label {@code Arrive} is the first hold; waiting for the haircut changes no shared
     * state. Returns {@code true} when served, {@code false} when the waiting chairs were full.
     */
    public boolean visit(String name) throws InterruptedException {
        lock.lock();
        try {
            // Arrive
            if (ArrivalPolicy.decide(queue.size(), chairs) == ArrivalDecision.LEAVE) {
                assert invariantsHold();
                return false;
            }
            Ticket ticket = new Ticket(name);
            queue.addLast(ticket);
            seated.add(name);
            if (ArrivalPolicy.wakesBarber(barber)) {
                barber = BarberState.AWAKE;
                barberWake.signal();
            }
            assert invariantsHold();
            while (!ticket.done) {
                haircutDone.await();
            }
            return true;
        } finally {
            lock.unlock();
        }
    }

    /** The barber takes the next customer, sleeping while there is none. Labels {@code Check} and {@code Sleep}. */
    public Ticket nextCustomer() throws InterruptedException {
        lock.lock();
        try {
            // Check: this hold. Sleep: each hold that starts when await returns.
            while (queue.isEmpty()) {
                beforeSleep.run();
                barber = BarberState.SLEEPING;
                assert invariantsHold();
                do {
                    barberWake.await();
                } while (barber != BarberState.AWAKE);
            }
            Ticket ticket = queue.pollFirst();
            served.add(ticket.name);
            barber = BarberState.CUTTING;
            assert invariantsHold();
            return ticket;
        } finally {
            lock.unlock();
        }
    }

    /** The haircut is over. Label {@code Finish}. */
    public void finish(Ticket ticket) {
        lock.lock();
        try {
            ticket.done = true;
            barber = BarberState.AWAKE;
            haircutDone.signalAll();
            assert invariantsHold();
        } finally {
            lock.unlock();
        }
    }

    /** The barber's loop: serves customers until interrupted. */
    public void work() {
        try {
            while (true) {
                finish(nextCustomer());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public BarberState barberState() {
        lock.lock();
        try {
            return barber;
        } finally {
            lock.unlock();
        }
    }

    public List<String> seatedOrder() {
        lock.lock();
        try {
            return List.copyOf(seated);
        } finally {
            lock.unlock();
        }
    }

    public List<String> servedOrder() {
        lock.lock();
        try {
            return List.copyOf(served);
        } finally {
            lock.unlock();
        }
    }

    /** The safe model's invariants that this class can see, checked at the end of every hold. */
    private boolean invariantsHold() {
        boolean queueWithinChairs = queue.size() <= chairs;
        boolean noSleepingWithWaiting = barber != BarberState.SLEEPING || queue.isEmpty();
        boolean servedInSeatOrder = seated.subList(0, served.size()).equals(served);
        if (!(queueWithinChairs && noSleepingWithWaiting && servedInSeatOrder)) {
            throw new AssertionError("invariant violated: queue=" + queue.size() + " barber=" + barber
                    + " seated=" + seated + " served=" + served);
        }
        return true;
    }
}
