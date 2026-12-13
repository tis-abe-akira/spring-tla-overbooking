package barbershop;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongConsumer;

/**
 * The sleeping-barber shop of {@code spec/BarberShop.tla}.
 *
 * <p>Every PlusCal label is exactly one hold of {@link #lock} (see {@code spec/LEDGER.md}):
 * {@code Check} = {@link #callNextOrSleep()}, {@code Cut} = {@link #finishHaircut()},
 * {@code Enter} = {@link #enter()}, {@code Leave} = {@link #awaitDone(long)}.
 * Each hold ends with {@code assert invariantsHold()}, which restates the model's invariants.
 */
public final class BarberShop {

    /** Result of one customer visit. */
    public sealed interface Outcome {
        /** The customer sat down with seating ticket {@code ticket} and had a haircut. */
        record Served(long ticket) implements Outcome {
        }

        /** The waiting room was full; the customer left without a haircut. */
        record TurnedAway() implements Outcome {
        }
    }

    /** Test seam: hooks called inside an atomic unit, while the lock is held. */
    interface Hooks {
        Hooks NONE = new Hooks() {
        };

        /** Inside {@code Check}, after the barber found the queue empty and before he falls asleep. */
        default void barberFoundQueueEmpty() {
        }
    }

    /** {@code NoOne} in the model. Tickets start at 1. */
    static final long NO_ONE = 0;

    private enum CState { WAITING, IN_CHAIR, DONE }

    private final int chairs;
    private final Hooks hooks;

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition barberWake = lock.newCondition();
    private final Condition haircutDone = lock.newCondition();

    // ---- model variables (guarded by lock) ----
    /** {@code queue}: tickets of waiting customers, in seating order. */
    private final ArrayDeque<Long> queue = new ArrayDeque<>();
    /** {@code barber = "asleep"}. The shop opens with the barber asleep. */
    private boolean barberAsleep = true;
    /** {@code chair}. */
    private long chair = NO_ONE;
    /** {@code cstate} for customers who sat down and have not left yet. */
    private final Map<Long, CState> states = new HashMap<>();
    /** {@code seated} history, kept as a counter: tickets 1 .. nextTicket-1 sat down in this order. */
    private long nextTicket = 1;
    /** {@code called} history, kept as a counter plus a flag: called = 1 .. calledCount, in order. */
    private long calledCount = 0;
    private boolean calledInSeatingOrder = true;

    public BarberShop(int chairs) {
        this(chairs, Hooks.NONE);
    }

    BarberShop(int chairs, Hooks hooks) {
        if (chairs < 1) {
            throw new IllegalArgumentException("chairs must be at least 1: " + chairs);
        }
        this.chairs = chairs;
        this.hooks = hooks;
    }

    // ------------------------------------------------------------------ customer

    /** A customer arrives (label {@code Enter}) and, if seated, waits until the haircut is done (label {@code Leave}). */
    public Outcome visit() throws InterruptedException {
        long ticket = enter();
        if (ticket == NO_ONE) {
            return new Outcome.TurnedAway();
        }
        awaitDone(ticket);
        return new Outcome.Served(ticket);
    }

    /** Label {@code Enter}: one lock hold. Returns the seating ticket, or {@link #NO_ONE} when turned away. */
    long enter() {
        lock.lock();
        try {
            long ticket = NO_ONE;
            if (ShopRules.hasRoom(queue.size(), chairs)) {
                ticket = nextTicket++;
                queue.addLast(ticket);
                states.put(ticket, CState.WAITING);
                if (ShopRules.mustWake(barberAsleep)) {
                    barberAsleep = false;
                    barberWake.signal();
                }
            }
            assert invariantsHold() : "Enter broke an invariant: " + this;
            return ticket;
        } finally {
            lock.unlock();
        }
    }

    /** Label {@code Leave}: one lock hold that starts once the customer's haircut is done. */
    void awaitDone(long ticket) throws InterruptedException {
        lock.lock();
        try {
            while (states.get(ticket) != CState.DONE) {
                haircutDone.await();
            }
            states.remove(ticket);
            assert invariantsHold() : "Leave broke an invariant: " + this;
        } finally {
            lock.unlock();
        }
    }

