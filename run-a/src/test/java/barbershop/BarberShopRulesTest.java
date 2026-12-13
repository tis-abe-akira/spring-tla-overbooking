package barbershop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** One test per rule in the ledger (REPORT.md), named for the rule. */
class BarberShopRulesTest {

    // ---- Rule 1: 来店 / WaitingWithinCapacity -------------------------------

    @Test
    void rule1_customerSitsWhenThereIsRoom_andLeavesWithoutHaircutWhenFull() {
        BarberShop shop = new BarberShop(2);
        assertTrue(shop.arrive(1));
        assertTrue(shop.arrive(2));
        assertFalse(shop.arrive(3));
        assertEquals(List.of(1, 2), shop.waiting());
        assertEquals(CustomerState.BALKED, shop.stateOf(3));
    }

    @Test
    void rule1_noWaitingChairsMeansEveryoneLeaves() {
        BarberShop shop = new BarberShop(0);
        assertFalse(shop.arrive(1));
        assertEquals(List.of(), shop.waiting());
        assertEquals(BarberState.ASLEEP, shop.barberState());
    }

    // ---- Rule 2: 起こす / NoSleepWhileWaiting -------------------------------

    @Test
    void rule2_seatedCustomerWakesSleepingBarber() {
        BarberShop shop = new BarberShop(2);
        assertEquals(BarberState.ASLEEP, shop.barberState());
        shop.arrive(1);
        assertEquals(BarberState.AWAKE, shop.barberState());
    }

    @Test
    void rule2_wokenBarberServesTheCustomer() throws InterruptedException {
        try (Harness h = new Harness(new BarberShop(2))) {
            h.visit(1);
            h.joinCustomers();
            assertEquals(CustomerState.LEFT, h.shop.stateOf(1));
        }
    }

    // ---- Rule 3: 散髪 / FirstComeFirstServed, AtMostOneCutting --------------

    @Test
    void rule3_barberCallsTheCustomerWhoSatFirst() throws InterruptedException {
        BarberShop shop = new BarberShop(3);
        shop.arrive(2);
        shop.arrive(3);
        shop.arrive(1);
        assertEquals(2, shop.pickNext());
        shop.finishHaircut();
        assertEquals(3, shop.pickNext());
        shop.finishHaircut();
        assertEquals(1, shop.pickNext());
        assertEquals(List.of(2, 3, 1), shop.calledOrder());
    }

    @Test
    void rule3_atMostOneCustomerIsHavingAHaircut() throws InterruptedException {
        BarberShop shop = new BarberShop(2);
        shop.arrive(1);
        shop.arrive(2);
        shop.pickNext();
        assertEquals(1, cutting(shop, 2));
        shop.finishHaircut();
        assertEquals(CustomerState.DONE, shop.stateOf(1));
        shop.pickNext();
        assertEquals(1, cutting(shop, 2));
        assertEquals(2, shop.inChair());
    }

    private static long cutting(BarberShop shop, int customers) {
        return IntStream.rangeClosed(1, customers)
                .filter(c -> shop.stateOf(c) == CustomerState.CUTTING)
                .count();
    }

    // ---- Rule 4: 寝る / IdleBarberSleeps -----------------------------------

    @Test
    void rule4_barberSleepsWhenNobodyWaits() throws InterruptedException {
        try (Harness h = new Harness(new BarberShop(2))) {
            h.visit(1);
            h.joinCustomers();
            Harness.eventually("barber asleep", () -> h.shop.barberState() == BarberState.ASLEEP);
            assertEquals(List.of(), h.shop.waiting());
        }
    }

    // ---- Rule 5: 必ず終わる / SeatedEventuallyLeave -------------------------

    @Test
    void rule5_everySeatedCustomerEventuallyLeaves() throws InterruptedException {
        try (Harness h = new Harness(new BarberShop(2))) {
            for (int c = 1; c <= 8; c++) {
                h.visit(c);
            }
            h.joinCustomers();
            for (int c : h.shop.seatedOrder()) {
                assertEquals(CustomerState.LEFT, h.shop.stateOf(c), "customer " + c);
            }
            assertFalse(h.shop.seatedOrder().isEmpty());
        }
    }

    // ---- The memo's example, Chairs = 2 -------------------------------------

    @Test
    void memoExample_chairs2() throws InterruptedException {
        int a = 1, b = 2, c = 3, d = 4;
        Map<Integer, CountDownLatch> finishCut = new ConcurrentHashMap<>();
        for (int x : List.of(a, b, c, d)) {
            finishCut.put(x, new CountDownLatch(1));
        }
        BarberShop.Hooks hooks = new BarberShop.Hooks() {
            @Override
            public void haircut(int customer) throws InterruptedException {
                finishCut.get(customer).await();
            }
        };
        try (Harness h = new Harness(new BarberShop(2, hooks))) {
            BarberShop shop = h.shop;
            // A comes to a sleeping barber, sits, wakes him, and is called.
            h.visit(a);
            Harness.eventually("A in the chair", () -> shop.inChair() == a);
            // B and C come during A's haircut and sit down.
            h.visit(b);
            Harness.eventually("B waiting", () -> shop.waiting().equals(List.of(b)));
            h.visit(c);
            Harness.eventually("B, C waiting", () -> shop.waiting().equals(List.of(b, c)));
            // D comes; the waiting room is full, so D leaves.
            Thread dThread = h.visit(d);
            dThread.join(Harness.TIMEOUT);
            assertEquals(CustomerState.BALKED, shop.stateOf(d));
            // A finishes; the barber calls B, who sat before C.
            finishCut.get(a).countDown();
            Harness.eventually("B in the chair", () -> shop.inChair() == b);
            assertEquals(List.of(c), shop.waiting());
            finishCut.get(b).countDown();
            finishCut.get(c).countDown();
            h.joinCustomers();
            assertEquals(List.of(a, b, c), shop.calledOrder());
        }
    }
}
