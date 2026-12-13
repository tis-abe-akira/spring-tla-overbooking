package com.example.barbershop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.barbershop.domain.ArrivalDecision;
import com.example.barbershop.domain.ArrivalPolicy;
import com.example.barbershop.domain.BarberState;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import org.junit.jupiter.api.Test;

class ArrivalPolicyTest {

    @Test
    void rule1_sitsWhileAChairIsFree_leavesWhenFull() {
        assertEquals(ArrivalDecision.SIT, ArrivalPolicy.decide(0, 2));
        assertEquals(ArrivalDecision.SIT, ArrivalPolicy.decide(1, 2));
        assertEquals(ArrivalDecision.LEAVE, ArrivalPolicy.decide(2, 2));
    }

    @Property
    void rule1_sitsExactlyWhenWaitingIsBelowChairs(
            @ForAll @IntRange(min = 0, max = 50) int waiting, @ForAll @IntRange(min = 1, max = 50) int chairs) {
        assertEquals(waiting < chairs, ArrivalPolicy.decide(waiting, chairs) == ArrivalDecision.SIT);
    }

    @Test
    void rule2_onlyASleepingBarberIsWoken() {
        assertTrue(ArrivalPolicy.wakesBarber(BarberState.SLEEPING));
        assertFalse(ArrivalPolicy.wakesBarber(BarberState.AWAKE));
        assertFalse(ArrivalPolicy.wakesBarber(BarberState.CUTTING));
    }
}
