package barbershop;

import java.util.Collection;
import java.util.List;
import java.util.SequencedCollection;

/**
 * Pure decisions of the sleeping barber. One method per pure operator in the
 * {@code define} block of {@code spec/Barbershop.tla}: arguments in, value out,
 * nothing written.
 */
public final class BarberRules {

    private BarberRules() {
    }

    /** {@code HasRoom(q, n) == Len(q) < n}; {@code waiting} is {@code Len(q)}. */
    public static boolean hasRoom(int waiting, int chairs) {
        return waiting < chairs;
    }

    /** {@code MustWake(b) == b = "asleep"}. */
    public static boolean mustWake(BarberState barber) {
        return barber == BarberState.ASLEEP;
    }

    /** {@code ShouldSleep(q) == q = <<>>}. */
    public static boolean shouldSleep(Collection<?> queue) {
        return queue.isEmpty();
    }

    /** {@code NextCustomer(q) == Head(q)}: the customer who sat down first. */
    public static <T> T nextCustomer(SequencedCollection<T> queue) {
        return queue.getFirst();
    }

    /** {@code IsPrefix(s, t) == Len(s) <= Len(t) /\ SubSeq(t, 1, Len(s)) = s}. */
    public static boolean isPrefix(List<?> s, List<?> t) {
        return s.size() <= t.size() && t.subList(0, s.size()).equals(s);
    }
}
