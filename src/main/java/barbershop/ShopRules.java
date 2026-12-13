package barbershop;

import java.util.SequencedCollection;

/**
 * Pure decision operators of {@code spec/BarberShop.tla} (the {@code define} block).
 * Side-effect free: arguments in, value out.
 */
final class ShopRules {

    private ShopRules() {
    }

    /** {@code HasRoom(q, chairs) == Len(q) < chairs} (rule 1). */
    static boolean hasRoom(int waiting, int chairs) {
        return waiting < chairs;
    }

    /** {@code MustWake(b) == b = "asleep"} (rule 2). */
    static boolean mustWake(boolean barberAsleep) {
        return barberAsleep;
    }

    /** {@code ShouldSleep(q) == q = <<>>} (rule 4). */
    static boolean shouldSleep(SequencedCollection<?> queue) {
        return queue.isEmpty();
    }

    /** {@code NextCustomer(q) == Head(q)} (rule 3); {@code queue} must not be empty. */
    static <T> T nextCustomer(SequencedCollection<T> queue) {
        return queue.getFirst();
    }
}
