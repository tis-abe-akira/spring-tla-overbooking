package barbershop;

/**
 * The barber process of {@code spec/Barbershop.tla}: {@code Pick}, the haircut
 * (outside the lock), {@code Finish}, forever. Stop it by interrupting its thread.
 */
public final class Barber implements Runnable {

    private final BarberShop shop;

    public Barber(BarberShop shop) {
        this.shop = shop;
    }

    @Override
    public void run() {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                int customer = shop.pickNext();
                shop.hooks().haircut(customer);
                shop.finishHaircut();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
