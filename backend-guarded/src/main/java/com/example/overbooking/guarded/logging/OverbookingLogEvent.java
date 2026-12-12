package com.example.overbooking.guarded.logging;

import java.util.Objects;
import java.util.Set;
import org.slf4j.event.Level;

public enum OverbookingLogEvent {
    RESERVATION_CONFIRMED(
            "reservation_confirmed",
            LogScope.PRODUCTION,
            Level.INFO,
            Set.of(
                    "event",
                    "eventId",
                    "reservationId",
                    "guestName",
                    "tier",
                    "outcome",
                    "reservedCount",
                    "version",
                    "overtakenCount",
                    "casRetries",
                    "queueWaitMs")),
    RESERVATION_REJECTED(
            "reservation_rejected",
            LogScope.PRODUCTION,
            Level.WARN,
            Set.of(
                    "event",
                    "eventId",
                    "guestName",
                    "tier",
                    "outcome",
                    "errorCode",
                    "messageKey",
                    "httpStatus",
                    "overtakenCount",
                    "casRetries",
                    "queueWaitMs")),
    PROBLEM_DETAIL_RETURNED(
            "problem_detail_returned",
            LogScope.PRODUCTION,
            Level.WARN,
            Set.of("event", "httpStatus", "errorCode", "messageKey", "problemType", "locale")),
    SIMULATION_COMPLETED(
            "simulation_completed",
            LogScope.PRODUCTION,
            Level.INFO,
            Set.of(
                    "event",
                    "eventId",
                    "totalRequests",
                    "premiumRequests",
                    "standardRequests",
                    "confirmed",
                    "full",
                    "duplicate",
                    "conflict",
                    "maxOvertakes",
                    "totalCasRetries",
                    "totalDurationMs",
                    "overbooked",
                    "duplicateGuests",
                    "bufferViolations")),
    EVENT_RESET("event_reset", LogScope.PRODUCTION, Level.INFO, Set.of("event", "eventId")),
    ADMISSION_DECISION_TRACE(
            "admission_decision_trace",
            LogScope.DIAGNOSTIC_DEBUG,
            Level.DEBUG,
            Set.of(
                    "event",
                    "eventId",
                    "guestName",
                    "tier",
                    "admissionReason",
                    "requeued",
                    "selectedIndex",
                    "queueDepthBefore",
                    "waitingPremiumBefore",
                    "waitingStandardBefore",
                    "blockingStandardWaiting",
                    "overtakenCount",
                    "overtakenByThisAdmission",
                    "maxOvertakes",
                    "activeCommitsAfter",
                    "maxConcurrentCommits",
                    "queueWaitMs")),
    COMMIT_DECISION_TRACE(
            "commit_decision_trace",
            LogScope.DIAGNOSTIC_DEBUG,
            Level.DEBUG,
            Set.of(
                    "event",
                    "eventId",
                    "guestName",
                    "tier",
                    "outcome",
                    "slotZone",
                    "capacity",
                    "overbookingLimit",
                    "tierLimit",
                    "reservedCountBefore",
                    "reservedCountAfter",
                    "versionBefore",
                    "versionAfter",
                    "errorCode")),
    RESERVATION_CANCELLED(
            "reservation_cancelled",
            LogScope.PRODUCTION,
            Level.INFO,
            Set.of(
                    "event",
                    "eventId",
                    "reservationId",
                    "guestName",
                    "tier",
                    "outcome",
                    "reservedCount",
                    "version",
                    "casRetries")),
    RESERVATION_CANCEL_REJECTED(
            "reservation_cancel_rejected",
            LogScope.PRODUCTION,
            Level.WARN,
            Set.of(
                    "event",
                    "eventId",
                    "reservationId",
                    "outcome",
                    "errorCode",
                    "messageKey",
                    "httpStatus",
                    "casRetries")),
    CANCEL_DECISION_TRACE(
            "cancel_decision_trace",
            LogScope.DIAGNOSTIC_DEBUG,
            Level.DEBUG,
            Set.of(
                    "event",
                    "eventId",
                    "reservationId",
                    "guestName",
                    "tier",
                    "outcome",
                    "reservedCountBefore",
                    "reservedCountAfter",
                    "versionBefore",
                    "versionAfter",
                    "errorCode"));

    private final String eventName;
    private final LogScope scope;
    private final Level defaultLevel;
    private final Set<String> requiredFields;

    OverbookingLogEvent(String eventName, LogScope scope, Level defaultLevel, Set<String> requiredFields) {
        this.eventName = Objects.requireNonNull(eventName, "eventName");
        this.scope = Objects.requireNonNull(scope, "scope");
        this.defaultLevel = Objects.requireNonNull(defaultLevel, "defaultLevel");
        this.requiredFields = Set.copyOf(Objects.requireNonNull(requiredFields, "requiredFields"));
        if (this.scope == LogScope.DIAGNOSTIC_DEBUG && this.defaultLevel != Level.DEBUG) {
            throw new IllegalArgumentException("Diagnostic log events must use DEBUG level");
        }
        if (this.scope == LogScope.PRODUCTION && this.defaultLevel == Level.DEBUG) {
            throw new IllegalArgumentException("Production log events must not default to DEBUG level");
        }
    }

    public String eventName() {
        return eventName;
    }

    public LogScope scope() {
        return scope;
    }

    public Level defaultLevel() {
        return defaultLevel;
    }

    public Set<String> requiredFields() {
        return requiredFields;
    }
}
