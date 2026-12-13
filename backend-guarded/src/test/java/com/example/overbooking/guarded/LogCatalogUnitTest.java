package com.example.overbooking.guarded;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.overbooking.guarded.logging.LogScope;
import com.example.overbooking.guarded.logging.OverbookingLogEvent;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

class LogCatalogUnitTest {

    @Test
    void everyLogEventHasUniqueSnakeCaseNameValidScopeLevelAndImmutableRequiredFields() {
        Set<String> eventNames = new HashSet<>();
        Set<LogScope> observedScopes = EnumSet.noneOf(LogScope.class);

        for (OverbookingLogEvent event : OverbookingLogEvent.values()) {
            assertThat(event.eventName()).isNotBlank().matches("^[a-z0-9_]+$");
            assertThat(eventNames.add(event.eventName())).isTrue();

            assertThat(event.scope()).isNotNull();
            observedScopes.add(event.scope());

            assertThat(event.defaultLevel()).isNotNull();
            switch (event.scope()) {
                case DIAGNOSTIC_DEBUG -> assertThat(event.defaultLevel()).isEqualTo(Level.DEBUG);
                case PRODUCTION -> assertThat(event.defaultLevel()).isIn(Level.INFO, Level.WARN);
            }

            assertThat(event.requiredFields()).isNotEmpty().contains("event");
            assertThat(event.requiredFields())
                    .allSatisfy(field -> assertThat(field).isNotBlank());
            assertThatThrownBy(() -> event.requiredFields().add("unexpected"))
                    .isInstanceOf(UnsupportedOperationException.class);
        }

        assertThat(OverbookingLogEvent.values()).hasSize(8);
        assertThat(observedScopes).containsExactlyInAnyOrder(LogScope.values());
    }

    @Test
    void diagnosticAndProductionEventsExposeExpectedSchemas() {
        assertThat(OverbookingLogEvent.ADMISSION_DECISION_TRACE.scope()).isEqualTo(LogScope.DIAGNOSTIC_DEBUG);
        assertThat(OverbookingLogEvent.ADMISSION_DECISION_TRACE.defaultLevel()).isEqualTo(Level.DEBUG);
        assertThat(OverbookingLogEvent.ADMISSION_DECISION_TRACE.requiredFields())
                .hasSize(17);

        assertThat(OverbookingLogEvent.COMMIT_DECISION_TRACE.scope()).isEqualTo(LogScope.DIAGNOSTIC_DEBUG);
        assertThat(OverbookingLogEvent.COMMIT_DECISION_TRACE.defaultLevel()).isEqualTo(Level.DEBUG);
        assertThat(OverbookingLogEvent.COMMIT_DECISION_TRACE.requiredFields()).hasSize(14);

        assertThat(OverbookingLogEvent.PRECHECK_DECISION_TRACE.scope()).isEqualTo(LogScope.DIAGNOSTIC_DEBUG);
        assertThat(OverbookingLogEvent.PRECHECK_DECISION_TRACE.defaultLevel()).isEqualTo(Level.DEBUG);
        assertThat(OverbookingLogEvent.PRECHECK_DECISION_TRACE.requiredFields())
                .containsExactlyInAnyOrder(
                        "event",
                        "eventId",
                        "guestName",
                        "tier",
                        "outcome",
                        "capacity",
                        "overbookingLimit",
                        "tierLimit",
                        "reservedCount",
                        "version",
                        "errorCode");

        assertThat(OverbookingLogEvent.RESERVATION_CONFIRMED.scope()).isEqualTo(LogScope.PRODUCTION);
        assertThat(OverbookingLogEvent.RESERVATION_CONFIRMED.defaultLevel()).isEqualTo(Level.INFO);
        assertThat(OverbookingLogEvent.RESERVATION_REJECTED.scope()).isEqualTo(LogScope.PRODUCTION);
        assertThat(OverbookingLogEvent.RESERVATION_REJECTED.defaultLevel()).isEqualTo(Level.WARN);
        assertThat(OverbookingLogEvent.PROBLEM_DETAIL_RETURNED.scope()).isEqualTo(LogScope.PRODUCTION);
        assertThat(OverbookingLogEvent.PROBLEM_DETAIL_RETURNED.defaultLevel()).isEqualTo(Level.WARN);
        assertThat(OverbookingLogEvent.SIMULATION_COMPLETED.scope()).isEqualTo(LogScope.PRODUCTION);
        assertThat(OverbookingLogEvent.SIMULATION_COMPLETED.defaultLevel()).isEqualTo(Level.INFO);
        assertThat(OverbookingLogEvent.EVENT_RESET.scope()).isEqualTo(LogScope.PRODUCTION);
        assertThat(OverbookingLogEvent.EVENT_RESET.defaultLevel()).isEqualTo(Level.INFO);
    }
}
