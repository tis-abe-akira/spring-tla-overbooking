package com.example.overbooking.domain;

import com.example.overbooking.api.ReservationRequest;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EventCapacityPolicyTest {

    @Test
    void checksBaseCapacityAndOverbookingBufferByTier() {
        int capacity = 100;
        int overbookingLimit = 10;

        assertThat(ReservationTier.STANDARD.canReserve(0, capacity, overbookingLimit)).isTrue();
        assertThat(ReservationTier.STANDARD.canReserve(99, capacity, overbookingLimit)).isTrue();
        assertThat(ReservationTier.STANDARD.canReserve(100, capacity, overbookingLimit)).isFalse();

        assertThat(ReservationTier.PREMIUM.canReserve(99, capacity, overbookingLimit)).isTrue();
        assertThat(ReservationTier.PREMIUM.canReserve(100, capacity, overbookingLimit)).isTrue();
        assertThat(ReservationTier.PREMIUM.canReserve(109, capacity, overbookingLimit)).isTrue();
        assertThat(ReservationTier.PREMIUM.canReserve(110, capacity, overbookingLimit)).isFalse();
    }

    @Test
    void normalizesGuestNameAndDefaultsTierToStandard() {
        ReservationRequest request = new ReservationRequest("  Alice  ", null);

        assertThat(request.normalizedGuestName()).isEqualTo("Alice");
        assertThat(request.resolvedTier()).isEqualTo(ReservationTier.STANDARD);
    }
}
