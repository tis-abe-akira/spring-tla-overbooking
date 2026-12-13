package barbershop;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The shop of {@code spec/Barbershop.tla}. Every PlusCal label is one hold of
 * {@link #lock}; a {@link Condition#await()} releases the lock and so ends a
 * hold:
 *
 * <ul>
 *   <li>{@code Arrive} — {@link #arrive(int)}, the whole body.</li>
 *   <li>{@code Leave} — {@link #awaitHaircut(int)}, the hold in which the customer
 *       finds itself {@code DONE}.</li>
 *   <li>{@code Pick} — {@link #pickNext()}, the hold that starts when the barber is
 *       awake (after {@code lock()} or {@code barberWake.await()}) and ends at
 *       return or at the next {@code barberWake.await()}.</li>
 *   <li>{@code Finish} — {@link #finishHaircut()}, the whole body.</li>
 * </ul>
 *
 * The haircut itself ({@link Hooks#haircut(int)}) runs outside the lock, between
 * {@code Pick} and {@code Finish}. Each unit ends by asserting the safe model's
 * invariants while it still holds the lock.
 */
public final class BarberShop {

    /** Model constant {@code NoOne}. */
    public static final int NO_ONE = 0;

    /** Test seams. Production uses {@link #NONE}. */
    public interface Hooks {
        /**
         * Called inside the {@code Pick} hold, with the lock held, after the barber
         * has seen nobody waiting and before he falls asleep: the place where the
         * lost wake-up of {@code spec/BarbershopBug.tla} would open.
         */
        default void beforeSleep() {
        }

        /** The haircut itself; runs in the barber thread without the lock. */
        default void haircut(int customer) throws InterruptedException {
        }
    }

    public static final Hooks NONE = new Hooks() {
    };

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition barberWake = lock.newCondition();
    private final Condition haircutDone = lock.newCondition();

    private final int chairs;
    private final Hooks hooks;

    // Model variables.
    private final ArrayDeque<Integer> queue = new ArrayDeque<>();
    private BarberState barber = BarberState.ASLEEP;
    private int chair = NO_ONE;
    private final Map<Integer, CustomerState> cust = new HashMap<>();
    // Ghost variables, kept so each unit can assert FirstComeFirstServed.
    private final List<Integer> seated = new ArrayList<>();
    private final List<Integer> called = new ArrayList<>();

    public BarberShop(int chairs) {
        this(chairs, NONE);
    }

    public BarberShop(int chairs, Hooks hooks) {
        if (chairs < 0) {
            throw new IllegalArgumentException("chairs must be >= 0: " + chairs);
        }
        this.chairs = chairs;
        this.hooks = hooks;
    }

    public int chairs() {
        return chairs;
    }

    Hooks hooks() {
        return hooks;
    }

    // ---------------------------------------------------------------- customer

    /**
     * Label {@code Arrive}. Sits down when there is room (waking a sleeping barber),
     * otherwise leaves without a haircut.
     *
     * @return {@code true} if the customer sat down, {@code false} if it balked
     */
    public boolean arrive(int customer) {
        if (customer <= NO_ONE) {
            throw new IllegalArgumentException("customer ids are positive: " + customer);
        }
        lock.lock();
        try {
            if (stateOfLocked(customer) != CustomerState.OUTSIDE) {
                throw new IllegalStateException("customer " + customer + " already came");
            }
            boolean sat;
            if (BarberRules.hasRoom(queue.size(), chairs)) {
                queue.addLast(customer);
                seated.add(customer);
                cust.put(customer, CustomerState.WAITING);
                if (BarberRules.mustWake(barber)) {
                    barber = BarberState.AWAKE;
                    barberWake.signal();
                }
                sat = true;
            } else {
                cust.put(customer, CustomerState.BALKED);
                sat = false;
            }
            assert invariantsHold() : describeLocked();
            return sat;
        } finally {
            lock.unlock();
        }
    }

    /** Label {@code Leave}: waits until the haircut is done, then leaves. */
    public void awaitHaircut(int customer) throws InterruptedException {
        lock.lock();
        try {
            if (stateOfLocked(customer) == CustomerState.OUTSIDE
                    || stateOfLocked(customer) == CustomerState.BALKED
                    || stateOfLocked(customer) == CustomerState.LEFT) {
                throw new IllegalStateException("customer " + customer + " is not seated");
            }
            while (stateOfLocked(customer) != CustomerState.DONE) {
                haircutDone.await();
            }
            cust.put(customer, CustomerState.LEFT);
            assert invariantsHold() : describeLocked();
        } finally {
            lock.unlock();
        }
    }

    /**
     * A whole visit: {@code Arrive}, then {@code Leave} when seated.
     *
     * @return {@code true} if the customer got a haircut, {@code false} if it balked
     */
    public boolean visit(int customer) throws InterruptedException {
        if (!arrive(customer)) {
            return false;
        }
        awaitHaircut(customer);
        return true;
    }

    // ------------------------------------------------------------------ barber

    /**
     * Label {@code Pick}, repeated until a customer is called: while asleep, waits;
     * once awake, either falls asleep (nobody waiting) or calls the customer who sat
     * down first into the chair.
     *
     * @return the customer now in the chair
     */
    public int pickNext() throws InterruptedException {
        lock.lock();
        try {
            while (true) {
                while (barber == BarberState.ASLEEP) {
                    barberWake.await();
                }
                // ---- Pick: one hold, from here to return or to the next await ----
                if (BarberRules.shouldSleep(queue)) {
                    hooks.beforeSleep();
                    barber = BarberState.ASLEEP;
                    assert invariantsHold() : describeLocked();
                    continue;
                }
                int next = BarberRules.nextCustomer(queue);
                queue.removeFirst();
                chair = next;
                called.add(next);
                cust.put(next, CustomerState.CUTTING);
                assert invariantsHold() : describeLocked();
                return next;
            }
        } finally {
            lock.unlock();
        }
    }

    /** Label {@code Finish}: the customer in the chair is done. */
    public void finishHaircut() {
        lock.lock();
        try {
            if (chair == NO_ONE) {
                throw new IllegalStateException("nobody is in the chair");
            }
            cust.put(chair, CustomerState.DONE);
            chair = NO_ONE;
            haircutDone.signalAll();
            assert invariantsHold() : describeLocked();
        } finally {
            lock.unlock();
        }
    }

    // ------------------------------------------------------------- invariants

    /** The safe model's invariants, evaluated on the current state; lock held. */
    private boolean invariantsHold() {
        long cutting = cust.values().stream().filter(s -> s == CustomerState.CUTTING).count();
        boolean waitingWithinCapacity = queue.size() <= chairs;
        boolean noSleepWhileWaiting = barber != BarberState.ASLEEP || queue.isEmpty();
        boolean firstComeFirstServed = BarberRules.isPrefix(called, seated);
        boolean atMostOneCutting = cutting <= 1;
        return waitingWithinCapacity && noSleepWhileWaiting && firstComeFirstServed && atMostOneCutting;
    }

    private String describeLocked() {
        return "invariant broken: queue=" + queue + " barber=" + barber + " chair=" + chair
                + " cust=" + cust + " seated=" + seated + " called=" + called + " chairs=" + chairs;
    }

    private CustomerState stateOfLocked(int customer) {
        return cust.getOrDefault(customer, CustomerState.OUTSIDE);
    }

    // ---------------------------------------------------------------- queries

    public CustomerState stateOf(int customer) {
        lock.lock();
        try {
            return stateOfLocked(customer);
        } finally {
            lock.unlock();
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

    public List<Integer> waiting() {
        lock.lock();
        try {
            return List.copyOf(queue);
        } finally {
            lock.unlock();
        }
    }

    public int inChair() {
        lock.lock();
        try {
            return chair;
        } finally {
            lock.unlock();
        }
    }

    /** Customers in the order they sat down. */
    public List<Integer> seatedOrder() {
        lock.lock();
        try {
            return List.copyOf(seated);
        } finally {
            lock.unlock();
        }
    }

    /** Customers in the order the barber called them. */
    public List<Integer> calledOrder() {
        lock.lock();
        try {
            return List.copyOf(called);
        } finally {
            lock.unlock();
        }
    }

    /** For the lost-wake-up test seam: is {@code thread} blocked waiting for the lock? */
    boolean isWaitingForLock(Thread thread) {
        return lock.hasQueuedThread(thread);
    }
}
