package com.example.barbershop.domain;

/** Pure operators from {@code spec/BarberSafe.tla}. */
public final class ArrivalPolicy {

    private ArrivalPolicy() {}

    /** {@code ArrivalDecision(q) == IF Len(q) < Chairs THEN "sit" ELSE "leave"}. */
    public static ArrivalDecision decide(int waiting, int chairs) {
        return waiting < chairs ? ArrivalDecision.SIT : ArrivalDecision.LEAVE;
    }

    /** {@code WakesBarber(b) == b = "sleeping"}. */
    public static boolean wakesBarber(BarberState barber) {
        return barber == BarberState.SLEEPING;
    }
}