    // ------------------------------------------------------------------ barber

    /**
     * Runs the barber until the thread is interrupted. {@code haircut} is called with the customer's
     * ticket outside the lock, between labels {@code Check} and {@code Cut}; it must return (rule 5).
     */
    public void runBarber(LongConsumer haircut) throws InterruptedException {
        while (true) {
            long customer = callNextOrSleep();
            if (customer != NO_ONE) {
                try {
                    haircut.accept(customer);
                } finally {
                    finishHaircut();
                }
            }
        }
    }

    /**
     * Label {@code Check}: one lock hold that starts once the barber is awake. Either the barber falls
     * asleep (rule 4) and {@link #NO_ONE} is returned, or the first-seated customer is called into the
     * chair (rule 3) and its ticket is returned.
     */
    long callNextOrSleep() throws InterruptedException {
        lock.lock();
        try {
            while (barberAsleep) {
                barberWake.await();
            }
            long called = NO_ONE;
            if (ShopRules.shouldSleep(queue)) {
                hooks.barberFoundQueueEmpty();
                barberAsleep = true;
            } else {
                called = ShopRules.nextCustomer(queue);
                queue.remove(called);
                chair = called;
                states.put(called, CState.IN_CHAIR);
                if (called != calledCount + 1) {
                    calledInSeatingOrder = false;
                }
                calledCount++;
            }
            assert invariantsHold() : "Check broke an invariant: " + this;
            return called;
        } finally {
            lock.unlock();
        }
    }

    /** Label {@code Cut}: one lock hold. */
    void finishHaircut() {
        lock.lock();
        try {
            states.put(chair, CState.DONE);
            chair = NO_ONE;
            haircutDone.signalAll();
            assert invariantsHold() : "Cut broke an invariant: " + this;
        } finally {
            lock.unlock();
        }
    }

    // ------------------------------------------------------------------ observation (tests)

    int waitingCount() {
        lock.lock();
        try {
            return queue.size();
        } finally {
            lock.unlock();
        }
    }

    /** True when {@code thread} is blocked waiting to acquire the shop's lock. */
    boolean isQueuedOnLock(Thread thread) {
        return lock.hasQueuedThread(thread);
    }

    boolean isBarberAsleep() {
        lock.lock();
        try {
            return barberAsleep;
        } finally {
            lock.unlock();
        }
    }

    // ------------------------------------------------------------------ invariants

    /** The safe model's invariants, restated over this object's state. Call with the lock held. */
    boolean invariantsHold() {
        // QueueBounded
        if (queue.size() > chairs) {
            return false;
        }
        // NoSleepingWithWaiters
        if (barberAsleep && !queue.isEmpty()) {
            return false;
        }
        // FifoOrder: called \o queue = seated, i.e. called = 1..calledCount and queue = calledCount+1..nextTicket-1
        if (!calledInSeatingOrder) {
            return false;
        }
        long expected = calledCount + 1;
        for (long t : queue) {
            if (t != expected++) {
                return false;
            }
        }
        if (expected != nextTicket) {
            return false;
        }
        // AtMostOneInChair, WaitingMatchesQueue, ChairMatches
        int inChair = 0;
        int waiting = 0;
        for (Map.Entry<Long, CState> e : states.entrySet()) {
            switch (e.getValue()) {
                case IN_CHAIR -> {
                    inChair++;
                    if (chair != e.getKey()) {
                        return false;
                    }
                }
                case WAITING -> {
                    waiting++;
                    if (!queue.contains(e.getKey())) {
                        return false;
                    }
                }
                case DONE -> {
                }
            }
        }
        return inChair <= 1
                && (chair == NO_ONE) == (inChair == 0)
                && waiting == queue.size();
    }

    @Override
    public String toString() {
        return "BarberShop[chairs=" + chairs + ", queue=" + queue + ", barberAsleep=" + barberAsleep
                + ", chair=" + chair + ", states=" + states + ", nextTicket=" + nextTicket
                + ", calledCount=" + calledCount + ", calledInSeatingOrder=" + calledInSeatingOrder + "]";
    }
}
