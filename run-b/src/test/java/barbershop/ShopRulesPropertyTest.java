package barbershop;

import static barbershop.ShopHarness.arrive;
import static barbershop.ShopHarness.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import barbershop.BarberShop.Outcome;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;

/**
 * Property tests. The binding has no translator, so each pure operator of spec/BarberShop.tla is
 * checked against its TLA+ definition on every small input; the state rules are checked over many
 * random concurrent runs (with every atomic unit asserting the invariants itself).
 */
class ShopRulesPropertyTest {

    /** {@code HasRoom(q, chairs) == Len(q) < chairs}, for Len(q) in 0..6 and chairs in 1..5. */
    @Test
    void hasRoomMatchesModelOnAllSmallInputs() {
        for (int chairs = 1; chairs <= 5; chairs++) {
            for (int waiting = 0; waiting <= 6; waiting++) {
                assertEquals(waiting < chairs, ShopRules.hasRoom(waiting, chairs),
                        "HasRoom(" + waiting + ", " + chairs + ")");
            }
        }
    }

    /** {@code MustWake(b) == b = "asleep"}. */
    @Test
    void mustWakeMatchesModelOnAllInputs() {
        assertTrue(ShopRules.mustWake(true));
        assertEquals(false, ShopRules.mustWake(false));
    }

    /** {@code ShouldSleep(q) == q = <<>>} and {@code NextCustomer(q) == Head(q)} on every sequence over 1..3 up to length 3. */
    @Test
    void shouldSleepAndNextCustomerMatchModelOnAllSmallQueues() {
        for (List<Long> q : allSequences(List.of(1L, 2L, 3L), 3)) {
            ArrayDeque<Long> deque = new ArrayDeque<>(q);
            assertEquals(q.isEmpty(), ShopRules.shouldSleep(deque), "ShouldSleep(" + q + ")");
            if (!q.isEmpty()) {
                assertEquals(q.getFirst(), ShopRules.nextCustomer(deque), "NextCustomer(" + q + ")");
            }
            assertEquals(q, List.copyOf(deque), "operators must not change their argument");
        }
    }

    /**
     * For random arrival patterns: every customer is either served or turned away (R1a, R5), haircuts
     * happen one at a time (R3b) in seating order (R3a), and tickets are handed out to seated
     * customers only (R1a). R1b and R2b are asserted inside every atomic unit.
     */
    @Test
    void randomRunsKeepEveryRule() throws Exception {
        for (int seed = 0; seed < 30; seed++) {
            Random random = new Random(seed);
            int chairs = 1 + random.nextInt(3);
            int customers = 5 + random.nextInt(30);
            BarberShop shop = new BarberShop(chairs);
            try (ShopHarness h = new ShopHarness(shop, false)) {
                List<CompletableFuture<Outcome>> all = new ArrayList<>();
                for (int i = 0; i < customers; i++) {
                    all.add(arrive(shop));
                    if (random.nextBoolean()) {
                        LockSupport.parkNanos(random.nextInt(200_000));
                    }
                }
                List<Long> served = new ArrayList<>();
                for (CompletableFuture<Outcome> c : all) {
                    if (await(c) instanceof Outcome.Served s) {
                        served.add(s.ticket());
                    }
                }
                served.sort(null);
                List<Long> expectedTickets = new ArrayList<>();
                for (long t = 1; t <= served.size(); t++) {
                    expectedTickets.add(t);
                }
                assertEquals(expectedTickets, served, "seed " + seed + ": tickets go to seated customers only");
                assertEquals(expectedTickets, h.haircuts(), "seed " + seed + ": haircuts in seating order");
            }
        }
    }

    private static List<List<Long>> allSequences(List<Long> alphabet, int maxLength) {
        List<List<Long>> result = new ArrayList<>();
        result.add(List.of());
        List<List<Long>> frontier = List.of(List.of());
        for (int len = 1; len <= maxLength; len++) {
            List<List<Long>> next = new ArrayList<>();
            for (List<Long> prefix : frontier) {
                for (Long x : alphabet) {
                    List<Long> s = new ArrayList<>(prefix);
                    s.add(x);
                    next.add(List.copyOf(s));
                }
            }
            result.addAll(next);
            frontier = next;
        }
        return result;
    }
}
