package com.example.overbooking.guarded.domain;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class OverbookingPolicy {

    private OverbookingPolicy() {}

    public static String normalizeGuestName(String raw) {
        return raw.trim();
    }

    public static boolean hasCapacity(EventState state, ApplicantTier tier) {
        return state.reservedCount() < state.tierLimit(tier);
    }

    public static ReservationDecision evaluate(
            EventState currentState,
            long expectedVersion,
            ApplicantTier tier,
            String guestName,
            boolean alreadyBooked) {
        String normalizedGuest = normalizeGuestName(guestName);
        if (alreadyBooked) {
            return new ReservationDecision.Duplicate(normalizedGuest);
        }
        if (!hasCapacity(currentState, tier)) {
            return new ReservationDecision.Full(currentState, tier);
        }
        if (currentState.version() != expectedVersion) {
            return new ReservationDecision.Conflict(expectedVersion, currentState.version());
        }
        return new ReservationDecision.Confirmed(currentState.withIncrementedReservation(), normalizedGuest, tier);
    }

    public static CancelDecision evaluateCancel(
            EventState currentState, long expectedVersion, ReservationRecord reservation) {
        if (reservation.status() == ReservationStatus.CANCELLED) {
            return new CancelDecision.AlreadyCancelled(reservation.id());
        }
        if (currentState.version() != expectedVersion || currentState.reservedCount() <= 0) {
            return new CancelDecision.Conflict(expectedVersion, currentState.version());
        }
        return new CancelDecision.Cancelled(currentState.withDecrementedReservation(), reservation);
    }

    public static int countDuplicateGuests(List<ReservationRecord> reservations) {
        Set<String> seen = new HashSet<>();
        int duplicates = 0;
        for (ReservationRecord reservation : reservations) {
            if (reservation.status() != ReservationStatus.CONFIRMED) {
                continue;
            }
            if (!seen.add(normalizeGuestName(reservation.guestName()))) {
                duplicates++;
            }
        }
        return duplicates;
    }

    public static int countBufferViolations(int capacity, List<ReservationRecord> reservations) {
        int violations = 0;
        int activeIndex = 0;
        for (ReservationRecord reservation : reservations) {
            if (reservation.status() != ReservationStatus.CONFIRMED) {
                continue;
            }
            if (activeIndex >= capacity && reservation.tier() != ApplicantTier.PREMIUM) {
                violations++;
            }
            activeIndex++;
        }
        return violations;
    }
}
