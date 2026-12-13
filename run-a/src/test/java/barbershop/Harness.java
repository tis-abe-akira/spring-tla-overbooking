package barbershop;

import static org.junit.jupiter.api.Assertions.fail;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

/** Runs a barber thread and customer threads, and collects their failures. */
final class Harness implements AutoCloseable {

    static final Duration TIMEOUT = Duration.ofSeconds(5);

    final BarberShop shop;
    private final Thread barber;
    private final List<Thread> customers = new ArrayList<>();
    final List<Throwable> failures = new CopyOnWriteArrayList<>();

    Harness(BarberShop shop) {
        this.shop = shop;
        this.barber = Thread.ofPlatform().daemon().name("barber").unstarted(new Barber(shop));
        barber.setUncaughtExceptionHandler((t, e) -> failures.add(e));
        barber.start();
    }

    /** Starts a customer thread that makes one whole visit. */
    Thread visit(int customer) {
        Thread t = Thread.ofPlatform().daemon().name("customer-" + customer).unstarted(() -> {
            try {
                shop.visit(customer);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        t.setUncaughtExceptionHandler((th, e) -> failures.add(e));
        customers.add(t);
        t.start();
        return t;
    }

    void joinCustomers() throws InterruptedException {
        for (Thread t : customers) {
            t.join(TIMEOUT);
            if (t.isAlive()) {
                fail(t.getName() + " never left; waiting=" + shop.waiting() + " barber="
                        + shop.barberState() + " failures=" + failures);
            }
        }
    }

    void assertNoFailures() {
        if (!failures.isEmpty()) {
            AssertionError e = new AssertionError("a thread failed: " + failures.getFirst(), failures.getFirst());
            failures.stream().skip(1).forEach(e::addSuppressed);
            throw e;
        }
    }

    static void eventually(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                fail("timed out waiting for: " + what);
            }
            Thread.sleep(1);
        }
    }

    @Override
    public void close() {
        try {
            barber.interrupt();
            barber.join(TIMEOUT);
            for (Thread t : customers) {
                t.interrupt();
                t.join(TIMEOUT);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while stopping the shop", e);
        }
        assertNoFailures();
    }
}
