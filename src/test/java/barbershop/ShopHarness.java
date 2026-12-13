package barbershop;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/** Runs a barber thread for a shop and records what it does. */
final class ShopHarness implements AutoCloseable {

    static final Duration TIMEOUT = Duration.ofSeconds(5);

    final BarberShop shop;
    /** Tickets in the order the barber cut them. */
    final List<Long> haircuts = new ArrayList<>();
    /** Highest number of haircuts running at the same time. */
    final AtomicInteger maxConcurrentHaircuts = new AtomicInteger();
    /** Anything thrown on the barber thread (an invariant assertion, for example). */
    final AtomicReference<Throwable> barberError = new AtomicReference<>();

    private final AtomicInteger runningHaircuts = new AtomicInteger();
    private final Semaphore haircutPermits;
    private final Thread barber;

    /** {@code gated}: each haircut waits for a permit from {@link #releaseHaircuts(int)}. */
    ShopHarness(BarberShop shop, boolean gated) {
        this.shop = shop;
        this.haircutPermits = gated ? new Semaphore(0) : null;
        this.barber = Thread.ofPlatform().name("barber").daemon().start(() -> {
            try {
                shop.runBarber(ticket -> {
                    int running = runningHaircuts.incrementAndGet();
                    maxConcurrentHaircuts.accumulateAndGet(running, Math::max);
                    synchronized (haircuts) {
                        haircuts.add(ticket);
                    }
                    if (haircutPermits != null) {
                        haircutPermits.acquireUninterruptibly();
                    }
                    runningHaircuts.decrementAndGet();
                });
            } catch (InterruptedException e) {
                // closed
            } catch (Throwable t) {
                barberError.set(t);
            }
        });
    }

    void releaseHaircuts(int n) {
        haircutPermits.release(n);
    }

    List<Long> haircuts() {
        synchronized (haircuts) {
            return List.copyOf(haircuts);
        }
    }

    /** Starts a customer on its own thread. */
    static CompletableFuture<BarberShop.Outcome> arrive(BarberShop shop) {
        CompletableFuture<BarberShop.Outcome> outcome = new CompletableFuture<>();
        Thread.ofPlatform().daemon().start(() -> {
            try {
                outcome.complete(shop.visit());
            } catch (Throwable t) {
                outcome.completeExceptionally(t);
            }
        });
        return outcome;
    }

    static BarberShop.Outcome await(CompletableFuture<BarberShop.Outcome> outcome) throws Exception {
        return outcome.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
    }

    static void eventually(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                fail("timed out waiting until " + what);
            }
            Thread.onSpinWait();
        }
    }

    @Override
    public void close() throws InterruptedException {
        barber.interrupt();
        if (haircutPermits != null) {
            haircutPermits.release(1_000);
        }
        barber.join(TIMEOUT.toMillis());
        assertNull(barberError.get(), () -> "barber thread failed: " + barberError.get());
        assertTrue(maxConcurrentHaircuts.get() <= 1, "more than one haircut at a time");
    }
}
