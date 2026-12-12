package com.example.overbooking.guarded.domain;

import java.text.Normalizer;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class OverbookingPolicy {

    private OverbookingPolicy() {}

    public static String normalizeGuestName(String raw) {
        return Normalizer.normalize(raw, Normalizer.Form.NFKC).strip();
    }

    public static boolean isBlankGuestName(String raw) {
        return raw == null || normalizeGuestName(raw).isEmpty();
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

    public static int countDuplicateGuests(List<ReservationRecord> reservations) {
        Set<String> seen = new HashSet<>();
        int duplicates = 0;
        for (ReservationRecord reservation : reservations) {
            if (!seen.add(normalizeGuestName(reservation.guestName()))) {
                duplicates++;
            }
        }
        return duplicates;
    }

    public static int countBufferViolations(int capacity, List<ReservationRecord> reservations) {
        int violations = 0;
        for (int i = capacity; i < reservations.size(); i++) {
            if (reservations.get(i).tier() != ApplicantTier.PREMIUM) {
                violations++;
            }
        }
        return violations;
    }
}
