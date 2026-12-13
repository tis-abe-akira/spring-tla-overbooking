package barbershop;

import static barbershop.ShopHarness.arrive;
import static barbershop.ShopHarness.await;
import static barbershop.ShopHarness.eventually;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import barbershop.BarberShop.Outcome;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/** One test per rule in the ledger (spec/LEDGER.md), named for the rule. */
class BarberShopRulesTest {

    // ---- R1a 来店 ----

    @Test
    void rule1a_customerSitsWhenWaitingRoomHasRoom() throws Exception {
        BarberShop shop = new BarberShop(2);
        try (ShopHarness h = new ShopHarness(shop, true)) {
            CompletableFuture<Outcome> a = arrive(shop);
            eventually("A is in the chair", () -> h.haircuts().size() == 1);
            CompletableFuture<Outcome> b = arrive(shop);
            eventually("B sits down", () -> shop.waitingCount() == 1);
            h.releaseHaircuts(2);
            assertEquals(new Outcome.Served(1), await(a));
            assertEquals(new Outcome.Served(2), await(b));
        }
    }

    @Test
    void rule1a_customerLeavesWhenWaitingRoomIsFull() throws Exception {
        BarberShop shop = new BarberShop(2);
        try (ShopHarness h = new ShopHarness(shop, true)) {
            arrive(shop);
            eventually("A is in the chair", () -> h.haircuts().size() == 1);
            arrive(shop);
            arrive(shop);
            eventually("B and C sit down", () -> shop.waitingCount() == 2);
            assertInstanceOf(Outcome.TurnedAway.class, shop.visit());
            assertEquals(2, shop.waitingCount());
            h.releaseHaircuts(3);
        }
    }

    // ---- R1b 待合の定員 ----

