package barbershop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * Rule 2 (NoSleepWhileWaiting) under the exact interleaving of the bug model's
 * counterexample (spec/BarbershopBug.tla, `Pick` then `Arrive(2)` then `Sleep`):
 * the barber has seen nobody waiting and is about to fall asleep when a customer
 * arrives. The seam {@link BarberShop.Hooks#beforeSleep()} starts that customer
 * and waits until it is blocked on the lock (correct code) or has already sat
 * down (code where the check and the sleep are two lock holds).
 */
class LostWakeupTest {

    @Test
    void rule2_customerArrivingWhileBarberFallsAsleep_isNotLost() throws InterruptedException {
        AtomicReference<BarberShop> shopRef = new AtomicReference<>();
        AtomicReference<Thread> late = new AtomicReference<>();
        AtomicBoolean fired = new AtomicBoolean();
        BarberShop.Hooks hooks = new BarberShop.Hooks() {
            @Override
            public void beforeSleep() {
                BarberShop shop = shopRef.get();
                if (shop.stateOf(1) != CustomerState.DONE && shop.stateOf(1) != CustomerState.LEFT) {
                    return;
                }
                if (!fired.compareAndSet(false, true)) {
                    return;
                }
                Thread t = Thread.ofPlatform().daemon().name("customer-2").start(() -> {
                    try {
                        shop.visit(2);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
                late.set(t);
                long deadline = System.nanoTime() + Harness.TIMEOUT.toNanos();
                while (!shop.isWaitingForLock(t) && shop.stateOf(2) == CustomerState.OUTSIDE
                        && System.nanoTime() < deadline) {
                    Thread.onSpinWait();
                }
            }
        };
        BarberShop shop = new BarberShop(2, hooks);
        shopRef.set(shop);
        try (Harness h = new Harness(shop)) {
            h.visit(1);
            h.joinCustomers();
            Harness.eventually("the late customer started", () -> late.get() != null);
            Thread t = late.get();
            t.join(Harness.TIMEOUT);
            h.assertNoFailures();
            assertFalse(t.isAlive(), "customer 2 was never served: barber=" + shop.barberState()
                    + " waiting=" + shop.waiting());
            assertEquals(CustomerState.LEFT, shop.stateOf(2));
            assertEquals(List.of(1, 2), shop.calledOrder());
        }
    }
}
