package com.example.overbooking.guarded.service;

import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.domain.EventState;
import com.example.overbooking.guarded.domain.OverbookingPolicy;
import com.example.overbooking.guarded.domain.ReservationRecord;
import com.example.overbooking.guarded.exception.DuplicateReservationException;
import com.example.overbooking.guarded.exception.EventCapacityExceededException;
import com.example.overbooking.guarded.exception.EventNotFoundException;
import com.example.overbooking.guarded.exception.OverbookingErrorCode;
import com.example.overbooking.guarded.logging.OverbookingLogEvent;
import com.example.overbooking.guarded.repository.EventRepository;
import com.example.overbooking.guarded.repository.ReservationRepository;
import java.time.Instant;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationCommitter {

    private static final Logger log = LoggerFactory.getLogger(ReservationCommitter.class);

    public sealed interface CommitAttempt permits CommitAttempt.Confirmed, CommitAttempt.CasConflict {

        record Confirmed(ReservationRecord reservation, int reservedCount, long version) implements CommitAttempt {}

        record CasConflict() implements CommitAttempt {}
    }

    private final EventRepository eventRepository;
    private final ReservationRepository reservationRepository;
    private final StepProbe probe;

    public ReservationCommitter(
            EventRepository eventRepository,
            ReservationRepository reservationRepository,
            ObjectProvider<StepProbe> probe) {
        this.eventRepository = eventRepository;
        this.reservationRepository = reservationRepository;
        this.probe = probe.getIfAvailable(() -> StepProbe.NONE);
    }

    @Transactional
    public CommitAttempt tryCommit(long eventId, String normalizedGuestName, ApplicantTier tier) {
        EventRepository.CommitSnapshot snapshot = eventRepository
                .findForCommit(eventId, normalizedGuestName)
                .orElseThrow(() -> new EventNotFoundException(eventId));
        EventState event = snapshot.event();
        boolean alreadyBooked = snapshot.guestBooked();
        probe.record(
                "tx.read",
                Map.of(
                        "guest", normalizedGuestName,
                        "tier", tier.name(),
                        "reservedCount", event.reservedCount(),
                        "version", event.version(),
                        "alreadyBooked", alreadyBooked,
                        "capacity", event.capacity(),
                        "overbookingLimit", event.overbookingLimit()));
        if (alreadyBooked) {
            probe.record("tx.decide", Map.of("result", "DUPLICATE", "detectedBy", "READ"));
            logCommitDecision(
                    event,
                    normalizedGuestName,
                    tier,
                    "DUPLICATE",
                    "NONE",
                    event.reservedCount(),
                    event.version(),
                    OverbookingErrorCode.DUPLICATE_RESERVATION.code());
            throw new DuplicateReservationException(eventId, normalizedGuestName);
        }
        if (!OverbookingPolicy.hasCapacity(event, tier)) {
            probe.record("tx.decide", Map.of("result", "FULL"));
            logCommitDecision(
                    event,
                    normalizedGuestName,
                    tier,
                    "FULL",
                    "NONE",
                    event.reservedCount(),
                    event.version(),
                    OverbookingErrorCode.EVENT_CAPACITY_EXCEEDED.code());
            throw new EventCapacityExceededException(eventId, tier, event.tierLimit(tier));
        }
        int updated =
                eventRepository.incrementReservedCountIfVersionMatches(eventId, event.version(), event.tierLimit(tier));
        if (updated == 0) {
            probe.record("tx.decide", Map.of("result", "CAS_CONFLICT"));
            logCommitDecision(
                    event,
                    normalizedGuestName,
                    tier,
                    "CAS_CONFLICT",
                    "NONE",
                    event.reservedCount(),
                    event.version(),
                    "NONE");
            return new CommitAttempt.CasConflict();
        }
        try {
            ReservationRecord saved = reservationRepository.insert(eventId, normalizedGuestName, tier, Instant.now());
            probe.record(
                    "tx.decide",
                    Map.of(
                            "result",
                            "CONFIRMED",
                            "reservedCountAfter",
                            event.reservedCount() + 1,
                            "versionAfter",
                            event.version() + 1));
            String slotZone = event.reservedCount() < event.capacity() ? "BASE_CAPACITY" : "PREMIUM_BUFFER";
            logCommitDecision(
                    event,
                    normalizedGuestName,
                    tier,
                    "CONFIRMED",
                    slotZone,
                    event.reservedCount() + 1,
                    event.version() + 1,
                    "NONE");
            return new CommitAttempt.Confirmed(saved, event.reservedCount() + 1, event.version() + 1);
        } catch (DataIntegrityViolationException ex) {
            probe.record("tx.decide", Map.of("result", "DUPLICATE", "detectedBy", "UNIQUE"));
            logCommitDecision(
                    event,
                    normalizedGuestName,
                    tier,
                    "DUPLICATE",
                    "NONE",
                    event.reservedCount(),
                    event.version(),
                    OverbookingErrorCode.DUPLICATE_RESERVATION.code());
            throw new DuplicateReservationException(eventId, normalizedGuestName);
        }
    }

    private void logCommitDecision(
            EventState event,
            String guestName,
            ApplicantTier tier,
            String outcome,
            String slotZone,
            int reservedCountAfter,
            long versionAfter,
            String errorCode) {
        if (!log.isDebugEnabled()) {
            return;
        }
        log.atDebug()
                .addKeyValue("event", OverbookingLogEvent.COMMIT_DECISION_TRACE.eventName())
                .addKeyValue("eventId", event.id())
                .addKeyValue("guestName", guestName)
                .addKeyValue("tier", tier.name())
                .addKeyValue("outcome", outcome)
                .addKeyValue("slotZone", slotZone)
                .addKeyValue("capacity", event.capacity())
                .addKeyValue("overbookingLimit", event.overbookingLimit())
                .addKeyValue("tierLimit", event.tierLimit(tier))
                .addKeyValue("reservedCountBefore", event.reservedCount())
                .addKeyValue("reservedCountAfter", reservedCountAfter)
                .addKeyValue("versionBefore", event.version())
                .addKeyValue("versionAfter", versionAfter)
                .addKeyValue("errorCode", errorCode)
                .log("Commit decision snapshot");
    }
}