    @Test
    void rule1b_waitingCustomersNeverExceedChairs() throws Exception {
        int chairs = 3;
        BarberShop shop = new BarberShop(chairs);
        try (ShopHarness h = new ShopHarness(shop, true)) {
            CompletableFuture<Outcome> first = arrive(shop);
            eventually("first customer is in the chair", () -> h.haircuts().size() == 1);
            List<CompletableFuture<Outcome>> crowd = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                crowd.add(arrive(shop));
            }
            eventually("the crowd has either sat down or left",
                    () -> crowd.stream().filter(CompletableFuture::isDone).count() == crowd.size() - chairs);
            assertEquals(chairs, shop.waitingCount());
            h.releaseHaircuts(1 + chairs);
            await(first);
            long served = 0;
            for (CompletableFuture<Outcome> c : crowd) {
                if (await(c) instanceof Outcome.Served) {
                    served++;
                }
            }
            assertEquals(chairs, served);
        }
    }

    // ---- R2 起こす / 起こし忘れの禁止 ----

    @Test
    void rule2a_seatedCustomerWakesSleepingBarber() throws Exception {
        BarberShop shop = new BarberShop(2);
        try (ShopHarness h = new ShopHarness(shop, false)) {
            assertTrue(shop.isBarberAsleep(), "the shop opens with the barber asleep");
            assertEquals(new Outcome.Served(1), await(arrive(shop)));
        }
    }

    /**
     * R2b, the bug model's counterexample (spec/BarberShopBug.tla): the barber finds the queue empty,
     * a customer sits down before the barber falls asleep, and nobody wakes him. The seam starts the
     * customer inside the barber's {@code Check} hold and waits until the customer is blocked on the
     * lock (or, in broken code, has already sat down).
     */
    @Test
    void rule2b_noForgottenWakeUpWhenCustomerArrivesAsBarberDecidesToSleep() throws Exception {
        AtomicHolder<BarberShop> shopRef = new AtomicHolder<>();
        AtomicHolder<CompletableFuture<Outcome>> racer = new AtomicHolder<>();
        BarberShop shop = new BarberShop(2, new BarberShop.Hooks() {
            @Override
            public void barberFoundQueueEmpty() {
                if (racer.value != null) {
                    return;
                }
                BarberShop s = shopRef.value;
                CompletableFuture<Outcome> outcome = new CompletableFuture<>();
                racer.value = outcome;
                Thread t = Thread.ofPlatform().daemon().start(() -> {
                    try {
                        outcome.complete(s.visit());
                    } catch (Throwable e) {
                        outcome.completeExceptionally(e);
                    }
                });
                eventually("the racing customer is blocked on the lock or has sat down",
                        () -> s.isQueuedOnLock(t) || s.waitingCount() > 0 || !t.isAlive());
            }
        });
        shopRef.value = shop;
        try (ShopHarness h = new ShopHarness(shop, false)) {
            assertEquals(new Outcome.Served(1), await(arrive(shop)));
            eventually("the race was driven", () -> racer.value != null);
            assertEquals(new Outcome.Served(2), await(racer.value));
            assertNull(h.barberError.get());
        }
    }

    // ---- R3 先着順 / 散髪は 1 人ずつ ----

    @Test
    void rule3a_firstSeatedCustomerIsCalledFirst() throws Exception {
        BarberShop shop = new BarberShop(2);
        try (ShopHarness h = new ShopHarness(shop, true)) {
            CompletableFuture<Outcome> a = arrive(shop);
            eventually("A is in the chair", () -> h.haircuts().size() == 1);
            CompletableFuture<Outcome> b = arrive(shop);
            eventually("B sits down", () -> shop.waitingCount() == 1);
            CompletableFuture<Outcome> c = arrive(shop);
            eventually("C sits down", () -> shop.waitingCount() == 2);
            h.releaseHaircuts(1);
            eventually("the barber calls the next customer", () -> h.haircuts().size() == 2);
            assertEquals(List.of(1L, 2L), h.haircuts(), "B sat before C, so B is called first");
            h.releaseHaircuts(2);
            assertEquals(new Outcome.Served(1), await(a));
            assertEquals(new Outcome.Served(2), await(b));
            assertEquals(new Outcome.Served(3), await(c));
            assertEquals(List.of(1L, 2L, 3L), h.haircuts());
        }
    }

    @Test
    void rule3b_atMostOneCustomerInTheChair() throws Exception {
        BarberShop shop = new BarberShop(4);
        try (ShopHarness h = new ShopHarness(shop, false)) {
            List<CompletableFuture<Outcome>> all = new ArrayList<>();
            for (int i = 0; i < 100; i++) {
                all.add(arrive(shop));
            }
            for (CompletableFuture<Outcome> c : all) {
                await(c);
            }
            assertEquals(1, h.maxConcurrentHaircuts.get());
        }
    }

    // ---- R4 寝る ----

    @Test
    void rule4_barberSleepsWhenNobodyWaits() throws Exception {
        BarberShop shop = new BarberShop(2);
        try (ShopHarness h = new ShopHarness(shop, false)) {
            await(arrive(shop));
            eventually("the barber falls asleep again", shop::isBarberAsleep);
            assertEquals(0, shop.waitingCount());
        }
    }

    // ---- R5 必ず終わる ----

    @Test
    void rule5_everySeatedCustomerIsEventuallyServed() throws Exception {
        BarberShop shop = new BarberShop(2);
        try (ShopHarness h = new ShopHarness(shop, false)) {
            List<CompletableFuture<Outcome>> all = new ArrayList<>();
            for (int i = 0; i < 200; i++) {
                all.add(arrive(shop));
            }
            List<Long> served = new ArrayList<>();
            for (CompletableFuture<Outcome> c : all) {
                if (await(c) instanceof Outcome.Served s) {
                    served.add(s.ticket());
                }
            }
            served.sort(null);
            assertEquals(served, h.haircuts(), "every seated customer had exactly one haircut");
            assertFalse(served.isEmpty());
        }
    }

    // ---- R6 Chairs は 1 以上（入力の境界） ----

    @Test
    void rule6_chairsMustBeAtLeastOne() {
        assertThrows(IllegalArgumentException.class, () -> new BarberShop(0));
        assertThrows(IllegalArgumentException.class, () -> new BarberShop(-1));
    }

    // ---- memo example (Chairs = 2) ----

    @Test
    void memoExample() throws Exception {
        BarberShop shop = new BarberShop(2);
        try (ShopHarness h = new ShopHarness(shop, true)) {
            CompletableFuture<Outcome> a = arrive(shop);
            eventually("A wakes the barber and is in the chair", () -> h.haircuts().equals(List.of(1L)));
            CompletableFuture<Outcome> b = arrive(shop);
            eventually("B sits down", () -> shop.waitingCount() == 1);
            CompletableFuture<Outcome> c = arrive(shop);
            eventually("C sits down", () -> shop.waitingCount() == 2);
            assertEquals(new Outcome.TurnedAway(), shop.visit(), "D finds the waiting room full");
            h.releaseHaircuts(1);
            eventually("A is done and the barber calls the next", () -> h.haircuts().size() == 2);
            assertEquals(2L, h.haircuts().get(1), "B sat before C");
            h.releaseHaircuts(2);
            assertEquals(new Outcome.Served(1), await(a));
            assertEquals(new Outcome.Served(2), await(b));
            assertEquals(new Outcome.Served(3), await(c));
        }
    }

    private static final class AtomicHolder<T> {
        volatile T value;
    }
}
