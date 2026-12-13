package barbershop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;

/**
 * Property test for the rules that hold for all inputs: random chair counts,
 * customer counts and timings. Every atomic unit asserts the safe model's
 * invariants (WaitingWithinCapacity, NoSleepWhileWaiting, FirstComeFirstServed,
 * AtMostOneCutting) as it runs; the end of each run checks rules 1, 3, 4 and 5.
 */
class BarberShopPropertyTest {

    private static final int RUNS = 300;

    @Test
    void allRulesHoldForRandomVisits() throws InterruptedException {
        for (int seed = 0; seed < RUNS; seed++) {
            runOnce(seed);
        }
    }

    private static void runOnce(int seed) throws InterruptedException {
        SplittableRandom rnd = new SplittableRandom(seed);
        int chairs = rnd.nextInt(0, 4);
        int n = rnd.nextInt(1, 8);
        long haircutNanos = rnd.nextLong(0, 200_000);
        BarberShop.Hooks hooks = new BarberShop.Hooks() {
            @Override
            public void haircut(int customer) {
                LockSupport.parkNanos(haircutNanos);
            }
        };
        String ctx = "seed=" + seed + " chairs=" + chairs + " n=" + n;
        try (Harness h = new Harness(new BarberShop(chairs, hooks))) {
            for (int c = 1; c <= n; c++) {
                LockSupport.parkNanos(rnd.nextLong(0, 100_000));
                h.visit(c);
            }
            h.joinCustomers();
            BarberShop shop = h.shop;
            List<Integer> left = new ArrayList<>();
            for (int c = 1; c <= n; c++) {
                CustomerState s = shop.stateOf(c);
                // Rule 1 + rule 5: every customer either got a haircut and left, or balked.
                assertTrue(s == CustomerState.LEFT || s == CustomerState.BALKED, ctx + " customer " + c + " " + s);
                if (s == CustomerState.LEFT) {
                    left.add(c);
                }
            }
            // Rule 3: everyone who sat down was called, in the order they sat down.
            assertEquals(shop.seatedOrder(), shop.calledOrder(), ctx);
            assertEquals(left.size(), shop.seatedOrder().size(), ctx);
            // Rule 1: the first customer always finds an empty waiting room.
            assertEquals(chairs > 0, !left.isEmpty(), ctx);
            // Rule 4: with nobody left waiting, the barber falls asleep.
            Harness.eventually(ctx + " barber asleep", () -> shop.barberState() == BarberState.ASLEEP);
            assertEquals(List.of(), shop.waiting(), ctx);
        }
    }
}
