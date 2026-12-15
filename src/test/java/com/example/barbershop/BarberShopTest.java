package com.example.barbershop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.barbershop.domain.BarberState;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

class BarberShopTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();

    @AfterEach
    void stop() {
        pool.shutdownNow();
    }

    /** The memo's example with Chairs = 2, driven step by step. Rules 1, 2, 3. */
    @Test
    void memoExample_wakesBarber_fillsChairs_turnsAwayTheThird_servesFirstSeatedFirst() throws Exception {
        BarberShop shop = new BarberShop(2);
        Future<BarberShop.Ticket> first = pool.submit(shop::nextCustomer);
        waitUntil(() -> shop.barberState() == BarberState.SLEEPING);

        Future<Boolean> a = pool.submit(() -> shop.visit("A"));
        assertEquals("A", first.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).name());
        assertEquals(BarberState.CUTTING, shop.barberState());

        Future<Boolean> b = pool.submit(() -> shop.visit("B"));
        waitUntil(() -> shop.seatedOrder().contains("B"));
        Future<Boolean> c = pool.submit(() -> shop.visit("C"));
        waitUntil(() -> shop.seatedOrder().contains("C"));
        assertFalse(shop.visit("D"), "D finds both waiting chairs taken and leaves");

        shop.finish(first.get());
        assertTrue(a.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
        BarberShop.Ticket next = shop.nextCustomer();
        assertEquals("B", next.name());
        shop.finish(next);
        shop.finish(shop.nextCustomer());
        assertTrue(b.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
        assertTrue(c.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
        assertEquals(List.of("A", "B", "C"), shop.servedOrder());
    }

    /**
     * Rule 2, the interleaving TLC uses to break the bug model: the barber has found the queue empty and a
     * customer arrives before the barber sleeps. The barber must still be woken.
     */
    @Test
    void rule2_customerArrivingBetweenCheckAndSleep_stillWakesTheBarber() throws Exception {
        BarberShop shop = new BarberShop(2);
        List<Future<Boolean>> customer = new ArrayList<>();
        shop.beforeSleep = () -> {
            shop.beforeSleep = () -> {};
            customer.add(pool.submit(() -> shop.visit("X")));
            waitUntilQuietly(() -> shop.lock.hasQueuedThreads() || !shop.seatedOrder().isEmpty());
        };
        Future<BarberShop.Ticket> barber = pool.submit(shop::nextCustomer);
        assertEquals("X", barber.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).name());
        shop.finish(barber.get());
        assertTrue(customer.getFirst().get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
    }

    /** Rules 1, 3 and 5 under real concurrency: every customer is served or leaves, in seat order. */
    @RepeatedTest(200)
    void rule5_everySeatedCustomerFinishes() throws Exception {
        BarberShop shop = new BarberShop(2);
        pool.submit(shop::work);
        List<Future<Boolean>> visits = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            String name = "c" + i;
            visits.add(pool.submit(() -> shop.visit(name)));
        }
        int servedCount = 0;
        for (Future<Boolean> visit : visits) {
            if (visit.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                servedCount++;
            }
        }
        assertEquals(shop.seatedOrder(), shop.servedOrder());
        assertEquals(servedCount, shop.servedOrder().size());
    }

    private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("condition not reached within " + TIMEOUT);
            }
            Thread.sleep(1);
        }
    }

    private static void waitUntilQuietly(BooleanSupplier condition) {
        try {
            waitUntil(condition);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
