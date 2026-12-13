package barbershop;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Pure operators. No translator in this project, so each operator is checked
 * against its TLA+ definition on every small input (the property test that stands
 * in for a TLC conformance table).
 */
class BarberRulesTest {

    private static final int MAX = 4;

    /** Every sequence over customers 1..MAX of length 0..MAX, without repeats. */
    private static List<List<Integer>> allQueues() {
        List<List<Integer>> out = new ArrayList<>();
        extend(new ArrayList<>(), out);
        return out;
    }

    private static void extend(List<Integer> prefix, List<List<Integer>> out) {
        out.add(List.copyOf(prefix));
        if (prefix.size() == MAX) {
            return;
        }
        for (int c = 1; c <= MAX; c++) {
            if (!prefix.contains(c)) {
                prefix.add(c);
                extend(prefix, out);
                prefix.removeLast();
            }
        }
    }

    @Test
    void hasRoom_matchesModel_andKeepsWaitingWithinCapacity() {
        for (int chairs = 0; chairs <= MAX; chairs++) {
            for (int waiting = 0; waiting <= chairs; waiting++) {
                boolean room = BarberRules.hasRoom(waiting, chairs);
                assertEquals(waiting < chairs, room, "HasRoom w=" + waiting + " n=" + chairs);
                if (room) {
                    // Rule 1: sitting down keeps Len(queue) <= Chairs.
                    assertEquals(true, waiting + 1 <= chairs);
                } else {
                    // Rule 1: a customer is turned away only when the room is full.
                    assertEquals(chairs, waiting);
                }
            }
        }
    }

    @Test
    void mustWake_onlyASleepingBarber() {
        for (BarberState b : BarberState.values()) {
            assertEquals(b == BarberState.ASLEEP, BarberRules.mustWake(b), b.name());
        }
    }

    @Test
    void shouldSleep_exactlyWhenNobodyWaits() {
        for (List<Integer> q : allQueues()) {
            assertEquals(q.isEmpty(), BarberRules.shouldSleep(new ArrayDeque<>(q)), q.toString());
        }
    }

    @Test
    void nextCustomer_isTheOneWhoSatFirst() {
        for (List<Integer> order : allQueues()) {
            if (order.isEmpty()) {
                continue;
            }
            ArrayDeque<Integer> q = new ArrayDeque<>();
            order.forEach(q::addLast); // customers sit down in `order`
            assertEquals(order.getFirst(), BarberRules.nextCustomer(q), order.toString());
        }
    }

    @Test
    void isPrefix_matchesModel() {
        for (List<Integer> s : allQueues()) {
            for (List<Integer> t : allQueues()) {
                boolean model = s.size() <= t.size() && t.subList(0, s.size()).equals(s);
                assertEquals(model, BarberRules.isPrefix(s, t), s + " " + t);
            }
        }
    }
}
